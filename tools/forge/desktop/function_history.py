"""Локальная история F33. Одна строка относится к проверенному варианту целиком.

Связь с объявлением ограничена каталогом и редакцией исходной программы.
История меняет очередь проб, но не разрешает запуск или пропуск проверки.
"""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import uuid

import operand_mirror
import project
import run_order

FILE = "forge-functions-v1.json"
LIMIT = 64  # Объявленный предел вариантов на стенд, старые уступают место новым.
OUTCOMES = {"regression", "no_progress", "partial", "open_match", "control_failed", "verified"}
ACTIONS = {"operator", "swap_operands", "restore_call", "remove_repeat"}
# В журнал можно перенести знак операции. Восстановленный вызов целиком
# может содержать имена из исходника, поэтому у него остаётся только вид правки.
OPERATORS = {"is", "is not", "True", "False", "true", "false", "+", "-", "*", "/", "//", "%",
             ">", ">=", "<", "<=", "==", "!=", "and", "or", "&&", "||", "+=", "-="}


def action_of(edit):
    action = edit.get("action", "operator")
    if action == "operator" and edit["old"] in OPERATORS and edit["new"] in OPERATORS:
        return edit["old"] + " -> " + edit["new"]
    return action


def valid_action(action):
    if type(action) is not str:
        return False
    old, arrow, new = action.partition(" -> ")
    return action in ACTIONS or bool(arrow and old in OPERATORS and new in OPERATORS)


def digest(*values):
    return hashlib.sha256(json.dumps(values, sort_keys=True).encode()).hexdigest()


def coordinates(revision, language, functions):
    # analyze сохраняет порядок объявлений каждого файла. Как в P06, не ищем
    # функцию только по имени. Если анализаторы дали разные адреса, совпадения нет.
    positions = {}
    keys = {}
    for name, (path, fn) in functions.items():
        positions[path] = positions.get(path, 0) + 1
        address = dict(language=language, path=path, line=fn["line"], name=name)
        keys[name] = project.declaration_key(revision, address, positions[path])
    return keys


