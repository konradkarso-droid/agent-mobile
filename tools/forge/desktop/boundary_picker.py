"""P06. Какой пример запросить, когда первый журнал больше не сужает
границы. Прогнозы доступны заранее, эталон открывается после выбора.
Только искусственные цепочки с неизменным порядком операций и передач.
"""
from collections import Counter
from itertools import combinations
from random import Random
import json

import section_review as review
import section_scale
from sliding_boundary import Contract, Journal
from transition_window import example


def update(groups, forecast, expected):
    """После сверки оставляем только позиции, входящие хотя бы в одно
    полное размещение. Край каждого соседа ограничивает следующий."""
    if len(expected) != len(groups) or any(type(x) is not int for x in expected):
        raise ValueError("Нужны итоги всех передач")
    return ordered(tuple(p for p in group if forecast[p] == value)
                   for group, value in zip(groups, expected))


def ordered(groups):
    """Пересечение проходов слева и справа после изменения части позиций."""
    left = []
    floor = 0
    for group in groups:
        keep = tuple(p for p in group if p > floor)
        if not keep:
            raise ValueError("Нет согласованного размещения")
        left.append(keep)
        floor = keep[0]
    for i in reversed(range(len(left) - 1)):
        left[i] = tuple(p for p in left[i] if p < left[i + 1][-1])
    return tuple(left)


def points(groups):
    return {i: g[0] for i, g in enumerate(groups) if len(g) == 1}


def pick(groups, pool, policy):
    """Кусок здесь — пара конкурирующих позиций одного стыка. Считаем
    доступность по разным разбиениям. Копии не увеличивают её. Порядок
    поступления решает ничью. Правильных итогов на этом этапе нет."""
    if policy not in ("first", "pairs", "rare", "close"):
        raise ValueError("Неизвестный порядок")
    if all(len(g) == 1 for g in groups):
        return None
    profiles = {}
    for key, row in pool.items():
        if any(p not in row or type(row[p]) is not int for g in groups for p in g):
            raise ValueError("Неполный прогноз")
        split = frozenset((i, a, b) for i, g in enumerate(groups)
                          for a, b in combinations(g, 2) if row[a] != row[b])
        if not split:
            continue
        if policy == "first":
            return key
        profiles.setdefault(split, key)
    if not profiles:
        return None
    if policy == "rare":
        availability = Counter(pair for split in profiles for pair in split)

    def score(split):
        if policy == "rare":
            # Сначала максимум пар, доступных только здесь, затем у двух и т.д.
            counts = Counter(availability[pair] for pair in split)
            return tuple(counts[i] for i in range(1, len(profiles) + 1))
        if policy == "close":
            row = pool[profiles[split]]
            # Сколько стыков получат точку при любом ответе по этому примеру.
            return sum(len(g) > 1 and len({row[p] for p in g}) == len(g) for g in groups), len(split)
        return len(split)

    return profiles[max(profiles, key=score)]


def ask(groups, pool, policy, budget, answer):
    """После каждого ответа заново выбираем пример по оставшимся пробелам.
    Бюджет относится к запросам эталона. Стоимость прогнозов считаем отдельно."""
    if policy not in ("first", "pairs", "rare", "close", "switch"):
        raise ValueError("Неизвестный порядок")
    if type(budget) is not int or budget < 0:
        raise ValueError("Нужен целый неотрицательный предел")
    remaining = dict(pool)
    steps = []
    while True:
        if all(len(g) == 1 for g in groups):
            return steps, "complete"
        if len(steps) == budget:
            return steps, "budget"
        rule = ("rare" if steps else "close") if policy == "switch" else policy
        key = pick(groups, remaining, rule)
        if key is None:
            return steps, "indistinguishable"
        groups = update(groups, remaining.pop(key), answer(key))
        steps.append((key, groups))


