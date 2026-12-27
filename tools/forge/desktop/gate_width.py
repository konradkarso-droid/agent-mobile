"""D02. Ширина прогноза при двух ограничениях.

Оценка относится к независимым таблицам с равным весом строк. Время
каждой проверки известно заранее в условных тактах. Частный случай —
такта достаточно для любой проверки. Модель и приёмка не вызываются.
"""
from collections import Counter
from dataclasses import dataclass
from functools import lru_cache
from math import prod

from gate_finish import Finish, Forecast, natural, nominations, offers

MODES = ("single", "dissent", "adaptive", "full")


@dataclass(frozen=True)
class Decision(Forecast):
    available: int = 0
    explored: int = 0


class Width(Finish):
    """Фиксированные способы оставляют один или до трёх ходов на проект.
    Автовыбор ограничивает число разбираемых ходов по всей очереди.
    Кэш и цены действуют только для одного снимка.
    """
    def __init__(self, jobs, mode, durations=None, *, limit=40000):
        super().__init__(jobs, limit=limit)
        if mode not in MODES:
            raise ValueError("Неизвестный способ отбора")
        self.mode = mode
        self.times = (tuple((1,) * len(j.inputs) for j in self.jobs) if durations is None
                      else tuple(tuple(row) for row in durations))
        if (len(self.times) != len(self.jobs)
                or any(len(row) != len(job.inputs) for row, job in zip(self.times, self.jobs))
                or any(not natural(n) or not n for row in self.times for n in row)):
            raise ValueError("Каждому вопросу нужна положительная длительность")
        self.stats = Counter()
        self.proofs = lru_cache(maxsize=2048)(self._proofs)
        self.profiles = lru_cache(maxsize=2048)(self._profile)
        self.bound = lru_cache(maxsize=40000)(self._bound)

    def duration(self, item):
        return self.times[item.job][item.index]

    def _next(self, state, budget, ticks):
        key = tuple((0,) if len(group) == 1 else group for group in state)
        return self.solve(key, budget, ticks)

    def _proofs(self, j, group):
        """Для каждой версии ищем самый дешёвый путь к ней, как если бы
        нужные ответы были известны. Самый быстрый путь может быть другим.
        Это только нижние границы. Неотличимые строки не дают решения."""
        if len(group) == 1:
            return ((group[0], 0, 0),)
        best = {}
        for q in self.options(j, group):
            time = self.duration(q)
            for _, branch, _ in q.branches:
                for i, cost, ticks in self.proofs(j, branch):
                    c, t = cost + q.cost, ticks + time
                    if i in best:
                        a, b = best[i]
                        c, t = min(a, c), min(b, t)
                    best[i] = c, t
        return tuple((i, *pair) for i, pair in best.items())

    def _profile(self, j, group):
        return tuple(Counter((c, t) for _, c, t in self.proofs(j, group)).items())

    def _bound(self, state, budget, ticks):
        # Независимые нижние границы по цене и времени могут относиться
        # к разным путям. Это допускает лишние сочетания, но не теряет
        # выполнимые. Одинаковые требования группируем с учётом кратности.
        if not state:
            return 1
        g, rest = state[0], state[1:]
        if len(g) == 1:
            return self.bound(rest, budget, ticks)
        if not ticks or not budget:
            return 0
        j = len(self.jobs) - len(state)
        return sum(n * self.bound(rest, budget-c, ticks-t)
                   for (c, t), n in self.profiles(j, g) if c <= budget and t <= ticks)

    def _solve(self, state, budget, ticks):
        if self.solve.cache_info().misses > self.limit:
            raise OverflowError("Исчерпан стендовый лимит состояний")
        cases = prod(map(len, state))
        if cases == 1:
            return Decision(1, 1)
        if min(ticks, budget) < sum(len(g) > 1 for g in state):
            return Decision(0, cases)
        pending = []
        for j, g in enumerate(state):
            if len(g) == 1:
                continue
            group = tuple(q for q in self.options(j, g)
                          if q.cost <= budget and self.duration(q) <= ticks)
            if not group:
                return Decision(0, cases)
            pending.append(group)
        if (sum(min(q.cost for q in group) for group in pending) > budget or
                sum(min(self.duration(q) for q in group) for group in pending) > ticks):
            return Decision(0, cases)
        available = sum(map(len, pending))
        if self.mode == "single":
            pending = [(nominations(group)[0],) for group in pending]
        elif self.mode == "dissent":
            pending = [offers(group, "dissent") for group in pending]
        ordered = sorted((q for group in pending for q in group),
                         key=lambda q: (q.gain/q.cost, q.split/q.cost), reverse=True)
        adaptive = self.mode == "adaptive"
        ceiling = self.bound(state, budget, ticks) if adaptive else cases
        wins, chosen, count = 0, None, 0
        for q in ordered:
            if wins == ceiling:
                break
            b, t = budget-q.cost, ticks-self.duration(q)
            j = q.job
            children = []
            for _, g, _ in q.branches:
                after = state[:j] + ((g if len(g) > 1 else (0,)),) + state[j+1:]
                children.append(after)
            if adaptive and sum(self.bound(a, b, t) for a in children) <= wins:
                continue
            # При равенстве сохраняем первый ход, как и в полном поиске.
            count += 1
            value = sum(self.solve(a, b, t).wins for a in children)
            if value > wins:
                wins, chosen = value, q
        self.stats.update(available=available, explored=count)
        return Decision(wins, cases, chosen, available, count)


class Window:
    """Один прогон. Не читаем ответы при выборе. Расход времени одинаков
    для всех способов, в том числе при переходе к частичному результату."""
    def __init__(self, planner, ticks):
        if not natural(ticks):
            raise ValueError("Неверный срок")
        self.plan = planner
        self.start, self.jobs = planner.start, planner.jobs
        self.left = ticks
        self.decisions = []

    def choose(self, state, policy, budget, waiting, order):
        if policy != self.plan.mode:
            raise ValueError("Планировщик другого опыта")
        if all(len(row) == 1 for row in state):
            return "unique", None
        if not self.left:
            return "deadline", None
        try:
            d = self.plan.forecast(state, budget, self.left)
        except OverflowError:
            return "limit", None
        self.decisions.append(d)
        q = d.check
        if q is None:
            available = self.plan.available(state)
            if not available:
                return "ambiguous", None
            paid = [x for x in available if x.cost <= budget]
            if not paid:
                return "budget", None
            fit = [x for x in paid if self.plan.duration(x) <= self.left]
            if not fit:
                return "deadline", None
            q = nominations(fit)[0]
        self.left -= self.plan.duration(q)
        return "ask", q
