"""P06. Ожидаемые квитанции независимых проб. Только чтение журнала стенда.

До передачи задания фиксируем пробу, её редакцию и окно наблюдения.
Открытое окно, потерянный журнал и подтверждённый пропуск различаются.
Ни один из этих случаев не разрешает повторный запуск или выдачу правки.
"""
from collections import Counter
from dataclasses import dataclass
from itertools import product
import json
from pathlib import Path
import tempfile

import level_choice
from missing_probe import next_probe
import probe_levels as lab
from queue_mirror import Job, compare
from queue_observation import Window


@dataclass(frozen=True)
class Plan:
    status: str
    next_index: int | None
    pending: tuple
    gaps: tuple


@dataclass(frozen=True)
class Estimate:
    examples: int
    extra_cost: int
    delay_cost: int
    policy: str = "forecast"

    @property
    def wait(self):
        # При равенстве сохраняем прежний порядок.
        return self.policy == "wait" or (self.policy == "forecast" and self.extra_cost > self.delay_cost)


@dataclass(frozen=True)
class Fork:
    pending: int
    parallel: int
    after_match: int
    after_difference: str
    estimate: Estimate | None


def continuation(selector, form, required, observed, first):
    """Два условных исхода одной ещё не завершённой пробы."""
    if first in observed:
        raise ValueError("Ответ уже известен")

    def assume(different):
        return next_probe(selector, form, required, {**observed, first: different}, set())

    follow, after_match = assume(False)
    stop, after_difference = assume(True)
    if follow != "probe" or stop != "different" or after_difference is not None:
        raise RuntimeError("Нарушена развилка одной пробы")
    return after_match, stop


class ExpectedReceipts:
    """Один набор входов одной редакции. Каждый номер получает своё окно.
    В стендовом протоколе 0 значит совпадение, 1 означает расхождение."""

    def __init__(self, job, selector, form, required):
        if not all(type(k) is str and k.strip() for k in (job.project, job.task, job.revision)):
            raise ValueError("Нет адреса заказа")
        self.job = job
        self.selector = selector
        self.form = form
        self.required = tuple(required)
        self.windows = {}
        next_probe(selector, form, self.required, {}, set())

    def address(self, index):
        if type(index) is not int or index not in self.required:
            raise ValueError("Проба вне плана")
        return Job(self.job.project, f"{self.job.task}/probe/{index}", self.job.revision)

    def expect(self, index, window, *, price=None):
        """Резервируем до входа обработчика. Повторное чтение только через plan."""
        if window.job != self.address(index) or self.plan(price=price).next_index != index:
            raise ValueError("Чужая проба или изменившийся план")
        snapshot = window.snapshot()
        if not snapshot.complete or snapshot.closed or snapshot.receipts:
            raise ValueError("Нужно новое окно без запусков")
        self.windows[index] = window

    def plan(self, *, conserve=False, price=None):
        if price is not None and conserve:
            raise ValueError("Нужно одно правило ожидания")
        return self._review(conserve, price)[0]

    def quote(self, price):
        """Решение и его основания по одному чтению текущих окон."""
        return self._review(False, price)

    def _review(self, conserve, price):
        fork = None
        observed, pending, gaps = {}, [], []
        for index, window in self.windows.items():
            snapshot = window.snapshot()
            state = compare(snapshot, expected=0, usual="compare", allowed=frozenset({"compare"})).status
            if state == "pending":
                pending.append(index)
            elif state in ("match", "wrong_result") and all(r.result in (0, 1) for r in snapshot.receipts):
                observed[index] = state == "wrong_result"
            else:
                gaps.append((index, "invalid_result" if state == "wrong_result" else state))
        # Пропуск запуска требует проверки доставки, а не ремонта выражения.
        # При открытом окне можно предложить другую независимую пробу.
        status, index = next_probe(self.selector, self.form, self.required, observed, set(self.windows) - observed.keys())
        if gaps:
            status, index = "inspect_delivery", None
        elif status == "incomplete" and pending:
            status = "wait"
        elif price is not None and len(pending) == 1 and status == "probe":
            history = [row for row in self.selector.evidence(self.form)
                       if all(row[i] == value for i, value in observed.items())]
            # Вопрос «что проверим после совпадения» отличается от
            # «что проверим сейчас». Оба прогноза остаются вне журнала.
            first, = pending
            after_match, stop = continuation(self.selector, self.form, self.required, observed, first)
            estimate = price.estimate(history, first, index)
            fork = Fork(first, index, after_match, stop, estimate)
            if estimate and estimate.wait:
                status, index = "wait", None
        elif conserve and pending and status == "probe":
            # Объявленное правило экономии. Если во всех сопоставимых
            # случаях одна из начатых проб уже находила разницу, ждём её
            # итог. Этот прогноз никогда не заменяет квитанцию.
            history = [row for row in self.selector.evidence(self.form)
                       if all(row[i] == value for i, value in observed.items())]
            if history and all(any(row[i] for i in pending) for row in history):
                status, index = "wait", None
        return Plan(status, index, tuple(pending), tuple(gaps)), fork


