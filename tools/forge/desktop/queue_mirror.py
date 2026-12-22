"""Опыт F33 на снимках учебной очереди с одним обязательным запуском.

Номер запуска выдаёт наблюдатель при фактическом входе в обработчик.
Повторное чтение квитанции сохраняет номер. Перезапуск обработчика
получает новый номер даже после перезагрузки. Без этой гарантии и
без полного журнала вывод о числе запусков неприменим.
"""

from dataclasses import dataclass


@dataclass(frozen=True)
class Job:
    project: str
    task: str
    revision: str


@dataclass(frozen=True)
class Receipt:
    job: Job
    execution: str
    route: str
    result: int | None


@dataclass(frozen=True)
class Snapshot:
    job: Job
    receipts: tuple[Receipt, ...]
    closed: bool
    complete: bool


@dataclass(frozen=True)
class Finding:
    status: str
    launches: int | None
    question: str


def compare(snapshot: Snapshot, *, expected: int, usual: str, allowed: frozenset[str]) -> Finding:
    """Соседняя реализация подсказывает обычный путь. Цель задаёт владелец."""
    if type(expected) is not int or not usual or usual not in allowed:
        raise ValueError("Нужны целый результат и допустимый путь для сравнения")
    key = snapshot.job
    unknown = Finding("unknown", None, "Есть ли полный журнал именно этой редакции?")
    if not all((key.project, key.task, key.revision)) or snapshot.complete is not True:
        return unknown
    if snapshot.closed is not True:
        return Finding("pending", None, "Завершилось ли наблюдение за очередью?")
    seen = {}
    for entry in snapshot.receipts:
        if entry.job != key:
            continue
        if not entry.execution or not entry.route or (entry.result is not None and type(entry.result) is not int):
            return unknown
        if seen.setdefault(entry.execution, entry) != entry:
            return unknown
    if not seen:
        return Finding("missed", 0, "Где между постановкой и входом в обработчик потерялось задание?")
    if len(seen) > 1:
        return Finding("duplicate", len(seen), "Кто повторно запустил уже взятое задание?")
    only, = seen.values()
    if only.route not in allowed:
        return Finding("unexpected_route", 1, "Разрешён ли этот путь условиями задачи?")
    if only.result is None:
        return Finding("unfinished", 1, "Почему после запуска нет результата?")
    if only.result != expected:
        return Finding("wrong_result", 1, "На каком шаге изменился результат?")
    if only.route != usual:
        return Finding("alternative", 1, "Путь отличается. На этом примере условия выполнены.")
    return Finding("match", 1, "На этом примере расхождения нет.")
