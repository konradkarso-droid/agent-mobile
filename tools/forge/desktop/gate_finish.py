"""D02. Сколько равновероятных сочетаний удастся определить до срока.

Один вопрос занимает один условный такт и списывает свою цену. Ответы разных
проектов независимы в этой модели. Вероятность относится только к версиям
таблицы. Готовность программы проверяется отдельно.
"""
from dataclasses import dataclass
from fractions import Fraction
from functools import lru_cache
from math import prod

from gate_unlock import Check, Planner


BOARDS = ("open", "distinguish", "depend")


@dataclass(frozen=True)
class Forecast:
    wins: int
    cases: int
    check: Check | None = None

    @property
    def chance(self):
        return Fraction(self.wins, self.cases)


def nominations(fit):
    """Три доски независимо предлагают первый ход. Позиция в исходном
    списке снимает ничью. У досок нет сведений о предстоящем ответе."""
    return (max(fit, key=lambda x: (x.gain / x.cost, x.split / x.cost)),
            max(fit, key=lambda x: x.split / x.cost),
            max(fit, key=lambda x: x.impact))


def offers(group, mode):
    """Третья позиция может защищать срок. Худший возможный ответ
    сравниваем по числу оставшихся версий внутри одного проекта."""
    a, b, c = nominations(group)
    initial = tuple(dict.fromkeys((a, b, c)))
    if mode == "teams" or (mode == "dissent" and len(initial) == 3):
        return initial
    urgency = min(group, key=lambda x: (max(len(g) for _, g, _ in x.branches), x.cost))
    # При совпадении предложений остаётся место для особого мнения.
    # Четвёртый участник не вытесняет три разных исходных хода.
    return tuple(dict.fromkeys((*initial, urgency) if mode == "dissent" else (a, b, urgency)))


def majority(fit):
    offers = nominations(fit)
    return max(offers, key=offers.count)


def natural(n):
    return type(n) is int and n >= 0


class Finish(Planner):
    """Один снимок. В совете даже единственный отличающийся ход рассматривается
    наравне с прочими. Полный поиск служит верхней границей для этой таблицы.
    При исчерпании лимита нельзя выдавать частичную оценку за вероятность."""
    def __init__(self, jobs, mode="finish", *, limit=40000):
        super().__init__(jobs)
        if not natural(limit):
            raise ValueError("Неверный предел состояний")
        if mode not in ("finish", "council", "teams", "clock", "dissent"):
            raise ValueError("Неизвестный состав предложений")
        self.mode = mode
        self.limit = limit
        self.solve = lru_cache(maxsize=40000)(self._solve)

    def forecast(self, state, budget, ticks):
        if not natural(budget) or not natural(ticks):
            raise ValueError("Неверный срок или бюджет")
        if sum(len(job.inputs) for job in self.jobs) > 15:
            raise OverflowError("Слишком много входов")
        # Дешевле одной единицы проверок нет. Лишние такты эквивалентны.
        return self._next(state, budget, ticks)

    def _next(self, state, budget, ticks):
        # Определённый проект больше не даёт ходов и оставляет один исход.
        # Его номер версии нужен только при приёмке. Сворачиваем в ключе
        # расчёта, но не в состоянии исполнителя и не в квитанциях.
        key = tuple((0,) if len(group) == 1 else group for group in state)
        return self.solve(key, budget, min(ticks, budget))

    def _solve(self, state, budget, ticks):
        if self.solve.cache_info().misses > self.limit:
            raise OverflowError("Исчерпан стендовый лимит состояний")
        cases = prod(map(len, state))
        if cases == 1:
            return Forecast(1, 1)
        if not ticks:
            return Forecast(0, cases)
        # Каждой неизвестной задаче нужен хотя бы один собственный ответ.
        # При невозможности завершить всё вернёмся к малому циклу.
        pending = [self.options(j, left) for j, left in enumerate(state) if len(left) > 1]
        if (len(pending) > ticks or not all(pending)
                or sum(min(x.cost for x in group) for group in pending) > budget):
            return Forecast(0, cases)
        fit = tuple(x for group in pending for x in group if x.cost <= budget)
        if self.mode == "council":
            fit = tuple(dict.fromkeys(nominations(fit)))
        elif self.mode in ("teams", "clock", "dissent"):
            # Право предложения есть у каждого проекта, даже если его ходы
            # не попали бы в общую тройку. Чужих ответов доски не видят.
            fit = tuple(x for group in pending
                        for x in offers([c for c in group if c.cost <= budget], self.mode))
        ranked = sorted(fit, key=lambda x: (x.gain / x.cost, x.split / x.cost), reverse=True)
        best = Forecast(0, cases)
        for check in ranked:
            j = check.job
            # Ветви делят множество совместимых сочетаний без пересечений.
            # Не складываем затраты взаимоисключающих ответов.
            wins = 0
            for _, group, _ in check.branches:
                after = state[:j] + (group,) + state[j+1:]
                left = budget - check.cost
                wins += self._next(after, left, ticks - 1).wins
            if wins > best.wins:
                best = Forecast(wins, cases, check)
                if wins == cases:
                    break
        return best


class Session:
    """Общая граница по времени для всех способов. Новый экземпляр на прогон.
    Старые способы соблюдают срок, но не заглядывают в оставшиеся такты.
    Чтение и проверка квитанций остаются в gate_unlock.play.
    """
    def __init__(self, planner, ticks):
        if not natural(ticks):
            raise ValueError("Неверный срок")
        self.planner = planner
        self.jobs, self.start = planner.jobs, planner.start
        self.left = ticks
        self.predictions = []

    def choose(self, state, policy, budget, waiting, order):
        if all(len(row) == 1 for row in state):
            return "unique", None
        if not self.left:
            return "deadline", None
        p = self.planner
        if policy in ("finish", "council", "teams", "clock", "dissent"):
            if not isinstance(p, Finish) or p.mode != policy:
                raise ValueError("Нужен соответствующий способ прогноза")
            try:
                forecast = p.forecast(state, budget, self.left)
            except OverflowError:
                return "limit", None
            self.predictions.append(forecast)
            check = forecast.check
            if check is None:
                # Нулевой шанс не отменяет частичной работы. При ничьей
                # досок используем то же исходное расположение, что в прогнозе.
                fit = tuple(x for x in p.available(state) if x.cost <= budget)
                if not fit:
                    return ("budget" if p.available(state) else "ambiguous"), None
                check = nominations(fit)[0]
        elif policy == "vote" or policy in BOARDS:
            fit = tuple(x for x in p.available(state) if x.cost <= budget)
            if not fit:
                return ("budget" if p.available(state) else "ambiguous"), None
            check = majority(fit) if policy == "vote" else nominations(fit)[BOARDS.index(policy)]
        else:
            status, check = p.choose(state, policy, budget, waiting, order)
            if check is None:
                return status, None
        self.left -= 1
        return "ask", check
