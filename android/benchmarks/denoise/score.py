"""Paired micro-WER/CER, with resampling by utterance, not by noise variant."""
import csv
import re
import unicodedata
from pathlib import Path

import numpy as np

DIR = Path("cases")
FILTERS = ["raw", "gtcrn", "dpdfnet2"]


def words(text):
    text = unicodedata.normalize("NFKC", text).casefold().replace("ё", "е")
    text = re.sub(r"(?<=\w)['’](?=\w)", "", text)
    return re.findall(r"[^\W_]+", text)


def distance(a, b):
    row = list(range(len(b) + 1))
    for i, x in enumerate(a, 1):
        prev, row = row, [i]
        for j, y in enumerate(b, 1):
            row.append(min(row[-1] + 1, prev[j] + 1, prev[j - 1] + (x != y)))
    return row[-1]


def load(name):
    with (DIR / name).open(encoding="utf-8", newline="") as f:
        return list(csv.DictReader(f, delimiter="\t", quoting=csv.QUOTE_NONE))


def centered_pcm(case, mode):
    x = np.fromfile(DIR / f"{case}-{mode}.pcm", "<i2").astype(np.float64)
    return x - x.mean()


def si_sdr(ref, x):
    target = ref * (ref * x).sum() / np.square(ref).sum()
    return 10 * np.log10(np.square(target).sum() / np.square(x - target).sum())


def acoustics(inputs):
    refs = {r["clip"]: centered_pcm(r["id"], "raw") for r in inputs if r["noise"] == "clean"}
    by_group = {}
    for r in inputs:
        if r["noise"] == "clean":
            continue
        values = [si_sdr(refs[r["clip"]], centered_pcm(r["id"], m)) for m in FILTERS]
        for group in groups(r):
            if group != "all":
                by_group.setdefault(group, []).append(values)
    for group, values in by_group.items():
        a = np.array(values)
        out = dict(group=group, cases=len(a))
        for i, mode in enumerate(FILTERS):
            out["median_si_sdr_" + mode] = np.median(a[:, i]).round(2)
            if i:
                out["median_gain_" + mode] = np.median(a[:, i] - a[:, 0]).round(2)
        yield out


def metrics(inputs, engine):
    rows = load(engine + ".tsv")
    texts = {(r["id"], r["filter"]): words(r["text"]) for r in rows}
    assert len(texts) == len(rows) == len(inputs) * len(FILTERS)
    for r in inputs:
        ref = words(r["reference"])
        ref_chars = "".join(ref)
        assert ref
        out = {k: v for k, v in r.items() if k != "reference"}
        out.update(engine=engine, words=len(ref), chars=len(ref_chars))
        for mode in FILTERS:
            hyp = texts[r["id"], mode]
            out["we_" + mode] = distance(ref, hyp)
            out["ce_" + mode] = distance(ref_chars, "".join(hyp))
            out["empty_" + mode] = int(not hyp)
        yield out


def groups(r):
    yield "all"
    if r["noise"] in ("clean", "speech"):
        yield r["noise"]
    else:
        yield "noise"
        yield r["noise"]
        yield r["snr"] + "dB"
        yield r["noise"] + "_" + r["snr"] + "dB"


def summarize(rows, engine, lang, group):
    clips = {}
    for r in rows:
        key = (r["lang"], r["clip"])
        data = clips.setdefault(key, np.zeros(8))
        data += [r["words"], r["chars"]] + [r[p + f] for p in ("we_", "ce_") for f in FILTERS]
    samples = np.stack(list(clips.values()))
    totals = samples.sum(axis=0)
    # Keep the number of source recordings per language constant in pooled comparisons.
    rng = np.random.default_rng(20261230)
    boot = np.zeros((5000, 8))
    for language in sorted({k[0] for k in clips}):
        block = samples[[k[0] == language for k in clips]]
        boot += block[rng.integers(len(block), size=(len(boot), len(block)))].sum(axis=1)
    result = dict(engine=engine, lang=lang, group=group, clips=len(clips), cases=len(rows),
                  words=int(totals[0]), chars=int(totals[1]))
    for i, mode in enumerate(FILTERS):
        result["wer_" + mode] = round(100 * totals[i + 2] / totals[0], 2)
        result["cer_" + mode] = round(100 * totals[i + 5] / totals[1], 2)
        result["empty_" + mode] = sum(r["empty_" + mode] for r in rows)
        if i:
            delta = 100 * (boot[:, i + 2] - boot[:, 2]) / boot[:, 0]
            result["lo_" + mode], result["hi_" + mode] = np.percentile(delta, [2.5, 97.5]).round(2)
            result["better_" + mode] = sum(r["we_" + mode] < r["we_raw"] for r in rows)
            result["worse_" + mode] = sum(r["we_" + mode] > r["we_raw"] for r in rows)
    return result


def save(path, rows):
    with path.open("w", encoding="utf-8", newline="") as f:
        writer = csv.DictWriter(f, fieldnames=rows[0].keys(), lineterminator="\n")
        writer.writeheader()
        writer.writerows(rows)


def main():
    inputs = load("input.tsv")
    save(DIR / "acoustics.csv", list(acoustics(inputs)))
    results = [r for engine in ("giga", "tiny") for r in metrics(inputs, engine)]
    save(DIR / "errors.csv", results)
    buckets = {}
    for r in results:
        for lang in ("both", r["lang"]):
            for group in groups(r):
                buckets.setdefault((r["engine"], lang, group), []).append(r)
    summary = [summarize(rows, *key) for key, rows in buckets.items()]
    save(DIR / "summary.csv", summary)
    for row in summary:
        if row["group"] in ("clean", "noise", "speech", "10dB", "0dB", "keys", "engine", "rain"):
            print(*(row[k] for k in ("engine", "lang", "group", "words", "wer_raw", "wer_gtcrn", "wer_dpdfnet2")))


if __name__ == "__main__":
    main()
