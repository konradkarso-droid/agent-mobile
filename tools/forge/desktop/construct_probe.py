"""Конструирование входа по различию версий. Только прямые входы
закреплённых примеров F33. Не получаем ответов цели и контроля."""
from collections import Counter
from dataclasses import dataclass
import operator

import code_gap_map as gap


FUNCTION = {"qualifies": "qualifies", "subtotal": "subtotal", "Account.apply": "balance",
            "Bonus.eligible": "bonus", "Shipping.meets": "free_delivery"}
OPERATIONS = {">": operator.gt, ">=": operator.ge, "<": operator.lt, "<=": operator.le,
              "+": operator.add, "-": operator.sub, "*": operator.mul, "+=": operator.add, "-=": operator.sub}


@dataclass(frozen=True)
class Probe:
    site: int
    fn: str
    args: tuple

    @property
    def row(self):
        return self.fn, self.args

    @property
    def kind(self):
        if self.fn in ("balance", "subtotal"):
            return "arithmetic"
        return "equal" if self.args[0] == self.args[1] else "side"

    def predict(self, key):
        return OPERATIONS[key[self.site]](*self.args)


def construct(sites, left, used):
    """Решаем простые условия для каждого спорного места. Для сравнения
    существенны три отношения, для арифметики нужны различные результаты
    сложения, вычитания и умножения. Числа задаёт текущая область входов."""
    if len(left) < 2:
        return None
    scale = max((abs(n) for _, args in used for n in args), default=0) + 7
    best, gain = None, 0
    for i, owner in enumerate(sites):
        if len({k[i] for k in left}) < 2:
            continue
        fn = FUNCTION[owner]
        if fn in ("subtotal", "balance"):
            choices = [(scale, 2)]
        else:
            choices = [(scale + delta, scale) for delta in (0, 1, -1)]
        for args in choices:
            q = Probe(i, fn, args)
            if q.row in used or not gap.portable(*q.row):
                continue
            counts = Counter(gap.tagged(q.predict(k)) for k in left)
            split = len(left)**2 - sum(n*n for n in counts.values())
            if split > gain:
                best, gain = q, split
    return best


def challenge(q, ordinary=False):
    """На другом входе оставляем значимое условие. Обычная контрольная
    точка всегда выше порога, независимо от причины расхождения."""
    a, b = q.args
    if q.kind == "arithmetic":
        args = a + 101, 3
    else:
        delta = 1 if ordinary else (a > b) - (a < b)
        args = (b + 101 + delta, b + 101)
    other = Probe(q.site, q.fn, args)
    if not gap.portable(*other.row):
        raise ValueError("Непереносимый контроль")
    return other


def review_index(questions, history):
    # При равенстве рисков проверяем первый построенный вход.
    return max(range(len(questions)), key=lambda i: history.get(questions[i].kind, 0))


class Lessons:
    """На стенде одна история одного вида источника. Противоречие оставляет
    открытым вопрос о том, чья ошибка. Только независимая перепроверка
    исходного показания может научить менять очередность контроля."""
    def __init__(self):
        self.seen = set()
        self.errors = Counter()
        self.count = Counter()

    def observe(self, origin, q, reported, verdict, repeated):
        if (origin in self.seen or not origin or verdict not in ("FIT", "VETO")
                or not gap.repair.scalar(repeated) or not gap.repair.scalar(reported)):
            return
        different = gap.tagged(reported) != gap.tagged(repeated)
        if different != (verdict == "VETO"):
            return
        self.seen.add(origin)
        self.count[q.kind] += 1
        self.errors[q.kind] += int(different)

    def freeze(self):
        return {k: self.errors[k] / n for k, n in self.count.items()}


class Transfer:
    """Замороженные веса можно временно отстранить. Смена наблюдаемых
    исходов не сообщает, кто ошибся, и не переписывает прошлый урок."""
    def __init__(self, weights):
        self.weights = dict(weights)
        self.paused = False

    def choose(self, questions):
        return review_index(questions, {} if self.paused else self.weights)

    def observe(self, question, verdict):
        risk = self.weights.get(question.kind)
        # Пауза при первом нарушении до сих пор однородной истории.
        if (risk == 1 and verdict == "FIT") or (risk == 0 and verdict == "VETO"):
            self.paused = True
