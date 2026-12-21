"""Два словаря Кузницы. Сборка по открытым данным, независимый контроль и локальный прогноз."""

import argparse
import base64
import hashlib
import json
import os
from pathlib import Path
import shutil
import subprocess
import sys
import sysconfig
import zipfile

import project
import python_spectrum as spectrum

PARTS = ("project.gz", "reference.gz", "mirror.gz")
METRICS = ("contexts", "points", "first_before", "first_after", "three_before", "three_after",
           "queries", "added_slots", "delegated", "gains", "losses", "unknown_before", "empty_after")
# Отдельные объявленные пределы стенда для установленной стандартной библиотеки.
MAX_FILES, MAX_BYTES, MAX_POINTS = 2048, 24 << 20, 2_000_000


def standard(language):
    if language == "python":
        root = Path(sysconfig.get_path("stdlib"))
        fd = os.open(root, os.O_RDONLY | os.O_DIRECTORY)
        try:
            for folder, dirs, names in os.walk(root):
                dirs[:] = sorted(set(dirs) - {"site-packages", "dist-packages", "__pycache__"})
                for filename in sorted(names):
                    if filename.endswith(".py"):
                        path = (Path(folder) / filename).relative_to(root).as_posix()
                        yield project.read_file(fd, path, 1 << 20)
        finally:
            os.close(fd)
    else:
        home = os.getenv("KOTLIN_HOME")
        if not home and not shutil.which("kotlinc"):
            raise FileNotFoundError("Нужен Kotlin 1.9.22 с исходниками стандартной библиотеки")
        root = Path(home) if home else Path(shutil.which("kotlinc")).resolve().parents[1]
        with zipfile.ZipFile(root / "lib/kotlin-stdlib-sources.jar") as archive:
            for item in archive.infolist():
                if item.filename.endswith(".kt"):
                    if item.file_size > 1 << 20:
                        raise ValueError("Превышен размер файла Kotlin")
                    yield archive.read(item)


def analyze(language, files):
    if language == "python":
        cmd = [*project.python_command(), "--tokens"]
    else:
        build = spectrum.CORE.parent
        cmd = ["java", "-Xmx384m", "-Djava.library.path=" + str(build),
               "-jar", str(build / "forge-units.jar")]
    data = bytearray()
    size = 0
    count = 0
    for count, source in enumerate(files, 1):
        size += len(source)
        if count > MAX_FILES or size > MAX_BYTES:
            raise ValueError("Корпус превышает предел стенда")
        data.extend(base64.b64encode(source) + b"\n")
    proc = spectrum.call(cmd, data)
    if proc.returncode:
        raise ValueError(f"{language} — проверьте синтаксис и наличие разборщика")
    rows = iter(proc.stdout.splitlines())
    left = MAX_POINTS
    for _ in range(count):
        result = set()
        for row in rows:
            if row == b"-":
                break
            left -= row.count(b" ") + 2
            if left < 0:
                raise ValueError("Слишком много лексем")
            result.add(row)
        else:
            raise ValueError("Нет границы файла")
        yield result
    if next(rows, None) is not None:
        raise ValueError("Лишний ответ разборщика")


def run(payload):
    proc = spectrum.call(["java", "-Xmx384m", "-jar", str(spectrum.CORE), "dictionaries"], payload)
    if proc.returncode:
        raise ValueError("Ядро не приняло словари или корпус")
    return proc.stdout.splitlines()


def digest(raw):
    return hashlib.sha256(raw).hexdigest()


