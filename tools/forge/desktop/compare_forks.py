"""Две ветви с общей функцией и слиянием. Только заданная арифметика, без исполнения исходников."""

from collections import Counter
import random

import compare_chains
import repair_project


class Linear(repair_project.RepairBoards):
    """Тот же бюджет и прогноз, без передачи хода между ветвями."""

    def index_forks(self, functions):
        pass


def fork():
    # 0 — общий источник, 1 и 2 — ветви, 3 — их слияние.
    functions, _ = compare_chains.fixture(4, True)
    functions["2"][1]["sites"][1]["name"] = "0"
    functions["3"][1]["sites"].append(dict(kind="call", name="1"))
    return functions, [dict(zip("0123", (2, 1, 1, 0)))]


def compare(count=20_000):
    rng = random.Random(422)
    graph = fork()
    total = Counter()
    # Последняя группа специально оставляет одну из двух ветвей исправной.
    for name, target in (("pair", {1, 2}), ("join", {1, 2, 3}), ("base", {0, 1, 2}),
                         ("all", {0, 1, 2, 3}), ("one-side", {0, 1, 3})):
        results = Counter()
        controls = []
        for i in range(4):
            xs = [0] * 4
            xs[i] = 2 if i == 0 else 1
            controls.append((xs, xs[i] if i in target else -xs[i]))
        for trial in range(count):
            # В половине задач близкие числа чаще дают случайное совпадение.
            a, b, c, d = (rng.randint(1, 12 if trial % 2 else 9999) for _ in range(4))
            # Обе ветви используют общий результат, и он входит в сумму дважды.
            factors = [2 * a, b, c, d]
            base = a if 0 in target else -a
            left = base + (b if 1 in target else -b)
            right = base + (c if 2 in target else -c)
            expected = left + right + (d if 3 in target else -d)
            old, new = [compare_chains.play(graph, factors, expected, controls, True, True, board)
                        for board in (Linear, repair_project.RepairBoards)]
            for prefix, (status, trials) in zip(("old", "new"), (old, new)):
                results[prefix + "_" + status] += 1
                results[prefix + "_trials"] += trials
            results["lost"] += old[0] == "verified" and new[0] != "verified"
        print(name, dict(results), flush=True)
        total.update(results)
    print("total", dict(total))


if __name__ == "__main__":
    compare()
