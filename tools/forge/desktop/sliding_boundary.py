"""P06. Переходные области двух соседних разделов. Стенд с открытым
контрактом промежуточных результатов. Позиции известны только при оценке.
"""
from collections import Counter
from dataclasses import dataclass
import json
from random import Random

import section_review as review
import section_scale
import transition_window


@dataclass(frozen=True)
class Band:
    first: int
    last: int


@dataclass(frozen=True)
class Contract:
    # Позиция i — стык после i операций. Начало и конец стыками не считаем.
    size: int
    values: tuple

    def __post_init__(self):
        if (type(self.size) is not int or not 2 <= self.size <= 256
                or type(self.values) is not tuple or not 0 < len(self.values) < self.size
                or not all(type(v) is int for v in self.values)):
            raise ValueError("Нужна непустая упорядоченная последовательность итогов")

    def fit(self, seen):
        """Крайние размещения по всем прочитанным результатам. Непрочитанные
        позиции могут подойти. Повтор значения требует следующей позиции."""
        if any(type(i) is not int or not 0 < i < self.size or type(x) is not int
               for i, x in seen.items()):
            raise ValueError("Нет такого результата в этой цепочке")

        def locate(positions, values):
            result = []
            for value in values:
                for pos in positions:
                    if pos not in seen or seen[pos] == value:
                        result.append(pos)
                        break
                else:
                    raise ValueError("Результаты несовместимы с порядком передачи")
            return result

        left = locate(iter(range(1, self.size)), self.values)
        right = locate(iter(range(self.size - 1, 0, -1)), reversed(self.values))
        return tuple(Band(lo, hi) for lo, hi in zip(left, reversed(right)))


class Journal:
    """Один владелец сверки. Готовность записи и чтение её значения разделены.
    Обе стороны пользуются одним результатом. Отзыв убирает его с обеих."""
    def __init__(self, contract):
        self.contract = contract
        self.seen = {}
        self.bands = contract.fit({})
        self.reads = 0
        self.conflicts = set()

    def accept(self, pos, value):
        if type(pos) is not int or not 0 < pos < self.contract.size or type(value) is not int:
            raise ValueError("Нет такого результата в этой цепочке")
        if pos in self.seen:
            if self.seen[pos] != value:
                self.conflicts.add(pos)
                self.bands = None
                raise ValueError("Сначала нужен отзыв прежней записи")
            return
        self.seen[pos] = value
        self.reads += 1
        self.bands = None
        if not self.conflicts:
            self.bands = self.contract.fit(self.seen)

    def withdraw(self, pos):
        if type(pos) is not int or pos not in self.seen:
            raise ValueError("Нет записи для отзыва")
        self.conflicts.discard(pos)
        del self.seen[pos]
        self.bands = None
        if not self.conflicts:
            self.bands = self.contract.fit(self.seen)

    def sections(self, operation):
        """Все возможные разделы для операции (нумерация с единицы).
        Их общая обязанность — сверка, без права на повтор операции."""
        if type(operation) is not int or not 1 <= operation <= self.contract.size:
            raise ValueError("Нет такой операции")
        if self.bands is None:
            return range(0)
        low = 1 + sum(b.last < operation for b in self.bands)
        high = 1 + sum(b.first < operation for b in self.bands)
        return range(low, high + 1)

    def candidate_groups(self):
        """После полного чтения оставляем только позиции, подходящие
        хотя бы одному стыку вместе со всем префиксом и суффиксом."""
        if self.bands is None or len(self.seen) != self.contract.size - 1:
            raise ValueError("Нужен полный согласованный журнал")
        return tuple(tuple(p for p in range(b.first, b.last + 1) if self.seen[p] == value)
                     for b, value in zip(self.bands, self.contract.values))

    def candidates(self):
        return tuple(sorted({p for group in self.candidate_groups() for p in group}))

    def proposals(self, midpoint=False):
        if self.bands is None:
            return {}
        result = {}
        for i, band in enumerate(self.bands):
            if band.first == band.last and band.first in self.seen:
                result[i] = band.first
            elif midpoint:
                # Сравнение с принудительной точкой. Берём ближайшее
                # допустимое место, при равенстве — более раннее.
                target = self.contract.values[i]
                first = max(band.first, result.get(i - 1, 0) + 1)
                result[i] = min((pos for pos in range(first, band.last + 1)
                                 if self.seen.get(pos, target) == target),
                                key=lambda pos: abs(2 * pos - band.first - band.last))
        return result


