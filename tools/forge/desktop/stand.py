"""Один заказ Кузницы. Доверенное ядро строит программу из пар букв.
Проверяет её отдельный процесс Sandbox. Без сервера и обращения к модели.
"""

import argparse
import hashlib
from types import ModuleType
import json
from pathlib import Path
import re
import subprocess
import sys
import sqlite3
import tempfile
import uuid

HERE = Path(__file__).resolve().parent
JAR = HERE.parents[2] / "build" / "forge-core.jar"
WORKER = HERE / "verify_order.py"
# Версия Sandbox из start.py стенда. Изменение протокола требует повторной проверки.
BOUNDARY_SHA = "be9df4515c4776dbee0aa546544005e2da411b17764098b5092fb861f8cb51bf"
SEAL_SHA = "fdca32ab83814637c447354a5e1a09e2eaab37b8308f359f0e8745a55630a64d"
JOURNAL_SHA = "6bd2085965bcadc59b6ab5f577049df1db43b9cff0ac316c156c5e31da39d279"
FIELDS = ("alphabet", "input", "goal", "rules", "steps", "budget")


def fingerprint(path):
    return hashlib.sha256(path.read_bytes()).hexdigest()


def module(path, expected):
    source = path.read_bytes()
    if hashlib.sha256(source).hexdigest() != expected:
        raise ValueError(f"Другая версия {path.name}. Проверьте совместимость стенда.")
    result = ModuleType(path.stem)
    result.__file__ = str(path)
    exec(compile(source, str(path), "exec"), result.__dict__)
    return result


def read_order(path):
    with path.open("rb") as stream:
        raw = stream.read(4097)
    if len(raw) > 4096:
        raise ValueError("Заказ больше 4 КиБ")

    def unique(pairs):
        if len(dict(pairs)) != len(pairs):
            raise ValueError("Повтор поля заказа")
        return dict(pairs)

    job = json.loads(raw.decode("utf-8"), object_pairs_hook=unique)
    if type(job) is not dict or set(job) != {"id", "tests", *FIELDS}:
        raise ValueError("Неверные поля заказа")
    if type(job["id"]) is not str or str(uuid.UUID(job["id"])) != job["id"]:
        raise ValueError("Нужен UUID заказа")
    alphabet, source, goal, rules, steps, budget = (job[k] for k in FIELDS)
    if not (type(alphabet) is str and re.fullmatch("[a-z]{1,8}", alphabet)
            and len(set(alphabet)) == len(alphabet)):
        raise ValueError("Нужны от одной до восьми разных букв a–z")

    def valid(text, limit):
        return type(text) is str and 0 < len(text) <= limit and set(text) <= set(alphabet)

    if not (valid(source, 8) and len(source) == len(set(source))
            and valid(goal, 8) and len(source) == len(goal)
            and valid(rules, 24) and len(rules) % 2 == 0
            and type(steps) is int and 0 <= steps <= 7
            and type(budget) is int and 1 <= budget <= 50000):
        raise ValueError("Задача выходит за границы ForgeCore")
    tests = job["tests"]
    if not (type(tests) is list and 1 <= len(tests) <= 16 and all(
            type(pair) is list and len(pair) == 2 and all(valid(s, 64) for s in pair)
            and len(pair[0]) == len(pair[1]) for pair in tests)):
        raise ValueError("Нужны 1–16 контрольных пар длиной до 64 букв")
    if len({pair[0] for pair in tests}) != len(tests):
        raise ValueError("Повтор контрольного входа")
    return job


def solve(job):
    # Запускается только заранее собранный собственный JAR. В аргументах
    # только проверенные буквы и числа. Контрольные строки ядру не передаются.
    proc = subprocess.run(["java", "-Xmx192m", "-jar", str(JAR), "order",
                           *(str(job[k]) for k in FIELDS)], stdin=subprocess.DEVNULL,
                          capture_output=True, timeout=15, env={"PATH": "/usr/bin:/bin"})
    match = re.fullmatch(rb"FORGE1 (MATCH|EXHAUSTED|BUDGET) ([0-9]+) (-|[a-z]{2,14})\r?\n", proc.stdout)
    if not match:
        raise ValueError("Нет корректного ответа ядра")
    status, count, program = (x.decode("ascii") for x in match.groups())
    if proc.returncode != {"MATCH": 0, "EXHAUSTED": 3, "BUDGET": 4}[status] or int(count) > job["budget"]:
        raise ValueError("Итог поиска расходится с лимитом или кодом выхода")
    return status, int(count), "" if program == "-" else program


