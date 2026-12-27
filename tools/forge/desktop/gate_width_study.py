"""Сверка ширины прогноза по каждому пути и каждому ответу."""
from collections import Counter
from itertools import product
import json
from random import Random
import sys

from code_gap_fixtures import SOURCES
from gate_finish_study import SERIES, checked, setup
from gate_unlock import play
import gate_unlock_study as lab
from gate_width import MODES, Width, Window


def sample(seed):
    if 184 <= seed < 216:
        jobs, tables, budget, ticks = setup(seed, 3, width=5, variants=6)
        # Отдельный поток не меняет цены, формулы и ответы.
        rng = Random(10000 + seed)
        times = tuple(tuple(rng.randint(1, 3) for _ in job.inputs) for job in jobs)
        return jobs, tables, budget, 2*ticks, times
    for seeds, *args in SERIES.values():
        if seed in seeds:
            return *setup(seed, *args), None
    raise ValueError("Нет такого набора")


def validate(session, tables, run, budget, ticks):
    p = session.plan
    elapsed = sum(p.duration(s.check) for s in run.steps)
    if elapsed > ticks or session.left != ticks-elapsed:
        raise ValueError("Нарушен срок заказа")
    return checked(p.jobs, tables, run, budget, ticks)


def compare(jobs, tables, budget, ticks, times=None):
    results = {}
    paths = []
    for mode in MODES:
        planner = Width(jobs, mode, times)
        first = planner.forecast(planner.start, budget, ticks)
        initial = dict(wins=first.wins, available=first.available, explored=first.explored,
                       states=planner.solve.cache_info().misses, **{
                           "branches": planner.stats["explored"],
                           "proofs": planner.proofs.cache_info().misses,
                           "bounds": planner.bound.cache_info().misses})
        counts = Counter(cases=0, complete=0, opened=0, spent=0, elapsed=0, checks=0)
        widths, stops = Counter(), Counter()
        for index, hidden in enumerate(product(*(table.values() for table in tables))):
            window = Window(planner, ticks)
            run = play(window, mode, budget, lab.reader(hidden, "run"))
            actual = validate(window, tables, run, budget, ticks)
            counts.update(cases=1, complete=int(run.status == "unique"), opened=actual,
                          spent=run.spent, elapsed=ticks-window.left, checks=len(run.steps))
            stops[run.status] += 1
            if mode in ("adaptive", "full"):
                # Сравниваем и неуспешные пути. При равной вероятности
                # сохраняем старый приоритет, в том числе при нулевом шансе.
                path = (run.status, run.state,
                        tuple((s.check.job, s.check.index) for s in run.steps),
                        tuple((d.wins, d.cases) for d in window.decisions))
                if mode == "adaptive":
                    paths.append(path)
                elif paths[index] != path:
                    raise ValueError("Отсев изменил путь или прогноз")
            widths.update(d.explored for d in window.decisions)
        if (counts["complete"], counts["cases"]) != (first.wins, first.cases):
            raise ValueError("Прогноз не совпал с полным перебором исходов")
        results[mode] = dict(**counts, initial=initial, stops=dict(stops),
                             widths=dict(sorted(widths.items())))
    if any(v["complete"] > results["full"]["complete"] for v in results.values()):
        raise ValueError("Нарушена верхняя граница")
    return dict(budget=budget, ticks=ticks, results=results)


def series(seeds):
    rows = [dict(seed=seed, **compare(*sample(seed))) for seed in seeds]
    totals = {}
    for mode in MODES:
        totals[mode] = {key: sum(r["results"][mode][key] for r in rows)
                        for key in ("cases", "complete", "opened", "spent", "elapsed", "checks")}
    return dict(totals=totals, runs=rows)


def f33(material, public, suites, lang, peer):
    answers = tuple(tuple(row[2] for row in suites[name]) for name in SOURCES)
    tables = tuple(material[name][1][lang] for name in SOURCES)
    experiments = {}
    for mode, budget, ticks in [("equal", 7, 7), ("route", 12, 6), ("route", 18, 9)]:
        jobs = lab.make_jobs(material, public, lang, peer, mode)
        report = compare(jobs, tables, budget, ticks)
        window = Window(Width(jobs, "adaptive"), ticks)
        run = play(window, "adaptive", budget, lab.reader(answers, "tests"))
        validate(window, tables, run, budget, ticks)
        report["example"] = lab.describe(jobs, run)
        report["widths"] = [dict(explored=d.explored, available=d.available,
                                 wins=d.wins, cases=d.cases) for d in window.decisions]
        experiments[f"{mode}-{budget}"] = report
        if mode == "route" and budget == 18:
            if run.status != "unique":
                raise ValueError("Нет решения для контроля")
            selected = {j.name: j.keys[g[0]] for j, g in zip(jobs, run.state, strict=True)}
    return dict(experiments=experiments, selected=selected)


if __name__ == "__main__":
    if len(sys.argv) != 2 or sys.argv[1] not in (*SERIES, "timed", "f33"):
        raise SystemExit("Выберите prior, three, four, five, holdout, wide, six, timed или f33")
    key = sys.argv[1]
    if key == "f33":
        result = lab.experiment(f33)
    else:
        result = series(range(184, 216) if key == "timed" else SERIES[key][0])
    print(json.dumps(result, indent=2))
