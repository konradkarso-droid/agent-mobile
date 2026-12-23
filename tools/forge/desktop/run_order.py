"""Один локальный заказ Kotlin и Python. Исходная папка доступна только для чтения."""

import argparse
import fcntl
import hashlib
import io
import json
import os
from pathlib import Path
import subprocess
import sys
import uuid
import zipfile

import interface_check
import mixed
import mixed_repair
import project
import program_build


FILES = {"Solution.kt": "kotlin", "solution.py": "python"}
FIELDS = {"mode", "project", "function", "inputs", "output", "examples", "control"}
MAX_QUESTIONS = 2


def encode(value):
    return json.dumps(value, ensure_ascii=False, sort_keys=True).encode()


def load(path):
    """Файлы для ремонта перечислены явно и читаются относительно заказа."""
    fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        raw = project.read_file(fd, path.name, 65536)
        job = json.loads(raw.decode("utf-8-sig"), object_pairs_hook=project.unique)
        if type(job) is dict and job.get("mode") == "program":
            program_build.validate(job, [])
            return job, {}, hashlib.sha256(raw).hexdigest()
        if type(job) is not dict or job.get("mode") not in ("build", "repair"):
            raise ValueError("Нужен режим заказа")
        repair = job["mode"] == "repair"
        if set(job) != (FIELDS | {"files"} if repair else FIELDS):
            raise ValueError("Поля заказа")
        paths = job["files"] if repair else list(FILES)
        name, selected = project.selection(encode(dict(project=job["project"], files=paths,
                                                       languages=list(interface_check.LANGUAGES))))
        if len(selected) != 2:
            raise ValueError("Нужно два файла")
        data = {lang: project.read_file(fd, file, 8192) for file, lang in selected.items()} if repair else {}
    finally:
        os.close(fd)
    sources = {file: data.get(lang, b"") for file, lang in FILES.items()}
    revision = project.describe(name, FILES, sources)[1]
    key = hashlib.sha256(raw + revision.encode("ascii")).hexdigest()
    return job, sources, key


def contract(job, sources, answers):
    spec = {key: job[key] for key in ("project", "inputs", "output", "examples")}
    spec["revision"] = project.describe(job["project"], FILES, sources)[1]
    for file, lang in FILES.items():
        spec[lang] = dict(path=file, name=job["function"])
    interface_check.validate(spec, job["project"], FILES)
    spec["examples"] = spec["examples"] + answers
    interface_check.validate(spec, job["project"], FILES)
    if len(encode(spec)) > 32768:
        raise ValueError("Слишком большой контракт")
    return spec


class InconsistentQuestion(ValueError):
    pass


def build(spec):
    """Генератор получает только открытые примеры и сигнатуру."""
    inputs, output = spec["inputs"], spec["output"]
    if inputs not in ([output], ["text", "text"]):
        return None
    visible = spec["examples"]
    if inputs == ["text"] and len(visible) == 1:
        (value,), _ = visible[0]
        return mixed_repair.Question(("",) if value else ("x",))
    # Оба генератора должны согласиться, нужен ли вопрос и какой.
    # Разные тексты готовых выражений позже проверяет Sandbox.
    choices = {lang: mixed_repair.infer(lang, "a", "b", visible, check_empty=True)
               for lang in FILES.values()}
    if not all(isinstance(item, str) for item in choices.values()):
        if choices["python"] != choices["kotlin"]:
            raise InconsistentQuestion()
        return choices["python"]
    sources = {}
    for file, lang in FILES.items():
        expression = choices[lang]
        name = spec[lang]["name"]
        if lang == "kotlin":
            names = {"text": "String", "boolean": "Boolean"}
            head, tail = "fun ", f"): {names[output]} = "
        else:
            names = {"text": "str", "boolean": "bool"}
            head, tail = "def ", f") -> {names[output]}:\n    return "
        args = ", ".join(f"{arg}: {names[kind]}" for arg, kind in zip("ab", inputs))
        sources[file] = (head + name + "(" + args + tail + expression + "\n").encode()
    return sources


