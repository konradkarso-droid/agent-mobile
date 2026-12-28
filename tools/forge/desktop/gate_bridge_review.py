"""Сверка с поручением на каждом переходе. Один текст — одно основание.
Только два правила учебного магазина. Код на проверке не исполняется.
"""
from dataclasses import dataclass
import json
import re

from gate_brief import NAMES, Order, TRIPLES, function, point
from gate_cascade import Fact, decide
from project import inspect_language


LINKS = ("бонус только при бесплатной доставке", "bonus only with free delivery")


def request(text, limit):
    """Связь действует только по прямому указанию в отдельном предложении.
    Каскад сверху и перебор снизу должны дать один и тот же вывод. Ни план,
    ни результаты запуска не могут подставить недостающее равенство."""
    if len(text) > 1024:
        raise ValueError("Слишком длинное условие")
    body, sep, rule = text.strip().removesuffix(".").rpartition(".")
    if not sep or rule.strip().casefold() not in LINKS:
        return Order(limit, text)
    base = Order(limit, body)
    if base.state in ("CONFLICT", "OUTSIDE"):
        return base
    if len({c.role for c in base.conditions}) < 2:
        raise ValueError("Нужны оба правила")
    extra = []
    for i, delta in enumerate((1, 0, -1)):
        facts = tuple(Fact(c.origin, c.role, c.values[i]) for c in base.conditions
                      if c.values[i] is not None)
        decision = decide(((1, 0),), facts)
        if decision.status == "DISAGREE":
            raise ValueError("Расхождение в проверке связей")
        if decision.status == "CONFLICT":
            return None
        for role, value in enumerate(decision.values[:2]):
            if value is not None and not any(f.role == role for f in facts):
                reason = " + ".join((*decision.roots[role], rule.strip()))
                extra.append(point(role, limit+delta, limit, value, reason))
    if extra:
        base.conditions += tuple(extra)
        base._plan()
    return base


def spectra(language, drafts):
    """Спектрометр проекта, Kotlin PSI или Python AST. Для серии можно
    выполнить один разбор пакета. Ключ — точный текст в пределах языка."""
    files = {str(i): text.encode() for i, text in enumerate(dict.fromkeys(drafts))}
    readings = inspect_language(language, files, trace="--repair")
    result = {}
    for key, raw in files.items():
        data = readings[key]
        if data["status"] != "parsed":
            continue
        functions = data["functions"]
        if tuple(fn["name"] for fn in functions) != NAMES:
            continue
        if not all(len(fn["sites"]) == 1 and fn["sites"][0]["kind"] == "edit" for fn in functions):
            continue
        result[raw.decode()] = tuple(fn["sites"][0]["op"] for fn in functions)
    return result


@dataclass(frozen=True)
class Difference:
    scale: str
    role: str
    amount: int
    required: bool
    found: bool


