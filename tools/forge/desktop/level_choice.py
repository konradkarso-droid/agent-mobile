"""P06. Выбор уровня до проверки и однократная смена после совпадения.

Языки сверяются тем же способом, что в probe_levels. Прогноз видит только
форму, разрешённые пробы и два независимых учебных набора.
"""
from collections import Counter
from itertools import product
import json

import probe_levels as lab


CALIBRATION = (4, 6, 9, 16)
FRESH = (22, 26, 34, 41)
REPEAT = (43, 52, 65, 78)
KNOWN = {(0, 1, 2), (1, 2, 0), (2, 0, 1)}


def price(order, outcomes):
    return next((i for i, index in enumerate(order, 1) if outcomes[index]), len(order))


def decide(options, evidence, current=None):
    """Решения двух уровней с одинаковым порядком не дают двух голосов.
    Без строгого улучшения при пересмотре инициативу не передаём."""
    if not evidence:
        return current
    costs = {name: sum(price(plan, row) for row in evidence) for name, plan in options.items()}
    return best_cost(costs, current)


def best_cost(costs, current):
    """При нехватке данных или ничьей сохраняем исходный выбор."""
    if not costs:
        return current
    best = min(costs, key=costs.get)
    if current is not None and costs[current] <= costs[best]:
        return current
    return best


def protect(options, evidence, current):
    """Цена не должна вырасти ни на одном из калибровочных случаев."""
    safe = {name: plan for name, plan in options.items()
            if all(price(plan, row) <= price(options[current], row) for row in evidence)}
    return decide(safe, evidence, current)


class Selector:
    def __init__(self, lessons, calibration):
        if lessons.keys() & calibration.keys():
            raise ValueError("Повтор опыта при выборе уровня")
        self.tables = lab.train(lessons)
        self.calibration = lab.train(calibration)
        self.cache = {}

    def plans(self, form, order):
        options = {}
        for depth, name in enumerate(lab.LEVELS):
            used, rows = lab.history(self.tables, form, depth)
            if used != depth:
                continue
            key = depth, lab.features(form)[depth], tuple(order)
            if key not in self.cache:
                self.cache[key] = tuple(lab.schedule(order, rows, 3))
            options[name] = self.cache[key]
        return options

    def evidence(self, form):
        return self.calibration[lab.LEVELS.index("roles")].get(form) or \
            self.calibration[lab.LEVELS.index("aligned")].get(form, [])

    def choose(self, form, order):
        # На новой расстановке возможен только перенос, без доступа
        # к проверочным ответам самой расстановки.
        evidence = self.evidence(form)
        options = self.plans(form, order)
        if not options or not evidence:
            return "original", tuple(order), options
        first = decide(options, evidence)
        return first, options[first], options

    def withdraw(self, form, order, removed, current):
        """Отзыв допуска до запуска. Тест убирается во всех вариантах.
        Как в опыте Суда, сравниваем простую отмену и пересмотр оснований."""
        if removed not in order or len(order) < 2:
            raise ValueError("Нет такой развилки")
        remaining = tuple(i for i in order if i != removed)
        plans = self.plans(form, remaining)
        if current == "original":
            return current, remaining, remaining, current, remaining
        evidence = self.evidence(form)
        selected = decide(plans, evidence, current)
        guarded = protect(plans, evidence, current)
        return selected, plans[current], plans[selected], guarded, plans[guarded]

    def after_miss(self, form, first, options):
        """Вызывается только после реального совпадения первого теста.
        Для всех уровней сохраняем остальной порядок, исключая уже прочитанное."""
        plan = options[first]
        evidence = self.evidence(form)
        remaining = {name: tuple(i for i in seq if i != plan[0]) for name, seq in options.items()}
        selected = decide(remaining, [row for row in evidence if not row[plan[0]]], first)
        return selected, (plan[0],) + remaining[selected]


