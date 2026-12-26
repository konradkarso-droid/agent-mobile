"""P06. Стоимость лишней пробы и ценность раннего обнаружения разницы.
Сравниваем только две независимые пробы, без прав на их запуск."""
from collections import Counter
from dataclasses import dataclass, replace
from itertools import combinations, product
import json
from pathlib import Path
import tempfile

from expected_receipt import Estimate, ExpectedReceipts, continuation
from missing_probe import next_probe
import level_choice
import probe_levels as lab
from queue_mirror import Job
from queue_observation import Window


@dataclass(frozen=True)
class Price:
    remaining: int
    duration: int
    extra: int
    per_tick: int
    policy: str = "forecast"

    def __post_init__(self):
        if self.policy not in ("forecast", "now", "wait"):
            raise ValueError("Неизвестный режим")
        if any(type(x) is not int or x < 0 for x in
               (self.remaining, self.duration, self.extra, self.per_tick)) or not self.duration:
            raise ValueError("Нужны целые неотрицательные цены и положительная длительность")

    def losses(self, first, second):
        # При расхождении в обеих пробах сравниваем, какая вернётся раньше.
        # Если отличается лишь вторая, при ожидании она начнётся позже на весь остаток.
        lead = max(0, self.remaining - self.duration) if first else self.remaining
        return (self.extra if first else 0, self.per_tick * lead if second else 0)

    def estimate(self, rows, first, second):
        if not rows:
            return None
        # Суммы по одному и тому же числу примеров. Деление не меняет выбора.
        costs = [self.losses(row[first], row[second]) for row in rows]
        return Estimate(len(rows), sum(x for x, _ in costs), sum(y for _, y in costs), self.policy)


def choose_policies(lessons, calibration, prices, width):
    """По очереди скрываем каждую знакомую расстановку целиком.
    Предсказываем по двум оставшимся, цену ошибки считаем на скрытой."""
    if lessons.keys() & calibration.keys() or any(form[-1] not in level_choice.KNOWN
                                                  for form, _ in lessons.keys() | calibration.keys()):
        raise ValueError("Нужны раздельные учебные наборы известных ролей")
    totals = {name: Counter() for name in prices}
    for hidden in sorted(level_choice.KNOWN):
        def without(rows):
            return {k: v for k, v in rows.items() if k[0][-1] != hidden}
        selector = level_choice.Selector(without(lessons), without(calibration))
        for (form, _), results in calibration.items():
            if form[-1] != hidden:
                continue
            _, first = next_probe(selector, form, range(width), {}, set())
            _, second = next_probe(selector, form, range(width), {}, {first})
            for name, price in prices.items():
                estimate = price.estimate(selector.evidence(form), first, second)
                early, late = price.losses(results[first], results[second])
                totals[name].update(now=early, wait=late, forecast=late if estimate and estimate.wait else early)
    return {k: min(("now", "wait", "forecast"), key=v.__getitem__) for k, v in totals.items()}


