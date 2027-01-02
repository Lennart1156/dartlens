#!/usr/bin/env python3
"""Builds the static GitHub Pages site into site/ from docs/, benchmarks/latest.json and the APK.

Run from the project root:  python3 scripts/build-pages.py
No external modules are needed. The output has no external resources.
"""
import html
import json
import os
import re
import shutil

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SITE = os.path.join(ROOT, "site")
APK = os.path.join(ROOT, "dist", "DartLens-3.0.0.apk")
APK_SHA = "ee02a4da91bae29094a8e013d636d4d0bf71b604ef6a67dddc3154f4744f6c5d"
OWNER = "Lennart1156"
REPO = "dartlens"
APK_URL = f"https://github.com/{OWNER}/{REPO}/releases/download/v3.0.0/DartLens-3.0.0.apk"
RELEASE_PAGE = f"https://github.com/{OWNER}/{REPO}/releases"

DOCS = [
    ("RELEASE_NOTES.md", "release-notes.html", "Release notes"),
    ("BUILD.md", "build.html", "Build instructions"),
    ("USER_GUIDE.md", "user-guide.html", "User guide"),
    ("ARCHITECTURE.md", "architecture.html", "Architecture"),
    ("BENCHMARK.md", "benchmark.html", "Benchmark notes"),
]


def esc(s):
    return html.escape(s, quote=False)


def inline(text):
    parts = re.split(r"(`[^`]+`)", text)
    out = []
    for p in parts:
        if len(p) >= 2 and p.startswith("`") and p.endswith("`"):
            out.append("<code>" + html.escape(p[1:-1]) + "</code>")
            continue
        s = html.escape(p, quote=False)
        s = re.sub(r"\*\*(.+?)\*\*", r"<strong>\1</strong>", s)
        s = re.sub(r"\[([^\]]+)\]\(([^)]+)\)", _link, s)
        out.append(s)
    return "".join(out)


def _link(m):
    label, href = m.group(1), m.group(2)
    if href.endswith(".md"):
        href = os.path.basename(href)[:-3] + ".html"
    return '<a href="%s">%s</a>' % (href, label)


def split_row(line):
    line = line.strip()
    if line.startswith("|"):
        line = line[1:]
    if line.endswith("|"):
        line = line[:-1]
    return [c.strip() for c in line.split("|")]


def is_sep(line):
    cells = split_row(line)
    return len(cells) > 0 and all(re.fullmatch(r":?-{2,}:?", c.replace(" ", "")) for c in cells)


def md_to_html(md):
    lines = md.replace("\r\n", "\n").split("\n")
    out = []
    i = 0
    n = len(lines)
    while i < n:
        line = lines[i]
        stripped = line.strip()
        if not stripped:
            i += 1
            continue
        if stripped.startswith("```"):
            i += 1
            code = []
            while i < n and not lines[i].strip().startswith("```"):
                code.append(lines[i])
                i += 1
            i += 1
            out.append("<pre><code>" + esc("\n".join(code)) + "</code></pre>")
            continue
        m = re.match(r"^(#{1,4})\s+(.*)$", line)
        if m:
            level = len(m.group(1))
            out.append("<h%d>%s</h%d>" % (level, inline(m.group(2).strip()), level))
            i += 1
            continue
        if stripped.startswith("|") and i + 1 < n and is_sep(lines[i + 1]):
            header = split_row(lines[i])
            i += 2
            rows = []
            while i < n and lines[i].strip().startswith("|"):
                rows.append(split_row(lines[i]))
                i += 1
            t = ["<div class=\"table-wrap\"><table><thead><tr>"]
            t += ["<th>" + inline(c) + "</th>" for c in header]
            t.append("</tr></thead><tbody>")
            for r in rows:
                t.append("<tr>" + "".join("<td>" + inline(c) + "</td>" for c in r) + "</tr>")
            t.append("</tbody></table></div>")
            out.append("".join(t))
            continue
        if re.fullmatch(r"-{3,}", stripped):
            out.append("<hr>")
            i += 1
            continue
        m = re.match(r"^(\s*)([-*])\s+(.*)$", line)
        if m:
            items = []
            while i < n and re.match(r"^(\s*)([-*])\s+(.*)$", lines[i]):
                mm = re.match(r"^(\s*)([-*])\s+(.*)$", lines[i])
                indent = len(mm.group(1))
                text = [mm.group(3)]
                i += 1
                while i < n and lines[i].strip() and not re.match(r"^(\s*)([-*])\s+", lines[i]) and (len(lines[i]) - len(lines[i].lstrip())) > indent and not lines[i].strip().startswith(("|", "#", "```")):
                    text.append(lines[i].strip())
                    i += 1
                items.append((indent, " ".join(text)))
            # flat list rendering with nesting by indent
            out.append("<ul>")
            base = min(x[0] for x in items) if items else 0
            for indent, text in items:
                if indent > base:
                    out.append("<li class=\"nested\">" + inline(text) + "</li>")
                else:
                    out.append("<li>" + inline(text) + "</li>")
            out.append("</ul>")
            continue
        m = re.match(r"^(\s*)(\d+)\.\s+(.*)$", line)
        if m:
            out.append("<ol>")
            while i < n and re.match(r"^(\s*)(\d+)\.\s+(.*)$", lines[i]):
                mm = re.match(r"^(\s*)(\d+)\.\s+(.*)$", lines[i])
                text = [mm.group(3)]
                i += 1
                while i < n and lines[i].strip() and (len(lines[i]) - len(lines[i].lstrip())) > 0 and not re.match(r"^(\s*)(\d+)\.\s+", lines[i]) and not lines[i].strip().startswith(("|", "#", "```")):
                    text.append(lines[i].strip())
                    i += 1
                out.append("<li>" + inline(" ".join(text)) + "</li>")
            out.append("</ol>")
            continue
        # paragraph: gather lines until blank or block start
        para = [stripped]
        i += 1
        while i < n and lines[i].strip() and not re.match(r"^(#{1,4}\s|```|(\s*)([-*])\s+|(\s*)(\d+)\.\s+|\|)", lines[i]) and not re.fullmatch(r"-{3,}", lines[i].strip()):
            para.append(lines[i].strip())
            i += 1
        out.append("<p>" + inline(" ".join(para)) + "</p>")
    return "\n".join(out)


