#!/usr/bin/env python3
"""M6 fitness report: does fitness.ema actually trend up across islands?

Reads every island's history.csv on one or both training roots and reports the metric the
milestone is actually judged on - mean ema at each completed ES batch - rather than a max over
islands, which rises on its own as more islands report their first batch and says nothing about
learning.

usage: fitness-report.py [root ...]      (default: both known roots)
"""
import csv
import glob
import os
import sys
from collections import defaultdict

BATCH_SIZE = 6  # ClaudeBrain.BATCH_SIZE - one ES candidate is evaluated over this many games
AXIS = {"Germans", "Italians", "Japanese"}
DEFAULT_ROOTS = ["/cluster/triplea-claude", os.path.expanduser("~/triplea-claude")]


def load(root):
    """Every batch-completion row across the root's islands, plus per-island game counts."""
    rows, keys, games, islands = [], None, 0, set()
    for path in sorted(glob.glob(os.path.join(root, "islands", "*", "history.csv"))):
        try:
            with open(path, newline="") as fh:
                reader = csv.reader(fh)
                header = next(reader, None)
                if not header or header[0] != "timestamp":
                    continue
                keys = keys or header[10:]
                island = os.path.basename(os.path.dirname(path))
                for r in reader:
                    if len(r) < 10:
                        continue
                    games += 1
                    islands.add(island)
                    if r[8].strip().lower() == "true":
                        try:
                            rows.append(
                                {
                                    "island": island,
                                    "power": r[1],
                                    "batch": int(r[2]) // BATCH_SIZE,
                                    "ema": float(r[7]),
                                    "round": int(r[3]),
                                    "kept": r[9].strip().lower() == "true",
                                    "w": [float(x) for x in r[10:]],
                                }
                            )
                        except ValueError:
                            continue
        except OSError:
            continue
    return rows, keys, games, len(islands)


def mean(xs):
    return sum(xs) / len(xs) if xs else float("nan")


def trend_table(rows):
    """Mean ema per batch level, split Allied/Axis - the actual M6 pass criterion."""
    by = defaultdict(list)
    for r in rows:
        by[(r["batch"], "AXIS" if r["power"] in AXIS else "ALLIED")].append(r["ema"])
    if not by:
        return ["  (no completed batches yet)"], None
    batches = sorted({b for b, _ in by})
    out = ["  batch  games/power   ALLIED ema (n)        AXIS ema (n)", "  " + "-" * 62]
    # `solid` tracks the LAST adequately-sampled batch, not simply the last one. The newest batch is
    # always a handful of the fastest islands, so anchoring the verdict there both understates the
    # trend and drowns it in noise.
    first, solid, counts = {}, {}, {}
    for b in batches:
        al, ax = by.get((b, "ALLIED"), []), by.get((b, "AXIS"), [])
        thin = " *" if 0 < max(len(al), len(ax)) < MIN_N else ""
        out.append(
            f"  {b:>5}  {b * BATCH_SIZE:>11}   "
            f"{mean(al):>8.4f} ({len(al):>3})      {mean(ax):>8.4f} ({len(ax):>3}){thin}"
        )
        for side, vals in (("ALLIED", al), ("AXIS", ax)):
            counts[(b, side)] = len(vals)
            if vals:
                first.setdefault(side, (b, mean(vals)))
                if len(vals) >= MIN_N:
                    solid[side] = (b, mean(vals))
    if any(" *" in line for line in out):
        out.append(f"  (* fewer than {MIN_N} samples - the newest batch is the fastest islands only)")
    return out, (first, solid, counts)


MIN_N = 30  # below this a batch mean is one or two islands, not a fleet-wide reading


