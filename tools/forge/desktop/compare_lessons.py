"""P05. Парный опыт на учебных проектах. Локально ответы вычисляет
арифметическая модель. В accept_mixed те же заготовки проверяет Sandbox.
"""

from collections import Counter, defaultdict
import json
from pathlib import Path
import random
import tempfile
from unittest.mock import patch

import repair_project


def run(root, stand, name, cases, role, kind="pair"):
    # Разные каталоги исключают срабатывание точной местной памяти.
    folder = name + "_" + (role or "plain")
    src = root / folder
    src.mkdir()
    out = root / (folder + "_out")
    out.mkdir()
    inner = name + "_base"
    body = f"c - {inner}(a, b)" if kind == "reverse" else f"{inner}(a, b) - c"
    (src / "amounts.py").write_text(f"def {inner}(a: int, b: int) -> int: return a // b")
    (src / "app.py").write_text(f"from amounts import {inner}\n"
                                f"def {name}(a: int, b: int, c: int) -> int: return {body}")
    args = src / "project.json", root / "tests.json", root / "controls.json"
    args[0].write_text(json.dumps(dict(project=name, languages=["python"], files=["amounts.py", "app.py"])))
    examples = []
    for a, b, c in cases:
        answer = {"pair": a*b+c, "reverse": c*(a//b), "multiply": a*b*c}[kind]
        examples.append([name, [a, b, c], answer])
    args[1].write_text(json.dumps(examples[:-1]))
    args[2].write_text(json.dumps(examples[-1:]))
    options = {role: root.name} if role else {}
    plan = repair_project.repair(*args, **options)
    return repair_project.repair(*args, stand=stand, confirm=plan["plan"], out=out, **options)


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
