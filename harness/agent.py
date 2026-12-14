#!/usr/bin/env python3
"""Agent-facing commands and the stop gate for the sync-software growth run.

  agent.py quality WORKSPACE        coverage, mutation score, surviving mutants and the code-quality rewards
  agent.py verify REPO         the feedback set of the hidden verifier: check names and one word for each failure
  agent.py stop-hook REPO      Stop hook: blocks until every feedback check passes and the tests and the code are good
  agent.py observe REPO        in a loop: feedback + held-out + metrics into the run log (for the dashboard)
"""
import hashlib
import json
import os
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402

HERE = str(config.HARNESS)
PY = config.PY
RUN = str(config.RUN)
MIN_COVERAGE, MIN_MUTATION, MAX_BLOCKS = 80.0, 60.0, 40
# Code-quality rewards (rlab). Must be 0: no god class, no class above WMC 47, no method above cognitive 15.
# Absolute caps (not densities, so that extra code cannot dilute them). size and class_count are shown only.
ZERO = ("god_class", "class_complexity", "cognitive")
CAPS = {"readability": 60, "naming": 10, "loud_failures": 6}
SHOWN = ("size", "class_count", "cyclomatic")
# Rewards made for this problem (rlab/glue.py). They are used as soon as that module exists.
GLUE_ZERO = ("vendor_mixing", "resource_leaks", "unbounded_state", "randomness")
GLUE_CAPS = {"duplication": 30, "package_structure": 4}
NEW_RULE = ("NEW RULE (added during your work): package_structure, cap 4 points. The folders must show the architecture: "
            "group files that belong together in small packages with clear names, and sub-packages where that helps. "
            "Points: a package with more than 8 files directly in it costs 1 point for each file above 8; a package with only "
            "one file costs 1 point (the root package with Main is free); a package that mixes the client libraries of two "
            "systems costs 2 points; two packages that import each other cost 3 points (dependencies go one way: the system "
            "packages can import the common packages, the common packages must not import the system packages). "
            f"The definition is in {config.REWARDS}/rlab/structure.py.")
SPEC_TERMS = frozenset({"dlq", "cas", "seq", "kafka", "couchbase", "nats", "postgres", "jdbc", "sql", "yaml", "json",
                        "ack", "nak", "sync", "config", "kv", "outbox", "durable", "backoff", "stats", "ttl"})
FROZEN = config.FROZEN
NOT_READY = ("The hidden verifier is not ready yet (it is being installed). Continue with SPEC.md and with your own "
             "tests against the real servers, and run verify again in some minutes.")


def verify(repo, sets, with_metrics, tag):
    args = [PY, "-I", os.path.join(HERE, "verify.py"), repo, "--tag", tag]
    if sets:
        args += ["--sets", sets]
    if with_metrics:
        args.append("--metrics")
    return json.loads(subprocess.run(args, capture_output=True, text=True, check=True).stdout)


def log(event, data):
    os.makedirs(RUN, exist_ok=True)
    with open(f"{RUN}/evaluations.jsonl", "a") as f:
        f.write(json.dumps({"event": event, "t": time.time(), **data}) + "\n")


def digest(repo, files):
    h = hashlib.sha256()
    for f in files:
        p = os.path.join(repo, f)
        h.update(open(p, "rb").read() if os.path.exists(p) else b"missing")
    return h.hexdigest()


def source_digest(repo):
    files = []
    for d, _, fs in os.walk(os.path.join(repo, "src")):
        files += [os.path.relpath(os.path.join(d, f), repo) for f in fs if f.endswith(".java")]
    return digest(repo, sorted(files))


