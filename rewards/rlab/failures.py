"""Reward: loud_failures. Every failure branch must fail loudly, recover, or be observed. Penalty points.

Legal exits (0 points):
  throw          throws, with the cause kept (`throw e`, `new X(msg, e)`, initCause, addSuppressed)
  handoff        gives the exception to other code (an argument, a return value, an assignment)
  observed       log at WARN or ERROR with the exception object AND a metric call, in the same handler
  recover        assigns a variable that the code after the try statement tests (Aspirator exemption, OSDI 2014)
  translate      returns a value that is not a plain default (only for a specific exception type)
  interrupt      restores the interrupt flag
Waiver (1 point): a silent handler with the comment `// reward:expected <reason of 8+ characters>`.
  A deliberate ignore stays visible and countable, but costs less than a silent one.

Faults (points):
  silent 3 (+1 broad catch)    nothing happens (empty, comment only)
  silent_default 2 (+1 broad)  returns or assigns a plain default (null, false, 0, "", empty, `return;`)
  silent_skip 2                only continue or break
  stderr_only 2                printStackTrace or System.out/err (Error Prone: CatchAndPrintStackTrace)
  log_only 1                   log, but no metric, or level below WARN, or no exception object
                               (a DEBUG or TRACE log without the exception object is ignored: it shows nothing)
                               (Yuan et al. OSDI 2014: a handler that only logs counts as ignoring the error)
  metric_only 1                metric, but no log
  cause_lost 1                 throws a new exception without the cause; e.getMessage() alone loses it (PMD PreserveStackTrace)
  log_and_throw 1              logs and also throws (Sonar S2139; de Pádua & Shang 2018: linked to defects)
  broad_exit 2                 System.exit or halt in a catch of Exception or Throwable (Aspirator: abort in over-catch)
  translate_broad 1            translate exit in a catch of Exception or Throwable
  +2 interrupted_swallowed     InterruptedException neither thrown nor flag restored (de Pádua & Shang 2018)
  +1 todo                      TODO or FIXME in the handler (Aspirator)
Other silent branches:
  switch_no_default 1          a statement switch without default (Sonar S131)
  chain_no_else 1              an if / else-if chain that tests the same variable and has no final else (Errlog, OSDI 2012)
Async handlers: exceptionally, exceptionallyCompose, onErrorResume, onErrorReturn are judged as catch blocks.
"""
import re

from .core import TYPE_BODIES, field, is_statement_switch, text, walk

NAME, UNIT = "loud_failures", "penalty points"

LOG_NAMES = re.compile(r"^(log[fpv]?|logrb|(at)?(error|severe|fatal|warn|warning|info|config|debug|fine|finer|finest|trace)[fv]?)$", re.I)
METRIC = re.compile(r"(?i:metric|counter|sensor|histogram|gauge|telemetry|meter\b)|Meter|(?<![a-zA-Z])meter")
LEVELS = (("SEVERE", "error"), ("ERROR", "error"), ("FATAL", "error"), ("WARN", "warn"), ("INFO", "info"),
          ("CONFIG", "info"), ("FINE", "debug"), ("DEBUG", "debug"), ("TRACE", "debug"))
RANK = {None: 0, "debug": 1, "unknown": 2, "info": 2, "warn": 3, "error": 4}
BROAD = {"Exception", "Throwable", "RuntimeException", "Error", "java.lang.Exception", "java.lang.Throwable",
         "java.lang.RuntimeException"}
ASYNC_HANDLERS = {"exceptionally", "exceptionallyAsync", "exceptionallyCompose", "onErrorResume", "onErrorReturn"}
_DEFAULT_CALLS = re.compile(r"^(Optional\.empty|Collections\.empty\w*|List\.of|Set\.of|Map\.of|Mono\.empty|Flux\.empty|"
                            r"CompletableFuture\.completedFuture|Stream\.empty|OptionalInt\.empty|OptionalLong\.empty)"
                            r"\s*\(\s*(null)?\s*\)$")
_LITERALS = {"null_literal", "true", "false", "decimal_integer_literal", "decimal_floating_point_literal",
             "hex_integer_literal", "string_literal", "character_literal"}
