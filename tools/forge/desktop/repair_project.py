"""F33. Ремонт снимка по примерам. До подтверждения доступен только статический разбор."""

import argparse
import difflib
import hashlib
import io
from itertools import combinations
import json
import os
from pathlib import Path
import re
import subprocess
import zipfile

import integer_ops
import mixed
import project
import run_order

# Одна проба проверяет весь открытый набор. Две финальные проверки вне бюджета поиска.
TRIALS = 16
OPTIONS = {
    "True": ("False",), "False": ("True",), "true": ("false",), "false": ("true",),
    "+": ("-", "*"), "-": ("+", "*"), "*": ("+", "-"), "/": ("*",), "//": ("*",), "%": ("*",),
    ">": (">=", "<", "<="), ">=": (">", "<=", "<"), "<": ("<=", ">", ">="), "<=": ("<", ">=", ">"),
    "==": ("!=",), "!=": ("==",), "and": ("or",), "or": ("and",), "&&": ("||",), "||": ("&&",),
}


def scalar(x):
    return (type(x) is bool or type(x) is int and -(2**31) <= x < 2**31
            or type(x) is str and len(x) <= 1024 and len(x.encode()) <= 4096)


def valid_input(value):
    return scalar(value) or (type(value) is list and len(value) <= 64
                             and all(map(integer_ops.int32, value)))


def read(manifest, tests, controls):
    name, files, sources, _ = project.read_snapshot(manifest)
    if len(set(files.values())) != 1:
        raise ValueError("Для совместного запуска нужен один язык")
    # Имена в архиве должны оставаться однозначными и при распаковке на Windows.
    if len({s.casefold() for s in files}) != len(files) or any(":" in s for s in files):
        raise ValueError("Конфликт имён файлов")
    revision = project.describe(name, files, sources)[1]
    public, control = map(mixed.read_controls, (tests, controls))
    seen = set()
    for suite in (public, control):
        if type(suite) is not list or not 1 <= len(suite) <= 64:
            raise ValueError("Нужны открытые и отдельные контрольные примеры")
        for case in suite:
            if type(case) is not list or len(case) != 3:
                raise ValueError("Нужны функция, аргументы и ожидаемый ответ")
            fn, args, expected = case
            if (not isinstance(fn, str) or not re.fullmatch(r"[a-zA-Z_]\w{0,95}", fn, re.ASCII)
                    or type(args) is not list or len(args) > 16 or not all(map(valid_input, args)) or not scalar(expected)):
                raise ValueError("Некорректный пример")
            key = json.dumps(case[:2])
            if key in seen:
                raise ValueError("Повтор входа")
            seen.add(key)
    digest = hashlib.sha256(json.dumps(["F33-v4", revision, public, control]).encode()).hexdigest()
    return name, files, sources, revision, public, control, digest


def analyze(language, sources, tests):
    report = project.inspect_language(language, sources, trace="--graph")
    functions, graph = {}, {}
    for path, part in report.items():
        if part["status"] != "parsed":
            raise ValueError("Разбор не завершён")
        for fn in part["functions"]:
            name = fn["name"]
            if name in functions or len(fn["sites"]) > 64:
                raise ValueError("Неоднозначная функция или неполный граф")
            functions[name] = (path, fn)
            graph[name] = set()
            for site in fn["sites"]:
                if site["kind"] == "call":
                    graph[name].add(site["name"])
                elif site["kind"] != "edit":
                    raise ValueError("Косвенный вызов")
    # Конструктор принимает только значения полей. Код инициализации проверяется
    # в Sandbox отдельно. Сами методы остаются в графе под именем Класс.метод.
    classes = {name.split(".")[0] for name in graph if "." in name}
    if classes.intersection(graph):
        raise ValueError("Класс и функция с одинаковым именем")
    for edges in graph.values():
        edges.difference_update(classes)
    # Снизу исключаем листья. Неразрешённые вызовы и циклы не считаем полной цепочкой.
    pending = {name: set(edges) for name, edges in graph.items()}
    parents = {name: set() for name in graph}
    for name, edges in graph.items():
        for callee in edges:
            if callee not in graph:
                raise ValueError("Внешний вызов")
            parents[callee].add(name)
    queue = [name for name in graph if not pending[name]]
    for leaf in queue:
        for parent in parents[leaf]:
            pending[parent].remove(leaf)
            if not pending[parent]:
                queue.append(parent)
    if len(queue) != len(graph):
        raise ValueError("Цикл вызовов")
    paths = []
    for root, args, _ in tests:
        if root not in functions or functions[root][1]["parameters"] != len(args):
            raise ValueError("Нет точки входа с такими параметрами")
        distances = {root: 0}
        for name in reversed(queue):
            if name in distances:
                for child in graph[name]:
                    distances[child] = max(distances.get(child, 0), distances[name] + 1)
        paths.append(distances)
    return functions, paths


