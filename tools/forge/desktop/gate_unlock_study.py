"""D02. Прогноз на таблицах P06 и контроль на другом языке.
Разыгрываются только закреплённые версии трёх проектов F33. Закрытые
проверки загружаются после выбора всех кандидатов для обоих направлений.
"""
from collections import Counter
from itertools import product
import json
from pathlib import Path
from random import Random
import tempfile

import code_gap_fixtures as lab
import code_gap_map as gap
import dependency_sections
import mixed
import project
from gate_unlock import Job, Planner, Receipt, Trace, play, requirements, tagged

# Объявленные цены и срезы. Такты не являются замером времени устройства.
BUDGETS = {"equal": (3, 5, 7, 9), "route": (6, 9, 12, 16, 18)}
POLICIES = ("fifo", "impact", "split", "one", "two", "budget")


def reader(rows, origin):
    def read(j, i, scope):
        return Receipt(Trace(scope, origin, f"{origin}/{j}/{i}"), rows[j][i])
    return read


def review(jobs, other, run):
    """После остановки независимо от прогноза отбираем строки исполнителя.
    У проверяемой функции все достижимые места должны иметь одно значение."""
    if run.status not in ("unique", "budget", "ambiguous", "deadline"):
        raise ValueError(f"Досрочная остановка {run.status}")
    left = [set(table) for table in other]

    def known(j):
        return {fn for fn, required in jobs[j].needs
                if all(len({key[i] for key in left[j]}) == 1 for i in required)}

    opened = set()
    for step in run.steps:
        j, i = step.check.job, step.check.index
        before = known(j)
        left[j] = {k for k in left[j] if tagged(other[j][k][i]) == tagged(step.value)}
        if not left[j] or known(j) - before != step.opened:
            raise ValueError("Преждевременный или повторный зачёт")
        opened.update((j, name) for name in step.opened)
    for j, job in enumerate(jobs):
        if left[j] != {job.keys[i] for i in run.state[j]}:
            raise ValueError("Разные версии после открытых ответов")
    return len(opened)


def describe(jobs, run):
    steps = []
    for step in run.steps:
        check = step.check
        job = jobs[check.job]
        steps.append(dict(project=job.name, test=check.index, question=job.inputs[check.index],
                          cost=check.cost, forecast=str(check.gain), actual=step.value,
                          opened=sorted(step.opened), waited=step.waited,
                          branches=[dict(value=value, versions=len(left), opened=sorted(new))
                                    for (_, value), left, new in check.branches]))
    return dict(stop=run.status, spent=run.spent, steps=steps)


def compare(jobs, other, prescribed, budget):
    planner = Planner(jobs)
    order = [(j, i) for j, job in enumerate(jobs) for i in range(len(job.inputs))]
    records = {}
    for policy in POLICIES:
        example = play(planner, policy, budget, reader(prescribed, "tests"))
        review(jobs, other, example)
        record = records[policy] = {"example": describe(jobs, example)}
        if policy == "budget":
            record["states"] = planner.best.cache_info().misses
            record["expected"] = str(planner.best(planner.start, budget))
        # Полное произведение версий. Очередь в порядке файлов tests.json.
        counts = Counter()
        for hidden in product(*(table.values() for table in other)):
            run = play(planner, policy, budget, reader(hidden, "run"))
            actual = review(jobs, other, run)
            counts.update(cases=1, spent=run.spent, opened=actual, checks=len(run.steps),
                          predicted=sum(step.check.gain for step in run.steps),
                          complete=int(run.status == "unique"),
                          zeros=sum(not step.opened for step in run.steps))
        if counts["predicted"] != counts["opened"]:
            raise ValueError("На полном равномерном наборе средние должны совпасть")
        counts["predicted"] = int(counts["predicted"])
        if policy == "budget" and counts["opened"] != planner.best(planner.start, budget) * counts["cases"]:
            raise ValueError("Просчитанная ветвь не воспроизвелась")
        record["grid"] = dict(counts)
        # Отдельный опыт с заданными ответами вместо перебора версий.
        # Перестановки проверяют зависимость от порядка, задача одна и та же.
        shuffled = Counter()
        for seed in range(120):
            sequence = Random(seed).sample(order, len(order))
            run = play(planner, policy, budget, reader(prescribed, "tests"), sequence)
            shuffled.update(cases=1, opened=review(jobs, other, run), spent=run.spent,
                            checks=len(run.steps), complete=int(run.status == "unique"))
        record["shuffled"] = dict(shuffled)
    return records


