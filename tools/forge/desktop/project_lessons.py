"""P05. Локальные подсказки для явно выбранной группы проектов одного языка.

Группу выбирает владелец стенда вне исходников заказа. Имя группы разделяет
опыт, но не заменяет проверку прав. Доверяем владельцу локального хранилища.
"""

import argparse
import fcntl
import hashlib
import json
import os
from pathlib import Path
import re
import uuid

import project
import run_order


def digest(*values):
    return hashlib.sha256(json.dumps(values).encode()).hexdigest()


def scope(group, language):
    if not isinstance(group, str) or not re.fullmatch(r"[a-zA-Z0-9_-]{1,48}", group):
        raise ValueError("Недопустимая группа опыта")
    return digest("P05-1", group, language)


class Book:
    # Объявленный предел на группу. При заполнении не вытесняем опровержения.
    LIMIT = 64

    def __init__(self, stand, section):
        self.home = stand / ".stand"
        self.file = "forge-lessons-" + section + ".json"

    def read(self, fd):
        try:
            rows = json.loads(project.read_file(fd, self.file, 20000))
        except FileNotFoundError:
            return []
        if not isinstance(rows, list) or len(rows) > self.LIMIT:
            raise ValueError("Повреждён список уроков")
        seen = set()
        for row in rows:
            if (not isinstance(row, list) or len(row) != 5 or type(row[4]) is not bool
                    or any(not isinstance(x, str) or not re.fullmatch("[0-9a-f]{64}", x) for x in row[:4])
                    or (row[0], row[2]) in seen):
                raise ValueError("Повреждён урок")
            seen.add((row[0], row[2]))
        return rows

    def access(self, *, add=None, forget=None, guard=None):
        fd = os.open(self.home, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)
        try:
            if add is None and forget is None:
                return self.read(fd)
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            rows = self.read(fd)
            if forget is not None:
                kept = [row for row in rows if digest(row) != forget]
                if len(kept) == len(rows):
                    return "absent"
                status = "forgotten"
            else:
                # Один голос на каталог и форму. Новая проверка заменяет старую.
                kept = [row for row in rows if (row[0], row[2]) != (add[0], add[2])]
                if len(kept) >= self.LIMIT:
                    return "full"
                kept.append(add)
                status = "saved" if add[4] else "refuted"
                guard()
            tmp = "." + uuid.uuid4().hex
            run_order.publish(fd, tmp, json.dumps(kept).encode())
            try:
                os.replace(tmp, self.file, src_dir_fd=fd, dst_dir_fd=fd)
            except OSError:
                os.unlink(tmp, dir_fd=fd)
                raise
            return status
        finally:
            os.close(fd)


class Lessons:
    def __init__(self, stand, section, manifest, sources):
        self.book = Book(stand, section)
        self.section = section
        root = manifest.parent.resolve()
        self.owner = digest(section, str(root))
        # Перенос неизменных файлов в другой каталог или переименование
        # файлов не создаёт независимого подтверждения.
        self.content = digest(section, sorted(hashlib.sha256(b).hexdigest() for b in sources.values()))
        self.available = not self.book.home.resolve().is_relative_to(root)
        self.reason = "not_applicable"
        self.selected = None
        self.matched = None
        self.record_id = None

    def decision(self, pattern):
        if not self.available:
            return "unavailable"
        if not pattern:
            return "unsupported"
        shape, change = pattern
        try:
            rows = self.book.access()
        except (OSError, ValueError, RecursionError):
            return "unavailable"
        others = set()
        for owner, content, form, edit, passed in rows:
            if form != shape:
                continue
            if not passed and edit == change:
                return "refuted"
            if passed and edit != change:
                return "conflict"
            if passed and owner != self.owner and content != self.content:
                others.add(content)
        # Минимум в два независимых подтверждения объявлен для первого опыта.
        return "supported" if len(others) >= 2 else "insufficient"

    def prefer(self, pattern):
        self.reason = self.decision(pattern)
        if self.reason != "supported":
            return False
        self.selected = pattern
        return True

    def valid(self):
        return self.selected is None or self.decision(self.selected) == "supported"

    def record(self, pattern, passed, guard):
        if not self.available:
            return "unavailable"
        try:
            row = [self.owner, self.content, *pattern, passed]
            status = self.book.access(add=row, guard=guard)
            if status in ("saved", "refuted"):
                self.record_id = digest(row)
            return status
        except (OSError, ValueError, RecursionError, RuntimeError):
            return "unavailable"


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("stand", type=Path)
    parser.add_argument("group")
    parser.add_argument("language", choices=("python", "kotlin"))
    parser.add_argument("--forget", help="Отозвать одну запись по её номеру")
    args = parser.parse_args()
    try:
        book = Book(args.stand, scope(args.group, args.language))
        if args.forget is not None:
            print(book.access(forget=args.forget))
        else:
            for row in book.access():
                print(digest(row), "подтверждение" if row[4] else "опровержение")
    except (OSError, ValueError, RecursionError, RuntimeError):
        raise SystemExit("Хранилище уроков недоступно")


if __name__ == "__main__":
    main()
