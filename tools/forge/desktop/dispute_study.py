"""Возвращаем дела из очереди с одним вопросом. Каждый новый проход
получает отдельный лимит. Между составами словарей кредит не переносится."""
from collections import Counter, defaultdict
from functools import partial
import json
from pathlib import Path
import tempfile

from agreement import probe, schedule
from agreement_study import prepare, queues
from dispute_queue import Job, load, resume, save, ticket
from question_study import audit
from research_gap import engine
from task_scale import TASKS
from task_transfer import projects


def begin(send, models, examples, totals):
    return open_queue(send, *prepare(models, examples), totals)


def open_queue(send, entries, offers, totals):
    ordered = schedule(offers)
    jobs, pending, donors, scoring = {}, {}, {}, {}
    budget = sum(o.kind == "LONG" for o in offers)
    available = budget
    for i, (entry, offer) in enumerate(zip(entries, offers, strict=True)):
        small, wide, full, (case, control, _, truth), first = entry
        job = Job(small, wide, full, case.scopes, case.read,
                  partial(audit, send, full, case.scopes, control=control))
        model = full if offer.kind == "GAP" else wide
        result = probe(send, small, model, case.scopes, first, case.read, selected=ordered[i])
        verdict, checks = job.audit(result)
        questions = len(result.receipts) - len(first.receipts)
        if offer.kind in ("LONG", "GAP"):
            available -= questions + checks
        totals.update(cases=1, initial=len(first.receipts), questions=questions, checks=checks,
                      cost=len(first.receipts) + questions + checks)
        expected = TASKS[full.task](truth)
        if verdict == "FIT":
            if result.answer != expected:
                raise ValueError("Пропущена ошибка перед возвратом")
            totals["fixed"] += int(first.answer != expected)
            continue
        if verdict != "UNKNOWN":
            raise ValueError("Изменились условия исходной очереди")
        key = str(i)
        jobs[key] = job
        scoring[key] = first.answer, expected
        target = donors if offer.kind == "LONG" and result.status == "DEFERRED" else pending
        target[key] = ticket(job, result.receipts)
    totals.update(donors=len(donors), pending=len(jobs), available=available, next_limit=budget)
    return donors | pending, jobs, scoring, donors, available, budget


def batch(send, models, examples, path, report):
    pending, jobs, scoring, donors, available, budget = begin(send, models, examples, report["start"])

    def run(queue, limit, label, release=True):
        outcomes, counts = resume(send, queue, jobs, limit, release=release)
        for key, (status, answer) in outcomes.items():
            if status == "DEFERRED":
                continue
            original, expected = scoring[key]
            if status != "FIT" or answer != expected:
                raise ValueError("Ожидался полный проверенный ответ")
            counts.update(closed=1, donors=int(key in donors), fixed=int(original != expected),
                          donors_fixed=int(key in donors and original != expected))
        if counts["cost"] > limit or counts["closed"] + len(queue) != len(outcomes):
            raise ValueError("Нарушена цена или потерян спор")
        if label.endswith("_later"):
            del counts["pending"]  # Нельзя складывать остатки последовательных проходов.
        report[label].update(counts)
        return counts

    # Сначала только свободный остаток. Дальше оба режима получают
    # одну и ту же очередь и одинаковый новый лимит на каждый проход.
    save(path, pending)
    pending = load(path)
    run(pending, available, "residual")
    for mode in ("locked", "released"):
        rounds = 0
        save(path, pending)
        queue = load(path)
        while queue:
            rounds += 1
            label = mode if rounds == 1 else mode + "_later"
            stats = run(queue, budget, label, release=mode == "released")
            if not stats["closed"]:
                raise ValueError("Очередь не продвигается")
            report[mode + "_returns"][rounds] += stats["donors"]
            save(path, queue)
            queue = load(path)
        report[mode + "_rounds"][rounds] += 1


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        for lang, seed, examples in projects(Path(work), extended=True):
            total = defaultdict(Counter)
            for models in queues(seed):
                batch(send, models, examples, Path(work) / "pending.json", total)
            report[lang] = total
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
