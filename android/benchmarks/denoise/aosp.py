"""Transfer format for the Android 15 reference noise suppressor. Run from the data directory."""
import argparse
import struct
from pathlib import Path

from score import DIR, load

FRAME = 160
DELAY = 256 - FRAME  # WebRTC ns_common.h: kOverlapSize at 16 kHz


def pack(path):
    with path.open("wb") as stream:
        for row in load("input.tsv"):
            pcm = (DIR / (row["id"] + "-raw.pcm")).read_bytes()
            n = int(row["samples"])
            if len(pcm) != 2 * n or n % FRAME:
                raise ValueError(f"Expected whole 10 ms frames: {row['id']}")
            stream.write(struct.pack("<I", n))
            stream.write(pcm)


def unpack(path):
    rows = load("input.tsv")
    if path.stat().st_size != sum(2 * (int(r["samples"]) + FRAME) for r in rows):
        raise ValueError("Unexpected output size")
    with path.open("rb") as stream:
        for row in rows:
            n = int(row["samples"])
            block = stream.read(2 * (n + FRAME))
            pcm = block[2 * DELAY:2 * (DELAY + n)]
            if not any(pcm) or pcm == (DIR / (row["id"] + "-raw.pcm")).read_bytes():
                raise ValueError(f"Silent or unprocessed: {row['id']}")
            (DIR / (row["id"] + "-aosp.pcm")).write_bytes(pcm)


if __name__ == "__main__":
    parser = argparse.ArgumentParser()
    parser.add_argument("action", choices=("pack", "unpack"))
    parser.add_argument("path", type=Path)
    args = parser.parse_args()
    (pack if args.action == "pack" else unpack)(args.path)
