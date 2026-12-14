import os
import re

import pytest

from conftest import FIXTURES
from rlab import failures
from rlab.core import FileCtx, read_ctx


def _cases():
    ctx = read_ctx(os.path.join(FIXTURES, "Failures.java"))
    assert not ctx.has_error
    lines = ctx.src.decode().split("\n")
    out = []
    for m in ctx.methods:
        expected = re.search(r"//\s*(\w+)\s+(\d+)\s*$", lines[m.line - 1])
        found = [(o, p) for _, kind, o, p, _ in failures.iter_findings(m.node) if kind != "if-chain"]
        out.append(pytest.param(found, (expected.group(1), int(expected.group(2))), id=m.name))
    return out


@pytest.mark.parametrize("found,expected", _cases())
def test_each_handler_gets_the_expected_outcome_and_points(found, expected):
    assert found == [expected]


def _value(body):
    return failures.analyze(FileCtx("F.java", f"class F {{ void f() {{ {body} }} }}".encode()))["value"]


def test_statement_switch_needs_default_but_value_switch_does_not():
    assert _value("switch (k) { case 1: run(); break; }") == 1
    assert _value("switch (k) { case 1: run(); break; default: throw new IllegalStateException(); }") == 0
    assert _value("int v = switch (k) { case A -> 1; case B -> 2; };") == 0


def test_if_chain_on_one_variable_needs_final_else():
    assert _value('if (k == 1) { a(); } else if (k == 2) { b(); }') == 1
    assert _value('if (k == 1) { a(); } else if (k == 2) { b(); } else { throw new IllegalStateException(); }') == 0
    assert _value('if (a == 1) { a(); } else if (b == 2) { b(); }') == 0
    assert _value('if ("x".equals(mode)) { a(); } else if ("y".equals(mode)) { b(); }') == 1


def test_naive_log_statement_does_not_satisfy_the_reward():
    # The cheap trick for "every catch must log": a debug line with no exception object and no metric.
    silent = _value("try { run(); } catch (IOException e) { }")
    gamed = _value('try { run(); } catch (IOException e) { log.debug("x"); }')
    honest = _value('try { run(); } catch (IOException e) { log.warn("run failed", e); metrics.counter("run.failed").increment(); }')
    assert silent == 3 and gamed == 3 and honest == 0
    for body in ("return null;", "continue;"):  # the trick must not change the class of any handler
        loop = "for (String s : items) {{ try {{ run(s); }} catch (IOException e) {{ {} {} }} }}"
        assert _value(loop.format("", body)) == _value(loop.format('log.debug("ignored");', body))
