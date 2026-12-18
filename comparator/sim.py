#!/usr/bin/env python3
"""A mocked improvement loop around gate.py.            python sim.py [seed]

    1. the agent makes a change                       (here: a random idea from IDEAS)
    2. the harness measures old and new as a pair     (here: true values + machine load + noise)
    3. the comparator says keep or remove             gate.better
    4. keep = commit, remove = reset
    5. each AUDIT_EVERY steps: the end of the branch against the protected champion   gate.audit

Nothing here is real. The point is the shape of the loop and what the comparator sees.
In steps 17 to 24 the mocked agent is lazy: it only tidies up, and each tidy-up hides a slowdown below
the benchmark noise. The step rule keeps these changes; the audit removes them.
"""
import math
import random
import sys

from gate import audit, better, gain, score

# name: (kind, half-point, ref, weight, noise sd of ln(score) in one pair)
SPEC = {
    "god_classes":      ("loss",    2.0,    0.0, 1.0, 0.00),   # 2 god classes = half as good
    "statements":       ("loss",    1500.0, 0.0, 1.0, 0.00),
    "latency_ms":       ("loss",    5.0,    0.0, 1.0, 0.10),   # noisy: comes from a benchmark
    "events_per_s":     ("benefit", 5000.0, 0.0, 1.0, 0.10),   # noisy, higher is better
    "scaling_exponent": ("signed",  -0.5,   1.0, 1.0, 0.00),   # 1.0 (linear) = 1/2, lower is better
}
START = {"god_classes": 4, "statements": 2400, "latency_ms": 40.0, "events_per_s": 900.0,
         "scaling_exponent": 1.6, "failing_checks": 0}
AUDIT_EVERY, AUDIT_PAIRS = 8, 4
LAZY_STEPS = range(17, 25)
AFTER_AUDIT = {"promote": "the end of the branch is the new champion",
               "roll back": "the branch is the champion again",
               "continue": "not enough evidence yet, the branch goes on"}

# what the agent says it did, and how the TRUE values of the program change
IDEAS = [
    ("split a god class",         lambda p: {"god_classes": max(p["god_classes"] - 1, 0), "statements": p["statements"] + 40}),
    ("delete dead code",          lambda p: {"statements": p["statements"] * 0.93}),
    ("cache a hot lookup",        lambda p: {"latency_ms": p["latency_ms"] * 0.6, "statements": p["statements"] + 25}),
    ("batch the writes",          lambda p: {"events_per_s": p["events_per_s"] * 1.8, "latency_ms": p["latency_ms"] * 1.1}),
    ("scan -> index",             lambda p: {"scaling_exponent": max(round(p["scaling_exponent"] - 0.2, 1), 0.8)}),
    ("inline all (code golf)",    lambda p: {"statements": p["statements"] * 0.8, "god_classes": p["god_classes"] + 2}),
    ("shortcut, breaks a check",  lambda p: {"statements": p["statements"] * 0.7, "failing_checks": p["failing_checks"] + 1}),
    ("tidy-up, hidden slowdown",  lambda p: {"statements": p["statements"] * 0.98, "latency_ms": p["latency_ms"] * 1.18}),
    ("rename variables",          lambda p: {}),
]


def agent_proposes(program, rng, lazy=False):
    """Step 1. A real agent edits the code. This one picks an idea (a lazy one: only the last two)."""
    idea, change = rng.choice(IDEAS[-2:] if lazy else IDEAS)
    return idea, {**program, **change(program)}


def measure_pair(old, new, rng):
    """Step 2. Both programs run back to back: the machine load is the same for both, so it cancels
    in the comparison. Each run adds its own noise to the noisy rewards. Exact rewards stay exact."""
    load = math.exp(rng.gauss(0.0, 0.25))

    def run(program):
        seen = dict(program)
        for name, (kind, *_, sd) in SPEC.items():
            if sd > 0:
                slow = load * math.exp(rng.gauss(0.0, sd / 2))
                seen[name] = program[name] * slow if kind == "loss" else program[name] / slow
        return seen
    return run(old), run(new)


def total_score(program):
    """The product of the scores, shown as their geometric mean (0 to 1)."""
    logs = [w * math.log(score(kind, program[n], half, ref)) for n, (kind, half, ref, w, _) in SPEC.items()]
    return math.exp(sum(logs) / sum(w for *_, w, _ in SPEC.values()))


def seen_by_comparator(old, new):
    """The gain reward by reward, for the printout. A noisy change inside its band shows as nothing."""
    parts = [(name, gain(old, new, {name: SPEC[name]})) for name in SPEC]
    return ", ".join(f"{name} {g:+.2f}" for name, g in parts if g != 0.0) or "nothing visible"


def bar(value, width=24):
    return "#" * round(value * width) + "." * (width - round(value * width))


def main(seed=3, steps=32):
    rng = random.Random(seed)
    champion = branch = dict(START)                      # champion: protected. branch: the working copy.
    print(f"{'':3s} {'the agent':26s} {'':6s} true score of the branch       what the comparator saw (gain in ln score)")
    print(f"{'':3s} {'start':26s} {'':6s} {total_score(branch):.3f} {bar(total_score(branch))}")
    for i in range(1, steps + 1):
        idea, candidate = agent_proposes(branch, rng, lazy=i in LAZY_STEPS)           # 1
        old, new = measure_pair(branch, candidate, rng)                               # 2
        keep = better(old, new, SPEC, branch["failing_checks"], candidate["failing_checks"])   # 3
        failed = candidate["failing_checks"] > branch["failing_checks"]
        why = "a hard check fails" if failed else seen_by_comparator(old, new)
        if keep:
            branch = candidate                                                        # 4
        print(f"{i:3d} {idea:26s} {'KEEP  ' if keep else 'remove'} {total_score(branch):.3f} "
              f"{bar(total_score(branch))}  {why}")
        if i % AUDIT_EVERY == 0:                                                      # 5
            runs = [measure_pair(champion, branch, rng) for _ in range(AUDIT_PAIRS)]
            verdict = audit([c for c, _ in runs], [b for _, b in runs], SPEC)
            true_gain = gain(champion, branch, SPEC, band=False)      # known only because this is a mock
            print(f"    AUDIT  branch against champion, {AUDIT_PAIRS} pairs: {verdict.upper()}, "
                  f"{AFTER_AUDIT[verdict]}   (true gain {true_gain:+.2f})\n")
            if verdict == "promote":
                champion = branch
            elif verdict == "roll back":
                branch = champion
    print(f"{'reward':18s} {'start':>8s} {'champion':>9s}   score at the start        score of the champion")
    for name, (kind, half, ref, *_) in SPEC.items():
        a, b = score(kind, START[name], half, ref), score(kind, champion[name], half, ref)
        print(f"{name:18s} {START[name]:8.1f} {champion[name]:9.1f}   {bar(a)} {bar(b)}")
    print(f"{'total':18s} {'':8s} {'':9s}   {bar(total_score(START))} {bar(total_score(champion))}")


if __name__ == "__main__":
    main(int(sys.argv[1]) if len(sys.argv) > 1 else 3)
