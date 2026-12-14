"""package_structure: do the folders show the architecture? A loss, lower is better. Syntax and paths only.

Points:
  flat_package    a package with more than MAX_FILES source files directly in it: 1 point for each file above the limit
  lonely_package  a package with exactly one source file (one folder for each file is not a structure): 1 point
  mixed_package   a package whose files use the client libraries of 2 or more systems (Kafka, NATS, Postgres/JDBC,
                  Couchbase): 2 points for each system above one. The code for one system belongs in one package.
  package_cycle   two packages that import each other: 3 points for each pair. Dependencies must go one way.
"""
import os
import re
from collections import defaultdict

MAX_FILES = 8
FAMILIES = {"kafka": ("org.apache.kafka.",), "nats": ("io.nats.",),
            "postgres": ("java.sql.", "javax.sql.", "org.postgresql."), "couchbase": ("com.couchbase.",)}
_PACKAGE = re.compile(r"^\s*package\s+([\w.]+)\s*;", re.M)
_IMPORT = re.compile(r"^\s*import\s+(?:static\s+)?([\w.]+?)(?:\.\*)?\s*;", re.M)


def analyze(files, root=None):
    packages = defaultdict(list)          # package -> [(path, imports)]
    for path in sorted(files):
        try:
            text = open(path, encoding="utf-8", errors="replace").read()
        except OSError:
            continue
        m = _PACKAGE.search(text)
        packages[m.group(1) if m else ""].append((path, _IMPORT.findall(text)))
    rel = lambda p: os.path.relpath(p, root) if root else p
    items = []
    names = sorted(packages)
    for name in names:
        members = packages[name]
        first = rel(members[0][0])
        if len(members) > MAX_FILES:
            items.append({"file": first, "line": 1, "points": len(members) - MAX_FILES,
                          "why": f"package {name} has {len(members)} files in one folder (limit {MAX_FILES}): "
                                 "divide it into packages that show the architecture"})
        if len(members) == 1 and len(names) > 1 and not any(n.startswith(name + ".") for n in names):
            items.append({"file": first, "line": 1, "points": 1,
                          "why": f"package {name} has only one file: put it with the files that it belongs to"})
        used = sorted(f for f, prefixes in FAMILIES.items()
                      if any(i.startswith(prefixes) for _, imports in members for i in imports))
        if len(used) > 1:
            items.append({"file": first, "line": 1, "points": 2 * (len(used) - 1),
                          "why": f"package {name} mixes the client libraries of {', '.join(used)}: one package for each system"})
    deps = {n: {p for _, imports in packages[n] for i in imports for p in names
                if p and p != n and (i == p or (i.startswith(p + ".") and "." not in i[len(p) + 1:]))} for n in names}
    for a in names:
        for b in sorted(deps[a]):
            if a < b and a in deps[b]:
                items.append({"file": rel(packages[a][0][0]), "line": 1, "points": 3,
                              "why": f"packages {a} and {b} import each other: make the dependency go one way"})
    return {"package_structure": {"value": sum(i["points"] for i in items), "items": items}}
