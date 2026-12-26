"""F33/P05. Опыт с переносом между функциями с разными ролями входов.

В опыте урок предлагает именно парную правку. Сопоставляем два известных
шаблона до запуска на копии. В боевой выбор и книгу владельца не входим.
"""
import argparse
import json
from pathlib import Path
import tempfile
from time import perf_counter_ns

import cascade_advice
import cascade_observer
import holdout
import project_lessons
import repair_project
import transfer_audit as bench


def layout(language, name, files, public):
    """Роли приходят из AST и PSI, не из совпадения чисел на примерах."""
    # Тот же порядок, что у снимка проекта. Позиции ответов анализатора зависят от него.
    raw = {path: files[path].encode() for path in sorted(files)}
    functions, routes = repair_project.analyze(language, raw, public)
    if not public:
        return None
    repair_project.focus(language, raw, functions, routes, set(range(len(public))))
    if name not in functions or len(functions) != 2:
        return None
    child, = functions.keys() - {name}
    shape = cascade_advice.shape(functions, raw, name, child, shared=True)
    if not shape:
        return None
    roles = tuple(shape[1])
    # Стенд знает только целое частное, вынесенное в локальную переменную.
    # Не экстраполируем формулы на произвольное тело с тем же списком операций.
    template = holdout.linked_case if roles[0] == roles[2] else bench.calculation
    if files != template(language, name, [])["files"]:
        return None
    return roles


def decide(sources, roles, name, public):
    """Нет ни закрытых входов, ни исхода проверки целевого заказа."""
    if not sources or None in sources or len(set(sources)) != 1 or roles is None:
        return "unknown"
    if any(len(args) != 3 for _, args, _ in public):
        return "unknown"
    rows = [[target, [args[i] for i in roles], expected] for target, args, expected in public]
    state = cascade_observer.forecast(name, rows, False).state
    if state == "both":
        return "review" if roles == sources[0] else "isolate_review"
    if state == "pair":
        return "consult"
    if state == "single":
        return "isolate"
    return "unknown"


def jobs(language):
    for key, task in holdout.linked_cases(language):
        if key != "next":
            yield key, task
    # В этих двух заказах дополнительная открытая строка различает версии.
    for key, number, expected in (("one", 36, 108), ("two", 60, 72)):
        yield key, holdout.linked_case(language, "cartons", [
            (12, 3, 7, 48), (6, 2, 9, 18), (12, 4, 7, number), (18, 3, 4, expected)])
    yield "same", dict(holdout.cases(language))["next"]


def experiment(stand, language, *, cost=False):
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        seed = bench.workspace(stand, root / "seed")
        layouts = []
        for source in bench.sources(language):
            layouts.append(layout(language, source["name"], source["files"], source["public"]))
            report, _ = bench.run(seed, language, source, "teach")
            if report["status"] != "verified" or report.get("lesson_write") != "saved":
                raise RuntimeError("Источник не подтверждён")
        book = project_lessons.Book(seed, project_lessons.scope("audit", language))
        path = book.home / book.file
        original = path.read_bytes()
        following = bench.calculation(language, "freight", [
            (42, 3, 6, 132), (25, 4, 5, 105), (32, 3, 7, 103)])

        def run(label, task, snapshot, consult, review, reserve=False):
            folder = bench.workspace(stand, root / label)
            saved = folder / ".stand" / book.file
            saved.write_bytes(snapshot)
            result, elapsed = bench.run(folder, language, task, "consult" if consult else None,
                                        self_correct=review, reserve_single=reserve)
            return result, elapsed, saved.read_bytes()

        reference, _, _ = run("reference", following, original, True, True)
        if reference["status"] != "verified" or reference.get("lesson_decision") != "supported":
            raise RuntimeError("Нет независимого эталона второго заказа")
        rows = {}
        for number, (key, case) in enumerate(jobs(language)):
            modes = ("hint", "guard")
            if cost:
                # Меняем очерёдность сравниваемых режимов между заказами.
                modes = ("hint", "guard", "reuse") if number % 2 == 0 else ("reuse", "guard", "hint")
            baseline = None
            for mode in modes:
                guarded = mode != "hint"
                label = key + "-" + mode
                with repair_project.analysis_pass(reuse=mode == "reuse") as analysis:
                    start = perf_counter_ns()
                    action = "hint"
                    if guarded:
                        roles = layout(language, case["name"], case["files"], case["public"])
                        action = decide(layouts, roles, case["name"], case["public"])
                    forecast_ms = (perf_counter_ns() - start) // 1_000_000 if guarded else 0
                    consult = action in ("hint", "consult", "review")
                    review = guarded and action != "consult"
                    reserve = action == "isolate"
                    first, t1, snapshot = run(label, case, original, consult, review, reserve)
                if not consult and snapshot != original:
                    raise RuntimeError("Изолированный заказ изменил урок")
                # Второй заказ всегда с чистым разбором. Через границу
                # эксперимента переходит только своя копия уроков.
                second, t2, _ = run(label + "-next", following, snapshot, True, True)
                if second["status"] == "verified" and second["result"] != reference["result"]:
                    raise RuntimeError("Расхождение на втором заказе")
                row = dict(action=action, status=[first["status"], second["status"]],
                           trials=[first["trials"], second["trials"]],
                           changed=snapshot != original, next_decision=second.get("lesson_decision"),
                           reserved=first.get("reserved_trial"))
                if guarded:
                    identity = (row, first.get("result"), second.get("result"), snapshot)
                    if baseline is not None and baseline != identity:
                        raise RuntimeError("Повторный разбор изменил решение, опыт или число проб")
                    baseline = identity
                rows[label] = dict(row, elapsed_ms=[t1, t2], forecast_ms=forecast_ms)
                if cost:
                    rows[label].update(analysis=analysis, total_ms=forecast_ms + t1 + t2)
        if path.read_bytes() != original:
            raise RuntimeError("Изменены исходные уроки")
        return rows


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    parser.add_argument("--cost", action="store_true", help="Сравнить время и число повторных разборов")
    print(json.dumps(experiment(**vars(parser.parse_args())), indent=2))
