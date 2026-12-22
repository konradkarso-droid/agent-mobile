"""F33. Контрольный ремонт двух функций самой Кузницы в одноразовой копии.

Ожидания заданы отдельно от проверяемого кода. Исходная версия нужна только
для сверки после ремонта. В поиск она не передаётся. Применения правок нет.
"""

import argparse
import ast
import hashlib
import json
from pathlib import Path
import tempfile
import zipfile

import repair_project as repair


HERE = Path(__file__).resolve().parent
CASES = (
    ("integer_ops.py", "int32", "<= x", "< x"),
    ("repair_project.py", "different", " is not ", " is "),
)
# Выход за границу создаём внутри проверяемого кода. Входы остаются Int.
PROBE = "def shifted(x: int, delta: int) -> bool: return int32(x + delta)\n"
PUBLIC = [
    ["int32", [-2147483648], True], ["int32", [0], True], ["int32", [True], False],
    ["shifted", [2147483647, 1], False], ["shifted", [-2147483648, -1], False],
    ["different", [True, 1], True], ["different", [3, 3], False], ["different", [2, 3], True],
]
CONTROL = [
    ["int32", [2147483647], True], ["int32", [False], False],
    ["shifted", [-2147483647, -1], True], ["shifted", [2147483646, 2], False],
    ["different", [False, 0], True], ["different", ["a", "a"], False],
    ["different", [1, True], True], ["different", ["1", 1], True],
]


def snapshot():
    return {path: (HERE / path).read_bytes() for path, *_ in CASES}


def prepare(original):
    clean, damaged = {}, {}
    for path, name, old, new in CASES:
        text = original[path].decode("utf-8")
        fn, = [item for item in ast.parse(text).body if isinstance(item, ast.FunctionDef) and item.name == name]
        source = ast.get_source_segment(text, fn) + "\n"
        if fn.decorator_list or source.count(old) != 1:
            raise ValueError("Изменилась форма проверяемой функции")
        if name == "int32":
            source += "\n" + PROBE
        clean[path] = source
        damaged[path] = source.replace(old, new, 1)
    return clean, damaged


def check(*, stand=None, confirm=None, allowed=lambda: True):
    if not allowed():
        return dict(status="revoked")
    original = snapshot()
    clean, damaged = prepare(original)
    fingerprints = [hashlib.sha256(data).hexdigest() for data in original.values()]
    plan = repair.fingerprint(["self-1", fingerprints, damaged, PUBLIC, CONTROL])
    if confirm is None:
        return dict(status="planned", plan=plan, functions=[case[1] for case in CASES],
                    tests=len(PUBLIC), controls=len(CONTROL))
    if confirm != plan:
        return dict(status="stale")
    if stand is None:
        return dict(status="blocked")

    return run_copy(original, clean, damaged, CASES, PUBLIC, CONTROL, stand, allowed)


def run_copy(original, clean, damaged, cases, public, control, stand, allowed):
    def current():
        return allowed() and original == snapshot()

    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        src = root / "copy"
        src.mkdir()
        for name, code in damaged.items():
            (src / name).write_text(code)
        paths = src / "project.json", root / "tests.json", root / "controls.json"
        files = dict(project="self_check", files=list(damaged), languages=["python"])
        for path, data in zip(paths, (files, public, control)):
            path.write_text(json.dumps(data))
        request = repair.repair(*paths)
        result = repair.repair(*paths, confirm=request["plan"], stand=stand, out=root, allowed=current)
        if original != snapshot():
            return dict(status="stale")
        if not allowed():
            return dict(status="revoked")
        if result["status"] != "verified":
            return dict(status=result["status"], trials=result.get("trials", 0))
        with zipfile.ZipFile(root / "result.zip") as archive:
            restored = [name for path, name, *_ in cases if archive.read("project/" + path) == clean[path].encode()]
        unchanged = all((src / path).read_bytes() == text.encode() for path, text in damaged.items())
        ok = unchanged and len(restored) == len(cases)
        return dict(chains=[change["chain"] for change in result["changes"]],
                    status="restored" if ok else "mismatch", restored=restored,
                    unchanged=unchanged, trials=result["trials"], failed_before=result["failed_before"],
                    tests=len(public), controls=len(control))


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path)
    parser.add_argument("--confirm")
    try:
        report = check(**vars(parser.parse_args()))
    except (OSError, ValueError, SyntaxError, KeyError, RuntimeError, zipfile.BadZipFile):
        report = dict(status="unavailable")
    print(json.dumps(report, ensure_ascii=False))
    raise SystemExit(0 if report["status"] in ("planned", "restored") else 1)
