"""Rewards for glue code: vendor_mixing, duplication, resource_leaks, unbounded_state, randomness.

Syntax only (tree-sitter-java), deterministic. Each reward is a loss: an integer, 0 is perfect.
False positives are costly, so every check stays silent when the syntax cannot tell.

vendor_mixing    A file uses the client library of more than one system (kafka, nats, postgres/JDBC, couchbase).
duplication      Type-2 clones: windows of WINDOW consecutive statements with the same normalized tokens.
resource_leaks   JDBC resources that are not closed by try-with-resources or a finally block.
unbounded_state  Collection fields that only grow.
randomness       Sources of values that differ on each run (UUID.randomUUID, Math.random, new Random(), ...).
"""
import os

from .core import METHOD_DECLS, TYPE_BODIES, field, read_ctx, text, walk

NAMES = ("vendor_mixing", "duplication", "resource_leaks", "unbounded_state", "randomness")

# ---------------------------------------------------------------- shared helpers

_COMMENTS = frozenset({"line_comment", "block_comment"})
_WRAPPERS = frozenset({"parenthesized_expression", "cast_expression"})
_SCOPES = METHOD_DECLS | frozenset({"static_initializer", "lambda_expression"})


def _item(path, node_or_line, points, why):
    ln = node_or_line if isinstance(node_or_line, int) else node_or_line.start_point[0] + 1
    return {"file": path, "line": ln, "points": points, "why": why}


def _up(node):
    """Parent, skipping parentheses and casts. Returns (parent, child of parent on the path)."""
    child, p = node, node.parent
    while p is not None and p.type in _WRAPPERS:
        child, p = p, p.parent
    return p, child


def _is(node, other):
    return node is not None and other is not None and node.id == other.id


def _flat(node):
    return "".join(text(node).split())


def _enclosing(node, types):
    p = node.parent
    while p is not None:
        if p.type in types:
            return p
        p = p.parent
    return None


def _method_scope(node):
    """The method, constructor or initializer that holds node (lambdas are part of their method)."""
    p = node.parent
    while p is not None:
        if p.type in METHOD_DECLS or p.type == "static_initializer":
            return p
        if p.type == "block" and p.parent is not None and p.parent.type in TYPE_BODIES:
            return p  # instance initializer
        if p.type == "field_declaration":
            return p
        p = p.parent
    return None


def _declared_names(scope):
    """Local variables, parameters and lambda parameters declared in scope."""
    names = set()
    for n in walk(scope, skip=TYPE_BODIES):
        t = n.type
        if t in ("variable_declarator", "formal_parameter", "catch_formal_parameter", "spread_parameter",
                 "enhanced_for_statement", "resource"):
            if t == "variable_declarator" and n.parent is not None and n.parent.type == "field_declaration":
                continue
            nm = n.child_by_field_name("name")
            if nm is not None:
                names.add(text(nm))
        elif t == "lambda_expression":
            p = n.child_by_field_name("parameters")
            if p is not None:
                names.update(text(x) for x in walk(p) if x.type == "identifier")
    return names


# ---------------------------------------------------------------- 1. vendor_mixing

FAMILIES = (
    ("kafka", ("org.apache.kafka.",)),
    ("nats", ("io.nats.",)),
    ("postgres", ("java.sql.", "javax.sql.", "org.postgresql.")),
    ("couchbase", ("com.couchbase.",)),
)


def _family(name):
    for fam, prefixes in FAMILIES:
        if any(name.startswith(p) for p in prefixes):
            return fam
    return None


def families_used(ctx):
    """{family: first line where the file uses it} from imports and fully qualified names."""
    first = {}

    def note(fam, ln):
        if fam is not None and (fam not in first or ln < first[fam]):
            first[fam] = ln

    for n in walk(ctx.root, skip=frozenset({"import_declaration", "package_declaration"})):
        t = n.type
        if t == "import_declaration":
            body = "".join(text(c) for c in n.children if c.type not in ("import", "static", ";"))
            note(_family("".join(body.split()) + ("" if body.endswith("*") else ".")), n.start_point[0] + 1)
        elif t in ("scoped_type_identifier", "scoped_identifier", "field_access"):
            p = n.parent
            if p is not None and p.type == t:
                continue  # only the outermost name of a chain
            note(_family(_flat(n)), n.start_point[0] + 1)
    return first


