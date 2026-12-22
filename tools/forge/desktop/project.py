"""Локальный снимок Кузницы на Linux. Разбирает только явно перечисленные файлы.
Синтаксис не подтверждает типы, сборку, связь одноимённых функций или их поведение.
"""

import argparse
import base64
from dataclasses import dataclass
import hashlib
import json
import os
import re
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


def label_pair(values):
    names = [base64.b64decode(value, validate=True).decode() for value in values]
    if len(names) != 2 or len(set(names)) != 2 or any(
            not n or not n.isprintable() or len(n) > 96 for n in names):
        raise ValueError("Некорректные имена параметров")
    return names


def parse_results(raw, paths, *, choices=False, trace=None):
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
            if trace == "--layers":
                nested = parse_sites(fields.pop(), nested=True)
                outer = parse_sites(fields.pop())
            sites = parse_sites(fields.pop()) if trace else None
            is_object = trace in ("--cloud", "--layers") and len(fields) == 5 and fields[-1] == "object"
            if is_object:
                fields.pop()
            labels = None
            if trace == "--repair" and path.endswith(".kt") and len(fields) == 5 and fields[-1].startswith("params:"):
                labels = label_pair(fields.pop().split(":")[1:])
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
            if trace == "--layers":
                fn["lambda_sites"] = nested if outer == sites else None
            if is_object:
                fn["owner_kind"] = "object"
            if labels is not None:
                if fn["parameters"] != 2:
                    raise ValueError("Число имён не совпадает с объявлением")
                fn["parameter_names"] = labels
            if sites is not None:
                fn["sites"] = sites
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


def inspect_language(language, files, *, choices=False, trace=None):
    try:
        cmd = LANGUAGES[language].command()
        if choices:
            cmd.append("--choices")
        if trace:
            cmd.append(trace)
        payload = b"".join(base64.b64encode(data) + b"\n" for data in files.values())
        with tempfile.TemporaryDirectory() as work:
            proc = subprocess.run(cmd, input=payload, capture_output=True, timeout=TIMEOUT,
                                  cwd=work, env={"KOTLIN_ANALYSIS_EXPECTED": "1.9.22"})
        if proc.returncode:
            raise ValueError("Анализатор завершился с ошибкой")
        return parse_results(proc.stdout, files, choices=choices, trace=trace)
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


def parse_sites(raw, *, nested=False):
    sites = []
    for row in raw.split(";") if raw else []:
        if nested:
            depth, row = row.split(":", 1)
            if not depth.isdigit() or int(depth) < 1:
                raise ValueError("Повреждена глубина лямбды")
        number, kind, *label = row.split(":")
        if not number.isdigit() or int(number) < 1 or len(sites) >= 65:
            raise ValueError("Некорректная позиция")
        site = dict(line=int(number), kind=kind)
        if kind in ("member", "call", "qualified") and len(label) == 1:
            name = base64.b64decode(label[0], validate=True).decode()
            if not name or len(name) > 96 or not name.isprintable():
                raise ValueError("Некорректное имя вызова")
            site["name"] = name
        elif kind == "edit" and len(label) >= 2 and label[0].isdigit():
            site.update(column=int(label[0]), op=label[1])
            if len(label) > 2:
                helpers = []
                while len(label) >= 6 and label[-2] == "via" and len(helpers) < 3:
                    helper = base64.b64decode(label[-1], validate=True).decode()
                    if not helper or not helper.isprintable() or len(helper) > 96:
                        raise ValueError("Повреждено имя второй ветви")
                    helpers.append(helper)
                    label = label[:-2]
                if helpers:
                    for key, name in zip(("via", "inner", "deepest"), reversed(helpers)):
                        site[key] = name
                    if len(helpers) < 3 and len(label) >= 7 and label[-3] == "tail":
                        if label[-2] not in ("+", "-", "*") or not re.fullmatch("0|[1-9][0-9]{0,8}", label[-1]):
                            raise ValueError("Повреждён второй шаг поправки")
                        site["tail"] = (label[-2], int(label[-1]))
                        label = label[:-3]
                if label[1] != "-" or (len(label), label[2]) not in ((4, "args"), (6, "named")):
                    raise ValueError("Неизвестная форма вызова")
                if len(label[3]) != 3 or set(label[3]) - set("012"):
                    raise ValueError("Повреждены позиции аргументов")
                if label[2] == "named":
                    site["named"] = label_pair(label[4:])
                    site["written"] = list(map(int, label[3]))
                else:
                    site["roles"] = list(map(int, label[3]))
        elif label or kind not in ("dynamic", "branch", "loop", "raise", "return"):
            raise ValueError("Неизвестный тип позиции")
        if nested:
            if kind not in ("call", "qualified", "dynamic", "member"):
                raise ValueError("Ожидался вызов внутри лямбды")
            site["depth"] = int(depth)
        sites.append(site)
    return sites