def focus(language, original, functions, routes, failed):
    """Уточняем только ветки с расхождением. После принятой правки множество ошибок лишь сужается."""
    targets = set().union(*(routes[i] for i in failed))
    files = sorted({functions[name][0] for name in targets})
    details = project.inspect_language(language, {p: original[p] for p in files}, trace="--repair")
    found = set()
    for path, part in details.items():
        if part["status"] != "parsed":
            raise Stop("incomplete")
        for fn in part["functions"]:
            name = fn["name"]
            if name not in targets:
                continue
            previous = functions[name]
            if (previous[0] != path or previous[1]["line"] != fn["line"] or len(fn["sites"]) > 64
                    or previous[1]["sites"] != [s for s in fn["sites"] if s["kind"] != "edit"]):
                raise Stop("incomplete")
            functions[name] = path, fn
            found.add(name)
    if found != targets:
        raise Stop("incomplete")
    return dict(files=len(files), functions=len(targets))


def witness(functions, route, name):
    """Один возможный путь от входа. Статический граф не доказывает посещение ветки."""
    chain = [name]
    while route[name]:
        name = min(parent for parent, depth in route.items()
                   if depth == route[name] - 1 and any(site.get("name") == name
                                                      for site in functions[parent][1]["sites"]))
        chain.append(name)
    return list(reversed(chain))


def candidates(functions, paths, failed, used):
    # Сверху — провалившиеся примеры. Снизу — общие зависимости этих входов.
    def rank(name):
        hits = [paths[i][name] for i in failed if name in paths[i]]
        return -len(hits), sum(name in p for p in paths) - len(hits), -sum(hits), functions[name][0], name

    for name in sorted(set().union(*(paths[i] for i in failed)), key=rank):
        path, fn = functions[name]
        for site in fn["sites"]:
            if site["kind"] != "edit":
                continue
            key = path, site["line"], site["column"]
            if key in used:
                continue
            language = "python" if path.endswith(".py") else "kotlin"
            operation = integer_ops.lookup(language, site["op"])
            if operation in integer_ops.UPDATE_ALTERNATIVES:
                other = integer_ops.UPDATE_ALTERNATIVES[operation]
                yield key, dict(path=path, function=name, line=key[1], column=key[2],
                                old=site["op"], new=getattr(other, language), operation=other.key)
                continue
            for new in OPTIONS[site["op"]]:
                yield key, dict(path=path, function=name, line=key[1], column=key[2],
                                old=site["op"], new=new)


class RepairBoards:
    """Наблюдения относятся только к текущей копии. После любой принятой
    правки обе доски начинают заново с оставшихся расхождений.
    """

    def __init__(self, routes, failed, baseline):
        self.routes = routes
        self.failed = failed
        self.baseline = baseline
        self.singles = []

    def observe(self, move, values):
        # Одиночная замена сохранила набор ошибок, но могла изменить сам
        # неверный ответ. Передаём Б номера таких входов на ветке функции.
        name = move[1]["function"]
        affected = {i for i in self.failed if name in self.routes[i]
                    and different(values[i], self.baseline[i])}
        if affected:
            self.singles.append((move, affected))

    def moves(self, functions, used):
        # А сохраняет прежний порядок. При первом улучшении перебор прекращается.
        for move in candidates(functions, self.routes, self.failed, used):
            yield (move,), None
        # Б использует остаток бюджета. Из не более чем TRIALS наблюдений
        # раньше проверяем пары с большим числом общих контрпримеров.
        pairs = []
        for (a, left), (b, right) in combinations(self.singles, 2):
            common = left & right
            if common and a[1]["function"] != b[1]["function"]:
                pairs.append(((a, b), common))
        yield from sorted(pairs, key=lambda pair: -len(pair[1]))


def different(a, b):
    # В Python True == 1, но это разные ответы программы.
    return type(a) is not type(b) or a != b


class Rejections:
    """Отказы только этого заказа. Повтор исключает конкретный открытый пример,
    на котором правка сломала работавшую ветку. Ошибки среды сюда не попадают.
    """

    def __init__(self, functions, routes):
        self.paths = [{functions[name][0] for name in route} for route in routes]
        self.records = {}
        self.skipped = 0

    def remember(self, attempt, sources, regressions):
        for i in sorted(regressions):
            if attempt[0] in self.paths[i]:
                # Снимки неизменяемы. Храним ссылки на байты файлов, общие с основной копией.
                self.records[attempt] = {path: sources[path] for path in self.paths[i]}
                break

    def blocked(self, attempt, sources):
        previous = self.records.get(attempt)
        if previous and all(sources[path] == data for path, data in previous.items()):
            self.skipped += 1
            return True
        return False