def experiment():
    """Перебираем исход первой доставки. Внешние задания не отправляются."""
    forms = list(product(lab.OPS, lab.OPS, ("L", "R"), lab.ROLES))
    known = [form for form in forms if form[-1] in level_choice.KNOWN]
    selector = level_choice.Selector(lab.evaluate(known, lab.TRAIN), lab.evaluate(known, level_choice.CALIBRATION))
    answers = lab.evaluate([form for form in forms if form not in known], level_choice.FRESH)
    stats = Counter(early_difference=0, avoidable_second=0, only_late=0)
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        for (form, scale), results in answers.items():
            for kind in ("late", "missing", "unreadable", "unfinished", "duplicate"):
                stats["runs"] += 1
                job = Job("example", str(stats["runs"]), str(scale))
                loop = ExpectedReceipts(job, selector, form, range(4))

                def reserve():
                    i = loop.plan().next_index
                    window = Window.create(root / f"{job.task}-{i}.db", loop.address(i))
                    loop.expect(i, window)
                    return i, window

                first, delayed = reserve()
                if kind not in ("missing", "unreadable"):
                    execution = delayed.enter("first", "compare")
                # Решение об ожидании записано до чтения обеих проб.
                wait = loop.plan(conserve=True).status == "wait"
                second, other = reserve()
                if second == first:
                    raise RuntimeError("Повтор запланированной пробы")
                other.finish(other.enter("other", "compare"), int(results[second]))
                other.close()
                if first not in loop.plan().pending:
                    raise RuntimeError("Открытая проба потеряна")
                if kind == "unreadable":
                    delayed.path.unlink()
                else:
                    if kind == "late":
                        delayed.finish(execution, int(results[first]))
                    if kind == "duplicate":
                        delayed.enter("again", "compare")
                    delayed.close()
                plan = loop.plan()
                if kind == "late":
                    # Сравнение с ожиданием. При расхождении на первой
                    # позиции последовательный план не начал бы вторую.
                    stats["early_difference"] += int(results[second])
                    stats["avoidable_second"] += int(results[first])
                    stats["only_late"] += int(results[first] and not results[second])
                    stats["would_wait"] += int(wait)
                    stats["saved_second"] += int(wait and results[first])
                    stats["lost_early"] += int(wait and results[second])
                    stats["waited_in_vain"] += int(wait and not results[first])
                    found = results[first] or results[second]
                    if plan.status != ("different" if found else "probe"):
                        raise RuntimeError("Запоздалый результат не учтён")
                    stats[plan.status] += 1
                    # Досматриваем разрешённые позиции, пока есть вопрос.
                    checked = {first, second}
                    while loop.plan().status == "probe":
                        index, window = reserve()
                        if index in checked or index not in loop.required:
                            raise RuntimeError("Повтор позиции")
                        checked.add(index)
                        window.finish(window.enter("new", "compare"), int(results[index]))
                        window.close()
                    plan = loop.plan()
                    if plan.status != ("different" if any(results[:4]) else "all_checked"):
                        raise RuntimeError("Итог не совпал с полной сверкой")
                    stats["checked_after_delay"] += int(plan.status == "all_checked")
                else:
                    expected = {"missing": "missed", "unreadable": "unknown"}.get(kind, kind)
                    if plan.gaps != ((first, expected),) or plan.next_index is not None:
                        raise RuntimeError("Пропуск стал ответом")
                    stats[expected] += 1
                if plan != loop.plan():
                    raise RuntimeError("Повторное чтение изменило план")
    return dict(stats)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
