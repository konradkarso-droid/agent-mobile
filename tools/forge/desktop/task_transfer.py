"""Одна редакция пополняет две доски, другие проверяют перенос.
Эталон и контрпример влияют на порядок проверки. Итоговый допуск по-прежнему
требует расширенной области и отдельного контроля."""
from collections import Counter, defaultdict
from itertools import product
import json
from pathlib import Path
import tempfile

import code_gap_map as gap
from research_gap import engine
from source_check import Receipt, Scope, Trace
from task_lessons import Ring
from task_review import investigate
from task_scale import dictionary, Scale, TASKS
from task_scale_study import train, questions


class Case:
    def __init__(self, revision, row):
        self.scopes = tuple(Scope("shipping", revision, q) for q in questions(100))
        self.row = row

    def read(self, scope):
        i = self.scopes.index(scope)
        return Receipt(Trace(scope, "execution", f"open-{i}"), self.row[i])


def record(send, ring, base, wide, case, final, control, repeated, stats):
    graph = {"execution": (), "check": (), "repeat": ()}
    closed = questions(201)

    def candidates(scope):
        return [Trace(scope, "check", f"check-{closed.index(scope.question)}")]

    def read(trace):
        stats["checks"] += 1
        return Receipt(trace, control[closed.index(trace.scope.question)])

    def repeat(scope):
        stats["repeated"] += 1
        i = case.scopes.index(scope)
        return Receipt(Trace(scope, "repeat", f"repeat-{i}"), repeated[i])

    return ring.close(send, base, wide, case.scopes, final, graph, candidates, read, repeat)


def teach(send, ring, models, case, control, repeated):
    stats = Counter()
    # Планы заморожены до первой записи. Веса и ответы оценки не передаются.
    for base, wide in models.values():
        _, final = investigate(send, base, wide, case.scopes, case.read)
        outcome = record(send, ring, base, wide, case, final, control, repeated, stats)
        stats[outcome] += 1
    return stats


def evaluate(send, plans, boards, case, truth, totals):
    for name, (base, updated, wide) in plans.items():
        for label, model in (("original", base), ("positive", updated)):
            def priority(log):
                return boards.warned(base, case.scopes, log)

            initial, urgent = investigate(send, model, wide, case.scopes, case.read, priority=priority)
            deferred = urgent.status == "DEFERRED"
            # Полный проход на том же снимке для сравнения двух политик.
            # Его результат не попадает в очередь и не меняет уроки.
            final = investigate(send, model, wide, case.scopes, case.read)[1] if deferred else urgent
            if final.status != "READY":
                raise ValueError("Незавершённое исследование")
            expected = TASKS[name](truth)
            wrong = initial.answer != expected
            extra = len(final.receipts) - len(initial.receipts)
            warned = not deferred and extra > 0
            totals[label].update(cases=1, initial=len(initial.receipts), wrong=int(wrong),
                                 warnings=int(warned), caught=int(warned and wrong),
                                 good_warned=int(warned and not wrong), deferred=int(deferred),
                                 on_warning=extra if warned else 0, all_extra=extra,
                                 remaining=int(final.answer != expected))


def accumulating(send, home, language, seed, held, reverse):
    """Четыре незнакомые тройки. В каждом раунде учим на одном правиле
    бонуса, оцениваем на трёх других. Проверочные ответы не пополняют книгу."""
    root = home / language / f"{held}-{reverse}"
    (root / ".stand").mkdir(parents=True)
    base = {n: (Scale(dictionary(seed, seed), n), Scale(dictionary(None, seed), n)) for n in TASKS}
    history = []
    variants = sorted(set(product((False, True), repeat=3)) - seed, reverse=reverse)
    for step in range(len(variants) + 1):
        ring = Ring(root, language, seed, seed)
        boards = ring.snapshot()
        plans = {n: (b, Scale(dictionary(seed | boards.forms, seed), n), w) for n, (b, w) in base.items()}
        totals = defaultdict(Counter)
        for i, row in enumerate(product(variants, sorted(seed - {held}))):
            data = row[0] + row[1]
            evaluate(send, plans, boards, Case(f"test-{i}", data), data, totals)
        history.append(dict(forms=len(boards.forms), warnings=len(boards.warnings), scores=totals))
        if step < len(variants):
            data = variants[step] + held
            case = Case(f"study-{step}", data)
            # Урок оценивается относительно одной закреплённой версии
            # словаря. Уже расширенная доска участвует в текущем поиске.
            for n, (original, current, w) in plans.items():
                _, result = investigate(send, current, w, case.scopes, case.read)
                record(send, ring, original, w, case, result, data, data, Counter())
    return history


