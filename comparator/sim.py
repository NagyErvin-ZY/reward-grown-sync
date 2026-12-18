#!/usr/bin/env python3
"""A mocked improvement loop around gate.py.            python sim.py [seed]

Three programs:  champion  verified by an audit, protected
                 branch    the best program that the step rule accepted
                 work      where the agent edits; it can be worse than the branch for some steps

    0. calibrate: measure the start program against itself; each difference is noise    gate.pair_sd
    1. the agent makes a change to `work`                (here: an idea from IDEAS)
    2. the harness measures branch and candidate as a pair
    3. the comparator: is the candidate better than the branch?                          gate.better
    4. yes: the candidate is the new branch.  no: `work` can go on from the worse candidate for up
       to EXPLORE steps (a walk through worse programs), then it goes back to the branch
    5. each AUDIT_EVERY steps: the branch against the champion                           gate.audit

Nothing here is real. Three things to look at in the run:
  * "extract an interface" makes the program worse. Only a walk gets to "merge duplicates" behind it.
  * In steps 17 to 24 the agent only tidies up, and each tidy-up hides a slowdown below the benchmark
    noise. The step rule keeps these changes; the audit removes them.
  * The two benchmark numbers move together with the machine load. The audit uses the noise of the
    combined gain, so this is counted.
"""
import math
import random
import sys

from gate import audit, better, gain, pair_sd

# name: (scale, direction, weight, noise sd of one pair: filled in by calibrate())
SPEC = {
    "god_classes":      ("linear", -1, 0.25, 0.0),   # a counter: each god class costs the same (0.25 = 25 %)
    "statements":       ("ratio",  -1, 1.0,  0.0),   # each percent counts the same
    "latency_ms":       ("ratio",  -1, 1.0,  0.0),   # noisy: comes from a benchmark
    "events_per_s":     ("ratio",  +1, 1.0,  0.0),   # noisy, higher is better, no upper limit
    "scaling_exponent": ("linear", -1, 1.0,  0.0),   # a number with no natural zero
}
NOISY = ("latency_ms", "events_per_s")
START = {"god_classes": 4, "statements": 2400, "latency_ms": 40.0, "events_per_s": 900.0,
         "scaling_exponent": 1.6, "failing_checks": 0, "interface": False, "merged": False}
EXPLORE, AUDIT_EVERY, AUDIT_PAIRS, LAZY_STEPS = 2, 8, 4, range(17, 25)
AFTER_AUDIT = {"promote": "the branch is the new champion", "roll back": "the branch is the champion again",
               "continue": "not enough evidence yet, the branch goes on"}

# what the agent says it did, and how the TRUE values of the program change
IDEAS = [
    ("split a god class",        lambda p: {"god_classes": max(p["god_classes"] - 1, 0), "statements": p["statements"] + 40}),
    ("delete dead code",         lambda p: {"statements": p["statements"] * 0.93}),
    ("cache a hot lookup",       lambda p: {"latency_ms": p["latency_ms"] * 0.6, "statements": p["statements"] + 25}),
    ("batch the writes",         lambda p: {"events_per_s": p["events_per_s"] * 1.8, "latency_ms": p["latency_ms"] * 1.1}),
    ("scan -> index",            lambda p: {"scaling_exponent": max(round(p["scaling_exponent"] - 0.2, 1), 0.8)}),
    ("extract an interface",     lambda p: {} if p["interface"] else {"statements": p["statements"] + 60, "interface": True}),
    ("inline all (code golf)",   lambda p: {"statements": p["statements"] * 0.8, "god_classes": p["god_classes"] + 2}),
    ("shortcut, breaks a check", lambda p: {"statements": p["statements"] * 0.7, "failing_checks": p["failing_checks"] + 1}),
    ("tidy-up, hidden slowdown", lambda p: {"statements": p["statements"] * 0.98, "latency_ms": p["latency_ms"] * 1.07}),
    ("rename variables",         lambda p: {}),
]


def agent_proposes(program, rng, lazy=False):
    """Step 1. A real agent edits the code. This one picks an idea; with an interface it has a plan."""
    if program["interface"] and not program["merged"]:
        return "merge duplicates", {**program, "merged": True, "statements": program["statements"] * 0.75,
                                    "god_classes": max(program["god_classes"] - 1, 0)}
    idea, change = IDEAS[-2] if lazy else rng.choice(IDEAS)
    return idea, {**program, **change(program)}


