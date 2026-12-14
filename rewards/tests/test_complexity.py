"""Cyclomatic and cognitive complexity on small methods with values that are computed by hand."""
from rlab.complexity import Cognitive, Cyclomatic, cognitive, cyclomatic
from rlab.core import FileCtx

SRC = """class C {
  int nested(int[] xs, int limit) {
    int total = 0;
    for (int x : xs) {
      if (x > 0) {
        if (x < limit) {
          total += x;
        }
      }
    }
    return total;
  }

  String flat(int code) {
    switch (code) {
      case 1: return "one";
      case 2: return "two";
      case 3: return "three";
      default: return "many";
    }
  }
}
"""


def methods():
    ctx = FileCtx("C.java", SRC.encode())
    return {m.name: m.node for m in ctx.methods}


def test_cyclomatic_counts_each_decision():
    # nested: 1 + for + if + if. flat: 1 + three case labels, default does not count
    assert cyclomatic(methods()["nested"]) == 4
    assert cyclomatic(methods()["flat"]) == 4


def test_cognitive_adds_a_penalty_for_nesting_and_counts_a_switch_once():
    # nested: for 1, if 2, if 3. flat: the switch 1
    assert cognitive(methods()["nested"], "nested") == 6
    assert cognitive(methods()["flat"], "flat") == 1


def test_both_rewards_are_zero_below_their_thresholds():
    ctx = FileCtx("C.java", SRC.encode())
    assert Cyclomatic.analyze(ctx)["value"] == 0
    assert Cognitive.analyze(ctx)["value"] == 0