def make_jobs(material, public, lang, peer, mode):
    jobs = []
    for name in lab.SOURCES:
        _, tables, sites, routes, graph = material[name]
        prices = tuple(1 if mode == "equal" else len(routes[fn]) for fn, args in public[name])
        jobs.append(Job.build(name, lab.SOURCES[name][lang], graph, sites, public[name],
                              prices, tables[peer]))
    return jobs


def measure(material, public, suites, lang, peer):
    experiments = {}
    prescribed = tuple(tuple(row[2] for row in suites[name]) for name in lab.SOURCES)
    other = tuple(material[name][1][lang] for name in lab.SOURCES)
    for mode, budgets in BUDGETS.items():
        jobs = make_jobs(material, public, lang, peer, mode)
        experiments[mode] = {str(b): compare(jobs, other, prescribed, b) for b in budgets}
    # Фиксируем решение для данного задания, не меняя его по итогам контроля.
    final = play(Planner(jobs), "budget", max(BUDGETS["route"]), reader(prescribed, "tests"))
    if final.status != "unique":
        raise ValueError("Нет однозначной версии для контроля")
    selected = {job.name: job.keys[left[0]] for job, left in zip(jobs, final.state, strict=True)}
    return dict(experiments=experiments, selected=selected,
                dependencies={job.name: {fn: [job.owners[i] for i in sorted(need)]
                                         for fn, need in job.needs} for job in jobs})


def experiment(analyze=measure):
    samples, public, _, suites = gap.prepare(include_reserve=False)
    report = {}
    with tempfile.TemporaryDirectory() as work:
        folders = lab.build(Path(work), samples, {})
        material = {}
        for name in lab.SOURCES:
            routes, tables = gap.run_tables(samples, folders, name, public[name])
            sample = samples["python", name]
            maps = []
            for lang in ("python", "kotlin"):
                folder = project.HERE / name / lang
                _, _, sources, _ = project.read_snapshot(folder / "project.json", language=lang)
                lab.check_source(name, lang, sources)
                maps.append(dependency_sections.analyze(lang, sources))
            # Сверяем именно зависимости мест замены. В Python у класса
            # может присутствовать ещё и конструктор без замен.
            if requirements(maps[0], sample.sites) != requirements(maps[1], sample.sites):
                raise ValueError("Не совпадают зависимые функции")
            material[name] = routes, tables, sample.sites, sample.routes, maps[0]
        for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
            report[lang] = analyze(material, public, suites, lang, peer)

        for lang, result in report.items():
            audit = result["audit"] = {}
            for name, key in result["selected"].items():
                controls = mixed.read_controls(project.HERE / name / "controls.json")
                hidden = lab.inputs(name, controls)
                if set(public[name]) & set(hidden) or not all(gap.portable(*row) for row in hidden):
                    raise ValueError("Непригодный контроль")
                audit[name] = {}
                for tag, rows, expected in (("public", public[name], suites[name]),
                                             ("control", hidden, controls)):
                    answers = lab.run(folders, name, key, lang, rows)
                    if any(tagged(value) != tagged(row[2]) for value, row in zip(answers, expected, strict=True)):
                        raise ValueError("Контроль отверг выбор")
                    audit[name][tag] = len(answers)
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
