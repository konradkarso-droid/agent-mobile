"""Время прогноза за один заказ, включая отбор и вычисление границ."""
import gc
import json
import platform
from statistics import median
import sys

from code_gap_fixtures import SOURCES
from gate_finish_cost import Timer
from gate_unlock import play
import gate_unlock_study as lab
from gate_width import MODES, Width, Window
from gate_width_study import sample, validate


class Clock(Timer):
    def __init__(self, jobs, ticks, mode, times):
        self.cpu = self.wall = 0
        self.jobs = jobs
        self.session = self.timed(lambda: Window(Width(jobs, mode, times), ticks))
        self.start = self.session.start


def measure(jobs, tables, budget, ticks, times=None, answers=None):
    if answers is None:
        answers = tuple(j.rows[0] for j in jobs)
    blocks = {m: [] for m in MODES}
    fixed = {}
    # Объявленные семь повторов с новым планировщиком. Уборка циклических
    # ссылок на прошлый кэш вне замера. Порядок методов меняется по кругу.
    for i in range(7):
        k = i % len(MODES)
        gc.collect()
        for m in MODES[k:] + MODES[:k]:
            timer = Clock(jobs, ticks, m, times)
            run = play(timer, m, budget, lab.reader(answers, "direct"))
            session = timer.session
            validate(session, tables, run, budget, ticks)
            trace = dict(status=run.status, spent=run.spent, elapsed=ticks-session.left,
                         path=[(s.check.job, s.check.index) for s in run.steps],
                         widths=[(d.explored, d.available) for d in session.decisions])
            if fixed.setdefault(m, trace) != trace:
                raise ValueError("Повтор изменил выбор")
            blocks[m].append((timer.cpu, timer.wall))
    for mode, samples in blocks.items():
        cpu, wall = zip(*samples)
        fixed[mode].update(cpu_ns=median(cpu), wall_ns=median(wall), samples=samples)
    if fixed["adaptive"]["path"] != fixed["full"]["path"]:
        raise ValueError("Разные пути")
    return dict(budget=budget, ticks=ticks, results=fixed)


def f33(material, public, suites, lang, peer):
    answers = tuple(tuple(row[2] for row in suites[name]) for name in SOURCES)
    tables = tuple(material[name][1][lang] for name in SOURCES)
    costs = {}
    for kind, budget, ticks in [("equal", 7, 7), ("route", 12, 6), ("route", 18, 9)]:
        jobs = lab.make_jobs(material, public, lang, peer, kind)
        if lang == "kotlin":
            costs[f"{kind}-{budget}"] = measure(jobs, tables, budget, ticks, answers=answers)
    window = Window(Width(jobs, "adaptive"), ticks)
    run = play(window, "adaptive", budget, lab.reader(answers, "tests"))
    validate(window, tables, run, budget, ticks)
    if run.status != "unique":
        raise ValueError("Нет решения для контроля")
    return dict(costs=costs, selected={job.name: job.keys[g[0]]
                                      for job, g in zip(jobs, run.state, strict=True)})


if __name__ == "__main__":
    if len(sys.argv) != 1:
        raise SystemExit("Параметры не требуются")
    result = lab.experiment(f33)
    result["host"] = [platform.system(), platform.machine(), platform.python_version()]
    result["cases"] = {seed: measure(*sample(seed)) for seed in range(216)}
    print(json.dumps(result, indent=2))
