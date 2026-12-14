from rlab.objective import LOSSES, J, prices

BASE = {"size": 1000, "cognitive": 10, "god_class": 50, "class_count": 40, "readability": 100, "naming": 20,
        "loud_failures": 30}


def test_j_is_one_at_the_baseline():
    assert J(BASE, BASE) == 1.0


def test_bloat_never_lowers_j():
    # trivial code adds statements and maybe classes, and lowers no sum
    bloated = dict(BASE, size=1500, class_count=45)
    assert J(bloated, BASE) > 1.0


def test_a_trade_is_judged_by_the_price_list():
    # one loud_failures point costs size/loud = 33.3 statements
    assert prices(BASE)["loud_failures"] == 33.3
    assert J(dict(BASE, size=1030, loud_failures=29), BASE) < 1.0   # 30 statements to remove 1 point: kept
    assert J(dict(BASE, size=1040, loud_failures=29), BASE) > 1.0   # 40 statements: rejected


def test_zero_baseline_does_not_divide_by_zero():
    assert J(dict(BASE, god_class=3), dict(BASE, god_class=0)) > 1.0
    assert len(LOSSES) == 7