def declaration_key(revision, address, ordinal):
    """Как PersonKey, имя само по себе не задаёт личность. Ключ действует в одной редакции."""
    # Даже две перегрузки в одной строке одного файла получают разные координаты.
    data = json.dumps([revision, address, ordinal], sort_keys=True).encode()
    return hashlib.sha256(data).hexdigest()


def function_cloud(result, root, fn, by_name, files, *, layer="sites"):
    """Как Clouds, собираем по запросу и сохраняем, от кого пришло каждое упоминание."""
    language = root["language"]
    partial = any(files[row["path"]] == language for row in result["incomplete"])
    incoming, outgoing = [], []
    limited = False
    for (lang, _), group in by_name.items():
        if lang != language:
            continue
        for origin, body in group:
            own = origin == root
            sites = body[layer]
            if sites is None:
                return dict(status="mismatch", limited=True)
            if len(sites) > 64:
                limited = True
            for slot, site in enumerate(sites[:64], 1):
                # Своё место вызова видно всегда. Чужое упоминание засчитываем
                # только как гипотезу и лишь при одном адресате в разобранном языке.
                direct = site["kind"] in ("call", "qualified")
                if not own and (not direct or site["name"] != root["name"]):
                    continue
                matches = by_name.get((lang, site["name"]), []) if direct else []
                edge = dict(origin=origin, slot=slot, site=site, resolution="unknown")
                # Простое X.f() без известного типа получателя можно связать
                # только с объявленным объектом X, не с методом экземпляра класса.
                if len(matches) == 1:
                    is_object = matches[0][1].get("owner_kind") == "object"
                    if (site["kind"] == "qualified") != is_object:
                        matches = []
                if len(matches) > 1:
                    edge.update(resolution="ambiguous")
                elif matches and partial:
                    edge.update(resolution="incomplete")
                elif matches:
                    target = matches[0][0]
                    edge.update(resolution="possible", target=target)
                    if target == root:
                        if len(incoming) < 32:
                            incoming.append(edge)
                        else:
                            limited = True
                if own:
                    outgoing.append(edge)
    if layer == "lambda_sites":
        return dict(status="incomplete" if partial or limited else "matched",
                    incoming=incoming, outgoing=outgoing, limited=limited)
    return dict(result, status="located", function=root, parameters=fn["parameters"],
                signature=fn["signature"], outgoing=outgoing, incoming=incoming, limited=limited)