def vendor_mixing(ctx, path):
    first = families_used(ctx)
    if len(first) < 2:
        return []
    order = sorted(first, key=lambda f: (first[f], f))
    return [_item(path, first[order[1]], len(order) - 1,
                  f"This file uses the clients of {', '.join(order)}; keep one system per file.")]


# ---------------------------------------------------------------- 2. duplication

WINDOW = 5
MIN_TOKENS = 40
# A window made of at most this many distinct statement shapes is a list (registrations, field copies,
# unrolled byte shifts): it repeats itself, it is not a clone of other code.
MAX_SHAPES_IN_LIST = 2
_LITERALS = frozenset({"decimal_integer_literal", "hex_integer_literal", "octal_integer_literal",
                       "binary_integer_literal", "decimal_floating_point_literal", "hex_floating_point_literal",
                       "character_literal", "string_literal", "text_block", "true", "false", "null_literal"})


def _tokens(stmt):
    out = []
    stack = [stmt]
    while stack:
        n = stack.pop()
        t = n.type
        if t in _COMMENTS:
            continue
        if t in _LITERALS:
            out.append("L")
        elif n.child_count == 0:
            out.append("I" if t == "identifier" else "T" if t == "type_identifier" else text(n))
        else:
            stack.extend(reversed(n.children))
    return out


def blocks(ctx):
    """(block node, its direct child statements) for every block with at least WINDOW statements."""
    for n in walk(ctx.root):
        if n.type in ("block", "constructor_body"):
            stmts = [c for c in n.named_children if c.type not in _COMMENTS]
            if len(stmts) >= WINDOW:
                yield n, stmts


def duplication(ctxs):
    """ctxs: list of (ctx, path). Returns items over all files."""
    groups = {}
    blist = []  # (path, ctx, stmts)
    for ctx, path in ctxs:
        for blk, stmts in blocks(ctx):
            bi = len(blist)
            blist.append((path, stmts))
            toks = [_tokens(s) for s in stmts]
            shapes = [" ".join(t) for t in toks]
            lens = [len(t) for t in toks]
            for i in range(len(stmts) - WINDOW + 1):
                win = shapes[i:i + WINDOW]
                if sum(lens[i:i + WINDOW]) < MIN_TOKENS or len(set(win)) <= MAX_SHAPES_IN_LIST:
                    continue
                key = " ".join(win)
                groups.setdefault(key, []).append((bi, i))
    dup = {}  # (bi, stmt index) -> partner (bi, i) of the first duplicated window that holds it
    for wins in groups.values():
        if len(wins) < 2:
            continue
        for bi, i in wins:
            partner = next(((b2, j) for b2, j in wins if b2 != bi or abs(j - i) >= WINDOW), None)
            if partner is None:
                continue
            for k in range(i, i + WINDOW):
                if (bi, k) not in dup or (partner, i) < dup[(bi, k)]:
                    dup[(bi, k)] = (partner, i)
    items = []
    for bi, (path, stmts) in enumerate(blist):
        k = 0
        while k < len(stmts):
            if (bi, k) not in dup:
                k += 1
                continue
            start = k
            while k < len(stmts) and (bi, k) in dup:
                k += 1
            (pb, pj), _ = dup[(bi, start)]
            ppath, pstmts = blist[pb]
            where = f"{os.path.basename(ppath)}:{pstmts[pj].start_point[0] + 1}"
            items.append(_item(path, stmts[start], k - start,
                               f"These {k - start} statements repeat the code at {where}; extract a shared method."))
    return items


# ---------------------------------------------------------------- 3. resource_leaks

JDBC_CALLS = frozenset({"getConnection", "prepareStatement", "prepareCall", "createStatement", "executeQuery",
                        "getGeneratedKeys", "getResultSet"})
_RESULT_SET_CALLS = frozenset({"executeQuery", "getGeneratedKeys", "getResultSet"})


def _in_resource_spec(node, scope):
    p = node.parent
    while p is not None and not _is(p, scope):
        if p.type == "resource_specification":
            return True
        if p.type in TYPE_BODIES:
            return False
        p = p.parent
    return False


