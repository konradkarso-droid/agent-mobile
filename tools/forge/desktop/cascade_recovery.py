"""P05. Как ограничить последствия одного опровержения в учебной книге."""

import argparse
import json
from pathlib import Path
import tempfile

import cascade_library
import cascade_observer
import lesson_audit
import project_lessons
import transfer_audit as bench


def classify(language, name, files, public):
    """Решение до проб. Здесь нет контроля, пути проекта и его истории."""
    if files != bench.calculation(language, name, [])["files"]:
        return "unknown"
    return cascade_observer.forecast(name, public, False).state


def transfer_test(language, library, run_copy):
    # Две новые задачи никогда не становятся источниками уроков.
    # Зафиксируем оба решения до первого обращения к исполнителю.
    held = {
        "charge": bench.calculation(language, "charge", [(36,6,5,221), (16,2,3,35), (12,4,2,50)]),
        "length": bench.calculation(language, "length", [(8,4,32,64), (12,4,24,72), (20,4,3,15)]),
    }
    report = {}
    for tag, case in held.items():
        state = classify(language, case["name"], case["files"], case["public"])
        report[tag] = dict(state=state,
                           before=cascade_library.advise(library.initial, state, case["public"]),
                           advice=cascade_library.advise(library.rows, state, case["public"]))
    for tag, case in held.items():
        # При воздержании сохраняем опровержение и встречную проверку.
        # Пересмотр обязателен и при положительной рекомендации.
        restore = report[tag]["advice"]["action"] == "restore"
        baseline = run_copy(case, "test", tag, "keep", True, False)
        chosen = run_copy(case, "test", tag, "advice", True, restore)
        pair = lesson_audit.comparison(baseline, chosen)
        report[tag].update(status=pair["status"], trials=pair["trials"], outcome=pair["outcome"],
                           decision=pair["decision"], refuted=pair["refuted"])
    return report


def restored_copy(stand, root, language, damaged, record, snapshot):
    section = project_lessons.scope("audit", language)
    # Отзываем ровно одну добавленную запись в отдельной копии. Замена
    # старой записи, иной источник или отсутствие записи прерывают опыт.
    copy = bench.workspace(stand, root / "copy")
    book = project_lessons.Book(copy, section)
    path = book.home / book.file
    path.write_bytes(damaged)
    if not any(not row[4] and project_lessons.digest(row) == record for row in book.access()):
        raise RuntimeError("Нет ожидаемого опровержения")
    if book.access(forget=record) != "forgotten" or path.read_bytes() != snapshot:
        raise RuntimeError("Изменились и другие записи")
    return path.read_bytes()


def replay(stand, root, language, cases, damaged, record, snapshot, *, library=None, series=0):
    restored = restored_copy(stand, root, language, damaged, record, snapshot)

    def run_copy(case, mode, tag, variant, review, restore):
        folder = bench.workspace(stand, root / mode / tag / variant)
        book = project_lessons.Book(folder, project_lessons.scope("audit", language))
        (book.home / book.file).write_bytes(restored if restore else damaged)
        answer, _ = bench.run(folder, language, case, "consult", self_correct=review)
        return answer

    # Отдельные повторения исходного спора, обратного требования и заказа
    # с однозначным выбором. Внутри каждой тройки режим досок одинаков.
    decisions = {}
    for tag in ("scale", "area_plus", "invoice"):
        case = cases[tag]
        state = classify(language, case["name"], case["files"], case["public"])
        decisions[tag] = dict(state=state, restore=state == "pair")
    results = {}
    signals = {}
    for mode, review in (("review", True), ("stress", False)):
        results[mode] = {}
        for tag, decision in decisions.items():
            runs = {}
            measured = {}
            for variant, restore in (("keep", False), ("remove", True), ("scoped", decision["restore"])):
                answer = run_copy(cases[tag], mode, tag, variant, review, restore)
                measured[variant] = answer
                runs[variant] = dict(status=answer["status"], trials=answer["trials"],
                                     decision=answer.get("lesson_decision"),
                                     refuted=answer.get("lesson_write") == "refuted")
            results[mode][tag] = runs
            if library and (mode, decision["state"]) in (("review", "pair"), ("stress", "both")):
                signals[tag] = library.observe(decision["state"], cases[tag]["public"],
                                               measured["keep"], measured["remove"])
    report = dict(decisions=decisions, results=results)
    if library:
        # Каждый номер задаёт новый учебный набор. Повтор номера проверяет
        # воспроизводимость и не увеличивает число голосов.
        a = 21 + 3 * series
        extra = bench.calculation(language, "subtotal", [(a,3,2,a*3+2), (32,4,3,131), (17,2,2,36)])
        state = classify(language, extra["name"], extra["files"], extra["public"])
        left = run_copy(extra, "review", "subtotal", "keep", True, False)
        right = run_copy(extra, "review", "subtotal", "remove", True, True)
        signals["subtotal"] = library.observe(state, extra["public"], left, right)
        report["learning"] = dict(series=series, signals=signals,
                                  counts={k: len(v) for k,v in library.rows.items()},
                                  test=transfer_test(language, library, run_copy))
    return report


def experiment(stand, language, *, library=None, series=0):
    if language not in ("python", "kotlin"):
        raise ValueError("Неизвестный язык")
    if type(series) is not int or not 0 <= series < cascade_library.LIMIT - 1 or (series and library is None):
        raise ValueError("Нужен допустимый номер серии и каталог библиотеки")
    history = cascade_library.Library(library, language) if library is not None else None
    cases = dict(bench.targets(language))
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        seed = bench.workspace(stand, root / "seed")
        book = project_lessons.Book(seed, project_lessons.scope("audit", language))
        path = book.home / book.file
        for source in bench.sources(language):
            result, _ = bench.run(seed, language, source, "teach")
            if result["status"] != "verified" or result.get("lesson_write") != "saved":
                raise RuntimeError("Не подтверждён источник")
        snapshot = path.read_bytes()
        first, _ = bench.run(seed, language, cases["scale"], "consult", self_correct=False)
        if (first["status"] != "control_failed" or first.get("lesson_write") != "refuted"
                or not first.get("lesson_id") or not any(r["reason"] == "lesson" and r["matched"] is True
                                                       for r in first.get("relays", ()))):
            raise RuntimeError("Каскад не воспроизведён")
        damaged = path.read_bytes()
        report = replay(stand, root, language, cases, damaged, first["lesson_id"], snapshot,
                        library=history, series=series)
        if path.read_bytes() != damaged:
            raise RuntimeError("Изменилась исходная книга опыта")
        if history:
            report["learning"]["write"] = history.commit()
        return dict(language=language, **report)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    parser.add_argument("--library", type=Path, help="Существующий каталог учебной библиотеки")
    parser.add_argument("--series", type=int, default=0, help="Номер учебной серии от 0 до 62")
    print(json.dumps(experiment(**vars(parser.parse_args())), ensure_ascii=False, indent=2))
