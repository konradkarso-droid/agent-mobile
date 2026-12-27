"""Вложенные буферы D02. У двух правил разные накопители. Каждый
возвращает только проверенные позиции со всеми первичными квитанциями.
Сводка сама по себе третьим источником стать не может. Историю источников
и текущее назначение ведущего задаёт проверяющий, соединения с сетью нет.
"""
from dataclasses import dataclass, replace

from gate_buffer import Buffer
from source_check import Receipt, Trace, lineage, select
from task_review import witness
from task_scale import Result, identifier, valid_receipt


@dataclass(frozen=True)
class Proof:
    original: Receipt
    control: Receipt
    repeat: Receipt

    def rows(self):
        return self.original, self.control, self.repeat


def distinct(proofs, graph):
    """Проверка между всеми тремя путями, включая соседние ветви.
    Одним исполнителем можно проверить несколько разных входов на одном пути.
    """
    origins = [set(), set(), set()]
    packets = set()
    for proof in proofs:
        for index, row in enumerate(proof.rows()):
            roots = lineage(graph, row.trace.source)
            if not roots or row.trace.packet in packets:
                return False
            origins[index].update(roots)
            packets.add(row.trace.packet)
    return sum(map(len, origins)) == len(set.union(*origins))


class Branch:
    """Закрытие своей тройки не требует готовности соседней функции."""
    def __init__(self, scopes):
        self.scopes = scopes
        self.slots = {}
        self.replaced = {}
        self.stop = None

    def put(self, scope, proof, graph):
        if self.stop:
            return self.stop
        if scope not in self.scopes or not isinstance(proof, Proof):
            return "INVALID"
        for row, expected in zip(proof.rows(), (scope, witness(scope), scope), strict=True):
            if not valid_receipt(row, expected, ()):
                return "INVALID"
        if self.slots.get(scope) == proof or self.replaced.get(scope) == proof:
            return "REPEAT"
        if scope in self.slots:
            self.stop = "CONFLICT"
        elif not distinct((*self.slots.values(), proof), graph):
            return "NO_CONTROL"
        elif proof.original.value != proof.control.value or proof.original.value != proof.repeat.value:
            self.stop = "VETO"
        else:
            self.slots[scope] = proof
            return "STORED"
        return self.stop

    def export(self, *, whole):
        if self.stop or (whole and len(self.slots) != len(self.scopes)):
            return ()
        return tuple(self.slots[s] for s in self.scopes if s in self.slots)


class Nested:
    """Верхний уровень собирает основание вывода заново по первичным данным.
    READY означает возможность задать вопрос Суду. Выдачи программы здесь нет.
    """
    def __init__(self, route, scopes, graph):
        validated = Buffer(route, scopes)
        self.route, self.scopes = validated.route, validated.scopes
        self.graph = dict(graph)
        self.children = (Branch(self.scopes[:3]), Branch(self.scopes[3:]))
        self.cancelled = False
        self._tried = False

    def receive(self, route, scope, proof):
        if self.cancelled:
            return "CANCELLED"
        if route != self.route:
            return "FOREIGN"
        if scope not in self.scopes:
            return "OUT_OF_SCOPE"
        return self.children[self.scopes.index(scope) // 3].put(scope, proof, self.graph)

    def cancel(self):
        self.cancelled = True
        for branch in self.children:
            branch.slots.clear()
            branch.replaced.clear()
            branch.stop = "CANCELLED"

    def snapshot(self, *, whole=False):
        result = Buffer(self.route, self.scopes)
        proofs = tuple(p for branch in self.children for p in branch.export(whole=whole))
        stopped = next((branch.stop for branch in self.children if branch.stop), None)
        if stopped:
            return Result(stopped, None, ())
        if not distinct(proofs, self.graph):
            return Result("NO_CONTROL", None, ())
        for proof in proofs:
            if result.receive(self.route, proof.original) != "STORED":
                raise ValueError("Нарушена привязка показания")
        return result

    def plan(self, model, *, whole=False):
        view = self.snapshot(whole=whole)
        return (view, None) if isinstance(view, Result) else view.plan(model)

    def recheck_one(self, candidates, read):
        """Одна попытка на экземпляр при зависимости между ветвями. Путь
        выбирается только по происхождению, до открытия значения. Вето
        запрещает искать другой, более удобный ответ. Прежняя квитанция
        нужна для узнавания повторов. Возврат не разрешает исполнение."""
        state = self.snapshot()
        if not isinstance(state, Result):
            return "NOT_NEEDED"
        if state.status != "NO_CONTROL" or self._tried:
            return state.status
        self._tried = True
        proofs = tuple(p for branch in self.children for p in branch.export(whole=False))
        originals = [r.trace for p in proofs for r in (p.original, p.repeat)]
        packets = {r.trace.packet for p in proofs for r in p.rows()}
        for i, proof in enumerate(proofs):
            scope = proof.control.trace.scope
            for trace in candidates(scope):
                if self.cancelled:
                    return "CANCELLED"
                if (not isinstance(trace, Trace) or not identifier(trace.packet) or trace.packet in packets
                        or select(scope, originals, [trace], self.graph) is None):
                    continue
                # Текущее значение не участвует в выборе. Заменяем только
                # адрес в пробной схеме и проверяем связи между всеми путями.
                trial = replace(proof, control=replace(proof.control, trace=trace))
                if not distinct((*proofs[:i], trial, *proofs[i+1:]), self.graph):
                    continue
                check = read(trace)
                if self.cancelled:
                    return "CANCELLED"
                if not valid_receipt(check, scope, ()) or check.trace != trace:
                    return "NO_CONTROL"
                slot = proof.original.trace.scope
                branch = self.children[self.scopes.index(slot) // 3]
                if branch.stop:
                    return branch.stop
                if check.value != proof.original.value:
                    branch.stop = "VETO"
                    return branch.stop
                branch.replaced[slot] = proof
                branch.slots[slot] = replace(proof, control=check)
                return "RECHECKED"
        return "NO_CONTROL"