def verdict(delta):
    if delta is None:
        return "INCONCLUSIVE - not enough completed batches to judge a trend"
    first, solid, counts = delta
    parts = []
    for side in ("ALLIED", "AXIS"):
        if side in first and side in solid and first[side][0] != solid[side][0]:
            b0, v0 = first[side]
            b1, v1 = solid[side]
            n1 = counts.get((b1, side), 0)
            d = v1 - v0
            arrow = "UP" if d > 0.005 else ("DOWN" if d < -0.005 else "FLAT")
            pct = f" ({100 * d / v0:+.1f}%)" if v0 else ""
            parts.append(
                f"{side}: {v0:.4f} (b{b0}, n={counts.get((b0, side), 0)}) -> "
                f"{v1:.4f} (b{b1}, n={n1})  {d:+.4f}{pct}  {arrow}"
            )
    if not parts:
        return "INCONCLUSIVE - only one batch level reached; no trend measurable yet"
    return "\n           ".join(parts)


def main():
    roots = sys.argv[1:] or [r for r in DEFAULT_ROOTS if os.path.isdir(r)]
    print("=" * 72)
    print("M6 FITNESS REPORT".center(72))
    print(__import__("datetime").datetime.now().strftime("%Y-%m-%d %H:%M:%S %Z").center(72))
    print("=" * 72)

    allrows = []
    for root in roots:
        rows, keys, games, islands = load(root)
        allrows += rows
        print(f"\n### {root}")
        print(f"  games logged: {games}   islands: {islands}   batches completed: {len(rows)}")
        if rows:
            print(f"  mean game length: {mean([r['round'] for r in rows]):.1f} rounds")
            adopted = sum(1 for r in rows if r["kept"])
            print(f"  ES candidates adopted: {adopted}/{len(rows)} ({100 * adopted / len(rows):.0f}%)")
        best = sorted(glob.glob(os.path.join(root, "best", "weights-*.properties")))
        print(f"  champions published: {len(best)}")

    print("\n" + "=" * 72)
    print("TREND - mean fitness.ema by completed ES batch (all islands, both roots)")
    print("=" * 72)
    table, delta = trend_table(allrows)
    print("\n".join(table))
    print(f"\n  VERDICT: {verdict(delta)}")

    # Per-power first-vs-latest, so a single side-wide number can't hide one power regressing.
    print("\n" + "=" * 72)
    print("PER-POWER: first completed batch vs latest")
    print("=" * 72)
    bypower = defaultdict(lambda: defaultdict(list))
    for r in allrows:
        bypower[r["power"]][r["batch"]].append(r["ema"])
    print(f"  {'power':<12} {'first':>18} {'latest':>18} {'delta':>9}")
    print("  " + "-" * 60)
    for p in sorted(bypower):
        bs = sorted(bypower[p])
        v0, v1 = mean(bypower[p][bs[0]]), mean(bypower[p][bs[-1]])
        d = f"{v1 - v0:+.4f}" if len(bs) > 1 else "     n/a"
        print(f"  {p:<12} {v0:>10.4f} (b{bs[0]}) {v1:>10.4f} (b{bs[-1]}) {d:>9}")

    # Which knobs the ES actually moved - defaults are in ClaudeBrain.DEFAULTS.
    rows0, keys, _, _ = load(roots[0])
    if keys and allrows:
        latest = max(r["batch"] for r in allrows)
        vecs = [r["w"] for r in allrows if r["batch"] == latest and len(r["w"]) == len(keys)]
        base = [r["w"] for r in allrows if r["batch"] == min(x["batch"] for x in allrows)
                and len(r["w"]) == len(keys)]
        if vecs and base:
            print("\n" + "=" * 72)
            print(f"LEARNED WEIGHTS - mean at batch {latest} vs first batch")
            print("=" * 72)
            print(f"  {'key':<28} {'first':>9} {'latest':>9} {'drift':>9}")
            print("  " + "-" * 58)
            for i, k in enumerate(keys):
                b = mean([v[i] for v in base])
                l = mean([v[i] for v in vecs])
                flag = "  <--" if abs(l - b) > 0.05 else ""
                print(f"  {k:<28} {b:>9.4f} {l:>9.4f} {l - b:>+9.4f}{flag}")

    print("\n" + "=" * 72)


if __name__ == "__main__":
    main()
