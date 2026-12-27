"""Опыт D02. У записи в библиотеку есть дополнительные основания для отказа.

Поддерживаются только два зафиксированных шаблона shipping из P06. Правильное
описание программы не доказывает соответствия пожеланиям заказчика.
"""
import operator
import re

from code_gap_fixtures import check_source
from project import describe
from source_check import Scope, Trace, lineage, select
from task_scale import valid_receipt, validate
from task_scale_study import questions


def code_profile(language, revision, files):
    """Проверяем фактические байты. Не принимаем имя версии, ключ замены или
    предполагаемый результат за текст кода. Любое отличие помимо двух знаков
    делает вывод недоступным. Чужой код не исполняется."""
    templates = {
        "python": (("delivery.py", b"self.limit"), ("bonus.py", b"self.limit")),
        "kotlin": (("Delivery.kt", b"this.limit"), ("Bonus.kt", b"limit")),
    }
    if (language not in templates or type(files) is not dict
            or any(type(k) is not str or type(v) is not bytes for k, v in files.items())):
        return None
    if describe("shipping", {k: language for k in sorted(files)}, files)[1] != revision:
        return None
    ops = {b">": operator.gt, b">=": operator.ge, b"<": operator.lt, b"<=": operator.le}
    restored, signs = files.copy(), []
    for path, target in templates[language]:
        pattern = re.compile(b"amount (>=|<=|>|<) " + re.escape(target))
        matches = pattern.findall(files.get(path, b""))
        if len(matches) != 1:
            return None
        restored[path] = pattern.sub(b"amount > " + target, files[path])
        signs.append(matches[0])
    try:
        check_source("shipping", language, restored)
    except ValueError:
        return None
    return tuple(ops[sign](x, 0) for sign in signs for x in (1, 0, -1))


def counterexample(claim, other):
    """Ищем вход, различающий ближайшие альтернативы. Правильного
    ответа и места искажения на входе нет. Ничья снимается по позиции."""
    differences = [tuple(i for i, (a, b) in enumerate(zip(claim, v, strict=True)) if a != b)
                   for v in other if v != claim]
    if not differences:
        return None
    distance = min(map(len, differences))
    return max(range(len(claim)), key=lambda i: sum(i in d for d in differences if len(d) == distance))


def challenge(scopes, claim, forms, language, graph, originals, candidates, read, snapshot,
              *, policy="diverse"):
    """Распределение трёх мест до чтения фактов. Сравнение с близким
    правилом для каждого назначения и разбор кода. Копии, прошлые редакции
    и пересказы не получают голоса. Только дополнительное вето или отсрочка,
    даже при согласии остаются все прежние проверки Суда и Кольца.
    """
    validate(scopes)
    if (scopes[0].project != "shipping" or type(claim) is not tuple or len(claim) != 6
            or any(type(x) is not bool for x in claim) or policy not in ("diverse", "queue")):
        raise ValueError("Нужен профиль учебного магазина")
    revision = scopes[0].revision
    if not originals or any(not isinstance(x, Trace) or x.direct is not True
                            or x.scope.project != "shipping" or x.scope.revision != revision
                            for x in originals):
        return "DEFER", ()
    if policy == "queue":
        selected = [0, 1, 2]
    else:
        selected = []
        for start in (0, 3):
            i = counterexample(claim[start:start+3], forms)
            if i is None:
                return "DEFER", ()
            selected.append(start+i)
    slots = []
    for i in selected:
        probe = Scope("shipping", revision, questions(503)[i])
        trace = select(probe, originals, candidates(probe), graph)
        if trace is None or any(x.packet == trace.packet for _, x in slots):
            return "DEFER", ()
        slots.append((i, trace))

    log, checks = [], []
    for i, trace in slots:
        r = read(trace)
        checks.append(i)
        if not valid_receipt(r, trace.scope, log) or r.trace != trace:
            return "DEFER", tuple(checks)
        if r.value != claim[i]:
            return "PROBE_VETO", tuple(checks)
        log.append(r)
    if policy == "queue":
        # Отдельная контрольная группа. Прежняя схема доверяет графу источников.
        return "PASS", tuple(checks)

    roots = lineage(graph, "source-code")
    if not roots or any(not (a := lineage(graph, x.source)) or not a.isdisjoint(roots)
                        for x in (*originals, *(r.trace for r in log))):
        return "DEFER", tuple(checks)
    actual = code_profile(language, revision, snapshot())
    checks.append("source-code")
    if actual is None:
        return "DEFER", tuple(checks)
    return ("PASS" if actual == claim else "CODE_VETO"), tuple(checks)