def _managed(name, scope, after):
    """True if local `name` is a try-with-resources resource, or is closed in a finally block, after byte `after`,
    or leaves the method (returned, stored in a field): then its owner closes it."""
    for n in walk(scope, skip=TYPE_BODIES):
        t = n.type
        if n.end_byte <= after:
            continue
        if t == "resource":
            val = n.child_by_field_name("value")
            if n.named_child_count == 1 and n.named_children[0].type == "identifier" and \
                    text(n.named_children[0]) == name:
                return True
            if val is not None and val.type == "identifier" and text(val) == name:
                return True
        elif t == "finally_clause":
            for m in walk(n):
                if m.type != "method_invocation":
                    continue
                mname = text(m.child_by_field_name("name"))
                obj = m.child_by_field_name("object")
                if mname == "close" and obj is not None and text(obj) == name:
                    return True
                if "close" in mname.lower() or "release" in mname.lower():
                    args = m.child_by_field_name("arguments")
                    if args is not None and any(a.type == "identifier" and text(a) == name
                                                for a in args.named_children):
                        return True
        elif t == "return_statement" and n.start_byte > after:
            if any(c.type == "identifier" and text(c) == name for c in n.named_children):
                return True
        elif t == "assignment_expression" and n.start_byte > after:
            left, right = n.child_by_field_name("left"), n.child_by_field_name("right")
            if left is not None and left.type == "field_access" and right is not None and \
                    right.type == "identifier" and text(right) == name:
                return True
    return False


def _uses_jdbc(ctx):
    return "postgres" in families_used(ctx)


def resource_leaks(ctx, path):
    if not _uses_jdbc(ctx):
        return []  # the call names are common in other libraries; only a JDBC file can leak JDBC resources
    items = []
    for n in walk(ctx.root):
        if n.type != "method_invocation":
            continue
        name = text(n.child_by_field_name("name"))
        if name not in JDBC_CALLS:
            continue
        scope = _method_scope(n)
        if scope is None or scope.type == "field_declaration":
            continue  # a field owns the resource; its class closes it
        if _in_resource_spec(n, scope):
            continue
        p, child = _up(n)
        if p is None:
            continue
        if p.type == "return_statement":
            continue
        if p.type == "lambda_expression" and _is(p.child_by_field_name("body"), child):
            continue
        if name == "getConnection" and not _jdbc_connection(n, p, child):
            continue  # many domain objects have a getConnection() getter
        var = None
        if p.type == "variable_declarator" and _is(p.child_by_field_name("value"), child):
            var = text(p.child_by_field_name("name"))
        elif p.type == "assignment_expression" and _is(p.child_by_field_name("right"), child):
            left = p.child_by_field_name("left")
            if left is None or left.type != "identifier" or text(left) not in _declared_names(scope):
                continue  # stored in a field: the object owns it
            var = text(left)
        if var is not None and _managed(var, scope, n.start_byte):
            continue
        if name in _RESULT_SET_CALLS:
            obj = n.child_by_field_name("object")
            if obj is not None and obj.type == "identifier" and _statement_closed(text(obj), scope):
                continue  # closing a Statement closes its ResultSet
        what = "ResultSet" if name in _RESULT_SET_CALLS else "Connection" if name == "getConnection" else "Statement"
        items.append(_item(path, n, 1, f"Open the {what} from {name}() in a try-with-resources so it is always closed."))
    return items


_CONNECTION_USES = frozenset({"prepareStatement", "createStatement", "prepareCall", "getMetaData", "setAutoCommit",
                              "commit", "rollback", "createArrayOf", "setTransactionIsolation", "setReadOnly"})


def _jdbc_connection(n, p, child):
    """True only with syntactic evidence that getConnection() returns a java.sql.Connection: the receiver is
    DriverManager or a data source, the result is used as a Connection, or it is stored in a `Connection` local."""
    obj = n.child_by_field_name("object")
    recv = _flat(obj).split(".")[-1].lower() if obj is not None else ""
    if recv == "drivermanager" or recv.endswith(("datasource", "ds", "pool")):
        return True
    if p.type == "method_invocation" and _is(p.child_by_field_name("object"), child):
        return text(p.child_by_field_name("name")) in _CONNECTION_USES
    if p.type == "variable_declarator" and p.parent is not None and p.parent.type == "local_variable_declaration":
        return _simple_type(p.parent.child_by_field_name("type")) == "Connection"
    return False


def _statement_closed(name, scope):
    for n in walk(scope, skip=TYPE_BODIES):
        if n.type == "resource":
            nm = n.child_by_field_name("name")
            if nm is not None and text(nm) == name:
                return True
            if n.named_child_count == 1 and text(n.named_children[0]) == name:
                return True
    return _managed(name, scope, -1)