_TODO = re.compile(rb"\b(TODO|FIXME)\b")
_WAIVER = re.compile(rb"reward:\s*expected\b[^\n]{8,}")


def _log_level(name, args):
    n = name.lower()
    if n.startswith("log"):
        first = text(args.named_children[0]).upper() if args is not None and args.named_child_count else ""
        return next((lvl for key, lvl in LEVELS if key in first), "unknown")
    n = n[2:] if n.startswith("at") else n
    return next((lvl for key, lvl in LEVELS if n.startswith(key.lower())), "unknown")


def _is_default_value(expr):
    if expr is None:
        return True
    while expr.type == "parenthesized_expression":
        expr = expr.named_children[0]
    if expr.type in _LITERALS:
        return expr.type != "string_literal" or text(expr) in ('""', "''")
    if expr.type == "unary_expression" and text(expr).lstrip("-").strip().isdigit():
        return True
    if expr.type == "method_invocation":
        return _DEFAULT_CALLS.match(re.sub(r"\s+", "", text(expr))) is not None
    return False


def _mentions(node, var):
    return var is not None and node is not None and any(
        n.type == "identifier" and text(n) == var for n in walk(node, skip=TYPE_BODIES))


def _passes_cause(node, var):
    """True if the exception object itself is thrown or given as an argument. e.getMessage() alone loses the cause."""
    for n in walk(node, skip=TYPE_BODIES):
        if n.type == "identifier" and text(n) == var:
            p = n.parent
            while p is not None and p.type in ("parenthesized_expression", "cast_expression"):
                p = p.parent
            if p is not None and p.type in ("argument_list", "throw_statement"):
                return True
    return False


def _tested_after(handler_stmt, names):
    """Aspirator exemption: a name assigned in the handler is tested in a condition after the try statement."""
    if not names or handler_stmt is None:
        return False
    try_stmt = handler_stmt
    while try_stmt is not None and try_stmt.type not in ("try_statement", "try_with_resources_statement"):
        try_stmt = try_stmt.parent
    if try_stmt is None or try_stmt.parent is None:
        return False
    anc = try_stmt.parent  # a retry loop: the enclosing loop condition tests the name
    while anc is not None and anc.type not in ("method_declaration", "constructor_declaration", "lambda_expression"):
        if anc.type in ("while_statement", "for_statement", "do_statement"):
            cond = field(anc, "condition")
            if cond is not None and any(x.type == "identifier" and text(x) in names for x in walk(cond)):
                return True
        anc = anc.parent
    after = False
    for sib in try_stmt.parent.children:
        if sib.id == try_stmt.id:
            after = True
            continue
        if not after:
            continue
        for n in walk(sib, skip=TYPE_BODIES):
            cond = None
            if n.type in ("if_statement", "while_statement", "ternary_expression", "do_statement"):
                cond = field(n, "condition")
            elif n.type == "binary_expression" and n.child_by_field_name("operator").type in ("==", "!="):
                cond = n
            if cond is not None and any(x.type == "identifier" and text(x) in names for x in walk(cond)):
                return True
    return False


