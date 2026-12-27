"""Перенос на формулы калькулятора, без подбора глубины по их ответам.
Кандидаты из program_build, графы вызовов и цены синтетические.
"""
from collections import Counter
from itertools import product
import json
from random import Random

from gate_depth import Adaptive
from gate_depth_study import POLICIES
from gate_unlock import Job, Planner, play
from gate_unlock_study import reader, review
import program_build as calc


def sample(rng, index):
    # У задачи четыре возможные формулы и три входа. На малых числах
    # разные выражения часто совпадают. Не выбрасываем неразрешимые случаи.
    trees = rng.sample(calc.rules(3), 4)
    points = rng.sample(list(product(range(3), repeat=3)), 3)
    inputs = tuple(("total", row) for row in points)
    prices = tuple(rng.randint(1, 3) for _ in points)
    graph = {"total": ()}
    for i in range(index):
        graph[f"page{i}"] = ("total",)
    rows = {(i,): tuple(calc.value(tree, point) for point in points) for i, tree in enumerate(trees)}
    for n, point in enumerate(points):
        for i, tree in enumerate(trees):
            for target in {values[n] for values in rows.values()}:
                if calc.fits(tree, point, target) != (rows[(i,)][n] == target):
                    raise ValueError("Разошлись прямой и встречный расчёты")
    return Job.build(f"calc{index}", "v1", graph, ("total",), inputs, prices, rows), rows


def compare(seed):
    rng = Random(seed)
    jobs, tables = zip(*(sample(rng, j) for j in range(3)))
    budget = rng.randint(4, 8)
    scores, counts = {}, {}
    for policy in POLICIES:
        planner = Adaptive(jobs) if policy in ("auto", "local") else Planner(jobs)
        stats = counts[policy] = Counter()
        scores[policy] = []
        for hidden in product(*(job.rows for job in jobs)):
            run = play(planner, policy, budget, reader(hidden, "formula"))
            n = review(jobs, tables, run)
            scores[policy].append(n)
            stats.update(cases=1, opened=n, complete=int(run.status == "unique"),
                         checks=len(run.steps), spent=run.spent)
        if policy == "budget" and stats["opened"] != planner.best(planner.start, budget) * stats["cases"]:
            raise ValueError("Полный перебор не воспроизвёлся")
    for policy in POLICIES:
        delta = [x - y for x, y in zip(scores[policy], scores["budget"], strict=True)]
        counts[policy].update(losses=sum(x < 0 for x in delta), wins=sum(x > 0 for x in delta))
    return dict(seed=seed, budget=budget, results=counts)


def experiment():
    rows = [compare(seed) for seed in range(32)]
    totals = {p: Counter() for p in POLICIES}
    for row in rows:
        for policy, value in row["results"].items():
            totals[policy].update(value)
    return dict(totals=totals, runs=rows)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
