"""Открытые показания одного прохода P06. Границу снимка задаёт стенд
до уточнений и до контроля. Квитанции не переносятся между опытами."""
from types import MappingProxyType

from source_check import Receipt, Trace
from task_review import answers, compatible
from task_scale import valid_receipt, validate


class OpenReadings:
    def __init__(self, prefixes):
        known = {}
        for scopes, log in prefixes:
            validate(scopes)
            for j, r in enumerate(log):
                if not isinstance(r, Receipt) or not isinstance(r.trace, Trace):
                    raise ValueError("Нет открытой квитанции")
                i = scopes.index(r.trace.scope)
                if (not valid_receipt(r, scopes[i], log[:j]) or r.trace.source != "execution"
                        or r.trace.packet != f"open-{i}"):
                    raise ValueError("Нужно исходное открытое показание этой редакции")
                if known.setdefault(scopes[i], r) != r:
                    raise ValueError("Противоречивые показания одного запуска")
        self.receipts = MappingProxyType(known)

    def values(self):
        return {s: r.value for s, r in self.receipts.items()}

    def extend(self, model, scopes, log):
        """Берём ровно те вопросы, которые задал бы цикл для этой задачи.
        При первом пробеле управление возвращается TOTE. Сохраняем исходную
        трассу, чтобы повторное чтение нельзя было принять за второй голос."""
        facts = []
        for r in log:
            scope = r.trace.scope
            if self.receipts.get(scope, r) != r:
                raise ValueError("Показания расходятся с сохранёнными")
            facts.append((scopes.index(scope), r.value))
        left = compatible(model, facts)
        while len(answers(model, left)) > 1:
            i = model.questions[left][0]
            r = self.receipts.get(scopes[i])
            if r is None:
                break
            if not valid_receipt(r, scopes[i], log):
                raise ValueError("Повтор пакета или неверная привязка показания")
            log += (r,)
            left = tuple(k for k in left if model.table[k][i] == r.value)
        if not left:
            raise ValueError("Нет совместимых вариантов")
        return log
