"""Доступность независимой проверки на стенде. Происхождение задаёт
исполнитель. Совпадение или различие самих ответов не раскрывает родство.
В одной карте перечислены все связи конкретного опыта до первичных записей.
"""
from dataclasses import dataclass

import code_gap_map as gap
from construct_probe import challenge


@dataclass(frozen=True)
class Scope:
    project: str
    revision: str
    question: tuple


@dataclass(frozen=True)
class Trace:
    scope: Scope
    source: str
    packet: str
    direct: bool = True


def lineage(graph, source):
    """И у пересказа, и у сводки может быть общий предок с исходным
    измерением. Пустой кортеж означает явно известный первичный источник.
    Пропущенная запись, цикл или незавершённый обход не дают такого знания."""
    seen, active = set(), set()

    def visit(node):
        if type(node) is not str or not node.strip() or node != node.strip() or node in active:
            return False
        if node in seen:
            return True
        parents = graph.get(node)
        if type(parents) is not tuple or len(parents) > 64 or len(seen) + len(active) >= 64:
            return False
        active.add(node)
        if not all(visit(parent) for parent in parents):
            return False
        active.remove(node)
        seen.add(node)
        return True

    return frozenset(seen) if visit(source) else None


def select(scope, originals, candidates, graph, *, replay=False):
    """Только метаданные. Проверяем привязку к вопросу и редакции до чтения.
    Для контроля нужен новый вход. Только для проверки прошлого урока
    требуется заново измерить исходный вход по отдельному пути."""
    if not originals or not scope.project.strip() or not scope.revision.strip() or not scope.question:
        return None
    used, packets = set(), set()
    for trace in originals:
        if ((trace.scope.project, trace.scope.revision) != (scope.project, scope.revision)
                or not trace.scope.question or (trace.scope.question == scope.question) != replay
                or not trace.packet.strip() or trace.packet.strip() != trace.packet):
            return None
        ancestry = lineage(graph, trace.source)
        if not ancestry:
            return None
        used.update(ancestry)
        packets.add(trace.packet)
    for trace in candidates:
        if (trace.scope != scope or trace.direct is not True or not trace.packet.strip()
                or trace.packet.strip() != trace.packet or trace.packet in packets):
            continue
        ancestry = lineage(graph, trace.source)
        if ancestry and ancestry.isdisjoint(used):
            return trace
    return None


@dataclass(frozen=True)
class Receipt:
    trace: Trace
    value: object


def audit(original, receipt, reported):
    """Квитанция первоначального чтения выявляет изменение при передаче.
    Равенство с ней не даёт дополнительного свидетельства."""
    if (receipt is None or receipt.trace != original or not gap.repair.scalar(receipt.value)
            or not gap.repair.scalar(reported)):
        return "missing"
    return "same" if gap.tagged(receipt.value) == gap.tagged(reported) else "changed"


def learn(book, graph, reported, control, repeated, q, winner, verdict):
    """Проверяем три привязки до передачи в опыт. Контроль и повторное
    исполнение не могут подтверждать друг друга через общий источник."""
    if verdict not in ("FIT", "VETO") or control is None or repeated is None:
        return
    original = reported.trace
    witness = challenge(q)
    if (original.scope.question != q.row or control.trace.scope.question != witness.row
            or not gap.repair.scalar(control.value) or not gap.repair.scalar(reported.value)
            or gap.tagged(q.predict(winner)) != gap.tagged(reported.value)
            or (gap.tagged(witness.predict(winner)) == gap.tagged(control.value)) != (verdict == "FIT")):
        return
    if select(control.trace.scope, [original], [control.trace], graph) is None:
        return
    if select(original.scope, [original], [repeated.trace], graph, replay=True) is None:
        return
    if select(control.trace.scope, [repeated.trace], [control.trace], graph) is None:
        return
    book.observe(original.packet, q, reported.value, verdict, repeated.value)
