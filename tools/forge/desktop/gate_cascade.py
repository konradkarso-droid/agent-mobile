"""Три пороговых правила магазина на одной сумме. Выше порога все три
льготы действуют, ниже не действует ни одна. Неизвестно только равенство.
Стрелка (a, b) задаёт «a возможно только при b» для этого же заказа.
Вывод существует, пока есть его основание. Сама стрелка не даёт ответа.
"""
from dataclasses import dataclass
from itertools import combinations, product

from gate_brief import NAMES, function

ROLES = (*NAMES, "coupon")
INDEX = tuple(range(len(ROLES)))
WORLDS = tuple(product((False, True), repeat=3))
CHAIN = ((1, 0), (2, 1))
TOGETHER = CHAIN + ((0, 1), (1, 2))


@dataclass(frozen=True)
class Fact:
    source: str
    role: int
    answer: bool

    def __post_init__(self):
        if (type(self.source) is not str or not self.source.strip() or self.source != self.source.strip()
                or type(self.role) is not int or self.role not in INDEX or type(self.answer) is not bool):
            raise ValueError("Нужны источник, правило и явный ответ")


def propagate(links, facts):
    """Первая доска видит прямые ответы и пересылает основания по связям.
    Копия с теми же основаниями не создаёт ни нового голоса, ни нового хода."""
    seen = {i: {} for i in INDEX}
    pending = [(f.role, f.answer, f.source) for f in facts]
    while pending:
        role, value, root = pending.pop()
        roots = seen[role].setdefault(value, set())
        if root in roots:
            continue
        roots.add(root)
        for child, parent in links:
            if value and role == child:
                pending.append((parent, True, root))
            if not value and role == parent:
                pending.append((child, False, root))
    return seen


def candidates(links, facts):
    """Вторая доска перебирает контрпримеры с нуля, без вывода первой."""
    return tuple(row for row in WORLDS
                 if all(row[f.role] == f.answer for f in facts)
                 and all(row[child] <= row[parent] for child, parent in links))


def forced(rows):
    if not rows:
        raise ValueError("Противоречие нельзя считать решением")
    return tuple(col[0] if len(set(col)) == 1 else None for col in zip(*rows, strict=True))


def choose(rows, *, remaining=None):
    """Обычно делим пополам. На последней попытке предпочитаем вопрос,
    после которого хотя бы один ответ завершит выбор. Веса строк равны."""
    if remaining is not None and (type(remaining) is not int or remaining < 0):
        raise ValueError("Неверный бюджет вопросов")
    if remaining == 0 or len(rows) < 2:
        return None

    def worst(i):
        yes = sum(row[i] for row in rows)
        sizes = yes, len(rows) - yes
        return -sizes.count(1) if remaining == 1 else 0, max(sizes), i

    return min(INDEX, key=worst)


def conflict(links, facts):
    """Один минимальный по размеру набор несовместимых прямых ответов."""
    for size in (1, 2):
        for subset in combinations(facts, size):
            if not candidates(links, subset):
                return subset
    raise ValueError("Для чистых импликаций достаточно пары ответов")


@dataclass(frozen=True)
class Decision:
    status: str
    values: tuple
    roots: tuple
    question: int | None
    remaining: tuple
    dispute: tuple = ()

    def draft(self, language):
        if self.status != "DRAFT":
            return None
        return "\n".join(function(name, ">=" if value else ">", 100, language)
                         for name, value in zip(ROLES, self.values, strict=True))


def reconcile(seen, rows, links, facts, *, remaining=None):
    """Сравниваем только после завершения обоих независимых расчётов."""
    empty = (None,) * 3
    if not rows:
        return Decision("CONFLICT", empty, (), None, (), conflict(links, facts))
    values = forced(rows)
    for i, value in enumerate(values):
        if set(seen[i]) != (set() if value is None else {value}):
            return Decision("DISAGREE", empty, (), None, ())
    roots = tuple(tuple(sorted(seen[i].get(value, ()))) for i, value in enumerate(values))
    question = choose(rows, remaining=remaining)
    status = "DRAFT" if len(rows) == 1 else "DEFERRED" if question is None else "ASK"
    return Decision(status, values, roots, question, rows)


def decide(links, facts, *, remaining=None):
    """Один неизменный снимок одного заказа. После отзыва пересчитать только
    из оставшихся первичных фактов. Других авторов и редакции разделяет вызывающий."""
    links, facts = tuple(links), tuple(facts)
    for a, b in links:
        if type(a) is not int or type(b) is not int or a not in INDEX or b not in INDEX or a == b:
            raise ValueError("Недопустимая связь")
    if any(not isinstance(f, Fact) for f in facts):
        raise ValueError("Нужны прямые ответы")
    first = propagate(links, facts)
    second = candidates(links, facts)
    return reconcile(first, second, links, facts, remaining=remaining)


def main():
    facts = []
    print("Учебный магазин. Бонус только при бесплатной доставке. Купон только при бонусе.")
    print("Выше 100 рублей действуют все три льготы, ниже не действует ни одна.")
    while True:
        view = decide(CHAIN, facts)
        if view.status != "ASK":
            print(view.draft("python") or "Условия расходятся. Выпуск остановлен.")
            return
        role = view.question
        action = ("доставка бесплатна", "начислять бонус", "выдавать купон")[role]
        try:
            answer = input(f"Ровно при 100 рублях {action}? [да/нет] ").lower().strip()
        except EOFError:
            answer = ""
        if answer not in ("да", "нет"):
            print("Вопрос остался открытым.")
            return
        facts.append(Fact(f"ответ-{len(facts)}", role, answer == "да"))


if __name__ == "__main__":
    main()
