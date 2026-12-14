"""Rewards: cyclomatic and cognitive complexity of each method.

cyclomatic: McCabe (1976) as PMD counts it: 1 + if, loops, catch, ternary, case labels, && and ||.
cognitive:  SonarSource "Cognitive Complexity" white paper, Appendix B (increments, nesting, nesting increments).

The reward is the excess above a threshold, summed over methods. A sum of excesses cannot be diluted
by adding trivial methods (a mean can), and it stops at "good enough" (Manheim & Garrabrant: tails diverge).
Thresholds: cyclomatic 10 (PMD default), cognitive 15 (PMD and Sonar default).
"""
from .core import TYPE_BODIES, field, is_chain_root, logical_chain_ops, text, walk

CYCLO_THRESHOLD = 10
COGNITIVE_THRESHOLD = 15

_DECISIONS = frozenset({"if_statement", "for_statement", "enhanced_for_statement", "while_statement",
                        "do_statement", "catch_clause", "ternary_expression"})
_NESTING_STRUCTS = frozenset({"for_statement", "enhanced_for_statement", "while_statement", "do_statement",
                              "switch_expression", "catch_clause", "ternary_expression"})
_BODY_FIELDS = ("body", "consequence", "alternative")


def cyclomatic(method_node):
    cc = 1
    for n in walk(method_node, skip=TYPE_BODIES):
        t = n.type
        if t in _DECISIONS:
            cc += 1
        elif t == "switch_label":
            if not any(c.type == "default" for c in n.children):
                cc += 1
        elif t == "binary_expression":
            op = n.child_by_field_name("operator")
            if op is not None and op.type in ("&&", "||"):
                cc += 1
    return cc


def _runs(ops):
    return (1 + sum(1 for a, b in zip(ops, ops[1:]) if a != b)) if ops else 0


def cognitive(method_node, method_name=None):
    body = method_node.child_by_field_name("body")
    if body is None:
        return 0
    total = 0

    def visit(n, nesting):
        nonlocal total
        if n is None:
            return
        t = n.type
        if t in TYPE_BODIES:
            return  # methods of anonymous and local classes are measured on their own
        if t == "if_statement":
            visit_if(n, nesting, else_if=False)
            return
        if t in _NESTING_STRUCTS or t == "lambda_expression":
            if t != "lambda_expression":
                total += 1 + nesting
            bodies = {c.id for c in (field(n, f) for f in _BODY_FIELDS) if c is not None}
            for c in n.children:
                visit(c, nesting + 1 if c.id in bodies else nesting)
            return
        if t in ("break_statement", "continue_statement") and any(c.type == "identifier" for c in n.children):
            total += 1
        elif is_chain_root(n):
            total += _runs(logical_chain_ops(n))
        for c in n.children:
            visit(c, nesting)

    def visit_if(n, nesting, else_if):
        nonlocal total
        total += 1 if else_if else 1 + nesting
        visit(field(n, "condition"), nesting)
        visit(field(n, "consequence"), nesting + 1)
        alt = field(n, "alternative")
        if alt is not None:
            if alt.type == "if_statement":
                visit_if(alt, nesting, else_if=True)
            else:
                total += 1
                visit(alt, nesting + 1)

    visit(body, 0)
    if method_name:  # direct recursion: one increment (Appendix B, "each method in a recursion cycle")
        for n in walk(body, skip=TYPE_BODIES):
            if n.type == "method_invocation" and text(n.child_by_field_name("name")) == method_name:
                obj = n.child_by_field_name("object")
                if obj is None or obj.type == "this":
                    total += 1
                    break
    return total


def method_metrics(ctx):
    """Cache: (method, cyclomatic, cognitive) for every method of the file."""
    if not hasattr(ctx, "_cx"):
        ctx._cx = [(m, cyclomatic(m.node), cognitive(m.node, m.name)) for m in ctx.methods]
    return ctx._cx


def _excess_reward(ctx, idx, threshold, label):
    total, items = 0, []
    for m, cyc, cog in method_metrics(ctx):
        v = (cyc, cog)[idx]
        if v > threshold:
            total += v - threshold
            items.append({"line": m.line, "name": m.name, "points": v - threshold, "why": f"{label} {v} > {threshold}"})
    items.sort(key=lambda x: -x["points"])
    return {"value": total, "items": items[:10]}


class Cyclomatic:
    NAME, UNIT = "cyclomatic", "excess cyclomatic points"

    @staticmethod
    def analyze(ctx):
        return _excess_reward(ctx, 0, CYCLO_THRESHOLD, "cyclomatic")


class Cognitive:
    NAME, UNIT = "cognitive", "excess cognitive points"

    @staticmethod
    def analyze(ctx):
        return _excess_reward(ctx, 1, COGNITIVE_THRESHOLD, "cognitive")
