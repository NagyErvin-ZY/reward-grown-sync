#!/usr/bin/env python3
"""Draws the charts in charts/ from the files in data/.   python harness/charts.py"""
import csv
import json
import time
from pathlib import Path

import matplotlib
matplotlib.use("Agg")
import matplotlib.dates as mdates  # noqa: E402
import matplotlib.pyplot as plt  # noqa: E402
from datetime import datetime  # noqa: E402

ROOT = Path(__file__).resolve().parent.parent
DATA, OUT = ROOT / "data", ROOT / "charts"
SURFACE, TEXT, MUTED, GRID = "#191919", "#efefef", "#9c9c9c", "#333333"
BLUE, ORANGE, GREEN, PURPLE = "#338ced", "#e76624", "#00a888", "#9887ef"

plt.rcParams.update({
    "figure.facecolor": SURFACE, "axes.facecolor": SURFACE, "savefig.facecolor": SURFACE, "text.color": TEXT,
    "axes.labelcolor": MUTED, "xtick.color": MUTED, "ytick.color": MUTED, "axes.edgecolor": GRID,
    "grid.color": GRID, "grid.linewidth": 0.7, "axes.grid": True, "axes.grid.axis": "y",
    "axes.spines.top": False, "axes.spines.right": False, "axes.spines.left": False,
    "font.size": 10.5, "axes.titlesize": 12, "axes.titleweight": "bold", "axes.titlelocation": "left",
    "legend.frameon": False, "ytick.major.size": 0, "font.family": ["Helvetica Neue", "Helvetica", "DejaVu Sans"],
})

EVENTS = json.loads((DATA / "events.json").read_text())
EVALS = [json.loads(line) for line in (DATA / "evaluations.jsonl").read_text().splitlines() if line]
TRAJ = list(csv.DictReader((DATA / "trajectory.csv").open()))
when = datetime.fromtimestamp


def time_axis(ax):
    ax.xaxis.set_major_locator(mdates.HourLocator(interval=1))
    ax.xaxis.set_major_formatter(mdates.DateFormatter("%H:%M"))
    ax.set_xlim(when(EVENTS["run_start"] - 300), when(EVENTS["run_stopped"] + 900))


def mark(ax, events, height=0.97):
    """A thin vertical line for each intervention, with its number. The numbers are explained in the README."""
    for n, name in events:
        ax.axvline(when(EVENTS[name]), color=MUTED, linewidth=0.8, linestyle=(0, (2, 3)), zorder=1)
        ax.text(when(EVENTS[name] + 260), height, str(n), transform=ax.get_xaxis_transform(), color=MUTED, fontsize=9, va="top")


ALL_MARKS = [(1, "package_structure_rule"), (2, "harder_crash_test"), (3, "sandboxed_loop_start"),
             (4, "verifier_defect_fixed"), (5, "coverage_removed_from_score")]


def end_label(ax, x, y, text, color, dy=0):
    ax.annotate(text, (x, y), xytext=(7, dy), textcoords="offset points", color=color, va="center", fontsize=10,
                fontweight="bold", annotation_clip=False)


def save(fig, name):
    fig.savefig(OUT / name, dpi=170, bbox_inches="tight", pad_inches=0.25)
    plt.close(fig)
    print("charts/" + name)


def states():
    """Measurements of the current program: the observer and the stop gate in the first run, the kept state in the loop."""
    return [d for d in EVALS if d["event"] in ("observe", "stop", "loop")]


def verifier():
    fig, ax = plt.subplots(figsize=(11, 4.2))
    for key, label, color, marker in (("feedback", "feedback set", BLUE, "o"), ("holdout", "held-out set (never shown)", ORANGE, "s")):
        pts = []
        for d in states():
            s = ((d.get("acceptance") or {}).get("sets") or {}).get(key)
            if s:
                pts.append((when(d["t"]), s["checks"] - s["checks_passed"], s["checks"]))
        ax.plot([p[0] for p in pts], [p[1] for p in pts], color=color, linewidth=2, marker=marker, markersize=5,
                drawstyle="steps-post", label=label, zorder=3)
        end_label(ax, pts[-1][0], pts[-1][1], f"0 of {pts[-1][2]}", color, dy=9 if key == "feedback" else 22)
    time_axis(ax)
    mark(ax, ALL_MARKS)
    ax.set_ylim(-1, 48)
    ax.set_title("Hidden verifier: checks that FAIL (real servers, real process, kill -9)")
    ax.legend(loc="upper right")
    save(fig, "verifier.png")


