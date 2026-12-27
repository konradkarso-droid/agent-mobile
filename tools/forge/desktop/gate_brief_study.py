"""D02. Из явных условий в две функции и обратно к условиям заказа.
Собираются только фиксированные учебные варианты. Текст в код не попадает.
Оценочные ответы неизвестны планировщику, роль владельца в опыте имитируется.
"""
from collections import Counter
from itertools import product
import json
from pathlib import Path
import subprocess
import sys
import tempfile
from textwrap import indent

from gate_brief import NAMES, Order
from gate_buffer import Route
from gate_nested_study import collect, examine, proofs, sources
from mixed import read_controls
from research_gap import engine
from source_check import Scope
from task_scale import Scale, dictionary
from task_scale_study import questions


# Ручная разметка фраз. Проверяем три суммы в порядке «выше, ровно, ниже».
CASES = (
    ("от", "from", (True, True, False)),
    ("свыше", "over", (True, False, False)),
    ("не более", "at most", (False, True, True)),
    ("менее", "less than", (False, False, True)),
)
PAIRS = tuple(product(range(4), repeat=2))
HERE = Path(__file__).parent
LABELS = ("examples", "delivery", "bonus", "both")


def words(pair, mask=3, english=False):
    a, b = (CASES[i][int(english)] for i in pair)
    clauses = ((f"Free delivery {a} 100 RUB", f"Bonus {b} 100 RUB") if english else
               (f"Бесплатная доставка {a} 100 ₽", f"Бонус {b} 100 ₽"))
    return ". ".join(c for i, c in enumerate(clauses) if mask & (1 << i))


def expected(pair):
    return CASES[pair[0]][2] + CASES[pair[1]][2]


def generate(addresses):
    # Каждый путь должен привести к тому же коду, что и полный текст.
    # Компилировать одинаковый исходник тысячи раз не требуется.
    totals = {key: Counter() for key in LABELS}
    drafts = {}
    for pair in PAIRS:
        oracle = expected(pair)
        canonical = Order(100, words(pair))
        if canonical.state != "DRAFT":
            raise ValueError("Не разобраны условия")
        drafts[pair] = {lang: canonical.draft(lang) for lang in ("python", "kotlin")}
        examples = [(fn, args, oracle[questions(100).index((fn, args))]) for fn, args in addresses]
        for mask, label in enumerate(LABELS):
            for subset in range(1 << len(examples)):
                data = [item for i, item in enumerate(examples) if subset & (1 << i)]
                for english in (False, True):
                    order = Order(100, words(pair, mask, english), data)
                    asked = set()
                    ready = sum(p.sign is not None for p in order.parts)
                    while order.question:
                        q = order.question
                        key = NAMES[q.role], (q.amount, 100)
                        if key in asked or key in [(fn, args) for fn, args, _ in data] or len(asked) >= 4:
                            raise ValueError("Лишний вопрос")
                        asked.add(key)
                        if not order.reply(q, oracle[questions(100).index(key)]):
                            raise ValueError("Потерян ответ")
                    if order.state != "DRAFT" or any(order.draft(k) != v for k, v in drafts[pair].items()):
                        raise ValueError("Неверный код после уточнения")
                    # Оба языка постановки должны дать одинаковое решение.
                    if not english:
                        ru = ready, asked
                    elif (ready, asked) != ru:
                        raise ValueError("Формулировки дали разные результаты")
                totals[label].update(orders=1, ready_parts=ready, automatic=int(not asked),
                                     questions=len(asked), **{f"ask_{len(asked)}": 1})
    return drafts, totals


