"""Paired micro-WER/CER, with resampling by utterance, not by noise variant."""
import argparse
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


def level_changes(ref, raw, filtered):
    """Measure corresponding 20 ms frames, ranked by the original speech only."""
    def power(x):
        return np.square(x[:len(x) // 320 * 320].reshape(-1, 320)).mean(axis=1)

    order = np.argsort(power(ref))
    before, after = power(raw), power(filtered)
    return [10 * np.log10(after[part].mean() / before[part].mean())
            for part in (order[:len(order) // 10], order[-(len(order) // 4):])]


def acoustics(inputs, modes=FILTERS):
    refs = {r["clip"]: centered_pcm(r["id"], "raw") for r in inputs if r["noise"] == "clean"}
    by_group = {}
    for r in inputs:
        if r["noise"] == "clean":
            continue
        ref = refs[r["clip"]]
        signals = [centered_pcm(r["id"], m) for m in modes]
        values = [si_sdr(ref, x) for x in signals]
        if modes == ["raw", "aosp"]:
            values.extend(level_changes(ref, *signals))
        for group in groups(r):
            if group != "all":
                by_group.setdefault(group, []).append(values)
    for group, values in by_group.items():
        a = np.array(values)
        out = dict(group=group, cases=len(a))
        for i, mode in enumerate(modes):
            out["median_si_sdr_" + mode] = np.median(a[:, i]).round(2)
            if i:
                out["median_gain_" + mode] = np.median(a[:, i] - a[:, 0]).round(2)
        if modes == ["raw", "aosp"]:
            out["quiet_delta_db"] = np.median(a[:, 2]).round(2)
            out["loud_delta_db"] = np.median(a[:, 3]).round(2)
        yield out


def metrics(inputs, engine, modes=FILTERS):
    rows = load(engine + ".tsv")
    if "aosp" in modes:
        rows = [r for r in rows if r["filter"] == "raw"] + load(engine + "-aosp.tsv")
    texts = {(r["id"], r["filter"]): words(r["text"]) for r in rows}
    assert len(texts) == len(rows) == len(inputs) * len(modes)
    for r in inputs:
        ref = words(r["reference"])
        ref_chars = "".join(ref)
        assert ref
        out = {k: v for k, v in r.items() if k != "reference"}
        out.update(engine=engine, words=len(ref), chars=len(ref_chars))
        for mode in modes:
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


def summarize(rows, engine, lang, group, modes=FILTERS):
    clips = {}
    columns = 2 + 2 * len(modes)
    for r in rows:
        key = (r["lang"], r["clip"])
        data = clips.setdefault(key, np.zeros(columns))
        data += [r["words"], r["chars"]] + [r[p + f] for p in ("we_", "ce_") for f in modes]
    samples = np.stack(list(clips.values()))
    totals = samples.sum(axis=0)
    # Keep the number of source recordings per language constant in pooled comparisons.
    rng = np.random.default_rng(20261230)
    boot = np.zeros((5000, columns))
    for language in sorted({k[0] for k in clips}):
        block = samples[[k[0] == language for k in clips]]
        boot += block[rng.integers(len(block), size=(len(boot), len(block)))].sum(axis=1)
    result = dict(engine=engine, lang=lang, group=group, clips=len(clips), cases=len(rows),
                  words=int(totals[0]), chars=int(totals[1]))
    for i, mode in enumerate(modes):
        result["wer_" + mode] = round(100 * totals[i + 2] / totals[0], 2)
        result["cer_" + mode] = round(100 * totals[i + 2 + len(modes)] / totals[1], 2)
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
    parser = argparse.ArgumentParser()
    parser.add_argument("--aosp", action="store_true", help="Compare Android reference NS to the original PCM")
    args = parser.parse_args()
    modes = ["raw", "aosp"] if args.aosp else FILTERS
    prefix = "aosp-" if args.aosp else ""
    inputs = load("input.tsv")
    save(DIR / (prefix + "acoustics.csv"), list(acoustics(inputs, modes)))
    results = [r for engine in ("giga", "tiny") for r in metrics(inputs, engine, modes)]
    save(DIR / (prefix + "errors.csv"), results)
    buckets = {}
    for r in results:
        for lang in ("both", r["lang"]):
            for group in groups(r):
                buckets.setdefault((r["engine"], lang, group), []).append(r)
    summary = [summarize(rows, *key, modes=modes) for key, rows in buckets.items()]
    save(DIR / (prefix + "summary.csv"), summary)
    for row in summary:
        if row["group"] in ("clean", "noise", "speech", "10dB", "0dB", "keys", "engine", "rain"):
            print(*(row[k] for k in ("engine", "lang", "group", "words")), *(row["wer_" + m] for m in modes))


if __name__ == "__main__":
    main()
