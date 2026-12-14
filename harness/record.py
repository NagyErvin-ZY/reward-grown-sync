#!/usr/bin/env python3
"""Playback recorder: every few seconds, if anything under src/ changed, store a snapshot commit of the working tree
on the hidden ref refs/playback/run. It uses its own index file, so HEAD, the real index, git status and git diff
of the agent do not change. Each commit message has the elapsed time and the newest metrics.

  kc_record.py [--every 5]
Playback:  git -C workspace log --reverse --format='%h %s' refs/playback/run
           git -C workspace diff <a> <b> -- src     or     git -C workspace worktree add /tmp/at-<h> <h>
"""
import argparse
import hashlib
import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402

REPO = str(config.WORKSPACE)
RUN = str(config.RUN)
REF = "refs/playback/run"
INDEX = f"{RUN}/playback.index"
ENV = dict(os.environ, GIT_INDEX_FILE=INDEX, GIT_AUTHOR_NAME="playback", GIT_AUTHOR_EMAIL="playback@localhost",
           GIT_COMMITTER_NAME="playback", GIT_COMMITTER_EMAIL="playback@localhost")


def git(*args):
    return subprocess.run(["git", "-C", REPO, *args], env=ENV, capture_output=True, text=True, check=True).stdout.strip()


def src_digest():
    h = hashlib.sha256()
    for d, dirs, files in os.walk(os.path.join(REPO, "src")):
        dirs.sort()
        for f in sorted(files):
            p = os.path.join(d, f)
            h.update(p.encode())
            h.update(open(p, "rb").read())
    return h.hexdigest()


def latest_metrics():
    path = f"{RUN}/evaluations.jsonl"
    if not os.path.exists(path):
        return ""
    for line in reversed(open(path).read().splitlines()):
        try:
            e = json.loads(line)
        except json.JSONDecodeError:
            continue
        a, m, q = e.get("acceptance") or {}, e.get("metrics") or {}, e.get("code_quality") or {}
        sets = a.get("sets", {})
        if not sets and not q:
            continue
        parts = [f"last eval: {e['event']}" + (f" {e.get('i')} {'kept' if e.get('keep') else 'reverted'}" if e["event"] == "loop" else "")]
        if "feedback" in sets:
            parts.append(f"feedback {sets['feedback']['checks_passed']}/{sets['feedback']['checks']}")
        if "holdout" in sets:
            parts.append(f"held-out {sets['holdout']['checks_passed']}/{sets['holdout']['checks']}")
        if m:
            parts.append(f"coverage {m.get('coverage')}% mutation {m.get('mutation')}%")
        if q:
            parts.append(f"size {q.get('size')} readability {q.get('readability')} naming {q.get('naming')} "
                         f"loud {q.get('loud_failures')} classes {q.get('class_count')}")
        return " | ".join(parts)
    return ""


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--every", type=float, default=5)
    a = ap.parse_args()
    start = json.load(open(f"{RUN}/start.json"))["t"] if os.path.exists(f"{RUN}/start.json") else time.time()
    last = None
    while True:
        dg = src_digest()
        if dg != last:
            last = dg
            git("read-tree", "HEAD")
            git("add", "-A", "src")
            tree = git("write-tree")
            parent = subprocess.run(["git", "-C", REPO, "rev-parse", "--verify", "-q", REF], capture_output=True,
                                    text=True).stdout.strip()
            msg = f"t+{(time.time() - start) / 60:.1f} min | {latest_metrics()}"
            args = ["commit-tree", tree, "-m", msg] + (["-p", parent] if parent else ["-p", git("rev-parse", "HEAD")])
            commit = git(*args)
            git("update-ref", REF, commit)
        time.sleep(a.every)


if __name__ == "__main__":
    main()
