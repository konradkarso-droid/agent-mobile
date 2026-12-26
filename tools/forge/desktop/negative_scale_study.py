"""Перенос отрицательного опыта. В каждой очереди свои уроки, одна
стоимость пробы и одинаковый бюджет у всех способов расстановки."""
from collections import Counter, defaultdict
from dataclasses import dataclass
from fractions import Fraction
from itertools import product
import json
from pathlib import Path
import tempfile

from negative_scale import Warnings
from research_gap import engine
from task_lessons import Ring
from task_review import investigate
from task_scale import Code, Scale, TASKS, dictionary
from task_transfer import Case, projects, teach


# Объявленные размеры очереди. Ничьи усредняются точно, без отбора удачного порядка.
BUDGETS = (4, 8, 16)


@dataclass(frozen=True)
class Trial:
    code: Code
    ranks: dict
    synthetic: bool
    wrong: bool
    resolved: bool


def allocate(ranks, budget):
    """Вероятность попадания в первые места при равномерной перестановке
    внутри каждой ничьей. Скрытые результаты не участвуют."""
    if type(budget) is not int or not 0 <= budget <= len(ranks):
        raise ValueError("Недостаточно вопросов для сравнения")
    costs = Counter(ranks)
    weights = {}
    for value in sorted(costs, reverse=True):
        paid = min(costs[value], budget)
        weights[value] = Fraction(paid, costs[value])
        budget -= paid
    return tuple(weights[x] for x in ranks)


def score(report, queue):
    report["cases"].update(queues=1, eligible=len(queue), errors=sum(t.wrong for t in queue),
                           possible=sum(t.wrong and t.resolved for t in queue))
    # Диагностика после расстановки. У одинаковых путей одной задачи
    # на одном снимке должны совпадать все доступные приоритеты.
    groups = defaultdict(list)
    for t in queue:
        groups[t.code].append(t)
    for group in groups.values():
        if any(t.ranks != group[0].ranks for t in group):
            raise ValueError("Разные приоритеты при одном наборе показаний")
        wins = sum(t.wrong and t.resolved for t in group)
        report["cases"].update(groups=1, balanced=int(2 * wins == len(group)),
                               twins=int(len(group) == 2 and wins == 1 and all(t.resolved for t in group)))
    for mode in queue[0].ranks:
        stats = report[mode]
        ranks = [t.ranks[mode] for t in queue]
        for t, rank in zip(queue, ranks):
            if rank and not mode.startswith("forecast"):
                stats.update(alerts=1, errors=int(t.wrong), fixed=int(t.wrong and t.resolved),
                             correct=int(not t.wrong), real=int(not t.synthetic))
        for budget in BUDGETS:
            weights = allocate(ranks, budget)
            for outcome in ("waiting", "fixed", "confirmed"):
                stats[f"{budget}_{outcome}"] += 0
            for w, t in zip(weights, queue):
                outcome = "waiting" if not t.resolved else "fixed" if t.wrong else "confirmed"
                stats[f"{budget}_{outcome}"] += w


def trial(send, warnings, model, case, truth, synthetic):
    _, wide = warnings.models[model.task]
    first = model.run(case.scopes, case.read)
    ranks = warnings.scores(model, case.scopes, first)
    if ranks is None:
        return None
    # Для оценки воспроизводим каждый возможный выбор на том же снимке.
    # Ранжирование закончено до дополнительного чтения. Книгу не меняем.
    before, after = investigate(send, model, wide, case.scopes, case.read, extra=1)
    if (before != first or len(after.receipts) != len(first.receipts) + 1
            or after.status not in ("READY", "LIMIT")):
        raise ValueError("Нарушена цена вопроса")
    expected = TASKS[model.task](truth)
    if after.status == "READY" and after.answer != expected:
        raise ValueError("Неверное уточнение")
    return Trial(first.code, ranks, synthetic, first.answer != expected, after.status == "READY")


def session(send, root, lang, seed, start, models, examples, lesson, totals):
    example, control, repeat, _, _ = lesson
    with tempfile.TemporaryDirectory(dir=root) as tmp:
        folder = Path(tmp)
        (folder / ".stand").mkdir()
        ring = Ring(folder, lang, start, seed)
        teach(send, ring, models, example, control, repeat)
        boards = Ring(folder, lang, start, seed).snapshot()
    warnings = Warnings(boards, models)
    # Отдельный контроль состава. Из оценки убираем также пару учебной
    # версии, отличающуюся только ответом о доставке ниже порога. Признак
    # используется для разбиения примеров, в расчёт приоритета не попадает.
    twin = tuple(not value if i == 2 else value for i, value in enumerate(example.row))
    if sum(case.row == twin for case, *_ in examples) != 1:
        raise ValueError("Нет однозначной пары для контроля")
    for label, forms in (("frozen", start), ("updated", start | boards.forms)):
        queue, paired = [], []
        for name in TASKS:
            model = Scale(dictionary(forms, seed), name)
            for case, _, _, truth, synthetic in examples:
                if case is example:
                    continue
                entry = trial(send, warnings, model, case, truth, synthetic)
                if entry is not None:
                    queue.append(entry)
                    if case.row != twin:
                        paired.append(entry)
        score(totals[label], queue)
        score(totals[label + "_paired"], paired)


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        root = Path(work)
        for lang, seed, cases in projects(root):
            examples = [(*entry, False) for entry in cases]
            novel = sorted(set(product((False, True), repeat=3)) - seed)
            for i, (a, b) in enumerate(product(novel, sorted(seed))):
                row = a + b
                examples.append((Case(f"extra-{i}", row), row, row, row, True))
            wide = {task: Scale(dictionary(None, seed), task) for task in TASKS}
            runs = {kind: {label: defaultdict(Counter) for label in ("frozen", "updated", "frozen_paired", "updated_paired")}
                    for kind in ("real", "extra")}
            for lesson in examples:
                # На исполнениях, как раньше, скрываем одну форму доставки
                # из четырёх. Дополнительной формы в словаре ещё не было.
                start = seed - {lesson[0].row[:3]}
                models = {n: (Scale(dictionary(start, seed), n), w) for n, w in wide.items()}
                session(send, root, lang, seed, start, models, examples, lesson,
                        runs["extra" if lesson[-1] else "real"])
            report[lang] = runs
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2, default=float))
