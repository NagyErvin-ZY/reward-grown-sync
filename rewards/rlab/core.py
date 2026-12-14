"""Shared parsing helpers for all rewards.

Syntax only: tree-sitter-java, no build, no type resolution. Every function is deterministic.
"""
import re

import tree_sitter_java
from tree_sitter import Language, Parser

LANG = Language(tree_sitter_java.language())
_PARSER = None

TYPE_DECLS = frozenset({"class_declaration", "interface_declaration", "enum_declaration",
                        "record_declaration", "annotation_type_declaration"})
METHOD_DECLS = frozenset({"method_declaration", "constructor_declaration", "compact_constructor_declaration"})
TYPE_BODIES = frozenset({"class_body", "interface_body", "enum_body", "annotation_type_body"})

# Statements and declarations. The size reward counts these; the readability reward uses them for depth.
STATEMENTS = frozenset({
    "local_variable_declaration", "expression_statement", "if_statement", "for_statement",
    "enhanced_for_statement", "while_statement", "do_statement", "return_statement", "throw_statement",
    "break_statement", "continue_statement", "yield_statement", "try_statement", "try_with_resources_statement",
    "synchronized_statement", "assert_statement", "explicit_constructor_invocation",
})
DECLARATIONS = frozenset({
    "field_declaration", "constant_declaration", "method_declaration", "constructor_declaration",
    "compact_constructor_declaration", "class_declaration", "interface_declaration", "enum_declaration",
    "record_declaration", "annotation_type_declaration", "annotation_type_element_declaration",
    "enum_constant", "static_initializer", "catch_clause", "finally_clause",
})
# A switch is a statement only when its parent holds statements (a value switch is part of an expression).
STATEMENT_PARENTS = frozenset({"block", "switch_block_statement_group", "labeled_statement", "if_statement",
                               "for_statement", "enhanced_for_statement", "while_statement", "do_statement",
                               "switch_rule", "constructor_body"})

TEST_PATH = re.compile(r"(^|/)(src/test|src/testFixtures|src/it|src/jmh|src/integrationTest|test|tests|"
                       r"jmh-benchmarks|test-common|test-utils|testkit|benchmarks?)(/|$)")
GENERATED_PATH = re.compile(r"(^|/)(generated|generated-sources|gen-java|target|build|\.git)(/|$)")


def parser():
    global _PARSER
    if _PARSER is None:
        _PARSER = Parser(LANG)
    return _PARSER


def walk(node, skip=frozenset()):
    """Pre-order walk. A node whose type is in `skip` is not entered (the start node is always entered)."""
    stack = [node]
    first = True
    while stack:
        n = stack.pop()
        yield n
        if not first and n.type in skip:
            continue
        first = False
        stack.extend(reversed(n.children))


def text(node):
    return node.text.decode("utf-8", "replace") if node is not None else ""


def line(node):
    return node.start_point[0] + 1


def field(node, name):
    return node.child_by_field_name(name) if node is not None else None


def is_statement_switch(node):
    return node.type == "switch_expression" and node.parent is not None and node.parent.type in STATEMENT_PARENTS


def logical_op(node):
    """Return '&&' or '||' if node is a binary logical expression, else None."""
    if node is not None and node.type == "binary_expression":
        op = node.child_by_field_name("operator")
        if op is not None and op.type in ("&&", "||"):
            return op.type
    return None


def logical_chain_ops(node):
    """Operators of one flat chain of && and || in source order. Parentheses start a new chain."""
    op = logical_op(node)
    if op is None:
        return []
    return logical_chain_ops(node.child_by_field_name("left")) + [op] + logical_chain_ops(node.child_by_field_name("right"))


def is_chain_root(node):
    """True for a logical binary expression that is not a direct operand of another one."""
    return logical_op(node) is not None and logical_op(node.parent) is None


def modifiers_text(decl):
    for c in decl.children:
        if c.type == "modifiers":
            return text(c)
    return ""


def has_annotation(decl, name):
    for c in decl.children:
        if c.type == "modifiers":
            for a in c.children:
                if a.type in ("marker_annotation", "annotation"):
                    n = a.child_by_field_name("name")
                    if n is not None and text(n).split(".")[-1] == name:
                        return True
    return False


