"""P05. Оценка последствий только для учебной развилки из transfer_audit.

Прогноз использует открытые строки до запуска. Отчёт не возвращается доскам.
В библиотеке остаются группы исходов без исходников, входов и ответов.
"""

from collections import Counter
from dataclasses import dataclass

from integer_ops import int32


@dataclass(frozen=True)
class Forecast:
    state: str
    errors: int
    passing: int
    sensitive: tuple
    review: bool

    @property
    def risk(self):
        # Прогнозируем риск именно у ранней пары. При ничьей мы не знаем,
        # какая версия нужна владельцу. Верный выбор пары даст ложную тревогу.
        if self.state == "unknown":
            return None
        return self.state == "both" and self.errors >= 2 and not self.review


def forecast(name, public, review):
    """Только известная форма (a // b) - c и её аналог на Kotlin."""
    unknown = Forecast("unknown", 0, 0, (), review)
    if not 1 <= len(public) <= 64:
        return unknown
    masks = []
    errors = 0
    for target, args, expected in public:
        if target != name or len(args) != 3 or not all(map(int32, (*args, expected))):
            return unknown
        a, b, c = args
        # Вне общей области двух языков округление или переполнение
        # могут дать разные прогнозы. Это отсутствие данных.
        if a < 0 or b <= 0:
            return unknown
        base = a // b
        original, single, pair = base - c, base * c, a * b + c
        if not all(map(int32, (a * b, original, single, pair))):
            return unknown
        errors += original != expected
        masks.append(int(single == expected) | (int(pair == expected) << 1))

    # Квантуем только множество оставшихся версий. Исключение строки
    # влияет лишь на этот расчёт и никогда не ослабляет проверку копии.
    def state(skip=None):
        mask = 3
        for i, row in enumerate(masks):
            if i != skip:
                mask &= row
        return ("neither", "single", "pair", "both")[mask]

    full = state()
    sensitive = tuple(i+1 for i in range(len(masks)) if len(masks) > 1 and state(i) != full)
    return Forecast(full, errors, len(masks) - errors, sensitive, review)


def observe(prediction, first, changed, second, reference):
    """Идём до следующего заказа и проверяем каждое звено с конца.

    Эталон — тот же второй заказ с исходной книгой. Сбой среды прерывает
    замер в transfer_audit.run ещё до вызова этой функции.
    """
    reviewed = any(r.get("reason") == "ambiguous" and r.get("remaining") == 2
                   and len(r.get("trials", ())) == 2 for r in first.get("corrections", ()))
    eligible = (reference["status"] == "verified" and reference.get("lesson_decision") == "supported"
                and second["status"] == "verified" and second.get("lesson_decision") in ("supported", "refuted")
                and (first["status"] in ("control_failed", "verified")
                     or (first["status"] == "needs_example" and reviewed)))
    links = dict(
        early_pair=any(r["reason"] == "lesson" and r["matched"] is True for r in first.get("relays", ())),
        control_rejected=first["status"] == "control_failed",
        lesson_refuted=changed and first.get("lesson_write") == "refuted",
        next_blocked=second.get("lesson_decision") == "refuted",
        extra_trials=second["trials"] > reference["trials"],
    )
    gap = next((key for key in reversed(links) if not links[key]), None)
    actual = gap is None if eligible else None
    risk = prediction.risk
    if actual is None or risk is None:
        score = "unscored"
    elif risk:
        score = "hit" if actual else "false_alarm"
    else:
        score = "miss" if actual else "quiet"
    return dict(state=prediction.state, errors=prediction.errors, passing=prediction.passing,
                sensitive=list(prediction.sensitive), review=prediction.review, risk=risk,
                links=links, reverse_gap=gap if eligible else None, actual=actual, score=score,
                first_status=first["status"], reviewed=reviewed, changed=changed, first_trials=first["trials"],
                next_trials=second["trials"], reference_trials=reference["trials"])


def summarize(rows, comparisons, language):
    """Сравниваем только заранее назначенные пары копий одного задания."""
    library = Counter()
    contrasts = []
    for before, after in comparisons:
        left, right = rows[before], rows[after]
        difference = next((k for k in left["links"] if left["links"][k] != right["links"][k]), None)
        # Не приписываем остановке пользу, если раньше была проверенная
        # выдача. Не переносим выводы из неполной цепочки в библиотеку.
        effect = "unmeasured"
        if (left["score"] != "unscored" and right["score"] != "unscored"
                and not left["review"] and right["review"] and left["state"] == right["state"] == "both"
                and right["first_status"] == "needs_example" and right["reviewed"] and not right["changed"]
                and not right["links"]["next_blocked"] and not right["links"]["extra_trials"]):
            if left["actual"]:
                effect = "contained"
            elif left["first_status"] == "verified":
                effect = "deferred_success"
        if effect != "unmeasured":
            library[left["state"], bool(left["passing"]), difference, effect] += 1
        contrasts.append(dict(before=before, after=after, effect=effect, first_difference=difference,
                              extra_first=right["first_trials"] - left["first_trials"],
                              saved_next=left["next_trials"] - right["next_trials"]))
    return dict(cases=rows, comparisons=contrasts, scores=dict(Counter(r["score"] for r in rows.values())),
                library=[dict(language=language, shape="a//b-c", state=s, passing=p,
                              first_difference=d, action="review", effect=e, count=n)
                         for (s,p,d,e), n in library.items()])
