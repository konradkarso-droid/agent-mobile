"""Опыт D02 на учебном проекте shipping. Один набор показаний подаём
в общий буфер и в два вида вложенных буферов. Ждать недостающую проверку
и не знать историю уже пришедшей проверки — разные случаи.
"""
from collections import Counter
from dataclasses import replace
import json
from pathlib import Path
import tempfile

from gate_buffer import Route
from gate_nested import Nested, Proof
from gate_study import fill
from research_gap import engine
from source_check import Receipt, Trace
from task_review import review, witness
from task_scale import Scale, TASKS, dictionary
from task_transfer import projects


def sources():
    return {f"{path}-{branch}": () for branch in range(2)
            for path in ("input", "check", "repeat")}


def proofs(scopes, data, checks, replay):
    def row(s, i, name, values):
        return Receipt(Trace(s, f"{name}-{i // 3}", f"{name}-{i}"), values[i])

    return tuple(Proof(row(s, i, "input", data), row(witness(s), i, "check", checks),
                       row(s, i, "repeat", replay)) for i, s in enumerate(scopes))


def collect(route, scopes, rows, graph, mask):
    tree = Nested(route, scopes, graph)
    for i, s in enumerate(scopes):
        if mask & (1 << i) and tree.receive(route, s, rows[i]) != "STORED":
            raise ValueError("Не удалось собрать ветвь")
    return tree


def examine(send, model, tree, result):
    # Суд читает эти же квитанции контроля. Выдавать их за новые
    # независимые измерения после проверки происхождения нельзя.
    closed = {p.control.trace.scope: p.control
              for branch in tree.children for p in branch.export(whole=False)}
    return review(send, model, tree.scopes, result, tree.graph,
                  lambda s: [closed[s].trace], lambda t: closed[t.scope])


def cross_branch(send, model, route, scopes, rows, truth, stats):
    """По очереди связываем одну позицию с соседней ветвью. Проверяющему
    доступны предложения для всех шести позиций. Значения скрыты до выбора."""
    spares = {p.control.trace.scope: replace(p.control, trace=replace(p.control.trace, packet=f"new-{i}"))
              for i, p in enumerate(rows)}

    def alternatives(scope):
        return Trace(scope, "indirect", "another-copy"), spares[scope].trace

    def no_read(_):
        raise ValueError("Копия или повтор не должны вызывать новое чтение")

    for i, slot in enumerate(rows):
        graph = sources()
        graph.update({"indirect": ("summary",), "summary": (f"input-{1 - i // 3}",)})
        expected = spares[slot.control.trace.scope]
        requested = []

        def read(trace):
            requested.append(trace)
            return spares[trace.scope]

        for damage in (False, True):
            # Сводка совпадает с локальными ответами. Во второй серии
            # и исходное чтение, и повтор в этой позиции одинаково испорчены.
            value = slot.original.value ^ damage
            dependent = Trace(slot.control.trace.scope, "indirect", "via-summary")
            initial = list(rows)
            initial[i] = Proof(replace(slot.original, value=value), Receipt(dependent, value),
                               replace(slot.repeat, value=value))
            if not damage:
                clean = initial
            tree = collect(route, scopes, initial, graph, 63)
            if not all(len(b.export(whole=True)) == 3 for b in tree.children):
                raise ValueError("Не воспроизведён конфликт между ветвями")
            result, _ = tree.plan(model)
            if result.status != "NO_CONTROL" or result.answer is not None:
                raise ValueError("Верхний уровень потерял происхождение")
            requested.clear()
            state = tree.recheck_one(alternatives, read)
            if requested != [expected.trace]:
                raise ValueError("Проверена другая позиция или сделано лишнее чтение")
            result, _ = tree.plan(model)
            if damage:
                if (state != "VETO" or result.status != "VETO" or result.answer is not None
                        or tree.recheck_one(alternatives, no_read) != "VETO"):
                    raise ValueError("Замена не должна маскировать разногласие")
                stats.update(damaged_veto=1)
            else:
                if (state != "RECHECKED" or result.answer != truth
                        or examine(send, model, tree, result) != ("FIT", 6)):
                    raise ValueError("После замены требуется полная сверка")
                stats.update(recovered=1)
            stats.update(both_complete=1, blocked=1, additional=len(requested))

        # Ничего, кроме пересказа, нет. Даже правильный ответ остаётся открытым.
        missing = collect(route, scopes, clean, graph, 63)
        def copies(scope):
            return alternatives(scope)[:1]

        if (missing.recheck_one(copies, no_read) != "NO_CONTROL"
                or missing.plan(model)[0].answer is not None):
            raise ValueError("Пересказ ошибочно принят")
        stats.update(no_alternative=1)


def compare(send, cases):
    models = {k: Scale(dictionary(), k) for k in TASKS}
    metrics = {k: Counter() for k in (*TASKS, "cross_branch")}
    route = Route("shipping", "phone", "pc", 1)
    for case, control, repeated, truth in cases:
        scopes = case.scopes
        rows = proofs(scopes, case.row, control, repeated)
        for mask in range(64):
            shared = fill(route, scopes, [p.original for p in rows], mask)
            tree = collect(route, scopes, rows, sources(), mask)
            for name, model in models.items():
                flat, missing = shared.plan(model)
                rigid, _ = tree.plan(model, whole=True)
                flexible, next_slot = tree.plan(model)
                if (flat, missing) != (flexible, next_slot):
                    raise ValueError("При сборке потеряно показание")
                if rigid.status == "READY" and (flat.status != "READY" or flat.answer != rigid.answer):
                    raise ValueError("Разные ответы на один вопрос")
                stats = metrics[name]
                stats.update(total=1, flat=int(flat.status == "READY"),
                             rigid=int(rigid.status == "READY"), nested=int(flexible.status == "READY"))
                if flexible.status == "READY":
                    verdict, n = examine(send, model, tree, flexible)
                    if verdict != "FIT" or n == 0 or flexible.answer != TASKS[name](truth):
                        raise ValueError("Неподтверждённое решение")
                    stats.update(approved=1, checks=n)
                if name == "profile" and (flexible.status == "READY") != (mask == 63):
                    raise ValueError("Нарушена полнота профиля")

        cross_branch(send, models["profile"], route, scopes, rows, truth, metrics["cross_branch"])
    return metrics


if __name__ == "__main__":
    with tempfile.TemporaryDirectory() as work, engine() as send:
        print(json.dumps({lang: compare(send, cases)
                          for lang, _, cases in projects(Path(work))}, indent=2))
