"""Два чтения одного журнала уроков. Эталон описывает поведение доставки.
Опровержение относится только к задаче и пути в исходном дереве.
Сигналы не являются независимыми голосами и не снимают проверку Суда."""
from dataclasses import dataclass
from itertools import product

from project_lessons import Book, digest, scope
from source_check import lineage, select
from task_review import review, support, witness
from task_scale import Scale, dictionary, valid_receipt


def shortcut(code):
    return digest("path", code.task, code.domain, code.size, code.bits)


@dataclass(frozen=True)
class Boards:
    forms: frozenset
    warnings: frozenset

    def warned(self, base, scopes, receipts):
        # Вторая доска может восстановить старую развилку только по уже
        # известным показаниям. Не открывает дополнительных входов.
        by_scope = {r.trace.scope: r for r in receipts}
        old = base.run(scopes, by_scope.get)
        return old.status == "READY" and shortcut(old.code) in self.warnings


class Ring:
    """Отдельный раздел P06. Эталон и возможное опровержение одного дела
    публикуются одной записью. Повторное наблюдение не прибавляет голос."""
    def __init__(self, stand, language, seed, bonus):
        if language not in ("python", "kotlin"):
            raise ValueError("Неизвестный язык")
        self.seed = frozenset(seed)
        self.bonus = frozenset(bonus)
        self.domain = Scale(dictionary(self.seed, self.bonus), "profile").domain
        group = scope("p06-shipping-v1", language)
        self.book = Book(stand, digest(group, self.domain))
        self.forms = {digest("delivery", row): row for row in product((False, True), repeat=3)}
        self.forms[digest("delivery", None)] = None

    def snapshot(self):
        forms, warnings = set(), set()
        for _, _, path, shape, passed in self.book.access():
            if shape not in self.forms:
                raise ValueError("Неизвестный эталон")
            if self.forms[shape] is not None:
                forms.add(self.forms[shape])
            if not passed:
                warnings.add(path)
        return Boards(frozenset(forms), frozenset(warnings))

    def close(self, send, base, wide, scopes, result, graph, candidates, control, repeat):
        """Сначала Суд, затем новое исполнение по отдельному пути. На
        входе только наблюдения. Ключ версии и оценка стенда сюда не входят."""
        if (base.domain != self.domain or base.task != wide.task
                or set(wide.table.values()) != set(dictionary(None, self.bonus))
                or any(s.project != "shipping" for s in scopes)):
            raise ValueError("Другая область опыта")
        needed = support(wide, scopes, result)
        if not needed:
            return "unresolved"
        facts = {r.trace.scope: r for r in result.receipts}
        previous = base.run(scopes, facts.get)
        refuted = previous.status == "READY" and previous.answer != result.answer
        # Сокращённый код может скрывать непрочитанную сторону порога.
        # Заполнять её из собственного прогноза при обучении нельзя.
        shape = None
        if all(i in needed for i in range(3)):
            shape = tuple(facts[s].value for s in scopes[:3])
        if shape in self.seed:
            shape = None
        if shape is None and not refuted:
            return "unchanged"

        controls = {}

        def check(route):
            r = control(route)
            controls[route.scope] = r
            return r

        verdict, _ = review(send, wide, scopes, result, graph, candidates, check)
        if verdict != "FIT":
            return verdict
        # Для отрицательного урока перепроверяем и исходный путь, иначе
        # сбой в отброшенном показании мог бы выглядеть ошибкой обобщения.
        proof = []
        for original in result.receipts:
            address = original.trace.scope
            check_scope = witness(address)
            if check_scope not in controls:
                route = select(check_scope, [r.trace for r in result.receipts], candidates(check_scope), graph)
                if route is None:
                    return "NO_CONTROL"
                r = check(route)
                if not valid_receipt(r, check_scope, result.receipts) or r.trace != route:
                    return "NO_CONTROL"
            checked = controls[check_scope]
            again = repeat(address)
            if (not valid_receipt(again, address, result.receipts)
                    or checked.value != original.value or again.value != original.value
                    or select(address, [original.trace], [again.trace], graph, replay=True) is None
                    or select(check_scope, [again.trace], [checked.trace], graph) is None):
                return "unconfirmed"
            proof.append((original, checked, again))
        # Другая позиция той же серии тоже может скрывать общего предка.
        groups = [set() for _ in range(3)]
        packets = set()
        for triple in proof:
            for index, receipt in enumerate(triple):
                ancestry = lineage(graph, receipt.trace.source)
                if not ancestry or receipt.trace.packet in packets:
                    return "unconfirmed"
                groups[index].update(ancestry)
                packets.add(receipt.trace.packet)
        if sum(map(len, groups)) != len(set.union(*groups)):
            return "unconfirmed"
        path = shortcut(previous.code) if previous.code else digest("profile", base.task, self.domain)
        current = self.snapshot()
        if (shape is None or shape in current.forms) and (not refuted or path in current.warnings):
            return "unchanged"
        evidence = digest([[vars(r.trace.scope), r.trace.source, r.trace.packet, r.value]
                           for triple in proof for r in triple], sorted(graph.items()))
        row = [digest(scopes[0].revision, path, shape, refuted), evidence,
               path, digest("delivery", shape), not refuted]
        return self.book.access(add=row, guard=lambda: None)
