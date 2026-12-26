"""P05. Парный опыт на учебных проектах. Локально ответы вычисляет
арифметическая модель. В accept_mixed те же заготовки проверяет Sandbox.
"""

from collections import Counter, defaultdict
import json
from pathlib import Path
import random
import tempfile
import zipfile
from unittest.mock import patch

import repair_project


def run(root, stand, name, cases, role, kind="pair", *, self_correct=True):
    inner = name + "_base"
    body = f"c - {inner}(a, b)" if kind == "reverse" else f"{inner}(a, b) - c"
    files = {"amounts.py": f"def {inner}(a: int, b: int) -> int: return a // b",
             "app.py": f"from amounts import {inner}\ndef {name}(a: int, b: int, c: int) -> int: return {body}"}
    examples = []
    for a, b, c in cases:
        answer = {"scale": (a//b)*c, "healthy": a//b-c, "pair": a*b+c, "unreachable": a*b+c+1,
                  "reverse": c*(a//b), "multiply": a*b*c}[kind]
        examples.append([name, [a, b, c], answer])
    return run_project(root, stand, name, files, examples[:-1], examples[-1:], role, self_correct=self_correct)


def run_project(root, stand, name, files, public, control, role, *, reference=None, self_correct=True,
                language="python", group=None, cascade_library=None, conversation=None, reserve_single=False):
    # Разные каталоги исключают срабатывание точной местной памяти.
    folder = name + "_" + (role or "plain")
    src = root / folder
    src.mkdir()
    out = root / (folder + "_out")
    out.mkdir()
    for path, code in files.items():
        (src / path).write_text(code, encoding="utf-8")
    args = src / "project.json", root / "tests.json", root / "controls.json"
    manifest = dict(project=name, languages=[language], files=list(files))
    for path, data in zip(args, (manifest, public, control)):
        path.write_text(json.dumps(data))
    original = {p: p.read_bytes() for p in [*src.iterdir(), *args[1:]]}
    options = {role: root.name if group is None else group} if role else {}
    options["self_correct"] = self_correct
    if reserve_single:
        options["reserve_single"] = True
    if conversation is not None:
        options["conversation"] = conversation
    if cascade_library is not None:
        options["cascade_library"] = cascade_library
    plan = repair_project.repair(*args, **options)
    report = repair_project.repair(*args, stand=stand, confirm=plan["plan"], out=out, **options)
    if any(path.read_bytes() != content for path, content in original.items()):
        raise ValueError("Изменены исходные данные опыта")
    archive = out / "result.zip"
    if archive.exists() != (report["status"] == "verified"):
        raise ValueError("Выдача не соответствует результату проверки")
    if reference and archive.exists():
        with zipfile.ZipFile(archive) as z:
            if any(z.read("project/" + path) != code.encode() for path, code in reference.items()):
                raise ValueError("Копия не совпала с эталоном")
    return report


def simulate(boundary, language, payload, parse):
    inner = payload["program"]["amounts.py"]
    outer = payload["program"]["app.py"]
    answers = []
    for _, (a, b, c) in payload["tests"]:
        x = a // b if " // " in inner else a * b
        if "return c " in outer:
            x, c = c, x
        answers.append(x - c if " - " in outer else x + c if " + " in outer else x * c)
    return answers


def compare():
    rng = random.Random(437)
    stats = defaultdict(Counter)
    with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), patch("mixed.invoke", simulate):
        root = Path(work)
        (root / ".stand").mkdir()
        for i in range(2):
            r = run(root, root, f"source{i}", [(12+i, 3, 2), (24+i, 4, 3), (11+i, 2, 3)], "teach")
            assert r["lesson_write"] == "saved", r
        for i in range(32):
            kind = ("reverse", "multiply", "pair", "pair")[i % 4]
            cases = [(rng.randint(21, 100), rng.randint(2, 5), rng.randint(2, 7)) for _ in range(3)]
            if kind == "reverse":
                b = rng.randint(2, 7)
                cases[:2] = [(a, b, 4-a*b) for a in (2*b, 2*b+1)]
            old, new = [run(root, root, f"task{i}", cases, role, kind) for role in (None, "consult")]
            assert old["status"] == new["status"] == "verified" and old["result"] == new["result"], (old, new)
            stats[kind].update(dict(projects=1, old=old["trials"], new=new["trials"],
                                    advice=int(new["lesson_decision"] == "supported")))
    return dict(stats)


if __name__ == "__main__":
    print(compare())
