# TinyASR — компактный локальный движок распознавания речи (Zipformer2 INT4 + Silero VAD,
# https://github.com/dkaraush/tinyasr). Работает на процессоре; модель en-ru-uk (~40 МБ)
# скачивается при первом использовании в models/tinyasr рядом с программой.
# Нативный код — vendor/tinyasr/tinyasr_dll.dll (C API: tinyasr.h, tinylid.h), вызовы через ctypes.

import ctypes
import gzip
import os
import shutil
import sys
import time
import urllib.request
from ctypes import POINTER, c_char_p, c_float, c_int32, c_int64, c_size_t, c_uint32, c_void_p
from pathlib import Path

TINYASR_NAME = "TinyASR"            # имя модели в списке выбора
TINYASR_API_VERSION = 9             # tinyasr_version(), с которой собран tinyasr_dll.dll
TINYASR_LANGS = ("en", "ru", "uk")  # языки модели en-ru-uk.tzf

# файлы модели: (имя после распаковки, имя .gz в репозитории tinyasr)
MODEL_FILES = (
    ("en-ru-uk.tzf", "en-ru-uk.tzf.gz"),
    ("silero_vad.onnx", "silero_vad.onnx.gz"),
    ("tinylid.bin", "tinylid.bin.gz"),
    ("tinypar.tpar", "tinypar.tpar.gz"),
)
MODEL_URLS = (
    "https://huggingface.co/TelegramMessenger/TinyASR/resolve/main/models/{name}",
    "https://raw.githubusercontent.com/dkaraush/tinyasr/main/models/{name}",
)
REQUIRED_FILES = ("en-ru-uk.tzf", "silero_vad.onnx")


def tinyasr_model_dir(base) -> Path:
    return Path(base) / "models" / "tinyasr"


def find_dll():
    """Найти tinyasr_dll.dll: в сборке PyInstaller (_internal/_MEIPASS) или рядом с исходниками."""
    cands = []
    if getattr(sys, "frozen", False):
        meipass = getattr(sys, "_MEIPASS", None)
        if meipass:
            cands.append(Path(meipass) / "tinyasr_dll.dll")
        cands.append(Path(sys.executable).resolve().parent / "_internal" / "tinyasr_dll.dll")
    here = Path(__file__).resolve().parent
    cands += [
        here / "vendor" / "tinyasr" / "tinyasr_dll.dll",
        here / "tinyasr_dll.dll",
        here / "_internal" / "tinyasr_dll.dll",
    ]
    for c in cands:
        try:
            if c.is_file():
                return c
        except OSError:
            pass
    return None


