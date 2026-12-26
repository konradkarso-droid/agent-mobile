"""P06. Какую открытую пробу поставить первой при переносе целых между языками.

Словарь знаков общий, два независимых исполнителя фиксированы. Измеряем
поиск первого расхождения, без загрузки кода проектов и без выдачи правок.
"""
from collections import defaultdict
from itertools import permutations, product
import json
import operator
from pathlib import Path
import subprocess

import integer_ops


OPS = {integer_ops.ADD: operator.add, integer_ops.SUB: operator.sub,
       integer_ops.DIV: operator.floordiv, integer_ops.MOD: operator.mod}
SIGNS = {integer_ops.ADD: "+", integer_ops.SUB: "-", integer_ops.DIV: "/", integer_ops.MOD: "%"}
ROLES = tuple(permutations(range(3)))
LEVELS = ("language", "operators", "structure", "roles", "aligned")
TRAIN = (3, 7)
CONTROL = (11, 13, 17, 19)


def inputs(n):
    """Позиции — классы тестов. Не переносим числа или результаты в новые задачи."""
    small = (n, n - 1, n + 2)
    patterns = [small]
    for edge in (-n, 2**31 - 1, -(2**31)):
        for i in range(3):
            values = list(small)
            values[i] = edge
            patterns.append(tuple(values))
    return patterns


def features(form):
    left, right, side, _ = form
    # Для лексического уровня проекция оставляет только два знака
    # в порядке записи. Скобки и номера параметров добавляем отдельно.
    return ((), (left, right), (left, right, side), form, form)


def evaluate(forms, scales):
    lines, expected = [], []
    for form, n in product(forms, scales):
        left, right, side, roles = form
        a, b = OPS[left], OPS[right]
        for values in inputs(n):
            x, y, z = (values[i] for i in roles)
            lines.append(f"{SIGNS[left]} {SIGNS[right]} {side} {x} {y} {z}\n")
            try:
                expected.append(b(a(x, y), z) if side == "L" else a(x, b(y, z)))
            except ZeroDivisionError:
                expected.append(None)
    jar = Path(__file__).resolve().parents[3] / "build" / "probe-arithmetic.jar"
    actual = subprocess.run(["java", "-jar", str(jar)], input="".join(lines), text=True,
                            stdout=subprocess.PIPE, timeout=60, check=True).stdout.splitlines()
    if len(actual) != len(expected):
        raise RuntimeError("Неполная сверка Kotlin")
    differences = [py != (None if kt == "undefined" else int(kt)) for kt, py in zip(actual, expected)]
    width = len(inputs(scales[0]))
    return {(form, n): tuple(differences[i*width:(i+1)*width])
            for i, (form, n) in enumerate(product(forms, scales))}


def align(outcomes, source, target):
    """Переносим класс пробы по роли входа, не предсказываем само значение.
    Нулевой тест общий. В каждой тройке менялся ровно один параметр."""
    if source not in ROLES or target not in ROLES or len(outcomes) not in (4, 10):
        raise ValueError("Нужны три разные роли и целые тройки тестов")
    mapped = list(outcomes)
    for offset in range(1, len(outcomes), 3):
        for old, new in zip(source, target):
            mapped[offset + new] = outcomes[offset + old]
    return tuple(mapped)


def train(samples):
    tables = [defaultdict(list) for _ in LEVELS]
    for (form, _), outcomes in samples.items():
        keys = features(form)
        for depth, key in enumerate(keys[:-1]):
            tables[depth][key].append(outcomes)
        for roles in ROLES:
            tables[-1][form[:3] + (roles,)].append(align(outcomes, form[-1], roles))
    return tables


def history(tables, form, depth):
    keys = features(form)
    for i in range(depth, -1, -1):
        if keys[i] in tables[i]:
            return i, tables[i][keys[i]]
    return -1, []


def schedule(order, past, horizon):
    """До открытия контрольных результатов. Если дошли до следующего
    теста, на предыдущих расхождения не было. Рассматриваем именно эту ветвь."""
    remaining = list(order)
    selected = []
    for _ in range(min(horizon, len(order))):
        if not past:
            break
        # Ничья сохраняет исходную очерёдность.
        first = max(remaining, key=lambda i: sum(row[i] for row in past))
        if not any(row[first] for row in past):
            break
        selected.append(first)
        remaining.remove(first)
        past = [row for row in past if not row[first]]
    return selected + remaining


def measure(tables, samples):
    count = hits = 0
    totals = defaultdict(int)
    first_hits = defaultdict(int)
    fallback = dict.fromkeys(LEVELS, 0)
    cache = {}
    for (form, _), outcomes in samples.items():
        width = len(outcomes)
        for start in range(width):
            order = [(start + i) % width for i in range(width)]
            plans = {"original": order}
            for depth, name in enumerate(LEVELS):
                used, past = history(tables, form, depth)
                fallback[name] += int(used != depth)
                for horizon in (1, 3):
                    token = (used, features(form)[used] if used >= 0 else None, width, start, horizon)
                    if token not in cache:
                        cache[token] = schedule(order, past, horizon)
                    plans[f"{name}_{horizon}"] = cache[token]
            # Эталон полного перебора читается только для оценки планов.
            count += 1
            hits += int(any(outcomes))
            for name, plan in plans.items():
                if sorted(plan) != list(range(width)):
                    raise RuntimeError("Потеряна или повторена проверка")
                cost = next((i for i, test in enumerate(plan, 1) if outcomes[test]), width)
                totals[name] += cost
                first_hits[name] += int(outcomes[plan[0]])
    return dict(runs=count, found=hits, checks=dict(totals), first_hits=dict(first_hits), fallback=fallback)


def experiment():
    forms = list(product(OPS, OPS, ("L", "R"), ROLES))
    if {xs for n in TRAIN for xs in inputs(n)} & {xs for n in CONTROL for xs in inputs(n)}:
        raise RuntimeError("Повтор открытого входа на контроле")
    lessons = evaluate(forms, TRAIN)
    tests = evaluate(forms, CONTROL)
    # Отдельный перенос. Три циклические перестановки известны, три другие новые.
    known = {(0, 1, 2), (1, 2, 0), (2, 0, 1)}
    subset = {key: row for key, row in lessons.items() if key[0][-1] in known}
    other = {key: row for key, row in tests.items() if key[0][-1] not in known}
    # Без предельных значений. Там встречаются и полные совпадения.
    small = {key: row[:4] for key, row in lessons.items()}
    normal = {key: row[:4] for key, row in tests.items()}
    return dict(new_inputs=measure(train(lessons), tests), new_roles=measure(train(subset), other),
                small=measure(train(small), normal))


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