def measure(lessons, calibration, control, orders):
    if (lessons.keys() | calibration.keys()) & control.keys():
        raise ValueError("Контроль попал в обучение")
    selector = Selector(lessons, calibration)
    totals, choices = Counter(), Counter()
    stats = Counter(runs=0, miss=0, switch=0, better=0, worse=0, quiet=0)
    if not orders or any(not seq or len(set(seq)) != len(seq) or
                         any(type(i) is not int or i not in range(10) for i in seq) for seq in orders):
        raise ValueError("Нужны разные допустимые позиции")
    for (form, _), outcomes in control.items():
        for order in orders:
            first, plan, options = selector.choose(form, order)
            choices[first] += 1
            stats["runs"] += 1
            final = plan
            if first != "original" and not outcomes[plan[0]]:
                stats["miss"] += 1
                second, final = selector.after_miss(form, first, options)
                if second != first:
                    stats["switch"] += 1
            if sorted(final) != sorted(order) or final[0] != plan[0]:
                raise RuntimeError("Нарушена очередь")
            before, after = price(plan, outcomes), price(final, outcomes)
            stats["better"] += int(after < before)
            stats["worse"] += int(after > before)
            if not any(outcomes[i] for i in order):
                stats["quiet"] += 1
                if after != len(order):
                    raise RuntimeError("Выдано совпадение без полной сверки")
            totals.update(original=price(order, outcomes), selected=before, revised=after)
            for name, seq in options.items():
                totals[name] += price(seq, outcomes)
    return dict(counts=dict(stats), checks=dict(totals), chosen=dict(choices))


def revisions(lessons, calibration, control, orders):
    if (lessons.keys() | calibration.keys()) & control.keys():
        raise ValueError("Контроль попал в обучение")
    selector = Selector(lessons, calibration)
    stats = Counter(runs=0, switch=0, better=0, worse=0, quiet=0, protected=0, helped=0, hurt=0)
    totals = Counter()
    for (form, _), outcomes in control.items():
        for order in orders:
            current, plan, _ = selector.choose(form, order)
            for removed in order:
                simple = tuple(i for i in plan if i != removed)
                selected, same, revised, guarded, safe = selector.withdraw(form, order, removed, current)
                if any(sorted(simple) != sorted(p) or removed in p for p in (same, revised, safe)):
                    raise RuntimeError("Нарушен отзыв пробы")
                stats["runs"] += 1
                stats["switch"] += int(current != selected)
                stats["quiet"] += int(not any(outcomes[i] for i in simple))
                fixed, switched = price(same, outcomes), price(revised, outcomes)
                stats["better"] += int(switched < fixed)
                stats["worse"] += int(switched > fixed)
                cautious = price(safe, outcomes)
                stats["protected"] += int(current != guarded)
                stats["helped"] += int(cautious < fixed)
                stats["hurt"] += int(cautious > fixed)
                totals.update(cancel=price(simple, outcomes), fixed=fixed, revised=switched, guarded=cautious)
    return dict(counts=dict(stats), checks=dict(totals))


def rotate(indices):
    return [indices[i:] + indices[:i] for i in range(len(indices))]


def experiment():
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    scales = lab.TRAIN + CALIBRATION + lab.CONTROL + FRESH + REPEAT
    rows = [xs for n in scales for xs in lab.inputs(n)]
    if len(set(rows)) != len(rows):
        raise RuntimeError("Вход повторён")
    training = lab.evaluate(forms, lab.TRAIN)
    calibration = lab.evaluate(forms, CALIBRATION)
    tests = lab.evaluate(forms, lab.CONTROL)
    fresh = lab.evaluate(forms, FRESH)
    repeat = lab.evaluate(forms, REPEAT)

    def split(samples, known):
        return {key: row for key, row in samples.items() if (key[0][-1] in KNOWN) == known}

    full = rotate(tuple(range(10)))
    small = rotate(tuple(range(4)))
    # Дополнительная проверка при неполном наборе доступных тестов.
    # По очереди доступна каждая из шести граничных подстановок.
    partial = [order for i in range(4, 10) for order in rotate((0, 1, 2, 3, i))]
    return dict(full=measure(training, calibration, tests, full),
                small=measure(training, calibration, tests, small),
                new_roles=measure(split(training, True), split(calibration, True), split(tests, False), full),
                partial=measure(training, calibration, tests, partial),
                new_partial=measure(split(training, True), split(calibration, True),
                                    split(fresh, False), partial),
                withdrawn=revisions(split(training, True), split(calibration, True),
                                    split(fresh, False), full),
                repeat=revisions(split(training, True), split(calibration, True),
                                 split(repeat, False), full))


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
