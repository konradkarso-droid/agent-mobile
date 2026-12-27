"""Какие проверки поместятся на трёх местах стенда D02.

Обычный ответ может опровергнуть версию. Для подтверждения нужны
отличия от каждой альтернативы, видимые в обход общей передачи ответов.
Замкнутость таблицы и происхождение измерений обеспечивает сам опыт.
"""
from dataclasses import dataclass
from itertools import combinations

from code_gap_map import tagged
from source_check import Receipt, Scope, Trace, lineage, select
from task_scale_study import questions


GUARDED = ("guarded", "zeros", "quick", "auto")


@dataclass(frozen=True)
class Offer:
    trace: Trace
    positions: tuple
    price: int
    excludes: int
    expected: object

    @property
    def method(self):
        return self.trace.scope.question[0]


@dataclass(frozen=True)
class Result:
    status: str
    steps: tuple
    spent: int
    remaining: int | None


def observe(method, positions, row):
    if method == "probe":
        return row[positions[0]]
    if method == "change":
        i, j = positions
        return int(row[j]) - int(row[i])
    if method == "source-code":
        return row
    raise ValueError("Неизвестный способ проверки")


def offers(inputs, claim, rows, originals, graph):
    """Только предложения, без чтения целевого кода и новых ответов.
    Цены 1, 2, 3 условные. Один контраст требует двух вызовов одной функции."""
    name, revision = originals[0].scope.project, originals[0].scope.revision
    indices = range(len(inputs))
    menu = [("probe", (i,), 1) for i in indices]
    menu.extend(("change", (i, j), 2) for i, j in combinations(indices, 2)
                if inputs[i][0] == inputs[j][0] and type(claim[i]) is type(claim[j]))
    if name == "shipping" and inputs == questions(503):
        menu.append(("source-code", tuple(indices), 3))
    raw = lineage(graph, "probe")
    distinct = {}
    for method, positions, price in menu:
        scope = Scope(name, revision, (method, tuple(inputs[i] for i in positions)))
        trace = Trace(scope, method, f"{method}/{positions}")
        if select(scope, originals, (trace,), graph) is None:
            continue
        if method != "probe" and raw and not raw.isdisjoint(lineage(graph, method)):
            continue
        expected = observe(method, positions, claim)
        mask = sum(1 << i for i, row in enumerate(rows)
                   if observe(method, positions, row) != expected)
        if mask:
            # Два вопроса одного способа с одинаковыми различиями
            # не дают дополнительного охвата.
            distinct.setdefault((method, mask), Offer(trace, positions, price, mask, expected))
    return tuple(distinct.values())


def control(originals, graph, packet):
    """Учебная посылка в обход программы проходит через тот же канал
    сравнения. Проверяет только передачу. Не исключает ни одной версии."""
    ref = originals[0].scope
    scope = Scope(ref.project, ref.revision, ("control", packet))
    trace = Trace(scope, "change", "control")
    if select(scope, originals, (trace,), graph) is None:
        return None
    return Offer(trace, (), 1, 0, packet)


def quick(pool, left, budget, slots, calibration):
    """Дешёвый контроль опыта. При доступном коде читаем только его,
    иначе каждый раз выбираем пару с самым большим остаточным охватом."""
    for q in pool:
        if q.method == "source-code" and q.price <= budget:
            return (q,)
    path = []
    while left and len(path) < slots:
        q = max((x for x in pool if x.method == "change" and x.price <= budget),
                key=lambda x: (x.excludes & left).bit_count(), default=None)
        if not q or not q.excludes & left:
            break
        path.append(q)
        budget -= q.price
        left &= ~q.excludes
    if not left and calibration and len(path) < slots and budget >= calibration.price:
        path.append(calibration)
    return tuple(path)