PAGE = """<!doctype html>
<html lang="en">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="theme-color" content="#0b1016">
<title>DartLens - {title}</title>
<link rel="stylesheet" href="style.css">
</head>
<body>
<header class="site-head">
  <a class="brand" href="index.html">DartLens</a>
  <nav>
    <a href="index.html#features">Features</a>
    <a href="index.html#benchmark">Benchmark</a>
    <a href="index.html#download">Download</a>
    <a href="index.html#docs">Docs</a>
    <a href="index.html#limits">Limits</a>
  </nav>
  <span class="pill ok">{title}</span>
</header>
<main class="doc">
<article class="md">
{body}
</article>
<p class="back"><a href="index.html">&larr; Back to DartLens</a></p>
</main>
<footer class="site-foot">
  <span>DartLens 3.0.0 &middot; independent dart scanner</span>
  <span><a href="index.html">Home</a></span>
</footer>
</body>
</html>
"""

CSS = """:root {
  --bg: #0b1016; --panel: #121b24; --panel2: #18242f; --line: #223140;
  --text: #e5e7eb; --muted: #94a3b8; --accent: #22d3a6; --accent2: #60a5fa;
  --warn: #fbbf24; --bad: #ef4444;
}
* { box-sizing: border-box; }
html { scroll-behavior: smooth; }
body {
  margin: 0; background: var(--bg); color: var(--text);
  font-family: system-ui, -apple-system, "Segoe UI", Roboto, Helvetica, Arial, sans-serif;
  font-size: 16px; line-height: 1.55;
}
a { color: var(--accent); text-decoration: none; }
a:hover { text-decoration: underline; }
code { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; font-size: .88em; background: #0d151d; border: 1px solid var(--line); border-radius: 6px; padding: 1px 5px; }
pre { background: #0d151d; border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; overflow-x: auto; }
pre code { background: none; border: 0; padding: 0; font-size: .85em; line-height: 1.5; }
h1, h2, h3, h4 { line-height: 1.2; }
h2 { font-size: 26px; margin: 0 0 12px; letter-spacing: -.3px; }
h3 { font-size: 17px; margin: 0 0 6px; }
hr { border: 0; border-top: 1px solid var(--line); margin: 22px 0; }

.site-head {
  position: sticky; top: 0; z-index: 10; display: flex; flex-wrap: wrap; align-items: center; gap: 10px 18px;
  padding: 12px 20px; background: rgba(14, 22, 32, .94); border-bottom: 1px solid var(--line);
  backdrop-filter: blur(8px);
}
.site-head .brand { font-weight: 800; color: var(--accent); font-size: 19px; letter-spacing: .4px; }
.site-head .brand:hover { text-decoration: none; }
.site-head nav { display: flex; flex-wrap: wrap; gap: 4px 14px; flex: 1 1 auto; }
.site-head nav a { color: var(--muted); font-weight: 600; font-size: 14px; }
.site-head nav a:hover { color: var(--text); text-decoration: none; }
.pill { display: inline-block; padding: 3px 10px; border-radius: 999px; font-size: 12px; font-weight: 600; background: rgba(148, 163, 184, .12); color: var(--muted); white-space: nowrap; }
.pill.ok { color: var(--accent); background: rgba(34, 211, 166, .14); }
.pill.warn { color: var(--warn); background: rgba(251, 191, 36, .14); }

main { max-width: 1080px; margin: 0 auto; padding: 0 20px 40px; }
section { padding: 30px 0 6px; }
.hero { padding: 46px 0 10px; }
.hero h1 { font-size: clamp(42px, 8vw, 76px); margin: 0 0 10px; letter-spacing: -1.5px; color: var(--accent); }
.lead { font-size: clamp(17px, 2.2vw, 21px); color: var(--text); max-width: 760px; margin: 0 0 18px; }
.muted { color: var(--muted); }
.small { font-size: 13px; }
.mono { font-family: ui-monospace, SFMono-Regular, Menlo, Consolas, monospace; word-break: break-all; }
.row { display: flex; flex-wrap: wrap; gap: 10px; align-items: center; }
.row.pills { margin-top: 18px; gap: 8px; }
.btn {
  display: inline-block; padding: 11px 18px; border-radius: 12px; font-weight: 700; font-size: 15px;
  border: 1px solid var(--line); background: var(--panel2); color: var(--text);
}
.btn:hover { text-decoration: none; background: #213244; }
.btn.primary { background: var(--accent); border-color: var(--accent); color: #04231b; }
.btn.primary:hover { background: #38e0b4; }

.notice { border-radius: 14px; padding: 14px 16px; font-size: 14.5px; margin: 18px 0 4px; }
.notice.warn { background: rgba(251, 191, 36, .09); border: 1px solid rgba(251, 191, 36, .35); color: #fde68a; }
.notice strong { color: #fff7d6; }

.cards { display: grid; gap: 12px; grid-template-columns: 1fr; }
@media (min-width: 720px) { .cards { grid-template-columns: repeat(3, 1fr); } }
.card { display: block; background: var(--panel); border: 1px solid var(--line); border-radius: 14px; padding: 16px; color: inherit; }
.card p { margin: 0; color: var(--muted); font-size: 14px; }
.card.link:hover { border-color: var(--accent); text-decoration: none; background: #14202b; }
.arch { margin-top: 14px; background: var(--panel); border: 1px solid var(--line); border-radius: 14px; padding: 16px; }
.arch-grid { display: grid; gap: 10px; grid-template-columns: 1fr; margin-top: 8px; }
@media (min-width: 720px) { .arch-grid { grid-template-columns: repeat(3, 1fr); } }
.arch-grid div { background: var(--panel2); border: 1px solid var(--line); border-radius: 10px; padding: 10px 12px; }
.arch-grid b { display: block; color: var(--accent2); font-family: ui-monospace, monospace; font-size: 13px; }
.arch-grid span { font-size: 13px; color: var(--muted); }

.stats { display: grid; gap: 10px; grid-template-columns: repeat(2, 1fr); margin: 14px 0; }
@media (min-width: 820px) { .stats { grid-template-columns: repeat(4, 1fr); } }
.stat { background: var(--panel); border: 1px solid var(--line); border-radius: 12px; padding: 12px 14px; }
.stat .k { display: block; font-size: 11px; text-transform: uppercase; letter-spacing: .6px; color: var(--muted); font-weight: 700; }
.stat .v { display: block; font-size: 26px; font-weight: 800; margin: 2px 0; }
.stat .v.ok { color: var(--accent); }
.stat .v.warn { color: var(--warn); }
.stat .v.bad { color: var(--bad); }
.stat .s { display: block; font-size: 12px; color: var(--muted); }

.two-col { display: grid; gap: 12px; grid-template-columns: 1fr; margin-top: 12px; }
@media (min-width: 820px) { .two-col { grid-template-columns: 1fr 1fr; } }
.panel { background: var(--panel); border: 1px solid var(--line); border-radius: 14px; padding: 16px; }
.panel ul, .md ul { margin: 6px 0 0; padding-left: 20px; }
.panel li, .md li { margin: 4px 0; }
.fails li { color: #fecaca; }
.sha { margin: 10px 0 6px; color: var(--muted); }
.steps li { margin: 6px 0; }

table { width: 100%; border-collapse: collapse; font-size: 13.5px; }
th, td { text-align: left; padding: 7px 8px; border-bottom: 1px solid var(--line); vertical-align: top; }
th { color: var(--muted); font-size: 11px; text-transform: uppercase; letter-spacing: .5px; }
.table-wrap { overflow-x: auto; margin: 12px 0; }
.md td, .md th { padding: 7px 10px; }
.md table { background: var(--panel); }
.md { background: var(--panel); border: 1px solid var(--line); border-radius: 16px; padding: 24px 26px; margin-top: 24px; }
.md h1 { font-size: 32px; margin: 0 0 8px; letter-spacing: -.5px; color: var(--accent); }
.md h2 { font-size: 22px; margin: 28px 0 8px; padding-top: 4px; }
.md h3 { font-size: 17px; margin: 20px 0 6px; color: #dbeafe; }
.doc { max-width: 980px; }
.back { margin: 16px 0 0; font-size: 14px; }

.site-foot {
  display: flex; flex-wrap: wrap; justify-content: space-between; gap: 8px;
  padding: 18px 20px; border-top: 1px solid var(--line); color: var(--muted); font-size: 12.5px;
}
@media (max-width: 520px) { .site-head { padding: 10px 14px; } main { padding: 0 14px 30px; } .md { padding: 18px 16px; } }
"""


