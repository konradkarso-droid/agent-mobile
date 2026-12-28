"""Один пробный переход после первого расхождения в учебном магазине.

Поставщик возвращает только текст. Он не выполняет действие, не выдаёт ответ
и не пишет в Кольцо. Исходная цепочка остаётся остановленной. Сходство
с ожидаемым результатом не исправляет ранее принятый неверный артефакт.
"""
from dataclasses import dataclass

from gate_bridge_review import _profile, read_signs, request, review
from gate_brief import NAMES
from gate_finish import Forecast


@dataclass(frozen=True)
class Trial:
    status: str
    stage: str | None = None
    called: bool = False

    def guard(self, claim):
        # Даже проверенный здесь черновик требует новой согласованной ветки.
        return "DEFER"


def forecast(stage, history, replacement):
    """Цена повтора в единицах одного пробного перехода. Оцениваем
    только повторное получение черновика. Остальные проверки сохраняются.
    В истории лежат пары (этап, подтверждено повторным исполнением).
    Нет данных или равны цены — сразу возврат. Прогноз не снимает вето."""
    if type(replacement) is not int or replacement < 0:
        raise ValueError("Нужна неотрицательная цена повтора")
    if stage != "plan":
        return False, None
    samples = [ok for kind, ok in history if kind == stage]
    if not samples or any(type(x) is not bool for x in samples):
        return False, None
    estimate = Forecast(sum(samples), len(samples))
    return estimate.wins * replacement > estimate.cases, estimate


def classify(trail, check, text, limit, language, lookup):
    """Проверяем все шесть значений, даже если исходный контрпример исчез.
    Лишь новый код может исправить план. Новое показание поверх ошибочного
    кода и красивый ответ поверх неверного показания ничего не чинят."""
    if type(text) is not str or len(text) > 1024 or not text.strip():
        return "UNVERIFIED"
    stage = trail.stops[len(trail.received)]
    try:
        row = _profile(stage, text, limit, language, lookup)
    except (ValueError, RecursionError):
        return "UNVERIFIED"
    if row is None:
        return "UNVERIFIED"
    order = request(trail.source.text, limit)
    if order.compare(row)[0] == "MATCH":
        return "CANDIDATE" if check.first == "plan" else "MASKED"
    problem = check.witness
    i = 3*NAMES.index(problem.role) + (1, 0, -1).index(problem.amount-limit)
    return "SHIFTED" if row[i] == problem.required else "PERSISTS"


def probe(bridge, trail, limit, language, supply, *, lookup=read_signs):
    """Один резерв на исходную редакцию, включая перезапуски и возвраты.
    Резерв фиксируется перед вызовом. При потере процесса между вызовом и
    сохранением результата не угадываем, успел ли поставщик выполнить ход.
    После этого остаётся штатный возврат. Стенд с доверенным поставщиком.
    """
    if trail != bridge.history():
        return Trial("STALE")
    if trail.complete or trail.pending is not None or not callable(lookup):
        return Trial("BLOCKED")
    check = review(trail, limit, language, lookup=lookup)
    stage = trail.received[-1].route.receiver
    if check.status != "VETO" or not check.witness or check.first != stage:
        return Trial("BLOCKED")
    next_stage = trail.stops[len(trail.received)]
    reserved = bridge.reserve_trial(trail)
    if reserved != "RESERVED":
        return Trial(reserved, stage)
    try:
        text = supply(next_stage, trail)
        status = classify(trail, check, text, limit, language, lookup)
    except (OSError, ValueError):
        text, status = None, "UNVERIFIED"
    body = text if type(text) is str and len(text) <= 1024 else None
    if not bridge.record_trial(trail, status, body):
        return Trial("STALE", stage, True)
    return Trial(status, stage, True)
