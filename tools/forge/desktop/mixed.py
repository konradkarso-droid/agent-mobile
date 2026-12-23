"""Сверка поведения двух функций на Linux. Эталоны остаются у проверяющего."""

import argparse
import json
import os
from pathlib import Path
import re
import subprocess
import tempfile

import interface_check
import mixed_repair
import project
import stand


def read_controls(path):
    fd = os.open(path.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        return json.loads(project.read_file(fd, path.name, 32768).decode("utf-8-sig"),
                          object_pairs_hook=project.unique)
    finally:
        os.close(fd)


def cases(snapshot, contract_hash, control):
    name, files, sources, spec = snapshot
    if (type(control) is not dict or set(control) != {"contract", "examples"}
            or control["contract"] != contract_hash):
        raise ValueError("Другой контракт")
    interface_check.validate({**spec, "examples": control["examples"]}, name, files)
    examples = spec["examples"] + control["examples"]
    if len(set(tuple(row) for row, _ in examples)) != len(examples):
        raise ValueError("Повтор открытого входа")
    limits(spec, sources, examples)
    return examples


def limits(spec, sources, examples):
    if len(spec["inputs"]) > 4 or any(isinstance(v, str) and len(v.encode()) > 1024
                                       for row, answer in examples for v in row + [answer]):
        raise ValueError("Превышен размер примера")
    for lang in interface_check.LANGUAGES:
        target = spec[lang]
        if (len(sources[target["path"]]) > 8192
                or not re.fullmatch("[a-zA-Z_][a-zA-Z_0-9]{0,127}", target["name"])):
            raise ValueError("Функция вне поддерживаемых границ")


def clarify(manifest, contract):
    """Только открытые требования. Без разбора функций, чтения контроля и исполнения."""
    snapshot = project.read_snapshot(manifest, contract)
    name, files, sources, spec = snapshot
    _, revision = project.describe(name, files, sources)
    if revision != spec["revision"]:
        return dict(status="stale")
    visible = spec["examples"]
    limits(spec, sources, visible)
    choice = mixed_repair.question(spec)
    if snapshot != project.read_snapshot(manifest, contract):
        return dict(status="stale")
    if choice is not None:
        return dict(status="needs_example", revision=revision,
                    question=choice.report(spec["output"]))
    return dict(status="no_question", revision=revision)


def command(boundary, path, language):
    args = stand.command(boundary, path, stand.HERE / "mixed_worker.py")
    if language == "python":
        return args
    end = args.index("--") - 2
    if args[end:end + 2] != ["--remount-ro", "/"]:
        raise ValueError("Неизвестный формат Sandbox")
    home = os.environ.get("KOTLIN_HOME")
    if not home:
        raise FileNotFoundError("KOTLIN_HOME")
    lib = Path(home).resolve() / "lib"
    build = project.SPECTRUM.parent
    # Только файлы доверенного обработчика и окружения, без каталогов проекта.
    mounts = [(build / f, "/model/" + f) for f in ("mixed.so", "mixed.jar")]
    for jar in ("kotlin-compiler", "kotlin-stdlib", "kotlin-reflect", "kotlin-script-runtime",
                "annotations-13.0", "trove4j"):
        mounts.append((lib / (jar + ".jar"), "/model/kotlin/lib/" + jar + ".jar"))
    # У системного OpenJDK конфигурация вынесена из /usr/lib. В готовом JDK она внутри.
    config = Path("/etc/java-17-openjdk")
    if (config / "security/java.security").is_file():
        for item in ("security/java.security", "security/policy", "logging.properties"):
            mounts.append((config / item, str(config / item)))
    args[end:end] = [arg for src, dst in mounts
                     for arg in ("--ro-bind", str(src.resolve(strict=True)), dst)]
    return args


def parse(raw, count, kind):
    lines = raw.splitlines()
    if len(lines) != 2 or lines[0] != b"ready" or len(raw) > 400000:
        raise ValueError("Неполный ответ Sandbox")
    values = json.loads(lines[1].decode("ascii"))
    if (type(values) is not list or len(values) != count
            or any(type(v) is not interface_check.TYPES[kind]
                   or isinstance(v, str) and (len(v) > 1024 or len(v.encode()) > 4096)
                   for v in values)):
        raise ValueError("Неверный тип или число ответов")
    return values


def execute(boundary, language, target, sources, inputs, kind):
    payload = dict(language=language, name=target["name"], inputs=inputs,
                   source=sources[target["path"]].decode("utf-8-sig"))
    return invoke(boundary, language, payload, lambda raw: parse(raw, len(inputs), kind))


def invoke(boundary, language, payload, parse_output):
    with tempfile.TemporaryDirectory() as work, tempfile.TemporaryFile() as output:
        path = Path(work) / "steps.json"
        path.write_bytes(json.dumps(payload).encode())
        proc = subprocess.run(command(boundary, path, language), env={}, timeout=60,
                              stdin=subprocess.DEVNULL, stdout=output, stderr=subprocess.DEVNULL)
        if proc.returncode:
            return dict(status={12: "unsupported", 13: "compile_error"}.get(proc.returncode, "failed"),
                        language=language, code=proc.returncode)
        output.seek(0)
        return parse_output(output.read(400001))


def score(examples, answers, cut):
    result = {}
    for group, interval in (("open", range(cut)), ("control", range(cut, len(examples)))):
        row = dict(total=len(interval), different=0, both_wrong=0, kotlin=0, python=0)
        for i in interval:
            expected = examples[i][1]
            k, p = answers["kotlin"][i], answers["python"][i]
            row["kotlin"] += k == expected
            row["python"] += p == expected
            row["different"] += k != p
            row["both_wrong"] += k == p and k != expected
        result[group] = row
    passed = all(r["kotlin"] == r["python"] == r["total"] for r in result.values())
    return dict(status="passed" if passed else "mismatch", **result)


def observe(boundary, spec, sources, examples):
    inputs = [row for row, _ in examples]
    answers = {}
    for language in interface_check.LANGUAGES:
        observed = execute(boundary, language, spec[language], sources, inputs, spec["output"])
        if isinstance(observed, dict):
            return observed
        answers[language] = observed
    return answers


def attempt(boundary, snapshot, examples, check_empty=False):
    name, files, sources, spec = snapshot
    visible = spec["examples"]
    answers = observe(boundary, spec, sources, visible)
    if "status" in answers:
        return answers
    before = score(visible, answers, len(visible))["open"]
    wrong = mixed_repair.locate(visible, answers)
    if not wrong:
        # Нет открытой ошибки. Контроль может отклонить результат, но не запускает подбор.
        hidden = observe(boundary, spec, sources, examples[len(visible):])
        if "status" in hidden:
            return hidden
        for lang in answers:
            answers[lang].extend(hidden[lang])
        result = score(examples, answers, len(visible))
        return dict(result, reason="unchanged" if result["status"] == "passed" else "control_only")
    if len(wrong) != 1:
        return dict(status="stopped", reason="both_failed", before=before)

    language, witness = next(iter(wrong.items()))
    target = spec[language]
    path = target["path"]
    info = dict(language=language, witness=witness + 1, before=before)
    replacement = mixed_repair.propose(language, target["name"], sources[path], visible,
                                       check_empty=check_empty)
    if isinstance(replacement, mixed_repair.Question):
        # Только открытый вход. До уточнения не исполняем ни один из вариантов.
        return dict(status="stopped", reason="needs_example",
                    basis="observed", question=replacement.report(spec["output"]), **info)
    if replacement is None:
        return dict(status="stopped", reason="no_unique_edit", **info)
    updated = {**sources, path: replacement}
    # Исходный контракт и контроль остаются привязаны к исходной редакции.
    # Проверяем форму нового снимка с теми же требованиями и фиксируем его отдельно.
    _, revision = project.describe(name, files, updated)
    inspected = project.inspect_snapshot(name, files, updated, dict(spec, revision=revision))
    if inspected["status"] != "declarations_match":
        return dict(status="stopped", reason="new_declaration", **info)

    # Сначала тот же различающий вход. Оба исполнителя запускаются заново.
    ordered = [visible[witness], *examples[:witness], *examples[witness + 1:]]
    checked = observe(boundary, spec, updated, ordered)
    if "status" in checked:
        return dict(checked, stage="recheck")
    result = score(ordered, checked, len(visible))
    if result["status"] != "passed":
        return dict(result, reason="recheck_failed", **info)
    return dict(result, **info, repair=dict(path=path, revision=revision, source=replacement.decode()))


def checked_boundary(root):
    app = root.resolve() / ".stand/Sandbox/prostranstvo/app"
    boundary = stand.module(app / "model_sandbox.py", stand.BOUNDARY_SHA)
    if stand.fingerprint(boundary.SEAL) != stand.SEAL_SHA or boundary.check() is not None:
        return None
    return boundary


def check_snapshot(root, snapshot, read_control, *, repair=False):
    """До сверки объявлений контроль не читается. Источник повторно проверяет вызывающая сторона."""
    spec = snapshot[-1]
    choices = repair and spec["inputs"] == ["text", "text"]
    inspection = project.inspect_snapshot(*snapshot, choices=choices)
    if inspection["status"] != "declarations_match":
        return dict(status="precondition", reason=inspection["status"])
    digest = inspection["contract"]["sha256"]
    control = read_control()
    examples = cases(snapshot, digest, control)
    try:
        boundary = checked_boundary(root)
    except FileNotFoundError:
        # Стенд ещё не установлен. Не запускаем код вне него.
        boundary = None
    if boundary is None:
        return dict(status="blocked")
    sources = snapshot[2]
    if repair:
        priorities = inspection.get("priorities", {})
        early = mixed_repair.early_question(spec, sources, priorities, inspection.get("comparisons"))
        if early is not None:
            result = dict(status="stopped", reason="needs_example", basis="source",
                          question=early.report(spec["output"]))
        else:
            # Порядок из исходника не подсказывает ответ при подборе правки.
            result = attempt(boundary, snapshot, examples, bool(priorities))
    else:
        answers = observe(boundary, spec, sources, examples)
        result = answers if "status" in answers else score(examples, answers, len(spec["examples"]))
    if control != read_control():
        return dict(status="stale")
    return dict(revision=inspection["revision"], contract=digest, **result)


def check(root, manifest, contract, controls, *, repair=False):
    snapshot = project.read_snapshot(manifest, contract)
    result = check_snapshot(root, snapshot, lambda: read_controls(controls), repair=repair)
    if "revision" in result and snapshot != project.read_snapshot(manifest, contract):
        return dict(status="stale")
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stand", type=Path, nargs="?")
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--contract", required=True)
    parser.add_argument("--controls", type=Path)
    parser.add_argument("--clarify", action="store_true", help="Задать вопрос до запуска стенда по открытым примерам")
    parser.add_argument("--repair", action="store_true", help="Предложить одну проверенную правку без записи в проект")
    args = parser.parse_args()
    if args.clarify:
        if args.repair or args.controls or args.stand:
            parser.error("--clarify принимает только описание проекта и --contract")
    elif not args.controls or not args.stand:
        parser.error("Для проверки нужны стенд и --controls")
    try:
        if args.clarify:
            report = clarify(args.manifest, args.contract)
        else:
            report = check(args.stand, args.manifest, args.contract, args.controls, repair=args.repair)
    except subprocess.TimeoutExpired:
        report = dict(status="timeout")
    except (ValueError, OSError, RuntimeError):
        report = dict(status="rejected")
    print(json.dumps(report))
    if args.clarify:
        return 0 if report["status"] in ("needs_example", "no_question") else 1
    return 0 if report["status"] == "passed" else 1


if __name__ == "__main__":
    raise SystemExit(main())
