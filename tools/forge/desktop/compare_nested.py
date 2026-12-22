"""Два связанных слияния. Сравнение на арифметических примерах без запуска исходников."""

from collections import Counter
import random

import compare_chains
import repair_project


class Prior(repair_project.RepairBoards):
    def nested_moves(self):
        return ()


def fixture(shared):
    # 0 и 1 входят в 2. Снаружи либо 2 и 3, либо две ветви от 2.
    edges = [[], [], [0, 1], [2], [2], [3, 4]] if shared else [[], [], [0, 1], [], [2, 3]]
    depths = [3, 3, 2, 1, 1, 0] if shared else [2, 2, 1, 1, 0]
    functions, _ = compare_chains.fixture(len(edges), True)
    for i, children in enumerate(edges):
        sites = functions[str(i)][1]["sites"]
        sites[1:] = [dict(kind="call", name=str(j)) for j in children]
    return functions, [dict(zip(functions, depths))]


def compare(count=10_000):
    rng = random.Random(423)
    total = Counter()
    for shared in (False, True):
        graph = fixture(shared)
        n = len(graph[0])
        for name, size in (("pair", 2), ("inner", 3), ("three", 3), ("partial", n-1), ("all", n)):
            results = Counter()
            for trial in range(count):
                target = {0, 1, 2} if name == "inner" else set(rng.sample(range(n), size))
                # Общая часть входит в итог два раза. Близкие значения в половине
                # задач создают ложные совпадения на единственном открытом входе.
                weights = [2 if shared and i < 3 else 1 for i in range(n)]
                factors = [w * rng.randint(1, 12 if trial % 2 else 9999) for w in weights]
                expected = sum(x if i in target else -x for i, x in enumerate(factors))
                controls = []
                for i, w in enumerate(weights):
                    xs = [0] * n
                    xs[i] = w
                    controls.append((xs, w if i in target else -w))
                old, new = [compare_chains.play(graph, factors, expected, controls, True, True, board)
                            for board in (Prior, repair_project.RepairBoards)]
                for prefix, (status, trials) in zip(("old", "new"), (old, new)):
                    results[prefix + "_" + status] += 1
                    results[prefix + "_trials"] += trials
                results["lost"] += old[0] == "verified" and new[0] != "verified"
            print("shared" if shared else "direct", name, dict(results), flush=True)
            total.update(results)
    print("total", dict(total))


if __name__ == "__main__":
    compare()
