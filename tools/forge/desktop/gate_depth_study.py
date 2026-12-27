"""D02. Цена прогноза измеряется отдельно от чтения и сборки.
Таблицы другого языка доступны до старта. Квитанции не кэшируются.
"""
from collections import Counter
import gc
from itertools import product
import json
import platform
from random import Random
from statistics import median
import sys
import time
import tracemalloc

from gate_depth import Adaptive
from code_gap_fixtures import SOURCES
from gate_unlock import Planner, play
import gate_unlock_study as lab

POLICIES = ("one", "two", "local", "auto", "budget")


class Observer:
    """Снаружи виден только планировщик. Чтение и контроль остаются у play
    и review. Замер включает инициализацию и окончательное решение об остановке."""
    def __init__(self, jobs, policy):
        self.wall = self.cpu = 0
        self.depths = []
        self.reason = Counter()
        self.expanded = 0
        self.jobs = jobs
        cls = Adaptive if policy in ("local", "auto") else Planner
        self.plan = self.timed(cls, jobs)
        self.start = self.plan.start

    def timed(self, call, *args):
        start = time.perf_counter_ns()
        cpu = time.process_time_ns()
        result = call(*args)
        self.cpu += time.process_time_ns() - cpu
        self.wall += time.perf_counter_ns() - start
        return result

    def choose(self, *args):
        status, check = self.timed(self.plan.choose, *args)
        if check is not None and isinstance(self.plan, Adaptive):
            self.depths.append(self.plan.depth)
            self.reason[self.plan.reason] += 1
            self.expanded += self.plan.expanded
        return status, check


def timed_run(jobs, other, prescribed, policy, budget):
    observer = Observer(jobs, policy)
    run = play(observer, policy, budget, lab.reader(prescribed, "tests"))
    count = lab.review(jobs, other, run)
    return dict(cpu_ns=observer.cpu, wall_ns=observer.wall, opened=count, checks=len(run.steps),
                spent=run.spent, depths=observer.depths, reasons=dict(observer.reason),
                local_states=observer.expanded, joint_states=observer.plan.best.cache_info().misses)


def benchmark(jobs, other, prescribed, budget, repeats=7):
    """Каждый прогон с новым кэшем. Порядок методов меняем по кругу.
    Память измеряем отдельно, чтобы трассировка не меняла оценку времени."""
    rows = {p: [] for p in POLICIES}
    for n in range(repeats):
        k = n % len(POLICIES)
        for policy in POLICIES[k:] + POLICIES[:k]:
            gc.collect()
            rows[policy].append(timed_run(jobs, other, prescribed, policy, budget))
    result = {}
    for policy, runs in rows.items():
        fixed = {k: v for k, v in runs[0].items() if not k.endswith("_ns")}
        if any(any(r[k] != v for k, v in fixed.items()) for r in runs):
            raise ValueError("Повтор изменил выбор")
        samples = {k: [r[k] for r in runs] for k in ("cpu_ns", "wall_ns")}
        result[policy] = dict(**fixed, samples=samples, **{k: median(v) for k, v in samples.items()})
        gc.collect()
        tracemalloc.start()
        try:
            obs = Observer(jobs, policy)
            play(obs, policy, budget, lab.reader(prescribed, "tests"))
            result[policy]["peak_run_bytes"] = tracemalloc.get_traced_memory()[1]
        finally:
            tracemalloc.stop()
    return result


def compare(jobs, other, prescribed, budget):
    sequence = [(j, i) for j, job in enumerate(jobs) for i in range(len(job.inputs))]
    records, scores = {}, {}
    for policy in POLICIES:
        observer = Observer(jobs, policy)
        example = play(observer, policy, budget, lab.reader(prescribed, "tests"))
        lab.review(jobs, other, example)
        record = records[policy] = dict(example=lab.describe(jobs, example),
                                        depths=observer.depths, reasons=dict(observer.reason))
        plan = observer.plan
        totals = Counter()
        scores[policy] = []
        for hidden in product(*(table.values() for table in other)):
            run = play(plan, policy, budget, lab.reader(hidden, "run"))
            actual = lab.review(jobs, other, run)
            scores[policy].append(actual)
            totals.update(cases=1, spent=run.spent, opened=actual, checks=len(run.steps),
                          predicted=sum(step.check.gain for step in run.steps),
                          complete=int(run.status == "unique"))
        if totals["predicted"] != totals["opened"]:
            raise ValueError("Средний прогноз разошёлся с полным набором")
        totals["predicted"] = int(totals["predicted"])
        record["grid"] = dict(totals)
        if policy == "budget" and totals["opened"] != plan.best(plan.start, budget) * totals["cases"]:
            raise ValueError("Не воспроизведён полный расчёт")
        shuffled = Counter()
        for seed in range(120):
            order = Random(seed).sample(sequence, len(sequence))
            run = play(plan, policy, budget, lab.reader(prescribed, "tests"), order)
            shuffled.update(cases=1, opened=lab.review(jobs, other, run), spent=run.spent,
                            checks=len(run.steps), complete=int(run.status == "unique"))
        record["shuffled"] = dict(shuffled)
    for policy in POLICIES:
        delta = [x - y for x, y in zip(scores[policy], scores["budget"], strict=True)]
        records[policy]["vs_full"] = dict(wins=sum(x > 0 for x in delta),
                                           losses=sum(x < 0 for x in delta), worst=min(delta))
    return records


def measure(material, public, suites, lang, peer, *, costs=False):
    prescribed = tuple(tuple(row[2] for row in suites[name]) for name in SOURCES)
    other = tuple(material[name][1][lang] for name in SOURCES)
    report = {}
    for mode, budgets in lab.BUDGETS.items():
        jobs = lab.make_jobs(material, public, lang, peer, mode)
        if costs:
            if lang == "kotlin":
                budget = 7 if mode == "equal" else 12
                report[mode] = {str(budget): benchmark(jobs, other, prescribed, budget)}
        else:
            report[mode] = {str(b): compare(jobs, other, prescribed, b) for b in budgets}
    final = play(Adaptive(jobs), "auto", max(lab.BUDGETS["route"]), lab.reader(prescribed, "tests"))
    if final.status != "unique":
        raise ValueError("Нет решения для контроля")
    lab.review(jobs, other, final)
    return dict(experiments=report, selected={job.name: job.keys[left[0]]
                                              for job, left in zip(jobs, final.state, strict=True)})


if __name__ == "__main__":
    if sys.argv[1:] == ["--cost"]:
        output = lab.experiment(lambda *args: measure(*args, costs=True))
        output["host"] = dict(python=platform.python_version(), system=platform.system(),
                              machine=platform.machine())
    elif not sys.argv[1:]:
        output = lab.experiment(measure)
    else:
        raise SystemExit("Допустим только флаг --cost")
    print(json.dumps(output, indent=2))