# ---------------------------------------------------------------- 4. unbounded_state

_COLLECTION_SUFFIXES = ("Map", "Set", "List", "Queue", "Deque", "Collection")
GROW = frozenset({"add", "addAll", "addFirst", "addLast", "put", "putAll", "putIfAbsent", "computeIfAbsent",
                  "compute", "merge", "offer", "offerFirst", "offerLast", "push"})
SHRINK = frozenset({"remove", "removeIf", "removeAll", "retainAll", "clear", "poll", "pollFirst", "pollLast", "pop",
                    "removeFirst", "removeLast", "take", "drainTo", "removeLastOccurrence", "removeFirstOccurrence",
                    "pollFirstEntry", "pollLastEntry", "computeIfPresent"})
VIEWS = frozenset({"keySet", "values", "entrySet", "iterator", "listIterator", "navigableKeySet", "descendingMap",
                   "descendingKeySet", "headMap", "tailMap", "subMap", "headSet", "tailSet", "subSet", "subList",
                   "asMap"})
_BOUNDED_TYPES = ("WeakHashMap", "EvictingQueue", "ArrayBlockingQueue")
_INIT_SCOPES = frozenset({"constructor_declaration", "compact_constructor_declaration", "static_initializer",
                          "field_declaration"})


def _simple_type(type_node):
    t = type_node
    if t is not None and t.type == "generic_type":
        t = t.named_children[0] if t.named_child_count else None
    return _flat(t).split(".")[-1] if t is not None else ""


def _collection_fields(td):
    body = td.body
    if body is None:
        return []
    children = list(body.children)
    for c in list(children):
        if c.type == "enum_body_declarations":
            children.extend(c.children)
    out = []
    for c in children:
        if c.type != "field_declaration":
            continue
        tname = _simple_type(c.child_by_field_name("type"))
        if not tname.endswith(_COLLECTION_SUFFIXES) or tname.startswith(_BOUNDED_TYPES):
            continue
        for d in c.children:
            if d.type != "variable_declarator":
                continue
            val = d.child_by_field_name("value")
            if val is not None and val.type == "object_creation_expression" and \
                    any(x.type == "class_body" for x in val.children) and b"removeEldestEntry" in val.text:
                continue  # LinkedHashMap that evicts its eldest entry is bounded
            out.append((text(d.child_by_field_name("name")), d))
    return out


def _receiver(obj):
    """Field name if obj is `name` or `this.name`, else None. Second value: True if written with `this.`."""
    if obj is None:
        return None, False
    if obj.type == "identifier":
        return text(obj), False
    if obj.type == "field_access":
        o = obj.child_by_field_name("object")
        if o is not None and o.type == "this":
            return text(obj.child_by_field_name("field")), True
    return None, False


def _view_root(obj):
    """Follow `x.keySet().iterator()...` back to x. Returns (name, explicit_this, last view name) or None."""
    last = None
    while obj is not None and obj.type == "method_invocation":
        nm = text(obj.child_by_field_name("name"))
        if nm not in VIEWS:
            return None
        last = last or nm
        obj = obj.child_by_field_name("object")
    name, this = _receiver(obj)
    return (name, this, last) if name is not None else None


def _in_init(node, td_body):
    p = node.parent
    while p is not None and not _is(p, td_body):
        if p.type in _INIT_SCOPES:
            return True
        if p.type == "block" and p.parent is not None and _is(p.parent, td_body):
            return True  # instance initializer
        p = p.parent
    return False


_REMAPS = frozenset({"compute", "merge"})
_NEVER_NULL_REFS = frozenset({"Integer::sum", "Long::sum", "Double::sum", "Integer::max", "Long::max", "Math::max",
                              "Math::min", "BigDecimal::add", "BigInteger::add", "String::concat"})


def _may_remove(call):
    """compute() and merge() remove the entry when the function returns null. True if the function can:
    it returns a null literal, or it is a method reference (its body is not visible here)."""
    args = call.child_by_field_name("arguments")
    fn = args.named_children[-1] if args is not None and args.named_child_count else None
    if fn is None:
        return False
    if fn.type == "method_reference":
        return _flat(fn) not in _NEVER_NULL_REFS
    for x in walk(fn):
        if x.type == "null_literal":
            p, child = _up(x)
            if p is not None and (p.type in ("return_statement", "lambda_expression") or (
                    p.type == "ternary_expression" and not _is(p.child_by_field_name("condition"), child))):
                return True
    return False


