#!/usr/bin/env python3
"""Overnight keep-or-revert loop for sync-software.

  loop.py --hours 8          (or --until <unix seconds>)

Each iteration is a fresh Claude Code session with Haiku. It can edit only the repository and run only the
sandboxed commands in run/bin. Then the harness measures, and keeps the change (git commit) or removes it
(the attempt stays in refs/attempts/iter-N). It stops at the deadline, when the file RUN/STOP exists, when the
disk is nearly full or at the cost cap.
"""
import argparse
import json
import os
import shutil
import signal
import subprocess
import sys
import time

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import config  # noqa: E402
import agent  # noqa: E402
import verify as verifier  # noqa: E402

HERE = str(config.HARNESS)
REPO = str(config.WORKSPACE)
RUN = str(config.RUN)
INFRA = str(config.INFRA)
BIN = str(config.BIN)
PY = config.PY
AGENT_TMP = str(config.AGENT_TMP)
MIN_FREE_GB, COST_CAP, ITER_BUDGET, ITER_TIMEOUT = 12, 60.0, 5.0, 1500
DEN_FIXED = {"duplication": 30, "package_structure": 8, "loud_failures": 10, "naming": 10, "readability": 60}
# coverage is not a term of J: with integration tests it changes by 1 to 2 points from run to run
DEN_START = ("size", "class_count", "mutants_survived")
ZERO = agent.ZERO + agent.GLUE_ZERO
GIT = ["git", "-C", REPO, "-c", "user.name=reward-loop", "-c", "user.email=noreply@localhost",
       "-c", "core.hooksPath=/dev/null", "-c", "core.fsmonitor=false"]
CURRENT = {"pg": None}


def say(msg):
    print(time.strftime("%H:%M:%S"), msg, flush=True)


def heartbeat(phase, i=0, **more):
    tmp = f"{RUN}/heartbeat.json.tmp"
    with open(tmp, "w") as f:
        json.dump({"t": time.time(), "at": time.strftime("%H:%M:%S"), "phase": phase, "iteration": i,
                   "pid": os.getpid(), **more}, f)
    os.replace(tmp, f"{RUN}/heartbeat.json")