def measure_pair(old, new, rng):
    """Step 2. Both programs run back to back, so most of the machine load cancels. The load drifts a
    little between the two runs and moves both benchmark numbers of a run together."""
    load = math.exp(rng.gauss(0.0, 0.25))
    runs = []
    for program in (old, new):
        seen = dict(program)
        seen["latency_ms"] = program["latency_ms"] * load * math.exp(rng.gauss(0.0, 0.05))
        seen["events_per_s"] = program["events_per_s"] / load * math.exp(rng.gauss(0.0, 0.05))
        runs.append(seen)
        load *= math.exp(rng.gauss(0.0, 0.03))
    return runs


def calibrate(program, rng, pairs=40):
    """Step 0. One program against itself: the noise of each noisy reward and of the combined gain."""
    null = [measure_pair(program, program, rng) for _ in range(pairs)]
    for name in NOISY:
        SPEC[name] = SPEC[name][:3] + (pair_sd(null, {name: SPEC[name]}),)
    return pair_sd(null, SPEC)


def seen_by_comparator(old, new):
    """The gain reward by reward, for the printout. A noisy change inside its band shows as nothing."""
    parts = [(name, gain(old, new, {name: SPEC[name]})) for name in SPEC]
    return ", ".join(f"{name} {g:+.2f}" for name, g in parts if g != 0.0) or "nothing visible"


def progress(program):
    """The true gain of a program over the start (known only because this is a mock)."""
    return gain(START, program, SPEC, band=False)


def bar(value, full=4.0, width=24):
    n = max(0, min(width, round(value / full * width)))
    return "#" * n + "." * (width - n)


def main(seed=3, steps=40):
    rng = random.Random(seed)
    sd = calibrate(START, rng)                                                          # 0
    print("noise of one pair: " + ", ".join(f"{n} {SPEC[n][3]:.3f}" for n in NOISY) + f", combined gain {sd:.3f}\n")
    champion = branch = work = dict(START)
    walk = 0
    print(f"{'':3s} {'the agent':26s} {'':7s} true gain of the branch over the start   what the comparator saw")
    for i in range(1, steps + 1):
        idea, candidate = agent_proposes(work, rng, lazy=i in LAZY_STEPS)               # 1
        old, new = measure_pair(branch, candidate, rng)                                 # 2
        checks_ok = candidate["failing_checks"] <= branch["failing_checks"]
        keep = better(old, new, SPEC, branch["failing_checks"], candidate["failing_checks"])   # 3
        if keep:                                                                        # 4
            branch, work, walk, verdict = candidate, candidate, 0, "KEEP"
        elif checks_ok and candidate != work and walk < EXPLORE:
            work, walk, verdict = candidate, walk + 1, "explore"
        else:
            work, walk, verdict = branch, 0, "remove"
        why = seen_by_comparator(old, new) if checks_ok else "a hard check fails"
        print(f"{i:3d} {idea:26s} {verdict:7s} {progress(branch):+5.2f} {bar(progress(branch))}  {why}")
        if i % AUDIT_EVERY == 0:                                                        # 5
            runs = [measure_pair(champion, branch, rng) for _ in range(AUDIT_PAIRS)]
            verdict = audit([c for c, _ in runs], [b for _, b in runs], SPEC, sd)
            true_gain = gain(champion, branch, SPEC, band=False)       # known only because this is a mock
            print(f"    AUDIT  branch against champion, {AUDIT_PAIRS} pairs: {verdict.upper()}, "
                  f"{AFTER_AUDIT[verdict]}   (true gain {true_gain:+.2f})\n")
            if verdict == "promote":
                champion = branch
            elif verdict == "roll back":
                branch = work = champion
                walk = 0
    print(f"{'reward':18s} {'start':>8s} {'champion':>9s}   gain")
    for name in SPEC:
        g = gain(START, champion, {name: SPEC[name]}, band=False)
        print(f"{name:18s} {START[name]:8.1f} {champion[name]:9.1f}   {g:+.2f} {bar(g, full=1.5)}")
    print(f"{'total':18s} {'':8s} {'':9s}   {progress(champion):+.2f}")


if __name__ == "__main__":
    main(int(sys.argv[1]) if len(sys.argv) > 1 else 3)
