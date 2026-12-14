from rlab import size
from rlab.core import FileCtx
from rlab.design import ClassCount, GodClass, class_metrics, foreign_data

SIZE_SRC = """class Size {
  int a;
  void f() {
    int x = 0;
    if (x > 0) {
      x++;
    }
    try { g(); }
    catch (Exception e) { }
  }
}"""


def test_size_counts_statements_and_declarations():
    # class, field, method, local, if, x++, try, g(), catch
    assert size.analyze(FileCtx("S.java", SIZE_SRC.encode()))["value"] == 9


def test_size_does_not_change_when_lines_are_joined_but_code_lines_do():
    joined = " ".join(SIZE_SRC.split())
    a, b = size.analyze(FileCtx("S.java", SIZE_SRC.encode())), size.analyze(FileCtx("S.java", joined.encode()))
    assert a["value"] == b["value"] == 9
    assert a["extra"]["code_lines"] == 11 and b["extra"]["code_lines"] == 1


def test_tcc_is_share_of_method_pairs_that_share_a_field():
    src = """class C { int a; int b;
      void m1() { a++; } void m2() { use(a); } void m3() { b = 1; } }"""
    (c,) = class_metrics(FileCtx("C.java", src.encode()))
    assert c["tcc"] == round(1 / 3, 3)  # pairs (m1,m2), (m1,m3), (m2,m3): only (m1,m2) share a


def test_tcc_ignores_a_local_that_hides_a_field():
    src = """class C { int a; void m1() { int a = 0; use(a); } void m2() { use(a); } }"""
    (c,) = class_metrics(FileCtx("C.java", src.encode()))
    assert c["tcc"] == 0.0


def test_atfd_counts_foreign_fields_and_accessors_only():
    src = """class C { void m(Other o, int[] arr) {
      use(o.name); use(o.getAge()); use(o.isOpen()); use(o.hasKey());
      use(this.getOwn()); use(Type.getInstance()); use(o.MAX_SIZE); use(arr.length); use(o.find(1)); } }"""
    ctx = FileCtx("C.java", src.encode())
    assert foreign_data([ctx.methods[0].node]) == 4  # name, getAge, isOpen, hasKey


def _god_source(shared_field):
    methods = []
    for i in range(10):  # 10 methods with cyclomatic 5 each: WMC = 50
        f = "shared" if shared_field else f"f{i}"
        methods.append(f"void m{i}() {{ {f}++; if (a{i}) {{ }} if (b{i}) {{ }} if (c{i}) {{ }} if (d{i}) {{ }} }}")
    foreign = "void reach(Other o) { use(o.getA()); use(o.getB()); use(o.getC()); use(o.getD()); use(o.getE()); use(o.getF()); }"
    fields = "int shared; " + " ".join(f"int f{i};" for i in range(10))
    return f"class G {{ {fields} {' '.join(methods)} {foreign} }}"


def test_god_class_needs_all_three_conditions():
    god = class_metrics(FileCtx("G.java", _god_source(False).encode()))[0]
    assert god["wmc"] == 51 and god["atfd"] == 6 and god["tcc"] < 1 / 3 and god["god"]
    cohesive = class_metrics(FileCtx("G.java", _god_source(True).encode()))[0]
    assert cohesive["tcc"] >= 1 / 3 and not cohesive["god"]
    assert GodClass.analyze(FileCtx("G.java", _god_source(False).encode()))["value"] == 51 - 47 + 1


def test_merging_unrelated_classes_does_not_raise_cohesion():
    # Briand, Morasca, Basili 1996: merging modules with no relation between them cannot increase cohesion.
    a = "int x; void a1() { x++; } void a2() { x--; }"
    b = "int y; void b1() { y++; } void b2() { y--; }"
    ca = class_metrics(FileCtx("A.java", f"class A {{ {a} }}".encode()))[0]["tcc"]
    cb = class_metrics(FileCtx("B.java", f"class B {{ {b} }}".encode()))[0]["tcc"]
    merged = class_metrics(FileCtx("M.java", f"class M {{ {a} {b} }}".encode()))[0]["tcc"]
    assert merged <= max(ca, cb)
    assert merged < 1.0


def test_class_count_counts_named_types_not_anonymous_classes():
    src = """class A { class B { } enum E { X } interface I { } Runnable r = new Runnable() { public void run() { } }; }"""
    assert ClassCount.analyze(FileCtx("A.java", src.encode()))["value"] == 4
