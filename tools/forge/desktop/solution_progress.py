"""F33. Когда возврат к тому же проваленному требованию приносит решение.
Наблюдатель получает только открытые пробы. Контроль доступен для оценки
уже завершённого прогона и не влияет на порядок поиска."""
from collections import Counter
import json
from random import Random

import compare_chains as chains


class Progress:
    """Один фиксированный пример, одна редакция. Известная неудачная
    комбинация исключена только в рамках этого детерминированного перебора."""

    def __init__(self):
        self.seen = {}
        self.first_match = None
        self.failures = 0
        self.replays = 0
        self.values = set()

    def observe(self, edits, value, wrong):
        if edits in self.seen:
            if self.seen[edits] != (value, wrong):
                raise ValueError("Разные результаты одной комбинации")
            self.replays += 1
            return
        self.seen[edits] = value, wrong
        if self.first_match is not None:
            # Отмена отдельных правок после совпадения проверяет необходимость.
            # Возврат ошибки здесь ожидаем и не означает отката ремонта.
            return
        if wrong:
            self.failures += 1
            self.values.add(value)
        else:
            self.first_match = len(self.seen)


def trial(factors, target, additive):
    n = len(factors)
    expected = chains.value(factors, target, additive)
    controls = []
    for i in range(n):
        xs = [0 if additive else 1] * n
        xs[i] = 5
        controls.append((xs, chains.value(xs, target, additive)))
    progress = Progress()
    status, count = chains.play(chains.fixture(n, additive), factors, expected, controls, True,
                                additive, on_probe=progress.observe)
    if count != len(progress.seen):
        raise RuntimeError("Разошлось число уникальных проб")
    return status, progress


def experiment():
    rng = Random(107)
    report = {}
    for additive in (True, False):
        for size in range(2, 9):
            counts = Counter()
            for _ in range(100):
                factors = [rng.randint(2, 99 if additive else 3) for _ in range(size)]
                # Один и тот же открытый вход. Требуются либо две, либо все
                # замены. При двух местах берём задачу только один раз.
                targets = [set(range(size))]
                if size > 2:
                    targets.append(set(rng.sample(range(size), 2)))
                for target in targets:
                    status, progress = trial(factors, target, additive)
                    counts["tasks"] += 1
                    counts[status] += 1
                    counts["cached"] += progress.replays
                    if status != "verified":
                        continue
                    counts["same_wrong_value"] += int(progress.failures > len(progress.values))
                    # Считаем, где остановка на прежнем списке ошибок
                    # оборвала бы поиск ДО первого открытого совпадения.
                    for k in (2, 4, 8, 12):
                        counts[f"lost_{k}"] += int(progress.failures >= k)
                    counts["after_match"] += int(len(progress.seen) > progress.first_match)
            report[("add" if additive else "multiply") + str(size)] = counts
    return report


if __name__ == "__main__":
    groups = experiment()
    print(json.dumps({"groups": groups, "total": sum(groups.values(), Counter())}, indent=2))
