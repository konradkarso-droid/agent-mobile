"""P05. Парные прогоны на одном стенде. У каждой задачи своя копия исходных уроков."""

import argparse
from collections import Counter
import json
from pathlib import Path
import tempfile
from time import perf_counter_ns

import compare_lessons
import lesson_audit
import project
import project_lessons
import self_check


def calculation(language, name, rows, *, local=True):
    # Вынесенный результат меняет вид выражения для самопроверки F33.
    # Ожидания заданы в заказе, в том числе для двух разных целей на одних входах.
    helper = name + "_base"
    if language == "python":
        body = "amount - c" if local else f"{helper}(a, b) - c"
        prefix = f"    amount = {helper}(a, b)\n" if local else ""
        files = {"units.py": f"def {helper}(a: int, b: int) -> int: return a // b",
                 "order.py": f"from units import {helper}\ndef {name}(a: int, b: int, c: int) -> int:\n"
                             f"{prefix}    return {body}"}
    else:
        body = (f"{{\n    val amount = {helper}(a, b)\n    return amount - c\n}}" if local
                else f"= {helper}(a, b) - c")
        files = {"Units.kt": f"fun {helper}(a: Int, b: Int): Int = a / b",
                 "Order.kt": f"fun {name}(a: Int, b: Int, c: Int): Int {body}"}
    examples = [[name, [a,b,c], expected] for a,b,c,expected in rows]
    return dict(name=name, files=files, public=examples[:-1], control=examples[-1:])


def sources(language):
    yield calculation(language, "delivery", [(12,3,2,38), (24,4,3,99), (11,2,3,25)])
    yield calculation(language, "price", [(10,4,2,42), (15,2,3,33), (9,3,1,28)])


def targets(language):
    # Две допустимые постановки задачи на одном снимке. Они различаются
    # только независимым контролем. Контроль проверяет, но не выбирает правку.
    shared = [(12,3,12,48), (6,2,6,18)]
    yield "area_plus", calculation(language, "drawing", shared + [(18,3,4,58)])
    yield "scale", calculation(language, "drawing", shared + [(18,3,4,24)])
    yield "invoice", calculation(language, "invoice", [(18,3,4,58), (20,4,2,82), (14,2,3,31)])
    yield "direct", calculation(language, "drawing", shared + [(18,3,4,58)], local=False)
    yield "scale_example", calculation(language, "drawing", shared + [(12,3,13,52), (18,3,4,24)])
    for name in ("expenses", "shipping", "ledger"):
        folder = project.HERE / name
        _, _, data, _ = project.read_snapshot(folder / language / "project.json")
        yield name, dict(name=name, files={path: raw.decode() for path, raw in data.items()},
                         public=json.loads((folder / "tests.json").read_bytes()),
                         control=json.loads((folder / "controls.json").read_bytes()))
    if language == "python":
        original = self_check.snapshot()
        yield "linked", lesson_audit.linked_case(original)
        if original != self_check.snapshot():
            raise ValueError("Снимок Кузницы изменился")


def workspace(stand, folder):
    # Ни одна память рабочего стенда не импортируется и не обновляется.
    home = folder / ".stand"
    home.mkdir(parents=True)
    (home / "Sandbox").symlink_to(stand.resolve() / ".stand/Sandbox", target_is_directory=True)
    return folder


def run(root, language, case, role, *, self_correct=True):
    start = perf_counter_ns()
    report = compare_lessons.run_project(root, root, role=role, language=language, group="audit",
                                         self_correct=self_correct, **case)
    elapsed = (perf_counter_ns() - start) // 1_000_000
    if report["status"] not in ("verified", "control_failed", "no_progress", "limit",
                                "needs_example", "no_failure") or type(report.get("trials")) is not int:
        raise RuntimeError(f'{language} {case["name"]} {role or "plain"} — нет замера ({report["status"]})')
    return report, elapsed


