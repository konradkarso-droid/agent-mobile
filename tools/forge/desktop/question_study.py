"""Какую недостающую пробу поручить Любопытству, когда осталась одна.
Порядки видят один и тот же префикс. Отдельно проверяем, что случится
при ошибочном предположении о полноте библиотеки."""
from collections import Counter, defaultdict
from itertools import combinations, product
import json
from pathlib import Path
import tempfile

from research_gap import engine
from source_check import Receipt, Trace
from task_lessons import Ring
from task_review import answers, compatible, forecast, investigate, review
from task_scale import TASKS, Scale, dictionary
from task_scale_study import questions
from task_transfer import projects, teach


def audit(send, full, scopes, result, control):
    """Суд по всей области и отдельному запуску с другим порогом."""
    closed = dict(zip(questions(201), control, strict=True))
    return review(send, full, scopes, result, {"execution": (), "rerun": ()},
                  lambda q: [Trace(q, "rerun", f"check-{q.question}")],
                  lambda t: Receipt(t, closed[t.scope.question]))


def compare(send, small, wide, full, example, report):
    case, control, _, truth = example
    first = small.run(case.scopes, case.read)
    if first.status != "READY":
        raise ValueError("Нет исходного ответа")
    facts = tuple((case.scopes.index(r.trace.scope), r.value) for r in first.receipts)
    left = compatible(wide, facts)
    if answers(wide, left) == {first.answer}:
        verdict, checks = audit(send, full, case.scopes, first, control)
        wrong = first.answer != TASKS[small.task](truth)
        if verdict == "FIT" and wrong:
            raise ValueError("Согласие двух словарей скрыло ошибку")
        report["cases"].update(agreed=1, agreed_wrong=int(wrong), agreed_checks=checks,
                               agreed_verified=int(verdict == "FIT"))
        return

    # Все три прогона заканчиваются до вскрытия контроля и оценки.
    scores = forecast(wide, left, first.answer)
    runs = {}
    for mode in ("coverage", "task", "change"):
        before, final = investigate(send, small, wide, case.scopes, case.read, policy=mode, extra=1)
        if (before != first or final.receipts[:-1] != first.receipts
                or final.status not in ("READY", "LIMIT")):
            raise ValueError("Нарушена общая цена или порядок чтений")
        pos = case.scopes.index(final.receipts[-1].trace.scope)
        if pos not in scores:
            raise ValueError("Проба не разделяет версии")
        runs[mode] = pos, final

    expected = TASKS[small.task](truth)
    wrong = first.answer != expected
    switched = runs["change"][0] != runs["task"][0]
    report["cases"].update(eligible=1, incorrect=int(wrong), choices=int(len(scores) > 1),
                           switches=int(switched))
    for mode, (pos, final) in runs.items():
        ready = final.status == "READY"
        right = ready and final.answer == expected
        verdict, checks = audit(send, full, case.scopes, final, control)
        accepted = verdict == "FIT"
        if accepted and not right:
            raise ValueError("Пропущен неверный ответ")
        report[mode].update(probes=1, predicted=scores[pos], corrected=int(wrong and right),
                            confirmed=int(not wrong and right), waiting=int(not ready),
                            errors=int(ready and not right), checks=checks,
                            verified=int(accepted),
                            safe_fixed=int(accepted and wrong), safe_confirmed=int(accepted and not wrong))


def merge(target, sample):
    for name, counts in sample.items():
        target[name].update(counts)


def replay(send, root, lang, seed, examples, full):
    """Как в опыте с 256 парами, пополняем библиотеку по одному уроку.
    Сам учебный вариант в оценку не входит."""
    stats = defaultdict(Counter)
    models = {n: (Scale(dictionary(seed, seed), n), w) for n, w in full.items()}
    for lesson in examples:
        case, control, repeat, _ = lesson
        if case.row[:3] in seed:
            continue
        with tempfile.TemporaryDirectory(dir=root) as tmp:
            folder = Path(tmp)
            (folder / ".stand").mkdir()
            ring = Ring(folder, lang, seed, seed)
            teach(send, ring, models, case, control, repeat)
            boards = Ring(folder, lang, seed, seed).snapshot()
        for name, wide in full.items():
            current = Scale(dictionary(seed | boards.forms, seed), name)
            for example in examples:
                if example is not lesson:
                    compare(send, current, wide, wide, example, stats)
    return stats


def experiment():
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        for lang, seed, examples in projects(Path(work), extended=True):
            extra = sorted(set(product((False, True), repeat=3)) - seed)
            full = {n: Scale(dictionary(None, seed), n) for n in TASKS}
            runs = {"pairs": replay(send, work, lang, seed, examples, full),
                    "total": defaultdict(Counter), "by_rule": defaultdict(lambda: defaultdict(Counter))}
            # В малом словаре по очереди пропускаем одно сравнение.
            # Проверяем все 16 составов расширения, включая пустое и полное.
            small = {(n, omit): Scale(dictionary(seed - {omit}, seed), n)
                     for n in TASKS for omit in sorted(seed)}
            for count in range(len(extra) + 1):
                groups = {k: defaultdict(Counter) for k in ("original", "included", "outside")}
                for subset in combinations(extra, count):
                    forms = seed | set(subset)
                    for name in TASKS:
                        wide = Scale(dictionary(forms, seed), name)
                        for omit in sorted(seed):
                            for example in examples:
                                sample = defaultdict(Counter)
                                compare(send, small[name, omit], wide, full[name], example, sample)
                                # Настоящее правило открывается только при подсчёте.
                                rule = example[0].row[:3]
                                group = ("original" if rule in seed else
                                         "included" if rule in forms else "outside")
                                family = ("original" if rule in seed else
                                          "constant" if len(set(rule)) == 1 else "equality")
                                merge(groups[group], sample)
                                merge(runs["by_rule"][family], sample)
                                merge(runs["total"], sample)
                runs[len(seed) + count] = groups
            report[lang] = runs
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2, default=float))
