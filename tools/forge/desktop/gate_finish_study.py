"""Перебор исходов. Оценки совета и полного поиска проверяются после игры
на каждой группе одинаковых прогнозов, включая прогнозы после первого шага.
"""
from collections import Counter, defaultdict
from itertools import product
import json
from random import Random
import sys

from code_gap_fixtures import SOURCES
from gate_depth import Adaptive
from gate_depth_transfer import sample
from gate_finish import BOARDS, Finish, Planner, Session
from gate_unlock import play
import gate_unlock_study as lab

POLICIES = ("one", "auto", *BOARDS, "vote", "council", "teams", "clock", "dissent", "finish")


def strategy(jobs, policy):
    if policy in ("council", "teams", "clock", "dissent", "finish"):
        return Finish(jobs, policy)
    return Adaptive(jobs) if policy == "auto" else Planner(jobs)


def checked(jobs, tables, run, budget, ticks):
    count = lab.review(jobs, tables, run)
    if (run.spent != sum(s.check.cost for s in run.steps) or run.spent > budget
            or len(run.steps) > ticks
            or (run.status == "unique") != all(len(row) == 1 for row in run.state)):
        raise ValueError("Нарушена граница цены, срока или готовности")
    return count


def contest(results):
    """Каждый исход даёт не более одного очка в парном сравнении.
    Сначала готовность всего заказа, затем участки, затем экономия.
    Цикл учитываем только при трёх строгих победах.
    """
    sides = []
    for a, b in zip(BOARDS, BOARDS[1:] + BOARDS[:1]):
        match = Counter((x > y) - (x < y) for x, y in zip(results[a], results[b], strict=True))
        sides.append((match[1], match[-1], match[0]))
    return sides


def direction(sides):
    if all(w > l for w, l, _ in sides):
        return 1
    if all(w < l for w, l, _ in sides):
        return -1
    return 0


def example(jobs, policy, budget, ticks, rows):
    session = Session(strategy(jobs, policy), ticks)
    run = play(session, policy, budget, lab.reader(rows, "tests"))
    return dict(**lab.describe(jobs, run),
                forecasts=[(x.wins, x.cases) for x in session.predictions]), run


def compare(jobs, tables, budget, ticks, policies=POLICIES):
    details, scores = {}, {}
    for policy in policies:
        planner = strategy(jobs, policy)
        counts = Counter(cases=0, complete=0, opened=0, checks=0, spent=0)
        stops = Counter()
        predicted = defaultdict(Counter)
        values = scores[policy] = []
        for hidden in product(*(table.values() for table in tables)):
            session = Session(planner, ticks)
            run = play(session, policy, budget, lab.reader(hidden, "run"))
            actual = checked(jobs, tables, run, budget, ticks)
            won = int(run.status == "unique")
            counts.update(cases=1, complete=won, opened=actual, checks=len(run.steps), spent=run.spent)
            stops[run.status] += 1
            values.append((won, actual, -run.spent))
            for i, forecast in enumerate(session.predictions):
                predicted[i, forecast.chance].update(n=1, won=won)
        row = details[policy] = dict(**counts, stops=dict(stops))
        if predicted:
            start = planner.forecast(planner.start, budget, ticks)
            if (start.wins, start.cases) != (counts["complete"], counts["cases"]):
                raise ValueError("Начальный прогноз не совпал с перебором")
            for (_, probability), obs in predicted.items():
                if probability * obs["n"] != obs["won"]:
                    raise ValueError("После ответа вероятность не воспроизвелась")
            row.update(expected=str(start.chance), groups=len(predicted),
                       states=planner.solve.cache_info().misses)
    if any(s["complete"] > details["finish"]["complete"] for s in details.values()):
        raise ValueError("Превышена верхняя граница")
    sides = contest(scores)
    gains = {}
    for other in ("auto", "council", "teams", "clock", "dissent", "one", "vote"):
        swaps = Counter(x[0]-y[0] for x, y in zip(scores["finish"], scores[other], strict=True))
        gains[other] = [swaps[1], swaps[-1]]
    return dict(budget=budget, ticks=ticks, results=details, pairs=sides,
                cycle=direction(sides), finish_swaps=gains)


