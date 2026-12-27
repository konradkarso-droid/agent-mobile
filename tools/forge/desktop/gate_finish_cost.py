"""Время самого планирования за один заказ без получения ответов и контроля."""
import gc
import json
import platform
from statistics import median
import time

from code_gap_fixtures import SOURCES
from gate_finish import Session
from gate_finish_study import checked, setup, strategy
from gate_unlock import play
import gate_unlock_study as lab

METHODS = ("one", "auto", "vote", "council", "teams", "dissent", "finish")


class Timer:
    def __init__(self, jobs, ticks, policy):
        self.cpu = self.wall = 0
        self.jobs = jobs
        self.session = self.timed(lambda: Session(strategy(jobs, policy), ticks))
        self.start = self.session.start

    def timed(self, call, *args):
        t = time.perf_counter_ns()
        cpu = time.process_time_ns()
        answer = call(*args)
        self.cpu += time.process_time_ns() - cpu
        self.wall += time.perf_counter_ns() - t
        return answer

    def choose(self, *args):
        return self.timed(self.session.choose, *args)


def measure(jobs, tables, budget, ticks, rows=None):
    if rows is None:
        rows = tuple(job.rows[0] for job in jobs)
    blocks = {p: [] for p in METHODS}
    fixed = {}
    for i in range(len(METHODS)):
        for policy in METHODS[i:] + METHODS[:i]:
            gc.collect()
            timer = Timer(jobs, ticks, policy)
            run = play(timer, policy, budget, lab.reader(rows, "test"))
            opened = checked(jobs, tables, run, budget, ticks)
            signature = dict(opened=opened, spent=run.spent, status=run.status,
                             path=[(s.check.job, s.check.index) for s in run.steps])
            if fixed.setdefault(policy, signature) != signature:
                raise ValueError("Повтор изменил выбор")
            blocks[policy].append((timer.cpu, timer.wall))
    for p, samples in blocks.items():
        cpu, wall = zip(*samples)
        fixed[p].update(cpu_ns=median(cpu), wall_ns=median(wall), samples=samples)
    return dict(budget=budget, ticks=ticks, results=fixed)


def f33(material, public, suites, lang, peer):
    rows = tuple(tuple(row[2] for row in suites[name]) for name in SOURCES)
    other = tuple(material[name][1][lang] for name in SOURCES)
    jobs = lab.make_jobs(material, public, lang, peer, "equal")
    costs = measure(jobs, other, 7, 7, rows) if lang == "kotlin" else {}
    p = Session(strategy(jobs, "finish"), 9)
    run = play(p, "finish", 9, lab.reader(rows, "tests"))
    checked(jobs, other, run, 9, 9)
    if run.status != "unique":
        raise ValueError("Нет решения для контроля")
    return dict(costs=costs, selected={job.name: job.keys[left[0]]
                                      for job, left in zip(jobs, run.state, strict=True)})


if __name__ == "__main__":
    result = lab.experiment(f33)
    result["host"] = [platform.system(), platform.machine(), platform.python_version()]
    result["cases"] = {seed: measure(*setup(seed, n))
                       for seed, n in [(32, 3), (62, 3), (64, 4), (76, 5), (88, 4)]}
    for seed, count in ((120, 4), (152, 6), (175, 6)):
        result["cases"][seed] = measure(*setup(seed, 3, width=5, variants=count))
    print(json.dumps(result, indent=2))
