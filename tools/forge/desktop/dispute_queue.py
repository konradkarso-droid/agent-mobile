"""Возврат открытых споров P06. Один владелец, закрытый каталог опыта.
В очереди только привязка и открытые квитанции. Проверяющий и измеритель
заново предоставляются на каждый проход. Исполняемых заданий в файле нет."""
from collections import Counter
from dataclasses import dataclass
import json
from typing import Callable

from source_check import Receipt, Trace
from task_review import answers, compatible, investigate, support
from task_scale import Result, Scale, valid_receipt, validate


@dataclass(frozen=True)
class Job:
    small: Scale
    wide: Scale
    full: Scale
    scopes: tuple
    read: Callable
    audit: Callable

    def binding(self):
        validate(self.scopes)
        if not (self.small.task == self.wide.task == self.full.task and
                self.small.domain & self.wide.domain == self.small.domain and
                self.wide.domain & self.full.domain == self.wide.domain):
            raise ValueError("Разные задачи или области спора")
        scope = self.scopes[0]
        return json.dumps([scope.project, scope.revision, [s.question for s in self.scopes],
                           self.full.task, self.small.domain, self.wide.domain, self.full.domain])


def ticket(job, log):
    rows = []
    for j, r in enumerate(log):
        trace = r.trace
        i = job.scopes.index(trace.scope)
        if not valid_receipt(r, job.scopes[i], log[:j]) or any(row[0] == i for row in rows):
            raise ValueError("Нарушена привязка квитанции")
        rows.append([i, trace.source, trace.packet, r.value])
    return job.binding(), rows


def restore(job, rows):
    if not 1 <= len(rows) <= 6 or any(type(i) is not int or not 0 <= i < 6 for i, *_ in rows):
        raise ValueError("Неверные позиции вопросов")
    log = tuple(Receipt(Trace(job.scopes[i], source, packet), value)
                for i, source, packet, value in rows)
    ticket(job, log)  # Повторно проверяем источники и уникальность пакетов.
    first = job.small.run(job.scopes, {r.trace.scope: r for r in log}.get)
    if first.status != "READY" or log[:len(first.receipts)] != first.receipts:
        raise ValueError("Потерян исходный путь")
    return first, log


def reserve(job, log):
    """Глубина худшей ветки и верхняя граница всех будущих чтений.
    Каждая новая проба может также потребовать своего контроля. В листе
    уже известна точная длина минимального основания для Суда."""
    facts = [(job.scopes.index(r.trace.scope), r.value) for r in log]
    left = compatible(job.full, facts)
    if not left:
        raise ValueError("Противоречивая история спора")
    possible = answers(job.full, left)
    if len(possible) == 1:
        ready = Result("READY", possible.pop(), log)
        return 0, len(support(job.full, job.scopes, ready))
    depth = job.full.questions[left][1][0]
    return depth, len(log) + 2 * depth


def resume(send, pending, jobs, budget, *, release=True, reuse=None):
    """Один проход по очереди. Отсутствие источника не отменяет задачу.
    Явное снятие обозначено None. Ожидающее дело сохраняет место перед
    новыми, но не мешает пройти более короткому, если резерва не хватило."""
    if type(budget) is not int or budget < 0:
        raise ValueError("Нужен целый неотрицательный лимит")
    stats, outcomes, remaining = Counter(), {}, budget
    for key, (binding, rows) in list(pending.items()):
        if key not in jobs:
            outcomes[key] = "UNAVAILABLE", None
            continue
        job = jobs[key]
        if job is None or binding != job.binding():
            outcomes[key] = ("CANCELLED" if job is None else "STALE"), None
            del pending[key]
            continue
        first, log = restore(job, rows)
        # Доверенный снимок сокращает только открытую часть пути.
        # Пересчитываем резерв вместе со всем независимым контролем.
        paid = len(log)
        if reuse is not None:
            log = reuse.extend(job.full, job.scopes, log)
        depth, hold = reserve(job, log)
        if hold > remaining:
            outcomes[key] = "DEFERRED", None
            continue
        remaining -= hold
        if reuse is not None:
            stats["reused"] += len(log) - paid
        stats["series"] += int(depth > 1)
        stats["reserved_questions"] += depth
        used = 0

        def read(scope):
            nonlocal used
            used += 1  # Неудачная попытка тоже стоит чтения.
            return job.read(scope)

        # После каждого показания дерево выбирает новую ветку. Лимит
        # относится ко всей серии, включая обязательную независимую проверку.
        _, result = investigate(send, job.small, job.full, job.scopes, read, extra=depth,
                                previous=first, continuation=log[len(first.receipts):])
        status, checks = result.status, 0
        if status == "READY":
            status, checks = job.audit(result)
        if status == "FIT" and (not checks or checks != len(support(job.full, job.scopes, result))):
            raise ValueError("Не проверено всё основание")
        if type(checks) is not int or checks < 0 or used > depth or used + checks > hold:
            raise ValueError("Серия вышла за пределы резерва")
        stats.update(questions=used, checks=checks, cost=used + checks, unused=hold - used - checks)
        if release:
            remaining += hold - used - checks
        if status in ("FIT", "VETO"):
            del pending[key]
        else:
            pending[key] = ticket(job, result.receipts)
        outcomes[key] = status, result.answer if status == "FIT" else None
    stats["pending"] = len(pending)
    return outcomes, stats


def save(path, pending):
    """Снимок между проходами одной очереди. Порядок задаётся списком."""
    temp = path.with_suffix(".tmp")
    temp.write_text(json.dumps(list(pending.items())), encoding="utf-8")
    temp.replace(path)


def load(path):
    entries = json.loads(path.read_text(encoding="utf-8"))
    pending = dict(entries)
    if len(pending) != len(entries):
        raise ValueError("Повторный номер спора")
    return pending