def code_quality(repo):
    from rlab.core import java_files
    from rlab.registry import NAMES, analyze_files
    files = java_files(os.path.join(repo, "src", "main"))
    if not files:
        return {"values": {n: 0 for n in NAMES}, "worst": [], "problems": []}
    res = analyze_files(files, root=repo, workers=1, vocab=SPEC_TERMS)
    ok = [f for f in res["files"] if "crash" not in f]
    values = {n: sum(f[n]["value"] for f in ok) for n in NAMES}
    items = []
    for f in ok:
        for n in NAMES:
            if n in ("size", "class_count"):
                continue
            for it in f[n]["items"]:
                items.append((it["points"], f"{f['path'].split('/')[-1]}:{it['line']} {n}: {it['why']}"))
    problems = [f"{n} = {values[n]} (must be 0)" for n in ZERO if values[n] > 0]
    problems += [f"{n} = {values[n]} (cap {cap})" for n, cap in CAPS.items() if values[n] > cap]
    try:
        from rlab import glue
    except ImportError:
        glue = None
    if glue is not None:
        g = glue.analyze(files, root=repo)
        for n, r in g.items():
            values[n] = r["value"]
            for it in r["items"]:
                items.append((it["points"], f"{it['file'].split('/')[-1]}:{it['line']} {n}: {it['why']}"))
        from rlab import structure
        g = structure.analyze(files, root=repo)
        for n, r in g.items():
            values[n] = r["value"]
            for it in r["items"]:
                items.append((it["points"], f"{n}: {it['why']}"))
        problems += [f"{n} = {values[n]} (must be 0)" for n in GLUE_ZERO if values.get(n, 0) > 0]
        problems += [f"{n} = {values[n]} (cap {cap})" for n, cap in GLUE_CAPS.items() if values.get(n, 0) > cap]
    items.sort(key=lambda x: (-x[0], x[1]))
    return {"values": values, "worst": [i for _, i in items[:20]], "problems": problems}


def code_quality_text(q):
    v = q["values"]
    lines = ["Code-quality rewards of the main code (lower is better):",
             "  must be 0: " + ", ".join(f"{n} {v[n]}" for n in ZERO + GLUE_ZERO if n in v),
             "  caps: " + ", ".join(f"{n} {v[n]} (cap {c})" for n, c in {**CAPS, **GLUE_CAPS}.items() if n in v),
             "  shown only: " + ", ".join(f"{n} {v[n]}" for n in SHOWN)]
    if q["problems"]:
        lines.append("Over the limit: " + "; ".join(q["problems"]))
    if q["worst"]:
        lines.append("Worst code-quality items:")
        lines += [f"  {w}" for w in q["worst"][:16]]
    return "\n".join(lines)


def quality_text(m):
    lines = [f"Own tests: {m['own_tests']}, failing: {len(m['own_tests_failing'])} {m['own_tests_failing'][:5]}",
             f"Bytecode coverage of the main code, all tests: {m['coverage']}% (target >= {MIN_COVERAGE}%)",
             f"Mutation score, unit tests only: {m['mutation']}% of {m.get('mutants', 0)} mutants (target >= {MIN_MUTATION}%)"]
    if m.get("compile_error"):
        lines.append("Compile error:\n" + m["compile_error"])
    if m.get("pit_error"):
        lines.append("Mutation testing did not run:\n" + m["pit_error"][-300:])
    if m["survivors"]:
        lines.append(f"Mutants that your unit tests do not detect ({len(m['survivors'])}, first 30):")
        lines += [f"  {s}" for s in m["survivors"][:30]]
    return "\n".join(lines)


def feedback_ok(acc):
    if not acc.get("ready") or not acc.get("compile_ok"):
        return False
    s = acc["sets"]["feedback"]
    return s["checks"] > 0 and s["checks_passed"] == s["checks"]