class Method:
    __slots__ = ("node", "name", "owner", "line", "body", "is_ctor", "is_static")

    def __init__(self, node, owner):
        self.node = node
        self.owner = owner
        self.is_ctor = node.type != "method_declaration"
        name = node.child_by_field_name("name")
        self.name = text(name) if name is not None else "<init>"
        self.line = line(node)
        self.body = node.child_by_field_name("body")
        self.is_static = "static" in modifiers_text(node).split()


class TypeDecl:
    __slots__ = ("node", "name", "kind", "line", "body", "methods", "fields", "static_fields")

    def __init__(self, node, qualified_name):
        self.node = node
        self.kind = node.type.replace("_declaration", "")
        self.name = qualified_name
        self.line = line(node)
        self.body = node.child_by_field_name("body")
        self.methods = []
        self.fields = set()
        self.static_fields = set()


class FileCtx:
    """One parsed Java file and its declarations."""

    def __init__(self, path, src):
        self.path = path
        self.src = src
        self.tree = parser().parse(src)
        self.root = self.tree.root_node
        self.has_error = self.root.has_error
        self.types = []
        self.methods = []
        self._collect(self.root, None, "")
        self._code_rows = None

    def _collect(self, node, owner, prefix):
        """Find types and methods. A method belongs to the nearest named type, or to '<anon>' inside an anonymous class."""
        stack = [(node, owner, prefix)]
        while stack:
            n, own, pre = stack.pop()
            t = n.type
            if t in TYPE_DECLS:
                nm = n.child_by_field_name("name")
                qn = (pre + "." if pre else "") + text(nm)
                td = TypeDecl(n, qn)
                self.types.append(td)
                self._members(td)
                own, pre = td, qn
            elif t in METHOD_DECLS:
                m = Method(n, own)
                self.methods.append(m)
                if own is not None and n.parent is not None and self._is_member_of(n, own):
                    own.methods.append(m)
            elif t == "object_creation_expression" and any(c.type == "class_body" for c in n.children):
                own = None  # methods of an anonymous class do not belong to the enclosing named type
            for c in reversed(n.children):
                stack.append((c, own, pre))

    @staticmethod
    def _is_member_of(method_node, td):
        p = method_node.parent
        if p is not None and p.type == "enum_body_declarations":
            p = p.parent
        return p is not None and td.body is not None and p.id == td.body.id

    @staticmethod
    def _members(td):
        body = td.body
        if body is None:
            return
        children = list(body.children)
        for c in list(children):
            if c.type == "enum_body_declarations":
                children.extend(c.children)
        for c in children:
            if c.type in ("field_declaration", "constant_declaration"):
                static = td.kind == "interface" or "static" in modifiers_text(c).split()
                for d in c.children:
                    if d.type == "variable_declarator":
                        nm = text(d.child_by_field_name("name"))
                        (td.static_fields if static else td.fields).add(nm)
        if td.kind == "record":
            params = td.node.child_by_field_name("parameters")
            if params is not None:
                for p in params.children:
                    if p.type == "formal_parameter":
                        td.fields.add(text(p.child_by_field_name("name")))

    @property
    def code_rows(self):
        """Rows (0-based) that hold at least one token that is not a comment."""
        if self._code_rows is None:
            rows = set()
            stack = [self.root]
            while stack:
                n = stack.pop()
                if n.type in ("line_comment", "block_comment"):
                    continue
                if n.child_count == 0:
                    rows.update(range(n.start_point[0], n.end_point[0] + 1))
                else:
                    stack.extend(n.children)
            self._code_rows = rows
        return self._code_rows


def read_ctx(path):
    with open(path, "rb") as f:
        return FileCtx(path, f.read())


def java_files(root, include_tests=False):
    import os
    out = []
    for d, dirs, files in os.walk(root):
        dirs[:] = sorted(x for x in dirs if not x.startswith(".") and x not in ("target", "build", "node_modules"))
        rel = os.path.relpath(d, root).replace(os.sep, "/")
        rel = "" if rel == "." else rel
        if GENERATED_PATH.search(rel):
            continue
        if not include_tests and TEST_PATH.search(rel):
            continue
        for f in sorted(files):
            if f.endswith(".java"):
                out.append(os.path.join(d, f))
    return out