def extra_rules(target, language):
    """Ещё четыре формы доставки для каждого бонуса. Только фиксированные
    замены в проверенной учебной копии. Варианты с постоянным ответом
    нужны как крайние случаи, в библиотеку исходных сравнений не входят."""
    if target.sites != ("Bonus.eligible", "Shipping.meets") or language not in ("kotlin", "python"):
        raise ValueError("Другие роли или язык")
    kotlin = language == "kotlin"
    path = "Delivery.kt" if kotlin else "delivery.py"
    expr = b"amount > this.limit" if kotlin else b"amount > self.limit"
    rules = {"==": expr.replace(b">", b"=="), "!=": expr.replace(b">", b"!="),
             "always": b"true" if kotlin else b"True", "never": b"false" if kotlin else b"False"}
    for bonus in (">", ">=", "<", "<="):
        files = target.versions[bonus, ">"]
        if files[path].count(expr) != 1:
            raise ValueError("Изменился исходник доставки")
        for rule, value in rules.items():
            target.versions[bonus, rule] = {**files, path: files[path].replace(expr, value)}


def projects(root, *, extended=False):
    """Те же исполнения и отдельные входы оценки для опытов переноса."""
    samples, _, _, _ = gap.prepare(include_reserve=False)
    if extended:
        for language in ("python", "kotlin"):
            extra_rules(samples[language, "shipping"], language)
    folders = gap.lab.build(root, samples, {})
    for src, dst in (("python", "kotlin"), ("kotlin", "python")):
        seed = train(folders, samples[src, "expenses"], src)
        target = samples[dst, "shipping"]
        gap.align(samples[src, "shipping"], target, questions(100))
        if target.sites != ("Bonus.eligible", "Shipping.meets"):
            raise ValueError("Другие роли")
        cases = []
        for key, files in target.versions.items():
            revision = gap.project.describe("shipping", {p: dst for p in sorted(files)}, files)[1]
            row, control, repeat, truth = (gap.lab.run(folders, "shipping", key, dst, questions(n))
                                           for n in (100, 201, 100, -37))
            cases.append((Case(revision, row), control, repeat, truth))
        expected = set(dictionary(None if extended else seed, seed))
        if {c.row for c, *_ in cases} != expected or len(cases) != len(expected):
            raise ValueError("Ожидались все сочетания выбранных правил")
        yield dst, seed, cases


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        root = Path(work)
        for dst, seed, cases in projects(root):
            unknown = sorted(set(product((False, True), repeat=3)) - seed)
            results = {"real": defaultdict(Counter), "extra": defaultdict(Counter), "lessons": Counter()}
            # По очереди скрываем один знак доставки. Внутри серии лишь
            # одна редакция с этим знаком доступна для получения уроков.
            wide = {task: Scale(dictionary(None, seed), task) for task in TASKS}
            for absent in sorted(seed):
                start = seed - {absent}
                models = {n: (Scale(dictionary(start, seed), n), w) for n, w in wide.items()}
                for example, control, repeated, _ in cases:
                    if example.row[:3] != absent:
                        continue
                    with tempfile.TemporaryDirectory(dir=root) as tmp:
                        folder = Path(tmp)
                        (folder / ".stand").mkdir()
                        ring = Ring(folder, dst, start, seed)
                        results["lessons"].update(teach(send, ring, models, example, control, repeated))
                        boards = Ring(folder, dst, start, seed).snapshot()
                    results["lessons"].update(rounds=1, forms=len(boards.forms), warnings=len(boards.warnings))
                    plans = {n: (base, Scale(dictionary(start | boards.forms, seed), n), w)
                             for n, (base, w) in models.items()}
                    for case, _, _, truth in cases:
                        if case is not example:
                            evaluate(send, plans, boards, case, truth, results["real"])
                    for i, (a, b) in enumerate(product(unknown, sorted(seed))):
                        evaluate(send, plans, boards, Case(f"extra-{i}", a + b), a + b, results["extra"])
            results["history"] = [
                dict(bonus=held, reverse=reverse, steps=accumulating(send, root, dst, seed, held, reverse))
                for held in sorted(seed) for reverse in (False, True)]
            report[dst] = results
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