def experiment(width):
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    known = [form for form in forms if form[-1] in level_choice.KNOWN]
    fresh = [form for form in forms if form[-1] not in level_choice.KNOWN]
    lessons = lab.evaluate(known, lab.TRAIN)
    calibration = lab.evaluate(known, level_choice.CALIBRATION)
    selector = level_choice.Selector(lessons, calibration)
    # Объявленные цены и сроки. Показания устройств не используются.
    prices = {"short": Price(1, 2, 1, 1), "long": Price(5, 2, 1, 1), "costly": Price(5, 2, 4, 1)}
    policies = choose_policies(lessons, calibration, prices, width)
    plans = {}
    with tempfile.TemporaryDirectory() as work:
        for n, form in enumerate(fresh):
            loop = ExpectedReceipts(Job("example", str(n), "v1"), selector, form, range(width))
            first = loop.plan().next_index
            window = Window.create(Path(work) / f"{n}.db", loop.address(first))
            loop.expect(first, window)
            execution = window.enter("first", "compare")
            second = loop.plan().next_index
            previous = loop.plan(conserve=True).status == "wait"
            for name, price in prices.items():
                plan, fork = loop.quote(price)
                estimate = fork.estimate
                if not estimate or plan.next_index != (None if estimate.wait else second):
                    raise RuntimeError("Неполный прогноз")
                selected = loop.plan(price=replace(price, policy=policies[name]))
                plans[form, name] = fork, previous, estimate.wait, selected.status == "wait"
            # Проверка ветви на отдельной учебной квитанции совпадения.
            window.finish(execution, 0)
            window.close()
            if loop.plan().next_index != fork.after_match:
                raise RuntimeError("Прогноз не совпал с пересмотром")

    # Числа и ответы контроля появляются только после прогноза по форме.
    report = {"policy": policies}
    for group, scales in (("fresh", level_choice.FRESH), ("repeat", level_choice.REPEAT)):
        totals = {name: Counter() for name in prices}
        branches = Counter()
        report[group] = {"branches": branches, **totals}
        improved, lost = set(), set()
        for (form, _), results in lab.evaluate(fresh, scales).items():
            # Отдельный опыт. Дожидаемся первой и сравниваем два продолжения.
            branch = plans[form, "short"][0]
            if not results[branch.pending]:
                same, changed = results[branch.parallel], results[branch.after_match]
                if changed != same:
                    (improved if changed else lost).add(form)
                branches.update(continued=1, changed=int(branch.parallel != branch.after_match),
                                better=int(changed and not same), worse=int(same and not changed),
                                same_plan_found=int(same), branch_found=int(changed))
            # Цена ожидания измеряется при одной и той же второй пробе.
            for name, price in prices.items():
                fork, previous, forecast, wait = plans[form, name]
                first, second = fork.pending, fork.parallel
                early, late = price.losses(results[first], results[second])
                totals[name].update(runs=1, waits=int(wait), saved=int(wait and results[first]),
                                    delayed=int(wait and late > 0),
                                    now=early, wait=late, previous=late if previous else early,
                                    forecast=late if forecast else early, selected=late if wait else early,
                                    minimum=min(early, late))
        branches.update(improved_forms=len(improved), lost_forms=len(lost))
    return report


def rotate_roles():
    """Проверка устойчивости. Каждую тройку расстановок по очереди
    считаем знакомой. Проходы перекрываются, считаем также разные формы."""
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    lessons = lab.evaluate(forms, lab.TRAIN)
    calibration = lab.evaluate(forms, level_choice.CALIBRATION)
    held = lab.evaluate(forms, level_choice.REPEAT)
    stats = Counter()
    wins, losses = set(), set()
    for roles in combinations(lab.ROLES, 3):
        def restrict(rows):
            return {k: v for k, v in rows.items() if k[0][-1] in roles}
        selector = level_choice.Selector(restrict(lessons), restrict(calibration))
        delta = 0
        for form in forms:
            if form[-1] in roles:
                continue
            _, first = next_probe(selector, form, range(4), {}, set())
            _, parallel = next_probe(selector, form, range(4), {}, {first})
            follow, _ = continuation(selector, form, range(4), {}, first)
            for n in level_choice.REPEAT:
                results = held[form, n]
                stats["runs"] += 1
                if results[first]:
                    continue
                stats["continued"] += 1
                if results[parallel] != results[follow]:
                    delta += 1 if results[follow] else -1
                    (wins if results[follow] else losses).add(form)
                    stats["better" if results[follow] else "worse"] += 1
        stats["win" if delta > 0 else "loss" if delta < 0 else "tie"] += 1
    stats.update(improved_forms=len(wins), lost_forms=len(losses), both=len(wins & losses))
    return stats


if __name__ == "__main__":
    print(json.dumps({4: experiment(4), 10: experiment(10), "rotation": rotate_roles()}, indent=2))