def _has_iterator_remove(node):
    scope = _method_scope(node)
    return scope is not None and any(
        m.type == "method_invocation" and text(m.child_by_field_name("name")) == "remove"
        and m.child_by_field_name("arguments").named_child_count == 0 for m in walk(scope))


def _in_comparison(node):
    p, _ = _up(node)
    return p is not None and p.type == "binary_expression" and \
        text(p.child_by_field_name("operator")) in ("<", ">", "<=", ">=", "==")


def unbounded_state(ctx, path):
    items = []
    for td in ctx.types:
        if td.name.split(".")[-1].endswith("Builder"):
            continue  # a builder lives for one build; its lists are not long-lived state
        fields = _collection_fields(td)
        if not fields:
            continue
        names = {nm for nm, _ in fields}
        grows, shrinks = set(), set()
        local_cache = {}

        def shadowed(node, name):
            scope = _method_scope(node)
            if scope is None or scope.type == "field_declaration":
                return False
            if scope.id not in local_cache:
                local_cache[scope.id] = _declared_names(scope)
            return name in local_cache[scope.id]

        for n in walk(td.body):
            t = n.type
            if t == "method_invocation":
                mname = text(n.child_by_field_name("name"))
                obj = n.child_by_field_name("object")
                name, this = _receiver(obj)
                if name in names:
                    if mname == "size" and _in_comparison(n):
                        shrinks.add(name)  # `if (map.size() >= MAX)` guards the growth: bounded
                    elif mname in SHRINK or (mname in _REMAPS and _may_remove(n)):
                        shrinks.add(name)
                    elif mname in GROW and (this or not shadowed(n, name)) and not _in_init(n, td.body):
                        grows.add(name)
                if mname in ("iterator", "listIterator"):
                    root = _view_root(n)
                    if root is not None and root[0] in names and _has_iterator_remove(n):
                        shrinks.add(root[0])  # it.remove() in the same method
                elif mname in SHRINK and name is None:
                    root = _view_root(obj)  # name.keySet().removeIf(...), name.values().remove(x), ...
                    if root is not None and root[0] in names:
                        shrinks.add(root[0])
            elif t == "assignment_expression":
                left = n.child_by_field_name("left")
                name, _ = _receiver(left)
                if name in names and not _in_init(n, td.body):
                    shrinks.add(name)
        for name, decl in fields:
            if name in grows and name not in shrinks:
                items.append(_item(path, decl, 1, f"Field '{name}' only grows; remove entries or bound its size."))
    return items


# ---------------------------------------------------------------- 5. randomness

_RANDOM_CALLS = {"randomUUID": ("UUID", "java.util.UUID"), "random": ("Math", "java.lang.Math", "StrictMath"),
                 "current": ("ThreadLocalRandom", "java.util.concurrent.ThreadLocalRandom")}
_RANDOM_STATIC_IMPORTS = {"java.util.UUID.randomUUID": "randomUUID", "java.lang.Math.random": "random",
                          "java.util.concurrent.ThreadLocalRandom.current": "current"}
_RANDOM_TYPES = frozenset({"Random", "SecureRandom", "SplittableRandom"})
_SEED_SOURCES = frozenset({"currentTimeMillis", "nanoTime", "now", "randomUUID", "random", "nextLong", "nextInt",
                           "generateSeed", "current"})
_ELAPSED_OPS = frozenset({"-", "<", ">", "<=", ">=", "==", "!="})
_TEXT_CALLS = frozenset({"valueOf", "toString", "toHexString", "toUnsignedString", "format", "formatted", "append",
                         "nameUUIDFromBytes", "setSeed"})


def _static_imports(ctx):
    out = set()
    for c in ctx.root.children:
        if c.type == "import_declaration" and any(x.type == "static" for x in c.children):
            nm = "".join("".join(text(x) for x in c.children if x.type not in ("import", "static", ";")).split())
            if nm in _RANDOM_STATIC_IMPORTS:
                out.add(_RANDOM_STATIC_IMPORTS[nm])
    return out


def _concat_has_string(node):
    """True if node is part of a + chain that holds a string literal."""
    top = node
    while True:
        p, _ = _up(top)
        if p is not None and p.type == "binary_expression" and text(p.child_by_field_name("operator")) == "+":
            top = p
        else:
            break
    return top.type == "binary_expression" and any(x.type in ("string_literal", "text_block") for x in walk(top))