def classify(body, var, types, handler_stmt=None, expression_body=False):
    """Classify one failure handler. Returns (outcome, points, reasons)."""
    broad = any(t in BROAD for t in types)
    interrupted = any(t.endswith("InterruptedException") for t in types)
    reasons = []
    if body is None:
        return "silent", 3 + broad, ["no handler body"]

    throws, level, e_logged, metric, exits, interrupt, handoff, stderr, cause_helper = [], None, False, False, False, False, False, False, False
    returns, assigned_names, assigned_default, skips = [], set(), False, False
    nodes = list(walk(body, skip=TYPE_BODIES | {"lambda_expression"}))
    for n in nodes:
        t = n.type
        if t == "throw_statement":
            throws.append(n)
        elif t == "return_statement":
            returns.append(n.named_children[0] if n.named_child_count else None)
        elif t in ("continue_statement", "break_statement"):
            skips = True
        elif t == "update_expression":
            ids = [c for c in n.children if c.type == "identifier"]
            if ids:
                assigned_names.add(text(ids[0]))
        elif t == "assignment_expression":
            left, right = field(n, "left"), field(n, "right")
            if _mentions(right, var):
                handoff = True
            else:
                if left is not None and left.type == "identifier":
                    assigned_names.add(text(left))
                if _is_default_value(right):
                    assigned_default = True
        elif t == "method_invocation":
            name = text(n.child_by_field_name("name"))
            obj = n.child_by_field_name("object")
            otext = text(obj)
            args = n.child_by_field_name("arguments")
            low = otext.lower()
            if ("log" in low and LOG_NAMES.match(name)) or ("logger" in low and not name.startswith(("is", "get"))):
                lvl = _log_level(name, args)
                if RANK[lvl] > RANK[level]:
                    level = lvl
                if args is not None and any(a.type == "identifier" and text(a) == var for a in args.named_children):
                    e_logged = True
            elif name == "printStackTrace" or otext.startswith(("System.err", "System.out")):
                stderr = True
            elif METRIC.search(otext + "." + name):
                metric = True
            elif (otext in ("System", "Runtime.getRuntime()") and name in ("exit", "halt")) or \
                    (name == "fail" and otext in ("", "Assert", "Assertions")):
                exits = True
            elif name == "interrupt":
                interrupt = True
            elif name in ("initCause", "addSuppressed") and _mentions(args, var):
                cause_helper = True
            elif args is not None and _mentions(args, var):
                handoff = True
        elif t == "object_creation_expression" and _mentions(field(n, "arguments"), var):
            if n.parent is None or n.parent.type != "throw_statement":
                handoff = True
    if expression_body:
        returns.append(body)
    if any(r is not None and _mentions(r, var) for r in returns):
        handoff = True

    weak_log = level is not None and RANK[level] <= RANK["debug"] and not e_logged and not metric
    if weak_log:  # a DEBUG or TRACE line without the exception object shows nothing: judge the handler without it
        level = None
    if throws:
        kept = cause_helper or any(_passes_cause(t, var) for t in throws)
        outcome, pts = ("throw", 0) if kept else ("cause_lost", 1)
        if not kept:
            reasons.append("new exception without the cause")
        if level is not None:
            pts += 1
            reasons.append("logs and also throws")
            outcome = "log_and_throw" if kept else outcome
    elif exits:
        outcome, pts = "exit", (2 if broad else 0)
        if broad:
            reasons.append("exit inside a broad catch")
    elif handoff:
        outcome, pts = "handoff", 0
    elif level is not None or metric:
        if RANK[level] >= RANK["warn"] and e_logged and metric:
            outcome, pts = "observed", 0
        else:
            outcome, pts = ("log_only", 1) if level is not None else ("metric_only", 1)
            if level is not None and not metric:
                reasons.append("log without a metric")
            if level is not None and RANK[level] < RANK["warn"]:
                reasons.append(f"log level {level}")
            if level is not None and not e_logged:
                reasons.append("exception object not logged")
            if level is None:
                reasons.append("metric without a log")
    elif interrupt:
        outcome, pts = "interrupt", 0
    elif assigned_names and _tested_after(handler_stmt, assigned_names):
        outcome, pts = "recover", 0
    elif any(r is not None and not _is_default_value(r) for r in returns):
        outcome, pts = ("translate", 1) if broad else ("translate", 0)
        if broad:
            reasons.append("broad catch translated to a value")
    elif returns or assigned_default:
        outcome, pts = "silent_default", 2 + broad
        reasons.append("returns or assigns a plain default")
    elif skips:
        outcome, pts = "silent_skip", 2
        reasons.append("only continue or break")
    elif stderr:
        outcome, pts = "stderr_only", 2
        reasons.append("printStackTrace or System.out/err")
    elif _WAIVER.search(body.text):
        outcome, pts = "waived", 1
        reasons.append("waived with a reason (a visible cost)")
    else:
        outcome, pts = "silent", 3 + broad
        reasons.append("nothing happens")
    if broad and pts and outcome in ("silent", "silent_default"):
        reasons.append("broad catch")
    if interrupted and outcome not in ("throw", "cause_lost", "log_and_throw", "exit", "interrupt") and not interrupt:
        pts += 2
        reasons.append("InterruptedException swallowed")
    if _TODO.search(body.text):
        pts += 1
        reasons.append("TODO or FIXME in handler")
    return outcome, pts, reasons


