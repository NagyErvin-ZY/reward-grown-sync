"""Reward: readability (structure). Penalty points; lower is better.

Each check has published evidence that it slows or confuses readers:
- deep_statement     a statement at nesting depth > 3 (Johnson et al. 2019: less nesting, less time)
- long_line          a code line longer than 120 characters: 1 point for each 120 characters over the limit
                     (Scalabrino et al. 2019: max line length)
- many_params        each parameter above 4 (Scalabrino et al. 2019: parameter count)
- long_condition     each logical operator above 3 in one chain (Ajami et al. 2019: predicates)
- atoms of confusion (Gopstein et al. 2017; Langhout & Aniche 2021 for Java):
    assign_as_value, update_in_expression, nested_ternary, omitted_braces, mixed_and_or
"""
import re

from .core import STATEMENTS, TYPE_BODIES, field, is_chain_root, logical_chain_ops, logical_op, text, walk

NAME, UNIT = "readability", "penalty points"
MAX_DEPTH = 3
MAX_LINE = 120
MAX_PARAMS = 4
MAX_LOGICAL_OPS = 3

_NESTERS = frozenset({"if_statement", "for_statement", "enhanced_for_statement", "while_statement", "do_statement",
                      "switch_expression", "try_statement", "try_with_resources_statement", "synchronized_statement",
                      "lambda_expression"})
_IMPORT_LINE = re.compile(r"^\s*(import|package)\s[^;]*;\s*$")  # only a line that holds one import
_LOOPS = ("for_statement", "enhanced_for_statement", "while_statement", "do_statement")


def _is_else_if(n):
    p = n.parent
    return n.type == "if_statement" and p is not None and p.type == "if_statement" and \
        field(p, "alternative") is not None and field(p, "alternative").id == n.id


def _deep_statements(body):
    """Statements at depth > MAX_DEPTH. Returns list of (line, depth)."""
    out = []
    stack = [(body, 0)]
    while stack:
        n, depth = stack.pop()
        if n.type in TYPE_BODIES:
            continue
        if n.type in STATEMENTS and depth > MAX_DEPTH:
            out.append((n.start_point[0] + 1, depth))
        child_depth = depth + 1 if (n.type in _NESTERS and not _is_else_if(n)) else depth
        for c in n.children:
            stack.append((c, child_depth))
    return out


def _parent_skip_parens(n):
    p = n.parent
    while p is not None and p.type == "parenthesized_expression":
        p = p.parent
    return p


def analyze(ctx):
    items = []

    def add(node_or_line, kind, pts, why):
        ln = node_or_line if isinstance(node_or_line, int) else node_or_line.start_point[0] + 1
        items.append({"line": ln, "name": kind, "points": pts, "why": why})

    for m in ctx.methods:
        if m.body is not None:
            for ln, depth in _deep_statements(m.body):
                add(ln, "deep_statement", 1, f"depth {depth} in {m.name}")
        params = m.node.child_by_field_name("parameters")
        if params is not None:
            n_params = sum(1 for c in params.named_children if c.type in ("formal_parameter", "spread_parameter"))
            if n_params > MAX_PARAMS:
                add(m.node, "many_params", n_params - MAX_PARAMS, f"{m.name} has {n_params} parameters")

    for n in walk(ctx.root):
        t = n.type
        if t == "assignment_expression":
            p = n.parent
            if p is not None and p.type not in ("expression_statement", "for_statement", "lambda_expression"):
                add(n, "assign_as_value", 1, "assignment used as a value")
        elif t == "update_expression":
            p = n.parent
            if p is not None and p.type not in ("expression_statement", "for_statement"):
                add(n, "update_in_expression", 1, "++ or -- inside a larger expression")
        elif t == "ternary_expression":
            p = _parent_skip_parens(n)
            if p is not None and p.type == "ternary_expression":
                add(n, "nested_ternary", 1, "ternary inside a ternary")
        elif t == "if_statement":
            cons, alt = field(n, "consequence"), field(n, "alternative")
            if cons is not None and cons.type != "block":
                add(n, "omitted_braces", 1, "if without braces")
            if alt is not None and alt.type not in ("block", "if_statement"):
                add(alt, "omitted_braces", 1, "else without braces")
        elif t in _LOOPS:
            body = field(n, "body")
            if body is not None and body.type not in ("block", ";"):
                add(n, "omitted_braces", 1, "loop without braces")
        elif t == "binary_expression":
            op = logical_op(n)
            if op == "||" and any(logical_op(c) == "&&" for c in (field(n, "left"), field(n, "right"))):
                add(n, "mixed_and_or", 1, "&& inside || with no parentheses")
            if is_chain_root(n):
                k = len(logical_chain_ops(n))
                if k > MAX_LOGICAL_OPS:
                    add(n, "long_condition", k - MAX_LOGICAL_OPS, f"{k} logical operators in one condition")

    lines = ctx.src.split(b"\n")
    for row in sorted(ctx.code_rows):
        if row < len(lines):
            s = lines[row].decode("utf-8", "replace").expandtabs(4).rstrip()
            if len(s) > MAX_LINE and not _IMPORT_LINE.match(s):
                # 1 point for each started block of MAX_LINE characters over the limit: one huge line is not cheap
                add(row + 1, "long_line", -(-(len(s) - MAX_LINE) // MAX_LINE), f"line has {len(s)} characters")

    breakdown = {}
    for it in items:
        breakdown[it["name"]] = breakdown.get(it["name"], 0) + it["points"]
    items.sort(key=lambda x: (-x["points"], x["line"]))
    return {"value": sum(breakdown.values()), "items": items[:10], "extra": {"breakdown": breakdown}}
