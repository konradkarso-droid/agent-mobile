"""P05. Накопление последствий в отдельном учебном каталоге владельца."""

from copy import deepcopy
import fcntl
import json
import os
import re
import uuid

import project
import project_lessons
import run_order


# Объявленные границы опыта для каждой формы программы. Два разных набора
# примеров ещё не доказывают переносимость на независимые внешние проекты.
MIN_SUPPORT = 2
LIMIT = 64
LOCAL = "quotient-minus"
DISCOUNT = "direct-discount"
SIGNALS = {"both": {"lost", "gained"}, "pair": {"faster", "harm"}, "single": {"prevented", "harm"}}
FORMS = {LOCAL: ("both", "pair"), DISCOUNT: ("single", "pair")}


def sample(public):
    # Имя функции, порядок и повтор строки не должны давать новый голос.
    # Вызывается после проверки области целых чисел наблюдателем.
    rows = sorted({(a, b, c, expected) for _, (a, b, c), expected in public
                   if a // b - c != expected})
    return project_lessons.digest("P05-public-1", rows)


def signal(state, keep, remove):
    """Сравнение после исполнения. Сбой среды отсекается до этой точки."""
    import lesson_audit
    pair = lesson_audit.comparison(keep, remove)
    if state == "single":
        # Здесь сравниваем обычный порядок без пересмотра и с ним.
        # Одинаковая выдача не означает, что сохранился и урок.
        if pair["outcome"] in ("different", "lost") and remove["status"] in ("verified", "control_failed"):
            return "harm"
        if (pair["outcome"] == "same" and keep.get("result") and keep.get("lesson_write") == "refuted"
                and any(r["reason"] == "lesson" and r["matched"] is False for r in keep.get("relays", ()))
                and not remove.get("lesson_write") and not remove.get("relays")
                and any(r["reason"] == "prefer_single" for r in remove.get("corrections", ()))
                and remove["trials"] < keep["trials"]):
            return "prevented"
    if state == "both":
        # Только стресс-опыт. Одинаковые открытые примеры могут скрывать
        # разные требования. Учитываем обе стороны, даже при повторе.
        # После отказа контроля в отчёте нет lesson_decision. Сравниваем
        # именно выданные копии и отказ, не приписывая остановке причину.
        if not keep.get("relays") and pair["open_match"] is True:
            if pair["status"] == ["control_failed", "verified"] and pair["decision"] == "supported":
                return "gained"
            if pair["status"] == ["verified", "control_failed"] and pair["refuted"]:
                return "lost"
    if state == "pair" and keep.get("lesson_decision") == "refuted":
        if pair["refuted"] or pair["outcome"] == "different":
            return "harm"
        if pair["status"] == ["verified", "control_failed"] and pair["open_match"] is True:
            return "harm"
        if (pair["outcome"] == "same" and keep.get("result") and pair["open_match"] is True
                and pair["decision"] == "supported"):
            before, after = pair["trials"]
            if after != before:
                return "faster" if after < before else "harm"
    return None


def advise(rows, state, public):
    """Не выдаём знакомый пример за перенос и не голосуем большинством против отказа."""
    known = rows.get(state, {})
    key = sample(public) if state in rows else None
    other = [effects for identity, effects in known.items() if identity != key]
    effects = set().union(*other)
    action, reason = "abstain", "insufficient"
    if state not in rows:
        reason = "outside"
    elif state == "both" and effects == SIGNALS["both"]:
        action, reason = "review", "opposite_outcomes"
    elif "harm" in set().union(*known.values()):
        # Даже на повторном заказе нельзя забывать известный вред.
        action, reason = "keep", "harm"
    elif state == "single" and sum("prevented" in row for row in other) >= MIN_SUPPORT:
        action, reason = "review", "open_refutation"
    elif state == "pair" and sum("faster" in row for row in other) >= MIN_SUPPORT:
        action, reason = "restore", "same_result_fewer_trials"
    return dict(action=action, reason=reason, samples=len(other))


class Library:
    """Один файл на язык и версию развилки. Книга рабочих уроков сюда не входит."""

    def __init__(self, directory, language, *, form=LOCAL):
        if language not in ("python", "kotlin"):
            raise ValueError("Неизвестный язык")
        self.directory = directory
        if form not in FORMS:
            raise ValueError("Неизвестная форма")
        self.states = FORMS[form]
        self.filename = f"cascade-{form}-v1-{language}.json"
        fd = self.open()
        try:
            self.initial = self.read(fd)
        finally:
            os.close(fd)
        self.rows = deepcopy(self.initial)

    def open(self):
        return os.open(self.directory, os.O_RDONLY | os.O_DIRECTORY | os.O_NOFOLLOW)

    def read(self, fd):
        try:
            raw = project.read_file(fd, self.filename, 16384)
        except FileNotFoundError:
            return {state: {} for state in self.states}
        data = json.loads(raw, object_pairs_hook=project.unique)
        if not isinstance(data, dict) or set(data) != set(self.states):
            raise ValueError("Неизвестная структура библиотеки")
        for state, group in data.items():
            if not isinstance(group, dict) or len(group) > LIMIT:
                raise ValueError("Нарушена граница библиотеки")
            for key, values in group.items():
                if (not re.fullmatch("[0-9a-f]{64}", key) or not isinstance(values, list)
                        or not values or any(type(v) is not str or v not in SIGNALS[state] for v in values)
                        or values != sorted(set(values))):
                    raise ValueError("Повреждено наблюдение")
        return data

    def observe(self, state, public, keep, remove):
        effect = signal(state, keep, remove) if state in self.states else None
        if not effect:
            return "unscored"
        group = self.rows[state]
        key = sample(public)
        if key not in group and len(group) >= LIMIT:
            raise ValueError("Библиотека заполнена")
        group[key] = sorted(set(group.get(key, ())) | {effect})
        return effect

    def commit(self):
        # Проверяем исходное состояние под блокировкой вместо перезаписи
        # чужого параллельного опыта. При конфликте нужен новый замер.
        fd = self.open()
        try:
            fcntl.flock(fd, fcntl.LOCK_EX | fcntl.LOCK_NB)
            if self.read(fd) != self.initial:
                raise RuntimeError("Библиотека изменилась во время опыта")
            if self.rows == self.initial:
                return "unchanged"
            tmp = "." + uuid.uuid4().hex
            run_order.publish(fd, tmp, json.dumps(self.rows, sort_keys=True).encode())
            try:
                os.replace(tmp, self.filename, src_dir_fd=fd, dst_dir_fd=fd)
            except OSError:
                os.unlink(tmp, dir_fd=fd)
                raise
            self.initial = deepcopy(self.rows)
            return "saved"
        finally:
            os.close(fd)
