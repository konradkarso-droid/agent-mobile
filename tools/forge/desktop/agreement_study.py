"""Парная проверка Любопытства при согласии. Каждая очередь содержит все
реализации и задачи одного состава словарей. Между очередями нет кредита.
Оценка всех порядков идёт по одному воспроизведению каждого исхода."""
from collections import Counter, defaultdict
from itertools import combinations, product
import json
from pathlib import Path
import tempfile

from agreement import assess, probe, schedule
from question_study import audit
from research_gap import engine
from task_scale import Scale, TASKS, dictionary
from task_transfer import projects


def score(send, full, example, first, result):
    case, control, _, truth = example
    verdict, checks = audit(send, full, case.scopes, result, control)
    expected = TASKS[full.task](truth)
    wrong = first.answer != expected
    ok = verdict == "FIT"
    if ok and result.answer != expected:
        raise ValueError("Суд пропустил ошибку")
    questions = len(result.receipts) - len(first.receipts)
    return Counter(questions=questions, checks=checks, cost=questions + checks,
                   fixed=int(ok and wrong), confirmed=int(ok and not wrong), pending=int(not ok))


def prepare(models, examples):
    entries, offers = [], []
    for small, wide, full in models:
        for example in examples:
            case = example[0]
            first = small.run(case.scopes, case.read)
            offers.append(assess(small, wide, full, case.scopes, first))
            entries.append((small, wide, full, example, first))

    return entries, offers


def batch(send, models, examples):
    entries, offers = prepare(models, examples)
    # Решения очереди заморожены до открытия хотя бы одного нового бита.
    ordered = schedule(offers)
    plans = {"strict": schedule(offers, average=True),
             "slots": schedule(offers, controls=False, average=True)}
    report = defaultdict(Counter)
    for i, (offer, entry) in enumerate(zip(offers, entries, strict=True)):
        small, wide, full, example, first = entry
        case = example[0]
        gap = offer.kind == "GAP"
        dispute = offer.kind in ("DISPUTE", "LONG")
        if offer.kind == "INCOMPLETE":
            raise ValueError("Нет исходного ответа")
        model = full if gap else wide
        # Сначала фактическая очередь с резервом на Суд. Исходы пропущенных
        # дел измеряются позже и в уже принятый план не попадают.
        chosen = probe(send, small, model, case.scopes, first, case.read, selected=ordered[i])
        measured = score(send, full, example, first, chosen)
        report["ordered"].update(measured)
        one = chosen
        if chosen.status == "DEFERRED":
            one = probe(send, small, model, case.scopes, first, case.read)
            measured = score(send, full, example, first, one)
        if len(one.receipts) - len(first.receipts) != int(gap or dispute):
            raise ValueError("Цена одной пробы изменилась")
        report["cases"][offer.kind] += 1
        report["cases"]["initial"] += len(first.receipts)
        if gap:
            wrong = first.answer != TASKS[small.task](example[3])
            report["cases"]["hidden_errors"] += int(wrong)
            report["cases"]["direct"] += int(bool(offer.chance))
            if measured["cost"] > offer.reserve:
                raise ValueError("Недостаточный резерв")
        if offer.kind == "LONG" and (measured["checks"] or not measured["pending"]):
            raise ValueError("Длинный спор оказался разрешим за одну пробу")

        # Пропущенная проверка остаётся открытой. На согласии с пробелом
        # Суд не может одобрить исходный ответ даже до чтения контроля.
        pending = Counter(pending=1)
        report["old"].update(pending if gap else measured)
        report["one"].update(measured)
        for label, weights in plans.items():
            w = 1 if offer.kind == "SETTLED" else weights[i]
            for key, value in measured.items():
                report[label][key] += w * value
            report[label]["pending"] += 1 - w
            if gap:
                report[label]["opened"] += w
                report[label]["recovered"] += w * measured["fixed"]
            elif dispute:
                report[label]["deferred"] += 1 - w
        # Углубляем только новые пробелы. Сравнение отдельных прогонов
        # допустимо как продолжение, если все прежние чтения совпадают.
        previous = one
        for label, budget in (("two", 2), ("deep", 6)):
            if gap and previous.status == "LIMIT":
                deeper = probe(send, small, full, case.scopes, first, case.read, extra=budget)
                if deeper.receipts[:len(previous.receipts)] != previous.receipts:
                    raise ValueError("Другой путь при увеличении бюджета")
                measured = score(send, full, example, first, deeper)
                previous = deeper
            report[label].update(measured)

    if (report["ordered"]["cost"] > report["old"]["cost"] or
            report["strict"]["cost"] > report["old"]["cost"] or
            report["slots"]["questions"] > report["old"]["questions"]):
        raise ValueError("Превышен бюджет очереди")
    return report


def queues(seed):
    extra = sorted(set(product((False, True), repeat=3)) - seed)
    full = {n: Scale(dictionary(None, seed), n) for n in TASKS}
    small = {(n, omit): Scale(dictionary(seed - {omit}, seed), n)
             for n in TASKS for omit in sorted(seed)}
    for count in range(len(extra) + 1):
        for subset in combinations(extra, count):
            wide = {n: Scale(dictionary(seed | set(subset), seed), n) for n in TASKS}
            for omit in sorted(seed):
                yield [(small[n, omit], wide[n], full[n]) for n in TASKS]


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        for lang, seed, examples in projects(Path(work), extended=True):
            total = defaultdict(Counter)
            for models in queues(seed):
                for name, stats in batch(send, models, examples).items():
                    total[name].update(stats)
            report[lang] = total
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2, default=float))
