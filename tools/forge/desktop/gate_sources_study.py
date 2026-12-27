"""Опыт D02. Два разных решения — принять ответ и записать новый эталон.
Только учебные примеры P06 и отдельные каталоги для каждой проверки Кольца.
"""
from collections import Counter
from itertools import combinations, permutations
import json
from pathlib import Path
import tempfile

from gate_brief import narrow_order
from gate_buffer import Route
from gate_study import audit, evidence, fill
from mixed import read_controls
from research_gap import engine
from source_check import Receipt, Trace
from task_lessons import Ring
from task_review import review
from task_scale import Scale, TASKS, dictionary
from task_scale_study import questions
from task_transfer import Case, projects


def switch(row, i):
    return tuple(value ^ (j == i) for j, value in enumerate(row))


def paths(relation):
    # Ровно в одном варианте сообщаем о связи. Отсутствие сведений
    # отличается от явно объявленных разных корней.
    if relation == "shared":
        return {"execution": ("origin",), "check": ("origin",), "origin": (), "repeat": ()}
    if relation == "unknown":
        return {"execution": (), "repeat": ()}
    if relation == "separate":
        return {"execution": (), "check": (), "repeat": ()}
    raise ValueError("Неизвестный вариант происхождения")


def control(values):
    rows = questions(201)

    def candidates(scope):
        return [Trace(scope, "check", f"check-{rows.index(scope.question)}")]

    def read(trace):
        return Receipt(trace, values[rows.index(trace.scope.question)])
    return candidates, read


def challenge_lesson(send, language, case, checks, replay, seed, base, wide, mode, *, guard=None):
    # Прячем одну форму из исходной библиотеки. В каждой пробе это ровно
    # тот кандидат, который предложит открытое наблюдение. В текущей задаче
    # полный словарь расширен только для доставки, как в task_transfer.
    result = wide.run(case.scopes, case.read)
    graph = paths(mode if mode in ("shared", "unknown") else "separate")

    def repeat(scope):
        i = case.scopes.index(scope)
        return Receipt(Trace(scope, "repeat", f"repeat-{i}"), replay[i])

    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        (root / ".stand").mkdir()
        ring = Ring(root, language, seed - {case.row[:3]}, seed)
        decision = guard(case, result, graph) if guard is not None else "PASS"
        outcome = (ring.close(send, base, wide, case.scopes, result, graph, *control(checks), repeat)
                   if decision == "PASS" else decision)
        new = Ring(root, language, seed - {case.row[:3]}, seed).snapshot()
        if bool(new.forms) != (outcome in ("saved", "refuted")) or new.forms - {case.row[:3]}:
            raise ValueError("Снимок и решение Кольца расходятся")
        return outcome, case.row[:3] in new.forms


def requirements(send, cases, model, route):
    """Что программа делает и чего требует учебный заказ. Возвращаем
    только число совместимых вариантов. Скрытые тесты сюда не передаются."""
    examples = read_controls(Path(__file__).parent / "shipping" / "tests.json")
    positions = questions(100)
    declared = {}
    for fn, args, expected in examples:
        index = positions.index((fn, tuple(args)))
        if index in declared or type(expected) is not bool:
            raise ValueError("Повтор или неверный ответ в примерах заказа")
        declared[index] = expected
    if not {1, 4} <= declared.keys():
        raise ValueError("Нужны оба примера на границе")

    profiles = []
    for case, control_row, replay_row, _ in cases:
        view = fill(route, case.scopes, evidence(case.scopes, case.row), 63)
        result, _ = view.plan(model)
        if (result.status != "READY" or result.answer != replay_row
                or audit(send, model, case.scopes, result, control_row) != ("FIT", 6)):
            raise ValueError("Измерения не согласованы")
        profiles.append(result.answer)

    def compatible(removed):
        return sum(all(row[i] == declared[i] for i in declared.keys() - removed)
                   for row in profiles)

    auto = Counter()
    for size in range(len(declared) + 1):
        for subset in combinations(declared, size):
            expected = tuple(row for row in profiles if all(row[i] == declared[i] for i in subset))
            auto.update(subsets=1, unique=int(len(expected) == 1), unresolved=int(len(expected) > 1))
            reference = None
            for order in permutations(subset):
                result, path = narrow_order(profiles, order, declared.__getitem__)
                if result != expected or (reference is not None and path != reference):
                    raise ValueError("Порядок примеров изменил решение")
                reference = path
                auto.update(orders=1)
    remaining = tuple(row for row in profiles
                      if all(row[i] == declared[i] for i in declared.keys() - {1, 4}))
    # Даём все адреса. Уточнения должны найтись без подсказки их номеров.
    _, path = narrow_order(remaining, declared, declared.__getitem__)
    return dict(observed=len(profiles), without_equal=compatible({1, 4}),
                with_delivery=compatible({4}), with_bonus=compatible({1}),
                all_examples=compatible(set()), examples=len(declared),
                automatic=auto, from_four=path)


def run(send, language, seed, cases):
    totals, lessons = Counter(), {}
    full = {task: Scale(dictionary(), task) for task in TASKS}
    base = {s: Scale(dictionary(seed - {s}, seed), "profile") for s in seed}
    wide = Scale(dictionary(None, seed), "profile")
    route = Route("prior", "phone", "pc", 1)
    for original, checks, repeated, truth in cases:
        scopes = original.scopes
        for i in range(6):
            row, shared = switch(original.row, i), switch(checks, i)
            b = fill(route, scopes, evidence(scopes, row), 63)
            for name, model in full.items():
                totals["probes"] += 1
                result, _ = b.plan(model)
                if result.answer == TASKS[name](truth):
                    continue
                totals["wrong"] += 1
                known = row[:3] in seed and row[3:] in seed
                totals["known_shape" if known else "outside_seed"] += 1
                # Тот же Суд и тот же словарь, что в gate_study. Меняем
                # только происхождение, не значения. Открытый источник здесь open.
                for relation in ("shared", "unknown", "separate"):
                    graph = paths(relation)
                    graph["open"] = graph.pop("execution")
                    status, _ = review(send, model, scopes, result, graph, *control(shared))
                    totals[f"{relation}_{status}"] += 1
                status, _ = audit(send, model, scopes, result, checks)
                totals[f"clean_{status}"] += 1

        # Равенство на пороге легко перепутать. Меняем > на поведение >=
        # или наоборот и так же для <. Получается другой допустимый эталон.
        damaged = Case(scopes[0].revision, switch(original.row, 1))
        for mode in ("clean", "shared", "unknown", "clean_replay", "all_wrong"):
            case = original if mode == "clean" else damaged
            check = checks if mode == "clean" else switch(checks, 1)
            replay = switch(repeated, 1) if mode == "all_wrong" else repeated
            outcome, stored = challenge_lesson(send, language, case, check, replay, seed,
                                               base[case.row[:3]], wide, mode)
            lessons.setdefault(mode, Counter()).update(cases=1, **{outcome: 1}, stored=int(stored),
                                                       wrong_saved=int(stored and case.row[:3] != truth[:3]))
    return {"answers": totals, "lessons": lessons,
            "requirements": requirements(send, cases, full["profile"], route)}


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as root, engine() as send:
        print(json.dumps({lang: run(send, lang, seed, cases)
                          for lang, seed, cases in projects(Path(root))}, indent=2))
