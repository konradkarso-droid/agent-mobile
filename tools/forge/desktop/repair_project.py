"""F33. Ремонт снимка по примерам. До подтверждения доступен только статический разбор."""

import argparse
from collections import deque
from contextlib import contextmanager
from contextvars import ContextVar
from copy import deepcopy
import difflib
import fcntl
import hashlib
import io
from itertools import chain, combinations, islice
import json
import math
import os
from pathlib import Path
import re
import subprocess
import sys
import uuid
import zipfile

import call_mirror
import function_history
import integer_ops
import mixed
import open_evidence
import operand_mirror
import project
import project_lessons
import run_order
import self_correction

# Одна проба проверяет весь открытый набор. Две финальные проверки вне бюджета поиска.
TRIALS = 16
OPTIONS = {
    "is": ("is not",), "is not": ("is",),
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
    digest = fingerprint(["F33-v11", str(manifest.resolve()), revision, public, control])
    return name, files, sources, revision, public, control, digest


# Стенд может передать статический разбор от прогноза к плану и пробам
# одного заказа. Не запоминаем результаты запуска, маршруты примеров,
# подтверждение плана или содержимое книги. Вне опыта каждый раз запускаем
# анализатор. Для каждого режима держим только последний успешный разбор.
_analysis = ContextVar("f33_analysis", default=None)


@contextmanager
def analysis_pass(*, reuse):
    if type(reuse) is not bool or _analysis.get() is not None:
        raise ValueError("Нужен отдельный проход разбора")
    stats = dict(calls=0, reused=0)
    cache = {}
    token = _analysis.set((reuse, cache, stats))
    try:
        yield stats
    finally:
        cache.clear()
        _analysis.reset(token)


def _inspect(language, files, trace):
    active = _analysis.get()
    if active is None:
        return project.inspect_language(language, files, trace=trace)
    reuse, cache, stats = active
    # Порядок файлов задаёт соответствие ответов анализатора. Сравниваем
    # сами байты, включая пробелы и окончания строк, без нормализации.
    key = language, tuple((name, bytes(data)) for name, data in files.items())
    old = cache.get(trace)
    if old is not None and old[0] == key:
        stats["reused"] += 1
        return deepcopy(old[1])
    if old is not None:
        cache.clear()
    stats["calls"] += 1
    result = project.inspect_language(language, files, trace=trace)
    if reuse and files and result.keys() == files.keys() and all(
            part.get("status") == "parsed" for part in result.values()):
        cache[trace] = key, deepcopy(result)
    return result


def analyze(language, sources, tests):
    report = _inspect(language, sources, "--graph")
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
    details = _inspect(language, {p: original[p] for p in files}, "--repair")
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
        return -len(hits), sum(name in p for p in paths) - len(hits), -sum(hits)

    def width(name):
        # Начинаем круг с меньшего числа оставшихся одиночных замен.
        path, fn = functions[name]
        return sum(len(OPTIONS.get(site["op"], (None,))) for site in fn["sites"]
                   if site["kind"] == "edit" and (path, site["line"], site["column"]) not in used)

    def options(name):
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

    # При равной опоре на примеры один длинный файл мог исчерпать весь
    # бюджет раньше соседа. По одной правке на функцию в пределах ничьей.
    ties = {}
    for name in set().union(*(paths[i] for i in failed)):
        ties.setdefault(rank(name), []).append(name)
    for priority in sorted(ties):
        group = ties[priority]
        if len(group) > 1:
            group.sort(key=lambda name: (width(name), name))
        active = deque(options(name) for name in group)
        while active:
            moves = active.popleft()
            move = next(moves, None)
            if move is not None:
                yield move
                active.append(moves)


def fingerprint(fields):
    return hashlib.sha256(json.dumps(fields).encode()).hexdigest()


def calls(fn):
    return [s["name"] for s in fn["sites"] if s["kind"] == "call"]


def pair_shape(scope, group, functions):
    """Два связанных узла из разбора PSI или AST. Учитываем направление
    вызова, сигнатуры, порядок операций и место замен. Без имён и строк.
    По этому описанию нельзя проверить аргументы и порядок вычисления.
    """
    def profile(fn, key, name):
        sites = fn["sites"]
        slot = next(i for i, site in enumerate(sites) if site["kind"] == "edit" and
                    (site["line"], site["column"]) == key[1:])
        return ("." in name, fn["parameters"], fn["signature"], slot,
                [site.get("op", "call") for site in sites])

    for (caller, outer), (callee, inner) in (group, group[::-1]):
        parent = functions[outer["function"]][1]
        child = functions[inner["function"]][1]
        if calls(parent) == [inner["function"]] and not calls(child):
            shape = fingerprint(["structure-1", scope, caller[0] == callee[0],
                                 profile(parent, caller, outer["function"]),
                                 profile(child, callee, inner["function"])])
            return shape, fingerprint([shape, outer["new"], inner["new"]])
    return None


class PairHistory:
    """Подсказки порядка для F33. Никаких исходников, путей или примеров в журнале.
    Повреждение памяти отключает ускорение. Подсказка не заменяет проверку в Sandbox.
    """

    FILE = "forge-pairs-v1.json"
    LIMIT = 24  # Объявленный предел, как у истории проб на телефоне.

    def __init__(self, stand, manifest, project_name, language):
        self.home = stand / ".stand"
        self.scope = fingerprint(["pair-1", str(manifest.resolve()), project_name, language])
        self.known = {}
        self.transfers = {}
        self.shape_trials = 0
        self.conflicts = set()
        self.withdraw = set()
        self.learn = {}
        self.forget = set()
        self.early = 0
        self.available = False
        try:
            if self.home.resolve().is_relative_to(manifest.parent.resolve()):
                return
            fd = self.directory()
            try:
                self.known = self.load(fd)
                self.available = True
            finally:
                os.close(fd)
        except (OSError, ValueError, RecursionError, RuntimeError):
            pass

    def directory(self):
        return os.open(self.home, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)

    def load(self, fd):
        try:
            raw = project.read_file(fd, self.FILE, 8192)
        except FileNotFoundError:
            return {}
        rows = json.loads(raw)
        if type(rows) is not list or len(rows) > self.LIMIT:
            raise ValueError("Повреждена история пар")
        records = {}
        for row in rows:
            # Прежняя строка пригодна только для точного сравнения.
            fields = [row] if isinstance(row, str) else row
            if (type(fields) is not list or len(fields) not in (1, 3) or
                    not all(isinstance(k, str) and re.fullmatch("[a-f0-9]{64}", k) for k in fields)
                    or fields[0] in records):
                raise ValueError("Повреждена запись пары")
            records[fields[0]] = tuple(fields[1:]) or None
        return records

    def prefer(self, key, group, functions, used):
        if key in self.known:
            return key not in self.forget
        # После принятой правки старый статический разбор непригоден
        # для переноса. Точное сравнение с новой копией остаётся доступно.
        if used:
            return False
        pattern = pair_shape(self.scope, group, functions)
        if not pattern:
            return False
        shape, change = pattern
        votes = {item[1] for item in self.known.values() if item and item[0] == shape}
        if len(votes) > 1:
            self.conflicts.add(shape)
        if votes != {change}:
            return False
        self.transfers[key] = shape
        return True

    def reject(self, key):
        if key in self.known:
            self.forget.add(key)
        elif key in self.transfers:
            # Отвергнут перенос, исходный проверенный случай остаётся точным.
            self.withdraw.add(self.transfers[key])

    def counts(self):
        return dict(early_pairs=self.early, shape_trials=self.shape_trials, shape_conflicts=len(self.conflicts))

    def key(self, group, sources):
        # Точный ключ меняется при любой правке одного из двух файлов.
        # Для переноса по форме есть отдельная, более слабая проверка.
        return fingerprint([self.scope, sorted(
            (key, edit["function"], edit["old"], edit["new"], hashlib.sha256(sources[key[0]]).hexdigest())
            for key, edit in group)])

    def save(self, verified, guard):
        if not self.available:
            return "unavailable"
        add = self.learn if verified else {}
        if not add and not self.forget and not self.withdraw:
            return "unchanged"
        try:
            fd = self.directory()
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                recent = self.load(fd)
                kept = {k: v for k, v in recent.items() if k not in self.forget and k not in add}
                rows = dict(list((add | kept).items())[:self.LIMIT])
                for key, pattern in rows.items():
                    if pattern and pattern[0] in self.withdraw:
                        rows[key] = None
                if list(rows.items()) == list(recent.items()):
                    return "unchanged"
                guard()
                tmp = "." + uuid.uuid4().hex
                data = [key if not pattern else [key, *pattern] for key, pattern in rows.items()]
                run_order.publish(fd, tmp, json.dumps(data).encode())
                try:
                    os.replace(tmp, self.FILE, src_dir_fd=fd, dst_dir_fd=fd)
                except OSError:
                    os.unlink(tmp, dir_fd=fd)
                    raise
                return "updated"
            finally:
                os.close(fd)
        except (OSError, ValueError, RecursionError, RuntimeError, Stop):
            return "unavailable"


class RepairBoards:
    """Наблюдения относятся только к текущей копии. После любой принятой
    правки обе доски начинают заново с оставшихся расхождений.
    """

    def __init__(self, routes, failed, baseline, history=None, sources=None, expected=None):
        self.history = history
        self.sources = sources
        self.early_key = None
        self.alternative = None
        self.relay = None
        self.disputed = False
        self.routes = routes
        self.failed = failed
        self.baseline = baseline
        self.singles = []
        self.expected = expected
        self.effects = {}
        self.feedback = None
        self.forks = {}
        self.nested = []

    def observe(self, move, values):
        # Одиночная замена сохранила набор ошибок, но могла изменить сам
        # неверный ответ. Передаём Б номера таких входов на ветке функции.
        name = move[1]["function"]
        affected = {i for i in self.failed if name in self.routes[i]
                    and different(values[i], self.baseline[i])}
        if affected:
            self.singles.append((move, affected))
            if self.expected is not None:
                self.effects[move[0], move[1]["new"]] = values

    def competing_edits(self, changes, candidate, remaining, initial, functions):
        """Вернулись только ошибки, снятые первой заменой."""
        if len(changes) != 1 or not remaining or not remaining.isdisjoint(self.failed) or not remaining <= initial:
            return False
        first = changes[0]
        if "action" in first or "action" in candidate:
            return False
        outer, inner = candidate["function"], first["function"]
        parent = functions[outer][1]
        sites = parent["sites"]
        if outer != inner:
            # Доска Б оспаривает одиночную правку внутри зависимости только
            # после противоречия. Не ставим внешний ход первым для всех задач.
            # Все исходные сбои должны относиться к одному внешнему входу.
            child = functions[inner][1]
            return (len(sites) == 2 and calls(parent) == [inner]
                    and len(child["sites"]) == 1 and child["sites"][0]["kind"] == "edit"
                    and all(self.routes[i].get(outer) == 0 for i in initial))
        if first["line"] == candidate["line"]:
            return first["column"] != candidate["column"]
        # Перенос в переменную меняет строки и может оставить одинаковые
        # столбцы. Обе позиции уже взяты из sites одной функции. При наличии
        # вызова или третьей операции не угадываем связь между строками.
        return len(sites) == 2 and all(site["kind"] == "edit" for site in sites)

    def forecast(self, group, i, expected):
        # Два дешёвых предположения о сочетании наблюдаемых эффектов.
        # Без округления и деления. Ни одно не служит доказательством.
        x = self.baseline[i]
        values = [self.effects[key, edit["new"]][i] for key, edit in group]
        modes = set()
        if all(type(v) is int for v in (x, expected, *values)):
            if sum(v - x for v in values) == expected - x:
                modes.add("add")
            if x and math.prod(values) == expected * x ** (len(values) - 1):
                modes.add("multiply")
        return modes

    def plausible(self, group, common):
        return self.expected is not None and any(self.forecast(group, i, self.expected[i]) for i in common)

    def observe_group(self, values):
        # Только когда ни один пример не исправлен и нет новых ошибок.
        self.feedback = values

    def index_forks(self, functions):
        """Две отдельные ветви и один узел слияния. Карта вызовов даёт
        кандидатов, но не гарантирует, что оба вызова выполнены на входе.
        """
        observed = {move[1]["function"] for move, _ in self.singles}
        if len(observed) < 3:
            return

        calls = {name: [s["name"] for s in fn["sites"] if s["kind"] == "call"]
                 for name, (_, fn) in functions.items()}
        simple = {}
        for join, children in calls.items():
            if len(children) != 2 or children[0] == children[1] or not all(c in functions for c in children):
                continue
            left, right = map(calls.get, children)
            if left != right or len(left) > 1:
                continue
            # Листья либо независимы, либо оба вызывают одну общую функцию.
            # При нескольких слияниях сверяем доступность каждого по входу.
            branches = frozenset(children)
            simple[join] = branches
            ends = frozenset([join] + left)
            if branches <= observed and ends & observed:
                self.forks.setdefault(branches, []).append((join, ends))
            # Если одна ветвь исправна, парой служат общий источник и слияние.
            if len(ends) == 2 and ends <= observed and branches & observed:
                self.forks.setdefault(ends, []).append((join, branches))

        # Два способа передачи результата. Слияние входит в следующее
        # напрямую или через две ветви, которые используют его совместно.
        for outer, children in calls.items():
            if len(children) != 2 or children[0] == children[1]:
                continue
            if outer in simple:
                if not calls[children[0]]:
                    continue
                inner = calls[children[0]][0]
            else:
                inner, sibling = children
                if inner not in simple:
                    inner, sibling = sibling, inner
                if calls.get(sibling) != []:
                    continue
            if inner not in simple:
                continue
            inside = simple[inner] | {inner}
            outside = frozenset(children + [outer]) - {inner}
            if inside.isdisjoint(outside) and inside & observed and outside & observed:
                self.nested.append((inner, outer, inside, outside))

    def nested_moves(self):
        # Одна однозначная замена на функцию. В окне до шести функций
        # проверяем арифметический прогноз без запуска программы. Если эффекты
        # нелинейны, остаётся одна проба всей группы на том же входе.
        by_name = {}
        for move, affected in self.singles:
            name = move[1]["function"]
            by_name[name] = (move, affected) if name not in by_name else None
        choices = {}
        for inner, outer, inside, outside in self.nested:
            window = inside | outside
            sites = [name for name, item in by_name.items() if item and name in window]
            for size in range(3, len(sites) + 1):
                for names in combinations(sites, size):
                    if inside.isdisjoint(names) or outside.isdisjoint(names):
                        continue
                    group = tuple(by_name[name][0] for name in names)
                    shared = set.intersection(*(by_name[name][1] for name in names))
                    shared = {i for i in shared if inner in self.routes[i] and outer in self.routes[i]}
                    if not shared:
                        continue
                    hit = self.plausible(group, shared)
                    if hit or size == len(sites):
                        choices[names] = (not hit, group, shared)
        for _, group, shared in sorted(choices.values(), key=lambda c: (c[0], len(c[1]), -len(c[2]))):
            yield group, shared

    def nested_joins(self, group, row):
        names = {edit["function"] for _, edit in group}
        for inner, outer, inside, outside in self.nested:
            if (inner in self.routes[row] and outer in self.routes[row] and names <= inside | outside
                    and names & inside and names & outside):
                return [inner, outer]
        return None

    def fork_join(self, group, row):
        names = [edit["function"] for _, edit in group]
        for join, others in self.forks.get(frozenset(names[:2]), ()):
            if join in self.routes[row] and others.issuperset(names[2:]):
                return join
        return None

    def fork_moves(self, group, common):
        # Смотрим обе стороны развилки. Если первой ошибочно выбрали
        # общую часть, место слияния всё ещё должно получить ход.
        names = {edit["function"] for _, edit in group}
        choices = []
        for move, affected in self.singles:
            if move[1]["function"] in names:
                continue
            proposal = (*group, move)
            shared = {i for i in common & affected if self.fork_join(proposal, i) is not None}
            if shared:
                choices.append((proposal, shared))
        return sorted(choices, key=lambda item: -len(item[1]))

    def extend_fork(self, group, active):
        pair_values = self.feedback
        triples = self.fork_moves(group, active)
        if self.expected is not None:
            modes = {i: self.forecast(group, i, pair_values[i]) for i in active}

            def predicted(item):
                proposal, shared = item
                return any(modes[i] & self.forecast(proposal, i, self.expected[i]) for i in shared)

            triples.sort(key=predicted, reverse=True)
        for triple, shared in triples:
            self.feedback = None
            yield triple, shared
            if self.feedback is None:
                continue
            changed = {i for i in shared if different(self.feedback[i], pair_values[i])
                       and different(self.feedback[i], self.baseline[i])}
            if changed:
                for proposal in self.fork_moves(triple, changed):
                    self.feedback = None
                    yield proposal

    def continuations(self, group, common, functions):
        """От глубокой функции к вызывающей. Только прямой вызов,
        одна замена на функцию и общий вход для всех одиночных проб.
        """
        def parent(outer, inner):
            return [site["name"] for site in functions[outer][1]["sites"]
                    if site["kind"] == "call"] == [inner]

        names = [edit["function"] for _, edit in group]
        if not parent(names[1], names[0]):
            return
        while True:
            choices = []
            for move, affected in self.singles:
                name = move[1]["function"]
                if name in names or not parent(name, names[-1]):
                    continue
                shared = {i for i in common & affected
                          if self.routes[i][name] + len(names) == self.routes[i][names[0]]}
                if shared:
                    choices.append((move, shared))
            if not choices:
                return
            move, common = max(choices, key=lambda item: len(item[1]))
            names.append(move[1]["function"])
            group = (*group, move)
            yield group, common

    def extend(self, group, common, functions):
        previous = self.baseline
        while self.feedback is not None:
            active = {i for i in common if different(self.feedback[i], previous[i])
                      and different(self.feedback[i], self.baseline[i])}
            if not active:
                return
            if len(group) == 2 and frozenset(c["function"] for _, c in group) in self.forks:
                yield from self.extend_fork(group, active)
                return
            choices = self.continuations(group, active, functions)
            choice = next(choices, None)
            if choice is None:
                return
            # Если прогноз уже сбылся на паре, отдаём ход кратчайшей
            # цепочке с прогнозом цели по тому же правилу на том же входе.
            # При промахе действует обычная проверка в пределах тех же 16 проб.
            if len(group) == 2 and self.expected is not None:
                modes = {i: self.forecast(group, i, self.feedback[i]) for i in active}
                for proposal, shared in (choice, *choices):
                    if any(modes[i] & self.forecast(proposal, i, self.expected[i]) for i in shared):
                        choice = proposal, shared
                        break
            previous = self.feedback
            group, common = choice
            self.feedback = None
            yield group, common

    @staticmethod
    def necessary(group, fixed, probe):
        # По очереди отменяем правки. Прежняя проба той же копии бесплатна.
        # Нужен хотя бы один общий вход, где КАЖДАЯ отмена вернула ошибку.
        witnesses = set(fixed)
        for i in reversed(range(len(group))):
            outcome = probe(group[:i] + group[i+1:])
            if outcome is None:
                return set()
            witnesses &= outcome[0]
            if not witnesses:
                break
        return witnesses

    def predicted_pair(self, pairs):
        """Один способ сочетания эффектов должен объяснить все ошибки.
        Два примера — объявленный минимум для прогноза без истории.
        При конкуренции пар оставляем прежний порядок.
        """
        if self.expected is None or len(self.failed) < 2:
            return None
        winner = None
        for group, common in pairs:
            if common != self.failed:
                continue
            modes = {"add", "multiply"}
            for i in common:
                modes &= self.forecast(group, i, self.expected[i])
                if not modes:
                    break
            if modes:
                if winner is not None:
                    self.disputed = True
                    return None
                winner = group
        return winner

    def lesson_pattern(self, section, group, functions):
        """Вызывать только для целочисленного прогноза по всем ошибкам.
        У одинакового графа вызов может стоять с другой стороны вычитания.
        Сверяем также, сколько замен приближает ответ к цели. В отпечаток
        не входят числа из программы или примеров.
        """
        pattern = pair_shape(section, group, functions)
        if not pattern:
            return None
        shape, change = pattern
        effects = [self.effects[key, edit["new"]] for key, edit in group]
        closer = {sum(abs(row[i] - self.expected[i]) < abs(self.baseline[i] - self.expected[i])
                      for row in effects) for i in self.failed}
        return fingerprint([shape, sorted(closer)]), change

    def moves(self, functions, used, *, urgent=False, high_cost=False, budget=TRIALS,
              lessons=None, corrections=None, public=(), cloud=None, guard=None, on_fork=None):
        # Смотрим не дальше остатка бюджета. Одиночные кандидаты могут
        # впоследствии отпасть по истории отказов, это лишь прогноз очереди.
        singles = iter(candidates(functions, self.routes, self.failed, used))
        ahead = list(islice(singles, budget))
        pressure = len(ahead) >= budget
        speculate = not high_cost and (urgent or pressure)
        known = self.history and self.history.known
        # Чужая подсказка нужна только там, где срочность или лимит
        # сами не дали бы раннюю пробу. На исправленной копии граф устарел.
        consult = lessons is not None and not (used or high_cost or speculate)
        # Один сбой позволяет проверить лишь ничью. Верная строка
        # не снимает спор и остаётся обязательной для обеих копий.
        reviewable = (corrections is not None and not (used or speculate or high_cost)
                      and self.expected is not None and bool(self.failed))
        if reviewable and len(ahead) == 3 and len(self.failed) < len(public):
            # Верная отдельная проверка зависимости отодвигает её за обе
            # замены родителя. Вернём её перед развилкой, пока версии открыты.
            outer, rival, child = ahead
            name = child[1]["function"]
            target = outer[1]["function"]
            if (outer[0] == rival[0] and outer[1]["old"] == "-" and outer[1]["new"] == "+"
                    and rival[1]["new"] == "*" and name != target
                    and calls(functions[target][1]) == [name]
                    and all(public[i][0] == target for i in self.failed)
                    and any(row[0] == name for row in public)):
                ahead = [child, outer, rival]
        window = self_correction.window(ahead, functions) if reviewable else []
        if window and len(self.failed) == 1:
            # Три произвольных хода сами по себе не оправдывают отключение
            # подсказки памяти. У развилки есть два хода в одном месте.
            child, outer, rival = window
            if (outer[0] != rival[0] or outer[1]["old"] != "-" or outer[1]["new"] != "+"
                    or rival[1]["new"] != "*" or child[1]["function"] == outer[1]["function"]
                    or child[1]["function"] not in calls(functions[outer[1]["function"]][1])):
                window = []
        reviewable = bool(window)
        early = None
        pending = []

        # Доска А вправе приблизить только уже доступную одиночную замену.
        # Обычный порядок сохраняем целиком. При промахе на прежнем месте
        # прочитаем ответ из кэша и передадим наблюдение доске Б как обычно.
        offer = None
        # На трёх заменах при частичном сбое подсказку пары можно
        # сохранить до сверки. Одиночный ход не должен обойти эту сверку.
        reserve_pair = reviewable and len(ahead) == 3 and len(self.failed) < len(public)
        if cloud and not (used or high_cost or speculate) and len(ahead) >= 2 and (not reviewable or reserve_pair):
            offer = cloud.offer()
            if reserve_pair and offer and offer["count"] != 2:
                offer = None
            if offer and offer["count"] == 1:
                for move in ahead[1:]:
                    if cloud.pattern([move[1]]) == offer["pattern"]:
                        if cloud.claim(offer, guard):
                            self.relay = "cloud_a"
                            yield (move,), None
                            self.relay = None
                        break
                offer = None

        # Прежняя подсказка по опыту имеет приоритет над новым прогнозом.
        # При высокой цене ошибки срочность не меняет порядок.
        def can_predict():
            return not high_cost and not self.disputed and not (
                self.history and (self.history.conflicts or self.history.forget))

        for move in chain(ahead, singles):
            count = len(self.singles)
            yield (move,), None
            if early is not None or len(self.singles) == count:
                continue
            if not known and not speculate and not consult and not reviewable and not offer:
                continue
            b, right = self.singles[-1]
            pairs = [((a, b), left & right) for a, left in self.singles[:-1]
                     if a[1]["function"] != b[1]["function"] and left & right]
            review = None
            if reviewable and can_predict():
                if (on_fork and len(ahead) == 3 and b == window[1]
                        and [m for m, _ in self.singles] == window[:2]):
                    on_fork(window, self.effects)
                review = self_correction.review_fork(window, self.singles, self.effects, functions,
                                                     self.sources, self.baseline, self.expected, public)
            if len(self.failed) == 1 and review and review["reason"] != "ambiguous":
                review = None
            # Точная память знает код, но не требования нового заказа.
            # При ничьей до выбора по памяти нужны пробы обеих досок.
            resolve_tie = review and review["reason"] == "ambiguous"
            # На составной развилке сначала даём обеим доскам увидеть
            # слияние. Ранняя пара из другой ветви может скрыть ничью.
            if known and not resolve_tie and not (reviewable and len(ahead) > 3):
                for group, common in pairs:
                    key = self.history.key(group, self.sources)
                    if self.history.prefer(key, group, functions, used):
                        self.early_key = key
                        early = group
                        review = None
                        break
                if not can_predict():
                    review = None
            if review and review["reason"] != "keep_pair":
                # При ничьей доска Б сохраняет пару, пока А проверяет одиночную
                # замену. Совпадения прогнозов для остановки недостаточно.
                if review["reason"] == "ambiguous":
                    self.alternative = (tuple(window[:2]), window[2])
                corrections.append(review)
                continue
            # Пара допускается лишь после двух свежих одиночных проб
            # с влиянием на один и тот же сбой. Точный опыт пар проверен выше.
            if offer and not early and can_predict():
                for group, common in pairs:
                    if cloud.pattern([e for _, e in group]) == offer["pattern"]:
                        if cloud.claim(offer, guard):
                            early = group
                            self.relay = "cloud_b"
                        offer = None
                        break
            if early is None and (speculate or consult or review) and can_predict():
                if review and len(ahead) > 3:
                    pairs = [p for p in pairs if p[0] == tuple(window[:2])]
                candidate = self.predicted_pair(pairs)
                supported = candidate and consult and lessons.prefer(
                    self.lesson_pattern(lessons.section, candidate, functions))
                local = review and (not consult or lessons.reason == "insufficient")
                if candidate and (speculate or supported or local):
                    if review:
                        corrections.append(review)
                    early = candidate
                    common = self.failed
                    self.relay = ("lesson" if supported else "alternative" if review else
                                  "urgent" if urgent else "budget")
            if early:
                # Одна ранняя проба на неизменный снимок. При опровержении
                # прогноза возвращаем ход А. На штатном месте пара прочитает
                # готовый результат из кэша, сохранив возможность продолжения.
                self.feedback = None
                yield early, common
                if self.early_key and self.feedback is not None:
                    pending.append((early, common, self.feedback))
                self.relay = None

        self.index_forks(functions)
        pairs = []
        for (a, left), (b, right) in combinations(self.singles, 2):
            common = left & right
            if common and not (self.early_key and (a, b) == early) and a[1]["function"] != b[1]["function"]:
                pairs.append(((a, b), common))
        pairs.sort(key=lambda pair: -len(pair[1]))
        # В обычном режиме доска А заканчивает обход. Передаём Б
        # только однозначную гипотезу, если она меняет порядок проб.
        preferred = self.predicted_pair(pairs) if can_predict() and not early else None
        if preferred and preferred != pairs[0][0]:
            self.relay = "coverage"
            yield preferred, self.failed
            self.relay = None
        # Не тратим бюджет на удлинение, пока в прежней очереди есть пара
        # с прогнозом совпадения. После отказа возвращаем ход цепочкам.
        last = max((i for i, pair in enumerate(pairs) if self.plausible(*pair)), default=-1)
        nested_after = last
        if self.forks and self.expected is not None:
            # В оставшейся очереди при равном охвате раньше проверяем пару,
            # которую ещё одна наблюдавшаяся замена может довести до цели.
            def shorter(group, common):
                key = frozenset(edit["function"] for _, edit in group)
                if key not in self.forks:
                    return False
                return any(self.plausible(*choice) for choice in self.fork_moves(group, common))

            # Учитываем и пары из начала очереди. Они могут открыть путь
            # к простой развилке даже при неверном прогнозе для самой пары.
            hits = {i for i, pair in enumerate(pairs) if shorter(*pair)}
            tail = sorted(range(last + 1, len(pairs)), key=lambda i: (-len(pairs[i][1]), i not in hits))
            pairs[last + 1:] = [pairs[i] for i in tail]
            if hits or any(shorter(group, rows) for group, rows, _ in pending):
                nested_after = max(0, last, *(i for i, j in enumerate(tail, last + 1) if j in hits))
        if self.nested and nested_after == -1:
            yield from self.nested_moves()
        for i, (group, common) in enumerate(pairs):
            self.feedback = None
            yield group, common
            if self.feedback is not None:
                pending.append((group, common, self.feedback))
            if i >= last:
                for seed, shared, values in pending:
                    self.feedback = values
                    yield from self.extend(seed, shared, functions)
                pending.clear()
            if self.nested and i == nested_after:
                yield from self.nested_moves()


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


def answers(raw, count, *, validator=None):
    if validator is None:
        validator = scalar
    lines = raw.splitlines()
    if len(raw) > 400000 or len(lines) != 2 or lines[0] != b"ready":
        raise ValueError("Неполный ответ Sandbox")
    values = json.loads(lines[1].decode("ascii"))
    if type(values) is not list or len(values) != count or not all(map(validator, values)):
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
    if "revisit" in report:
        revisit = report["revisit"]
        if "dependency" in revisit:
            note.append("Перепроверил связь " + " → ".join(revisit["dependency"]) + ".")
        outcome = ("вторая замена одна прошла все открытые примеры" if revisit["matched"]
                   else "отдельной замены оказалось недостаточно")
        note.append(f'Вернул исходную копию для пробы № {revisit["trial"]}. {outcome.capitalize()}.')
    if report["skipped"]:
        note.append(f'По предыдущим отказам пропущено повторных проб — {report["skipped"]}.')
    if "before_answer" in report:
        note.append(f'До уточнения выполнено проб — {report["before_answer"]}. '
                    f'После подтверждения ответа — {report["evidence_trials"]}.')
    if "cascade_forecast" in report:
        risk = report["cascade_forecast"]
        note.append(f'После пробы № {risk["at_trial"]} предсказана ничья двух правок.')
        if risk["exposed_lesson"]:
            note.append("Выбор по одному совпадению мог лишить следующий заказ проверенной подсказки.")
    for review in report.get("corrections", []):
        if review["reason"] == "ambiguous":
            if "selected" in review:
                choice = "пара правок" if review["selected"] == "pair" else "одиночная правка"
                note.append(f'По дополнительным примерам подошла {choice}. '
                            f'Источник — {review["source"]}, № {review["number"]}.')
            else:
                note.append("Прогнозы совпали, но открытая проверка не подтвердила оба решения.")
        else:
            choice = "пару правок" if review["reason"] == "keep_pair" else "одну правку"
            note.append(f'Открытый пример № {review["witness"]} различает прогнозы. Сначала проверил {choice}.')
    for item in report.get("relays", []):
        if item["reason"] in ("cloud_a", "cloud_b"):
            board = "А" if item["reason"] == "cloud_a" else "Б"
            outcome = "все открытые примеры совпали" if item["matched"] else "вернулся к обычному порядку"
            note.append(f'По истории функций доска {board} получила одну раннюю пробу. '
                        f'На пробе {item["trial"]} {outcome}.')
            continue
        reason = {"alternative": "риск частичной правки", "urgent": "срочность", "budget": "риск исчерпать попытки",
                  "lesson": "опыт других проектов и местный прогноз",
                  "coverage": "прогноз по всем ошибкам"}[item["reason"]]
        outcome = "подтвердился" if item["matched"] else "не подтвердился"
        note.append(f'Доска Б получила пару раньше. Причина — {reason}. '
                    f'На пробе {item["trial"]} прогноз {outcome}.')
    if report.get("early_pairs"):
        note.append(f'По опыту доска Б получила ход раньше. Таких проб — {report["early_pairs"]}, '
                    f'из них по сходству связанных функций — {report["shape_trials"]}. '
                    'Одиночные правки и общий пример проверены заново.')
    if report.get("shape_conflicts"):
        note.append("Похожие функции раньше требовали разных правок. Для них остался обычный порядок.")
    if report["pair_trials"]:
        note.append(f'Доска Б проверяла пары правок. Число проб — {report["pair_trials"]}.')
    if report.get("chain_trials"):
        note.append(f'Проб с тремя и более правками — {report["chain_trials"]}. '
                    f'Дополнительных проб с отменой — {report["omission_trials"]}.')
    prev_pair = None
    for c in report["changes"]:
        if "chain_trial" in c and c["chain_trial"] != prev_pair:
            prev_pair = c["chain_trial"]
            if "joins" in c:
                note.append("Связанные слияния в графе — " + " → ".join(c["joins"]) + ".")
            if "join" in c:
                note.append(f'По графу обе ветви сходятся в {c["join"]}.')
            note.append(f'Проба № {prev_pair}. При отмене каждой из следующих правок '
                        f'снова расходится пример № {c["witness"]}.')
        if "pair" in c and c["pair"] != prev_pair:
            prev_pair = c["pair"]
            note.append(f'Проба № {prev_pair}. По отдельности следующие две правки меняли ответ '
                        f'на примере № {c["witness"]}, но ошибка оставалась. '
                        'Вместе они исправили примеры № ' + ", ".join(map(str, c["fixed"])) + ".")
        if c.get("action") in ("restore_call", "remove_repeat"):
            why = "Пропущен вызов" if c["action"] == "restore_call" else "Повторный вызов"
            note.append(f'{why} {c["step"]} в {c["function"]}. Сверил с {c["mirror"]} и отдельными '
                        f'вызовами {c["step"]}. Расходились примеры № ' + ", ".join(map(str, c["examples"])) + ".")
        if c.get("action") == "swap_operands":
            note.append("В каком порядке нужны два значения? Открытые примеры подтвердили перестановку.")
            if "mirror" in c:
                note.append(f'Порядок подсказала функция {c["mirror"]}. Проверил на копии.')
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


def observe(boundary, language, sources, suite):
    # Работник получает только один снимок и входы. Ответы сверяет стенд.
    payload = dict(language=language, program={p: b.decode("utf-8-sig") for p, b in sources.items()},
                   tests=[row[:2] for row in suite])
    return mixed.invoke(boundary, language, payload, lambda raw: answers(raw, len(suite)))


def reserved_single(language, original, functions, routes, public, baseline, failed, group, measured):
    """Только для стендового сравнения. Проверяем частичную замену
    деления умножением, пока исходная копия ещё доступна для другой пробы.
    Не используем имена, числа контроля или совет из книги."""
    import cascade_advice
    import cascade_observer
    if len(group) != 1 or len(functions) != 2 or not public:
        return None
    _, change = group[0]
    if change.get("old") != ("//" if language == "python" else "/") or change.get("new") != "*":
        return None
    name = public[0][0]
    child = change["function"]
    if name == child or any(target != name or len(args) != 3 for target, args, _ in public):
        return None
    parsed = cascade_advice.shape(functions, original, name, child, shared=True)
    if not parsed or parsed[0] is not None:
        return None
    roles = parsed[1]
    rows = []
    for (target, args, expected), start, value in zip(public, baseline, measured, strict=True):
        a, b, c = (args[i] for i in roles)
        predictions = cascade_observer.predictions(a, b, c)
        if not predictions or start != predictions[0] or value != a * b - c:
            return None
        rows.append([target, [a, b, c], expected])
    if cascade_observer.forecast(name, rows, False).state != "single":
        return None
    return next((move for move in candidates(functions, routes, failed, set())
                 if move[1]["function"] == name and move[1]["old"] == "-" and move[1]["new"] == "*"), None)


def repair(manifest, tests, controls, *, stand=None, confirm=None, out=None, allowed=lambda: True,
           urgent=False, high_cost=False, teach=None, consult=None, self_correct=True,
           evidence=(), on_question=None, clarify=None, approve=None, conversation=None, cascade_library=None,
           reserve_single=False):
    """Без подтверждения показываем только объём работы. Выдача всегда в отдельный каталог."""
    paths = manifest, tests, controls
    if type(urgent) is not bool or type(high_cost) is not bool:
        raise ValueError("Нужны признаки срочности и высокой цены ошибки")
    if conversation is not None:
        if clarify is not None or approve is not None or on_question is not None:
            raise ValueError("Для заказа нужна одна беседа")
        if not allowed() or not conversation.allowed():
            return dict(status="revoked")
        clarify = approve = conversation.exchange
    name, files, original, revision, public, control, snapshot = read(*paths)
    language = next(iter(files.values()))
    if teach is not None and consult is not None:
        raise ValueError("Разделите источник опыта и проверку его переноса")
    role = "teach" if teach is not None else "consult" if consult is not None else None
    if type(self_correct) is not bool:
        raise ValueError("Нужен признак самопроверки")
    plan = fingerprint(["F33-roles-1", snapshot, urgent, high_cost])
    if type(reserve_single) is not bool:
        raise ValueError("Нужен признак резервной пробы")
    if reserve_single:
        if (role or urgent or high_cost or not self_correct or conversation is not None or
                evidence or on_question or clarify or approve or cascade_library is not None):
            raise ValueError("Резервная проба только для отдельного опыта без подсказок")
        plan = fingerprint([plan, "F33-reserved-single-1"])
    if self_correct and role != "teach":
        plan = fingerprint([plan, "open-alternative-roles-8"])
    advice = None
    if cascade_library is not None:
        if role != "consult" or not self_correct or high_cost or urgent:
            raise ValueError("Наблюдение доступно только при обычной сверке с группой уроков")
        import cascade_advice
        cascade_library = Path(cascade_library).absolute()
        plan = fingerprint([plan, "P05-advice-1", str(cascade_library)])
        advice = cascade_advice.abstain("no_fork")
    dialogue = clarify is not None or approve is not None
    if dialogue:
        if not (callable(clarify) and callable(approve)) or on_question is not None:
            raise ValueError("Для диалога нужны обработчики вопроса и подтверждения")
        plan = fingerprint([plan, "F33-dialogue-1"])
        if conversation is not None:
            plan = fingerprint([plan, "F33-conversation-2", conversation.address.keys()])
    if (evidence or dialogue) and (not self_correct or role == "teach" or high_cost or urgent):
        raise ValueError("Открытые источники доступны для обычной самопроверки Python и Kotlin")
    evidence = tuple(evidence)
    try:
        supplied = open_evidence.snapshot(manifest, files, evidence)
    except (OSError, ValueError):
        if confirm is not None:
            return dict(status="stale")
        raise
    if supplied:
        plan = fingerprint([plan, "open-evidence-1", open_evidence.revision(supplied)])
        if dialogue:
            plan = fingerprint([plan, "F33-dialogue-after-evidence-1"])
    if role:
        section = project_lessons.scope(teach if teach is not None else consult, language)
        plan = fingerprint([plan, role, section])
    if confirm is not None and plan != confirm:
        return dict(status="stale")
    examples = open_evidence.collect(supplied, public, control)
    functions, routes = analyze(language, original, public + control)
    routes = routes[:len(public)]  # Даже имена входов контроля не влияют на порядок проб.
    report = dict(status="planned", revision=revision, language=language, files=len(files),
                  functions=len(functions), tests=len(public), controls=len(control), trials=0, pair_trials=0)
    report.update(urgent=urgent, high_cost=high_cost, relays=[])
    corrections = [] if self_correct and role != "teach" else None
    if supplied or dialogue:
        report["evidence_files"] = len(supplied)
        report["evidence_trials"] = 0
    if corrections is not None:
        report["corrections"] = corrections
    if role:
        report["lesson_mode"] = role
    if confirm is None:
        if cascade_library is not None:
            report["cascade_mode"] = "observe"
        if stand is not None:
            # При планировании видна только область открытых входов.
            # Приоритет можно дать лишь после наблюдения исходной программы.
            keys = function_history.coordinates(revision, language, functions)
            visible = {keys[f]: f for route in routes for f in route}
            stamp, _ = function_history.route_stamp(name, language, original, functions, routes)
            previous = function_history.recall(stand, manifest, visible, public, stamp=stamp)
            for entry in previous.get("entries", []):
                for place in entry["places"]:
                    place["function"] = visible[place.pop("key")]
            if read(*paths)[-1] != snapshot:
                return dict(status="stale")
            report["function_history"] = previous
        return dict(report, plan=plan)
    if stand is None or out is None or out.resolve().is_relative_to(manifest.parent.resolve()):
        raise ValueError("Нужны стенд и отдельный каталог выдачи")

    if conversation is not None and not conversation.claim():
        return dict(status="cancelled")
    lessons = None
    learned = None

    def guard():
        if not allowed() or (conversation is not None and not conversation.allowed()) or (lessons and not lessons.valid()):
            raise Stop("revoked")
        if conversation is not None and conversation.closed:
            raise Stop("cancelled")
        if read(*paths)[-1] != snapshot:
            raise Stop("stale")
        if supplied:
            try:
                current_files = open_evidence.snapshot(manifest, files, evidence)
            except (OSError, ValueError):
                raise Stop("stale") from None
            if current_files != supplied:
                raise Stop("stale")

    observations = None

    forecast = None

    def on_fork(window, effects):
        nonlocal advice, forecast
        import cascade_advice
        forecast = cascade_advice.anticipate(language, window, functions, original, public, baseline, effects,
                                             shared=conversation is not None)
        if forecast is not None:
            # Прогноз фиксируется до проб обеих итоговых копий. Ничья грозит
            # ошибкой при выборе по первому успеху, но не доказывает её.
            forecast.update(at_trial=report["trials"], outcome="unobserved", exposed_lesson=False)
            if role == "consult" and len(failed) >= 2:
                # Только чтение. prefer выбрал бы урок ещё до реальных проб.
                pattern = boards.lesson_pattern(lessons.section, window[:2], functions)
                forecast["exposed_lesson"] = lessons.decision(pattern) == "supported"
        if cascade_library is not None:
            advice = cascade_advice.observe(cascade_library, language, window, functions, original,
                                            public, baseline, effects)

    def record_forecast(result):
        if forecast is not None:
            result["cascade_forecast"] = {key: forecast[key] for key in ("risk", "at_trial", "outcome", "exposed_lesson")}

    def finish(result):
        status = result["status"]
        if status in ("needs_example", "control_failed", "no_progress", "limit"):
            record_forecast(result)
        # Совет сопровождает ответ стенда. Он не меняет архив, книгу уроков
        # или выбор победителя. При отмене не возвращаем наблюдения.
        if advice is not None and status in ("verified", "needs_example", "control_failed", "no_progress", "limit"):
            note = advice
            if note["action"] == "restore" and (not lessons or lessons.reason != "refuted"):
                note = dict(note, action="abstain", reason="no_refutation")
            result["cascade_advice"] = dict(note, mode="observe")
        if observations is not None and status in ("verified", "control_failed", "no_progress", "limit"):
            if status != "verified" and observations.spent:
                result["cloud_priority"] = observations.decision
            if status in ("verified", "control_failed"):
                observations.record(public, changes, status)
            try:
                observations.save(guard)
            except (OSError, ValueError, RecursionError, RuntimeError, Stop):
                # Сбой местного журнала не меняет уже выданную квитанцию.
                pass
        # Успех записываем только после выдачи. Идентификатор урока
        # остаётся у стенда, в архиве программы его нет.
        if not lessons:
            return result
        passed = role == "teach" and result["status"] == "verified" and learned is not None
        if role == "teach" and not passed:
            result["lesson_write"] = "not_applicable"
        # Отказ контроля относится к уроку, только если именно его пара
        # прошла открытый набор. Ошибка исполнения оставляет прогноз без оценки.
        refuted = lessons.matched is False or (lessons.matched and result["status"] == "control_failed")
        if passed or (refuted and result["status"] in ("verified", "control_failed", "no_progress", "limit")):
            try:
                result["lesson_write"] = lessons.record(learned if passed else lessons.selected, passed, guard)
                if lessons.record_id:
                    result["lesson_id"] = lessons.record_id
            except Stop:
                result["lesson_write"] = "revoked"
        return result

    def check(sources, suite, *, trial=False):
        guard()
        values = observe(boundary, language, sources, suite)
        if isinstance(values, dict):
            if trial and values["status"] in ("compile_error", "unsupported"):
                return None
            raise Stop(values["status"])
        wrong = {i for i, (_, _, expected) in enumerate(suite) if different(values[i], expected)}
        return wrong, values

    def numbers(indices):
        return [i+1 for i in sorted(indices)]

    def clarify_once(function, question, previous=0):
        # Ожидание вне Sandbox. Код, прогнозы и контроль остаются у Кузницы.
        # Номер различает даже два одновременных запуска одного плана.
        nonlocal boundary
        if len(public) + previous >= 64:
            raise Stop("example_limit")
        if report["trials"] + 2 > TRIALS:
            raise Stop("limit")
        guard()
        request = uuid.uuid4().hex
        report["before_answer"] = report["trials"]
        message = open_evidence.ask(function, question, "tie" if previous else "missing")
        reply = clarify(dict(status="question", request=request, trials=report["trials"],
                             question=deepcopy(message)))
        guard()
        if reply is None:
            raise Stop("cancelled")
        if (type(reply) is not dict or set(reply) != {"request", "answer"}
                or reply["request"] != request or not integer_ops.int32(reply["answer"])):
            raise Stop("invalid_reply")
        row = [function, message["inputs"], reply["answer"]]
        # При случайном пересечении с отложенным набором нужен новый заказ.
        # Ни его ответ, ни сравнение с ним здесь не используются.
        if any(case[:2] == row[:2] for case in control):
            raise Stop("new_order_required")
        updated = fingerprint(["F33-answer-1", plan, request, row])
        confirmation = approve(dict(status="confirm_example", request=request, plan=updated,
                                    example=deepcopy(row), trials=report["trials"], extra_trials=2))
        guard()
        if confirmation is None:
            raise Stop("cancelled")
        if type(confirmation) is not dict or confirmation != {"request": request, "confirm": updated}:
            raise Stop("unconfirmed")
        boundary = mixed.checked_boundary(stand)
        if boundary is None:
            raise Stop("blocked")
        return dict(row=row, source="подтверждённое уточнение", number=len(public)+previous+1, conflict=False)

    def resolve(review, single_group, pair_group, function):
        # На исходных примерах осталось две версии. Проверяем и саму
        # предпосылку пары — допустима ли замена внутри зависимости.
        # Обе копии получают одни и те же требования за две общие пробы.
        review["remaining"] = 2
        child = pair_group[0][1]["function"]
        entries = [entry for name in (function, child)
                   for entry in examples.get(name, {}).values()
                   if len(entry["row"][1]) == functions[name][1]["parameters"]]
        review["examples"] = len(entries)

        def ask(reason, question, target=function):
            guard()
            report["agent_question"] = open_evidence.ask(target, question, reason)
            raise Stop("needs_example")

        conflict = next((entry for entry in entries if entry["conflict"]), None)
        if conflict:
            ask("conflict", dict(inputs=conflict["row"][1]), conflict["row"][0])

        def compare(batch):
            if report["trials"] + 2 > TRIALS:
                raise Stop("limit")
            results = []
            for option in (single_group, pair_group):
                report["trials"] += 1
                report["evidence_trials"] += 1
                candidate = edited(original, [edit for _, edit in option])
                wrong, _ = check(candidate, [entry["row"] for entry in batch])
                guard()
                results.append(wrong)
            review["remaining"] = sum(not wrong for wrong in results)
            if review["remaining"] == 0:
                # Общее опровержение в зависимости возвращает вопрос к ней.
                for i in sorted(results[0] & results[1]):
                    row = batch[i]["row"]
                    if row[0] == child:
                        ask("neither", dict(inputs=row[1]), child)
                ask("neither", None)
            if review["remaining"] == 1:
                witness = batch[min(results[0] or results[1])]
                review.update(selected="pair" if results[0] else "single",
                              source=witness["source"], number=witness["number"], function=witness["row"][0])

        if len(public) + len(entries) > 64:
            raise Stop("example_limit")
        if entries:
            compare(entries)
        if review["remaining"] == 2:
            question = review["question"]
            # Только в адресованной беседе. Числовой протокол и вопросы без
            # беседы остаются прежними. Измеренная ничья обязательна.
            if (conversation is not None and forecast and forecast["outcome"] == "matched"
                    and forecast["function"] == function and forecast["roles"] == review["roles"]):
                probe = forecast["probe"]
                if probe and not any(e["row"][:2] == [function, probe["inputs"]] for e in entries):
                    question = review["question"] = probe
            # Если обе копии уже прошли этот вход, вопрос о нём бесполезен.
            if question and any(e["row"][:2] == [function, question["inputs"]] for e in entries):
                question = None
            if not dialogue or question is None or "before_answer" in report:
                ask("tie" if entries else "missing", question)
            # Один ответ на весь запуск. Не расходуем пробы на повтор
            # документов. Они войдут в итоговую сверку вместе с ответом.
            answer = clarify_once(function, question, len(entries))
            entries.append(answer)
            review["examples"] = len(entries)
            compare([answer])
            if review["remaining"] == 2:
                ask("tie", None)
        return [entry["row"] for entry in entries]

    rejected = Rejections(functions, routes)
    try:
        guard()
        boundary = mixed.checked_boundary(stand)
        if boundary is None:
            raise Stop("blocked")
        if role:
            lessons = project_lessons.Lessons(stand, section, manifest, original)
        history = PairHistory(stand, manifest, name, language)
        changes, used = [], set()
        report.update(chain_trials=0, omission_trials=0)
        current = original
        failed, baseline = check(original, public)
        report["failed_before"] = numbers(failed)
        if not failed:
            raise Stop("no_failure")
        guard()
        report["focus"] = focus(language, original, functions, routes, failed)
        # Два журнала независимы. Отказ чтения подсказок пар не стирает наблюдения.
        observations = function_history.History(
            stand, manifest, revision, language, functions, project_name=name,
            sources=original, routes=routes, public=public, baseline=baseline)
        initial_failed = failed
        first_probes = {}
        while failed:
            boards = RepairBoards(routes, failed, baseline, history, current, [row[2] for row in public])
            cache = {} if changes else first_probes

            def probe(group, omission=False, *, original_only=False):
                # Только для пересмотра первой замены возвращаемся к исходному снимку.
                # Не смешиваем ответы на одну и ту же пробу в разных редакциях.
                store = first_probes if original_only else cache
                previous = initial_failed if original_only else failed
                key = tuple(sorted((site, edit["new"]) for site, edit in group))
                if key not in store:
                    if report["trials"] >= TRIALS:
                        raise Stop("limit")
                    report["trials"] += 1
                    if omission:
                        report["omission_trials"] += 1
                    elif len(group) == 2:
                        report["pair_trials"] += 1
                    elif len(group) > 2:
                        report["chain_trials"] += 1
                    edits = ([] if original_only else changes) + [item for _, item in group]
                    outcome = check(edited(original, edits), public, trial=True)
                    store[key] = report["trials"], outcome
                    if observations is not None and outcome is not None:
                        wrong = outcome[0]
                        verdict = ("regression" if wrong - previous else "no_progress" if wrong == previous
                                   else "partial" if wrong else "open_match")
                        observations.record(public, edits, verdict)
                return store[key]

            def moves():
                call = call_mirror.proposal(language, current, functions, public, failed, baseline, routes)
                if call and call[0] not in used:
                    yield (call,), None
                # С подтверждённым аналогом проверяем порядок сразу.
                # Без аналога отдаём ему оставшийся бюджет после обычных проб.
                swaps = list(operand_mirror.proposals(language, current, functions, public, failed, baseline, used))
                for move in swaps:
                    if "mirror" in move[1]:
                        yield (move,), None
                yield from boards.moves(functions, used, urgent=urgent, high_cost=high_cost,
                                        budget=TRIALS - report["trials"],
                                        lessons=lessons if role == "consult" else None,
                                        corrections=corrections, public=public,
                                        cloud=None if role else observations, guard=guard,
                                        on_fork=on_fork if not used else None)
                for move in swaps:
                    if "mirror" not in move[1]:
                        yield (move,), None

            for group, common in moves():
                attempt = None
                if common is None:
                    key, candidate = group[0]
                    attempt = (*key, candidate["new"])
                    if rejected.blocked(attempt, current):
                        continue
                trial, outcome = probe(group)
                if boards.relay == "lesson":
                    guard()
                    if outcome is not None:
                        lessons.matched = not outcome[0]
                if boards.relay:
                    report["relays"].append(dict(reason=boards.relay, trial=trial, examples=len(failed),
                                                 matched=outcome is not None and not outcome[0]))
                    if outcome is None or outcome[0]:
                        # Не даём частичному совпадению вытеснить обычный ход А.
                        continue
                pair_key = None
                if len(group) == 2:
                    pair_key = history.key(group, current)
                    if pair_key == boards.early_key:
                        history.early += 1
                        if pair_key in history.transfers:
                            history.shape_trials += 1
                if outcome is None:
                    continue
                remaining, values = outcome
                if not remaining and boards.alternative and group == (boards.alternative[1],):
                    rival, single = boards.alternative
                    rival_trial, rival_outcome = probe(rival)
                    guard()
                    if forecast is not None and rival_outcome is not None:
                        forecast["outcome"] = "diverged" if rival_outcome[0] else "matched"
                    if rival_outcome is not None and not rival_outcome[0]:
                        function = single[1]["function"]
                        review = corrections[-1]
                        review["trials"] = [trial, rival_trial]
                        review["question"] = self_correction.question(
                            public, baseline, function, review["roles"],
                            review.get("adjustment", (1, 0)), steps=review.get("steps"))
                        public = public + resolve(review, group, rival, function)
                        report["tests"] = len(public)
                        if review["selected"] == "pair":
                            group, common, trial = rival, failed, rival_trial
                if pair_key and (
                        remaining - failed or (failed - remaining).isdisjoint(common)):
                    history.reject(pair_key)
                # Вторая замена устранила весь остаток, но отменила часть первого
                # успеха. Проверяем её одну до записи отказа. Ни при каких условиях
                # не продолжаем от новой частичной версии или по ответу контроля.
                if (attempt is not None and corrections is not None and not (urgent or high_cost)
                        and "revisit" not in report and report["trials"] < TRIALS
                        and boards.competing_edits(changes, candidate, remaining, initial_failed, functions)):
                    separate_trial, separate = probe(group, original_only=True)
                    matched = separate is not None and not separate[0]
                    report["revisit"] = dict(trial=separate_trial, matched=matched,
                                             returned=numbers(remaining))
                    if changes[0]["function"] != candidate["function"]:
                        report["revisit"]["dependency"] = [candidate["function"], changes[0]["function"]]
                    if matched:
                        changes.clear()
                        used.clear()
                        failed = initial_failed
                        remaining, values = separate
                if remaining - failed:
                    if attempt is not None:
                        rejected.remember(attempt, current, remaining - failed)
                    continue
                fixed = failed - remaining
                # После изменения связей нельзя продолжать по старому графу.
                # Частичный успех не принимаем и не учим на нём доску Б.
                if len(group) == 1 and group[0][1].get("action") in ("restore_call", "remove_repeat"):
                    if remaining:
                        continue
                # Прогноз замены операндов должен сбыться на всех прямых
                # примерах. Не передаём ложный прогноз в историю пар.
                if len(group) == 1 and group[0][1].get("action") == "swap_operands":
                    if any(public[i][0] == group[0][1]["function"] for i in remaining):
                        continue
                if not fixed:
                    if common is None:
                        boards.observe(group[0], values)
                    else:
                        boards.observe_group(values)
                    continue
                if (reserve_single and remaining and not changes and attempt is not None and trial == 1
                        and report["trials"] < TRIALS and "reserved_trial" not in report):
                    alternative = reserved_single(language, original, functions, routes, public,
                                                  baseline, failed, group, values)
                    if alternative and not rejected.blocked((*alternative[0], alternative[1]["new"]), current):
                        reserved_trial, separate = probe((alternative,))
                        guard()
                        matched = separate is not None and not separate[0]
                        report["reserved_trial"] = dict(trial=reserved_trial, matched=matched)
                        # На неудаче продолжаем с прежним частичным успехом.
                        if matched:
                            group = (alternative,)
                            trial = reserved_trial
                            remaining, values = separate
                            fixed = failed
                # Группа обязана исправить общий контрпример. Совпадения балла
                # или одного лишь пути в статическом графе недостаточно.
                if common is not None:
                    if fixed.isdisjoint(common):
                        continue
                    witnesses = fixed & common
                    if len(group) > 2:
                        witnesses = boards.necessary(group, witnesses, lambda g: probe(g, omission=True)[1])
                        if not witnesses:
                            continue
                    elif pair_key is not None:
                        # Выбор по внешнему свидетельству относится к этому
                        # заказу. Точный кэш пары не знает редакцию требований.
                        # Подсказка облака не должна продлить себе приоритет через журнал пар.
                        if boards.relay != "cloud_b":
                            history.learn[pair_key] = None if used else pair_shape(history.scope, group, functions)
                        # Для межпроектного опыта годится одна пара, которая
                        # объяснила весь сбой на исходном снимке без иных правок.
                        if (role == "teach" and not used and not remaining
                                and boards.predicted_pair([(group, common)])):
                            learned = boards.lesson_pattern(section, group, functions)
                    shared = min(witnesses)
                for key, candidate in group:
                    function = candidate["function"]
                    if common is None:
                        possible = [i for i in sorted(fixed) if function in routes[i]]
                        if not possible:
                            raise Stop("unexplained")
                        i = max(possible, key=lambda i: routes[i][function])
                    else:
                        i = shared
                    change = dict(candidate, fixed=numbers(fixed), chain=witness(functions, routes[i], function))
                    if len(group) > 2:
                        change.update(chain_trial=trial, witness=i+1)
                        join = boards.fork_join(group, i)
                        if join is not None:
                            change["join"] = join
                        else:
                            joins = boards.nested_joins(group, i)
                            if joins:
                                change["joins"] = joins
                    elif common is not None:
                        change.update(pair=trial, witness=i+1)
                    changes.append(change)
                    used.add(key)
                current, failed, baseline = edited(original, changes), remaining, values
                break
            else:
                raise Stop("no_progress")
        if check(current, public)[0]:
            raise Stop("unstable")
        # Закрытый набор не участвует в подборе. После отказа не ищем другой вариант.
        if check(current, control)[0]:
            # Выбор закрыт. В память не попадает ни вход, ни ожидаемое значение.
            for key in history.learn:
                history.reject(key)
            raise Stop("control_failed")
        if role == "consult":
            report["lesson_decision"] = "high_cost" if high_cost else lessons.reason
        report.update(history.counts())
        report["pair_history_available"] = history.available
        report["cloud_priority"] = observations.decision
        report.update(status="verified", changes=changes, skipped=rejected.skipped, result=project.describe(name, files, current)[1])
        record_forecast(report)
        data = archive(name, files, original, current, public, report)
        guard()
        fd = os.open(out, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if Path(f"/proc/self/fd/{fd}").resolve(strict=True).is_relative_to(manifest.parent.resolve()):
                raise Stop("invalid_output")
            run_order.publish(fd, "result.zip", data)
        finally:
            os.close(fd)
        if history.learn or history.forget or history.withdraw:
            history.save(verified=True, guard=guard)
        return finish(report)
    except Stop as stop:
        result = dict(status=str(stop), trials=report["trials"], skipped=rejected.skipped)
        if "revisit" in report and str(stop) not in ("stale", "revoked"):
            result["revisit"] = report["revisit"]
        if "before_answer" in report:
            result["before_answer"] = report["before_answer"]
        if supplied or dialogue:
            result["evidence_trials"] = report["evidence_trials"]
        if str(stop) == "needs_example":
            result["agent_question"] = report["agent_question"]
            if on_question is not None:
                on_question(deepcopy(result["agent_question"]))
        if corrections and str(stop) not in ("stale", "revoked"):
            result["corrections"] = corrections
        if report["relays"] and str(stop) not in ("stale", "revoked"):
            result["relays"] = report["relays"]
        if report.get("chain_trials"):
            result.update(chain_trials=report["chain_trials"], omission_trials=report["omission_trials"])
        if report["pair_trials"]:
            result["pair_trials"] = report["pair_trials"]
            result.update(history.counts())
            if (history.forget or history.withdraw) and str(stop) in ("control_failed", "no_progress", "limit"):
                history.save(verified=False, guard=guard)
        return finish(result)
    except FileExistsError:
        return dict(status="exists")
    except subprocess.TimeoutExpired:
        return dict(status="timeout")
    finally:
        if conversation is not None:
            conversation.close()


def exchange(frame):
    """По одной JSON-строке на ход. Конец канала отменяет продолжение."""
    print(json.dumps(frame, ensure_ascii=False), flush=True)
    data = sys.stdin.buffer.readline(4097)
    if not data:
        return None
    if len(data) > 4096 or not data.endswith(b"\n"):
        return {}
    try:
        response = json.loads(data.decode("utf-8"), object_pairs_hook=project.unique)
    except (ValueError, RecursionError):
        return {}
    return response if type(response) is dict else {}


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for key in ("manifest", "tests", "controls"):
        parser.add_argument(key, type=Path)
    parser.add_argument("--stand", type=Path)
    parser.add_argument("--confirm")
    parser.add_argument("--out", type=Path)
    parser.add_argument("--urgent", action="store_true", help="Разрешить раннюю пробу пары при срочном заказе")
    parser.add_argument("--high-cost", action="store_true", help="Высокая цена ошибки, оставить прежний порядок")
    channel = parser.add_mutually_exclusive_group()
    channel.add_argument("--alexander", action="store_true", help="Уточнение в текущем терминале Александра")
    channel.add_argument("--dialogue", action="store_true", help="Принять одно уточнение и подтверждение через JSON-строки")
    parser.add_argument("--evidence", action="append", default=[],
                        help="Разрешённый открытый файл примеров относительно проекта. Можно повторить.")
    parser.add_argument("--cascade-library", type=Path, help="С --consult показать совет без изменения ремонта")
    group = parser.add_mutually_exclusive_group()
    group.add_argument("--teach", help="Поделиться проверенной подсказкой в указанной группе")
    group.add_argument("--consult", help="Свериться с указанной группой и учитывать опровержения")
    try:
        options = vars(parser.parse_args())
        if options.pop("dialogue"):
            options.update(clarify=exchange, approve=exchange)
        if options.pop("alexander"):
            import alexander_dialogue
            options["conversation"] = alexander_dialogue.terminal()
        result = repair(**options)
    except (ValueError, OSError, RecursionError, RuntimeError):
        result = dict(status="unavailable")
    print(json.dumps(result, ensure_ascii=False))
    return 0 if result["status"] in ("planned", "verified") else 1


if __name__ == "__main__":
    raise SystemExit(main())
