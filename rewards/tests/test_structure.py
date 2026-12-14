import os
from rlab import structure


def write(tmp, rel, text):
    p = os.path.join(tmp, rel)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    open(p, "w").write(text)
    return p


def test_flat_package_costs_one_point_for_each_file_above_the_limit(tmp_path):
    files = [write(tmp_path, f"a/C{i}.java", "package a;\nclass C%d {}\n" % i) for i in range(11)]
    r = structure.analyze(files, root=str(tmp_path))["package_structure"]
    assert r["value"] == 3


def test_good_structure_is_zero(tmp_path):
    files = [write(tmp_path, f"core/C{i}.java", "package x.core;\nclass C%d {}\n" % i) for i in range(4)]
    files += [write(tmp_path, f"kafka/K{i}.java", "package x.kafka;\nimport x.core.C1;\nimport org.apache.kafka.clients.Foo;\nclass K%d {}\n" % i) for i in range(3)]
    files += [write(tmp_path, f"nats/N{i}.java", "package x.nats;\nimport x.core.C1;\nimport io.nats.client.Foo;\nclass N%d {}\n" % i) for i in range(2)]
    assert structure.analyze(files)["package_structure"]["value"] == 0


def test_mixed_lonely_and_cycle(tmp_path):
    files = [write(tmp_path, "io/A.java", "package x.io;\nimport org.apache.kafka.X;\nimport x.core.C;\nclass A {}\n"),
             write(tmp_path, "io/B.java", "package x.io;\nimport java.sql.Connection;\nclass B {}\n"),
             write(tmp_path, "core/C.java", "package x.core;\nimport x.io.A;\nclass C {}\n")]
    r = structure.analyze(files)["package_structure"]
    whys = " | ".join(i["why"] for i in r["items"])
    assert r["value"] == 2 + 1 + 3 and "mixes" in whys and "only one file" in whys and "import each other" in whys