def summary(pairs):
    counts = Counter(row["outcome"] for row in pairs.values())

    def totals(field, rows):
        return [sum(row[field][i] for row in rows) for i in (0,1)]

    same = [row for row in pairs.values() if row["outcome"] == "same"]
    return dict(outcomes={key: counts[key] for key in ("same","different","gained","lost","stopped")},
                issued=[sum(row["status"][i] == "verified" for row in pairs.values()) for i in (0,1)],
                trials=totals("trials", pairs.values()), same_trials=totals("trials", same),
                elapsed_ms=totals("elapsed_ms", pairs.values()), same_ms=totals("elapsed_ms", same),
                used=sum(row["open_match"] is not None for row in pairs.values()),
                refuted=sum(row["refuted"] for row in pairs.values()))


def cascade(stand, root, language, cases, filename, snapshot):
    # Только здесь оставляем след первого заказа для следующего. Вторая
    # задача всегда идёт с самопроверкой. Различаться может лишь её память.
    result = {}
    for mode in ("without_review", "with_review", "passing_row"):
        folder = workspace(stand, root / "cascade" / mode)
        memory = folder / ".stand" / filename
        memory.write_bytes(snapshot)
        case = cases["scale"]
        if mode == "passing_row":
            # Обе правки и исходник уже дают ноль. Эта строка не решает спор.
            case = dict(case, public=[*case["public"], [case["name"], [0,1,0], 0]])
        first, _ = run(folder, language, case, "consult", self_correct=mode != "without_review")
        changed = memory.read_bytes() != snapshot
        # Между заказами передаём только книгу уроков, без точной
        # памяти пар и журнала функций первого проекта.
        next_root = workspace(stand, root / "next" / mode)
        (next_root / ".stand" / filename).write_bytes(memory.read_bytes())
        second, _ = run(next_root, language, cases["invoice"], "consult")
        result[mode] = dict(status=[first["status"], second["status"]],
                            trials=[first["trials"], second["trials"]], changed=changed,
                            refuted=first.get("lesson_write") == "refuted",
                            next_decision=second.get("lesson_decision"))
    return result


def audit(stand, language):
    if language not in ("python", "kotlin"):
        raise ValueError("Неизвестный язык")
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        seed = workspace(stand, root / "seed")
        setup = dict(trials=0, elapsed_ms=0)
        for case in sources(language):
            result, elapsed = run(seed, language, case, "teach")
            if result["status"] != "verified" or result.get("lesson_write") != "saved":
                raise RuntimeError("Урок не подтверждён")
            setup["trials"] += result["trials"]
            setup["elapsed_ms"] += elapsed

        section = project_lessons.scope("audit", language)
        book = project_lessons.Book(seed, section)
        rows = book.access()
        if (len(rows) != 2 or len({r[1] for r in rows}) != 2 or not all(r[4] for r in rows)
                or rows[0][2:4] != rows[1][2:4]):
            raise RuntimeError("Нет двух независимых источников")
        snapshot = (book.home / book.file).read_bytes()
        cases = dict(targets(language))
        pairs = {}
        for index, (tag, case) in enumerate(cases.items()):
            # Прогрев может повлиять на время. Чередуем порядок. В отчёте
            # первым всегда идёт обычный режим, вторым — с доступом к урокам.
            order = ("consult", None) if index % 2 else (None, "consult")
            results, elapsed = {}, {}
            for role in order:
                copy = workspace(stand, root / tag / (role or "plain"))
                if role:
                    (copy / ".stand" / book.file).write_bytes(snapshot)
                results[role], elapsed[role] = run(copy, language, case, role)
            pair = lesson_audit.comparison(results[None], results["consult"])
            pair["elapsed_ms"] = [elapsed[None], elapsed["consult"]]
            pair["first"] = order[0] or "plain"
            pairs[tag] = pair
        sequence = cascade(stand, root, language, cases, book.file, snapshot)
        return dict(language=language, setup=setup, summary=summary(pairs), pairs=pairs, cascade=sequence)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    print(json.dumps(audit(**vars(parser.parse_args())), ensure_ascii=False, indent=2))