def windows(size, seen, width, policy, ready):
    """Два края общей ленты. В режиме блоков край передвигается только
    после закрытия всего блока. В ready пропуски остаются в Contract.fit."""
    if policy == "queue":
        return list(ready), []
    if policy == "ready":
        visible = sorted(ready)
        return visible[:width], visible[-width:][::-1]
    pending = [i for i in range(1, size) if i not in seen]
    if not pending:
        return [], []
    left, right = pending[:width], pending[-width:][::-1]
    if policy == "slide":
        return left, right
    if policy == "blocks":
        left_end = ((pending[0] - 1) // width + 1) * width
        right_end = size - ((size - 1 - pending[-1]) // width + 1) * width
        return [i for i in left if i <= left_end], [i for i in right if i >= right_end]
    if policy == "fixed":
        return [i for i in left if i <= width], [i for i in right if i >= size - width]
    raise ValueError("Неизвестный порядок")


@dataclass(frozen=True)
class Run:
    early: dict
    forced: dict
    final: dict
    reads: int
    late: int
    shared: int
    waiting: int
    checked: tuple
    uncertainty: int


def run(contract, order, read, policy, width=4, *, backlog=False):
    """Один результат готов за такт или все готовы в начале. За такт
    можно прочитать один результат. После последнего такта дочитываем остаток."""
    n = contract.size
    if sorted(order) != list(range(1, n)) or any(type(i) is not int for i in order):
        raise ValueError("Нужны все позиции в порядке готовности")
    if type(width) is not int or width < 1:
        raise ValueError("Нужна положительная ширина")
    log = Journal(contract)
    ready = {pos: i for i, pos in enumerate(order)} if backlog else {}
    shared = peak = uncertainty = 0
    for tick, pos in enumerate(order):
        if not backlog:
            ready[pos] = tick
        a, b = windows(n, log.seen, width, policy, ready)
        eligible = ready.keys() & (set(a) | set(b))
        if eligible:
            # При выборе между краями сначала проверяем неясную границу.
            # При равенстве — более старую запись. Значение ещё закрыто.
            if policy == "queue":
                pick = min(eligible, key=ready.get)
            else:
                edges = {pos for band in log.bands for pos in (band.first, band.last)}
                pick = min(eligible, key=lambda i: (i not in edges, ready[i]))
            shared += int(pick in a and pick in b)
            log.accept(pick, read(pick))
            del ready[pick]
        peak = max(peak, len(ready))
        # Сколько позиций ещё нельзя однозначно отнести к одной из сторон.
        uncertainty += sum(band.last - band.first for band in log.bands)
    checked = tuple(log.seen)
    early = log.proposals()
    forced = log.proposals(midpoint=True)
    for pos in ready:
        log.accept(pos, read(pos))
    return Run(early, forced, log.proposals(), log.reads, len(ready), shared, peak, checked, uncertainty)


def compare(report, values, truth, order, original, focus, *, backlog=False):
    # Из отдельной открытой спецификации известны значения передач по
    # порядку. Создаём её до сравнения. Проверяющий не получает их позиции.
    targets = sorted(truth)
    contract = Contract(len(values) - 1, tuple(values[i] for i in targets))
    runs = {policy: run(contract, order, values.__getitem__, policy, backlog=backlog)
            for policy in ("fixed", "blocks", "slide", "ready", "queue")}
    common = min(len(runs[key].checked) for key in ("blocks", "slide", "ready", "queue"))
    report.setdefault("tasks", Counter()).update(cases=1, boundaries=len(truth),
                                               focus=len(focus), matched_reads=common)
    for name, result in runs.items():
        stats = report.setdefault(name, Counter())
        if result.final != runs["queue"].final or result.reads != contract.size - 1:
            raise RuntimeError("Разные ответы или повтор чтения")
        if any(targets[i] != pos for i, pos in result.early.items()):
            raise RuntimeError("Уникальная позиция не совпала с разметкой")
        hits = set(result.early.values())
        final = set(result.final.values())
        stats.update(early=len(hits), focus=len(hits & focus),
                     recovered=len(hits - original), final=len(final),
                     final_focus=len(final & focus), final_recovered=len(final - original),
                     wrong_point=sum(targets[i] != pos for i, pos in result.forced.items()),
                     late=result.late, shared=result.shared, reads=result.reads, uncertainty=result.uncertainty)
        stats["peak"] = max(stats["peak"], result.waiting)
        if name != "fixed":
            # Пересчёт по уже прочитанным значениям на одинаковом объёме.
            prefix = {pos: values[pos] for pos in result.checked[:common]}
            equal = contract.fit(prefix)
            stats["matched"] += sum(b.first == b.last and b.first in prefix for b in equal)
            stats["matched_width"] += sum(b.last - b.first for b in equal)


def refine(log, expected, read, *, full=False):
    """Второй пример для того же порядка операций и тех же стыков.
    Первая величина лежит в 0..31, поэтому пара кодируется без потерь."""
    def pair(x, y):
        if type(y) is not int or not 0 <= x < 32:
            raise ValueError("Недопустимая пара результатов")
        return x + 32 * y

    if len(expected) != len(log.contract.values):
        raise ValueError("Другой состав передач")
    positions = log.candidates()
    if full:
        positions = tuple(range(1, log.contract.size))
    contract = Contract(len(positions) + 1, tuple(map(pair, log.contract.values, expected)))
    second = Journal(contract)
    for i, pos in enumerate(positions, 1):
        second.accept(i, pair(log.seen[pos], read(pos)))
    return {i: positions[pos - 1] for i, pos in second.proposals().items()}, second.reads


def another(report, values, truth, original, focus, rng):
    # Второй открытый пример. Те же знаки операций, другие величины.
    # Остаток во втором расчёте может быть отрицательным.
    other = [0]
    for x, y in zip(values, values[1:]):
        other.append(other[-1] + (1 if y > x else -1) * rng.randint(1, 9))
    targets = sorted(truth)
    log = Journal(Contract(len(values) - 1, tuple(values[i] for i in targets)))
    for i in range(1, log.contract.size):
        log.accept(i, values[i])
    expected = tuple(other[i] for i in targets)
    chosen, cost = refine(log, expected, other.__getitem__)
    complete, all_cost = refine(log, expected, other.__getitem__, full=True)
    copy, _ = refine(log, log.contract.values, values.__getitem__)
    if chosen != complete or copy != log.proposals() or any(targets[i] != p for i, p in chosen.items()):
        raise RuntimeError("Разошлись полная и сокращённая проверки")
    hits = set(chosen.values())
    report.update(right=len(hits), focus=len(hits & focus), recovered=len(hits - original),
                  extra=cost, full_extra=all_cost, copy=len(copy))

    # Портим по одному итогу второго примера на единицу. Перебираем
    # все места порчи. Решение проверяем только после завершения сверки.
    for i in range(len(expected)):
        bad = list(expected)
        bad[i] += 1
        try:
            proposal, _ = refine(log, bad, other.__getitem__)
        except ValueError:
            report["rejected"] += 1
            continue
        wrong = sum(targets[j] != pos for j, pos in proposal.items())
        report["compatible"] += 1
        report["false_runs"] += int(wrong > 0)
        report["false_positions"] += wrong


def study(seed, count, rules, *, previous=False):
    rng = Random(seed + 711)
    other = Random(seed + 1481)
    report = {}
    for whole, _, _, truth in review.examples("irregular", seed, count, True):
        size = len(whole[0].links)
        _, values, _ = transition_window.example(rng, size)
        order = list(range(1, size))
        shuffled = order.copy()
        rng.shuffle(shuffled)
        original, _ = section_scale.run(whole, (section_scale.DEFAULT,) * size, rules)
        # Трудные позиции используются исключительно при подсчёте.
        focus = section_scale.breakdown(whole, rules, truth)[2] if previous else set()
        another(report.setdefault("second", Counter()), values, truth, original, focus, other)
        for label, sequence, trace in (("shuffle", shuffled, values), ("ordered", order, values),
                                       ("repeat", shuffled, [x % 4 for x in values])):
            compare(report.setdefault(label, {}), trace, truth, sequence, original, focus)
        compare(report.setdefault("backlog", {}), values, truth, shuffled, original, focus, backlog=True)
    return report


def experiment():
    calibration = review.examples("irregular", 9041 + 20000, 256, True)
    rules = review.train(((row[i], row[i + 1]) for row in calibration for i in (0, 2)),
                         review.STRICT_COST, symmetric=True)
    return dict(previous=study(9041 + 60000, 128, rules, previous=True),
                fresh=study(9041 + 110000, 128, rules))


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