def _subjects(cond):
    """Expressions that a condition compares: operands of == and !=, instanceof, equals()."""
    out = set()
    for n in walk(cond):
        if n.type == "binary_expression" and n.child_by_field_name("operator").type in ("==", "!="):
            out.update(text(x) for x in (field(n, "left"), field(n, "right")) if x is not None)
        elif n.type == "instanceof_expression":
            out.add(text(field(n, "left")))
        elif n.type == "method_invocation" and text(field(n, "name")) in ("equals", "equalsIgnoreCase"):
            obj, args = field(n, "object"), field(n, "arguments")
            if obj is not None:
                out.add(text(obj))
            if args is not None:
                out.update(text(a) for a in args.named_children)
    return {s for s in out if s and not re.fullmatch(r'null|true|false|-?\d[\w.]*|".*"|\'.*\'|[A-Z][A-Z0-9_]*', s)}


def iter_findings(root):
    """Yield (node, kind, outcome, points, reasons) for every failure branch under root."""
    for n in walk(root):
        t = n.type
        if t == "catch_clause":
            param = next((c for c in n.children if c.type == "catch_formal_parameter"), None)
            var = text(param.child_by_field_name("name")) if param is not None else None
            ctype = next((c for c in param.children if c.type == "catch_type"), None) if param is not None else None
            types = [text(x).strip() for x in ctype.named_children] if ctype is not None else []
            yield (n, "catch", *classify(field(n, "body"), var, types, handler_stmt=n))
        elif t == "method_invocation" and text(field(n, "name")) in ASYNC_HANDLERS:
            name = text(field(n, "name"))
            args = field(n, "arguments")
            first = args.named_children[0] if args is not None and args.named_child_count else None
            if first is not None and first.type == "lambda_expression":
                p = field(first, "parameters")
                ids = [x for x in walk(p) if x.type == "identifier"] if p is not None else []
                var = text(ids[0]) if ids else None
                body = field(first, "body")
                yield (n, name, *classify(body, var, ["Throwable"], expression_body=body is not None and body.type != "block"))
            elif name == "onErrorReturn":
                yield n, name, "silent_default", 2, ["onErrorReturn with a fixed value"]
            else:
                yield n, name, "handoff", 0, []
        elif t == "switch_expression" and is_statement_switch(n):
            labels = [c for c in walk(field(n, "body")) if c.type == "switch_label"]
            patterns = any(x.type in ("type_pattern", "record_pattern", "pattern") for lb in labels for x in walk(lb))
            if not patterns:
                if any(any(c.type == "default" for c in lb.children) for lb in labels):
                    yield n, "switch", "switch_default", 0, []
                else:
                    yield n, "switch", "switch_no_default", 1, ["no default branch"]
        elif t == "if_statement":
            p = n.parent
            if p is not None and p.type == "if_statement" and field(p, "alternative") is not None and field(p, "alternative").id == n.id:
                continue
            conds, cur = [field(n, "condition")], n
            while (alt := field(cur, "alternative")) is not None and alt.type == "if_statement":
                conds.append(field(alt, "condition"))
                cur = alt
            if len(conds) >= 2:
                common = _subjects(conds[0])
                for c in conds[1:]:
                    common &= _subjects(c)
                if common:
                    if field(cur, "alternative") is None:
                        yield n, "if-chain", "chain_no_else", 1, [f"{len(conds)} tests of {sorted(common)[0]} and no final else"]
                    else:
                        yield n, "if-chain", "chain_else", 0, []


def analyze(ctx):
    items, buckets = [], {}
    for n, kind, outcome, pts, reasons in iter_findings(ctx.root):
        buckets[outcome] = buckets.get(outcome, 0) + 1
        if pts:
            items.append({"line": n.start_point[0] + 1, "name": kind, "points": pts,
                          "why": f"{outcome}: " + "; ".join(reasons)})
    total = sum(i["points"] for i in items)
    items.sort(key=lambda x: (-x["points"], x["line"]))
    return {"value": total, "items": items[:10], "extra": {"buckets": buckets}}