def _download(url, dst, label, status):
    req = urllib.request.Request(url, headers={"User-Agent": "Transcriber/1.5"})
    with urllib.request.urlopen(req, timeout=60) as resp, open(dst, "wb") as fo:
        total = int(resp.headers.get("Content-Length") or 0)
        got, last = 0, 0.0
        while True:
            chunk = resp.read(512 * 1024)
            if not chunk:
                break
            fo.write(chunk)
            got += len(chunk)
            now = time.time()
            if now - last >= 0.7:
                last = now
                if total:
                    status("Скачивание TinyASR: %s — %d%% (%.0f из %.0f МБ)" % (
                        label, got * 100 // total, got / 1048576, total / 1048576))
                else:
                    status("Скачивание TinyASR: %s — %.0f МБ" % (label, got / 1048576))
    if total and got != total:
        raise IOError("скачано %d из %d байт" % (got, total))


def ensure_model_files(model_dir, status=print):
    """Скачать и распаковать файлы модели TinyASR, если их ещё нет."""
    model_dir = Path(model_dir)
    model_dir.mkdir(parents=True, exist_ok=True)
    for final_name, gz_name in MODEL_FILES:
        final = model_dir / final_name
        if final.is_file() and final.stat().st_size > 0:
            continue
        part = model_dir / (gz_name + ".part")
        tmp_out = model_dir / (final_name + ".tmp")
        last_err = None
        for tpl in MODEL_URLS:
            try:
                status("Скачивание модели TinyASR: " + final_name + "…")
                _download(tpl.format(name=gz_name), part, final_name, status)
                last_err = None
                break
            except Exception as e:
                last_err = e
                try:
                    part.unlink()
                except OSError:
                    pass
        if last_err is not None:
            raise RuntimeError("Не удалось скачать модель TinyASR (%s): %s. Проверьте интернет." % (
                final_name, last_err))
        try:
            with gzip.open(str(part), "rb") as fi, open(tmp_out, "wb") as fo:
                shutil.copyfileobj(fi, fo, 1024 * 1024)
            os.replace(str(tmp_out), str(final))
        except Exception as e:
            for f in (tmp_out, part, final):
                try:
                    f.unlink()
                except OSError:
                    pass
            raise RuntimeError("Не удалось распаковать модель TinyASR (%s): %s" % (final_name, e))
        try:
            part.unlink()
        except OSError:
            pass


def decode_audio_16k(path):
    """Декодировать звук файла в моно float32 16 кГц (PyAV, без внешнего ffmpeg)."""
    import av
    import numpy as np
    chunks = []
    with av.open(str(path)) as container:
        if not container.streams.audio:
            raise RuntimeError("В файле нет звуковой дорожки")
        stream = container.streams.audio[0]
        resampler = av.AudioResampler(format="flt", layout="mono", rate=16000)
        for frame in container.decode(stream):
            for rf in resampler.resample(frame):
                chunks.append(rf.to_ndarray().reshape(-1))
        for rf in resampler.resample(None):
            chunks.append(rf.to_ndarray().reshape(-1))
    if not chunks:
        return np.zeros(0, dtype=np.float32)
    return np.ascontiguousarray(np.concatenate(chunks).astype(np.float32, copy=False))


class TinyASR:
    """Загрузка модели TinyASR и распознавание файлов через tinyasr_dll.dll."""

    def __init__(self, model_dir, dll_path=None):
        self.model_dir = Path(model_dir)
        self.dll_path = Path(dll_path) if dll_path else find_dll()
        self.lib = None
        self.models = None
        self.lid = None
        self.threads = max(1, min(8, os.cpu_count() or 4))

    # ----- загрузка -----

    def _bind(self):
        lib = ctypes.CDLL(str(self.dll_path))

        def d(name, restype, *argtypes):
            fn = getattr(lib, name)
            fn.restype = restype
            fn.argtypes = list(argtypes)
            return fn

        self._version = d("tinyasr_version", c_uint32)
        self._load = d("tinyasr_load", c_void_p, c_char_p, c_size_t, c_char_p, c_size_t,
                       c_char_p, c_size_t)
        self._set_para = d("tinyasr_set_para", c_int32, c_void_p, c_char_p, c_size_t,
                           c_char_p, c_size_t)
        self._set_threads = d("tinyasr_set_threads", None, c_void_p, c_uint32)
        self._free = d("tinyasr_free", None, c_void_p)
        self._lang_count = d("tinyasr_lang_count", c_uint32, c_void_p)
        self._lang = d("tinyasr_lang", c_char_p, c_void_p, c_uint32)
        self._file_new = d("tinyasr_file_new", c_void_p, c_void_p, POINTER(c_float), c_size_t,
                           c_char_p, c_uint32)
        self._file_next = d("tinyasr_file_next", c_char_p, c_void_p)
        self._file_progress = d("tinyasr_file_progress", c_float, c_void_p)
        self._file_lang = d("tinyasr_file_lang", c_char_p, c_void_p)
        self._file_free = d("tinyasr_file_free", None, c_void_p)
        # tinylid — определение языка для режима «Авто»
        self._l_load = d("tinylid_load", c_void_p, c_char_p, c_size_t)
        self._l_free = d("tinylid_free", None, c_void_p)
        self._l_set_vad = d("tinylid_set_vad", c_int32, c_void_p, c_char_p, c_size_t)
        self._l_speech = d("tinylid_speech", c_int64, c_void_p, POINTER(c_float), c_size_t,
                           POINTER(c_float))
        self._l_predict = d("tinylid_predict", c_int32, c_void_p, POINTER(c_float), c_size_t,
                            c_uint32, c_int32, POINTER(c_float))
        self._l_nlang = d("tinylid_num_languages", c_uint32, c_void_p)
        self._l_lang = d("tinylid_language", c_char_p, c_void_p, c_uint32)
        self._l_restrict = d("tinylid_restrict", c_int32, c_void_p, POINTER(c_float),
                             c_char_p, POINTER(c_float))
        self._l_threads = d("tinylid_set_threads", None, c_void_p, c_uint32)
        self.lib = lib

    def ensure(self, status=print):
        if self.models is not None:
            return
        if not self.dll_path or not self.dll_path.is_file():
            raise RuntimeError("не найден модуль TinyASR (tinyasr_dll.dll) — пересоберите "
                               "программу или положите его в папку программы")
        ensure_model_files(self.model_dir, status=status)
        if self.lib is None:
            try:
                self._bind()
            except Exception as e:
                raise RuntimeError("не удалось загрузить tinyasr_dll.dll: %s" % e)
        ver = int(self._version())
        if ver != TINYASR_API_VERSION:
            raise RuntimeError("несовместимая версия модуля TinyASR (%d, нужна %d)" % (
                ver, TINYASR_API_VERSION))
        asr = (self.model_dir / "en-ru-uk.tzf").read_bytes()
        vad = (self.model_dir / "silero_vad.onnx").read_bytes()
        err = ctypes.create_string_buffer(512)
        status("Загрузка TinyASR…")
        m = self._load(asr, len(asr), vad, len(vad), err, 512)
        del asr
        if not m:
            raise RuntimeError("TinyASR: не удалось загрузить модель: " +
                               err.value.decode("utf-8", "replace"))
        self._set_threads(m, self.threads)
        para_path = self.model_dir / "tinypar.tpar"
        if para_path.is_file():
            para = para_path.read_bytes()
            self._set_para(m, para, len(para), err, 512)  # абзацы/переносы — необязательно
        self.models = m
        lid_path = self.model_dir / "tinylid.bin"
        if lid_path.is_file():
            lidb = lid_path.read_bytes()
            lid = self._l_load(lidb, len(lidb))
            if lid:
                self._l_set_vad(lid, vad, len(vad))
                self._l_threads(lid, self.threads)
                self.lid = lid

    def close(self):
        if self.lid:
            self._l_free(self.lid)
            self.lid = None
        if self.models:
            self._free(self.models)
            self.models = None

    # ----- распознавание -----

    def available_langs(self):
        n = int(self._lang_count(self.models))
        out = []
        for i in range(n):
            code = self._lang(self.models, i)
            if code:
                out.append(code.decode("utf-8", "replace"))
        return out

    def detect_language(self, pcm, cands=None):
        """Язык речи для режима «Авто» (tinylid по первым 60 с). По умолчанию — ru."""
        avail = [x.lower() for x in self.available_langs()]
        cands = [c for c in (cands or TINYASR_LANGS) if c in avail]
        if not cands:
            return avail[0] if avail else "ru"
        default = "ru" if "ru" in cands else cands[0]
        if self.lid is None:
            return default
        try:
            import numpy as np
            seg = np.ascontiguousarray(pcm[:16000 * 60], dtype=np.float32)
            if len(seg) < 1600:
                return default
            speech = np.zeros(len(seg), dtype=np.float32)
            ns = int(self._l_speech(
                self.lid,
                seg.ctypes.data_as(POINTER(c_float)), len(seg),
                speech.ctypes.data_as(POINTER(c_float))))
            if ns <= 0:
                return default
            nl = int(self._l_nlang(self.lid))
            probs = (c_float * nl)()
            if self._l_predict(self.lid, speech.ctypes.data_as(POINTER(c_float)), ns,
                               16000, 0, probs) != 0:
                return default
            restricted = (c_float * nl)()
            if self._l_restrict(self.lid, probs, ",".join(cands).encode(), restricted) != 0:
                return default
            best, best_p = default, -1.0
            for i in range(nl):
                raw = self._l_lang(self.lid, i)
                code = raw.decode("utf-8", "replace").split("-")[0] if raw else ""
                if code in cands and restricted[i] > best_p:
                    best, best_p = code, restricted[i]
            return best
        except Exception:
            return default

    def transcribe(self, path, language=None, progress=None, prompt=None):
        """Распознать файл; вернуть список (начало_с, конец_с, текст)."""
        import json
        import numpy as np
        if self.models is None:
            raise RuntimeError("модель TinyASR не загружена")
        pcm = decode_audio_16k(path)
        n = int(len(pcm))
        if n < 1600:  # короче 0,1 с — распознавать нечего
            if progress:
                progress(1.0)
            return []
        avail = [x.lower() for x in self.available_langs()]
        lang = (language or "").strip().lower()
        if lang not in avail:
            # «Авто»: определяем язык по речи (tinylid), иначе — ru
            lang = self.detect_language(pcm) or ("ru" if "ru" in avail else avail[0])
        f = self._file_new(self.models, pcm.ctypes.data_as(POINTER(c_float)), n,
                           lang.encode(), 4)
        if not f:
            raise RuntimeError("TinyASR не смог начать распознавание (язык: %s)" % lang)
        segs = []
        dur = n / 16000.0
        try:
            while True:
                piece = self._file_next(f)
                if not piece:
                    break
                try:
                    words = json.loads(piece.decode("utf-8"))
                except Exception:
                    continue
                texts, start, end = [], None, None
                for w in words:
                    t = " ".join(str(w.get("text", "")).split())
                    if not t:
                        continue
                    texts.append(t)
                    try:
                        a = float(w.get("start", 0.0))
                        b = float(w.get("end", a))
                    except (TypeError, ValueError):
                        continue
                    start = a if start is None else min(start, a)
                    end = b if end is None else max(end, b)
                text = " ".join(texts).strip()
                if not text:
                    continue
                if start is None:
                    start = 0.0
                if end is None or end < start:
                    end = start
                segs.append((start, end, text))
                if progress and dur > 0:
                    try:
                        pr = float(self._file_progress(f))
                    except Exception:
                        pr = -1.0
                    if pr < 0:
                        pr = min(1.0, end / dur)
                    progress(min(1.0, max(0.0, pr)))
        finally:
            self._file_free(f)
        if progress:
            progress(1.0)
        return segs
