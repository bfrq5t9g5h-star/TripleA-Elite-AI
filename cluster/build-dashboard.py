#!/usr/bin/env python3
"""Render the fleet stats JSON (from aggregate-stats.py) into a self-contained, theme-aware
dashboard focused on the question that matters: is win rate improving over time?
Usage: build-dashboard.py stats.json > dashboard.html"""
import json, math, sys, html

def esc(s): return html.escape(str(s))

def rating(wr):
    if wr is None: return None
    wr = min(0.99, max(0.01, wr))
    return round(1500 + 400 * math.log10(wr / (1 - wr)))

def bar_chart(rows, vmax, width=560, rowh=30):
    pad_l, pad_r, pad_t = 150, 64, 8
    h = pad_t * 2 + rowh * len(rows)
    plotw = width - pad_l - pad_r
    out = [f'<svg viewBox="0 0 {width} {h}" role="img" class="chart" preserveAspectRatio="xMinYMin meet">']
    for i, (label, val, side) in enumerate(rows):
        cy = pad_t + i * rowh + rowh / 2
        bw = 0 if (val is None or vmax == 0) else max(2, plotw * (val / vmax))
        cls = "allies" if side == "Allies" else "axis"
        out.append(f'<text x="{pad_l-10}" y="{cy+4:.0f}" class="ylab" text-anchor="end">{esc(label)}</text>')
        out.append(f'<rect x="{pad_l}" y="{cy-8:.0f}" width="{bw:.1f}" height="16" rx="4" class="bar {cls}"/>')
        if val is not None:
            out.append(f'<text x="{pad_l+bw+6:.0f}" y="{cy+4:.0f}" class="vlab">{val:.3f}</text>')
    out.append('</svg>')
    return "".join(out)

def wincurve(series, width=580, height=230, ref=0.5):
    if not series or len(series) < 2:
        return '<div class="muted">Not enough games yet — the curve fills in as games complete.</div>'
    pad_l, pad_r, pad_t, pad_b = 40, 16, 16, 26
    plotw = width - pad_l - pad_r
    ploth = height - pad_t - pad_b
    lo = min(min(series), ref) - 0.05
    hi = max(max(series), ref) + 0.05
    lo = max(0, lo); hi = min(1, hi)
    if hi - lo < 0.1: hi = lo + 0.1
    def X(i): return pad_l + plotw * (i / (len(series) - 1))
    def Y(v): return pad_t + ploth * (1 - (v - lo) / (hi - lo))
    out = [f'<svg viewBox="0 0 {width} {height}" role="img" class="chart" preserveAspectRatio="xMinYMin meet">']
    # break-even reference
    yr = Y(ref)
    out.append(f'<line x1="{pad_l}" y1="{yr:.1f}" x2="{width-pad_r}" y2="{yr:.1f}" class="refline"/>')
    out.append(f'<text x="{width-pad_r}" y="{yr-5:.0f}" class="axlab" text-anchor="end">50% break-even</text>')
    # y ticks
    for v in (lo, hi):
        out.append(f'<text x="{pad_l-6}" y="{Y(v)+4:.0f}" class="axlab" text-anchor="end">{v*100:.0f}%</text>')
    # area + line
    pts = " ".join(f"{X(i):.1f},{Y(v):.1f}" for i, v in enumerate(series))
    area = f"{pad_l},{pad_t+ploth} " + pts + f" {X(len(series)-1):.1f},{pad_t+ploth}"
    out.append(f'<polygon points="{area}" class="warea"/>')
    out.append(f'<polyline points="{pts}" class="wline"/>')
    # emphasized endpoint
    out.append(f'<circle cx="{X(len(series)-1):.1f}" cy="{Y(series[-1]):.1f}" r="4" class="wend"/>')
    out.append(f'<text x="{pad_l}" y="{height-6:.0f}" class="axtitle">← earlier games · training progresses · recent games →</text>')
    out.append('</svg>')
    return "".join(out)

