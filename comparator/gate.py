"""The comparator of a keep-or-remove loop: is the new program better than the old one?

Each reward goes on a log scale and the weighted costs are added. The comparator asks one question:
did the total cost go down?  The math is in README.md.

spec[name] = (kind, unit, weight, sd)
    kind    "loss"     x >= 0, lower is better        cost = ln(unit + x)
            "benefit"  x >= 0, higher is better       cost = -ln(unit + x)
            "signed"   any real x, higher is better   cost = -x / unit     (unit < 0: lower is better)
    unit    loss, benefit: what is added so that x = 0 is possible. 1 for a count (one item).
            0 for a quantity that is never 0 (a time, a size): then only ratios count.
            signed: the step that matters (a number with no natural zero has no unit of its own).
    weight  how much this reward counts
    sd      the noise of the cost in one back-to-back pair of measurements; 0 for an exact reward
"""
import math


def cost(kind, x, unit):
    if kind == "loss":
        return math.log(unit + x)
    if kind == "benefit":
        return -math.log(unit + x)
    return -x / unit


def gain(old, new, spec, pairs=1, band=True):
    """Total cost of old minus total cost of new. With band=True a noisy reward counts only outside
    its noise band."""
    noisy = sum(1 for *_, sd in spec.values() if sd > 0)
    z = max(2.0, math.sqrt(2.0 * math.log(max(noisy, 1)))) if band else 0.0
    total = 0.0
    for name, (kind, unit, weight, sd) in spec.items():
        g = cost(kind, old[name], unit) - cost(kind, new[name], unit)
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