def difference(want, got, limit):
    """При первом отличии на любом масштабе ищем конкретный контрпример.
    Совпадение общего числа срабатываний никогда не завершает проверку."""
    if sum(want) != sum(got):
        scale = "total"
    elif sum(want[:3]) != sum(got[:3]):
        scale = "function"
    elif want != got:
        scale = "input"
    else:
        return None
    i = next(i for i, v in enumerate(want) if v != got[i])
    return Difference(scale, NAMES[i//3], limit+(1, 0, -1)[i%3], want[i], got[i])


def stations(language):
    if language not in ("python", "kotlin"):
        raise ValueError("Нет проверяющего для этого языка")
    return "request", "plan", "draft-" + language, "observation", "answer"


@dataclass(frozen=True)
class Review:
    status: str
    first: str | None = None
    reasons: tuple = ()
    final: str | None = None
    profile: tuple | None = None
    witness: Difference | None = None

    def guard(self, claim):
        """Согласие с просьбой не заменяет проверку фактического поведения."""
        if self.status == "VETO":
            return "VETO"
        if (self.status == "MATCH" and type(claim) is tuple and claim == self.profile
                and all(type(bit) is bool for bit in claim)):
            return "PASS"
        return "DEFER"


def _profile(stage, text, limit, language, lookup):
    if stage == "plan":
        order = Order(limit, text)
        if order.state != "DRAFT":
            return None
        return tuple(v for part in order.parts for v in part.candidates[0])
    if stage == "draft-" + language:
        # Только точные фрагменты местного генератора. Совпадение фразы
        # внутри комментария или другой функции ничего не подтверждает.
        # Для разбора старой цепочки без инструментов оставляем вариант
        # с чтением двух знаков. В advance обязателен разбор спектрометра.
        if len(text) > 1024:
            return None
        signs = (lookup(language, text) if lookup is not None else
                 re.findall(r"amount (>=|<=|>|<) limit", text))
        values = {s: row for row, s in TRIPLES.items()}
        if not signs or len(signs) != 2 or any(s not in values for s in signs):
            return None
        canonical = "\n".join(function(n, s, limit, language) for n, s in zip(NAMES, signs))
        if text != canonical:
            return None
        return values[signs[0]] + values[signs[1]]
    values = json.loads(text)
    if type(values) is list and len(values) == 6 and all(type(bit) is bool for bit in values):
        return tuple(values)
    return None


def review(trail, limit, language, *, lookup=None):
    """Только подтверждённые этапы одной редакции из Bridge.history().
    Сначала отмечаем первое видимое расхождение, затем независимо оцениваем
    последний ответ. Даже исправленный в конце переход остаётся видимым."""
    if trail.stops != stations(language):
        return Review("UNSUPPORTED")
    try:
        order = request(trail.source.text, limit)
    except ValueError:
        return Review("UNSUPPORTED", "request")
    if order is None:
        return Review("CONFLICT", "request")
    if order.state in ("CONFLICT", "OUTSIDE"):
        return Review(order.state, "request")
    want = tuple(v for part in order.parts for v in part.candidates[0]) if order.state == "DRAFT" else None
    first = None
    final = profile = None
    for packet in trail.received[1:]:
        stage = packet.route.receiver
        try:
            row = _profile(stage, packet.text, limit, language, lookup)
        except (ValueError, RecursionError):
            row = None
        status, reasons = order.compare(row) if row is not None else ("UNSUPPORTED", ())
        if status != "MATCH" and first is None:
            detail = difference(want, row, limit) if want and row else None
            first = (status, stage, reasons, detail)
        if stage == "answer":
            final, profile = status, row
    if first:
        # Финал может быть уже исправлен или две ошибки погасили друг
        # друга. В обоих случаях просим пересверить сомнительный участок.
        if final == "MATCH":
            return Review("RECHECK", first[1], first[2], final, profile, first[3])
        return Review(*first[:3], final=final, profile=profile, witness=first[3])
    if order.state == "ASK":
        return Review("ASK", "request")
    return Review("MATCH" if trail.complete else "WAIT", final=final, profile=profile)


def read_signs(language, text):
    return spectra(language, [text]).get(text)


def advance(bridge, limit, language, build, *, lookup=read_signs):
    """Стенд. Получаем следующий фрагмент только после сверки префикса.
    build возвращает текст, без внешнего действия. Уже сохранённый пакет
    подтверждаем без повторного вызова поставщика. Даже при перезапуске
    не доверяем одному факту наличия квитанции."""
    if not callable(lookup):
        raise ValueError("Нужна сверка спектрометра")
    cache = {}

    def read(lang, text):
        if text not in cache:
            cache[text] = lookup(lang, text)
        return cache[text]

    start = bridge.history().source
    while True:
        trail = bridge.history()
        if trail.source != start:
            return Review("STALE")
        check = review(trail, limit, language, lookup=read)
        if check.status != "WAIT":
            return check
        packet = trail.pending
        if packet is None:
            next_stage = trail.stops[len(trail.received)]
            packet = bridge.prepare(trail.received[-1], build(next_stage, trail))
        if bridge.accept(packet) == "REJECT":
            return Review("STALE")