def repair_note(spec, original, sources, result, job):
    """Только для выданной копии. В журнал и квитанцию исходные строки не идут."""
    lang = result["language"]
    path = spec[lang]["path"]
    old = project.describe(spec["project"], FILES, original)[1]
    if (job["mode"] != "repair" or result["revision"] != old or old != spec["revision"]
            or result["repair"]["path"] != path or FILES[path] != lang
            or [p for p in FILES if sources[p] != original[p]] != [path]):
        raise ValueError("Нет однозначной правки исходной редакции")
    witness = result["witness"]
    before, after, control = result["before"], result["open"], result["control"]
    total = len(spec["examples"])
    if (type(witness) is not int or not 1 <= witness <= total or before["total"] != total
            or not 0 <= before[lang] < total or after["total"] != total
            or control["total"] != len(job["control"])
            or any(scores[key] != scores["total"] for scores in (after, control) for key in FILES.values())):
        raise ValueError("Нет подтверждения ошибки и повторной проверки")
    # Редактор L01 меняет ровно одно выражение на одной строке.
    initial = original[path].decode().split("\n")
    final = sources[path].decode().split("\n")
    changed = [i for i, pair in enumerate(zip(initial, final)) if pair[0] != pair[1]]
    if len(initial) != len(final) or len(changed) != 1:
        raise ValueError("Изменение вышло за предел одной строки")
    i = changed[0]
    source = next(p for p in job["files"] if p.endswith(Path(path).suffix))
    note = [
        "Ремонт копии. Оригинал сохранён без изменений.",
        f"Исходный файл {source}, строка {i + 1}. В копии файл называется {path}.",
        f"На примере №{witness} функция {job['function']} дала неверный результат.",
        "После правки этот пример проверен первым. Обе реализации дали ожидаемый результат.",
        f"Открытые примеры до правки {before[lang]}/{total}, после {after[lang]}/{total}.",
        f"Отдельная проверка обеих реализаций пройдена на {control['total']} примерах.",
        "Проверка относится только к перечисленным функциям и испытанным входам.",
        "", "До правки", initial[i].rstrip("\r"), "", "После правки", final[i].rstrip("\r"),
    ]
    info = dict(file=path, line=i + 1, example=witness, passed_before=before[lang])
    return info, "\n".join(note) + "\n"


def package(spec, sources, result, job, original):
    """Выдаём ровно проверенные байты. В ZIP нет контрольных пар и черновиков."""
    final = dict(spec, revision=project.describe(spec["project"], FILES, sources)[1])
    if final["revision"] != result.get("repair", result)["revision"]:
        raise ValueError("Не та редакция результата")
    receipt = dict(status="passed", mode=job["mode"], revision=final["revision"],
                   contract=interface_check.digest(final), open=result["open"], control=result["control"])
    note = None
    if "repair" in result:
        change, note = repair_note(spec, original, sources, result, job)
        receipt.update(repaired=result["language"], original=result["revision"], change=change)
    manifest = dict(project=spec["project"], languages=list(interface_check.LANGUAGES), files=list(FILES))
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        if note is not None:
            archive.writestr("repair.txt", note.encode())
        for name, data in sources.items():
            archive.writestr(name, data)
        for name, value in (("project.json", manifest), ("contract.json", final), ("receipt.json", receipt)):
            archive.writestr(name, encode(value))
    return receipt, stream.getvalue()


def evaluate(stand, job, sources, answers):
    if job["mode"] == "program":
        return program_build.evaluate(stand, job, answers)
    spec = contract(job, sources, answers)
    name = spec["project"]
    # Сначала проверяем обе группы, включая непересечение входов и пределы размеров.
    digest = interface_check.digest(spec)
    mixed.cases((name, FILES, sources, spec), digest, dict(contract=digest, examples=job["control"]))
    repair = job["mode"] == "repair"
    if not repair:
        try:
            proposal = build(spec)
        except InconsistentQuestion:
            return dict(status="stopped", reason="question_disagreement"), None
        if isinstance(proposal, mixed_repair.Question):
            return dict(status="stopped", reason="needs_example", question=proposal.report(spec["output"])), None
        if proposal is None:
            return dict(status="stopped", reason="no_unique_rule"), None
        sources = proposal
        spec = contract(job, sources, answers)
    control = dict(contract=interface_check.digest(spec), examples=job["control"])
    result = mixed.check_snapshot(stand, (name, FILES, sources, spec), lambda: control, repair=repair)
    if result["status"] != "passed":
        return result, None
    original = sources
    if "repair" in result:
        patch = result["repair"]
        sources = {**sources, patch["path"]: patch["source"].encode()}
    return package(spec, sources, result, job, original)


