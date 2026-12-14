#!/usr/bin/env python3
"""Score Java code with the reward set. Deterministic, syntax only.

  score.py repo <dir> [--tests] [--top N] [--json FILE]     score a codebase
  score.py files <file.java>...                             score files (one vector for each file)
  score.py compare <before_dir> <after_dir> [--files F...]  reward deltas (the agent loop uses this)

All rewards: lower is better. The vocabulary for the naming reward comes from the first codebase given.
"""
import argparse
import json
import os
import sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from rlab.objective import J  # noqa: E402
from rlab.registry import NAMES, UNITS, analyze_files, analyze_repo, top_items, totals  # noqa: E402


def _print_totals(label, t):
    k = t["size"] / 1000 or 1
    print(f"\n{label}: {t['files']} files, {t['size']} statements, {t['code_lines']} code lines, "
          f"{t['parse_errors']} with parse errors, {t['crashed']} crashed")
    print(f"{'reward':18} {'value':>10} {'per 1k stmt':>12}  unit")
    for n in NAMES:
        print(f"{n:18} {t[n]:>10} {t[n] / k:>12.2f}  {UNITS[n]}")


def cmd_repo(a):
    res = analyze_repo(a.dir, include_tests=a.tests)
    t = totals(res["files"])
    _print_totals(os.path.basename(os.path.abspath(a.dir)), t)
    print(f"time: {res['seconds']:.2f} s")
    if a.top:
        for n in NAMES:
            if n in ("size", "class_count"):
                continue
            print(f"\n-- worst for {n}")
            for it in top_items(res["files"], n, a.top):
                print(f"  {it['points']:>4}  {it['file']}:{it['line']}  {it['why']}")
    if a.json:
        with open(a.json, "w") as f:
            json.dump({"totals": t, "files": res["files"], "vocab": sorted(res["vocab"])}, f)


def cmd_files(a):
    res = analyze_files(a.paths, workers=1)
    for r in res["files"]:
        print(json.dumps({"file": r["path"], **{n: r[n]["value"] for n in NAMES}} if "crash" not in r else r))


def cmd_compare(a):
    before = analyze_repo(a.before)
    after = analyze_repo(a.after, vocab=before["vocab"])
    tb, ta = totals(before["files"]), totals(after["files"])
    print(f"{'reward':18} {'before':>10} {'after':>10} {'delta':>8}")
    for n in NAMES + ["code_lines"]:
        d = ta[n] - tb[n]
        print(f"{n:18} {tb[n]:>10} {ta[n]:>10} {d:>+8}")
    print(f"parse errors: {tb['parse_errors']} -> {ta['parse_errors']}")
    print(f"combined J (baseline = before): 1.0 -> {J(ta, tb):.4f}")


def main():
    ap = argparse.ArgumentParser()
    sub = ap.add_subparsers(dest="cmd", required=True)
    r = sub.add_parser("repo")
    r.add_argument("dir")
    r.add_argument("--tests", action="store_true")
    r.add_argument("--top", type=int, default=0)
    r.add_argument("--json")
    f = sub.add_parser("files")
    f.add_argument("paths", nargs="+")
    c = sub.add_parser("compare")
    c.add_argument("before")
    c.add_argument("after")
    a = ap.parse_args()
    {"repo": cmd_repo, "files": cmd_files, "compare": cmd_compare}[a.cmd](a)


if __name__ == "__main__":
    main()
