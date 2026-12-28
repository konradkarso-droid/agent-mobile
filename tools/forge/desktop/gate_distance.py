"""D02. До какой ближайшей правки имеет смысл сохранять пробный черновик?

Один резерв gate_extra.probe, до трёх внутренних операций. Нет перехода
к ответу. Исходный журнал и действующий порядок работы не меняются.
"""
from collections import Counter
from itertools import permutations
import json
from pathlib import Path
import tempfile
from time import process_time_ns

from gate_bridge import Bridge
from gate_bridge_review import advance, review, spectra, stations, request, _profile
from gate_brief import Order
from gate_brief_study import PAIRS, build, expected, words
from gate_extra import probe
from gate_extra_study import LANGUAGES, blocked_lesson

# Условия доставки, бонуса или контрольное чтение без права редактировать.
READ = 2
ROUTES = tuple(permutations((0, 1, READ))) + ((0, READ, READ), (READ, 1, READ), (READ,) * 3)


def distance(missing, route):
    """Первая точка, где уже могли переписать все ошибочные функции.
    Видны только адреса будущих записей, исходы ещё неизвестны."""
    remaining = set(missing)
    if not remaining:
        return 0
    for i, role in enumerate(route, 1):
        remaining.discard(role)
        if not remaining:
            return i
    return None


def errors(order, row):
    return {i for i in range(2) if order.parts[i].candidates[0] != row[3*i:3*i+3]}


def shadow(order, plan, lang, route, horizon, lookup, repair, *, forecast=False):
    """Чистая работа на фрагментах. Неизвестный результат не становится кандидатом."""
    if (type(horizon) is not int or not 1 <= horizon <= 3 or len(route) > 3 or
            any(type(x) is not int or x not in (0, 1, READ) for x in route)):
        raise ValueError("Недопустимый маршрут")
    if order.state != "DRAFT" or plan.state != "DRAFT":
        return None, 0, 0
    parts = [plan.fragment(i, lang) for i in range(2)]
    route = route[:horizon]
    cost = 0
    code = None
    for i, role in enumerate(route):
        if role != READ:
            parts[role] = repair(role)
            if not isinstance(parts[role], str) or len(parts[role]) > 1024:
                return None, i+1, cost
        code = "\n".join(parts)
        row = _profile("draft-" + lang, code, order.limit, lang, lookup)
        if row is None:
            return None, i+1, cost
        if order.compare(row)[0] == "MATCH":
            return code, i+1, cost
        if forecast:
            start = process_time_ns()
            reachable = distance(errors(order, row), route[i+1:])
            cost += process_time_ns() - start
            if reachable is None:
                return code, i+1, cost
    return code, len(route), cost


def case(path, lang, pair, mask, route, policy, horizon, forecast, lookup, table, check_ring, broken=False):
    wrong = tuple(value ^ ((mask >> i) & 1) for i, value in enumerate(pair))
    bridge = Bridge.create(path, stations(lang), words(pair))
    stop = advance(bridge, 100, lang, lambda stage, _: words(wrong), lookup=lookup)
    trail = bridge.history()
    if stop.status != "VETO" or stop.first != "plan":
        raise ValueError("Суд не остановил подмену плана")
    order = request(trail.source.text, 100)
    plan = Order(100, trail.received[-1].text)
    cpu = 0
    # Отдельные контроли. Если доступ свободный, можно заново получить весь
    # черновик или сразу переписать только повреждённые места.
    if policy == "selective":
        start = process_time_ns()
        row = _profile("plan", trail.received[-1].text, 100, lang, lookup)
        route = tuple(sorted(errors(order, row)))
        cpu += process_time_ns() - start
    elif policy == "direct":
        route = (0, 1)
    if forecast:
        start = process_time_ns()
        row = _profile("plan", trail.received[-1].text, 100, lang, lookup)
        nearest = distance(errors(order, row), route[:horizon])
        cpu += process_time_ns() - start
        if nearest is None:
            return Counter(cases=1, skipped=1, cpu_ns=cpu)
    steps = []

    def supply(stage, _):
        if stage != "draft-" + lang:
            raise ValueError(stage)
        # Отдельный отрицательный контроль. Один из исполнителей копирует
        # повреждённое условие. Прогноз об этом не предупреждён.
        def repair(i):
            return (plan if broken and i == 0 else order).fragment(i, lang)
        if policy in ("direct", "selective"):
            parts = [repair(i) if i in route else plan.fragment(i, lang) for i in range(2)]
            steps.append(("\n".join(parts), 1, 0))
        else:
            steps.append(shadow(order, plan, lang, route, horizon, lookup, repair, forecast=forecast))
        return steps[-1][0]

    trial = probe(bridge, trail, 100, lang, supply, lookup=lookup)
    if (not trial.called or len(steps) != 1 or trial.guard(()) != "DEFER"
            or bridge.history() != trail or review(trail, 100, lang, lookup=lookup) != stop):
        raise ValueError("Пробная ветка повлияла на основную")
    code, used, elapsed = steps[0]
    rows = table[code]
    check_ring(code, rows, trial)
    ok = trial.status == "CANDIDATE"
    if ok != all(row == expected(pair) for row in rows):
        raise ValueError("Разошлись сверка и исполнение")
    result = Counter(cases=1, operations=used, candidates=int(ok), cpu_ns=cpu+elapsed,
                     writes=len(route) if policy in ("direct", "selective") else sum(r != READ for r in route[:used]))
    if ok:
        result["at_" + str(used)] += 1
    return result


def experiment():
    drafts = {pair: {lang: Order(100, words(pair)).draft(lang) for lang in LANGUAGES} for pair in PAIRS}
    results = {}
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        for lang in LANGUAGES:
            readings = build(root, lang, drafts, probes=True)
            table = {drafts[k][lang]: v for k, v in readings.items()}
            signs = spectra(lang, table)
            if set(signs) != set(table):
                raise ValueError("Неполный разбор спектрометра")
            lookup = lambda language, code: signs.get(code)
            ring = blocked_lesson(lang, readings)
            totals = {}
            for pair in PAIRS:
                for mask in (1, 2, 3):
                    for route in ROUTES:
                        for broken in (False, True):
                            for name, horizon, forecast in (("one", 1, False), ("two", 2, False),
                                                           ("three", 3, False), ("forecast", 3, True),
                                                           ("direct", 3, False), ("selective", 3, False)):
                                if broken and horizon < 3:
                                    continue
                                label = ("broken_" if broken else "") + name
                                with tempfile.TemporaryDirectory(dir=root) as folder:
                                    row = case(Path(folder)/"trial", lang, pair, mask, route, name, horizon,
                                               forecast, lookup, table, ring, broken)
                                if name in ("direct", "selective") and row["candidates"] != int(not broken or mask == 2):
                                    raise ValueError("Разошлись контрольные сборки")
                                if forecast and row["candidates"] != baseline:
                                    raise ValueError("Прогноз потерял или добавил кандидата")
                                baseline = row["candidates"]
                                totals.setdefault(label, Counter()).update(row)
            results[lang] = totals
    return results


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