def publish(fd, filename, data):
    # Полностью записанный файл появляется под окончательным именем без перезаписи.
    tmp = "." + uuid.uuid4().hex
    handle = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_EXCL, 0o600, dir_fd=fd)
    try:
        with os.fdopen(handle, "wb") as stream:
            stream.write(data)
            stream.flush()
            os.fsync(stream.fileno())
        os.link(tmp, filename, src_dir_fd=fd, dst_dir_fd=fd)
    finally:
        os.unlink(tmp, dir_fd=fd)


def check_history(fd, job, sources, key, answers, question):
    """Восстанавливаем вопросы build и repair по открытым данным без запуска проекта."""
    spec = contract(job, sources, answers)
    mixed.limits(spec, sources, spec["examples"])
    repair = job["mode"] == "repair"
    if repair:
        # И ранний вопрос, и вопрос после исполнения выбирают один вход.
        # Разбор объявлений определяет, нужны ли правила для пустой строки.
        inspection = project.inspect_snapshot(job["project"], FILES, sources, spec,
                                              choices=job["inputs"] == ["text", "text"])
        if inspection["status"] != "declarations_match":
            raise ValueError("Другие объявления")
        check_empty = bool(inspection.get("priorities"))
    for i, inputs in enumerate([row[0] for row in answers] + [question["inputs"]]):
        previous = json.loads(project.read_file(fd, f"question-{i+1}.json", 32768),
                              object_pairs_hook=project.unique)
        visible = dict(spec, examples=job["examples"] + answers[:i])
        expected = mixed_repair.question(visible, check_empty=check_empty) if repair else build(visible)
        if (not isinstance(expected, mixed_repair.Question)
                or previous["order"] != key or previous["answers"] != answers[:i]
                or previous["question"] != expected.report(job["output"])
                or list(expected.inputs) != inputs):
            raise ValueError("Другая история уточнений")


