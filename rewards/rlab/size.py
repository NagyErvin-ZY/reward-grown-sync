"""Reward: size. Less code is better.

Unit: statements and declarations (not lines). A format change cannot move this number, so joining
lines cannot game it. `code_lines` is also reported, only to show the difference.
"""
from .core import DECLARATIONS, STATEMENTS, is_statement_switch, walk

NAME = "size"
UNIT = "statements"


def count_statements(node):
    n_stmt = 0
    for n in walk(node):
        t = n.type
        if t in STATEMENTS or t in DECLARATIONS or (t == "switch_expression" and is_statement_switch(n)):
            n_stmt += 1
    return n_stmt


def analyze(ctx):
    total = count_statements(ctx.root)
    items = []
    for m in ctx.methods:
        s = count_statements(m.node)
        items.append({"line": m.line, "name": m.name, "points": s, "why": f"{s} statements"})
    items.sort(key=lambda x: -x["points"])
    return {"value": total, "items": items[:5], "extra": {"code_lines": len(ctx.code_rows)}}