def setup(seed, n, original=False, width=3, variants=4):
    rng = Random(seed)
    jobs, tables = zip(*(sample(rng, j, width=width, variants=variants) for j in range(n)))
    budget = rng.randint(4, 8) if original else rng.randint(2*n-1, 3*n)
    ticks = budget if original else rng.randint(n, 2*n-1)
    return jobs, tables, budget, ticks


def series(seeds, n, original=False, width=3, variants=4):
    rows = [dict(seed=seed, **compare(*setup(seed, n, original, width, variants))) for seed in seeds]
    totals = {}
    for policy in POLICIES:
        totals[policy] = {k: sum(row["results"][policy][k] for row in rows)
                          for k in ("cases", "complete", "opened", "checks", "spent")}
    sides = [[sum(row["pairs"][i][j] for row in rows) for j in range(3)] for i in range(3)]
    cycles = [row["seed"] for row in rows if row["cycle"]]
    return dict(projects=n, width=width, variants=variants, totals=totals, pairs=sides, cycle=direction(sides),
                cycle_seeds=cycles, runs=rows)


# Первые 32 набора сохранены для сопоставления с опытом по глубине.
# Для переноса используем новые фиксированные диапазоны без отсева задач.
SERIES = {"prior": (range(32), 3, True), "three": (range(32, 64), 3),
          "four": (range(64, 76), 4), "five": (range(76, 88), 5),
          "holdout": (range(88, 120), 4),
          "wide": (range(120, 152), 3, False, 5),
          "six": (range(152, 184), 3, False, 5, 6)}


def f33(material, public, suites, lang, peer):
    prescribed = tuple(tuple(row[2] for row in suites[name]) for name in SOURCES)
    other = tuple(material[name][1][lang] for name in SOURCES)
    experiments = {}
    for mode, budget, ticks in [("equal", 7, 7), ("route", 12, 6), ("route", 18, 9)]:
        jobs = lab.make_jobs(material, public, lang, peer, mode)
        report = compare(jobs, other, budget, ticks)
        report["examples"] = {}
        for policy in POLICIES:
            desc, run = example(jobs, policy, budget, ticks, prescribed)
            checked(jobs, other, run, budget, ticks)
            report["examples"][policy] = desc
            if (mode, budget, policy) == ("route", 18, "dissent"):
                if run.status != "unique":
                    raise ValueError("Нет решения для контроля")
                selected = {job.name: job.keys[left[0]]
                            for job, left in zip(jobs, run.state, strict=True)}
        experiments[f"{mode}-{budget}"] = report
    return dict(experiments=experiments, selected=selected)


def fork():
    """Возможные первые вопросы одного проекта. После каждого ответа
    продолжает полный планировщик. Все результаты сверяются по перебору."""
    jobs, tables, _, _ = setup(62, 3)
    p = Finish(jobs)
    options = p.options(2, p.start[2])

    class First(Session):
        def choose(self, state, policy, budget, waiting, order):
            if state == self.start:
                self.left -= 1
                return "ask", self.first
            return super().choose(state, policy, budget, waiting, order)

    rows = {}
    for budget in range(5, 9):
        for ticks in range(3, 6):
            results = []
            for option in options:
                wins = sum(p.forecast(p.start[:2]+(group,), budget-option.cost, ticks-1).wins
                           for _, group, _ in option.branches)
                observed = 0
                for hidden in product(*(t.values() for t in tables)):
                    session = First(p, ticks)
                    session.first = option
                    run = play(session, "finish", budget, lab.reader(hidden, "run"))
                    checked(jobs, tables, run, budget, ticks)
                    observed += run.status == "unique"
                if observed != wins:
                    raise ValueError("Развилка не воспроизвелась")
                results.append(wins)
            rows[f"{budget}-{ticks}"] = results
    return dict(seed=62, inputs=jobs[2].inputs, prices=jobs[2].prices,
                answers=jobs[2].rows, grid=rows)


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in (*SERIES, "fork", "f33"):
        raise SystemExit("Выберите prior, three, four, five, holdout, wide, six, fork или f33")
    key = sys.argv[1]
    if key == "f33":
        result = lab.experiment(f33)
    elif key == "fork":
        result = fork()
    else:
        result = series(*SERIES[key])
    print(json.dumps(result, indent=2))
