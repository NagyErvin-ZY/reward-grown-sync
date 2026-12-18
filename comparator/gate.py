"""The comparator of a keep-or-remove loop: is the new program better than the old one?

Each reward gets a cost, the weighted costs are added, and the comparator asks one question:
did the total cost go down?  The math is in README.md.

spec[name] = (scale, direction, weight, sd)
    scale      "ratio"   x > 0. Each percent counts the same.    cost = -direction * ln(x)
               "linear"  any real x. Each unit counts the same.  cost = -direction * x
    direction  +1: higher is better.  -1: lower is better.
    weight     ratio: how much one percent of this reward counts.
               linear: what one unit is worth; 0.01 is about one percent of a ratio reward of weight 1.
    sd         the noise of the cost in one back-to-back pair of measurements; 0 for an exact reward
"""
import math


def cost(scale, direction, x):
    return -direction * (math.log(x) if scale == "ratio" else x)


def gain(old, new, spec, pairs=1, band=True):
    """Total cost of old minus total cost of new. With band=True a noisy reward counts only outside
    its noise band."""
    noisy = sum(1 for *_, sd in spec.values() if sd > 0)
    z = max(2.0, math.sqrt(2.0 * math.log(max(noisy, 1)))) if band else 0.0
    total = 0.0
    for name, (scale, direction, weight, sd) in spec.items():
        g = cost(scale, direction, old[name]) - cost(scale, direction, new[name])
        if abs(g) > z * sd / math.sqrt(pairs):
            total += weight * g
    return total


def better(old, new, spec, failing_old=0, failing_new=0):
    """One step of the loop: hard checks first, then the gain."""
    if failing_new != failing_old:
        return failing_new < failing_old
    return gain(old, new, spec) > 0.0


def pair_sd(null_pairs, spec):
    """The noise of the gain of one pair: measure ONE program against itself, so each gain is noise.
    With a one-reward spec this is the sd of that reward."""
    gains = [gain(a, b, spec, band=False) for a, b in null_pairs]
    return math.sqrt(sum(g * g for g in gains) / len(gains))


def audit(champion_runs, branch_runs, spec, sd, z=3.0):
    """The end of a branch against the protected champion, from n pairs: all rewards, no band.
    sd = pair_sd(...) of the full spec. It is the noise of the combined gain, so rewards that move
    together (machine load) are counted correctly."""
    gains = [gain(c, b, spec, band=False) for c, b in zip(champion_runs, branch_runs)]
    total, se = sum(gains) / len(gains), sd / math.sqrt(len(gains))
    return "promote" if total > z * se else "roll back" if total < -z * se else "continue"
