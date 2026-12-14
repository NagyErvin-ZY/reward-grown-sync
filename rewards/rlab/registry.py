"""All rewards in one place: score a file, a list of files, or a codebase."""
import os
import time
from concurrent.futures import ProcessPoolExecutor

from . import failures, naming, readability, size
from .complexity import Cognitive, Cyclomatic
from .core import java_files, read_ctx
from .design import ClassComplexity, ClassCount, GodClass

REWARDS = [size, Cyclomatic, Cognitive, ClassComplexity, GodClass, ClassCount, readability, naming, failures]
NAMES = [r.NAME for r in REWARDS]
UNITS = {r.NAME: r.UNIT for r in REWARDS}


def analyze_path(path, root=None):
    ctx = read_ctx(path)
    res = {"path": os.path.relpath(path, root) if root else path, "parse_error": ctx.has_error}
    for r in REWARDS:
        res[r.NAME] = r.analyze(ctx)
    return res


def _worker(args):
    path, root = args
    try:
        return analyze_path(path, root)
    except Exception as exc:  # a reward must never crash the loop; report the file instead
        return {"path": os.path.relpath(path, root) if root else path, "crash": repr(exc)}


def analyze_files(paths, root=None, workers=None, vocab=None):
    t0 = time.perf_counter()
    if workers == 1 or len(paths) < 50:
        results = [_worker((p, root)) for p in paths]
    else:
        with ProcessPoolExecutor(max_workers=workers) as ex:
            results = list(ex.map(_worker, [(p, root) for p in paths], chunksize=32))
    ok = [r for r in results if "crash" not in r]
    if vocab is None:
        vocab = naming.build_vocab(ok)
    for r in ok:
        naming.finalize(r, vocab)
    return {"files": results, "vocab": vocab, "seconds": time.perf_counter() - t0}


def analyze_repo(root, include_tests=False, workers=None, vocab=None):
    return analyze_files(java_files(root, include_tests), root=root, workers=workers, vocab=vocab)


def totals(files):
    ok = [r for r in files if "crash" not in r]
    out = {n: sum(r[n]["value"] for r in ok) for n in NAMES}
    out["code_lines"] = sum(r["size"]["extra"]["code_lines"] for r in ok)
    out["god_classes"] = sum(r["god_class"]["extra"]["god_classes"] for r in ok)
    out["files"] = len(ok)
    out["crashed"] = len(files) - len(ok)
    out["parse_errors"] = sum(1 for r in ok if r["parse_error"])
    return out


def top_items(files, name, n=10):
    rows = []
    for r in files:
        if "crash" in r:
            continue
        for it in r[name]["items"]:
            rows.append((it["points"], r["path"], it))
    rows.sort(key=lambda x: (-x[0], x[1], x[2]["line"]))
    return [{"file": p, **it} for _, p, it in rows[:n]]
