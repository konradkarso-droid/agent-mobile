"""Любопытство уточняет только спорные для данной задачи признаки.
Суд получает закрытые ответы после остановки поиска. Ни один результат
контроля не меняет дерево, исходную квитанцию или очерёдность вопросов."""
from fractions import Fraction
from itertools import combinations

from construct_probe import Probe, challenge
from source_check import Receipt, Scope, Trace, select
from task_scale import POSITIONS, Result, valid_receipt, validate


def compatible(model, facts):
    return tuple(k for k, row in model.table.items() if all(row[i] == v for i, v in facts))


def answers(model, left):
    return {model.labels[k] for k in left}


def forecast(model, left, predicted):
    """Доля совместимых строк, где один вопрос даёт определённый ответ
    взамен исходного. Это условная доля при равных весах строк словаря.
    Наблюдавшиеся позиции постоянны внутри left и не предлагаются."""
    if len(answers(model, left)) < 2:
        return {}
    scores = {}
    for i in POSITIONS:
        groups = [tuple(k for k in left if model.table[k][i] == bit) for bit in (False, True)]
        if not all(groups):
            continue
        changed = 0
        for group in groups:
            possible = answers(model, group)
            if len(possible) == 1 and predicted not in possible:
                changed += len(group)
        scores[i] = Fraction(changed, len(left))
    return scores


def next_question(model, left, predicted, remaining):
    """Дерево бережёт путь до полного ответа. Только на последней пробе
    можно отдать инициативу вопросу с большей долей исправлений."""
    if remaining <= 0 or len(answers(model, left)) < 2:
        return None
    default = model.questions[left][0]
    if remaining != 1:
        return default
    scores = forecast(model, left, predicted)
    return max(scores, key=lambda i: (scores[i], i == default))


def replay(small, scopes, first, budget=6):
    """Проверяем путь, область и квитанции до нового чтения. Недостающее
    показание нельзя незаметно оплатить второй раз при смене словаря."""
    known = {r.trace.scope: r for r in first.receipts}
    if first.status != "READY" or small.run(scopes, known.get, budget=budget) != first:
        raise ValueError("Исходный вывод не воспроизводится")
    return first


def investigate(send, small, wide, scopes, read, *, policy="task", budget=6, extra=6, priority=None,
                previous=None, continuation=()):
    """Проверяем, сохранился ли ответ при снятии ограничения словаря.
    В TOTE передаём оставшийся бюджет, прогнозы и номера целей. Полученные
    ранее биты общие для оставшихся строк и второй раз не оплачиваются."""
    if (small.task != wide.task or small.domain & wide.domain != small.domain
            or policy not in ("task", "coverage", "change") or type(extra) is not int or extra < 0
            or type(budget) is not int or budget not in range(7)
            or (continuation and previous is None)):
        raise ValueError("Разные задачи, несовместимые словари или неверный лимит")
    first = (small.run(scopes, read, budget=budget) if previous is None
             else replay(small, scopes, previous, budget))
    if first.status != "READY":
        return first, first
    log = list(first.receipts)
    for r in continuation:
        if (len(log) >= budget or not isinstance(r, Receipt) or not isinstance(r.trace, Trace)
                or r.trace.scope not in scopes
                or not valid_receipt(r, r.trace.scope, log)
                or any(old.trace.scope == r.trace.scope for old in log)):
            raise ValueError("Нарушена история уточнений")
        log.append(r)
    known = tuple(scopes.index(r.trace.scope) for r in log)
    pool = compatible(wide, [(i, r.value) for i, r in zip(known, log)])
    if continuation and not pool:
        raise ValueError("История не укладывается в словарь")
    possible = answers(wide, pool)
    if continuation and len(possible) == 1:
        return first, Result("READY", possible.pop(), tuple(log))
    if possible == {first.answer}:
        return first, first
    # При конкуренции за место можно сейчас рассмотреть лишь знакомый
    # риск. Незнакомое сомнение остаётся открытым, не становится успехом.
    if priority is not None and not priority(tuple(log)):
        return first, Result("DEFERRED", None, tuple(log))
    remaining = min(extra, budget - len(log))
    if not remaining:
        return first, Result("LIMIT", None, tuple(log))
    if not known or not 2 <= len(pool) <= 32:
        raise ValueError("Требуется различимая развилка стенда")

    order = known + tuple(i for i in POSITIONS if i not in known)
    codes = {}

    def column(seq):
        return ",".join(str(int(x)) for x in seq)

    labels = column(codes.setdefault(wide.labels[k], len(codes)) for k in pool)
    chooser = "coverage" if policy == "coverage" else "task"
    fields = send("refine", len(known), remaining, chooser, labels,
                  *(column(wide.table[k][i] for i in order) for k in pool))
    left, asked, invalid = pool, [], False
    while fields[0] != "done":
        command, data = fields
        if invalid or len(asked) >= remaining:
            raise ValueError("Запрос после остановки")
        if command == "offer":
            if chooser != "task" or tuple(pool[int(j)] for j in data.split(",")) != left:
                raise ValueError("Разошлись прогнозы Любопытства")
            if len(answers(wide, left)) < 2:
                raise ValueError("Уже есть общий ответ")
            proposed = (next_question(wide, left, first.answer, remaining - len(asked))
                        if policy == "change" else wide.questions[left][0])
            fields = send(order.index(proposed))
            continue
        i = order[int(data)]
        if command != "read" or i in known or i in asked or len(answers(wide, left)) < 2:
            raise ValueError("Лишний вопрос")
        asked.append(i)
        receipt = read(scopes[i])
        if not valid_receipt(receipt, scopes[i], log):
            invalid = receipt is not None
            fields = send("-")
            continue
        log.append(receipt)
        left = tuple(k for k in left if wide.table[k][i] == receipt.value)
        fields = send(int(receipt.value))

    _, status, indices, used = fields
    if tuple(pool[int(j)] for j in indices.split(",") if j) != left or int(used) != len(asked):
        raise ValueError("Журнал TOTE расходится с измерениями")
    answer = None
    if status in ("ANSWER", "UNIQUE"):
        possible = answers(wide, left)
        if len(possible) != 1:
            raise ValueError("Ещё нет общего ответа")
        status, answer = "READY", possible.pop()
    elif status == "NO_ANSWER":
        status = "INVALID" if invalid else "MISSING"
    return first, Result(status, answer, tuple(log))