def edited(original, changes):
    # Все координаты относятся к оригиналу. Справа налево длина замены не сдвигает соседей.
    result = original.copy()
    for path in {c["path"] for c in changes}:
        data = original[path]
        codec = "utf-8-sig" if data.startswith(b"\xef\xbb\xbf") else "utf-8"
        rows = re.split(r"(\r\n|\r|\n)", data.decode(codec))
        for change in sorted((c for c in changes if c["path"] == path), key=lambda c: -c["column"]):
            i, j, old = 2 * (change["line"] - 1), change["column"], change["old"]
            if i >= len(rows) or not rows[i].startswith(old, j):
                raise ValueError("Устаревшая позиция")
            rows[i] = rows[i][:j] + change["new"] + rows[i][j+len(old):]
        result[path] = "".join(rows).encode(codec)
    return result


def answers(raw, count):
    lines = raw.splitlines()
    if len(raw) > 400000 or len(lines) != 2 or lines[0] != b"ready":
        raise ValueError("Неполный ответ Sandbox")
    values = json.loads(lines[1].decode("ascii"))
    if type(values) is not list or len(values) != count or not all(map(scalar, values)):
        raise ValueError("Повреждённый результат")
    return values


def archive(name, files, original, sources, public, report):
    diff = []
    for path in files:
        if original[path] != sources[path]:
            diff.extend(difflib.unified_diff(original[path].decode().splitlines(True),
                                             sources[path].decode().splitlines(True), "a/"+path, "b/"+path))
    note = [f"Проект «{name}». Исправлена отдельная копия.",
            f'В проекте {report["files"]} файлов и {report["functions"]} функций. '
            f'Подробно проверил {report["focus"]["functions"]} функций '
            f'в {report["focus"]["files"]} файлах.',
            "До ремонта расходились примеры № " + ", ".join(map(str, report["failed_before"])) + "."]
    if report["skipped"]:
        note.append(f'По предыдущим отказам пропущено повторных проб — {report["skipped"]}.')
    if report["pair_trials"]:
        note.append(f'Доска Б проверяла пары правок. Число проб — {report["pair_trials"]}.')
    prev_pair = None
    for c in report["changes"]:
        if "pair" in c and c["pair"] != prev_pair:
            prev_pair = c["pair"]
            note.append(f'Проба № {prev_pair}. По отдельности следующие две правки меняли ответ '
                        f'на примере № {c["witness"]}, но ошибка оставалась. '
                        'Вместе они исправили примеры № ' + ", ".join(map(str, c["fixed"])) + ".")
        if "operation" in c:
            op = integer_ops.lookup(report["language"], c["new"])
            note.append("Операция — " + op.meaning + ".")
            a, b = op.witness
            pair = integer_ops.compare(op, a, b)
            note.append(f'Пример различия языков для Int при {a} {c["new"]} {b} — '
                        f'Kotlin даст {pair["kotlin"]}, Python даст {pair["python"]}.')
        note.append("Путь по коду — " + " → ".join(c["chain"]) + ".")
        note.append(f'{c["path"]}, строка {c["line"]}, {c["function"]} — {c["old"]} → {c["new"]}.')
        if "pair" not in c:
            note.append("Теперь проходят примеры № " + ", ".join(map(str, c["fixed"])) + ".")
    note.append(f'Повторно прошли все {len(public)} открытых и {report["controls"]} контрольных примеров.')
    data = io.BytesIO()
    with zipfile.ZipFile(data, "w", zipfile.ZIP_DEFLATED) as z:
        for path, content in sources.items():
            z.writestr("project/" + path, content)
        z.writestr("project/project.json", json.dumps(dict(project=name, files=list(files),
                                                          languages=sorted(set(files.values())))))
        z.writestr("tests.json", json.dumps(public, ensure_ascii=False))
        z.writestr("repair.txt", "\n".join(note) + "\n")
        z.writestr("repair.diff", "".join(diff))
        z.writestr("receipt.json", json.dumps(report, ensure_ascii=False, indent=2))
    return data.getvalue()


class Stop(Exception):
    pass


