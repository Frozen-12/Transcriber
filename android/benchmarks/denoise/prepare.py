"""Reproduce the paired 16 kHz PCM inputs. Run in a separate data directory."""
import argparse
import csv
import hashlib
import io
import tarfile
import time
from concurrent.futures import ProcessPoolExecutor
from pathlib import Path

import numpy as np
import sherpa_onnx as sherpa
from scipy.io import wavfile
from scipy.signal import resample_poly

RATE = 16000
NOISE = {
    "keys": ["1-137-A-32", "1-53501-A-32", "1-61212-A-32", "1-79711-A-32"],
    "rain": ["1-17367-A-10", "1-21189-A-10", "1-26222-A-10", "1-29561-A-10"],
    "engine": ["1-18527-A-44", "1-22882-A-44", "1-50454-A-44", "1-50661-A-44"],
}
# model path, sherpa-onnx config field, output shift in samples, SHA-256
MODELS = {
    "gtcrn": ("gtcrn_simple.onnx", "gtcrn", 0, "e77603ac0c23dac3227dd2d7135b3a585cbee2679048aecfa886657d3ae1b534"),
    "dpdfnet2": ("dpdfnet2.onnx", "dpdfnet", 640, "ce35d6025fc71df0ef10d1540e1b7916837bbfe5f6896deb744508d2cad487a9"),
}
OUT = Path("cases")


def read_speech(lang, per_group):
    with open(f"fleurs-{lang}.tsv", encoding="utf-8") as f:
        labels = {row[1]: row for row in csv.reader(f, delimiter="\t", quoting=csv.QUOTE_NONE)}
    left = {"FEMALE": per_group, "MALE": per_group}
    seen = set()
    with tarfile.open(f"fleurs-{lang}.tar.gz", "r|gz") as archive:
        for item in archive:
            if not item.isfile():
                continue
            row = labels[Path(item.name).name]
            if row[0] in seen or not left[row[-1]] or not 4 * RATE <= int(row[5]) <= 10 * RATE:
                continue
            rate, x = wavfile.read(io.BytesIO(archive.extractfile(item).read()))
            assert rate == RATE and x.ndim == 1 and x.dtype == np.float32
            seen.add(row[0])
            left[row[-1]] -= 1
            yield row, x
            if not any(left.values()):
                return
    raise ValueError(f"Too few {lang} recordings")


def read_noise(stem):
    rate, x = wavfile.read(stem + ".wav")
    assert rate == 44100 and x.dtype == np.int16 and x.ndim == 1
    return resample_poly(x.astype(np.float64) / 32768, 160, 441)


def rms(x):
    return np.sqrt(np.mean(np.square(x, dtype=np.float64)))


def pcm(x):
    assert np.isfinite(x).all()
    return np.clip(np.rint(x * 32768), -32768, 32767).astype("<i2")


def mixtures():
    noises = {k: [read_noise(s) for s in stems] for k, stems in NOISE.items()}
    for lang, count in (("ru", 8), ("en", 6)):
        clips = list(read_speech(lang, count))
        for i, (row, x) in enumerate(clips):
            yield lang, row, "clean", "-", "-", x
            for kind, sounds in noises.items():
                j = i % len(sounds)
                # Loop one real noise recording per utterance; same offset at both SNRs.
                noise = np.resize(np.roll(sounds[j], i * 3571), len(x))
                for snr in (10, 0):
                    yield lang, row, kind, snr, NOISE[kind][j], mix(x, noise, snr)
            # A second utterance in the same language, from the opposite sex group.
            others = [p for p in clips if p[0][-1] != row[-1]]
            other, speech = others[i % count]
            yield lang, row, "speech", 5, other[1], mix(x, np.resize(speech, len(x)), 5)


def mix(x, noise, snr):
    y = x + noise * (rms(x) / rms(noise) * 10 ** (-snr / 20))
    return y / max(1.0, np.max(np.abs(y)) / 0.99)


def model(name):
    path, field, _, sha = MODELS[name]
    if hashlib.sha256(Path(path).read_bytes()).hexdigest() != sha:
        raise ValueError(f"Unexpected model: {path}")
    cfg = sherpa.OnlineSpeechDenoiserConfig()
    cfg.model.num_threads = 1
    getattr(cfg.model, field).model = path
    return sherpa.OnlineSpeechDenoiser(cfg)


def enhance(denoiser, name, x):
    denoiser.reset()
    shift = MODELS[name][2]
    data = np.pad(x, (0, shift))
    parts = [np.asarray(denoiser(data[i:i + 1600], RATE).samples, dtype=np.float32)
             for i in range(0, len(data), 1600)]
    parts.append(np.asarray(denoiser.flush().samples, dtype=np.float32))
    y = np.concatenate(parts)[shift:]
    assert len(y) == len(x)
    return y


def process_batch(ids):
    engines = {name: model(name) for name in MODELS}
    for case in ids:
        x = np.fromfile(OUT / f"{case}-raw.pcm", "<i2").astype(np.float32) / 32768
        for name, engine in engines.items():
            pcm(enhance(engine, name, x)).tofile(OUT / f"{case}-{name}.pcm")


def speed():
    for name in MODELS:
        engine = model(name)
        times = []
        for i in range(11):
            x = np.fromfile(OUT / f"{i:03d}-raw.pcm", "<i2").astype(np.float32) / 32768
            start = time.perf_counter()
            enhance(engine, name, x)
            times.append((time.perf_counter() - start) * RATE / len(x))
        print(name, "median RTF", np.median(times[1:]), flush=True)


def main(workers):
    OUT.mkdir(exist_ok=True)
    ids = []
    with open(OUT / "input.tsv", "w", encoding="utf-8", newline="") as f:
        writer = csv.writer(f, delimiter="\t", lineterminator="\n")
        writer.writerow(["id", "lang", "clip", "group", "noise", "snr", "source", "samples", "reference"])
        for i, (lang, row, kind, snr, source, x) in enumerate(mixtures()):
            case = f"{i:03d}"
            pcm(x).tofile(OUT / f"{case}-raw.pcm")
            writer.writerow([case, lang, row[1], row[-1], kind, snr, source, len(x), row[3]])
            ids.append(case)
    print(len(ids), "paired examples", flush=True)
    with ProcessPoolExecutor(workers) as pool:
        list(pool.map(process_batch, [ids[i::workers] for i in range(workers)]))
    speed()


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("--workers", type=int, default=4)
    main(parser.parse_args().workers)