def build_docs():
    for src, dst, title in DOCS:
        with open(os.path.join(ROOT, "docs", src), encoding="utf-8") as f:
            body = md_to_html(f.read())
        page = PAGE.replace("{title}", title).replace("{body}", body)
        with open(os.path.join(SITE, dst), "w", encoding="utf-8") as f:
            f.write(page)


def build_index():
    with open(os.path.join(ROOT, "benchmarks", "latest.json"), encoding="utf-8") as f:
        b = json.load(f)
    a = b["allSegments"]; nb = b["nearBoundaries"]; li = b["lighting"]; ns = b["noiseAndShadow"]
    cm = b["cameraMovement"]; oc = b["occlusion"]; ac = b["autoCalibration"]["cameras"]; fv = b["multiViewFusion"]; la = b["latency"]
    rg = b["rings"]; rm = b["removal"]; md = b["multipleDarts"]; ld = b["lensDistortion"]
    removal_ok = all([rm["landedAfterThrow"] == rm["darts"], rm["removalEventsForOneRemovedDart"] == 1, rm["removedDartCorrect"], rm["activeAfterOneRemoval"] == 2, rm["extraLandingsOnRemoval"] == 0, rm["remainingScoresCorrect"], rm["allThreeRemoved"], rm["activeAfterAllRemoved"] == 0])
    pct = lambda v: f"{v * 100:.1f} %"
    vals = {
        "GENERATED_AT": b["generatedAt"][:19].replace("T", " ") + " UTC",
        "DATA_KIND": str(b["dataKind"]),
        "SCORE_ACC": pct(a["scoreAccuracy"]),
        "CORRECT": str(a["correct"]), "TOTAL": str(a["total"]), "DETECTED": str(a["detected"]),
        "MISSED": str(a["missed"]), "EXTRA": str(a["extraEvents"]),
        "MEAN_ERR": f'{a["meanTipErrorMm"]:.2f}', "MEDIAN_ERR": f'{a["medianTipErrorMm"]:.2f}', "P95_ERR": f'{a["p95TipErrorMm"]:.2f}',
        "AUTO_ACCEPTED": f'{a["autoAccepted"]} ({pct(a["autoAcceptCoverage"])})',
        "AUTO_CORRECT": f'{a["autoAcceptedCorrect"]} of {a["autoAccepted"]} were correct ({a["autoAcceptedCorrect"] / a["autoAccepted"] * 100:.1f} %)',
        "AUTO_CLS": "ok" if a["autoAcceptedCorrect"] == a["autoAccepted"] else "warn",
        "FLAGGED": str(nb["flaggedForReview"]), "NEAR_TOTAL": str(nb["total"]), "NEAR_CORRECT": str(nb["correct"]), "NEAR_WRONG": str(nb["wrongAutoAccepted"]),
        "NOISE_FALSE": str(ns["noiseOnlyFalseDarts"]), "NOISE_FRAMES": str(ns["noiseOnlyFrames"]),
        "LAT_MEAN": f'{la["meanMs"]:.2f}', "LAT_MEDIAN": f'{la["medianMs"]:.2f}', "LAT_P95": f'{la["p95Ms"]:.1f}', "LAT_CPUS": str(la["threads"]),
        "SHADOW_CORRECT": str(ns["harshShadowCorrect"]), "SHADOW_DARTS": str(ns["harshShadowDarts"]),
        "LIGHT_FALSE": str(li["falseDartsOnLightingChange"]),
        "LIGHT_DART": "yes" if (li["dartDetectedAfterLightChange"] and li["scoreCorrectAfterLightChange"]) else "no",
        "CAM_MOVED": str(cm["cameraMovedEvents"]), "CAM_ACCEPTED_MOVED": str(cm["dartsAcceptedWhileMoved"]),
        "CAM_RESTORED": str(cm["cameraRestoredEvents"]), "CAM_RESTORE_OK": "yes" if cm["scoreCorrectAfterRestore"] else "no",
        "SH_SAME": f'{cm["shiftScoreSameView"]:.3f}', "SH_DART": f'{cm["shiftScoreWithDart"]:.3f}', "SH_MOVED": f'{cm["shiftScoreMovedCamera"]:.3f}',
        "SH_THRESHOLD": f'{cm["shiftThreshold"]:.2f}',
        "CAL_Q": " / ".join(f'{c["quality"]:.2f}' for c in ac),
        "CAL_ERR": " / ".join(f'{c["maxBoardErrorMm"]:.2f}' for c in ac) + " mm",
        "OCC_OK": "yes" if oc["revealedScoreCorrect"] else "no", "OCC_RECOVERED": "yes" if oc["revealedReportedAsRecovered"] else "no",
        "FUSION_SINGLE": f'{fv["errorSingleViewMeanMm"]:.2f}', "FUSION_FUSED": f'{fv["errorFusedMm"]:.2f}',
        "FAILURES": "".join("<li>" + esc(x) + "</li>" for x in a["failures"]),
        "RINGS_CORRECT": str(rg["correct"]), "RINGS_TOTAL": str(rg["total"]), "RINGS_AUTO": str(rg["autoAccepted"]), "RINGS_AUTO_CORRECT": str(rg["autoAcceptedCorrect"]),
        "REMOVAL_OK": "all checks pass" if removal_ok else "CHECK FAILED",
        "REMOVAL_CLS": "ok" if removal_ok else "warn",
        "MULTI_CORRECT": str(md["correctDarts"]), "MULTI_TOTAL": str(md["darts"]), "MULTI_DUP": str(md["duplicates"]),
        "MULTI_CLS": "ok" if (md["correctDarts"] == md["darts"] and md["duplicates"] == 0) else "warn",
        "DIST_WITH": f'{ld["coordinateMeanErrorWithModelMm"]:.2f}', "DIST_WITHOUT": f'{ld["coordinateMeanErrorWithoutModelMm"]:.2f}',
        "APK_URL": APK_URL, "RELEASE_PAGE": RELEASE_PAGE, "APK_SHA": APK_SHA,
    }
    with open(os.path.join(ROOT, "scripts", "pages-index.template.html"), encoding="utf-8") as f:
        page = f.read()
    for k, v in vals.items():
        page = page.replace("{{" + k + "}}", v)
    assert "{{" not in page, re.findall(r"\{\{[A-Z_]+\}\}", page)
    with open(os.path.join(SITE, "index.html"), "w", encoding="utf-8") as f:
        f.write(page)


def main():
    if os.path.isdir(SITE):
        shutil.rmtree(SITE)
    os.makedirs(SITE)
    with open(os.path.join(SITE, "style.css"), "w", encoding="utf-8") as f:
        f.write(CSS)
    os.makedirs(os.path.join(SITE, "data"))
    shutil.copyfile(os.path.join(ROOT, "benchmarks", "latest.json"), os.path.join(SITE, "data", "benchmark.json"))
    build_docs()
    build_index()
    total = 0
    for name in sorted(os.listdir(SITE)):
        p = os.path.join(SITE, name)
        if os.path.isfile(p):
            total += os.path.getsize(p)
            print(f"{name:24s} {os.path.getsize(p):8d} bytes")
    print("total", total, "bytes")


if __name__ == "__main__":
    main()
