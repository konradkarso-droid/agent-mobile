"""Локальная история F33. Одна строка относится к проверенному варианту целиком.

Связь с объявлением ограничена каталогом и редакцией исходной программы.
История подсказывает, что проверить, но не разрешает запуск или пропуск пробы.
"""
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import uuid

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
        if (type(row) is not list or len(row) != 5 or not all(valid_id(row[i]) for i in (0, 1, 4))
                or type(row[2]) is not str or row[2] not in OUTCOMES or (row[1], row[2]) in seen
                or type(row[3]) is not list or not 1 <= len(row[3]) <= 64):
            raise ValueError("Повреждена запись истории")
        seen.add((row[1], row[2]))
        for move in row[3]:
            if (type(move) is not list or len(move) != 4 or not valid_id(move[0])
                    or not valid_action(move[1])
                    or type(move[2]) is not int or not 1 <= move[2] <= project.FILE_BYTES
                    or type(move[3]) is not int or not 0 <= move[3] <= project.FILE_BYTES):
                raise ValueError("Повреждена координата правки")
    return rows


def recall(stand, manifest, keys, public=None):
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
    for owner, trial, outcome, moves, requirement in rows:
        if scope != owner:
            continue
        selected = [dict(key=key, action=action, line=line, column=column)
                    for key, action, line, column in moves if key in keys]
        if selected:
            entry = dict(trial=trial, outcome=outcome, edits=len(moves), places=selected)
            if examples is not None:
                entry["same_examples"] = examples == requirement
            entries.append(entry)
    return dict(status="found" if entries else "empty", entries=entries)


class History:
    def __init__(self, stand, manifest, revision, language, functions):
        self.stand, self.manifest = stand, manifest
        self.keys = coordinates(revision, language, functions)
        self.scope = digest(str(manifest.resolve()))
        self.pending = {}

    def record(self, public, edits, outcome):
        if not edits or len(edits) > 64:
            return
        # Один опыт даже после повтора. Требования различаем по открытому набору.
        # Ни входы, ни значения контроля, ни фрагменты кода не записываются.
        moves = [[self.keys[e["function"]], action_of(e), e["line"], e["column"]]
                 for e in edits]
        examples = digest(self.scope, public)
        trial = digest(examples, moves, [(e["old"], e["new"]) for e in edits])
        self.pending[trial] = [self.scope, trial, outcome, moves, examples]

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
            data = json.dumps(rows).encode()
            if len(data) > 512 * 1024:
                return
            tmp = "." + uuid.uuid4().hex
            run_order.publish(fd, tmp, data)
            try:
                guard()
                os.replace(tmp, FILE, src_dir_fd=fd, dst_dir_fd=fd)
            except BaseException:
                os.unlink(tmp, dir_fd=fd)
                raise
        finally:
            os.close(fd)