def build(root, lang, drafts, *, coupon=False, probes=False):
    # Дополнительные серии для двух способов проверки на других порогах.
    # В первой и третьей используется порог по умолчанию.
    keys = tuple(drafts) if coupon else PAIRS
    width = 9 if coupon else 6
    limits = (100, 201, 100, 503, 701) if probes else (100, 201, 100)

    def inputs(limit):
        yield from questions(limit)
        if coupon:
            for delta in (1, 0, -1):
                yield "coupon", (limit + delta, limit)

    def calls(index):
        tests = []
        for limit in limits:
            extra = "" if limit == 100 else f", {limit}"
            tests.extend(f"Case{index}.{fn}({amount}{extra})" for fn, (amount, _) in inputs(limit))
        return tests

    source, tests = [], []
    for i, pair in enumerate(keys):
        code = drafts[pair][lang]
        if lang == "kotlin":
            source.append(f"object Case{i} {{\n{indent(code, '    ')}\n}}")
            tests.append('println(listOf(' + ','.join(calls(i)) + ').joinToString(" "))')
        else:
            source.append(f"class Case{i}:\n{indent(code, '    ')}")
            tests.append('print(' + ','.join(calls(i)) + ')')
    path = root / ("Check.kt" if lang == "kotlin" else "check.py")
    main = "\n".join(tests)
    if lang == "kotlin":
        main = "fun main() {\n" + main + "\n}"
    path.write_text("\n".join(source + [main]), encoding="utf-8")
    if lang == "kotlin":
        subprocess.run(["kotlinc", path.name, "-include-runtime", "-d", "check.jar"],
                       cwd=root, check=True, timeout=120, stdout=sys.stderr)
        cmd = ["java", "-jar", "check.jar"]
    else:
        cmd = [sys.executable, "-I", "-B", path.name]
    data = subprocess.run(cmd, check=True, cwd=root, timeout=30, stdout=subprocess.PIPE,
                          text=True).stdout.splitlines()
    result = {}
    for pair, line in zip(keys, data, strict=True):
        row = tuple({"false": False, "true": True}[v] for v in line.lower().split())
        if len(row) != len(limits) * width:
            raise ValueError("Неполный ответ программы")
        result[pair] = tuple(row[i:i+width] for i in range(0, len(row), width))
    return result


def compare(send, lang, rows):
    model = Scale(dictionary(), "profile")
    verified = {}
    stats = Counter()
    for i, (pair, (original, control, repeat)) in enumerate(rows.items()):
        route = Route(f"test-{i}", "build", "review", 1)
        scopes = tuple(Scope("shipping", f"{lang}-{i}", q) for q in questions(100))
        tree = collect(route, scopes, proofs(scopes, original, control, repeat), sources(), 63)
        result, _ = tree.plan(model)
        if result.status != "READY" or examine(send, model, tree, result) != ("FIT", 6):
            raise ValueError("Неподтверждённое исполнение")
        verified[pair] = result.answer
        if result.answer != expected(pair) or Order(100, words(pair)).compare(result.answer) != ("MATCH", ()):
            raise ValueError("Поведение расходится с условиями")
        stats.update(programs=1, calls=18)
    # Даём заказу ошибочный знак равенства в одной из двух функций.
    # Используем реально выполненный соседний вариант, включая его контроль
    # и повтор. Сначала все профили проверены без доступа к условию заказа.
    for pair in PAIRS:
        for i in range(2):
            wrong = list(pair)
            wrong[i] ^= 1
            profile = verified[tuple(wrong)]
            required = Order(100, words(pair))
            status, failed = required.compare(profile)
            if status != "VETO" or len(failed) != 1:
                raise ValueError("Пропущено расхождение с заданием")
            partial = Order(100, words(pair, 3 ^ (1 << i)))
            if partial.compare(profile)[0] != "ASK" or partial.question.role != i:
                raise ValueError("Программа сама ответила за владельца")
            stats.update(reproducible_wrong=1, caught=1, missing_open=1)
    return stats


def experiment():
    addresses = [(fn, tuple(args)) for fn, args, _ in read_controls(HERE / "shipping/tests.json")]
    if len(addresses) != 5 or len(set(addresses)) != 5:
        raise ValueError("Нужны пять разных открытых входов")
    drafts, totals = generate(addresses)
    swapped = [(NAMES[1 - NAMES.index(fn)], args) for fn, args in addresses]
    alternatives = {}
    for label, inputs in (("swapped", swapped), ("symmetric", questions(100))):
        codes, summary = generate(inputs)
        if codes != drafts:
            raise ValueError("Подстановка других входов изменила целевой код")
        alternatives[label] = summary
    with tempfile.TemporaryDirectory() as work, engine() as send:
        results = {lang: compare(send, lang, build(Path(work), lang, drafts))
                   for lang in ("python", "kotlin")}
    return dict(orders=totals, alternatives=alternatives, runs=results)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
