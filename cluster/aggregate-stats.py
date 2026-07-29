#!/usr/bin/env python3
"""Aggregate the fleet's training data into a compact JSON for the dashboard.

Reads every island's history.csv (one row per Claude power per game, chronological) plus best/
champion weights from TRIPLEA_CLAUDE_ROOT. Fitness = end-of-game board score; a "win" is that
score > 0.5 (the AI's alliance out-controls the board). Emits JSON on stdout.
"""
import csv, glob, json, os, sys
from collections import defaultdict

ROOT = os.environ.get("TRIPLEA_CLAUDE_ROOT", os.path.expanduser("~/triplea-claude"))
AXIS = {"Germans", "Japanese", "Italians"}

def read_history():
    rows = defaultdict(list)   # power -> [(timestamp, finalScore, ema)]
    for f in sorted(glob.glob(os.path.join(ROOT, "islands", "*", "history.csv"))):
        try:
            with open(f, newline="") as fh:
                for r in csv.DictReader(fh):
                    p = r.get("power")
                    if not p:
                        continue
                    try:
                        fs = float(r.get("finalScore", "nan"))
                        ema = float(r.get("ema", "nan"))
                        ts = r.get("timestamp", "")
                    except (TypeError, ValueError):
                        continue
                    if fs == fs:
                        rows[p].append((ts, fs, ema))
        except OSError:
            pass
    for p in rows:
        rows[p].sort()
    return rows

def winrate_curve(finals, n_pts=20):
    """Chronological win-rate, bucketed into n_pts points."""
    if not finals:
        return []
    n = len(finals); k = max(1, n // n_pts)
    out = []
    for i in range(0, n, k):
        c = finals[i:i + k]
        out.append(round(sum(1 for v in c if v > 0.5) / len(c), 3))
    return out

def read_champions():
    champ = {}
    for f in glob.glob(os.path.join(ROOT, "best", "weights-*.properties")):
        power = os.path.basename(f)[len("weights-"):-len(".properties")]
        try:
            with open(f) as fh:
                for line in fh:
                    if line.startswith("fitness.ema="):
                        champ[power] = float(line.strip().split("=", 1)[1]); break
        except (OSError, ValueError):
            pass
    return champ

def main():
    hist = read_history()
    champ = read_champions()

    powers = {}
    all_finals_chrono = []   # (ts, finalScore) across all powers, for an overall curve
    for p, recs in hist.items():
        finals = [x[1] for x in recs]
        emas = [x[2] for x in recs if x[2] == x[2]]
        wins = sum(1 for v in finals if v > 0.5)
        third = max(1, len(finals) // 3)
        early = finals[:third]; recent = finals[-third:]
        we = sum(1 for v in early if v > 0.5) / len(early) if early else None
        wl = sum(1 for v in recent if v > 0.5) / len(recent) if recent else None
        powers[p] = {
            "games": len(finals),
            "winRate": round(wins / len(finals), 3) if finals else None,
            "winEarly": round(we, 3) if we is not None else None,
            "winRecent": round(wl, 3) if wl is not None else None,
            "ema": champ.get(p, round(emas[-1], 4) if emas else None),
            "meanFinal": round(sum(finals) / len(finals), 4) if finals else None,
            "winCurve": winrate_curve(finals),
            "side": "Axis" if p in AXIS else "Allies",
        }
        all_finals_chrono.extend((ts, fs) for ts, fs, _ in recs)

    all_finals_chrono.sort()
    all_finals = [fs for _, fs in all_finals_chrono]
    total = len(all_finals)
    third = max(1, total // 3)
    out = {
        "generated": __import__("datetime").datetime.now().isoformat(timespec="seconds"),
        "root": ROOT,
        "totalPowerGames": total,
        "overallWin": round(sum(1 for v in all_finals if v > 0.5) / total, 3) if total else None,
        "winEarly": round(sum(1 for v in all_finals[:third] if v > 0.5) / third, 3) if total else None,
        "winRecent": round(sum(1 for v in all_finals[-third:] if v > 0.5) / third, 3) if total else None,
        "overallWinCurve": winrate_curve(all_finals, 30),
        "powers": powers,
    }
    json.dump(out, sys.stdout, indent=None)

if __name__ == "__main__":
    main()
