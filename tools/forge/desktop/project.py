"""Локальный снимок Кузницы на Linux. Разбирает только явно перечисленные файлы.
Синтаксис не подтверждает типы, сборку, связь одноимённых функций или их поведение.
"""

import argparse
import base64
from dataclasses import dataclass
import hashlib
import json
import os
from pathlib import Path
import shutil
import stat
import subprocess
import sys
import tempfile
from typing import Callable

import interface_check

HERE = Path(__file__).resolve().parent
SPECTRUM = HERE.parents[2] / "build" / "forge-spectrum.jar"
# Как у LocalProject на телефоне. Таймаут объявлен на весь язык.
FILES, FILE_BYTES, TOTAL_BYTES, TIMEOUT = 128, 256 * 1024, 2 * 1024 * 1024, 30


def kotlin_command():
    java = shutil.which("java")
    compiler = shutil.which("kotlinc")
    home = os.getenv("KOTLIN_HOME")
    if not java or not (home or compiler):
        raise FileNotFoundError("Нужны Java и kotlinc")
    lib = (Path(home) if home else Path(compiler).resolve().parents[1]).resolve() / "lib"
    if not (lib / "kotlin-compiler.jar").is_file() or not SPECTRUM.is_file():
        raise FileNotFoundError("Нужны kotlin-compiler.jar и tools/code-spectrum/run.sh --build-inventory")
    return [str(Path(java).resolve()), "-Xmx192m", "-cp", f"{SPECTRUM}:{lib}/*",
            "SpectrumMainKt", "--inventory"]


def python_command():
    worker = HERE / "python_inventory.py"
    if not worker.is_file():
        raise FileNotFoundError("Нет python_inventory.py")
    return [sys.executable, "-I", "-S", "-B", str(worker)]


@dataclass(frozen=True)
class Language:
    suffix: str
    command: Callable[[], list[str]]


LANGUAGES = {"kotlin": Language(".kt", kotlin_command), "python": Language(".py", python_command)}


def read_file(root, path, limit, *, binary=False):
    # Каждый компонент открывается от уже проверенного каталога, без перехода по ссылке.
    fd = os.dup(root)
    try:
        parts = path.split("/")
        for i, part in enumerate(parts):
            flags = os.O_RDONLY | os.O_NOFOLLOW | os.O_NONBLOCK
            if i < len(parts) - 1:
                flags |= os.O_DIRECTORY
            child = os.open(part, flags, dir_fd=fd)
            os.close(fd)
            fd = child
        info = os.fstat(fd)
        if not stat.S_ISREG(info.st_mode) or info.st_size > limit:
            raise ValueError(f"{path} вне границ снимка")
        with os.fdopen(fd, "rb", closefd=False) as stream:
            data = stream.read(limit + 1)
        if len(data) != info.st_size or os.fstat(fd).st_mtime_ns != info.st_mtime_ns:
            raise ValueError(f"{path} изменился при чтении")
        if not binary:
            data.decode("utf-8")
        return data
    finally:
        os.close(fd)


def unique(pairs):
    if len(dict(pairs)) != len(pairs):
        raise ValueError("Повтор поля проекта")
    return dict(pairs)


def selection(raw):
    config = json.loads(raw.decode("utf-8-sig"), object_pairs_hook=unique)
    if type(config) is not dict or set(config) != {"project", "languages", "files"}:
        raise ValueError("Нужны поля project, languages и files")
    project, languages, paths = (config[k] for k in ("project", "languages", "files"))
    if not isinstance(project, str) or not project.strip() or not project.isprintable() or len(project) > 128:
        raise ValueError("Укажите имя проекта")
    for group in (languages, paths):
        if not (isinstance(group, list) and all(isinstance(s, str) for s in group)
                and group and len(set(group)) == len(group)):
            raise ValueError("Нужен непустой список без повторов")
    if len(paths) > FILES:
        raise ValueError("Слишком много файлов")
    for language in languages:
        if language not in LANGUAGES:
            raise ValueError(f"Неизвестный язык {language}")
    by_suffix = {LANGUAGES[name].suffix: name for name in languages}
    files = {}
    for path in sorted(paths):
        if (len(path) > 512 or "\\" in path or not path.isprintable()
                or any(p in ("", ".", "..") for p in path.split("/"))):
            raise ValueError("Нужен относительный путь внутри проекта")
        language = by_suffix.get(Path(path).suffix)
        if language is None:
            raise ValueError(f"Язык файла {path} не выбран или неизвестен")
        files[path] = language
    if set(files.values()) != set(languages):
        raise ValueError("У каждого выбранного языка должен быть файл")
    return project, files


def empty_priority(tag):
    """Проверяемый аргумент должен возвращаться ровно в непустом случае."""
    if tag == "-":
        return None
    op, arg, yes, no = tag.split(":")
    if op not in ("eq", "ne") or any(i not in ("0", "1") for i in (arg, yes, no)):
        raise ValueError("Повреждённое описание условия")
    nonempty = yes if op == "ne" else no
    return int(arg) if nonempty == arg and yes != no else None


def comparison(tag):
    op, left, right = tag.split(":")
    if op not in ("eq", "ne") or (left, right) not in (("0", "1"), ("0", "empty"), ("1", "empty")):
        raise ValueError("Повреждённое описание сравнения")
    return op == "eq", int(left), None if right == "empty" else int(right)


