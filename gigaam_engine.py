# GigaAM-v4 — передовая модель распознавания русской (и английской) речи от SaluteDevices / ai-sage
# (https://huggingface.co/ai-sage/GigaAM-v4, MIT). Здесь — ONNX-экспорт istupakov/gigaam-v4-onnx
# (RNN-T с E2E-головой: пунктуация, регистр; INT8) через onnxruntime и пакет onnx-asr.
# Модель (~240 МБ) скачивается при первом использовании в кэш Hugging Face (models/hub рядом с программой).

import os
import time

GIGAAM_NAME = "GigaAM-v4"                 # имя модели в списке выбора
GIGAAM_ONNX_MODEL = "gigaam-v4-e2e-rnnt"  # точность: 5.99% WER (среднее) против 6.33% у CTC
GIGAAM_QUANT = "int8"                     # ~240 МБ вместо ~900 МБ, рекомендуется для процессора
GIGAAM_VAD = "silero-vad"                 # разбиение на фразы с таймкодами
GIGAAM_REPO = "istupakov/gigaam-v4-onnx"
GIGAAM_FILES = ("config.json", "v4_rnnt_encoder.int8.onnx", "v4_rnnt_e2e_decoder.int8.onnx",
                "v4_rnnt_e2e_joint.int8.onnx", "v4_rnnt_e2e_vocab.txt")
VAD_REPO = "istupakov/silero-vad-onnx"
VAD_FILES = ("config.json", "silero_vad.onnx")
DOWNLOAD_TRIES = 4


def _prefetch(status=print):
    """Скачать файлы GigaAM-v4 и Silero VAD в кэш Hugging Face (models/hub) по одному,
    с повторами при сбоях сети/429. Уже скачанное не трогаем."""
    from huggingface_hub import hf_hub_download
    todo = []
    for repo, files, label in ((GIGAAM_REPO, GIGAAM_FILES, "GigaAM-v4"),
                               (VAD_REPO, VAD_FILES, "Silero VAD")):
        for name in files:
            try:
                hf_hub_download(repo_id=repo, filename=name, local_files_only=True)
            except Exception:
                todo.append((repo, name, label))
    for i, (repo, name, label) in enumerate(todo, 1):
        for attempt in range(1, DOWNLOAD_TRIES + 1):
            try:
                status("Скачивание %s: %s (%d из %d)…" % (label, name, i, len(todo)))
                hf_hub_download(repo_id=repo, filename=name)
                break
            except Exception as e:
                if attempt >= DOWNLOAD_TRIES:
                    raise RuntimeError(
                        "Не удалось скачать %s (%s): %s. Проверьте интернет и повторите." % (
                            label, name, e))
                status("Сбой загрузки %s — повтор %d из %d…" % (
                    name, attempt, DOWNLOAD_TRIES - 1))
                time.sleep(2 + attempt * 3)


class GigaAM:
    """Загрузка GigaAM-v4 (ONNX) и распознавание файлов."""

    def __init__(self):
        self.model = None
        self.vad = None

    def ensure(self, status=print):
        if self.model is not None:
            return
        status("Загрузка GigaAM-v4 (процессор)… при первом запуске модель скачивается "
               "из интернета (~240 МБ)")
        try:
            import onnx_asr
        except Exception as e:
            raise RuntimeError("не удалось загрузить движок GigaAM (onnx-asr): %s" % e)
        try:
            _prefetch(status=status)
        except RuntimeError:
            raise
        except Exception as e:
            raise RuntimeError("не удалось скачать GigaAM-v4: %s" % e)
        try:
            self.model = onnx_asr.load_model(GIGAAM_ONNX_MODEL, quantization=GIGAAM_QUANT)
            self.vad = onnx_asr.load_vad(GIGAAM_VAD)
        except Exception as e:
            self.model = None
            self.vad = None
            raise RuntimeError("не удалось загрузить GigaAM-v4: %s" % e)

    def close(self):
        self.model = None
        self.vad = None

    def transcribe(self, path, language=None, progress=None, prompt=None):
        """Распознать файл; вернуть список (начало_с, конец_с, текст)."""
        if self.model is None or self.vad is None:
            raise RuntimeError("модель GigaAM-v4 не загружена")
        from audio_utils import decode_audio_16k
        pcm = decode_audio_16k(path)
        n = int(len(pcm))
        if n < 1600:  # короче 0,1 с — распознавать нечего
            if progress:
                progress(1.0)
            return []
        dur = n / 16000.0
        segs = []
        if progress:
            progress(0.0)
        for seg in self.model.with_vad(self.vad).recognize(pcm, sample_rate=16000):
            text = " ".join(str(seg.text).split())
            if not text:
                continue
            try:
                start = max(0.0, float(seg.start))
                end = max(start, float(seg.end))
            except (TypeError, ValueError):
                continue
            segs.append((start, end, text))
            if progress and dur > 0:
                progress(min(1.0, max(0.0, end / dur)))
        if progress:
            progress(1.0)
        return segs
