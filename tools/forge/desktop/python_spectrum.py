"""Локальная библиотека типов лексем Python. Прогноз выполняет общее ядро JVM.
Явно выбранный контроль не участвует в обучении. Проверка не исполняет проект.
"""

import argparse
import base64
import hashlib
import json
import os
import re
from pathlib import Path
import subprocess
import sys
import tempfile

import project

CORE = project.HERE.parents[2] / "build" / "forge-core.jar"
# Объявленные ограничения одного опыта.
MAX_POINTS = 100_000
MAX_BYTES = 2 * 1024 * 1024


def call(cmd, data):
    with tempfile.TemporaryDirectory() as work:
        return subprocess.run(cmd, input=data, capture_output=True, timeout=project.TIMEOUT,
                              cwd=work, env={"PATH": "/usr/bin:/bin"})


def corpus(snapshot, holdout):
    if holdout not in snapshot:
        raise ValueError("Контрольный файл должен быть среди выбранных файлов Python")
    payload = b"".join(base64.b64encode(data) + b"\n" for data in snapshot.values())
    proc = call([*project.python_command(), "--tokens"], payload)
    if proc.returncode:
        raise ValueError("Разбор Python не завершён, проверьте синтаксис и размер файлов")
    rows = iter(proc.stdout.splitlines())
    train, control = set(), set()
    points = 0
    for path in snapshot:
        for unit in rows:
            if unit == b"-":
                break
            points += unit.count(b" ") + 2
            if points > MAX_POINTS:
                raise ValueError("Превышено ограничение на число лексем")
            (control if path == holdout else train).add(unit)
        else:
            raise ValueError("Неполный ответ разборщика")
    if next(rows, None) is not None:
        raise ValueError("Лишний ответ разборщика")
    if not train or not (control - train):
        raise ValueError("Нужны независимые объявления для обучения и контроля")
    return sorted(train), sorted(control - train), len(control & train)


def block(rows):
    return str(len(rows)).encode() + b"\n" + b"\n".join(rows) + b"\n"


def evaluate(manifest, holdout, *, save=None, load=None, after=None):
    name, _, snapshot, _ = project.read_snapshot(manifest, language="python")
    train, control, excluded = corpus(snapshot, holdout)
    # Привязка только к форме обучающих единиц, проекту и версии лексера.
    # Смена значений и имён при тех же типах лексем не меняет счётчики.
    scope = json.dumps(["python-1", sys.version_info[:2], name]).encode()
    key = hashlib.sha256(scope + b"\n" + block(train)).hexdigest()
    request = key.encode() + b"\n"
    if load is None:
        request += b"-\n" + block(train)
    else:
        root = os.open(load.parent, os.O_RDONLY | os.O_DIRECTORY)
        try:
            packed = project.read_file(root, load.name, MAX_BYTES, binary=True)
        finally:
            os.close(root)
        if not packed:
            raise ValueError("Неверный размер библиотеки")
        request += base64.b64encode(packed) + b"\n"
    request += block(control)
    if after is not None:
        if len(after) != 2 or not all(re.fullmatch(r"[A-Za-z_0-9]{1,64}", t) for t in after):
            raise ValueError("Для прогноза нужны два типа лексем")
        request += " ".join(after).encode() + b"\n"
    proc = call(["java", "-Xmx192m", "-jar", str(CORE), "python-spectrum"], request)
    if proc.returncode:
        raise ValueError("Проверьте сборку ядра, целостность библиотеки и соответствие корпусу")
    output = proc.stdout.splitlines()
    if len(output) != 1 + int(load is None) + int(after is not None):
        raise ValueError("Неполный ответ ядра")
    if load is None:
        packed = base64.b64decode(output.pop(0), validate=True)
    words, contexts, hits, misses, ties, unknown, top3 = map(int, output[0].split())
    points = sum(unit.count(b" ") + 2 for unit in control)
    if hits + misses + ties + unknown != points or not 0 < len(packed) <= MAX_BYTES:
        raise ValueError("Неполный ответ ядра")
    report = dict(language="python", corpus=key, training=len(train), control=len(control),
                overlaps=excluded, vocabulary=words, contexts=contexts, bytes=len(packed),
                points=points, matches=hits, deviations=misses, ties=ties, unknown=unknown,
                shortlist_hits=top3)
    if after is not None:
        length, expected, *shortlist = output[1].decode("ascii").split()
        report["prediction"] = dict(context=int(length), expected=None if expected == "-" else expected,
                                    shortlist=shortlist)
    if save is not None:
        with save.open("xb") as stream:
            stream.write(packed)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path)
    parser.add_argument("--holdout", required=True, help="Один путь из files для контроля")
    parser.add_argument("--after", nargs=2, help="Два типа лексем перед прогнозом")
    mode = parser.add_mutually_exclusive_group(required=True)
    mode.add_argument("--save", type=Path, help="Новая локальная библиотека")
    mode.add_argument("--load", type=Path, help="Сверить сохранённую библиотеку на том же корпусе")
    args = parser.parse_args()
    try:
        report = evaluate(args.manifest, args.holdout, save=args.save, load=args.load, after=args.after)
    except (ValueError, OSError, RecursionError, subprocess.TimeoutExpired) as e:
        print(str(e), file=sys.stderr)
        return 2
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
