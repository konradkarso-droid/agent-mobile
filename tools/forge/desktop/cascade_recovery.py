"""P05. Как ограничить последствия одного опровержения в учебной книге."""

import argparse
import json
from pathlib import Path
import tempfile

import cascade_observer
import project_lessons
import transfer_audit as bench


def classify(language, name, files, public):
    """Решение до проб. Здесь нет контроля, пути проекта и его истории."""
    if files != bench.calculation(language, name, [])["files"]:
        return "unknown"
    return cascade_observer.forecast(name, public, False).state


def replay(stand, root, language, cases, damaged, record, snapshot):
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
    restored = path.read_bytes()

    # Отдельные повторения исходного спора, обратного требования и заказа
    # с однозначным выбором. Внутри каждой тройки режим досок одинаков.
    decisions = {}
    for tag in ("scale", "area_plus", "invoice"):
        case = cases[tag]
        state = classify(language, case["name"], case["files"], case["public"])
        decisions[tag] = dict(state=state, restore=state == "pair")
    results = {}
    for mode, review in (("review", True), ("stress", False)):
        results[mode] = {}
        for tag, decision in decisions.items():
            runs = {}
            scoped = restored if decision["restore"] else damaged
            for variant, data in (("keep", damaged), ("remove", restored), ("scoped", scoped)):
                folder = bench.workspace(stand, root / mode / tag / variant)
                (folder / ".stand" / book.file).write_bytes(data)
                answer, _ = bench.run(folder, language, cases[tag], "consult", self_correct=review)
                runs[variant] = dict(status=answer["status"], trials=answer["trials"],
                                     decision=answer.get("lesson_decision"),
                                     refuted=answer.get("lesson_write") == "refuted")
            results[mode][tag] = runs
    return dict(decisions=decisions, results=results)


def experiment(stand, language):
    if language not in ("python", "kotlin"):
        raise ValueError("Неизвестный язык")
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
        report = replay(stand, root, language, cases, damaged, first["lesson_id"], snapshot)
        if path.read_bytes() != damaged:
            raise RuntimeError("Изменилась исходная книга опыта")
        return dict(language=language, **report)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    print(json.dumps(experiment(**vars(parser.parse_args())), ensure_ascii=False, indent=2))
