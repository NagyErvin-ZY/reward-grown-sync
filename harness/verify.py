#!/usr/bin/env python3
"""Verifier and test-quality metrics for the sync-software experiment. The program is a black box.

  verify.py WORKSPACE [--sets feedback,holdout] [--metrics] [--tag name]

Acceptance: copies REPO to a scratch directory, builds the program there, and runs the hidden verifier
(a separate Java program) against it. The verifier writes events into the real servers, starts the built
program as a real process, kills it, starts it again and reads the real sinks. It writes one JSON line for
each check: {"set", "group", "check", "cell", "pass", "kind"}.
Metrics (on the agent's own tests): bytecode coverage of the main code (JaCoCo, all tests) and mutation
score (PIT, unit tests only), plus the mutants that survived.
Prints one JSON object.
"""
import argparse
import csv
import glob
import json
import os
import re
import shutil
import signal
import subprocess
import sys
import tempfile
import time
import xml.etree.ElementTree as ET
from concurrent.futures import ThreadPoolExecutor

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402

VERIFIER = str(config.VERIFIER)
SCRATCH = str(config.SNAPSHOTS)
MAIN = "dev.rewardlab.syncsoftware.verifier.VerifierMain"
AGENT_TMP = str(config.AGENT_TMP)
MVN = ["mvn", "-B", "-q", "-o"]
# every command that runs code of the agent goes through a sandbox: this computer's experiment servers only, no
# writes outside the copy, no reads of the home folder
ENV = dict(os.environ, JAVA_HOME=config.JAVA_HOME,
           JAVA_TOOL_OPTIONS=f"-Djava.net.preferIPv4Stack=true -Djava.io.tmpdir={AGENT_TMP} -XX:-UsePerfData")


def sandboxed(profile, cmd, cwd, timeout):
    """Runs cmd under the sandbox profile in its own process group and leaves no process behind."""
    os.makedirs(AGENT_TMP, exist_ok=True)
    proc = subprocess.Popen(["/usr/bin/sandbox-exec", "-f", str(config.RUN / f"{profile}.sb"), *cmd], cwd=cwd, env=ENV,
                            stdin=subprocess.DEVNULL, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True,
                            errors="replace", start_new_session=True)
    try:
        out, err = proc.communicate(timeout=timeout)
        return subprocess.CompletedProcess(cmd, proc.returncode, out, err)
    finally:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass


def snapshot(repo, tag):
    os.makedirs(SCRATCH, exist_ok=True)
    dst = tempfile.mkdtemp(prefix=f"{tag}-", dir=SCRATCH)
    subprocess.run(["rsync", "-a", "--exclude", "target", "--exclude", ".git", "--exclude", ".claude",
                    f"{repo}/", f"{dst}/"], check=True)
    return dst


def surefire(dirpath):
    out = {}
    for f in glob.glob(f"{dirpath}/target/surefire-reports/TEST-*.xml"):
        for tc in ET.parse(f).getroot().iter("testcase"):
            bad = tc.find("failure") if tc.find("failure") is not None else tc.find("error")
            name = f"{tc.get('classname').split('.')[-1]}.{tc.get('name')}"
            out[name] = "pass" if bad is None and tc.find("skipped") is None else (
                "skipped" if bad is None else (bad.get("type") or "failure").split(".")[-1])
    return out


def compile_error(text):
    lines = [ln for ln in text.splitlines() if "ERROR" in ln and (".java" in ln or "COMPILATION" in ln)]
    out = [re.sub(r"/\S*/scratchpad/ss/[^/]+/", "", ln) for ln in lines]
    return "\n".join(dict.fromkeys(out[:12]))


def summarize(rows):
    groups, cells = {}, {}
    for r in rows:
        g = groups.setdefault(r["group"], [0, 0])
        g[0] += bool(r["pass"])
        g[1] += 1
        if r.get("cell"):
            c = cells.setdefault(r["cell"], [0, 0])
            c[0] += bool(r["pass"])
            c[1] += 1
    failing = [f"{r['group']} {r['check']}" + (f" [{r['cell']}]" if r.get("cell") else "") + f" ({r.get('kind') or 'fail'})"
               for r in rows if not r["pass"]]
    return {"checks": len(rows), "checks_passed": sum(bool(r["pass"]) for r in rows),
            "groups": groups, "groups_passed": sum(1 for p, t in groups.values() if p == t),
            "cells": cells, "cells_passed": sum(1 for p, t in cells.values() if p == t),
            "failing": failing, "rows": [[r["group"], r["check"], r.get("cell") or "", bool(r["pass"]), r.get("kind") or ""] for r in rows]}


