"""Приоритет возврата на стенде P06. Прогноз использует только оплаченные
открытые показания. Дополнительные основания Суд по-прежнему проверяет сам."""
from collections import defaultdict
from fractions import Fraction

from dispute_queue import reserve, restore
from task_review import compatible
from task_scale import valid_receipt, validate


def initial_index(prefixes):
    """Одна очередь, до уточнений. Повтор того же запуска на другой доске
    не даёт нового голоса. Закрытое показание или чужой вход недопустимы."""
    known = {}
    for scopes, log in prefixes:
        validate(scopes)
        for j, r in enumerate(log):
            i = scopes.index(r.trace.scope)
            if (not valid_receipt(r, scopes[i], log[:j]) or r.trace.source != "execution"
                    or r.trace.packet != f"open-{i}"):
                raise ValueError("Нужно исходное открытое показание этой редакции")
            if known.setdefault(scopes[i], r.value) != r.value:
                raise ValueError("Противоречивые показания одного запуска")
    return known


def change_share(model, scopes, first, log, known):
    """Доля оставшихся вариантов полного словаря с другим ответом на
    эту задачу. Равный вес вариантов — допущение, не частота из истории."""
    facts = {i: known[s] for i, s in enumerate(scopes) if s in known}
    for r in log:
        i = scopes.index(r.trace.scope)
        if facts.setdefault(i, r.value) != r.value:
            raise ValueError("Показания расходятся с сохранёнными")
    left = compatible(model, facts.items())
    if not left:
        raise ValueError("Нет совместимых вариантов")
    return Fraction(sum(model.labels[k] != first.answer for k in left), len(left))


def prioritize(pending, jobs, donors, known):
    """Перестановка только между уступившими место делами с одинаковым
    резервом. При равной оценке остаётся порядок входа. Пропуски, отмены
    и устаревшие дела обработает обычный проход очереди."""
    scores, groups = {}, defaultdict(list)
    for key, (binding, rows) in pending.items():
        job = jobs.get(key)
        if key not in donors or job is None or binding != job.binding():
            continue
        first, log = restore(job, rows)
        scores[key] = change_share(job.full, job.scopes, first, log, known)
        groups[reserve(job, log)].append(key)

    order = {}
    for keys in groups.values():
        ranked = sorted(keys, key=scores.get, reverse=True)
        order.update(zip(keys, ranked, strict=True))
    return {k: pending[k] for k in (order.get(k, k) for k in pending)}, scores