def forecasts(values, rng, count, local=False):
    """Восемь входов — объявленный размер набора. Меняем величины
    операций во всей цепочке или в одном случайном непрерывном участке."""
    n = len(values) - 1
    for _ in range(count):
        width = max(1, n // 4) if local else n
        start = rng.randrange(n - width + 1) if local else 0
        row = [0]
        for i, (x, y) in enumerate(zip(values, values[1:])):
            delta = y - x
            if start <= i < start + width:
                delta = (1 if delta > 0 else -1) * rng.randint(1, 9)
            row.append(row[-1] + delta)
        yield row


def audit(stats, groups, pool, first, answer, targets):
    """Отдельный контроль. Второй пример начинает с исходных пробелов,
    не видит решения первого. Ошибку вносим только в первый ответ."""
    key, state = first
    other = {k: row for k, row in pool.items() if row != pool[key]}
    check = pick(groups, other, "close")
    second = points(groups) if check is None else points(update(groups, other[check], answer(check)))
    stats.update(extra=int(check is not None), agreed=len(points(state).items() & second.items()))
    # Общая ошибка разметки. Обеим проверкам указывают одно и то же
    # допустимое по исходному журналу, но неверное размещение.
    if check is not None:
        alternative = tuple(g[0] for g in groups)
        if alternative == tuple(targets):
            alternative = tuple(g[-1] for g in groups)

        def misplaced(k):
            return points(update(groups, pool[k], tuple(pool[k][p] for p in alternative)))

        common = misplaced(key).items() & misplaced(check).items()
        stats["shared_error_runs"] += int(any(targets[j] != p for j, p in common))
    for i in range(len(targets)):
        bad = list(answer(key))
        bad[i] += 1
        try:
            proposal = points(update(groups, pool[key], bad))
        except ValueError:
            stats["rejected"] += 1
            continue
        wrong = {(j, p) for j, p in proposal.items() if targets[j] != p}
        stats["compatible_without_error"] += int(not wrong)
        stats.update(false_runs=int(bool(wrong)), false_positions=len(wrong),
                     disputed=sum(j in second and second[j] != p for j, p in wrong),
                     uncovered=sum(j not in second for j, p in wrong),
                     false_agreed=len(wrong & second.items()))


def compare(report, groups, rows, targets, focus):
    # Все прогнозы считаем локально. Эталон имитирует отдельный источник
    # с известными местами передач. Только он и оценка используют разметку.
    sites = {p for g in groups for p in g}
    pool = {key: {p: row[p] for p in sites} for key, row in enumerate(rows)}

    def answer(key):
        return tuple(rows[key][p] for p in targets)

    stats = report.setdefault("tasks", Counter())
    stats.update(programs=1, initial=len(points(groups)), focus=len(focus),
                 initial_focus=len(set(points(groups).values()) & focus),
                 forecast_steps=len(rows) * (len(rows[0]) - 1),
                 forecast_sites=len(rows) * len(sites))
    final = None
    checks = {}
    for policy in ("first", "pairs", "rare", "close", "switch"):
        steps, stop = ask(groups, pool, policy, len(pool) + 1, answer)
        if steps and policy in ("first", "close"):
            checks[policy] = steps[0]
        totals = report.setdefault(policy, Counter())
        totals.update([stop])
        totals.update(queries=len(steps))
        for label, limit in (("one", 1), ("two", 2), ("all", len(pool))):
            state = steps[min(limit, len(steps)) - 1][1] if steps else groups
            found = points(state)
            if any(targets[i] != p for i, p in found.items()):
                raise RuntimeError("Неверная граница")
            totals[label] += len(found)
            totals[label + "_focus"] += len(set(found.values()) & focus)
            totals[label + "_complete"] += int(len(found) == len(targets))
        if final is not None and state != final:
            raise RuntimeError("Завершённые проходы разошлись")
        final = state

    for policy, first in checks.items():
        audit(report.setdefault("audit_" + policy, Counter()), groups, pool, first, answer, targets)

    # Только для оценки после выбора. Сколько можно было бы получить
    # одним вопросом, заранее зная все эталонные ответы.
    stats["best_one"] += max(len(points(update(groups, row, answer(k)))) for k, row in pool.items())


def cases(seed, count, *, size_ranges=None):
    rng = Random(seed + 711)
    for whole, modules, local, truth in review.examples("irregular", seed, count, True, size_ranges=size_ranges):
        size = len(whole[0].links)
        _, values, _ = example(rng, size)
        order = list(range(1, size))
        rng.shuffle(order)  # Сохраняем последовательность задач опыта с окном.
        targets = sorted(truth)
        log = Journal(Contract(size, tuple(values[p] for p in targets)))
        for p in order:
            log.accept(p, values[p])
        groups = log.candidate_groups()
        yield whole, modules, local, targets, values, groups


def study(seed, count, rules=None):
    other = Random(seed + 1481)
    more, local = Random(seed + 2121), Random(seed + 3013)
    report = {"whole": {}, "local": {}}
    for whole, _, _, targets, values, groups in cases(seed, count):
        focus = section_scale.breakdown(whole, rules, set(targets))[2] if rules is not None else set()
        # Первый вход совпадает с дополнительным примером опыта с окном.
        rows = list(forecasts(values, other, 1)) + list(forecasts(values, more, 7))
        compare(report["whole"], groups, rows, targets, focus)
        compare(report["local"], groups, list(forecasts(values, local, 8, True)), targets, focus)
    return report


def experiment():
    calibration = review.examples("irregular", 9041 + 20000, 256, True)
    rules = review.train(((row[i], row[i + 1]) for row in calibration for i in (0, 2)),
                         review.STRICT_COST, symmetric=True)
    return dict(previous=study(9041 + 60000, 128, rules), fresh=study(9041 + 110000, 128),
                unseen=study(9041 + 170000, 128))


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