def parse_results(raw, paths, *, choices=False):
    # На каждый вход обязателен заголовок и ровно заявленное число функций.
    rows = iter(raw.decode("ascii").splitlines())
    result = {}
    for path in paths:
        errors, count = map(int, next(rows).split("\t"))
        if min(errors, count) < 0 or (errors and count):
            raise ValueError("Некорректный отчёт")
        functions = []
        for _ in range(count):
            fields = next(rows).split("\t")
            tag = fields.pop() if choices else "-"
            line, params, encoded, types = fields
            name = base64.b64decode(encoded, validate=True).decode()
            if not name or int(line) < 1 or int(params) < 0:
                raise ValueError("Некорректная функция")
            signature = None if types == "-" else types.split(",")
            if signature is not None and (len(signature) != int(params) + 1
                                          or not all(t in interface_check.TYPES for t in signature)):
                raise ValueError("Повреждённая сигнатура")
            fn = dict(line=int(line), name=name, parameters=int(params), signature=signature)
            if tag != "-":
                if signature == ["text", "text", "boolean"]:
                    fn["comparison"] = comparison(tag)
                elif signature == ["text", "text", "text"]:
                    priority = empty_priority(tag)
                    if priority is not None:
                        fn["priority"] = priority
                else:
                    raise ValueError("Условие не соответствует типам функции")
            functions.append(fn)
        result[path] = dict(status="syntax_error" if errors else "parsed", functions=functions)
    if next(rows, None) is not None:
        raise ValueError("Лишний ответ анализатора")
    return result


def inspect_language(language, files, *, choices=False):
    try:
        cmd = LANGUAGES[language].command()
        if choices:
            cmd.append("--choices")
        payload = b"".join(base64.b64encode(data) + b"\n" for data in files.values())
        with tempfile.TemporaryDirectory() as work:
            proc = subprocess.run(cmd, input=payload, capture_output=True, timeout=TIMEOUT,
                                  cwd=work, env={"KOTLIN_ANALYSIS_EXPECTED": "1.9.22"})
        if proc.returncode:
            raise ValueError("Анализатор завершился с ошибкой")
        return parse_results(proc.stdout, files, choices=choices)
    except FileNotFoundError as e:
        status, reason = "tool_missing", str(e)
    except subprocess.TimeoutExpired:
        status, reason = "timeout", "Превышено время разбора"
    except (ValueError, StopIteration, OSError):
        status, reason = "failed", "Не получен полный ответ анализатора"
    return {path: dict(status=status, reason=reason) for path in files}


def read_snapshot(manifest, contract=None, language=None):
    root = os.open(manifest.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        project, files = selection(read_file(root, manifest.name, 32 * 1024))
        spec = None
        if contract is not None:
            if not contract.endswith(".json") or "/" in contract or "\\" in contract:
                raise ValueError("Нужно имя контракта рядом с описанием проекта")
            spec = json.loads(read_file(root, contract, 32 * 1024).decode("utf-8-sig"), object_pairs_hook=unique)
            interface_check.validate(spec, project, files)
        if language is not None:
            files = {path: lang for path, lang in files.items() if lang == language}
        remaining = TOTAL_BYTES
        snapshot = {}
        for path in files:
            data = read_file(root, path, min(remaining, FILE_BYTES))
            remaining -= len(data)
            snapshot[path] = data
    finally:
        os.close(root)

    return project, files, snapshot, spec


def inspect_project(manifest, contract=None):
    return inspect_snapshot(*read_snapshot(manifest, contract))


def describe(project, files, snapshot):
    # В редакцию входят данные, доступные обоим анализаторам, без абсолютных путей.
    entries = [dict(path=p, language=lang, sha256=hashlib.sha256(snapshot[p]).hexdigest())
               for p, lang in files.items()]
    revision = hashlib.sha256(json.dumps([project, entries], sort_keys=True).encode()).hexdigest()
    return entries, revision


def inspect_snapshot(project, files, snapshot, spec, *, choices=False):
    entries, revision = describe(project, files, snapshot)
    languages = sorted(set(files.values()))
    if spec is not None and spec["revision"] != revision:
        return dict(project=project, status="stale", revision=revision,
                    requested=spec["revision"], executed=False)
    for language in languages:
        group = {p: snapshot[p] for p in files if files[p] == language}
        report = inspect_language(language, group, choices=choices)
        for item in entries:
            if item["language"] == language:
                item.update(report[item["path"]])
    complete = all(item["status"] == "parsed" for item in entries)
    result = dict(project=project, revision=revision, languages=languages,
                  status="parsed" if complete else "incomplete", files=entries)
    if spec is not None:
        evidence = interface_check.compare(spec, entries)
        result["contract"] = evidence
        if complete:
            states = {c["status"] for c in evidence["checks"].values()}
            result["status"] = ("declarations_match" if states == {"match"} else
                                "mismatch" if "mismatch" in states else "unknown")
    # Внутренняя подсказка привязана к выбранной функции проверенного снимка.
    # Обычный отчёт о файлах сохраняет прежний формат.
    for entry in entries:
        lang = entry["language"]
        for fn in entry.get("functions", []):
            del fn["signature"]
            priority = fn.pop("priority", None)
            predicate = fn.pop("comparison", None)
            if (result["status"] == "declarations_match" and entry["path"] == spec[lang]["path"]
                    and fn["name"] == spec[lang]["name"]):
                if priority is not None:
                    result.setdefault("priorities", {})[lang] = priority
                if predicate is not None:
                    result.setdefault("comparisons", {})[lang] = predicate
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="Описание проекта в JSON")
    parser.add_argument("--contract", help="Имя JSON с требованиями рядом с описанием проекта")
    args = parser.parse_args()
    try:
        report = inspect_project(args.manifest, args.contract)
    except (OSError, ValueError, RecursionError) as e:
        print(json.dumps(dict(status="rejected", reason=str(e)), ensure_ascii=False))
        return 2
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] in ("parsed", "declarations_match") else 1


if __name__ == "__main__":
    sys.exit(main())
