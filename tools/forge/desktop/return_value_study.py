"""Проверка прогноза до возврата. Порядок заморожен перед первым
дополнительным проходом. Правильные ответы доступны только для оценки."""
from collections import Counter, defaultdict
from fractions import Fraction
import json
from math import comb
from pathlib import Path
import tempfile

from agreement_study import prepare, queues
from dispute_queue import reserve, resume
from dispute_study import open_queue
from research_gap import engine
from return_value import change_share, initial_index, prioritize
from task_transfer import projects


def expected(scores, fixed, seats, *, draw=None):
    """Точное среднее при случайных ничьих среди дел одной цены. Можно
    сначала отложить случайные draw дел из исходного множества."""
    n = len(scores)
    draw = n if draw is None else draw
    if not 0 <= seats <= draw <= n:
        raise ValueError("Невозможный размер очереди")

    def filled(size):
        # Сколько мест займут первые size дел рейтинга? Ровно k из них
        # попадают в отложенные с гипергеометрической вероятностью.
        ways = sum(min(k, seats) * comb(size, k) * comb(n - size, draw - k)
                   for k in range(min(size, draw) + 1))
        return Fraction(ways, comb(n, draw))

    groups = defaultdict(list)
    for key, score in scores.items():
        groups[score].append(key)
    total, size = Fraction(), 0
    for score in sorted(groups, reverse=True):
        keys = groups[score]
        take = filled(size + len(keys)) - filled(size)
        total += take * Fraction(sum(k in fixed for k in keys), len(keys))
        size += len(keys)
    return total


def run(send, queue, jobs, limit, scoring, *, reuse=None):
    outcomes, stats = resume(send, queue, jobs, limit, reuse=reuse)
    closed, fixed = set(), set()
    for key, (status, answer) in outcomes.items():
        if status == "DEFERRED":
            continue
        original, truth = scoring[key]
        if status != "FIT" or answer != truth:
            raise ValueError("Суд не подтвердил верный ответ")
        closed.add(key)
        if answer != original:
            fixed.add(key)
    if stats["cost"] > limit or len(queue) + len(closed) != len(outcomes):
        raise ValueError("Нарушена цена или потерян спор")
    return closed, fixed, stats


def batch(send, models, examples, report):
    entries, offers = prepare(models, examples)
    prefixes = [(example[0].scopes, first.receipts) for *_, example, first in entries]
    known = initial_index(prefixes)
    # Отдельный прогноз только по соседней задаче о равенстве на пороге.
    equal = initial_index(prefix for prefix, entry in zip(prefixes, entries, strict=True)
                          if entry[0].task == "equal")
    pool = {}
    for i, offer in enumerate(offers):
        if offer.kind == "LONG":
            _, _, full, (case, *_), first = entries[i]
            pool[str(i)] = change_share(full, case.scopes, first, first.receipts, equal)
    long = set(pool)
    queue, jobs, scoring, deferred, free, budget = open_queue(send, entries, offers, report["start"])
    # Для расчёта перестановок нужны одинаковые условия во всех делах
    # до первой уступки, даже если позже часть из них успела задать вопрос.
    for key in long:
        first = entries[int(key)][-1]
        if jobs[key].full.task != "profile" or reserve(jobs[key], first.receipts) != (2, 7):
            raise ValueError("Изменилась цена длинного спора")
    donors = set(deferred)
    closed, fixed, stats = run(send, queue, jobs, free, scoring)
    if closed & long:
        raise ValueError("Длинные споры уже получили место")
    report["residual"].update(closed=len(closed), fixed=len(fixed), cost=stats["cost"])

    # Внутри очереди варианты отличаются только порядком длинных споров.
    # Ни одного нового чтения до фиксации обеих оценок и всех порядков.
    local_order, local = prioritize(queue, jobs, donors, {})
    ranked, shared = prioritize(queue, jobs, donors, known)
    if list(queue) != list(local_order) or set(local) != donors or set(shared) != donors:
        raise ValueError("Изменился исходный порядок или набор споров")
    if any(pool[k] != shared[k] for k in donors):
        raise ValueError("Показания на пороге недостаточно для того же прогноза")
    reverse = {k: queue[k] for k in reversed(deferred)} | queue
    reverse_ranked, _ = prioritize(reverse, jobs, donors, known)

    reference, corrected = [], set()
    for mode, plan in (("fifo", queue), ("shared", ranked), ("reverse", reverse),
                       ("reverse_shared", reverse_ranked)):
        pending = plan.copy()
        step = 0
        while pending:
            closed, fixed, stats = run(send, pending, jobs, budget, scoring)
            if not closed:
                raise ValueError("Нет продвижения")
            step += 1
            returned = len(closed & donors)
            checks = (stats["questions"], stats["checks"], returned, closed - donors, fixed - donors)
            if mode == "fifo":
                reference.append(checks)
            elif checks != reference[step - 1]:
                raise ValueError("Изменились затраты или места остальных дел")
            if step == 1:
                report[mode].update(limit=budget, cost=stats["cost"], closed=len(closed),
                                    fixed=len(fixed), returned=returned, returned_fixed=len(fixed & donors))
                if mode.startswith("reverse"):
                    break
            if returned:
                report[mode + "_by_round"][step] += len(fixed & donors)
            if mode == "fifo":
                corrected.update(fixed)
        if mode == "shared" and step != len(reference):
            raise ValueError("Изменилось число проходов")

    # Оценка только после вердиктов по всей очереди. В исходной выдаче
    # длинных споров одна проба всегда стоит одно место без контроля.
    seats = reference[0][2]
    uniform = dict.fromkeys(pool, 0)
    report["order"].update(long=len(long), long_fixed=len(long & corrected),
                           delayed=len(donors), delayed_fixed=len(donors & corrected),
                           random_delayed=expected(uniform, corrected, len(donors)),
                           random_fifo=expected(local, corrected, seats),
                           random_shared=expected(shared, corrected, seats),
                           both_random=expected(uniform, corrected, seats, draw=len(donors)),
                           both_shared=expected(pool, corrected, seats, draw=len(donors)))
    for label, scores in (("local", local), ("shared", shared)):
        for key, chance in scores.items():
            changed = int(key in corrected)
            report[label + "_forecast"][str(chance)] += 1
            report[label + "_actual"][str(chance)] += changed
            report["squared_error"][label] += (chance - changed) ** 2


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        for lang, seed, examples in projects(Path(work), extended=True):
            total = defaultdict(Counter)
            for models in queues(seed):
                batch(send, models, examples, total)
            report[lang] = total
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2, default=float))
