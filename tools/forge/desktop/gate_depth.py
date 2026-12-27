"""D02. Выбор глубины до чтения ответа. План внутри проекта учитывает
последующие развилки. Между проектами заранее распределяется только бюджет.
После реального ответа распределение строится заново. Полный поиск со сменой
проекта внутри каждой воображаемой ветви остаётся отдельным эталоном.
"""
from collections import defaultdict
from dataclasses import dataclass
from fractions import Fraction

from gate_unlock import Planner
from level_choice import best_cost


@dataclass(frozen=True)
class Option:
    cost: int
    gain: Fraction
    depth: int
    first: tuple


EMPTY = Option(0, Fraction(), 0, ())


def frontier(options):
    """Равные по выигрышу более дорогие планы не нужны. При полном
    равенстве сохраняем альтернативы начала для учёта ожидания и очереди."""
    best = {}
    for plan in options:
        other = best.get(plan.cost)
        if other is None or plan.gain > other.gain:
            best[plan.cost] = plan
        elif plan.gain == other.gain:
            starts = tuple(dict.fromkeys(other.first + plan.first))
            best[plan.cost] = Option(plan.cost, plan.gain, max(other.depth, plan.depth), starts)
    result = [EMPTY]
    for cost in sorted(best):
        if best[cost].gain > result[-1].gain:
            result.append(best[cost])
    return tuple(result)


class TooWide(Exception):
    pass


class Adaptive(Planner):
    """Ограничения стенда объявлены отдельно от расходов на чтение.
    При исчерпании лимита остаётся готовый местный план, если он уже
    построен. В остальных случаях остаётся одношаговый выбор."""
    def __init__(self, jobs, *, limit=256):
        super().__init__(jobs)
        if type(limit) is not int or limit < 0:
            raise ValueError("Нужен неотрицательный предел состояний")
        self.limit = limit
        self.memo = {}
        self.expanded = 0
        self.depth = 0
        self.reason = ""
        self.revisions = 0

    def local(self, j, left, budget):
        # Если больший остаток уже разобран, все его более дешёвые
        # варианты сохранены. Повторно обходить дерево не требуется.
        saved = self.memo.get((j, left))
        if saved and saved[0] >= budget:
            return tuple(x for x in saved[1] if x.cost <= budget)
        if self.expanded >= self.limit:
            raise TooWide
        self.expanded += 1
        table = self._local(j, left, budget)
        self.memo[j, left] = budget, table
        return table

    def _local(self, j, left, budget):
        job = self.jobs[j]
        pending = len(job.needs) - len(job.opened(left))
        fit = tuple(x for x in self.options(j, left) if x.cost <= budget)
        if not fit:
            return (EMPTY,)
        # Дешевле решения за одну проверку продолжение быть не может.
        bound = min((x.cost for x in fit if x.gain == pending), default=budget)
        options = []
        for check in fit:
            if check.cost > bound:
                continue
            start = ((check.index, 1),)
            options.append(Option(check.cost, check.gain, 1, start))
            spare = bound - check.cost
            if spare <= 0 or check.gain == pending:
                continue
            # Взаимоисключающие ответы могут использовать один и тот же
            # остаток. Складываются вероятности, но не цены этих ветвей.
            changes = defaultdict(list)
            for _, group, opened in check.branches:
                if len(group) == 1 or len(opened) == pending:
                    continue
                prev = Fraction()
                for step in self.local(j, group, spare)[1:]:
                    delta = (step.gain - prev) * len(group) / len(left)
                    changes[step.cost].append((group, delta, step.depth))
                    prev = step.gain
            gain, depths = check.gain, {}
            for cost in sorted(changes):
                for group, delta, depth in changes[cost]:
                    gain += delta
                    depths[group] = depth
                depth = 1 + max(depths.values())
                options.append(Option(check.cost + cost, gain, depth, ((check.index, depth),)))
        return frontier(options)

    def allocate(self, state, budget):
        total = (EMPTY,)
        for j, left in enumerate(state):
            if len(left) == 1:
                continue
            local = self.local(j, left, budget)
            total = frontier(
                Option(a.cost + b.cost, a.gain + b.gain, max(a.depth, b.depth),
                       a.first + tuple((j, i, d) for i, d in b.first))
                for a in total for b in local if a.cost + b.cost <= budget)
        return total[-1]

    def redirect(self, state, budget, fit, plan, pick):
        """Переносим остаток один раз мысленно до чтения ответа. Если
        все ответы дают одинаковую кривую выигрыша, перенос ничего не даст.
        При равенстве сохраняем местное решение по правилу выбора масштаба."""
        self.revisions = 0
        costs = {None: -plan.gain}
        depths = {}
        for item in fit:
            j = item.job
            left = budget - item.cost
            if not any(x.job != j and x.cost <= left for x in fit):
                continue
            profiles = []
            depth = 1
            for _, group, opened in item.branches:
                options = self.local(j, group, left) if len(group) > 1 else (EMPTY,)
                profiles.append(tuple((p.cost, p.gain) for p in options))
                depth = max(depth, 1 + options[-1].depth)
            if len(set(profiles)) == 1:
                continue
            self.revisions += 1
            value = item.gain
            for _, group, _ in item.branches:
                after = state[:j] + (group,) + state[j+1:]
                value += self.allocate(after, left).gain * len(group) / len(state[j])
            costs[item] = -value
            depths[item] = depth
        winner = best_cost(costs, None)
        if winner is None:
            return pick
        self.reason = "redirect"
        self.depth = depths[winner]
        return winner

    def choose(self, state, policy, budget, waiting, order):
        if policy not in ("auto", "local"):
            return super().choose(state, policy, budget, waiting, order)
        status, initial = super().choose(state, "one", budget, waiting, order)
        self.expanded = self.revisions = 0
        self.depth, self.reason = 0, status
        if initial is None:
            return status, None
        self.depth = 1
        fit = [x for x in self.available(state) if x.cost <= budget]
        if len(fit) == 1:
            self.reason = "forced"
            return status, initial
        if sum(sorted(x.cost for x in fit)[:2]) > budget:
            # Остался единственный ход. Сравниваем абсолютный выигрыш.
            self.reason = "last"
            return status, max(fit, key=lambda x: (x.gain, x == initial, -order[x.job, x.index]))
        if any(len(job.inputs) > 15 for job in self.jobs):
            self.reason = "limit"
            return status, initial
        if len(self.memo) > self.limit:
            self.memo.clear()
        try:
            plan = self.allocate(state, budget)
        except TooWide:
            self.memo.clear()
            self.reason = "limit"
            return status, initial
        if not plan.first:
            self.reason = "no_gain"
            return status, initial
        # Внутри равноценных планов сохраняем действующий приоритет P06.
        starters = {}
        for j, i, d in plan.first:
            starters[j, i] = min(d, starters.get((j, i), d))
        choices = [x for x in fit if (x.job, x.index) in starters]
        pick = max(choices, key=lambda x: (x.gain / x.cost, x.split / x.cost, waiting[x.job],
                                           -order[x.job, x.index]))
        self.depth = starters[pick.job, pick.index]
        self.reason = "planned"
        if policy == "auto" and len(self.jobs) > 1:
            try:
                pick = self.redirect(state, budget, fit, plan, pick)
            except TooWide:
                self.memo.clear()
                self.reason = "local_limit"
        return status, pick
