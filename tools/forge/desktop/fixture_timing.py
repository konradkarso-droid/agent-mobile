"""Замер только на трёх доверенных учебных примерах репозитория.
Без пути к проекту извне, контроля, ремонта, модели и рабочих заказов."""
from collections import defaultdict
from itertools import product
import json
from pathlib import Path
from statistics import median
import subprocess
import sys
from time import perf_counter_ns

from expected_receipt import continuation
from missing_probe import next_probe
import level_choice
import probe_levels as lab

HERE = Path(__file__).resolve().parent
PROJECTS = ("expenses", "ledger", "shipping")


def fixtures():
    # Только фиксированные учебные модули. Для каждого из них нужны
    # локальные импорты своих соседей, без установки пакетов.
    paths = [str(HERE / name / "python") for name in PROJECTS]
    sys.path[:0] = paths
    try:
        from app import payable, label
        from amounts import subtotal
        from limits import qualifies
        from report import balance
        from shop import free_delivery, bonus
    finally:
        del sys.path[:len(paths)]
    functions = {f.__name__: f for f in (payable, label, subtotal, qualifies, balance, free_delivery, bonus)}
    rows = []
    for project in PROJECTS:
        for name, args, expected in json.loads((HERE / project / "tests.json").read_text(encoding="utf-8")):
            rows.append((functions[name], args, expected))
    return rows


def encode(rows):
    for fn, args, expected in rows:
        values = [args[0], *args[1]] if fn.__name__ == "balance" else args
        if any(type(x) is not int or not -(2**31) <= x < 2**31 for x in values):
            raise ValueError("Нужны целые Int")
        text = str(expected).lower() if type(expected) is bool else str(expected)
        if any(c in text for c in "\t\r\n"):
            raise ValueError("Многострочный ответ")
        yield text + "\t" + " ".join([fn.__name__, *map(str, values)]) + "\n"


def kotlin(rows, answers):
    jar = HERE.parents[2] / "build" / "fixture-timing.jar"
    lines = subprocess.run(["java", "-jar", str(jar)], input="".join(encode(rows)), text=True,
                           stdout=subprocess.PIPE, timeout=60, check=True).stdout.splitlines()
    if not lines or lines[0].split("\t") != [str(x).lower() if type(x) is bool else str(x) for x in answers]:
        raise RuntimeError("Разные результаты открытых тестов Kotlin и Python")
    groups = defaultdict(list)
    for line in lines[1:]:
        size, serial, parallel = map(int, line.split())
        if min(serial, parallel) <= 0:
            raise RuntimeError("Нет длительности")
        groups[size].append((serial, parallel))
    if set(groups) != {1, 16, 256, 4096} or any(len(group) != 11 for group in groups.values()):
        raise RuntimeError("Неполная серия")
    return {size: dict(serial_ns=median(a for a, _ in group), parallel_ns=median(b for _, b in group),
                       parallel_wins=sum(b < a for a, b in group)) for size, group in groups.items()}


def duration(call, repeats):
    series = []
    for i in range(20):
        start = perf_counter_ns()
        for _ in range(repeats):
            call()
        elapsed = perf_counter_ns() - start
        if i >= 9:
            series.append(elapsed / repeats)
    return round(median(series))


def planner():
    # Отдельный замер расчёта развилки на тех же формах, что в wait_value.
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    known = [f for f in forms if f[-1] in level_choice.KNOWN]
    selector = level_choice.Selector(lab.evaluate(known, lab.TRAIN), lab.evaluate(known, level_choice.CALIBRATION))
    cases = [(f, next_probe(selector, f, range(4), {}, set())[1]) for f in forms if f[-1] not in level_choice.KNOWN]

    def branch():
        for form, first in cases:
            continuation(selector, form, range(4), {}, first)
    return round(duration(branch, 4) / len(cases))


def experiment():
    rows = fixtures()
    answers = [fn(*args) for fn, args, _ in rows]
    misses = sum(actual != row[2] for actual, row in zip(answers, rows))

    def serial():
        count = 0
        for fn, args, answer in rows:
            count += fn(*args) != answer
        if count != misses:
            raise RuntimeError("Результаты изменились при повторе")

    return dict(cases=len(rows), mismatches=misses, kotlin=kotlin(rows, answers),
                python_suite_ns=duration(serial, 512), python_branch_ns=planner())


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