def _nano_use(node):
    """'elapsed', 'id' or None (cannot tell) for one place where a nanoTime value is used."""
    p, child = _up(node)
    if p is None:
        return None
    if p.type == "binary_expression":
        op = text(p.child_by_field_name("operator"))
        if op in _ELAPSED_OPS:
            return "elapsed"
        if op == "+" and _concat_has_string(node):
            return "id"
        return None
    if p.type == "argument_list":
        call = p.parent
        if call is not None and call.type == "method_invocation" and text(call.child_by_field_name("name")) in _TEXT_CALLS:
            return "id"
        if call is not None and call.type == "object_creation_expression" and \
                _simple_type(call.child_by_field_name("type")) in _RANDOM_TYPES:
            return "id"
    return None


def _nano_flag(n):
    """Flag System.nanoTime() only when its value clearly becomes an id, a string or a seed."""
    p, child = _up(n)
    var = None
    if p is not None and p.type == "variable_declarator" and _is(p.child_by_field_name("value"), child):
        var = text(p.child_by_field_name("name"))
    elif p is not None and p.type == "assignment_expression" and _is(p.child_by_field_name("right"), child):
        var = text(p.child_by_field_name("left")).replace("this.", "")
    if var is None:
        return _nano_use(n) == "id"
    scope = _method_scope(n)
    if scope is None or scope.type == "field_declaration":
        return False
    uses = [_nano_use(x) for x in walk(scope, skip=TYPE_BODIES)
            if x.type == "identifier" and text(x) == var and x.start_byte > n.end_byte]
    return "id" in uses and "elapsed" not in uses


def randomness(ctx, path):
    items = []
    imported = _static_imports(ctx)
    for n in walk(ctx.root):
        t = n.type
        if t == "method_invocation":
            name = text(n.child_by_field_name("name"))
            obj = n.child_by_field_name("object")
            if name in _RANDOM_CALLS:
                if (obj is None and name in imported) or (obj is not None and _flat(obj) in _RANDOM_CALLS[name]):
                    owner = _RANDOM_CALLS[name][0]
                    items.append(_item(path, n, 1, f"{owner}.{name}() differs on each run; inject the source "
                                                   f"(a Supplier or a seeded generator) so the value is reproducible."))
            elif name == "nanoTime" and obj is not None and _flat(obj) in ("System", "java.lang.System"):
                if _nano_flag(n):
                    items.append(_item(path, n, 1, "System.nanoTime() used as a value differs on each run; "
                                                   "use it only to measure elapsed time."))
        elif t == "object_creation_expression":
            tname = _simple_type(n.child_by_field_name("type"))
            if tname not in _RANDOM_TYPES:
                continue
            args = n.child_by_field_name("arguments")
            if tname != "SecureRandom" and args is not None and args.named_child_count > 0 and not any(
                    m.type == "method_invocation" and text(m.child_by_field_name("name")) in _SEED_SOURCES
                    for m in walk(args)):
                continue  # a fixed or injected seed gives the same sequence on each run
            items.append(_item(path, n, 1, f"new {tname}() differs on each run; inject the generator "
                                           f"or give it a fixed seed."))
    return items


# ---------------------------------------------------------------- entry point

def analyze(files, root=None) -> dict:
    """files: list of absolute paths of .java files (main code only; the caller filters).
    Returns {name: {"value": int, "items": [{"file", "line", "points", "why"}]}} for each name in NAMES.
    value == sum of points. A file that does not parse is skipped."""
    out = {n: [] for n in NAMES}
    ctxs = []
    for f in sorted(files):
        try:
            ctx = read_ctx(f)
        except OSError:
            continue
        if ctx.has_error:
            continue
        path = os.path.relpath(f, root) if root else f
        ctxs.append((ctx, path))
        out["vendor_mixing"] += vendor_mixing(ctx, path)
        out["resource_leaks"] += resource_leaks(ctx, path)
        out["unbounded_state"] += unbounded_state(ctx, path)
        out["randomness"] += randomness(ctx, path)
    out["duplication"] = duplication(ctxs)
    res = {}
    for n in NAMES:
        items = sorted(out[n], key=lambda x: (x["file"], x["line"], x["why"]))
        res[n] = {"value": sum(i["points"] for i in items), "items": items}
    return res