def repair(manifest, tests, controls, *, stand=None, confirm=None, out=None, allowed=lambda: True):
    """Без подтверждения показываем только объём работы. Выдача всегда в отдельный каталог."""
    paths = manifest, tests, controls
    name, files, original, revision, public, control, plan = read(*paths)
    language = next(iter(files.values()))
    if confirm is not None and plan != confirm:
        return dict(status="stale")
    functions, routes = analyze(language, original, public + control)
    routes = routes[:len(public)]  # Даже имена входов контроля не влияют на порядок проб.
    report = dict(status="planned", revision=revision, language=language, files=len(files),
                  functions=len(functions), tests=len(public), controls=len(control), trials=0, pair_trials=0)
    if confirm is None:
        return dict(report, plan=plan)
    if stand is None or out is None or out.resolve().is_relative_to(manifest.parent.resolve()):
        raise ValueError("Нужны стенд и отдельный каталог выдачи")

    def guard():
        if not allowed():
            raise Stop("revoked")
        if read(*paths)[-1] != plan:
            raise Stop("stale")

    def check(sources, suite, *, trial=False):
        guard()
        payload = dict(language=language, program={p: b.decode("utf-8-sig") for p, b in sources.items()},
                       tests=[row[:2] for row in suite])
        values = mixed.invoke(boundary, language, payload, lambda raw: answers(raw, len(suite)))
        if isinstance(values, dict):
            if trial and values["status"] in ("compile_error", "unsupported"):
                return None
            raise Stop(values["status"])
        wrong = {i for i, (_, _, expected) in enumerate(suite) if different(values[i], expected)}
        return wrong, values

    def numbers(indices):
        return [i+1 for i in sorted(indices)]

    rejected = Rejections(functions, routes)
    try:
        guard()
        boundary = mixed.checked_boundary(stand)
        if boundary is None:
            raise Stop("blocked")
        changes, used = [], set()
        current = original
        failed, baseline = check(original, public)
        report["failed_before"] = numbers(failed)
        if not failed:
            raise Stop("no_failure")
        guard()
        report["focus"] = focus(language, original, functions, routes, failed)
        while failed:
            boards = RepairBoards(routes, failed, baseline)
            for group, common in boards.moves(functions, used):
                attempt = None
                if common is None:
                    key, candidate = group[0]
                    attempt = (*key, candidate["new"])
                    if rejected.blocked(attempt, current):
                        continue
                if report["trials"] >= TRIALS:
                    raise Stop("limit")
                report["trials"] += 1
                if common is not None:
                    report["pair_trials"] += 1
                proposal = edited(original, changes + [item for _, item in group])
                outcome = check(proposal, public, trial=True)
                if outcome is None:
                    continue
                remaining, values = outcome
                if remaining - failed:
                    if attempt is not None:
                        rejected.remember(attempt, current, remaining - failed)
                    continue
                fixed = failed - remaining
                if not fixed:
                    if common is None:
                        boards.observe(group[0], values)
                    continue
                # Пара обязана исправить общий контрпример. Совпадения балла
                # или одного лишь пути в статическом графе недостаточно.
                if common is not None:
                    if fixed.isdisjoint(common):
                        continue
                    shared = min(fixed & common)
                for key, candidate in group:
                    name = candidate["function"]
                    if common is None:
                        possible = [i for i in sorted(fixed) if name in routes[i]]
                        if not possible:
                            raise Stop("unexplained")
                        i = max(possible, key=lambda i: routes[i][name])
                    else:
                        i = shared
                    change = dict(candidate, fixed=numbers(fixed), chain=witness(functions, routes[i], name))
                    if common is not None:
                        change.update(pair=report["trials"], witness=i+1)
                    changes.append(change)
                    used.add(key)
                current, failed, baseline = proposal, remaining, values
                break
            else:
                raise Stop("no_progress")
        if check(current, public)[0]:
            raise Stop("unstable")
        # Закрытый набор не участвует в подборе. После отказа не ищем другой вариант.
        if check(current, control)[0]:
            raise Stop("control_failed")
        report.update(status="verified", changes=changes, skipped=rejected.skipped, result=project.describe(name, files, current)[1])
        data = archive(name, files, original, current, public, report)
        guard()
        fd = os.open(out, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if Path(f"/proc/self/fd/{fd}").resolve(strict=True).is_relative_to(manifest.parent.resolve()):
                raise Stop("invalid_output")
            run_order.publish(fd, "result.zip", data)
        finally:
            os.close(fd)
        return report
    except Stop as stop:
        result = dict(status=str(stop), trials=report["trials"], skipped=rejected.skipped)
        if report["pair_trials"]:
            result["pair_trials"] = report["pair_trials"]
        return result
    except FileExistsError:
        return dict(status="exists")
    except subprocess.TimeoutExpired:
        return dict(status="timeout")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("manifest", "tests", "controls"):
        parser.add_argument(key, type=Path)
    parser.add_argument("--stand", type=Path)
    parser.add_argument("--confirm")
    parser.add_argument("--out", type=Path)
    try:
        result = repair(**vars(parser.parse_args()))
    except (ValueError, OSError, RecursionError, RuntimeError):
        result = dict(status="unavailable")
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result["status"] in ("planned", "verified") else 1


if __name__ == "__main__":
    raise SystemExit(main())