def tests():
    fig, (top, bottom) = plt.subplots(2, 1, figsize=(11, 6.2), sharex=True, gridspec_kw={"height_ratios": [1.6, 1]})
    rows = [(when(d["t"]), d["metrics"]) for d in states() if (d.get("metrics") or {}).get("own_tests")
            and d["metrics"].get("mutation") is not None and d["metrics"].get("coverage") is not None]
    for key, label, color, marker in (("coverage", "bytecode coverage (all tests)", BLUE, "o"),
                                      ("mutation", "mutation score (unit tests)", ORANGE, "s")):
        ys = [m[key] for _, m in rows]
        top.plot([t for t, _ in rows], ys, color=color, linewidth=2, marker=marker, markersize=5, label=label)
        end_label(top, rows[-1][0], ys[-1], f"{ys[-1]}%", color, dy=8 if key == "coverage" else -8)
    top.set_ylim(40, 103)
    top.set_title("Tests that Haiku wrote")
    top.legend(loc="lower right")
    mark(top, ALL_MARKS)
    all_rows = [(when(d["t"]), d["metrics"]["own_tests"]) for d in states() if (d.get("metrics") or {}).get("own_tests")]
    bottom.plot([t for t, _ in all_rows], [n for _, n in all_rows], color=GREEN, linewidth=2, marker="o", markersize=4)
    end_label(bottom, all_rows[-1][0], all_rows[-1][1], f"{all_rows[-1][1]} tests", GREEN)
    bottom.set_ylim(0, None)
    bottom.set_title("Number of tests")
    time_axis(bottom)
    fig.tight_layout()
    save(fig, "tests.png")


def code_series(column):
    """Each snapshot of the first run (every change on disk), then only the states that the loop kept."""
    start = EVENTS["sandboxed_loop_start"]
    first = [(int(r["unix_time"]), int(r[column])) for r in TRAJ if r["kind"] == "snapshot" and int(r["unix_time"]) < start]
    kept = [(int(r["unix_time"]), int(r[column])) for r in TRAJ if r["kind"] == "kept" and int(r["unix_time"]) >= start - 1200]
    pts = sorted(first + kept) + [(EVENTS["run_stopped"], kept[-1][1])]
    return [when(t) for t, _ in pts], [v for _, v in pts]


def code():
    fig, (top, bottom) = plt.subplots(2, 1, figsize=(11, 6), sharex=True)
    for ax, column, title, color in ((top, "size", "Main code: statements and declarations", BLUE),
                                     (bottom, "class_count", "Main code: classes", GREEN)):
        x, y = code_series(column)
        ax.plot(x, y, color=color, linewidth=2, drawstyle="steps-post")
        end_label(ax, x[-1], y[-1], f"{y[-1]:,}", color)
        ax.set_title(title)
        ax.set_ylim(0, max(y) * 1.12)
        mark(ax, ALL_MARKS)
    time_axis(bottom)
    fig.tight_layout()
    save(fig, "code.png")


def rewards():
    items = [("package_structure", "package structure (rule injected at 1)", 4), ("duplication", "duplicated statements", 30),
             ("loud_failures", "failures that are not loud", 6), ("naming", "naming points", 10),
             ("readability", "readability points", 60)]
    fig, axes = plt.subplots(len(items), 1, figsize=(11, 9.6), sharex=True)
    for ax, (column, title, cap) in zip(axes, items):
        x, y = code_series(column)
        ax.plot(x, y, color=ORANGE, linewidth=1.8, drawstyle="steps-post")
        ax.axhline(cap, color=PURPLE, linewidth=1, linestyle=(0, (5, 4)))
        ax.text(when(EVENTS["run_stopped"] + 960), cap, f"cap {cap}", color=PURPLE, fontsize=9, va="center")
        end_label(ax, x[-1], y[-1], str(y[-1]), ORANGE, dy=-2 if cap > y[-1] * 2 else -9)
        ax.set_title(title, fontsize=11)
        ax.set_ylim(0, max(max(y), cap) * 1.18 + 0.5)
        mark(ax, [ALL_MARKS[0], ALL_MARKS[2]])
    time_axis(axes[-1])
    fig.suptitle("Deterministic code rewards over time (losses: lower is better)", x=0.01, ha="left", fontweight="bold")
    fig.tight_layout()
    save(fig, "rewards.png")


def score():
    den = json.loads((DATA / "score_denominators.json").read_text())
    j = lambda v: sum((v.get(k) or 0) / max(d, 1) for k, d in den.items()) / len(den)
    loops = [d for d in EVALS if d["event"] == "loop" and "corrected" not in d.get("reason", "")]
    xs, ys = [d["i"] for d in loops], [j(d["code_quality"]) for d in loops]
    fig, ax = plt.subplots(figsize=(11, 4.2))
    ax.plot(xs, ys, color=BLUE, linewidth=2, drawstyle="steps-post", zorder=2)
    kept = [(x, y) for x, y, d in zip(xs, ys, loops) if d["keep"]]
    gone = [(x, y) for x, y, d in zip(xs, ys, loops) if not d["keep"]]
    ax.plot(*zip(*kept), "o", color=BLUE, markersize=6, label="change kept", zorder=3)
    ax.plot(*zip(*gone), "x", color=ORANGE, markersize=7, markeredgewidth=2, label="change removed", zorder=3)
    end_label(ax, xs[-1], ys[-1], f"{ys[-1]:.3f}", BLUE)
    ax.set_xlabel("iteration of the keep-or-revert loop (2 and 7 were stopped by hand)")
    ax.set_xticks(range(0, max(xs) + 1, 2))
    ax.set_ylim(0, max(ys) * 1.12)
    ax.set_title("Score J of the kept program (mean of 8 losses, lower is better)")
    ax.legend(loc="upper right")
    save(fig, "score.png")


if __name__ == "__main__":
    OUT.mkdir(exist_ok=True)
    verifier()
    tests()
    code()
    rewards()
    score()