def choose(pool, left, budget, slots, policy, independent, used=(), calibration=None):
    """Сначала охват при общем сбое, затем его независимая перепроверка.
    При равенстве — охват без сбоя и сумма затрат до первого опровержения
    по каждой альтернативе в обоих режимах, включая саму заявленную версию.
    Выбран только порядок, итог зависит от реальных квитанций."""
    if policy in ("quick", "auto"):
        simple = quick(pool, left, budget, slots, calibration)
        # При двух разных способах перепроверки считаем ценность обоих.
        # Если доступны только пары, достаточно полного простого разбора.
        sources = {x.method for x in pool if x.method != "probe"}
        if policy == "quick" or (len(sources) == 1 and simple
                                 and simple[-1].method in ("source-code", "control")):
            return simple
    best, choice = None, ()

    def search(path, price, secure, double, normal, work, changes, code):
        nonlocal best, choice
        # Если подтверждение опирается на одни пары, резервируем место
        # для контроля канала. Код, когда он доступен, проверяет всю строку.
        reserve = policy in GUARDED and secure == left and not code
        fits = calibration and price + calibration.price <= budget and len(path) < slots
        complete = secure == left and (not reserve or bool(fits))
        expense = calibration.price if reserve and fits else 0
        score = (complete, secure.bit_count(), double.bit_count(),
                 policy in GUARDED and bool(code), normal.bit_count(),
                 -work - 2*expense, -price-expense)
        if best is None or score > best:
            best = score
            choice = path + (calibration,) if reserve and fits else path
        if len(path) == slots or price == budget:
            return
        for item in pool:
            if price + item.price > budget or item in path:
                continue
            if policy == "one" and (item.method in used or any(q.method == item.method for q in path)):
                continue
            if policy == "change" and item.method != "change":
                continue
            mask = item.excludes & left
            c = changes | (mask if item.method == "change" else 0)
            s = code | (mask if item.method == "source-code" else 0)
            # Дополнительная цена платится только пока нет расхождения.
            expense = item.price * (2 + (left ^ secure).bit_count() + (left ^ normal).bit_count())
            search(path + (item,), price + item.price, c | s, c & s if independent else 0,
                   normal | mask, work + expense, c, s)

    search((), 0, 0, 0, 0, 0, 0, 0)
    return choice


def inspect(inputs, claim, profiles, originals, graph, read, *, budget=7, policy="guarded"):
    """Решение касается только данной редакции и данного словаря.
    Отказ исполнителя расходует место. Чужая квитанция останавливает опыт.
    Даже PASS не заменяет штатные проверки перед записью."""
    if (type(budget) is not int or budget < 0 or policy not in ("free", "one", "change", *GUARDED)
            or not 1 <= len(inputs) <= 8 or len(set(inputs)) != len(inputs)
            or not 2 <= len(profiles) <= 32):
        raise ValueError("Неверные границы опыта")
    if (not originals or not all(isinstance(t, Trace) and t.direct is True
                                 and isinstance(t.scope, Scope) for t in originals)):
        return Result("DEFER", (), 0, None)
    if (type(claim) is not tuple or len(claim) != len(inputs)
            or any(type(x) not in (int, bool) for x in claim)
            or any(type(row) is not tuple or len(row) != len(inputs)
                   or any(type(a) is not type(b) for a, b in zip(row, claim)) for row in profiles)
            or claim not in profiles or len(set(profiles)) != len(profiles)):
        return Result("DEFER", (), 0, None)
    rows = tuple(r for r in profiles if r != claim)
    left = (1 << len(rows)) - 1
    pool = offers(inputs, claim, rows, originals, graph)
    roots = [lineage(graph, k) for k in ("change", "source-code")]
    independent = all(roots) and roots[0].isdisjoint(roots[1])
    # Ближайшая другая строка знакома до новых чтений. При равенстве
    # расстояний порядок входного словаря не должен решать исход.
    packet = min(rows, key=lambda row: (sum(a != b for a, b in zip(row, claim)), row))
    if policy == "zeros":
        packet = tuple(type(x)(0) for x in claim)
    calibration = control(originals, graph, packet)
    steps, spent, attempted = [], 0, set()
    verified = False
    while pool and left and len(steps) < 3:
        path = choose(pool, left, budget-spent, 3-len(steps), policy, independent, tuple(steps), calibration)
        if not path:
            break
        for item in path:
            attempted.add(item)
            steps.append(item.method)
            spent += item.price
            r = read(item.trace)
            if r is None:
                # После явной недоступности заново распределяем остаток.
                pool = tuple(x for x in pool if x not in attempted and x.method != item.method)
                break
            if (not isinstance(r, Receipt) or r.trace != item.trace
                    or type(r.value) is not type(item.expected)
                    or (type(r.value) is tuple and (len(r.value) != len(claim)
                        or any(type(a) is not type(b) for a, b in zip(r.value, claim))))):
                return Result("DEFER", tuple(steps), spent, left.bit_count())
            if tagged(r.value) != tagged(item.expected):
                status = "DEFER" if item.method == "control" else "VETO"
                return Result(status, tuple(steps), spent, left.bit_count())
            verified |= item.method in ("control", "source-code")
            if item.method not in ("probe", "control"):
                left &= ~item.excludes
        else:
            break
    ok = not left and (policy not in GUARDED or verified)
    return Result("PASS" if ok else "DEFER", tuple(steps), spent, left.bit_count())
