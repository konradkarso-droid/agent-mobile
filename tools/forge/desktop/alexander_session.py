"""Одна локальная беседа с Кузницей. Вход только из терминала владельца.
Текст определяет черновик. Допуск привязан к плану, снимку и активному терминалу.
Контроль и промежуточные ответы живут в памяти процесса до конца беседы.
"""
import argparse
import hashlib
import json
import os
from pathlib import Path
import re
import sqlite3
import subprocess
import sys
import uuid

import alexander_dialogue
import interface_check
import mixed
import program_build
import project
import run_order
import stand


class Cancelled(Exception):
    pass


def direction(text):
    """Формулировка выбирает только уточнения. При сомнении спрашиваем ещё раз."""
    words = re.findall(r"[а-яёa-z]+", text.casefold())
    if (any(w in {"не", "нет", "стоп", "отмени", "отмена", "если", "нельзя"} for w in words)
            or any(c in text for c in ('«', '»', '"', '`', '://'))):
        raise Cancelled()

    def has(*roots):
        return any(w.startswith(roots) for w in words)
    repair = has("почин", "исправ", "ремонт", "отремонт", "сломал")
    calculate = has("калькулятор", "посчита", "расчёт", "расчет", "счёт", "счет", "вычисли")
    if calculate and repair:
        return None
    if repair:
        return "repair"
    if calculate:
        return "program"
    if has("функци", "строк", "текстов"):
        return "build"
    return None


def read_sources(folder, job):
    if job["mode"] == "program":
        return {}
    if job["mode"] == "build":
        return dict.fromkeys(run_order.FILES, b"")
    _, files = project.selection(run_order.encode(dict(
        project=job["project"], files=job["files"], languages=list(interface_check.LANGUAGES))))
    fd = os.open(folder, os.O_RDONLY | os.O_DIRECTORY)
    try:
        by_lang = {lang: project.read_file(fd, path, 8192) for path, lang in files.items()}
    finally:
        os.close(fd)
    return {path: by_lang[lang] for path, lang in run_order.FILES.items()}


def examples(ask, n, numeric, group):
    rows = []
    # Объявленный предел заказа L01. Пустая строка завершает группу.
    while len(rows) < 16:
        row = ask(f"{group}, пример {len(rows)+1}. " + ("Enter завершает группу." if rows else ""))
        if row == "" and rows:
            break
        if numeric:
            left, sep, right = row.partition("=")
            if not sep:
                raise ValueError("Разделите вход и ответ знаком =")
            args, answer = [int(x) for x in left.split()], int(right)
        else:
            *args, answer = row.split("|")
        if len(args) != n:
            raise ValueError("Число входов отличается от выбранного")
        rows.append([args, answer])
    return rows


def discuss(ask, folder, *, coordinator=None):
    if coordinator is None:
        goal = ask("Что сделать? Могу собрать калькулятор, написать строковую функцию или починить её копию.")
        mode = direction(goal)
        if mode is None:
            mode = direction(ask("Уточни, пожалуйста. Нужен калькулятор, строковая функция или ремонт функции?"))
    else:
        # Инициатор передаёт только выбор инструмента. Условия и согласие получаем здесь.
        mode = coordinator.mode
    if mode not in ("program", "repair", "build"):
        raise ValueError("Не удалось выбрать задачу")
    job = dict(mode=mode, project="local")
    numeric = mode == "program"
    if numeric:
        labels = ask("Какие величины участвуют? Назови три или четыре по порядку через пробел.").split()
        if len(labels) not in (3, 4) or not all(w.isidentifier() for w in labels) or len(set(labels)) != len(labels):
            raise ValueError("Нужны разные имена входов")
        # Формальные параметры в программе позиционные. В плане показываем порядок владельцу.
        job.update(inputs=[f"x{i+1}" for i in range(len(labels))], output="integer")
        detail = "Калькулятор. Входы по порядку — " + ", ".join(labels)
        hint = "Целые числа от −100 до 100. Пример записи — 12 3 5 2 = 39."
    else:
        if mode == "repair":
            job["files"] = [ask("Относительный путь к файлу Kotlin (.kt) от текущей папки?"),
                            ask("Относительный путь к файлу Python (.py)?")]
            if [Path(s).suffix for s in job["files"]] != [".kt", ".py"]:
                raise ValueError("Проверь расширения исходников")
        fn = ask("Как называется функция? Имя одинаково в обеих версиях.").strip()
        n = ask("Сколько строк получает функция, 1 или 2?").strip()
        if not re.fullmatch(r"[a-zA-Z_][a-zA-Z_0-9]{0,127}", fn) or n not in ("1", "2"):
            raise ValueError("Проверь имя и число аргументов")
        job.update(inputs=["text"] * int(n), output="text", function=fn)
        detail = f"Строковая функция {fn} с числом входов {n}."
        hint = "Разделяй входы и ответ знаком |. Пустое поле означает пустую строку. Пробелы значимы."
    job["examples"] = examples(ask, len(job["inputs"]), numeric, hint + " Открытая проверка")
    job["control"] = examples(ask, len(job["inputs"]), numeric, "Контроль на других входах")
    sources = read_sources(folder, job)
    if numeric:
        program_build.validate(job, [])
    else:
        spec = run_order.contract(job, sources, [])
        mixed.cases((job["project"], run_order.FILES, sources, spec), interface_check.digest(spec),
                    dict(contract=interface_check.digest(spec), examples=job["control"]))
    return job, sources, detail