def spark(series, w=90, h=22, ref=0.5):
    if not series or len(series) < 2:
        return ""
    lo, hi = 0.0, 1.0
    def X(i): return w * (i / (len(series) - 1))
    def Y(v): return h * (1 - (v - lo) / (hi - lo))
    pts = " ".join(f"{X(i):.1f},{Y(v):.1f}" for i, v in enumerate(series))
    yr = Y(ref)
    return (f'<svg viewBox="0 0 {w} {h}" class="spark" preserveAspectRatio="none">'
            f'<line x1="0" y1="{yr:.1f}" x2="{w}" y2="{yr:.1f}" class="refline"/>'
            f'<polyline points="{pts}" class="wline"/></svg>')

def main():
    d = json.load(open(sys.argv[1]))
    powers = d["powers"]
    def key(item):
        p, v = item
        return (0 if v["side"] == "Allies" else 1, -(v["ema"] or 0))
    ordered = sorted(powers.items(), key=key)

    ema_rows = [(p, v["ema"], v["side"]) for p, v in ordered]
    ema_max = max((v for _, v, _ in ema_rows if v is not None), default=1) or 1

    trows = []
    for p, v in ordered:
        r = rating(v["winRate"])
        e = v["winEarly"]; rc = v["winRecent"]
        delta = (f'{(rc-e)*100:+.0f}' if (e is not None and rc is not None) else "–")
        trend = spark(v["winCurve"])
        trows.append(
            f'<tr><td class="pw"><span class="dot {"allies" if v["side"]=="Allies" else "axis"}"></span>{esc(p)}</td>'
            f'<td>{esc(v["side"])}</td><td class="num">{v["games"]}</td>'
            f'<td class="num">{v["ema"]:.3f}</td>'
            f'<td class="num">{(str(round(v["winRate"]*100))+"%") if v["winRate"] is not None else "–"}</td>'
            f'<td class="num">{r if r is not None else "–"}</td>'
            f'<td class="num delta">{delta}</td>'
            f'<td class="sparkcell">{trend}</td></tr>')

    ow = d.get("overallWin"); we = d.get("winEarly"); wr = d.get("winRecent")
    dlt = (f'{(wr-we)*100:+.1f} pts' if (we is not None and wr is not None) else "–")
    tiles = [
        ("Games trained", f'{d["totalPowerGames"]:,}', "power-games, this run"),
        ("Overall win rate", f'{round(ow*100)}%' if ow is not None else "–", "board control > 50% at game end"),
        ("Early → recent", dlt, "win-rate change over the run"),
        ("Powers learning", f'{len(powers)}', "independent per-power policies"),
    ]
    tile_html = "".join(
        f'<div class="tile"><div class="tval">{esc(v)}</div><div class="tk">{esc(k)}</div><div class="ts">{esc(s)}</div></div>'
        for k, v, s in tiles)

    doc = TEMPLATE.format(
        generated=esc(d["generated"]),
        tiles=tile_html,
        wincurve=wincurve(d.get("overallWinCurve", [])),
        ema_chart=bar_chart(ema_rows, ema_max),
        rows="".join(trows),
    )
    sys.stdout.write(doc)