def command(boundary, path, worker=WORKER):
    # Как в helene_bridge.py стенда, меняем только файл обработчика.
    # Аргументы изоляции, ограничения ресурсов и сетевая печать остаются штатными.
    args = boundary.command(path, script=True)
    index = args.index(str(boundary.SERVE))
    if args[index - 1:index + 2] != ["--ro-bind", str(boundary.SERVE), "/model/serve.py"]:
        raise ValueError("Неизвестный формат запуска Sandbox")
    args[index] = str(worker)
    return args


def check_program(boundary, job, program):
    with tempfile.TemporaryDirectory() as temp:
        path = Path(temp) / "steps.json"
        path.write_text(json.dumps({**job, "program": program}), encoding="utf-8")
        proc = subprocess.run(command(boundary, path), stdin=subprocess.DEVNULL,
                              capture_output=True, timeout=10, env={})
    lines = proc.stdout.splitlines()
    if proc.returncode or len(lines) != 2 or lines[0] != b"ready" or len(lines[1]) > 256:
        raise ValueError("Sandbox не вернула результат проверки")
    result = json.loads(lines[1])
    if not (type(result) is dict and set(result) == {"initial", "passed", "total"}
            and type(result["initial"]) is bool and type(result["total"]) is int
            and type(result["passed"]) is int and result["total"] == len(job["tests"])
            and 0 <= result["passed"] <= result["total"]):
        raise ValueError("Неполный отчёт проверяющего")
    return result


def run(job, journal, app):
    key = "forge-" + job["id"]
    digest = hashlib.sha256(json.dumps(job, sort_keys=True).encode()).hexdigest()
    with journal.transaction() as db:
        row = db.execute("SELECT origin,digest,status,result FROM journal WHERE id=?", (key,)).fetchone()
        if row:
            if row[:2] != ("forge", digest):
                raise ValueError("Номер занят другим заказом")
            return {"id": key, "state": "unknown" if row[2] == "running" else row[2],
                    "text": row[3], "replay": True}
        db.execute("INSERT INTO journal VALUES (?, 'forge', ?, 'running', NULL)", (key, digest))

    state, report = "refused", {}
    try:
        boundary = module(app / "model_sandbox.py", BOUNDARY_SHA)
        if fingerprint(boundary.SEAL) != SEAL_SHA or boundary.check() is not None:
            state = "refused"
            report["reason"] = "Изоляция Sandbox недоступна"
        else:
            state = "failed"
            report["core"] = fingerprint(JAR)
            report["worker"] = fingerprint(WORKER)
            status, nodes, program = solve(job)
            report.update(search=status, nodes=nodes)
            if status == "MATCH":
                observed = check_program(boundary, job, program)
                report.update(observed)
                if observed["initial"] and observed["passed"] == observed["total"]:
                    state = "done"
                    report["program"] = program
                else:
                    state = "mismatch"
            else:
                state = status.lower()
    except KeyboardInterrupt:
        state = "stopped"
    except subprocess.TimeoutExpired:
        state = "timeout"
    except (OSError, ValueError, RuntimeError) as error:
        report["reason"] = str(error)[:200]
    journal.finish(key, state, json.dumps(report, ensure_ascii=False))
    return {"id": key, **journal.receipt(key), "replay": False}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stand", type=Path, help="Папка подготовленного local-agent-stand")
    parser.add_argument("order", type=Path, help="Заказ JSON")
    args = parser.parse_args()
    root = args.stand.resolve()
    try:
        order = read_order(args.order)
        journal = module(root / "journal.py", JOURNAL_SHA).Journal(root / ".stand/journal.sqlite3")
        receipt = run(order, journal, root / ".stand/Sandbox/prostranstvo/app")
    except (ValueError, OSError, RuntimeError, sqlite3.Error, RecursionError) as error:
        print(str(error), file=sys.stderr)
        return 2
    stored = receipt.pop("text")
    receipt["report"] = json.loads(stored) if stored else None
    print(json.dumps(receipt, ensure_ascii=False))
    return 0 if receipt["state"] == "done" else 1


if __name__ == "__main__":
    sys.exit(main())