def advance(stand, order, fd, answer, *, cancel=False, resume=False):
    job, sources, key = load(order)
    names = set(os.listdir(fd))
    if "result.zip" in names or "closed.json" in names:
        return dict(status="closed")
    # При ремонте Sandbox может понадобиться между двумя вопросами.
    # Новый вопрос завершает предыдущее ожидание даже после сбоя процесса.
    pending = {f"ready-{i}.json" for i in range(1, MAX_QUESTIONS + 1)}
    if job["mode"] == "program":
        pending = {"ready.json"}
    saved_files = names.intersection(pending)
    names -= saved_files
    if len(names) > MAX_QUESTIONS or names != {f"question-{i+1}.json" for i in range(len(names))}:
        raise ValueError("Занятая папка")
    numeric = job["mode"] == "program"
    sequence = "list" in job
    checkpoint = "ready.json" if numeric else f"ready-{len(names)}.json"
    waiting = checkpoint in saved_files
    if not numeric and saved_files - {f"ready-{i+1}.json" for i in range(len(names))}:
        raise ValueError("Нет вопроса для сохранённого ответа")
    if (waiting or cancel or resume) and (not names or resume and not waiting):
        return dict(status="rejected", reason="no_pending_program")
    if cancel and resume:
        return dict(status="rejected")
    answers = []
    if names:
        state = json.loads(project.read_file(fd, f"question-{len(names)}.json", 32768),
                           object_pairs_hook=project.unique)
        if state["order"] != key:
            return dict(status="stale")
        if (waiting or cancel or resume) and answer is not None:
            return dict(status="rejected", reason="no_question")
        # Файл ожидания никогда не является квитанцией об успешном выполнении.
        answers = state["answers"]
        question = state["question"]
        inputs = question["inputs"]
        if (type(answers) is not list or len(answers) + 1 != len(names)
                or question["output"] != job["output"] or type(inputs) is not list
                or len(inputs) != len(job["inputs"])):
            raise ValueError("Повреждённое продолжение")
        if numeric:
            program_build.validate(job, answers)
            # Уточнение всегда относится к предложенному входу, даже
            # при возобновлении со второго вопроса после перезапуска.
            for index, row in enumerate(answers + [[inputs, None]]):
                previous = json.loads(project.read_file(fd, f"question-{index + 1}.json", 32768),
                                      object_pairs_hook=project.unique)
                if previous["order"] != key or previous["answers"] != answers[:index]:
                    raise ValueError("Другая история ответов")
                # Старые диалоги получали вопрос до пересмотра порогов.
                # В обоих случаях заново выводим весь вопрос из открытых строк.
                for revisit in (True, False):
                    expected = program_build.infer(len(inputs), job["examples"] + answers[:index],
                                                   job.get("conditional", False), revisit=revisit)
                    if (isinstance(expected, dict) and expected.get("reason") == "needs_example"
                            and expected["question"] == previous["question"]
                            and expected["question"]["inputs"] == row[0]):
                        break
                else:
                    raise ValueError("Другой вопрос")
            if not program_build.valid_args(inputs, len(inputs), sequence) or expected["question"] != question:
                raise ValueError("Повреждённый вопрос")
        else:
            check_history(fd, job, sources, key, answers, question)
        if waiting:
            # Восстанавливаем только открытый ответ. Никаких сохранённых
            # вердиктов или исходников для запуска из каталога ожидания.
            saved = json.loads(project.read_file(fd, checkpoint, 32768), object_pairs_hook=project.unique)
            if saved["order"] != key:
                return dict(status="stale")
            rows = saved["answers"]
            if numeric:
                program_build.validate(job, rows)
            else:
                visible = contract(job, sources, rows)
                mixed.limits(visible, sources, visible["examples"])
                if job["mode"] == "build" and not isinstance(build(visible), dict):
                    raise ValueError("Нет согласованного плана")
            if len(rows) != len(names) or rows[:-1] != answers or rows[-1][0] != inputs:
                raise ValueError("Другой ответ")
            answers = rows
            if numeric and isinstance(program_build.infer(len(inputs), job["examples"] + rows,
                                                          job.get("conditional", False)), dict):
                raise ValueError("Нет согласованного плана")
        if cancel:
            if load(order)[2] != key:
                return dict(status="stale")
            publish(fd, "closed.json", encode(dict(status="cancelled", order=key, answers=answers)))
            return dict(status="cancelled")
        if waiting:
            if not resume:
                return dict(status="blocked", reason="awaiting_resume", accepted=len(answers))
        elif answer is None:
            return dict(status="stopped", reason="needs_example", question=question)
        else:
            reply = json.loads(answer)
            if (type(reply) is not list or len(reply) != 2 or reply[0] != inputs
                    or numeric and not program_build.valid_args(reply[0], len(inputs), sequence)):
                return dict(status="rejected", reason="wrong_question")
            answers = answers + [reply]
    elif answer is not None:
        return dict(status="rejected", reason="no_question")

    report, archive = evaluate(stand, job, sources, answers)
    if load(order)[2] != key:
        return dict(status="stale")
    if answers and report["status"] == "blocked":
        if not waiting:
            publish(fd, checkpoint, encode(dict(order=key, answers=answers)))
        return dict(status="blocked", reason="awaiting_resume", accepted=len(answers))
    if answers and report.get("reason") in ("no_rule", "no_unique_rule", "no_unique_edit") and not waiting:
        # Подобрать правило не удалось. Сохраняем вопрос и предыдущие ответы.
        report["retry"] = dict(question=question, accepted=len(answers)-1,
                               remaining=MAX_QUESTIONS-len(names))
    if archive is not None:
        publish(fd, "result.zip", archive)
    elif report.get("reason") == "needs_example":
        if len(answers) >= MAX_QUESTIONS:
            stop = dict(status="stopped", reason="question_limit")
            if numeric:
                q = report["question"]
                stop["variants"] = q["variants"]
                if q.get("purpose") == "boundary":
                    stop["missing"] = program_build.GAPS[q["gap"]]
                if (q.get("purpose") == "list"
                        and q["length"] not in program_build.lengths(job["examples"] + answers)):
                    stop["missing"] = q["length"]
            publish(fd, "closed.json", encode(dict(stop, order=key, answers=answers)))
            return stop
        publish(fd, f"question-{len(answers)+1}.json", encode(dict(
            order=key, answers=answers, question=report["question"])))
    elif report["status"] == "mismatch":
        # Контроль не используется для подбора следующего варианта.
        closed = dict(report, order=key, answers=answers) if numeric or answers else report
        publish(fd, "closed.json", encode(closed))
    return report


