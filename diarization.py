# Разделение речи по участникам (диаризация) на sherpa-onnx:
# pyannote segmentation 3.0 (сегментация реплик) + CAM++ (эмбеддинги голоса, 16 кГц, zh/en)
# + кластеризация. Модели (~35 МБ) скачиваются при первом использовании в models/diarization.
import urllib.request
from pathlib import Path

SEG_URL = "https://huggingface.co/csukuangfj/sherpa-onnx-pyannote-segmentation-3-0/resolve/main/model.onnx"
EMB_URL = ("https://github.com/k2-fsa/sherpa-onnx/releases/download/speaker-recongition-models/"
           "3dspeaker_speech_campplus_sv_zh_en_16k-common_advanced.onnx")
SEG_NAME = "segmentation.onnx"
EMB_NAME = "embedding.onnx"
SEG_SIZE = 5_992_913
EMB_SIZE = 28_281_165
THRESHOLD = 0.65          # порог кластеризации (0.65: 2 участника на тестовом диалоге, 4 — на четырёх)
UA = "Transcriber/1.5 (+https://github.com/Frozen-12/Transcriber)"

_PIPELINE_CACHE = {}


def diarization_dir(base) -> Path:
    return Path(base) / "models" / "diarization"


def _download(url, dst: Path, expected: int, label: str, status):
    dst.parent.mkdir(parents=True, exist_ok=True)
    if dst.is_file() and dst.stat().st_size > 0 and (expected <= 0 or dst.stat().st_size == expected):
        return
    tmp = dst.with_suffix(dst.suffix + ".part")
    status(f"Скачивание модели диаризации: {label}…")
    req = urllib.request.Request(url, headers={"User-Agent": UA})
    try:
        with urllib.request.urlopen(req, timeout=120) as resp, open(tmp, "wb") as f:
            total = int(resp.headers.get("Content-Length") or expected or 0)
            got = 0
            last_report = 0
            while True:
                chunk = resp.read(1 << 16)
                if not chunk:
                    break
                f.write(chunk)
                got += len(chunk)
                if total and got - last_report >= (1 << 20):
                    last_report = got
                    status(f"Скачивание модели диаризации: {label} — {got * 100 // total}%")
        if expected and tmp.stat().st_size != expected:
            raise RuntimeError(f"размер {tmp.stat().st_size} вместо {expected}")
        tmp.replace(dst)
    except Exception:
        try:
            tmp.unlink()
        except OSError:
            pass
        raise


def ensure_diarization_models(base, status=print):
    d = diarization_dir(base)
    _download(SEG_URL, d / SEG_NAME, SEG_SIZE, "сегментация (pyannote, ~6 МБ)", status)
    _download(EMB_URL, d / EMB_NAME, EMB_SIZE, "эмбеддинги участников (CAM++, ~28 МБ)", status)
    return d / SEG_NAME, d / EMB_NAME


def _pipeline(base, status=print):
    import sherpa_onnx
    seg, emb = ensure_diarization_models(base, status)
    key = (str(seg), str(emb))
    sd = _PIPELINE_CACHE.get(key)
    if sd is None:
        cfg = sherpa_onnx.OfflineSpeakerDiarizationConfig(
            segmentation=sherpa_onnx.OfflineSpeakerSegmentationModelConfig(
                pyannote=sherpa_onnx.OfflineSpeakerSegmentationPyannoteModelConfig(model=str(seg)),
                num_threads=1,
            ),
            embedding=sherpa_onnx.SpeakerEmbeddingExtractorConfig(model=str(emb), num_threads=2),
            clustering=sherpa_onnx.FastClusteringConfig(num_clusters=-1, threshold=THRESHOLD),
            min_duration_on=0.2,
            min_duration_off=0.5,
        )
        if not cfg.validate():
            raise RuntimeError("неверная конфигурация диаризации")
        sd = sherpa_onnx.OfflineSpeakerDiarization(cfg)
        _PIPELINE_CACHE[key] = sd
    return sd


def diarize_samples(samples, base, status=print, should_stop=None):
    """PCM 16 кГц моно float32 -> список (start_sec, end_sec, speaker_id) по времени."""
    try:
        import numpy as np
        if samples is None or len(samples) < 1600:
            return []
        sd = _pipeline(base, status)

        def cb(processed, total):
            return 1 if (should_stop and should_stop()) else 0

        res = sd.process(np.ascontiguousarray(samples, dtype=np.float32), cb)
        segs = res.sort_by_start_time()
        return [(float(s.start), float(s.end), int(s.speaker)) for s in segs]
    except Exception as e:
        if should_stop and should_stop():
            raise RuntimeError("остановлено") from None
        raise RuntimeError(str(e)[:200]) from None


def label_segments(segs, diar):
    """Расставить участников фразам: segs [(start,end,text)] или [(start,end,text,speaker)]
    + diar [(start,end,speaker)] -> [(start,end,text,speaker|None)].
    Участники нумеруются по первому появлению в тексте."""
    if not diar:
        return [(s[0], s[1], s[2], s[3] if len(s) > 3 else None) for s in segs]
    order = {}
    out = []
    for s in segs:
        a, b, t = s[0], s[1], s[2]
        best_spk, best_ov = None, 0.0
        for ds, de, spk in diar:
            ov = min(b, de) - max(a, ds)
            if ov > best_ov:
                best_ov, best_spk = ov, spk
        if best_spk is None:
            mid = (a + b) / 2.0
            best_spk = min(diar, key=lambda d: abs((d[0] + d[1]) / 2.0 - mid))[2]
        if best_spk not in order:
            order[best_spk] = len(order)
        out.append((a, b, t, order[best_spk]))
    return out
