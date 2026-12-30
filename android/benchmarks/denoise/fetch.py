"""Fetch public research inputs into the current directory, without extracting archives."""
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path
import subprocess

from prepare import MODELS, NOISE

FLEURS = "https://huggingface.co/datasets/google/fleurs/resolve/70bb2e84b976b7e960aa89f1c648e09c59f894dd/data"
ESC = "https://raw.githubusercontent.com/karolpiczak/ESC-50/33c8ce9eb2cf0b1c2f8bcf322eb349b6be34dbb6/audio"
SHERPA = "https://github.com/k2-fsa/sherpa-onnx/releases/download/speech-enhancement-models"


def fetch(url, name, partial=False):
    dest = Path(name)
    if dest.exists():
        return
    temp = dest.with_suffix(dest.suffix + ".part")
    args = ["curl", "-fsSL", "--retry", "2", "--max-time", "180"]
    if partial:
        args += ["--range", "0-25165823"]  # all selected utterances are within the first 24 MiB
    subprocess.run(args + [url, "-o", str(temp)], check=True)
    temp.replace(dest)


def sources():
    for lang, locale in (("ru", "ru_ru"), ("en", "en_us")):
        yield f"{FLEURS}/{locale}/dev.tsv", f"fleurs-{lang}.tsv"
        yield f"{FLEURS}/{locale}/audio/dev.tar.gz?download=true", f"fleurs-{lang}.tar.gz", True
    for files in NOISE.values():
        for stem in files:
            yield f"{ESC}/{stem}.wav", stem + ".wav"
    for name, *_ in MODELS.values():
        yield f"{SHERPA}/{name}", name


if __name__ == "__main__":
    with ThreadPoolExecutor(4) as pool:
        for future in [pool.submit(fetch, *args) for args in sources()]:
            future.result()
