"""D02. Прогноз по разным результатам одной проверки.

Однозначность касается только мест замены в переданной библиотеке версий.
Она открывает участок для дальнейшей работы и не разрешает выдачу программы.
Все сведения и кэш принадлежат одному снимку. При изменении условий нужен
новый расчёт от оставшихся прямых ответов.
"""
from collections import defaultdict
from dataclasses import dataclass
from fractions import Fraction
from functools import lru_cache

from code_gap_map import tagged, verify_routes
from source_check import Receipt, Scope, Trace
from repair_project import scalar


def requirements(graph, owners):
    """Каждая функция требует все места замены, достижимые из неё.
    Ромб учитывается один раз. Неизвестный вызов не считается листом."""
    if not owners or len(set(owners)) != len(owners) or not set(owners) <= graph.keys():
        raise ValueError("Нет однозначного владельца операции")
    parents = {fn: set() for fn in graph}
    needs = {fn: set() for fn in graph}
    for i, fn in enumerate(owners):
        needs[fn].add(i)
    for fn, targets in graph.items():
        for target in targets:
            if target not in graph:
                raise ValueError("Неизвестный вызов")
            parents[target].add(fn)
    left = {fn: len(targets) for fn, targets in graph.items()}
    leaves = [fn for fn, count in left.items() if not count]
    for child in leaves:
        for parent in parents[child]:
            needs[parent].update(needs[child])
            left[parent] -= 1
            if not left[parent]:
                leaves.append(parent)
    if len(leaves) != len(graph):
        raise ValueError("Цикл вызовов")
    return tuple((fn, frozenset(group)) for fn, group in sorted(needs.items()) if group)


@dataclass(frozen=True)
class Job:
    name: str
    revision: str
    owners: tuple
    needs: tuple
    inputs: tuple
    prices: tuple
    keys: tuple
    rows: tuple

    @classmethod
    def build(cls, name, revision, graph, owners, inputs, prices, forecasts):
        owners, inputs, prices = tuple(owners), tuple(inputs), tuple(prices)
        keys, rows = tuple(forecasts), tuple(tuple(row) for row in forecasts.values())
        if (not name.strip() or not revision.strip() or not keys or not inputs
                or len(set(inputs)) != len(inputs) or len(inputs) != len(prices)
                or any(type(c) is not int or c <= 0 for c in prices)
                or any(len(k) != len(owners) for k in keys)
                or any(len(r) != len(inputs) or not all(map(scalar, r)) for r in rows)):
            raise ValueError("Неполная карта проверок")
        needs = requirements(graph, owners)
        if any(fn not in graph for fn, _ in inputs):
            raise ValueError("Неизвестная точка входа")
        by_name = dict(needs)
        verify_routes(forecasts, [by_name.get(fn, ()) for fn, _ in inputs])
        return cls(name, revision, owners, needs, inputs, prices, keys, rows)

    def unknown(self, left):
        if not left:
            raise ValueError("Нет совместимых версий")
        return {i for i in range(len(self.owners)) if len({self.keys[k][i] for k in left}) > 1}

    def opened(self, left):
        pending = self.unknown(left)
        return frozenset(fn for fn, need in self.needs if need.isdisjoint(pending))


@dataclass(frozen=True)
class Check:
    job: int
    index: int
    cost: int
    branches: tuple
    impact: int
    gain: Fraction
    split: Fraction


def choices(job, j, left):
    """При равном весе оставшихся версий считаем, какие функции перестанут
    ждать при каждом ответе. Группы с нулевым выигрышем тоже входят в среднее."""
    before = job.opened(left)
    active = job.unknown(left)
    for i, cost in enumerate(job.prices):
        groups = defaultdict(list)
        for k in left:
            groups[tagged(job.rows[k][i])].append(k)
        if len(groups) < 2:
            continue
        branches = tuple((answer, tuple(keys), job.opened(keys) - before)
                         for answer, keys in groups.items())
        n = len(left)
        gain = Fraction(sum(len(keys) * len(new) for _, keys, new in branches), n)
        split = Fraction(sum(len(keys) * (n - len(keys)) for _, keys, _ in branches), n*n)
        route = dict(job.needs)[job.inputs[i][0]] & active
        impact = sum(bool(need & route) for _, need in job.needs)
        yield Check(j, i, cost, branches, impact, gain, split)


def advance(state, check, value):
    """После настоящего ответа продолжаем только совместимую ветвь."""
    for answer, group, new in check.branches:
        if tagged(value) == answer:
            j = check.job
            return state[:j] + (group,) + state[j+1:], new
    return None, frozenset()