def plan(job, detail):
    action = "Построю варианты на Kotlin и Python по открытым примерам."
    if job["mode"] == "repair":
        action = ("Проверю " + " и ".join(job["files"]) +
                  ". Если ошибка воспроизводится в одной функции, попробую исправить её в копии.")
    return (f"{detail}\nЯ выполню это так:\n1. {action}\n"
            f"2. В Песочнице проверю оба варианта на открытых примерах ({len(job['examples'])}) "
            f"и на отдельном контроле ({len(job['control'])}).\n"
            "3. При успехе сохраню ZIP с исходниками и открытыми примерами. В журнале останется итог. "
            "Оригиналы не меняю.\n4. Продолжить? Ответь «Подтверждаю» или «Отмена».")


def explain(report):
    status = report["status"]
    if status == "rejected" and report.get("reason") == "intake":
        return "Не удалось согласовать задачу. Проверь вид программы, исходные файлы и разные входы примеров."
    if status == "passed":
        change = report.get("change")
        action = (f"Исправил копию {change['file']}, строка {change['line']}." if change else
                  "Открытая ошибка не воспроизвелась. Изменений нет." if report.get("mode") == "repair"
                  else "Программа собрана.")
        return (f"{action} Kotlin и Python прошли открытые примеры ({report['open']['total']}) "
                f"и контроль ({report['control']['total']}).")
    if status == "stopped" and report.get("reason") == "both_failed":
        return "Ошиблись обе версии. Нужен отдельный пример для проверки общей причины."
    return {
        "denied": "Александр не разрешил этот шаг. Заказ остановлен.",
        "unknown": "Исход шага не подтверждён. Сверь квитанцию по номеру заказа. Повтора не будет.",
        "cancelled": "Остановился. Архив не выдан.",
        "blocked": "Песочница недоступна. Проверь изоляцию через start.py --check-host.",
        "stale": "Исходники изменились. Нужно сверить новый план.",
        "stopped": "Не удалось выбрать одно правило. Уточни условие или дай другой открытый пример.",
        "mismatch": "Проверка не прошла. Контроль не использую для подбора правки.",
        "precondition": "Проверь имена, типы и число аргументов Kotlin и Python.",
        "timeout": "Время проверки истекло. Подтверждённого результата нет.",
        "rejected": "Не удалось проверить заказ. Сверь исходники, примеры и подготовку стенда.",
    }.get(status, "Нет подтверждённого результата. Проверь условия задания.")


