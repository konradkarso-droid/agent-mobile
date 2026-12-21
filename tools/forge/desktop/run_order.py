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


def build(spec):
    """Генератор получает только открытые примеры и сигнатуру."""
    inputs, output = spec["inputs"], spec["output"]
    if inputs not in ([output], ["text", "text"]):
        return None
    visible = spec["examples"]
    if inputs == ["text"] and len(visible) == 1:
        (value,), _ = visible[0]
        return mixed_repair.Question(("",) if value else ("x",))
    sources = {}
    for file, lang in FILES.items():
        expression = mixed_repair.infer(lang, "a", "b", visible, check_empty=True)
        if not isinstance(expression, str):
            return expression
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


def package(spec, sources, result, mode):
    """Выдаём ровно проверенные байты. В ZIP нет контрольных пар и черновиков."""
    final = dict(spec, revision=project.describe(spec["project"], FILES, sources)[1])
    if final["revision"] != result.get("repair", result)["revision"]:
        raise ValueError("Не та редакция результата")
    receipt = dict(status="passed", mode=mode, revision=final["revision"],
                   contract=interface_check.digest(final), open=result["open"], control=result["control"])
    if "repair" in result:
        receipt.update(repaired=result["language"], original=result["revision"])
    manifest = dict(project=spec["project"], languages=list(interface_check.LANGUAGES), files=list(FILES))
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w", compression=zipfile.ZIP_DEFLATED) as archive:
        for name, data in sources.items():
            archive.writestr(name, data)
        for name, value in (("project.json", manifest), ("contract.json", final), ("receipt.json", receipt)):
            archive.writestr(name, encode(value))
    return receipt, stream.getvalue()


def evaluate(stand, job, sources, answers):
    spec = contract(job, sources, answers)
    name = spec["project"]
    # Сначала проверяем обе группы, включая непересечение входов и пределы размеров.
    digest = interface_check.digest(spec)
    mixed.cases((name, FILES, sources, spec), digest, dict(contract=digest, examples=job["control"]))
    repair = job["mode"] == "repair"
    if not repair:
        proposal = build(spec)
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
    if "repair" in result:
        patch = result["repair"]
        sources = {**sources, patch["path"]: patch["source"].encode()}
    return package(spec, sources, result, job["mode"])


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


def advance(stand, order, fd, answer):
    job, sources, key = load(order)
    names = set(os.listdir(fd))
    if "result.zip" in names or "closed.json" in names:
        return dict(status="closed")
    if len(names) > MAX_QUESTIONS or names != {f"question-{i+1}.json" for i in range(len(names))}:
        raise ValueError("Занятая папка")
    answers = []
    if names:
        state = json.loads(project.read_file(fd, f"question-{len(names)}.json", 32768),
                           object_pairs_hook=project.unique)
        if state["order"] != key:
            return dict(status="stale")
        # Файл ожидания никогда не является квитанцией об успешном выполнении.
        answers = state["answers"]
        question = state["question"]
        inputs = question["inputs"]
        if (type(answers) is not list or len(answers) + 1 != len(names)
                or question["output"] != job["output"] or type(inputs) is not list
                or len(inputs) != len(job["inputs"]) or not all(type(v) is str for v in inputs)):
            raise ValueError("Повреждённое продолжение")
        if answer is None:
            return dict(status="stopped", reason="needs_example", question=question)
        reply = json.loads(answer)
        if type(reply) is not list or len(reply) != 2 or reply[0] != inputs:
            return dict(status="rejected", reason="wrong_question")
        answers = answers + [reply]
    elif answer is not None:
        return dict(status="rejected", reason="no_question")

    report, archive = evaluate(stand, job, sources, answers)
    if load(order)[2] != key:
        return dict(status="stale")
    if archive is not None:
        publish(fd, "result.zip", archive)
    elif report.get("reason") == "needs_example":
        if len(answers) >= MAX_QUESTIONS:
            return dict(status="stopped", reason="question_limit")
        publish(fd, f"question-{len(answers)+1}.json", encode(dict(
            order=key, answers=answers, question=report["question"])))
    elif report["status"] == "mismatch":
        # Контроль не используется для подбора следующего варианта.
        publish(fd, "closed.json", encode(report))
    return report


def run(stand, order, out, answer=None):
    try:
        out.mkdir(mode=0o700, exist_ok=True)
        fd = os.open(out, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            return advance(stand, order, fd, answer)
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
    args = parser.parse_args()
    report = run(args.stand, args.order, args.out, args.answer)
    while args.interactive and report.get("reason") == "needs_example":
        question = report["question"]
        inputs = question["inputs"]
        kind = question["output"]
        hint = "true или false" if kind == "boolean" else "строка без кавычек, Enter для пустой"
        print(f"Что вернуть для {json.dumps(inputs, ensure_ascii=False)} ({hint})?", file=sys.stderr, flush=True)
        try:
            value = input()
        except EOFError:
            break
        if kind == "boolean" and value in ("true", "false"):
            value = value == "true"
        report = run(args.stand, args.order, args.out, json.dumps([inputs, value]))
    print(json.dumps(report, ensure_ascii=False))
    if report.get("reason") == "needs_example":
        return 2
    return 0 if report["status"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