class Planner:
    """На входе лишь прогнозы. У каждой задачи своя таблица, поэтому
    совместный перебор всех сочетаний разных проектов не нужен."""
    def __init__(self, jobs):
        self.jobs = tuple(jobs)
        if not self.jobs or len({job.name for job in self.jobs}) != len(self.jobs):
            raise ValueError("Нужны разные задачи")
        self.start = tuple(tuple(range(len(job.keys))) for job in self.jobs)
        # Объявленные ограничения опыта. Поиск до конца предназначен для
        # маленьких карт. Нельзя молча выдать частичный перебор за полный.
        self.best = lru_cache(maxsize=40000)(self._best)
        self.pair = lru_cache(maxsize=2048)(self._pair)
        self.options = lru_cache(maxsize=256)(
            lambda j, left: tuple(choices(self.jobs[j], j, left)))

    def available(self, state):
        return tuple(item for j, left in enumerate(state) for item in self.options(j, left))

    def future(self, state, first, budget, *, single=False):
        """Пересчёт для каждого возможного ответа до чтения факта.
        В режиме single после него есть ещё ровно один шаг, если хватит цены."""
        total = first.gain
        j = first.job
        for _, group, _ in first.branches:
            after = state[:j] + (group,) + state[j+1:]
            left = budget - first.cost
            if single:
                best = max((x.gain for x in self.available(after) if x.cost <= left), default=Fraction())
            else:
                best = self.best(after, left)
            total += best * len(group) / len(state[j])
        return total

    def _pair(self, state, first, budget):
        return self.future(state, first, budget, single=True)

    def _best(self, state, budget):
        if self.best.cache_info().misses > 40000:
            raise OverflowError("Исчерпан стендовый лимит состояний")
        return max((self.future(state, item, budget)
                    for item in self.available(state) if item.cost <= budget), default=Fraction())

    def choose(self, state, policy, budget, waiting, order):
        if (type(budget) is not int or budget < 0 or len(waiting) != len(self.jobs)
                or any(type(w) is not int or w < 0 for w in waiting)
                or policy not in ("fifo", "impact", "split", "one", "two", "budget")):
            raise ValueError("Неверное условие планирования")
        available = self.available(state)
        if not available:
            return ("unique" if all(len(x) == 1 for x in state) else "ambiguous"), None
        fit = [item for item in available if item.cost <= budget]
        if not fit:
            return "budget", None

        def score(item):
            pos = -order[item.job, item.index]
            if policy == "fifo":
                return (pos,)
            age = waiting[item.job]
            if policy == "impact":
                # Прежняя эвристика. Один такт ожидания равен одной функции.
                return (item.impact + age, pos)
            if policy == "split":
                return (item.split / item.cost, age, pos)
            if policy == "budget":
                second = self.future(state, item, budget)
            else:
                second = self.pair(state, item, budget) if policy == "two" else 0
            return (second, item.gain / item.cost, item.split / item.cost, age, pos)

        if policy == "budget" and sum(len(job.inputs) for job in self.jobs) > 15:
            return "limit", None
        try:
            return "ask", max(fit, key=score)
        except OverflowError:
            return "limit", None


@dataclass(frozen=True)
class Step:
    check: Check
    value: object
    opened: frozenset
    waited: int


@dataclass(frozen=True)
class Run:
    status: str
    spent: int
    state: tuple
    steps: tuple


def play(planner, policy, budget, read, sequence=None):
    """Чтение принимает адрес проверки. Старая редакция, пересказ, отказ
    и неизвестное значение не могут открыть участок. Кэш прогнозов не хранит
    фактические ответы. Новый прогон всегда начинается с пустой истории."""
    if type(budget) is not int or budget < 0:
        raise ValueError("Неверный бюджет")
    jobs = planner.jobs
    addresses = [(j, i) for j, job in enumerate(jobs) for i in range(len(job.inputs))]
    sequence = addresses if sequence is None else tuple(sequence)
    order = {a: i for i, a in enumerate(sequence)}
    if set(order) != set(addresses) or len(order) != len(sequence):
        raise ValueError("Нужна полная перестановка проверок")
    state, steps, spent = planner.start, [], 0
    last = [0] * len(jobs)
    while True:
        waiting = tuple(spent - t for t in last)
        status, check = planner.choose(state, policy, budget - spent, waiting, order)
        if not check:
            return Run(status, spent, state, tuple(steps))
        j, i = check.job, check.index
        job = jobs[j]
        scope = Scope(job.name, job.revision, job.inputs[i])
        receipt = read(j, i, scope)
        spent += check.cost
        if (not isinstance(receipt, Receipt) or not isinstance(receipt.trace, Trace)
                or receipt.trace.scope != scope or receipt.trace.direct is not True
                or not all(isinstance(s, str) and s.strip() for s in (receipt.trace.source, receipt.trace.packet))
                or not scalar(receipt.value)):
            return Run("missing", spent, (), tuple(steps))
        state, new = advance(state, check, receipt.value)
        if state is None:
            return Run("conflict", spent, (), tuple(steps))
        steps.append(Step(check, receipt.value, new, waiting[j]))
        last[j] = spent
