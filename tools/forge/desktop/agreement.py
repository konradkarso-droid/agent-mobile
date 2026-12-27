"""Любопытство при согласии двух словарей. Как и в Суде, область
проверки задаётся до опыта. Здесь доступны только возможные формы правил
и открытые квитанции, без показаний контроля и ответов оценки."""
from collections import defaultdict
from dataclasses import dataclass
from fractions import Fraction

from task_review import answers, compatible, forecast, investigate, replay
from task_scale import POSITIONS


@dataclass(frozen=True)
class Offer:
    kind: str
    chance: Fraction = Fraction()
    reserve: int = 0


def assess(small, wide, full, scopes, first):
    """Может ли отсутствующая в обоих словарях форма изменить вывод?
    При споре отдельно выделяем случаи, где даже самая удачная следующая
    проба не даст достаточного основания ни при одном из двух исходов."""
    if (small.task != wide.task or wide.task != full.task or
            small.domain & wide.domain != small.domain or wide.domain & full.domain != wide.domain):
        raise ValueError("Разные задачи или области проверки")
    if first.status != "READY":
        return Offer("INCOMPLETE")
    replay(small, scopes, first)
    facts = tuple((scopes.index(r.trace.scope), r.value) for r in first.receipts)
    left = compatible(full, facts)
    if answers(full, left) == {first.answer}:
        return Offer("SETTLED")
    if answers(wide, compatible(wide, facts)) == {first.answer}:
        chance = max(forecast(full, left, first.answer).values())
        # Одна проба и максимум по одному контрольному чтению на каждое
        # показание, включая только что приобретённое.
        return Offer("GAP", chance, len(facts) + 2)
    for i in POSITIONS:
        for bit in (False, True):
            group = [k for k in left if full.table[k][i] == bit]
            if len(answers(full, group)) == 1:
                return Offer("DISPUTE")
    return Offer("LONG")


def schedule(offers, *, controls=True, average=False):
    """Одна очередь с одной оставшейся пробой на спор. Места уступают
    только длинные споры. При ничьей сохраняем порядок входа. Для замера
    можно усреднить по всем перестановкам равных по цене и прогнозу заявок."""
    donors = [i for i, o in enumerate(offers) if o.kind == "LONG"]
    budget = len(donors)
    weights = [o.kind == "DISPUTE" for o in offers]

    def assign(indices, count):
        for rank, i in enumerate(indices):
            weights[i] = Fraction(count, len(indices)) if average else rank < count

    groups = defaultdict(list)
    for i, o in enumerate(offers):
        if o.kind == "GAP" and o.chance:
            cost = o.reserve if controls else 1
            groups[o.chance / cost, cost].append(i)
    for key in sorted(groups, reverse=True):
        indices = groups[key]
        cost = key[1]
        chosen = min(len(indices), budget // cost)
        budget -= chosen * cost
        assign(indices, chosen)
    assign(donors, budget)
    return tuple(weights)


def probe(send, small, model, scopes, first, read, *, selected=True, extra=1):
    """При пропуске спорного дела TOTE не получает вопроса. Исходный
    ответ остаётся неподтверждённым. Раздельно считаем средние доли и
    фактический допуск для конкретного порядка очереди."""
    if type(selected) is not bool:
        raise ValueError("Нужен выбор места, а не его вероятность")
    _, after = investigate(send, small, model, scopes, read, policy="change", extra=extra,
                           previous=first, priority=lambda _: selected)
    return after