def build(manifest, language, calibration, holdout, dest, reference=None):
    name, _, files, _ = project.read_snapshot(manifest, language=language)
    selected = calibration + holdout
    if (not calibration or not holdout or len(set(selected)) != len(selected)
            or not set(selected) < files.keys()):
        raise ValueError("Разделите файлы на проект, сверку и контроль без повторов")
    local, mirror, test = set(), set(), set()
    for path, rows in zip(files, analyze(language, files.values()), strict=True):
        group = test if path in holdout else mirror if path in calibration else local
        group.update(rows)
    inputs = (project.read_snapshot(reference, language=language)[2].values()
              if reference is not None else standard(language))
    other = set()
    for rows in analyze(language, inputs):
        other.update(rows)
    # Отложенные формы не служат свидетельством, если словарь уже видел их.
    seen = local | other
    votes = mirror - seen
    control = test - seen - mirror
    groups = [local, other, votes, control]
    if not all(groups):
        raise ValueError("После исключения копий нет независимых объявлений в одной из групп")
    if sum(row.count(b" ") + 2 for row in local | votes) > MAX_POINTS:
        raise ValueError("Лимит полного проектного словаря превышен")
    blocks = [spectrum.block(sorted(group)) for group in groups]
    lexer = list(sys.version_info[:2]) if language == "python" else "fwcd"
    scope = json.dumps([1, name, language, lexer]).encode()
    # Контроль не меняет ни ключ, ни байты трёх ресурсов.
    key = language + "-" + digest(b"\n".join([scope, *blocks[:3]]))
    *packed, raw = run(b"fit\n" + key.encode() + b"\n" + b"".join(blocks))
    parts = {k: base64.b64decode(v, validate=True) for k, v in zip(PARTS, packed, strict=True)}
    metrics = dict(zip(METRICS, map(int, raw.split()), strict=True))
    if (metrics["points"] != sum(row.count(b" ") + 2 for row in control)
            or any(not 0 < len(b) <= spectrum.MAX_BYTES for b in parts.values())):
        raise ValueError("Неполный ответ ядра")
    meta = dict(key=key, hashes={k: digest(v) for k, v in parts.items()})
    # Индекс пишется последним. Неполный набор не откроется для прогноза.
    dest.mkdir()
    for part, data in parts.items():
        with (dest / part).open("xb") as stream:
            stream.write(data)
    with (dest / "index.json").open("x") as stream:
        json.dump(meta, stream)
    return dict(key=key, units=dict(zip(("project", "reference", "mirror", "control"), map(len, groups))),
                excluded=dict(mirror=len(mirror)-len(votes), control=len(test)-len(control)),
                bytes={k: len(v) for k, v in parts.items()}, **metrics)


def predict(folder, language, after):
    if len(after) != 2 or not all(0 < len(s) <= 64 and s.isprintable() and not any(
            c.isspace() for c in s) for s in after):
        raise ValueError("Нужны два типа лексем")
    root = os.open(folder, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        meta = json.loads(project.read_file(root, "index.json", 2048), object_pairs_hook=project.unique)
        if (not isinstance(meta, dict) or type(meta.get("key")) is not str
                or not meta["key"].startswith(language + "-") or not isinstance(meta.get("hashes"), dict)):
            raise ValueError("Другой язык или повреждённый индекс")
        payload = [b"query", meta["key"].encode()]
        for part in PARTS:
            blob = project.read_file(root, part, spectrum.MAX_BYTES, binary=True)
            if digest(blob) != meta["hashes"].get(part):
                raise ValueError("Не совпал отпечаток " + part)
            payload.append(base64.b64encode(blob))
    finally:
        os.close(root)
    row, = run(b"\n".join([*payload, *(s.encode() for s in after)]) + b"\n")
    reason, local, other, neither, leader, *shortlist = row.decode().split("\t")
    return dict(key=meta["key"], reason=reason, expected=leader or None, shortlist=shortlist,
                evidence=dict(project=int(local), reference=int(other), neither=int(neither)))


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("language", choices=("kotlin", "python"))
    commands = parser.add_subparsers(dest="action", required=True)
    fit = commands.add_parser("build")
    fit.add_argument("manifest", type=Path)
    fit.add_argument("--reference", type=Path, help="Свой общий корпус вместо установленной библиотеки")
    fit.add_argument("--mirror", nargs="+", required=True)
    fit.add_argument("--holdout", nargs="+", required=True)
    fit.add_argument("--save", type=Path, required=True)
    query = commands.add_parser("predict")
    query.add_argument("folder", type=Path)
    query.add_argument("--after", nargs=2, required=True)
    args = parser.parse_args()
    try:
        if args.action == "build":
            report = build(args.manifest, args.language, args.mirror, args.holdout, args.save, args.reference)
        else:
            report = predict(args.folder, args.language, args.after)
    except (OSError, ValueError, RecursionError, subprocess.TimeoutExpired, zipfile.BadZipFile) as exc:
        print(str(exc), file=sys.stderr)
        return 2
    print(json.dumps(report, indent=2))
    return 0


if __name__ == "__main__":
    sys.exit(main())
