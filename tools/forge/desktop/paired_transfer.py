"""P05. Парный замер на отдельном заказе F33 без изменения рабочей памяти."""

import argparse
import json
from pathlib import Path
import subprocess
import tempfile

import cascade_library
import lesson_audit
import project_lessons
import repair_project
import transfer_audit


MEASURED = {"verified", "control_failed", "no_progress", "limit", "needs_example", "no_failure"}


def compare(first, second):
    pair = lesson_audit.comparison(first, second)
    # Ни вопрос, ни отказ контроля не считаются дешёвым решением.
    return dict(outcome=pair["outcome"], status=pair["status"], trials=pair["trials"],
                saved=first["trials"] - second["trials"] if pair["outcome"] == "same" else None,
                decision=pair["decision"], refuted=pair["refuted"], open_match=pair["open_match"])


def audit(manifest, tests, controls, *, stand, group, library=None, refutation=None, confirm=None,
          allowed=lambda: True):
    if not allowed():
        return dict(status="revoked")
    paths = manifest, tests, controls
    _, files, sources, revision, public, control, identity = repair_project.read(*paths)
    language = next(iter(files.values()))
    section = project_lessons.scope(group, language)
    lessons = project_lessons.Lessons(stand, section, manifest, sources)
    rows = lessons.book.access()
    if not lessons.available or not rows:
        raise ValueError("Нужна отдельная непустая книга")
    if any(row[0] == lessons.owner or row[1] == lessons.content for row in rows):
        raise ValueError("Проект уже участвовал в обучении или опровержении")
    # Все режимы назначаются до первой пробы. Контроль не может выбрать
    # ни третий прогон, ни запись, которую в нём временно исключаем.
    modes = ["plain", "consult"]
    if refutation is not None:
        if not any(not row[4] and project_lessons.digest(row) == refutation for row in rows):
            raise ValueError("Нет указанного опровержения")
        modes.append("without_refutation")

    def read_library():
        if library is None:
            return {}
        return {form: cascade_library.Library(library, language, form=form).initial
                for form in cascade_library.FORMS}

    banks = read_library()
    plan = repair_project.fingerprint(["P05-paired-1", identity, str(stand.resolve()), section, rows,
                                       str(library.resolve()) if library else None, banks, refutation])
    if confirm is None:
        return dict(status="planned", plan=plan, language=language, revision=revision, modes=modes,
                    files=len(files), tests=len(public), controls=len(control), lessons=len(rows),
                    observe=library is not None, trial_limit_per_run=repair_project.TRIALS)
    if confirm != plan:
        return dict(status="stale")

    def unchanged():
        return (repair_project.read(*paths)[-1] == identity and lessons.book.access() == rows
                and read_library() == banks)

    results = {}
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        if root.resolve().is_relative_to(manifest.parent.resolve()):
            raise ValueError("Нужен временный каталог вне проекта")
        for mode in modes:
            if not allowed():
                return dict(status="revoked")
            folder = transfer_audit.workspace(stand, root / mode)
            options = {}
            if mode != "plain":
                options["consult"] = group
                book = project_lessons.Book(folder, section)
                (book.home / book.file).write_text(json.dumps(rows))
                if mode == "without_refutation" and book.access(forget=refutation) != "forgotten":
                    raise RuntimeError("Не удалось подготовить копию")
                if mode == "consult" and banks:
                    for form, entries in banks.items():
                        copy = cascade_library.Library(folder, language, form=form)
                        copy.rows = entries
                        copy.commit()
                    options["cascade_library"] = folder
            # Передаём исходный путь, чтобы F33 сохранил привязку урока
            # к проекту. Архив и все записи F33 остаются во временной папке.
            preview = repair_project.repair(*paths, **options)
            if not unchanged() or preview.get("status") != "planned" or preview["revision"] != revision:
                return dict(status="stale")
            report = repair_project.repair(*paths, **options, stand=folder, out=folder,
                                           confirm=preview["plan"], allowed=allowed)
            if not allowed() or report["status"] == "revoked":
                return dict(status="revoked")
            if not unchanged() or report["status"] == "stale":
                return dict(status="stale")
            if report["status"] not in MEASURED:
                return dict(status="unscored", mode=mode, reason=report["status"])
            if (folder / "result.zip").exists() != (report["status"] == "verified"):
                raise RuntimeError("Выдача не соответствует результату")
            results[mode] = report

    consult = results["consult"]
    result = dict(status="measured", language=language, transfer=compare(results["plain"], consult))
    if "cascade_advice" in consult:
        result["advice"] = consult["cascade_advice"]
    if refutation is not None:
        result["without_refutation"] = compare(consult, results["without_refutation"])
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ("manifest", "tests", "controls"):
        parser.add_argument(name, type=Path)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--group", required=True)
    parser.add_argument("--library", type=Path)
    parser.add_argument("--refutation", help="Номер опровержения для третьего прогона в копии")
    parser.add_argument("--confirm", help="Отпечаток согласованного замера")
    try:
        report = audit(**vars(parser.parse_args()))
    except (OSError, ValueError, RuntimeError, subprocess.TimeoutExpired, RecursionError):
        report = dict(status="unscored", reason="check_inputs_or_stand")
    print(json.dumps(report, ensure_ascii=False))
    return 0 if report["status"] in ("planned", "measured") else 1


if __name__ == "__main__":
    raise SystemExit(main())