def directory(stand, manifest):
    fd = os.open(stand / ".stand", os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
    try:
        if Path(f"/proc/self/fd/{fd}").resolve(strict=True).is_relative_to(manifest.parent.resolve()):
            raise ValueError("История должна лежать вне проекта")
        return fd
    except BaseException:
        os.close(fd)
        raise


def load(fd):
    try:
        rows = json.loads(project.read_file(fd, FILE, 512 * 1024))
    except FileNotFoundError:
        return []

    def valid_id(value):
        return isinstance(value, str) and re.fullmatch("[0-9a-f]{64}", value)

    if type(rows) is not list or len(rows) > LIMIT:
        raise ValueError("Повреждена история функций")
    seen = set()
    for row in rows:
        if (type(row) is not list or len(row) not in (5, 6) or not all(valid_id(row[i]) for i in (0, 1, 4))
                or type(row[2]) is not str or row[2] not in OUTCOMES or (row[1], row[2]) in seen
                or type(row[3]) is not list or not 1 <= len(row[3]) <= 64):
            raise ValueError("Повреждена запись истории")
        # Строки старого формата остаются доступны только для просмотра.
        if len(row) == 6:
            hint = row[5]
            if (row[2] not in ("verified", "control_failed") or type(hint) is not list
                    or len(hint) != 4 or not all(valid_id(x) for x in hint[:3])
                    or type(hint[3]) is not bool or len(row[3]) not in (1, 2)):
                raise ValueError("Повреждена подсказка доски")
        seen.add((row[1], row[2]))
        for move in row[3]:
            if (type(move) is not list or len(move) != 4 or not valid_id(move[0])
                    or not valid_action(move[1])
                    or type(move[2]) is not int or not 1 <= move[2] <= project.FILE_BYTES
                    or type(move[3]) is not int or not 0 <= move[3] <= project.FILE_BYTES):
                raise ValueError("Повреждена координата правки")
    return rows


def recall(stand, manifest, keys, public=None, *, stamp=None):
    """Только запрошенные объявления. Общий номер связывает участников одной пробы."""
    try:
        scope = digest(str(manifest.resolve()))
        fd = directory(stand, manifest)
        try:
            rows = load(fd)
        finally:
            os.close(fd)
    except (OSError, ValueError, RecursionError, RuntimeError):
        return dict(status="unavailable")
    entries = []
    examples = digest(scope, public) if public is not None else None
    for row in rows:
        owner, trial, outcome, moves, requirement = row[:5]
        if scope != owner:
            continue
        selected = [dict(key=key, action=action, line=line, column=column)
                    for key, action, line, column in moves if key in keys]
        if selected:
            entry = dict(trial=trial, outcome=outcome, edits=len(moves), places=selected)
            if examples is not None:
                entry["same_examples"] = examples == requirement
            entries.append(entry)
    view = dict(status="found" if entries else "empty", entries=entries)
    if stamp is not None:
        # При планировании нет фактического сбоя. Показываем только совпадения
        # пути и открытых примеров. Старые адреса не выдаём за новые.
        view["prior_revisions"] = [
            dict(trial=row[1], outcome=row[2], board="A" if len(row[3]) == 1 else "B")
            for row in rows if len(row) == 6 and row[0] == scope and row[4] == examples
            and row[5][0] == stamp and all(move[0] not in keys for move in row[3])]
    return view


def simple_formula(language, body, fn):
    # Перенос по ролям ограничен целым файлом с одной явной формулой.
    # Зеркало различает a - b и b - a. Полное совпадение не даёт потерять
    # импорт, декоратор, ещё одно выражение или инициализацию на уровне файла.
    text = body.decode("utf-8-sig").replace("\r\n", "\n").rstrip("\n")
    if len(text) > 4096:  # Объявленный предел распознавания простой формулы.
        return None
    pattern = operand_mirror.PYTHON if language == "python" else operand_mirror.KOTLIN
    # Можно присвоить значение местной переменной и сразу вернуть её.
    # Другие инструкции, другой результат и затенение аргумента исключены.
    lines = text.split("\n")
    python = language == "python"
    temporary = None
    if len(lines) > 2:
        if python:
            if len(lines) != 3 or not lines[0].endswith(":"):
                return None
            head = lines[0] + " return "
            prefix = ""
        else:
            if len(lines) != 4 or not lines[0].endswith("{") or lines[3] != "}":
                return None
            head = lines[0][:-1] + "= "
            prefix = "val +"
        match = re.fullmatch(rf" +{prefix}({operand_mirror.NAME}) *= *(.+)", lines[1])
        if not match or lines[2].strip() != "return " + match[1]:
            return None
        temporary = match[1]
        text = head + match[2]
    parsed = pattern.fullmatch(text)
    if not parsed or temporary in parsed.group(2, 3):
        return None
    formula = operand_mirror.expression(language, text.split("\n"), dict(fn, line=1))
    if formula:
        return digest("operands", fn["name"], formula["op"], formula["reverse"])


def route_stamp(project_name, language, sources, functions, routes):
    # Номер редакции меняется даже из-за постороннего файла. Для переноса
    # сравниваем все файлы на путях открытых примеров. За пределами
    # простой формулы разрешаем только пустые строки в начале файла.
    paths = {functions[name][0] for route in routes for name in route}
    by_path = {}
    for path, fn in functions.values():
        by_path.setdefault(path, []).append(fn)
    files, offsets = [], {}
    for path in sorted(paths):
        source = sources[path]
        body = source.lstrip(b"\r\n")
        formula = simple_formula(language, body, by_path[path][0]) if len(by_path[path]) == 1 else None
        if formula:
            # В этой форме ровно одна операция. Номер строки и колонка
            # могут измениться вместе с длиной имён, роль операции остаётся.
            offsets[path] = None
            files.append((path, formula))
        else:
            offsets[path] = source[:len(source) - len(body)].count(b"\n")
            files.append((path, hashlib.sha256(body).hexdigest()))
    return digest(project_name, language, files), offsets


def write_rows(fd, rows, guard):
    data = json.dumps(rows).encode()
    if len(data) > 512 * 1024:
        raise ValueError("Переполнение истории")
    tmp = "." + uuid.uuid4().hex
    run_order.publish(fd, tmp, data)
    try:
        guard()
        os.replace(tmp, FILE, src_dir_fd=fd, dst_dir_fd=fd)
    except BaseException:
        os.unlink(tmp, dir_fd=fd)
        raise


class History:
    def __init__(self, stand, manifest, revision, language, functions, *,
                 project_name, sources, routes, public, baseline):
        self.stand, self.manifest = stand, manifest
        self.keys = coordinates(revision, language, functions)
        self.scope = digest(str(manifest.resolve()))
        self.pending = {}
        self.stamp, self.offsets = route_stamp(project_name, language, sources, functions, routes)
        self.examples = digest(self.scope, public)
        self.before = digest(self.scope, baseline)
        self.decision = "inactive"
        self.spent = False

    def pattern(self, edits):
        # Решение берём только из нынешней очереди. Журнал не поставляет код.
        def address(e):
            offset = self.offsets[e["path"]]
            position = (0, 0) if offset is None else (e["line"] - offset, e["column"])
            return e["path"], e["function"], *position, e["old"], e["new"]
        return digest(sorted(map(address, edits)))

    def select(self, rows):
        matches = [r for r in rows if len(r) == 6 and r[0] == self.scope and r[4] == self.examples
                   and r[5][:2] == [self.stamp, self.before]]
        if not matches:
            self.decision = "no_match"
        elif any(r[2] == "control_failed" for r in matches) or len({r[5][2] for r in matches}) != 1:
            self.decision = "conflict"
        elif not matches[0][5][3]:
            self.decision = "spent"
        else:
            self.decision = "waiting"
            row = matches[0]
            return dict(trial=row[1], count=len(row[3]), pattern=row[5][2])

    def offer(self):
        try:
            fd = directory(self.stand, self.manifest)
            try:
                return self.select(load(fd))
            finally:
                os.close(fd)
        except (OSError, ValueError, RecursionError, RuntimeError):
            self.decision = "unavailable"

    def claim(self, offer, guard):
        # Два запуска могут читать одну подсказку. Снимаем её до пробы
        # под блокировкой, даже если процесс потом прервётся.
        if self.spent:
            return False
        try:
            fd = directory(self.stand, self.manifest)
            try:
                fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
                rows = load(fd)
                if self.select(rows) != offer:
                    return False
                for row in rows:
                    if (len(row) == 6 and row[0] == self.scope and row[4] == self.examples
                            and row[5][:2] == [self.stamp, self.before]):
                        row[5][3] = False
                write_rows(fd, rows, guard)
                self.decision = "single" if offer["count"] == 1 else "pair"
                self.spent = True
                return True
            finally:
                os.close(fd)
        except (OSError, ValueError, RecursionError, RuntimeError):
            self.decision = "unavailable"
            return False

    def record(self, public, edits, outcome):
        if not edits or len(edits) > 64:
            return
        # Один опыт даже после повтора. Требования различаем по открытому набору.
        # Ни входы, ни значения контроля, ни фрагменты кода не записываются.
        moves = [[self.keys[e["function"]], action_of(e), e["line"], e["column"]]
                 for e in edits]
        examples = digest(self.scope, public)
        trial = digest(examples, moves, [(e["old"], e["new"]) for e in edits])
        row = [self.scope, trial, outcome, moves, examples]
        # Две последовательные удачи А не дают права на ранний ход пары Б.
        pair = len(edits) == 2 and "pair" in edits[0] and edits[0]["pair"] == edits[1].get("pair")
        if (outcome in ("verified", "control_failed") and examples == self.examples
                and (len(edits) == 1 or pair) and all("action" not in e for e in edits)):
            row.append([self.stamp, self.before, self.pattern(edits), outcome == "verified" and not self.spent])
        self.pending[trial] = row

    def save(self, guard):
        if not self.pending:
            return
        fd = directory(self.stand, self.manifest)
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            previous = load(fd)
            latest = list(reversed(self.pending.values()))
            seen = {(row[1], row[2]) for row in latest}
            rows = (latest + [r for r in previous if (r[1], r[2]) not in seen])[:LIMIT]
            if rows == previous:
                return
            write_rows(fd, rows, guard)
        finally:
            os.close(fd)