def session(root, folder, read, allowed, show, *, coordinator=None):
    """Один план, одно согласие. После изменения примеров спрашиваем заново."""
    def ask(text):
        if not allowed():
            raise Cancelled()
        value = read(text)
        if (not allowed() or value is None or not value.isprintable()
                or value.strip().casefold() in {"отмена", "отменить", "не надо", "стоп"}):
            raise Cancelled()
        return value

    def confirm(text):
        if ask(text).strip().casefold() != "подтверждаю":
            raise Cancelled()

    journal = None
    key = None
    output = None
    report = dict(status="rejected")
    try:
        try:
            job, sources, detail = discuss(ask, folder, coordinator=coordinator)
        except (ValueError, OSError):
            return dict(status="rejected", reason="intake")
        confirm(plan(job, detail))
        if read_sources(folder, job) != sources:
            return dict(status="stale")
        # Тот же журнал, что у D01. Содержимого файлов и контрольных ответов в нём нет.
        db = stand.module(root / "journal.py", stand.JOURNAL_SHA).Journal(root / ".stand/journal.sqlite3")
        key = "alexander-" + uuid.uuid4().hex
        digest = hashlib.sha256(run_order.encode(job) + run_order.encode(
            {p: hashlib.sha256(data).hexdigest() for p, data in sources.items()})).hexdigest()
        with db.transaction() as connection:
            connection.execute("INSERT INTO journal VALUES (?, 'alexander', ?, 'running', NULL)", (key, digest))
        journal = db
        show(f"Заказ {key}. Передаю Кузнице.")
        answers = []
        while True:
            if not allowed():
                raise Cancelled()
            if read_sources(folder, job) != sources:
                report = dict(status="stale")
                break
            if coordinator is not None:
                # После уточнения меняется задание. Старый допуск не переносится на новый пример.
                turn = hashlib.sha256(bytes.fromhex(digest) + run_order.encode(answers)).hexdigest()
                report = dict(status="denied")
                if coordinator.admit(db, key, turn, len(answers),
                                     len(job["examples"]) + len(answers), len(job["control"])) is not True:
                    break
                if not allowed():
                    raise Cancelled()
                if read_sources(folder, job) != sources:
                    report = dict(status="stale")
                    break
                report = dict(status="unknown")
            result, archive = run_order.evaluate(root, job, sources, answers)
            if coordinator is not None:
                # В общий цикл уходят только счётчики. Контрольные входы и ответы туда не попадут.
                if coordinator.verify(result["status"], result.get("open"), result.get("control")) is not True:
                    break
                report = dict(status="rejected")
            if not allowed():
                raise Cancelled()
            if read_sources(folder, job) != sources:
                report = dict(status="stale")
                break
            if result.get("reason") != "needs_example":
                if result["status"] == "passed":
                    if not archive:
                        raise ValueError("Нет проверенного архива")
                    output = root / ".stand" / key
                    output.mkdir(mode=0o700)
                    fd = os.open(output, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
                    try:
                        run_order.publish(fd, "result.zip", archive)
                    finally:
                        os.close(fd)
                report = result
                break
            if len(answers) >= run_order.MAX_QUESTIONS:
                report = dict(status="stopped", reason="question_limit")
                break
            inputs = result["question"]["inputs"]
            raw = ask(f"Версий несколько. Что вернуть для {json.dumps(inputs, ensure_ascii=False)}?")
            value = int(raw) if job["output"] == "integer" else raw
            confirm(f"Добавить открытый ответ {json.dumps(value, ensure_ascii=False)} и проверить обе версии? "
                    "Ответь «Подтверждаю» или «Отмена».")
            answers.append([inputs, value])
    except (Cancelled, KeyboardInterrupt):
        if report["status"] != "unknown":
            report = dict(status="cancelled")
    except subprocess.TimeoutExpired:
        if report["status"] != "unknown":
            report = dict(status="timeout")
    except (ValueError, KeyError, TypeError, OSError, EOFError, RuntimeError, sqlite3.Error):
        if report["status"] not in ("denied", "unknown"):
            report = dict(status="rejected")
    finally:
        if journal is not None:
            summary = {k: report[k] for k in ("status", "reason", "revision", "open", "control", "repaired")
                       if k in report}
            journal.finish(key, report["status"], json.dumps(summary, ensure_ascii=False))
    if report["status"] == "passed":
        report = dict(report, path=str(output / "result.zip"))
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stand", type=Path)
    args = parser.parse_args()
    address, permitted, read = alexander_dialogue.terminal_io()
    # Срок одного ответа такой же, как у диалога ремонта F33.
    report = session(args.stand.resolve(), Path.cwd(), lambda text: read(text, 300),
                     lambda: permitted(address), lambda text: print(text, file=sys.stderr, flush=True))
    print("Александр —", explain(report))
    if "path" in report:
        print(report["path"])
    return 0 if report["status"] == "passed" else 1


if __name__ == "__main__":
    try:
        raise SystemExit(main())
    except (ValueError, OSError, sqlite3.Error) as error:
        print("Беседа прервана. Сверьте журнал и папку заказа.", type(error).__name__, file=sys.stderr)
        raise SystemExit(2)