TEMPLATE = """<!doctype html><html lang="en"><head><meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<title>Claude TripleA — training dashboard</title>
<style>
:root{{--surface-1:#fcfcfb;--surface-2:#f4f3ef;--border:#e3e1d9;--text-primary:#0b0b0b;--text-secondary:#52514e;--muted:#8a887f;--allies:#2a78d6;--axis:#eb6834;--ref:#b8b6ac;}}
@media (prefers-color-scheme:dark){{:root:where(:not([data-theme=light])){{--surface-1:#1a1a19;--surface-2:#232320;--border:#38372f;--text-primary:#fff;--text-secondary:#c3c2b7;--muted:#8f8d81;--allies:#3987e5;--axis:#d95926;--ref:#54534b;}}}}
:root[data-theme=dark]{{--surface-1:#1a1a19;--surface-2:#232320;--border:#38372f;--text-primary:#fff;--text-secondary:#c3c2b7;--muted:#8f8d81;--allies:#3987e5;--axis:#d95926;--ref:#54534b;}}
*{{box-sizing:border-box}}
body{{margin:0;background:var(--surface-1);color:var(--text-primary);font:15px/1.5 -apple-system,BlinkMacSystemFont,"Segoe UI",Roboto,sans-serif;padding:28px 22px 60px}}
.wrap{{max-width:900px;margin:0 auto}}
h1{{font-size:22px;margin:0 0 2px}}
.sub{{color:var(--muted);font-size:13px;margin-bottom:22px}}
.tiles{{display:grid;grid-template-columns:repeat(auto-fit,minmax(160px,1fr));gap:12px;margin-bottom:24px}}
.tile{{background:var(--surface-2);border:1px solid var(--border);border-radius:12px;padding:14px 16px}}
.tval{{font-size:25px;font-weight:650;letter-spacing:-.5px}}
.tk{{font-size:13px;font-weight:600;margin-top:2px}}
.ts{{font-size:12px;color:var(--muted)}}
section{{background:var(--surface-2);border:1px solid var(--border);border-radius:12px;padding:18px 18px 14px;margin-bottom:20px}}
h2{{font-size:15px;margin:0 0 3px}}
.hint{{color:var(--muted);font-size:12.5px;margin:0 0 14px}}
.chart{{width:100%;height:auto;overflow:visible}}
.bar.allies{{fill:var(--allies)}} .bar.axis{{fill:var(--axis)}}
.ylab{{fill:var(--text-secondary);font-size:12.5px}}
.vlab{{fill:var(--text-primary);font-size:12px;font-weight:600}}
.axlab{{fill:var(--muted);font-size:11px}} .axtitle{{fill:var(--muted);font-size:11.5px}}
.wline{{fill:none;stroke:var(--allies);stroke-width:2.5;stroke-linejoin:round;stroke-linecap:round}}
.warea{{fill:var(--allies);opacity:.12;stroke:none}}
.wend{{fill:var(--allies);stroke:var(--surface-2);stroke-width:2}}
.refline{{stroke:var(--ref);stroke-width:1;stroke-dasharray:3 3}}
.legend{{display:flex;gap:16px;font-size:12.5px;color:var(--text-secondary);margin-bottom:10px}}
.legend span{{display:inline-flex;align-items:center;gap:6px}}
.sw{{width:11px;height:11px;border-radius:3px;display:inline-block}}
.sw.allies{{background:var(--allies)}} .sw.axis{{background:var(--axis)}}
table{{width:100%;border-collapse:collapse;font-size:13.5px}}
th,td{{text-align:left;padding:7px 10px;border-bottom:1px solid var(--border)}}
th{{color:var(--muted);font-weight:600;font-size:12px;text-transform:uppercase;letter-spacing:.4px}}
td.num{{text-align:right;font-variant-numeric:tabular-nums}}
td.delta{{font-weight:600}}
.pw{{font-weight:600}}
.dot{{width:9px;height:9px;border-radius:50%;display:inline-block;margin-right:7px}}
.dot.allies{{background:var(--allies)}} .dot.axis{{background:var(--axis)}}
.spark{{width:90px;height:22px;display:block}}
.sparkcell{{width:100px}}
.muted{{color:var(--muted);font-size:13px;padding:14px 0}}
</style></head><body><div class="wrap">
<h1>Claude TripleA — training dashboard</h1>
<div class="sub">End-game fitness self-play on the Acropolis cluster · 40-round games · generated {generated}</div>
<div class="tiles">{tiles}</div>

<section>
<h2>Win rate over time — is it improving?</h2>
<p class="hint">Share of games the AI finishes controlling more than half the board, in chronological order across every island. This is the number that matters: the line should climb above the 50% break-even mark as training progresses.</p>
{wincurve}
</section>

<section>
<h2>Per-power strength</h2>
<p class="hint">Learned end-game fitness (EMA of the final board score) for each nation. Axis nations sit lower because they face the strong stock AI.</p>
<div class="legend"><span><i class="sw allies"></i>Allies</span><span><i class="sw axis"></i>Axis</span></div>
{ema_chart}
</section>

<section>
<h2>Per-power detail</h2>
<p class="hint">Rating is an Elo-style figure from win rate, anchored at 1500 for a coin-flip. "Early→recent" is the win-rate change over the run; the sparkline shows its trajectory against the 50% line.</p>
<div style="overflow-x:auto"><table>
<tr><th>Power</th><th>Side</th><th>Games</th><th>EMA</th><th>Win%</th><th>Rating</th><th>Δ win</th><th>Trend</th></tr>
{rows}
</table></div>
</section>
</div></body></html>"""

if __name__ == "__main__":
    main()
