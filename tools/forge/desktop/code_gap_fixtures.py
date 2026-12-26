"""Доверенные парные примеры P06. Только известные файлы репозитория
и замены операторов F33. Нет входа для пути к чужому проекту или команды.
Временные копии исполняются локально, без изоляции Sandbox.
"""
from collections import defaultdict
from dataclasses import dataclass
import base64
import hashlib
import io
from itertools import product
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import tokenize

import integer_ops
import project
import repair_project as repair


# Исполнение ограничено этими снимками. Новая версия требует просмотра.
SOURCES = {
    "expenses": {"python": "892e126b600607cdd6338245bb935a61c23115822eb9b16159811c317826b747",
                 "kotlin": "32c1dba3c567c4307b558e6ab26bb566f0934c85f2784ce0287b1d313ced4eb7"},
    "ledger": {"python": "9dc5cdb57ae2f43f984849f52e47ececf972e6fcd63d2973e79ebfaa79c70809",
               "kotlin": "95ca10f9633a8891613bf58ea07bf52bfcbdb8c91104178f4608e71117cf10a7"},
    "shipping": {"python": "5ffda4e291bbb974a8aad2366cd65f149d006bd97a7c2776f7aa6144ca0203e6",
                 "kotlin": "42fd7bce112d65c3dc327d19ec5fb0bacf0d9662a776004d490c8ddf78cae08e"},
}
ENTRIES = {"expenses": {"payable": 3, "subtotal": 2, "qualifies": 2, "label": 0},
           "ledger": {"balance": 2}, "shipping": {"free_delivery": 2, "bonus": 2}}


def check_source(name, language, files):
    raw = b"".join(p.encode() + b"\0" + files[p].replace(b"\r\n", b"\n") + b"\0" for p in sorted(files))
    if hashlib.sha256(raw).hexdigest() != SOURCES[name][language]:
        raise ValueError("Изменился исходник доверенного примера")


def inputs(name, suite):
    if type(suite) is not list or not 1 <= len(suite) <= 64:
        raise ValueError("Нет проверок примера")
    result = []
    for fn, args, expected in suite:
        if (fn not in ENTRIES[name] or type(args) is not list or len(args) != ENTRIES[name][fn]
                or not repair.scalar(expected) or (fn == "balance" and type(args[1]) is not list)):
            raise ValueError("Другой состав проверок")
        flat = [args[0], *args[1]] if fn == "balance" else args
        if len(flat) > 65 or any(not integer_ops.int32(x) for x in flat):
            raise ValueError("Нужны целые значения Int")
        result.append((fn, tuple(flat)))
    if len(set(result)) != len(result):
        raise ValueError("Повтор открытого входа")
    return tuple(result)


@dataclass(frozen=True)
class Snapshot:
    sites: tuple
    routes: dict
    versions: dict


def snapshot(name, language, public, *, implicit=False):
    folder = project.HERE / name / language
    _, _, original, _ = project.read_snapshot(folder / "project.json", language=language)
    check_source(name, language, original)
    if implicit:
        # Контроль стиля проходит тот же разбор PSI и построение замен.
        if (name, language) != ("shipping", "kotlin") or original["Delivery.kt"].count(b"this.limit") != 1:
            raise ValueError("Нет однозначного обращения к полю")
        original = {**original, "Delivery.kt": original["Delivery.kt"].replace(b"this.limit", b"limit")}
    functions, paths = repair.analyze(language, original, public)
    indices = range(len(public))
    repair.focus(language, original, functions, paths, indices)
    routes = {row[0]: frozenset(route) for row, route in zip(public, paths)}
    moves = defaultdict(list)
    for position, change in repair.candidates(functions, paths, indices, set()):
        moves[position].append(change)
    # У этих примеров по одному месту на функцию. Одноимённые методы
    # различаем по владельцу, номера строк между языками не переносим.
    if set(routes) != ENTRIES[name].keys():
        raise ValueError("Неполный набор входов")
    sites = sorted(moves.values(), key=lambda choices: choices[0]["function"])
    owners = tuple(choices[0]["function"] for choices in sites)
    if not owners or len(set(owners)) != len(owners):
        raise ValueError("Нет однозначного соответствия мест")
    versions = {}
    for edits in product(*([None, *choices] for choices in sites)):
        key = tuple(edit["new"] if edit else choices[0]["old"] for edit, choices in zip(edits, sites))
        versions[key] = repair.edited(original, [edit for edit in edits if edit])
    return Snapshot(owners, routes, versions)


# В процесс передаются только аргументы. Свой каталог на каждую версию
# исключает подмену одноимённых модулей при следующей проверке.
PYTHON = """
import json, sys
sys.path.insert(0, '.')
name, rows = json.load(sys.stdin)
if name == 'expenses':
    from app import payable, label, subtotal, qualifies
elif name == 'ledger':
    from report import balance
elif name == 'shipping':
    from shop import free_delivery, bonus
for fn, args in rows:
    value = balance(args[0], args[1:]) if fn == 'balance' else globals()[fn](*args)
    print(json.dumps(value))
"""


