"""Парный опыт с возвратом споров. Разрешаем только повторное использование
первичных открытых показаний. План возврата общий для всех режимов."""
from collections import Counter, defaultdict
from dataclasses import replace
import json
from pathlib import Path
import tempfile

from agreement_study import prepare, queues
from dispute_queue import resume
from dispute_study import open_queue
from open_readings import OpenReadings
from research_gap import engine
from return_value import prioritize
from return_value_study import run
from task_transfer import projects


def replay(send, queue, jobs, scoring, donors, budget, reuse, mode, report):
    pending, results, total = queue.copy(), {}, Counter()

    def watch(key, job):
        def audit(result):
            if key in results:
                raise ValueError("Повторное слушание")
            verdict, checks = job.audit(result)
            results[key] = result, verdict, checks
            return verdict, checks

        return replace(job, audit=audit)

    def exchange(*args):
        if args[0] == "refine":
            total["cycles"] += 1
        reply = send(*args)
        if reply[0] == "read":
            total["requests"] += 1
        return reply

    active = {k: watch(k, job) for k, job in jobs.items()}
    while pending:
        closed, fixed, stats = run(exchange, pending, active, budget, scoring, reuse=reuse)
        if not closed:
            raise ValueError("Очередь не продвигается")
        stats.update(closed=len(closed), fixed=len(fixed), returned=len(closed & donors),
                     returned_fixed=len(fixed & donors))
        if not total["rounds"]:
            report[mode + "_first"].update(stats)
        total.update(rounds=1)
        for key in ("questions", "reused", "checks", "cost", "closed", "fixed", "returned", "returned_fixed"):
            total[key] += stats[key]
    if total["requests"] != total["questions"] or set(results) != set(queue):
        raise ValueError("Расхождение вызовов TOTE и журнала")
    report[mode].update(total)
    return results, total


def check_faults(send, plan, jobs, donors, threshold, stats):
    """Отдельная отрицательная проба. Одна неверная величина из соседней
    задачи при верных метаданных. Ни один ответ не возвращается в опыт."""
    for key in sorted(donors):
        job = jobs[key]
        original = threshold.receipts[job.scopes[1]]
        wrong = replace(original, value=not original.value)
        damaged = OpenReadings([(job.scopes, (wrong,))])
        # Резерв исходного длинного спора, две пробы и пять сверок.
        outcomes, counts = resume(send, {key: plan[key]}, jobs, 7, reuse=damaged)
        if counts["reused"] != 1 or outcomes[key] != ("VETO", None):
            raise ValueError("Независимый контроль не отклонил повреждённое описание")
        stats.update(veto=1, cost=counts["cost"])


def batch(send, models, examples, report):
    entries, offers = prepare(models, examples)
    prefixes = [(example[0].scopes, first.receipts) for *_, example, first in entries]
    initial = OpenReadings(prefixes)
    threshold = OpenReadings(prefix for prefix, entry in zip(prefixes, entries, strict=True)
                             if entry[0].task == "equal")
    queue, jobs, scoring, deferred, free, budget = open_queue(send, entries, offers, report["start"])
    donors = set(deferred)
    closed, fixed, stats = run(send, queue, jobs, free, scoring)
    report["residual"].update(closed=len(closed), fixed=len(fixed), cost=stats["cost"])
    plan, _ = prioritize(queue, jobs, donors, initial.values())
    original, base = replay(send, plan, jobs, scoring, donors, budget, None, "fresh", report)
    for mode, snapshot in (("threshold", threshold), ("initial", initial)):
        results, total = replay(send, plan, jobs, scoring, donors, budget, snapshot, mode, report)
        # Сверяем каждое показание с источником и порядком, вывод, вердикт
        # и число проверок для каждого дела, в том числе с поздним возвратом.
        if results != original or total["questions"] + total["reused"] != base["questions"]:
            raise ValueError("Изменились основания, выводы или контроль")

    check_faults(send, plan, jobs, donors, threshold, report["faults"])


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        for lang, seed, examples in projects(Path(work), extended=True):
            total = defaultdict(Counter)
            for models in queues(seed):
                batch(send, models, examples, total)
            report[lang] = total
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