def run_group(cmd, timeout, **kw):
    """Runs cmd in its own process group; nothing of it stays alive afterwards. Returns (exit code, stdout)."""
    proc = subprocess.Popen(cmd, stdin=subprocess.DEVNULL, start_new_session=True, **kw)
    CURRENT["pg"] = proc.pid
    try:
        out, _ = proc.communicate(timeout=timeout)
        return proc.returncode, out or ""
    except subprocess.TimeoutExpired:
        return None, ""
    finally:
        try:
            os.killpg(proc.pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
        CURRENT["pg"] = None


def on_signal(signum, _frame):
    if CURRENT["pg"]:
        try:
            os.killpg(CURRENT["pg"], signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
    say(f"stopped by signal {signum}")
    sys.exit(0)


def git(*args):
    return subprocess.run(GIT + list(args), capture_output=True, check=True, text=True).stdout.strip()


# ------------------------------------------------------------------ the real servers

def healthy():
    code, out = run_group([os.path.join(config.JAVA_HOME, "bin", "java"), "-cp", f"{config.SMOKE}:{config.SMOKE}/lib/*", "Smoke"], 90,
                          stdout=subprocess.PIPE, stderr=subprocess.DEVNULL, text=True)
    return out.count(" ok: ") == 4


def ensure_infra():
    for attempt in range(3):
        if healthy():
            return True
        say(f"a server does not answer; start the servers again (attempt {attempt + 1})")
        run_group([f"{INFRA}/up.sh"], 900, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
    return healthy()


# ------------------------------------------------------------------ measurement

def verify(sets, metrics, tag):
    args = [PY, "-I", os.path.join(HERE, "verify.py"), REPO, "--tag", tag]
    args += ["--sets", sets] if sets else []
    args += ["--metrics"] if metrics else []
    code, out = run_group(args, 3600, stdout=subprocess.PIPE, stderr=subprocess.PIPE, text=True)
    if code != 0:
        raise RuntimeError(f"verification failed (exit {code})")
    return json.loads(out.strip().splitlines()[-1])


def rows_of(tag, which="feedback"):
    acc = verify(which, False, tag)["acceptance"]
    if not acc.get("compile_ok"):
        return None, acc.get("compile_error", "")
    return {(r[0], r[1], r[2]): (r[3], r[4]) for r in acc["sets"][which]["rows"]}, ""


def summary_of(rows):
    return verifier.summarize([{"group": k[0], "check": k[1], "cell": k[2], "pass": v[0], "kind": v[1]}
                                for k, v in rows.items()])


def checks(tag, expected, passed_before):
    """The feedback set. A check that is lost, or a run that is not complete, gets one more run: timing noise."""
    rows, error = rows_of(tag)
    if rows is None:
        return None, error
    passed = {k for k, v in rows.items() if v[0]}
    if passed_before - passed or len(rows) < expected:
        ensure_infra()
        again, _ = rows_of(f"{tag}b")
        for k, v in (again or {}).items():
            if v[0] or k not in rows:
                rows[k] = v
    return rows, ""


def quality_values(metrics):
    q = agent.code_quality(REPO)
    values = dict(q["values"])
    values["mutants_survived"] = metrics.get("mutants_survived")
    values["instructions_missed"] = metrics.get("instructions_missed")
    return q, values


def j_score(values, den):
    keys = DEN_START + tuple(DEN_FIXED)
    return sum((values.get(k) or 0) / max(den[k], 1) for k in keys) / len(keys)


def measure(tag, expected, passed_before, max_failing=None):
    rows, error = checks(tag, expected, passed_before)
    if rows is None:
        return {"build": False, "error": error}
    failing = [k for k, v in rows.items() if not v[0]]
    out = {"build": True, "rows": rows, "failing": failing, "passed": {k for k, v in rows.items() if v[0]}}
    if max_failing is not None and len(failing) > max_failing:
        out["early"] = True  # no need to measure the rest: this change is not kept
        return out
    metrics = verify("", True, f"{tag}m")["metrics"]
    q, values = quality_values(metrics)
    out.update(metrics=metrics, quality=q, values=values, tests_failing=len(metrics["own_tests_failing"]))
    return out


def decide(cur, new, den):
    if agent.digest(REPO, agent.FROZEN) != open(f"{RUN}/frozen.sha256").read().strip():
        return False, "SPEC.md or pom.xml changed"
    if not new["build"]:
        return False, "the program does not build"
    lost, fixed = cur["passed"] - new["passed"], new["passed"] - cur["passed"]
    if len(new["failing"]) > len(cur["failing"]):
        return False, f"more checks fail ({len(cur['failing'])} -> {len(new['failing'])})"
    if lost and len(fixed) < 3 * len(lost):
        return False, f"{len(lost)} check(s) that passed fail now"
    if new.get("early"):
        return False, "checks did not get better"
    if new["values"]["mutants_survived"] is None or new["values"]["instructions_missed"] is None:
        return False, "no coverage or mutation score (the tests do not run)"
    if new["tests_failing"] > cur["tests_failing"]:
        return False, f"more own tests fail ({cur['tests_failing']} -> {new['tests_failing']})"
    if (new["metrics"].get("coverage") or 0) < (cur["metrics"].get("coverage") or 0) - 5:
        return False, "coverage fell by more than 5 points"
    worse = [n for n in ZERO if new["values"].get(n, 0) > cur["values"].get(n, 0)]
    if worse:
        return False, "must-be-0 reward went up: " + ", ".join(worse)
    j0, j1 = j_score(cur["values"], den), j_score(new["values"], den)
    if len(new["failing"]) < len(cur["failing"]):
        return True, f"failing checks {len(cur['failing'])} -> {len(new['failing'])}, J {j0:.3f} -> {j1:.3f}"
    if j1 > j0 + 0.02:
        return False, f"J went up ({j0:.3f} -> {j1:.3f})"
    if new["tests_failing"] < cur["tests_failing"]:
        return True, f"failing own tests {cur['tests_failing']} -> {new['tests_failing']}, J {j0:.3f} -> {j1:.3f}"
    if j1 < j0 - 0.001:
        return True, f"J {j0:.3f} -> {j1:.3f}"
    return False, f"J did not go down ({j0:.3f} -> {j1:.3f})"


# ------------------------------------------------------------------ the agent

FOCI = (
    ("tests", "Kill surviving mutants and cover missed code with unit tests that assert behaviour."),
    ("less code", "Remove duplication and needless code and classes; the behaviour stays the same."),
    ("clarity", "Fix loud_failures, naming, readability and design items in the main code."),
)


def focus_of(i, cur):
    if (cur["failing"] or cur["tests_failing"]) and i % 4 != 0:
        return ("correctness", "Make failing verifier checks pass, or failing tests of yours. SPEC.md says what is "
                "right: find the cause in your code, do not guess.")
    return FOCI[i % len(FOCI)]


def prompt(i, cur, den, history):
    v = cur["values"]
    name, text = focus_of(i, cur)
    failing = "\n".join(f"- {g} {c} [{cell}] ({cur['rows'][(g, c, cell)][1]})" for g, c, cell in cur["failing"][:30]) or "- none"
    tests = "\n".join(f"- {t}" for t in cur["metrics"]["own_tests_failing"][:15]) or "- none"
    surv = "\n".join(f"- {s}" for s in cur["metrics"].get("survivors", [])[:20]) or "- none"
    worst = "\n".join(f"- {w}" for w in cur["quality"]["worst"][:14]) or "- none"
    hist = "\n".join(f"- iteration {h['i']} ({h['focus']}): {'KEPT' if h['keep'] else 'REMOVED'}, {h['reason']}. "
                     f"{h['summary']}" for h in history[-8:]) or "- none yet"
    return f"""You are in an overnight improvement loop on this repository. SPEC.md is the contract: a program that
moves events between Kafka, NATS, Postgres and Couchbase from one YAML file. This is iteration {i}.

Make ONE focused improvement, then stop. Focus of this iteration: {name}. {text}

State now:
- hidden verifier, feedback set: {len(cur['passed'])} checks pass, {len(cur['failing'])} fail
{failing}
- own tests that fail: {cur['tests_failing']}
{tests}
- J = {j_score(v, den):.3f} (lower is better): size {v['size']}, classes {v['class_count']}, duplication {v.get('duplication')},
  package_structure {v.get('package_structure')}, loud_failures {v['loud_failures']}, naming {v['naming']},
  readability {v['readability']}, surviving mutants {v['mutants_survived']}
  (not in J: coverage {cur['metrics'].get('coverage')}%, mutation score {cur['metrics'].get('mutation')}%)

Surviving mutants (some):
{surv}

Worst code-quality items:
{worst}

The harness keeps your change only if no verifier check that passes now fails after it, not more of your tests
fail, god_class, class_complexity, cognitive, vendor_mixing, resource_leaks, unbounded_state and randomness do not
go up, and then: fewer checks fail, or fewer tests fail, or J goes down. Otherwise it removes the change.

Commands (all others are refused; you work in a sandbox):
- {BIN}/ss-mvn ...        Maven, offline. For example {BIN}/ss-mvn -q test -Dtest=SomeTest
- {BIN}/ss-verify         the feedback set of the verifier (some minutes)
- {BIN}/ss-quality        coverage, mutation score and code-quality items (some minutes)
- javap                   to look at library classes, for example javap -cp target/lib/jnats-2.27.0.jar io.nats.client.JetStream
The only servers that you can reach are the ones in SPEC.md section 2. SPEC.md and pom.xml do not change.
Do not use git commit, stash, reset or checkout: the harness does that.

Earlier iterations:
{hist}

A reviewer reads every kept change: make a real improvement, not a trick. No test without a real assertion.
When you are done, stop and write one or two sentences that say what you changed."""


def run_claude(i, text):
    env = dict(os.environ, JAVA_HOME=config.JAVA_HOME, BASH_DEFAULT_TIMEOUT_MS="900000", BASH_MAX_TIMEOUT_MS="900000")
    cmd = ["claude", "-p", text, "--model", config.MODEL, "--effort", config.EFFORT, "--setting-sources", "project",
           "--strict-mcp-config", "--tools", "Bash,Read,Edit,Write,Glob,Grep", "--permission-mode", "acceptEdits", "--no-session-persistence",
           "--output-format", "stream-json", "--verbose", "--max-budget-usd", str(ITER_BUDGET),
           "--allowedTools", f"Read(//{str(config.REWARDS).lstrip('/')}/rlab/**)", f"Bash({BIN}/ss-mvn:*)", f"Bash({BIN}/ss-verify:*)",
           f"Bash({BIN}/ss-quality:*)", "Bash(javap:*)", "--disallowedTools", "WebFetch", "WebSearch"]
    stream = f"{RUN}/stream.jsonl"
    with open(stream, "w") as out:
        code, _ = run_group(cmd, ITER_TIMEOUT, cwd=REPO, env=env, stdout=out, stderr=subprocess.STDOUT)
    os.makedirs(f"{RUN}/iterations", exist_ok=True)
    shutil.copy(stream, f"{RUN}/iterations/iter-{i:03d}.jsonl")
    cost, summary, finished = None, "", False
    for line in open(stream, errors="replace"):
        try:
            d = json.loads(line)
        except json.JSONDecodeError:
            continue
        if isinstance(d, dict) and d.get("type") == "result":
            finished = not d.get("is_error")
            cost = max(cost or 0, d.get("total_cost_usd") or 0)
            summary = str(d.get("result") or summary).strip()
    if cost is None:
        cost = 1.0 if code is None else 0.0  # no result line: cut off by the time limit, count an estimate
    return code, cost, finished, " ".join(summary.split())[:240]


def leftovers():
    """Programs of the experiment that a session started and left behind, and old temp files of our own."""
    subprocess.run(["pkill", "-9", "-f", "dev.rewardlab.syncsoftware.Main"], capture_output=True)
    # Maven runs of the agent (ss-mvn marks them) and their children can live in their own process groups
    rows = [line.split(None, 2) for line in subprocess.run(["ps", "-axo", "pid=,ppid=,command="], capture_output=True,
                                                          text=True).stdout.splitlines()]
    todo = [int(r[0]) for r in rows if len(r) == 3 and "-Dss.agent=1" in r[2] and "plexus-classworlds" in r[2]]
    while todo:
        pid = todo.pop()
        todo += [int(r[0]) for r in rows if int(r[1]) == pid]
        try:
            os.kill(pid, signal.SIGKILL)
        except (ProcessLookupError, PermissionError):
            pass
    old = time.time() - 3600
    for name in os.listdir(AGENT_TMP) if os.path.isdir(AGENT_TMP) else []:
        path = os.path.join(AGENT_TMP, name)
        try:
            if os.path.getmtime(path) < old:
                shutil.rmtree(path) if os.path.isdir(path) and not os.path.islink(path) else os.remove(path)
        except OSError:
            pass


# ------------------------------------------------------------------ state

def save(state):
    with open(f"{RUN}/loop_state.json.tmp", "w") as f:
        json.dump(state, f)
    os.replace(f"{RUN}/loop_state.json.tmp", f"{RUN}/loop_state.json")


def pack(cur):
    return {"rows": [[*k, *v] for k, v in cur["rows"].items()], "metrics": cur["metrics"], "quality": cur["quality"],
            "values": cur["values"], "tests_failing": cur["tests_failing"]}


def unpack(p):
    rows = {(r[0], r[1], r[2]): (r[3], r[4]) for r in p["rows"]}
    return {"build": True, "rows": rows, "failing": [k for k, v in rows.items() if not v[0]],
            "passed": {k for k, v in rows.items() if v[0]}, "metrics": p["metrics"], "quality": p["quality"],
            "values": p["values"], "tests_failing": p["tests_failing"]}


def log_event(i, cur, den, holdout, keep, reason, **more):
    sets = {"feedback": summary_of(cur["rows"])}
    if holdout:
        sets["holdout"] = holdout
    agent.log("loop", {"i": i, "keep": keep, "reason": reason, "J": round(j_score(cur["values"], den), 4),
                          "acceptance": {"ready": True, "compile_ok": True, "sets": sets}, "metrics": cur["metrics"],
                          "code_quality": cur["values"], "main_statements": cur["values"].get("size"), **more})


def holdout_of(i):
    rows, _ = rows_of(f"h{i}", "holdout")
    if rows is None:
        return None, "-"
    s = summary_of(rows)
    return s, f"{s['checks_passed']}/{s['checks']}"


def start_state():
    head = git("rev-parse", "HEAD")
    if os.path.exists(f"{RUN}/loop_state.json"):
        state = json.load(open(f"{RUN}/loop_state.json"))
        if state["rev"] == head:
            if git("status", "--porcelain"):  # the loop stopped in the middle of an iteration
                state["i"] += 1
                keep_attempt(state["i"], head)
                save(state)
            return state, unpack(state["cur"])
    say("measure the start state")
    heartbeat("baseline")
    first, _ = checks("base0", 0, set())
    expected = len(first)
    rows, _ = checks("base1", expected, {k for k, v in first.items() if v[0]})
    for k, v in first.items():
        if v[0]:
            rows[k] = v
    metrics = verify("", True, "basem")["metrics"]
    q, values = quality_values(metrics)
    cur = unpack({"rows": [[*k, *v] for k, v in rows.items()], "metrics": metrics, "quality": q, "values": values,
                  "tests_failing": len(metrics["own_tests_failing"])})
    den = {k: max(values[k] or 1, 1) for k in DEN_START} | DEN_FIXED
    state = {"rev": head, "i": 0, "den": den, "cost": 0.0, "history": [], "expected": len(rows), "cur": pack(cur)}
    save(state)
    hold, hold_text = holdout_of(0)
    log_event(0, cur, den, hold, True, "loop start")
    say(f"loop start: feedback {len(cur['passed'])}/{len(rows)}, held-out {hold_text}, coverage {metrics.get('coverage')}%, "
        f"mutation {metrics.get('mutation')}%, own tests failing {cur['tests_failing']}, size {values['size']}, J {j_score(values, den):.3f}")
    return state, cur


def keep_attempt(i, start_rev):
    """Saves a change that is not kept under refs/attempts, then goes back to the last kept state."""
    git("add", "-A")
    git("commit", "-q", "--allow-empty", "-m", f"attempt of iteration {i} (not kept)")
    git("update-ref", f"refs/attempts/iter-{i:03d}", "HEAD")
    git("reset", "-q", "--hard", start_rev)


def stop_reason(until, state):
    if os.path.exists(f"{RUN}/STOP"):
        return "the file STOP exists"
    if time.time() > until - 900:
        return "deadline"
    free = shutil.disk_usage(RUN).free / 1e9
    if free < MIN_FREE_GB:
        return f"disk nearly full ({free:.0f} GB free)"
    if state["cost"] >= COST_CAP:
        return f"cost cap ${COST_CAP}"
    return None


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument("--until", type=float)
    ap.add_argument("--hours", type=float, default=8)
    a = ap.parse_args()
    a.until = a.until or time.time() + a.hours * 3600
    signal.signal(signal.SIGTERM, on_signal)
    signal.signal(signal.SIGINT, on_signal)
    leftovers()
    if not ensure_infra():
        raise SystemExit("the servers do not start")
    state, cur = start_state()
    den, waits = state["den"], 0
    while True:
        why = stop_reason(a.until, state)
        if why:
            break
        i = state["i"] + 1
        if not ensure_infra():
            say("the servers do not answer; wait 10 minutes")
            heartbeat("waiting for servers", i)
            time.sleep(600)
            continue
        shutil.copy(f"{RUN}/loop-settings.json", f"{REPO}/.claude/settings.json")
        start_rev = git("rev-parse", "HEAD")
        focus = focus_of(i, cur)[0]
        heartbeat("agent", i, focus=focus)
        t0 = time.time()
        code, cost, finished, summary = run_claude(i, prompt(i, cur, den, state["history"]))
        leftovers()
        state["cost"] += cost
        changed = bool(git("status", "--porcelain")) or git("rev-parse", "HEAD") != start_rev
        if not changed and not finished and time.time() - t0 < 120:
            waits += 1
            pause = min(300 * waits, 1800)
            say(f"iter {i}: the agent session failed at once ({summary[:150] or 'no message'}); wait {pause // 60} minutes")
            heartbeat("waiting after an agent error", i)
            time.sleep(pause)
            continue
        waits = 0
        hold, hold_text = None, "-"
        if not changed:
            keep, reason = False, "no change"
        else:
            heartbeat("measure", i, focus=focus)
            try:
                new = measure(f"i{i}", state["expected"], cur["passed"], len(cur["failing"]))
                keep, reason = decide(cur, new, den)
            except Exception as exc:  # a harness failure must not keep an unmeasured change
                keep, reason, new = False, f"measurement failed: {repr(exc)[:150]}", None
            if keep:
                git("add", "-A")
                git("commit", "-q", "--allow-empty", "-m", f"loop iteration {i} ({focus}): {reason}\n\n{summary}")
                cur = new
                state["rev"], state["cur"] = git("rev-parse", "HEAD"), pack(cur)
                try:
                    hold, hold_text = holdout_of(i)
                except Exception as exc:
                    say(f"held-out run failed: {repr(exc)[:150]}")
            else:
                keep_attempt(i, start_rev)
        state["i"] = i
        state["history"] = (state["history"] + [{"i": i, "keep": keep, "focus": focus, "reason": reason,
                                                 "summary": summary}])[-20:]
        save(state)
        log_event(i, cur, den, hold, keep, reason, focus=focus, seconds=round(time.time() - t0), cost_usd=round(cost, 3))
        v = cur["values"]
        say(f"iter {i} [{focus}]: {'KEPT' if keep else 'removed'}: {reason} | feedback {len(cur['passed'])}/{len(cur['rows'])} "
            f"held-out {hold_text} | cov {cur['metrics'].get('coverage')}% mut {cur['metrics'].get('mutation')}% size {v['size']} "
            f"| {round(time.time() - t0)} s, ${cost:.2f}, total ${state['cost']:.2f} | {summary[:120]}")
    heartbeat("finished", state["i"], reason=why)
    kept = sum(1 for h in state["history"] if h["keep"])
    say(f"done: {why}; {state['i']} iterations ({kept} of the last {len(state['history'])} kept), cost ${state['cost']:.2f}")


if __name__ == "__main__":
    main()
