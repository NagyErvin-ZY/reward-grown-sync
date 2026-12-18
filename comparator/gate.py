"""The comparator of a keep-or-remove loop: is the new program better than the old one?

Each reward becomes a score between 0 and 1. The scores are multiplied (the weights are exponents).
The comparator asks one question: did the product go up?  Math: README.md.  Proofs: Gate.lean.

spec[name] = (kind, half, ref, weight, sd)
    kind    "loss"     x >= 0, lower is better      score = half / (half + x)
            "benefit"  x >= 0, higher is better     score = x / (x + half)
            "signed"   any real x                   score = (1 + z / (1 + |z|)) / 2,  z = (x - ref) / half
                                                    (half < 0: lower is better)
    half    the value where the reward is "half as good" (score 1/2)
    weight  the exponent of this score in the product
    sd      the noise of ln(score) in one back-to-back pair of measurements; 0 for an exact reward
"""
import math


def score(kind, x, half, ref=0.0):
    if kind == "loss":
        return half / (half + x)
    if kind == "benefit":
        return x / (x + half)
    z = (x - ref) / half
    return 0.5 * (1.0 + z / (1.0 + abs(z)))


def gain(old, new, spec, pairs=1, band=True):
    """ln(S(new) / S(old)). With band=True a noisy reward counts only outside its noise band."""
    noisy = sum(1 for *_, sd in spec.values() if sd > 0)
    z = max(2.0, math.sqrt(2.0 * math.log(max(noisy, 1)))) if band else 0.0
    total = 0.0
    for name, (kind, half, ref, weight, sd) in spec.items():
        g = math.log(score(kind, new[name], half, ref) / score(kind, old[name], half, ref))
        if abs(g) > z * sd / math.sqrt(pairs):
            total += weight * g
    return total


def better(old, new, spec, failing_old=0, failing_new=0):
    """One step of the loop: hard checks first, then the gain."""
    if failing_new != failing_old:
        return failing_new < failing_old
    return gain(old, new, spec) > 0.0


def audit(champion_runs, branch_runs, spec, z=3.0):
    """The end of a branch against the protected champion, from n pairs: all rewards, no band."""
    n = len(champion_runs)
    total = sum(gain(c, b, spec, band=False) for c, b in zip(champion_runs, branch_runs)) / n
    se = math.sqrt(sum((weight * sd) ** 2 for *_, weight, sd in spec.values()) / n)
    return "promote" if total > z * se else "roll back" if total < -z * se else "continue"