def support(model, scopes, result):
    """Минимальное подмножество реально прочитанных позиций, достаточное
    для вывода в данном словаре. При ничьей сохраняем порядок поиска."""
    validate(scopes)
    if result.status != "READY":
        return ()
    facts = {}
    for j, r in enumerate(result.receipts):
        if r.trace.scope not in scopes or not valid_receipt(r, r.trace.scope, result.receipts[:j]):
            return ()
        i = scopes.index(r.trace.scope)
        if i in facts:
            return ()
        facts[i] = r.value
    if answers(model, compatible(model, facts.items())) != {result.answer}:
        return ()
    for n in range(1, len(facts) + 1):
        for subset in combinations(facts, n):
            left = compatible(model, [(i, facts[i]) for i in subset])
            if answers(model, left) == {result.answer}:
                return subset
    return ()


def witness(scope):
    fn, args = scope.question
    return Scope(scope.project, scope.revision, challenge(Probe(0, fn, args)).row)


def bits(values):
    return "".join(str(int(value)) for value in values)


def review(send, model, scopes, result, graph, candidates, read, *, mode="support"):
    """Суд по наблюдаемым признакам каждой функции. Для одной функции
    не более восьми разных проекций. Ответ на задачу проверен совместно
    по обеим функциям до обращения к независимому измерителю."""
    needed = support(model, scopes, result)
    if not needed:
        return "UNKNOWN", 0
    known = {scopes.index(r.trace.scope): r.value for r in result.receipts}
    checks = {"support": needed, "first": needed[:1], "all": tuple(known)}[mode]
    originals = [r.trace for r in result.receipts]
    reads = 0
    for i in checks:
        group = [j for j in checks if j // 3 == i // 3]
        observed = bits(known[j] for j in group)
        variants = sorted({bits(row[j] for j in group) + bits([row[i]]) for row in model.table.values()})
        if len(variants) < 2:
            return "UNKNOWN", reads
        state, chosen = send("court", observed, *variants)
        if state != "selected" or variants[int(chosen)][:-1] != observed:
            raise ValueError("Доска А не воспроизвела измерения")
        scope = witness(scopes[i])
        route = select(scope, originals, candidates(scope), graph)
        reply = "-"
        if route is not None:
            reads += 1
            r = read(route)
            if valid_receipt(r, scope, result.receipts) and r.trace == route:
                reply = int(r.value)
        state, verdict = send(reply)
        expected = "NO_CONTROL" if reply == "-" else "FIT" if reply == known[i] else "VETO"
        if state != "stop" or verdict != expected:
            raise ValueError("Нарушена независимая проверка")
        if verdict != "FIT":
            return verdict, reads
    return "FIT", reads