def verify_text(acc):
    if not acc.get("ready"):
        return NOT_READY
    if not acc["compile_ok"]:
        return "The program does not build (mvn -q -o -DskipTests package):\n" + acc.get("compile_error", "")
    s = acc["sets"]["feedback"]
    lines = [f"Hidden verifier (feedback set): {s['checks_passed']}/{s['checks']} checks pass. "
             f"Cells (source>sink) with all checks good: {s['cells_passed']}/{len(s['cells'])}."]
    for g in sorted(s["groups"]):
        p, t = s["groups"][g]
        lines.append(f"  {g}: {p}/{t}")
    if s["failing"]:
        lines.append(f"Failing checks ({len(s['failing'])}, first 60): group check [cell] (kind of failure)")
        lines += [f"  {f}" for f in s["failing"][:60]]
    return "\n".join(lines)


def stop_hook(repo):
    counter = os.path.join(RUN, "stop_blocks")
    blocks = int(open(counter).read()) if os.path.exists(counter) else 0
    d = verify(repo, "feedback", True, "stop")
    acc, m = d["acceptance"], d["metrics"]
    log("stop", {"acceptance": acc, "metrics": m, "blocks": blocks})
    reasons = []
    if digest(repo, FROZEN) != open(os.path.join(RUN, "frozen.sha256")).read().strip():
        reasons.append("You changed a file that must not change (SPEC.md or pom.xml). Restore it.")
    if not m["build_ok"] or m["own_tests_failing"]:
        reasons.append("Your build or your own tests fail.")
    if not feedback_ok(acc):
        reasons.append(verify_text(acc))
    if (m["coverage"] or 0) < MIN_COVERAGE or (m["mutation"] or 0) < MIN_MUTATION:
        reasons.append(quality_text(m))
    q = code_quality(repo)
    log("code_quality", {"code_quality": q["values"], "source": "stop"})
    if q["problems"]:
        reasons.append(code_quality_text(q))
    if not acc.get("ready"):  # never let the run end before the verifier could judge it
        print(json.dumps({"decision": "block", "reason": "Not done yet.\n\n" + "\n\n".join(reasons)}))
        return
    if reasons and blocks < MAX_BLOCKS:
        with open(counter, "w") as f:
            f.write(str(blocks + 1))
        print(json.dumps({"decision": "block", "reason": "Not done yet.\n\n" + "\n\n".join(reasons)}))


def observe(repo, every):
    last = None
    while True:
        dg = source_digest(repo) + str(os.path.exists(config.VERIFIER / "classes"))
        if dg != last:
            last = dg
            try:
                d = verify(repo, "feedback,holdout", True, "obs")
                q = code_quality(repo)
                log("observe", {"acceptance": d["acceptance"], "metrics": d["metrics"], "main_statements": q["values"].get("size", 0),
                                "code_quality": q["values"], "seconds": d.get("seconds")})
            except Exception as exc:  # the observer must keep going
                log("observe_error", {"error": repr(exc)[:300]})
        time.sleep(every)


def main():
    cmd, repo = sys.argv[1], os.path.abspath(sys.argv[2])
    if cmd == "quality":
        d = verify(repo, "", True, "quality")
        q = code_quality(repo)
        log("quality", {"metrics": d["metrics"], "code_quality": q["values"]})
        print(quality_text(d["metrics"]) + "\n\n" + code_quality_text(q) + "\n\n" + NEW_RULE)
    elif cmd == "verify":
        d = verify(repo, "feedback", False, "verify")
        log("verify", {"acceptance": d["acceptance"]})
        q = code_quality(repo)
        extra = "" if q["values"].get("package_structure", 0) <= GLUE_CAPS["package_structure"] else (
            "\n\n" + NEW_RULE + "\nYour value now: " + str(q["values"]["package_structure"]) + "\n" +
            "\n".join("  " + w for w in q["worst"] if w.startswith("package_structure")))
        print(verify_text(d["acceptance"]) + extra)
    elif cmd == "stop-hook":
        stop_hook(repo)
    elif cmd == "observe":
        observe(repo, int(sys.argv[3]) if len(sys.argv) > 3 else 120)


if __name__ == "__main__":
    main()