def library():
    home = os.environ.get("KOTLIN_HOME")
    return (Path(home) if home else Path(shutil.which("kotlinc")).resolve().parents[1]) / "lib"


def python_tokens(data):
    tokens = [t for t in tokenize.tokenize(io.BytesIO(data).readline)
              if t.type not in (tokenize.NL, tokenize.COMMENT)]
    for left, op, right in zip(tokens, tokens[1:], tokens[2:]):
        if op.type == tokenize.OP and op.string in ("+", "-", "*", ">", "<", ">=", "<=", "+=", "-="):
            yield f"{tokenize.tok_name[left.exact_type]}:{op.string}:{tokenize.tok_name[right.exact_type]}"


def lexical(root, versions, language):
    files = list(dict.fromkeys(data for row in versions.values() for data in row.values()))
    if language == "python":
        contexts = {data: list(python_tokens(data)) for data in files}
    else:
        cp = os.pathsep.join((str(root / "cases.jar"), str(library() / "*")))
        lines = subprocess.run(["java", "-cp", cp, "CodeGapLexer"], cwd=root, check=True, timeout=30,
                               input=b"".join(base64.b64encode(data) + b"\n" for data in files),
                               stdout=subprocess.PIPE).stdout.decode().splitlines()
        contexts = {data: line.split() for data, line in zip(files, lines, strict=True)}
    signatures = []
    for key, sources in versions.items():
        windows = tuple(sorted(t for data in sources.values() for t in contexts[data]))
        if sorted(t.split(":")[1] for t in windows) != sorted(key):
            raise ValueError("Разошлись лексер и разбор мест замены")
        signatures.append(windows)
    return signatures


def build(root, snapshots, bare):
    # Один запуск компилятора. У каждой копии собственное пространство
    # имён. Имена функций и сигнатуры берём только из фиксированного списка.
    calls, sources, folders = [], [], {}

    def add(name, group, index, key, kotlin, python=None):
        package = f"{group}{index}"
        dest = root / package
        dest.mkdir()
        folders[group, key] = dest
        for file, body in (python or {}).items():
            (dest / file).write_bytes(body)
        for file, body in kotlin.items():
            path = dest / file
            path.write_bytes(f"package {package}\n".encode() + body)
            sources.append(str(path))
        for fn, count in ENTRIES[name].items():
            args = ", ".join(f"a[{j}]" for j in range(count))
            if fn == "balance":
                args = "a[0], a.drop(1).toIntArray()"
            calls.append(f'"{package}.{fn}" -> {package}.{fn}({args})')

    for name in SOURCES:
        for i, (key, files) in enumerate(snapshots["python", name].versions.items()):
            add(name, name, i, key, snapshots["kotlin", name].versions[key], files)
    for i, (key, files) in enumerate(bare.items()):
        add("shipping", "bare", i, key, files)
    main = root / "Cases.kt"
    main.write_text("""
fun main() {
    System.`in`.bufferedReader().forEachLine { line ->
        val parts = line.split(' ')
        val a = parts.drop(1).map { it.toInt() }
        val value: Any = when (parts.first()) {
""" + "\n".join(calls) + r"""
            else -> error("Нет такого примера")
        }
        println(if (value is String) "\"" + value + "\"" else value.toString())
    }
}
""", encoding="utf-8")
    subprocess.run(["kotlinc", "-cp", str(library() / "kotlin-compiler.jar"),
                    str(project.HERE / "CodeGapLexer.kt"), *sources, str(main), "-include-runtime", "-d", "cases.jar"],
                   cwd=root, check=True, timeout=120)
    return folders


def run(folders, name, key, language, rows, *, overflow=False):
    folder = folders[name, key]
    if language == "python":
        command = [sys.executable, "-I", "-B", "-S", "-c", PYTHON]
        data = json.dumps([name, rows])
    elif language == "kotlin":
        command = ["java", "-cp", str(folder.parent / "cases.jar"), "CasesKt"]
        data = "".join(" ".join([folder.name + "." + fn, *map(str, args)]) + "\n" for fn, args in rows)
    else:
        raise ValueError("Неизвестный язык")
    result = subprocess.run(command, input=data, text=True, cwd=folder, check=True,
                            stdout=subprocess.PIPE, timeout=30)
    answers = tuple(json.loads(line) for line in result.stdout.splitlines())
    valid = (lambda x: type(x) is int) if overflow else repair.scalar
    if len(answers) != len(rows) or not all(map(valid, answers)):
        raise ValueError("Нет полных ответов исполнителя")
    return answers
