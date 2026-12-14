"""Rewards at class level: class_complexity, god_class, class_count.

WMC  = sum of the cyclomatic complexity of the methods of a class.
ATFD = access to foreign data: distinct fields of other objects that the class reads, directly
       (obj.field) or through an accessor (obj.getX(), obj.isX(), obj.hasX() with no arguments).
       Syntax-only approximation of the PMD metric (PMD uses types).
TCC  = tight class cohesion: share of pairs of instance methods that use at least one common
       instance field directly.
God class (PMD GodClassRule, from Lanza & Marinescu 2006, p. 80): WMC >= 47 and ATFD > 5 and TCC < 1/3.
"""
import re
from itertools import combinations

from .complexity import method_metrics
from .core import TYPE_BODIES, text, walk

WMC_VERY_HIGH = 47
FEW_ATFD = 5
TCC_THRESHOLD = 1.0 / 3.0
_ACCESSOR = re.compile(r"^(get|is|has)[A-Z0-9_]")
_CONSTANT = re.compile(r"^[A-Z][A-Z0-9_]*$")


def _is_type_like(node):
    """An identifier that starts with a capital letter is a type name (static access), not an object."""
    return node is not None and node.type == "identifier" and text(node)[:1].isupper()


def foreign_data(method_nodes):
    seen = set()
    for mn in method_nodes:
        for n in walk(mn, skip=TYPE_BODIES):
            if n.type == "field_access":
                obj, fld = n.child_by_field_name("object"), text(n.child_by_field_name("field"))
                if obj is None or obj.type in ("this", "super") or _is_type_like(obj):
                    continue
                if fld == "length" or _CONSTANT.match(fld):
                    continue
                seen.add(fld)
            elif n.type == "method_invocation":
                name = text(n.child_by_field_name("name"))
                obj = n.child_by_field_name("object")
                args = n.child_by_field_name("arguments")
                if (_ACCESSOR.match(name) and obj is not None and obj.type not in ("this", "super")
                        and not _is_type_like(obj) and args is not None and args.named_child_count == 0):
                    seen.add(name)
    return len(seen)


def _declared_locals(method_node):
    names = set()
    for n in walk(method_node, skip=TYPE_BODIES):
        t = n.type
        if t in ("variable_declarator", "formal_parameter", "catch_formal_parameter", "spread_parameter",
                 "enhanced_for_statement", "resource"):
            nm = n.child_by_field_name("name")
            if nm is not None:
                names.add(text(nm))
        elif t == "lambda_expression":
            p = n.child_by_field_name("parameters")
            if p is not None:
                names.update(text(x) for x in walk(p) if x.type == "identifier")
    return names


def fields_used(method_node, fields):
    """Instance fields of the class that the method uses directly."""
    if not fields:
        return set()
    local = _declared_locals(method_node) - set()
    used = set()
    for n in walk(method_node, skip=TYPE_BODIES):
        if n.type != "identifier":
            continue
        name = text(n)
        if name not in fields:
            continue
        p = n.parent
        if p is not None and p.type == "field_access":
            obj, fld = p.child_by_field_name("object"), p.child_by_field_name("field")
            if fld is not None and fld.id == n.id:
                if obj is not None and obj.type == "this":
                    used.add(name)
                continue
        if p is not None and p.type == "method_invocation":
            nm = p.child_by_field_name("name")
            if nm is not None and nm.id == n.id:
                continue
        if p is not None and p.type in ("variable_declarator", "formal_parameter", "catch_formal_parameter"):
            continue
        if name in local:
            continue
        used.add(name)
    return used


def class_metrics(ctx):
    """Cache: list of dicts with WMC, ATFD, TCC for every class, enum and record of the file."""
    if hasattr(ctx, "_cls"):
        return ctx._cls
    cyc = {id(m): c for m, c, _ in method_metrics(ctx)}
    out = []
    for td in ctx.types:
        if td.kind not in ("class", "enum", "record"):
            continue
        wmc = sum(cyc[id(m)] for m in td.methods)
        atfd = foreign_data([m.node for m in td.methods])
        inst = [m for m in td.methods if not m.is_ctor and not m.is_static and m.body is not None]
        if len(inst) < 2:
            tcc = 1.0
        else:
            uses = [fields_used(m.node, td.fields) for m in inst]
            pairs = list(combinations(range(len(inst)), 2))
            tcc = sum(1 for i, j in pairs if uses[i] & uses[j]) / len(pairs)
        god = wmc >= WMC_VERY_HIGH and atfd > FEW_ATFD and tcc < TCC_THRESHOLD
        out.append({"name": td.name, "line": td.line, "wmc": wmc, "atfd": atfd, "tcc": round(tcc, 3),
                    "methods": len(td.methods), "god": god})
    ctx._cls = out
    return out


class ClassComplexity:
    NAME, UNIT = "class_complexity", "excess WMC points"

    @staticmethod
    def analyze(ctx):
        items, total = [], 0
        for c in class_metrics(ctx):
            if c["wmc"] > WMC_VERY_HIGH:
                total += c["wmc"] - WMC_VERY_HIGH
                items.append({"line": c["line"], "name": c["name"], "points": c["wmc"] - WMC_VERY_HIGH,
                              "why": f"WMC {c['wmc']} > {WMC_VERY_HIGH}"})
        items.sort(key=lambda x: -x["points"])
        return {"value": total, "items": items[:10]}


class GodClass:
    NAME, UNIT = "god_class", "WMC points in god classes"

    @staticmethod
    def analyze(ctx):
        items, total = [], 0
        for c in class_metrics(ctx):
            if c["god"]:
                pts = c["wmc"] - WMC_VERY_HIGH + 1
                total += pts
                items.append({"line": c["line"], "name": c["name"], "points": pts,
                              "why": f"WMC {c['wmc']}, ATFD {c['atfd']}, TCC {c['tcc']}"})
        items.sort(key=lambda x: -x["points"])
        return {"value": total, "items": items[:10], "extra": {"god_classes": len(items)}}


class ClassCount:
    NAME, UNIT = "class_count", "named types"

    @staticmethod
    def analyze(ctx):
        return {"value": len(ctx.types),
                "items": [{"line": t.line, "name": t.name, "points": 1, "why": t.kind} for t in ctx.types[:5]]}
