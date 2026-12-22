"""F33. Проверка действующих правил приёма данных и отдельный учебный ремонт в копии."""

import argparse
import ast
import hashlib
import json
from pathlib import Path
import subprocess
import zipfile

import mixed
import repair_project as repair
import self_check


CASES = (("integer_ops.py", "int32"), ("repair_project.py", "scalar"), ("repair_project.py", "valid_input"))
# Отрицательные примеры нужны, чтобы проверка «принимаю всё» не прошла.
PROBES = [
    ["valid_input", [[-2147483648, 0, 2147483647]], True], ["valid_input", [[]], True],
    ["valid_input", ["кириллица"], True], ["valid_input", [False], True],
    ["scalar", [[3]], False], ["int32", [True], False], ["int32", [0], True],
]
# Во время поиска единственные отказы видны у внешней функции.
PUBLIC = [
    ["valid_input", [[1]], True], ["valid_input", [[0, -2]], True],
    ["valid_input", [[]], True], ["valid_input", [True], True],
    ["valid_input", ["текст"], True], ["scalar", [[7]], False],
]
CONTROL = [
    ["int32", [-2147483648], True], ["int32", [False], False],
    ["valid_input", [[2147483647] * 64], True], ["valid_input", ["🙂" * 1024], True],
    ["scalar", [0], True], ["valid_input", [-5], True],
]


def fragments(original):
    parts = {}
    for path, name in CASES:
        text = original[path].decode("utf-8")
        fn, = [f for f in ast.parse(text).body if isinstance(f, ast.FunctionDef) and f.name == name]
        if fn.decorator_list:
            raise ValueError()
        parts[name] = ast.get_source_segment(text, fn)
    # Стенд связывает только явно названные функции из снимка. Заменяем
    # квалификацию одного имени, чтобы не импортировать модуль с диска.
    ref = "integer_ops.int32"
    if parts["valid_input"].count(ref) != 1:
        raise ValueError()
    return {"integer_ops.py": parts["int32"] + "\n",
            "repair_project.py": "from integer_ops import int32\n\n" + parts["scalar"] + "\n\n"
                                 + parts["valid_input"].replace(ref, "int32") + "\n"}


def check(*, stand=None, confirm=None, exercise=False, allowed=lambda: True):
    if not allowed():
        return dict(status="revoked")
    original = self_check.snapshot()
    clean = fragments(original)
    damaged = None
    if exercise:
        target = clean["integer_ops.py"]
        if target.count(" is int ") != 1:
            raise ValueError()
        damaged = {**clean, "integer_ops.py": target.replace(" is int ", " is not int ")}
    plan = repair.fingerprint(["linked-1", [hashlib.sha256(v).hexdigest() for v in original.values()], clean, PROBES,
                               (damaged, PUBLIC, CONTROL) if exercise else None])
    if confirm is None:
        return dict(status="planned", plan=plan, exercise=exercise, probes=len(PROBES))
    if confirm != plan:
        return dict(status="stale")
    if stand is None:
        return dict(status="blocked")
    boundary = mixed.checked_boundary(stand)
    if boundary is None:
        return dict(status="blocked")

    def guard():
        if not allowed():
            raise repair.Stop("revoked")
        if original != self_check.snapshot():
            raise repair.Stop("stale")

    def observe():
        guard()
        # Здесь сама scalar под проверкой. Она не должна отбраковать
        # свидетельство собственной ошибки. Тип ответа сверим отдельно.
        payload = dict(language="python", program=clean, tests=[row[:2] for row in PROBES])
        answers = mixed.invoke(boundary, "python", payload, lambda raw: repair.answers(
            raw, len(PROBES), validator=lambda x: type(x) in (bool, int, str)))
        guard()
        if isinstance(answers, dict):
            raise repair.Stop(answers["status"])
        return answers

    try:
        first = observe()
        failed = [i for i, row in enumerate(PROBES) if first[i] is not row[2]]
        if failed:
            # Правила приёма тоже могут быть ошибочны. Повтор подтверждает
            # расхождение, но не указывает, что из двух следует менять.
            again = observe()
            if any(type(a) is not type(b) or a != b for a, b in zip(first, again)):
                return dict(status="unstable")
            return dict(status="review", failed=[i + 1 for i in failed],
                        functions=sorted({PROBES[i][0] for i in failed}))
    except repair.Stop as stop:
        return dict(status=str(stop))
    if not exercise:
        return dict(status="matched", probes=len(PROBES))
    return self_check.run_copy(original, clean, damaged, CASES, PUBLIC, CONTROL, stand, allowed)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path)
    parser.add_argument("--confirm")
    parser.add_argument("--exercise", action="store_true")
    try:
        report = check(**vars(parser.parse_args()))
    except (OSError, ValueError, SyntaxError, KeyError, RuntimeError, subprocess.TimeoutExpired, zipfile.BadZipFile):
        report = dict(status="unavailable")
    print(json.dumps(report, ensure_ascii=False))
    raise SystemExit(0 if report["status"] in ("planned", "matched", "restored") else 1)
