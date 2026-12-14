import pytest

from rlab import naming, readability
from rlab.core import FileCtx


def _breakdown(body, extra_members=""):
    ctx = FileCtx("R.java", f"class R {{ {extra_members} void f() {{ {body} }} }}".encode())
    assert not ctx.has_error
    return readability.analyze(ctx)["extra"]["breakdown"]


@pytest.mark.parametrize("body,kind", [
    ("while ((line = next()) != null) { use(line); }", "assign_as_value"),
    ("arr[i++] = 1;", "update_in_expression"),
    ("int v = a ? b : c ? d : e;", "nested_ternary"),
    ("if (a) run();", "omitted_braces"),
    ("for (int i = 0; i < n; i++) run();", "omitted_braces"),
    ("if (a && b || c) { }", "mixed_and_or"),
    ("if (a && b && c && d && e) { }", "long_condition"),
])
def test_each_atom_gives_one_point(body, kind):
    assert _breakdown(body) == {kind: 1}


@pytest.mark.parametrize("body", [
    "x = 1;", "i++;", "for (int i = 0; i < n; i++) { run(); }", "if ((a && b) || c) { }",
    "if (a) { } else if (b) { } else { }", "int v = a ? b : c;", "if (a && b && c) { }",
])
def test_plain_code_gives_no_points(body):
    assert _breakdown(body) == {}


def test_only_statements_deeper_than_three_count():
    deep = "if (a) { if (b) { if (c) { if (d) { g(); } } } }"
    assert _breakdown(deep) == {"deep_statement": 1}
    chain = "if (a) { } else if (b) { } else if (c) { } else if (d) { if (e) { if (f) { g(); } } }"
    assert _breakdown(chain) == {}  # an else-if chain does not add depth


def test_long_code_line_counts_but_long_comment_does_not():
    assert _breakdown("int v = " + " + ".join(["value"] * 20) + ";") == {"long_line": 1}
    assert _breakdown("\n// " + "word " * 40 + "\n") == {}


def test_one_huge_line_costs_more_than_one_point():
    assert _breakdown("int v = " + " + ".join(["value"] * 125) + ";") == {"long_line": 8}  # 1000 characters


def test_parameters_above_four_count():
    ctx = FileCtx("R.java", b"class R { void f(int a1, int a2, int a3, int a4, int a5, int a6) { } }")
    assert readability.analyze(ctx)["extra"]["breakdown"] == {"many_params": 2}


def _naming(src):
    ctx = FileCtx("N.java", src.encode())
    assert not ctx.has_error
    return naming.analyze(ctx)


@pytest.mark.parametrize("member,points", [
    ("int isReady() { return 1; }", 2),
    ("boolean isReady() { return true; }", 0),
    ("CompletableFuture<Boolean> isRegistered() { return f; }", 0),
    ("int setName(String name) { return 1; }", 2),
    ("Names setName(String name) { this.name = name; return this; }", 0),
    ("void getThing() { }", 2),
    ("@Override public int isReady() { return 1; }", 0),
    ("String isOpen;", 2),
    ("boolean isOpen;", 0),
])
def test_name_lies(member, points):
    assert _naming(f"class Names {{ String name; {member} }}")["extra"]["breakdown"]["name_lies"] == points


def test_single_letter_names_only_where_allowed():
    src = """class Names { void run(java.util.List<String> items) {
      int q = 1;
      for (int i = 0; i < 3; i++) { }
      try { run(); } catch (Exception e) { }
      items.forEach(x -> use(x)); } }"""
    assert _naming(src)["extra"]["breakdown"]["single_letter"] == 1


def test_unclear_parts_and_codebase_vocabulary():
    res = {"naming": _naming("class Names { int kmfCnt; String userName; long timestamp; }")}
    assert res["naming"]["extra"]["breakdown"]["unclear_name"] == 1  # kmf
    naming.finalize(res, vocab=frozenset({"kmf"}))
    assert res["naming"]["extra"]["breakdown"]["unclear_name"] == 0 and res["naming"]["value"] == 0


@pytest.mark.parametrize("word,ok", [("handlers", True), ("oldest", True), ("validators", True), ("timestamp", True),
                                     ("online", True), ("unregister", True), ("kmf", False), ("hkdf", False),
                                     ("uak", False), ("xyzzy", False)])
def test_word_rules(word, ok):
    assert naming.is_word(word) is ok


def test_joining_a_whole_file_into_one_line_costs_points():
    src = "package a.b;\nimport java.util.List;\nclass R {\n" + "".join(f"  int f{i}() {{ return {i}; }}\n" for i in range(40)) + "}\n"
    golfed = " ".join(src.split())
    before = readability.analyze(FileCtx("R.java", src.encode()))["value"]
    after = readability.analyze(FileCtx("R.java", golfed.encode()))["value"]
    assert before == 0 and after > 5