def zoom(manifest, symbol, *, language=None, path=None, line=None, revision=None, cloud=False, key=None,
         lambdas=False, stand=None):
    """Ветка вызовов, отдельное объявление или его облако в одной редакции. Без запуска."""
    if stand is not None and not cloud:
        raise ValueError("История относится к облаку одного объявления")
    if lambdas and not cloud:
        raise ValueError("Для приближения к лямбдам выберите облако")
    detail = path is not None
    if detail != (line is not None) or (detail and not revision):
        raise ValueError("Для уточнения нужны путь, строка и редакция")
    if key is not None and (not cloud or not revision):
        raise ValueError("Ключ требует облака и редакции")
    snapshot = read_snapshot(manifest)
    project, files, sources, _ = snapshot
    current = describe(project, files, sources)[1]
    if revision is not None and revision != current:
        return dict(status="stale")
    if detail and path not in files:
        raise ValueError("Файл вне снимка")
    result = dict(revision=current, executed=False, level="cloud" if cloud else "detail" if detail else "branch")
    trace = "--graph" if cloud else "--detail" if detail else "--trace"
    by_name = {}
    incomplete = []
    for lang in sorted(set(files.values())):
        if language is not None and lang != language:
            continue
        group = {p: sources[p] for p in files if files[p] == lang and (cloud or not detail or p == path)}
        if not group:
            continue
        mode = "--cloud" if cloud and lang == "kotlin" else trace
        rows = inspect_language(lang, group, trace="--layers" if lambdas else mode)
        for p, row in rows.items():
            if row["status"] != "parsed":
                incomplete.append(dict(path=p, status=row["status"]))
                continue
            for ordinal, fn in enumerate(row["functions"], 1):
                address = dict(language=lang, path=p, line=fn["line"], name=fn["name"])
                if cloud:
                    address["key"] = declaration_key(current, address, ordinal)
                by_name.setdefault((lang, fn["name"]), []).append((address, fn))
    if snapshot != read_snapshot(manifest):
        return dict(status="stale")
    roots = [(addr, fn) for (_, name), group in by_name.items()
             if name == symbol or (cloud and name.rsplit(".", 1)[-1] == symbol)
             for addr, fn in group
             if (not detail or (addr["path"] == path and addr["line"] == line))
             and (key is None or addr["key"] == key)]
    result.update(incomplete=incomplete)
    if len(roots) != 1:
        return dict(result, status="ambiguous" if roots else "unknown",
                    matches=[addr for addr, _ in roots[:12]], limited=len(roots) > 12)
    root, fn = roots[0]
    if cloud:
        if stand is not None:
            import function_history
            result["history"] = function_history.recall(stand, manifest, {root["key"]})
            if snapshot != read_snapshot(manifest):
                return dict(status="stale")
        if lambdas:
            result["lambdas"] = function_cloud(result, root, fn, by_name, files, layer="lambda_sites")
        return function_cloud(result, root, fn, by_name, files)
    if detail:
        return dict(result, status="located", function=root, parameters=fn["parameters"],
                    signature=fn["signature"], sites=fn["sites"][:64], limited=len(fn["sites"]) > 64)

    # Одноимённые функции разных языков не соединяем. Ребро по имени
    # остаётся гипотезой даже при единственном совпадении в выборке.
    queue = [(root, fn, 0)]
    visited = set()
    edges = []
    limited = False
    while queue:
        node, fn, depth = queue.pop(0)
        key = (node["path"], node["line"], node["name"])
        if key in visited:
            continue
        visited.add(key)
        if depth == 3 and fn["sites"]:
            limited = True
            continue
        for site in fn["sites"]:
            if len(edges) >= 32:
                limited = True
                break
            matches = by_name.get((node["language"], site.get("name")), []) if site["kind"] == "call" else []
            edge = dict(origin=node, site=site, resolution="ambiguous" if matches else "unknown")
            if len(matches) == 1:
                target, body = matches[0]
                edge.update(resolution="possible", target=target)
                queue.append((target, body, depth + 1))
            edges.append(edge)
    return dict(result, status="located", function=root, edges=edges, limited=limited)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("manifest", type=Path, help="Описание проекта в JSON")
    parser.add_argument("--contract", help="Имя JSON с требованиями рядом с описанием проекта")
    parser.add_argument("--branch", help="Имя функции для поиска ветки вызовов")
    parser.add_argument("--language", choices=LANGUAGES)
    parser.add_argument("--path")
    parser.add_argument("--line", type=int)
    parser.add_argument("--revision")
    parser.add_argument("--cloud", action="store_true", help="Связи одного объявления внутри снимка")
    parser.add_argument("--lambdas", action="store_true", help="Сверить карту и показать вызовы в лямбдах")
    parser.add_argument("--stand", type=Path, help="Сверить облако с местной историей ремонта")
    parser.add_argument("--key", help="Ключ объявления из облака той же редакции")
    args = parser.parse_args()
    if args.stand is not None and not args.cloud:
        parser.error("--stand требует --cloud")
    if args.lambdas and not args.cloud:
        parser.error("--lambdas требует --cloud")
    if args.branch and args.contract or not args.branch and (args.cloud or any(
            x is not None for x in (args.language, args.path, args.line, args.revision, args.key))):
        parser.error("Ветка требует --branch и разбирается отдельно от --contract")
    try:
        if args.branch:
            report = zoom(args.manifest, args.branch, language=args.language,
                          path=args.path, line=args.line, revision=args.revision, cloud=args.cloud, key=args.key,
                          lambdas=args.lambdas, stand=args.stand)
        else:
            report = inspect_project(args.manifest, args.contract)
    except (OSError, ValueError, RecursionError) as e:
        print(json.dumps(dict(status="rejected", reason=str(e)), ensure_ascii=False))
        return 2
    print(json.dumps(report, ensure_ascii=False, indent=2))
    return 0 if report["status"] in ("parsed", "declarations_match", "located") else 1


if __name__ == "__main__":
    sys.exit(main())
