"""Опыт D02. У Кузницы есть шесть разных показаний на одну редакцию.
Сеть моделируем перестановкой и пропуском квитанций. Вычисления учебных
программ и контроль Kotlin выполняются локально. Никаких прав на запуск
из входящих квитанций не возникает.
"""
from collections import Counter
import json
from pathlib import Path
import tempfile

import code_gap_map as gap
from gate_buffer import Buffer, Route
from research_gap import engine
from source_check import Receipt, Scope, Trace
from task_review import review, support
from task_scale import TASKS, Scale, dictionary
from task_scale_study import questions


def measurements():
    samples, _, _, _ = gap.prepare(include_reserve=False)
    with tempfile.TemporaryDirectory() as work:
        folders = gap.lab.build(Path(work), samples, {})
        for lang in ("python", "kotlin"):
            target = samples[lang, "shipping"]
            if len(target.versions) != 16:
                raise ValueError("Изменился состав учебных программ")
            for key, files in target.versions.items():
                revision = gap.project.describe("shipping", {p: lang for p in sorted(files)}, files)[1]
                # Поиск, контроль и независимая от выбора пути оценка разделены.
                yield (lang, revision, *(gap.lab.run(folders, "shipping", key, lang, questions(n))
                                         for n in (100, 201, -37)))


def evidence(scopes, row):
    return tuple(Receipt(Trace(s, "open", f"open-{i}"), bit)
                 for i, (s, bit) in enumerate(zip(scopes, row, strict=True)))


def audit(send, model, scopes, result, control, *, copy_only=False):
    # Две копии одного запуска не могут служить независимым контролем.
    graph = {"open": (), "copy": ("open",), "rerun": ()}
    closed = dict(zip(questions(201), control, strict=True))

    def candidates(scope):
        paths = ("copy",) if copy_only else ("copy", "rerun")
        return [Trace(scope, p, f"{p}-{scope.question}") for p in paths]

    def read(trace):
        if trace.source != "rerun":
            raise ValueError("Суд обратился к зависимой копии")
        return Receipt(trace, closed[trace.scope.question])

    return review(send, model, scopes, result, graph, candidates, read)


def fill(route, scopes, data, mask):
    b = Buffer(route, scopes)
    for i, record in enumerate(data):
        if mask & (1 << i) and b.receive(route, record) != "STORED":
            raise ValueError("Не удалось собрать наблюдения")
    return b


def compare(send, model, scopes, data, control, truth, stats):
    """Все 64 набора из шести показаний равновесны только в этом опыте.
    Во всех трёх вариантах недостающее приходит по первому запросу. Скрытый
    контроль всегда отдельный. Один запрос здесь стоит одно показание."""
    route = Route("shipping-example", "phone", "desktop", 1)
    expected = TASKS[model.task](truth)
    # Обычный путь при ответах без потерь. С буфером та же ветвь читает
    # недостающее по запросу, а все уже полученные позиции бесплатны.
    base = model.run(scopes, {r.trace.scope: r for r in data}.get)
    path = {scopes.index(r.trace.scope) for r in base.receipts}
    checks = len(support(model, scopes, base))
    if (base.answer != expected or not checks or
            audit(send, model, scopes, base, control) != ("FIT", checks)):
        raise ValueError("Исходный путь не выдержал контроля")
    for mask in range(64):
        b = fill(route, scopes, data, mask)
        ordered = model.run(scopes, b.read)
        remaining = sum(not mask & (1 << i) for i in path)
        if (ordered.status == "READY") != (remaining == 0):
            raise ValueError("Ошибка подсчёта цены исходного пути")

        stats.update(cases=1, complete=int(mask == 63), ordered_ready=int(not remaining),
                     all_requests=6 - mask.bit_count(), ordered_requests=remaining, ordered_checks=checks)
        for policy in ("stable", "adaptive"):
            b = fill(route, scopes, data, mask)
            extra = 0
            while True:
                result, i = b.plan(model, keep_order=policy == "stable")
                if result.status == "READY":
                    break
                if (result.status != "MISSING" or i is None or extra >= 6
                        or b.receive(route, data[i]) != "STORED"):
                    raise ValueError("Нет продвижения")
                extra += 1
            status, cost = audit(send, model, scopes, result, control)
            if status != "FIT" or not cost or result.answer != expected:
                raise ValueError("Контроль не сошёлся")
            if policy == "stable" and (extra > remaining or cost > checks):
                raise ValueError("Сохранение порядка удлинило исходный путь")
            stats[f"{policy}_ready"] += int(not extra)
            stats[f"{policy}_requests"] += extra
            stats[f"{policy}_checks"] += cost
            stats[f"{policy}_lower"] += int(extra + cost < remaining + checks)
            stats[f"{policy}_higher"] += int(extra + cost > remaining + checks)


def faults(send, model, scopes, data, control, truth, stats):
    """При полном комплекте инвертируем одно открытое показание.
    Отдельный отрицательный опыт имитирует такую же ошибку у проверяющего."""
    route = Route("fault", "phone", "desktop", 1)
    expected = TASKS[model.task](truth)
    for i in range(6):
        def flip(row):
            return tuple(value ^ (j == i) for j, value in enumerate(row))

        changed = evidence(scopes, flip([r.value for r in data]))
        result, _ = fill(route, scopes, changed, 63).plan(model)
        wrong = result.answer != expected
        status, _ = audit(send, model, scopes, result, control)
        repeat, _ = audit(send, model, scopes, result, control, copy_only=True)
        same, _ = audit(send, model, scopes, result, flip(control))
        if repeat != "NO_CONTROL" or status not in ("FIT", "VETO") or same != "FIT":
            raise ValueError("Неожиданный вердикт")
        stats.update(cases=1, wrong=int(wrong), caught=int(wrong and status == "VETO"),
                     veto_right=int(not wrong and status == "VETO"),
                     copy_deferred=int(repeat == "NO_CONTROL"),
                     common_error_passed=int(wrong and same == "FIT"))


def experiment(send, samples):
    models = {name: Scale(dictionary(), name) for name in TASKS}
    results = {}
    seen = set()
    for lang, revision, observed, control, truth in samples:
        if (lang, revision) in seen:
            raise ValueError("Повтор исходной программы")
        seen.add((lang, revision))
        series = results.setdefault(lang, {k: Counter() for k in (*TASKS, "errors")})
        scopes = tuple(Scope("shipping", revision, q) for q in questions(100))
        data = evidence(scopes, observed)
        for name, model in models.items():
            compare(send, model, scopes, data, control, truth, series[name])
            faults(send, model, scopes, data, control, truth, series["errors"])
    if Counter(lang for lang, _ in seen) != {"kotlin": 16, "python": 16}:
        raise ValueError("Неполная серия")
    return results


if __name__ == "__main__":
    samples = list(measurements())
    with engine() as send:
        print(json.dumps(experiment(send, samples), indent=2))
