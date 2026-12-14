"""The combined loss J. One number, lower is better. The agent maximizes R = -J.

    J = (1/n) * sum_i  L_i / B_i

L_i  the value of loss i now (all losses are >= 0, lower is better)
B_i  the value of loss i at the start of the run (the baseline), at least 1
J = 1.0 at the start. A change is kept only if the gates pass and J goes down.

Why this form:
- One sign. Every term is a loss that stops at 0. A positive count of good things (for example
  "observed handlers") grows when the agent adds more of them, so it invites inflation.
- Sums, not densities. Extra trivial code cannot dilute a sum, so bloat never lowers J.
- Division by the baseline puts all terms on one scale (AlphaEvolve guide: divide each metric by its
  initial baseline value). The result is a price list: one point of loss i costs B_size / B_i statements.
- Trades are allowed: that is the tension. Anything that must never be traded is a gate, not a term.

The 7 losses: cyclomatic repeats cognitive, and class_complexity repeats god_class (in 5,648 Signal
commits they moved in opposite directions in only 1% of the commits that changed both).
"""
LOSSES = ["size", "cognitive", "god_class", "class_count", "readability", "naming", "loud_failures"]


def J(values, baseline, losses=LOSSES):
    return sum(values[k] / max(baseline[k], 1) for k in losses) / len(losses)


def prices(baseline, losses=LOSSES):
    """Statements that one point of each loss is worth under J."""
    s = max(baseline["size"], 1)
    return {k: round(s / max(baseline[k], 1), 1) for k in losses}