def run(stand, order, out, answer=None, *, cancel=False, resume=False):
    try:
        out.mkdir(mode=0o700, exist_ok=True)
        fd = os.open(out, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return advance(stand, order, fd, answer, cancel=cancel, resume=resume)
        finally:
            os.close(fd)
    except BlockingIOError:
        return dict(status="busy")
    except subprocess.TimeoutExpired:
        return dict(status="timeout")
    except (ValueError, KeyError, TypeError, OSError, RuntimeError):
        return dict(status="rejected")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stand", type=Path)
    parser.add_argument("order", type=Path)
    parser.add_argument("out", type=Path)
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--answer", help="Открытая пара [входы, ответ] в JSON")
    group.add_argument("--interactive", action="store_true", help="Уточнять результат в этом терминале")
    group.add_argument("--cancel", action="store_true", help="Отменить заказ, ожидающий ответа или Sandbox")
    group.add_argument("--resume", action="store_true", help="Повторить допуск в Sandbox с согласованными ответами")
    args = parser.parse_args()
    report = run(args.stand, args.order, args.out, args.answer, cancel=args.cancel, resume=args.resume)
    while args.interactive and report.get("reason") == "needs_example":
        question = report["question"]
        inputs = question["inputs"]
        kind = question["output"]
        if question.get("purpose") == "boundary":
            point = {-1: "на единицу ниже порога", 0: "на пороге", 1: "на единицу выше порога"}
            print(f"Проверка {point[question['gap']]}.", file=sys.stderr)
        if question.get("purpose") == "list":
            point = {"empty": "пустого списка", "single": "одного элемента", "many": "нескольких элементов"}
            print(f"Проверка для {point[question['length']]}.", file=sys.stderr)
        hint = {"boolean": "true или false", "integer": "целое число или отмена"}.get(
            kind, "строка без кавычек, Enter для пустой")
        print(f"Что вернуть для {json.dumps(inputs, ensure_ascii=False)} ({hint})?", file=sys.stderr, flush=True)
        try:
            value = input()
        except EOFError:
            break
        if kind == "boolean" and value in ("true", "false"):
            value = value == "true"
        if kind == "integer":
            if value.strip().casefold() == "отмена":
                report = run(args.stand, args.order, args.out, cancel=True)
                break
            try:
                value = int(value)
            except ValueError:
                break
        report = run(args.stand, args.order, args.out, json.dumps([inputs, value]))
    if report.get("reason") == "awaiting_resume":
        print("Ответы сохранены. Когда Sandbox будет доступен, повторите запуск с --resume.", file=sys.stderr)
    if report.get("reason") == "no_rule":
        rows = ", ".join(str(item["row"]) for item in report["review"])
        if rows:
            print(f"Проверьте открытые примеры с номерами {rows}. "
                  "Каждый из них по отдельности может объяснить расхождение.", file=sys.stderr)
        else:
            print("Изменения одного примера недостаточно. Проверьте условия задачи.", file=sys.stderr)
    if "retry" in report:
        print("Ответ не принят. Можно вернуться к тому же вопросу или отменить заказ.", file=sys.stderr)
    print(json.dumps(report, ensure_ascii=False))
    if report.get("reason") == "needs_example":
        return 2
    return 0 if report["status"] in ("passed", "cancelled") else 1


if __name__ == "__main__":
    raise SystemExit(main())