def acceptance(repo, sets, tag):
    if not os.path.exists(f"{VERIFIER}/classes"):
        return {"ready": False}
    d = snapshot(repo, f"{tag}-acc")
    try:
        r = sandboxed("agent", MVN + ["-Dmaven.test.skip=true", "-Djacoco.skip=true", "package"], d, 600)
        if r.returncode != 0 or not os.path.exists(f"{d}/target/classes/dev/rewardlab/syncsoftware/Main.class"):
            return {"ready": True, "compile_ok": False,
                    "compile_error": compile_error(r.stdout + r.stderr) or "dev.rewardlab.syncsoftware.Main does not exist"}
        out = {"ready": True, "compile_ok": True, "sets": {}}
        for s in sets:
            res = f"{d}/results-{s}.jsonl"
            try:
                sandboxed("verify", [os.path.join(config.JAVA_HOME, "bin", "java"), "-Xmx1g", "-cp", f"{VERIFIER}/classes:{VERIFIER}/lib/*", MAIN, "--set", s,
                                     "--software-cp", f"{d}/target/classes:{d}/target/lib/*", "--out", res,
                                     "--work", f"{d}/work-{s}", "--parallel", "10"], d, 2400)
            except subprocess.TimeoutExpired:
                pass
            rows = []
            if os.path.exists(res):
                for line in open(res):
                    try:
                        rows.append(json.loads(line))
                    except ValueError:
                        continue
            out["sets"][s] = summarize(rows)
        return out
    finally:
        subprocess.run(["pkill", "-9", "-f", f"{d}/target/classes"], capture_output=True)  # no program copy stays alive
        shutil.rmtree(d, ignore_errors=True)


def mutation(d):
    """PIT with the unit tests only (the pom leaves the *IT classes out). It does not wait for the slow full test run."""
    out = {"mutation": None, "survivors": []}
    p = sandboxed("pit", MVN + ["test-compile", "org.pitest:pitest-maven:mutationCoverage", "-Djacoco.skip=true",
                                "-DskipFailingTests=true"], d, 1800)
    mx = f"{d}/target/pit-reports/mutations.xml"
    if os.path.exists(mx):
        muts = list(ET.parse(mx).getroot().iter("mutation"))
        detected = sum(1 for m in muts if m.get("detected") == "true")
        out["mutation"] = round(100 * detected / len(muts), 1) if muts else None
        out["mutants"] = len(muts)
        out["mutants_survived"] = len(muts) - detected
        out["survivors"] = [
            f"{m.findtext('sourceFile')}:{m.findtext('lineNumber')} {m.get('status')}: {m.findtext('description')}"
            for m in muts if m.get("detected") != "true"]
    else:
        out["pit_error"] = (p.stdout + p.stderr)[-600:]
    return out


def metrics(repo, tag):
    d = snapshot(repo, f"{tag}-met")
    d2 = snapshot(repo, f"{tag}-pit")
    try:
        with ThreadPoolExecutor(1) as ex:
            fut = ex.submit(mutation, d2)
            try:
                r = sandboxed("agent", MVN + ["test", "-Dmaven.test.failure.ignore=true"], d, 1500)
                code, text = r.returncode, r.stdout + r.stderr
            except subprocess.TimeoutExpired:
                code, text = 1, ""
            tests = surefire(d)
            out = {"own_tests": len(tests), "own_tests_failing": [k for k, v in tests.items() if v != "pass"],
                   "build_ok": code == 0 and bool(tests) and all(v == "pass" for v in tests.values()), "coverage": None}
            if code != 0 and not tests:
                out["compile_error"] = compile_error(text) or "the tests ran for more than 25 minutes"
            rep = f"{d}/target/site/jacoco/jacoco.csv"
            if os.path.exists(rep):
                missed = covered = 0
                for row in csv.DictReader(open(rep)):
                    missed += int(row["INSTRUCTION_MISSED"])
                    covered += int(row["INSTRUCTION_COVERED"])
                out["coverage"] = round(100 * covered / (missed + covered), 1) if missed + covered else None
                out["instructions"], out["instructions_missed"] = missed + covered, missed
            try:
                out.update(fut.result())
            except Exception as exc:
                out.update({"mutation": None, "survivors": [], "pit_error": repr(exc)[:300]})
        return out
    finally:
        shutil.rmtree(d, ignore_errors=True)
        shutil.rmtree(d2, ignore_errors=True)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("repo")
    ap.add_argument("--sets", default="")
    ap.add_argument("--metrics", action="store_true")
    ap.add_argument("--tag", default="run")
    a = ap.parse_args()
    sets = [s for s in a.sets.split(",") if s]
    t0 = time.time()
    with ThreadPoolExecutor(2) as ex:
        fa = ex.submit(acceptance, a.repo, sets, a.tag) if sets else None
        fm = ex.submit(metrics, a.repo, a.tag) if a.metrics else None
        out = {"t": t0}
        if fa:
            out["acceptance"] = fa.result()
        if fm:
            out["metrics"] = fm.result()
    out["seconds"] = round(time.time() - t0, 1)
    print(json.dumps(out))


if __name__ == "__main__":
    main()
