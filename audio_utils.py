# Декодирование звука для движков распознавания (TinyASR, GigaAM).
# PyAV (ffmpeg внутри) уже входит в сборку — внешний ffmpeg не нужен.

def decode_audio_16k(path):
    """Декодировать звуковую дорожку файла в моно float32 16 кГц."""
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
