import os

from conftest import FIXTURES

from rlab import glue

GLUE = os.path.join(FIXTURES, "glue")


def run(*names, root=GLUE):
    return glue.analyze([os.path.join(GLUE, n) for n in names], root=root)


def lines(res, name):
    return [(i["file"], i["line"], i["points"]) for i in res[name]["items"]]


def check_sums(res):
    assert set(res) == set(glue.NAMES)
    for n in glue.NAMES:
        assert res[n]["value"] == sum(i["points"] for i in res[n]["items"])


# ---------------------------------------------------------------- vendor_mixing

def test_vendor_mixing_counts_families_minus_one_at_the_second_family():
    res = run("MixedVendors.java", "FqnVendors.java", "OneVendor.java")
    check_sums(res)
    assert lines(res, "vendor_mixing") == [("FqnVendors.java", 9, 1), ("MixedVendors.java", 6, 2)]
    assert res["vendor_mixing"]["value"] == 3
    mixed = res["vendor_mixing"]["items"][1]["why"]
    assert "kafka" in mixed and "postgres" in mixed and "nats" in mixed


def test_vendor_mixing_ignores_package_strings_comments_and_similar_prefixes():
    assert run("OneVendor.java")["vendor_mixing"] == {"value": 0, "items": []}


# ---------------------------------------------------------------- duplication

def test_duplication_finds_type2_clone_across_files_only():
    res = run("CloneA.java", "CloneB.java")
    check_sums(res)
    # 7 statements of exportOrders and 7 of exportUsers; register (a list), small (< 40 tokens)
    # and score (one operator differs) are not clones.
    assert lines(res, "duplication") == [("CloneA.java", 8, 7), ("CloneB.java", 9, 7)]
    assert res["duplication"]["value"] == 14
    assert "CloneB.java:9" in res["duplication"]["items"][0]["why"]


def test_duplication_needs_two_files_here():
    assert run("CloneA.java")["duplication"]["value"] == 0


def _block_source(stmts):
    body = "\n".join("        " + s for s in stmts)
    return f"class S {{\n    void m() {{\n{body}\n    }}\n}}\n"


_SHAPES = [
    'Order order = repository.find(id, "orders", 10);',
    'if (order.total() > limit) { audit.warn("big", order.id()); }',
    'String text = formatter.format(order, Locale.ROOT, true);',
    'sink.write(text.getBytes(StandardCharsets.UTF_8), 0, 64);',
    'metrics.counter("written", "kind", order.kind()).increment();',
]


def test_duplication_same_block_counts_only_non_overlapping_windows(tmp_path):
    # A B C D A B C D A: the two equal windows share statement 4, so they overlap: no clone.
    overlap = tmp_path / "Overlap.java"
    overlap.write_text(_block_source(_SHAPES[:4] * 2 + _SHAPES[:1]))
    assert glue.analyze([str(overlap)])["duplication"]["value"] == 0
    # A B C D E A B C D E: two disjoint equal windows: all 10 statements, one run.
    twice = tmp_path / "Twice.java"
    twice.write_text(_block_source(_SHAPES * 2))
    res = glue.analyze([str(twice)])
    assert [(i["line"], i["points"]) for i in res["duplication"]["items"]] == [(3, 10)]
    assert res["duplication"]["items"][0]["file"] == str(twice)  # absolute path when root is None


# ---------------------------------------------------------------- resource_leaks

def test_resource_leaks_flags_unclosed_jdbc_resources_only():
    res = run("JdbcLeaks.java", "NotJdbc.java")
    check_sums(res)
    assert lines(res, "resource_leaks") == [("JdbcLeaks.java", 18, 1), ("JdbcLeaks.java", 19, 1),
                                            ("JdbcLeaks.java", 20, 1), ("JdbcLeaks.java", 26, 1),
                                            ("JdbcLeaks.java", 27, 1), ("JdbcLeaks.java", 27, 1)]
    assert res["resource_leaks"]["value"] == 6


# ---------------------------------------------------------------- unbounded_state

def test_unbounded_state_flags_fields_that_only_grow():
    res = run("GrowingState.java")
    check_sums(res)
    # sessions, auditLog, seen, hits; every other field shrinks, is bounded, never grows or is in a builder.
    assert lines(res, "unbounded_state") == [("GrowingState.java", 7, 1), ("GrowingState.java", 8, 1),
                                             ("GrowingState.java", 9, 1), ("GrowingState.java", 24, 1)]
    assert "'hits'" in res["unbounded_state"]["items"][3]["why"]


# ---------------------------------------------------------------- randomness

def test_randomness_flags_run_dependent_sources_only():
    res = run("Randomness.java")
    check_sums(res)
    assert [i["line"] for i in res["randomness"]["items"]] == [11, 13, 16, 17, 18, 19, 20, 21, 22, 24, 25]
    assert res["randomness"]["value"] == 11


# ---------------------------------------------------------------- whole interface

def test_empty_list():
    assert glue.analyze([]) == {n: {"value": 0, "items": []} for n in glue.NAMES}


def test_file_with_syntax_error_is_skipped():
    # Broken.java mixes kafka and postgres and calls UUID.randomUUID, but does not parse.
    assert run("Broken.java") == {n: {"value": 0, "items": []} for n in glue.NAMES}


def test_all_fixtures_together_and_determinism():
    names = sorted(f for f in os.listdir(GLUE) if f.endswith(".java"))
    a, b = run(*names), run(*reversed(names))
    assert a == b
    check_sums(a)
    assert {n: a[n]["value"] for n in glue.NAMES} == {
        "vendor_mixing": 3, "duplication": 14, "resource_leaks": 6, "unbounded_state": 4, "randomness": 11}
