"""Заказ учебного магазина. У каждого правила один порог и одно сравнение
целых сумм. Явные условия, открытые примеры и ответы на уточнения задают
требования. Вывод запущенной программы никогда их не дополняет.
Разбираются только целые фразы из ограниченного словаря. Непонятный остаток
требует уточнения всего условия. Черновик не разрешает сборку или выдачу.
"""
import argparse
from dataclasses import dataclass
import operator
import re


NAMES = ("free_delivery", "bonus")
ROLES = {"бесплатная доставка": 0, "бонус": 1, "бонус за покупку": 1,
         "free delivery": 0, "bonus": 1}
PHRASES = {
    ">=": ("от", "начиная с", "не менее", "from", "at least"),
    ">": ("свыше", "больше", "более", "строго больше", "above", "over", "more than"),
    "<=": ("не более", "не больше", "at most"),
    "<": ("меньше", "менее", "строго меньше", "below", "under", "less than"),
    # Для «до» и «up to» считаем равенство неоговорённым.
    "?": ("до", "up to"),
}
WORDS = {phrase: sign for sign, phrases in PHRASES.items() for phrase in phrases}
CLAUSE = re.compile(r"(" + "|".join(ROLES) + r")(?: при заказе)? ("
                    + "|".join(WORDS) + r") ([1-9][0-9]{0,8})(?: ?(?:₽|рублей|рубля|рубль|руб|rub))?")
OPS = {">=": operator.ge, ">": operator.gt, "<=": operator.le, "<": operator.lt}
TRIPLES = {tuple(compare(d, 0) for d in (1, 0, -1)): sign for sign, compare in OPS.items()}


@dataclass(frozen=True)
class Condition:
    origin: str
    role: int
    # В одной фразе могут быть известны обе стороны, но не равенство.
    values: tuple


@dataclass(frozen=True)
class Question:
    role: int
    amount: int

    def text(self, language="ru"):
        if language == "en":
            return (f"Should delivery be free on a {self.amount} RUB order?",
                    f"Should a {self.amount} RUB order earn a bonus?")[self.role]
        return (f"При заказе ровно на {self.amount} ₽ доставка бесплатная?",
                f"Начислять бонус при заказе ровно на {self.amount} ₽?")[self.role]


def clauses(text, limit):
    """Порог приходит из задания магазина. Число другой задачи не переносим."""
    if type(text) is not str or len(text) > 1024:
        raise ValueError("Нужна короткая запись правил магазина")
    if text.strip() and not text.strip().removesuffix("."):
        raise ValueError("Уточните условие магазина")
    text = " ".join(text.casefold().split()).removesuffix(".")
    for fragment in re.split(r"\s*[.,;]\s*| и | and ", text) if text else ():
        match = CLAUSE.fullmatch(fragment)
        if not match or int(match[3]) != limit:
            raise ValueError(f"Уточните условие целиком для суммы {limit} ₽ — «{fragment}»")
        sign = WORDS[match[2]]
        values = (False, None, True) if sign == "?" else tuple(OPS[sign](d, 0) for d in (1, 0, -1))
        yield Condition(fragment, ROLES[match[1]], values)


def point(role, amount, limit, value, origin):
    if (type(role) is not int or role not in (0, 1) or type(amount) is not int
            or amount < 0 or amount > 2_147_483_647 or type(value) is not bool):
        raise ValueError("Нужны правило, целая сумма и явный ответ")
    side = (amount > limit) - (amount < limit)
    return Condition(origin, role, tuple(value if d == side else None for d in (1, 0, -1)))


def narrow_order(profiles, offered, read):
    """Доступны адреса открытых примеров. Сначала ищем самый ровный
    раскол оставшихся вариантов. После выбора сверяем и остальные условия."""
    left = tuple(profiles)
    remaining = set(offered)
    history = []
    while left and remaining:
        def worst(index):
            yes = sum(row[index] for row in left)
            return max(yes, len(left) - yes), index

        chosen = min(remaining, key=worst)
        remaining.remove(chosen)
        expected = read(chosen)
        if type(expected) is not bool:
            raise ValueError("Неизвестный ответ в примере")
        left = tuple(row for row in left if row[chosen] == expected)
        history.append((chosen, len(left)))
    return left, tuple(history)


@dataclass(frozen=True)
class Part:
    candidates: tuple
    # Для объяснения конфликта сохраняем обе исходные формулировки.
    conflict: tuple = ()

    @property
    def sign(self):
        return TRIPLES[self.candidates[0]] if len(self.candidates) == 1 else None


def resolve(conditions):
    known = {}
    for entry in conditions:
        for i, value in enumerate(entry.values):
            if value is None:
                continue
            if i in known and value != known[i].values[i]:
                return Part((), (known[i].origin, entry.origin))
            known.setdefault(i, entry)
    left, _ = narrow_order(TRIPLES, known, lambda i: known[i].values[i])
    # Две стороны могут быть заданы непротиворечиво, но требовать иной
    # операции, например «только при равенстве». Догадки здесь запрещены.
    return Part(left)


def function(name, sign, limit, language):
    """Генератор ограничен именами и операциями учебного магазина."""
    if (name not in (*NAMES, "coupon") or sign not in OPS or type(limit) is not int
            or not 1 <= limit <= 999_999_999 or language not in ("kotlin", "python")):
        raise ValueError("Неизвестная функция, знак, порог или язык")
    expr = f"amount {sign} limit"
    if language == "python":
        return f"def {name}(amount: int, limit: int = {limit}) -> bool:\n    return {expr}\n"
    return f"fun {name}(amount: Int, limit: Int = {limit}): Boolean = {expr}\n"


class Order:
    """Уточнение принадлежит текущему экземпляру заказа и одной развилке.
    Повторная доставка старого ответа не может поменять следующую часть."""
    def __init__(self, limit, text="", examples=()):
        if type(limit) is not int or not 1 <= limit <= 999_999_999:
            raise ValueError("Нужен положительный целый порог до девяти цифр")
        self.limit = limit
        self.conditions = tuple(clauses(text, limit))
        for index, (fn, args, value) in enumerate(examples):
            amount, bound = args
            if fn not in NAMES or type(bound) is not int or bound != limit:
                raise ValueError("Пример относится к другому правилу или порогу")
            role = NAMES.index(fn)
            source = f"Пример №{index + 1} · {amount} ₽ · " + ("да" if value is True else "нет")
            self.conditions += (point(role, amount, limit, value, source),)
        self._plan()

    def _plan(self):
        self.parts = tuple(resolve(c for c in self.conditions if c.role == r) for r in range(2))
        self.question = None
        if any(part.conflict for part in self.parts):
            self.state = "CONFLICT"
        elif any(not part.candidates for part in self.parts):
            self.state = "OUTSIDE"
        elif all(part.sign for part in self.parts):
            self.state = "DRAFT"
        else:
            self.state = "ASK"
            # Сначала завершаем наиболее определённое правило. Спрашиваем
            # только о сумме, для которой остаются разные допустимые ответы.
            _, role = min((len(p.candidates), i) for i, p in enumerate(self.parts) if not p.sign)
            rows = self.parts[role].candidates
            for i, delta in ((1, 0), (0, 1), (2, -1)):
                if len({row[i] for row in rows}) > 1:
                    self.question = Question(role, self.limit + delta)
                    break
            if self.question is None:
                raise ValueError("Не нашлось различающего примера")

    def reply(self, question, value):
        if self.state != "ASK" or question is not self.question or type(value) is not bool:
            return False
        source = question.text() + (" Да" if value else " Нет")
        self.conditions += (point(question.role, question.amount, self.limit, value, source),)
        self._plan()
        return True

    def cancel(self):
        self.question = None
        self.state = "CANCELLED"

    def compare(self, profile):
        """После измерения сверяем поведение с требованиями. Совпадение
        на неполном заказе не отвечает за человека на оставшийся вопрос."""
        if self.state == "CANCELLED":
            return self.state, ()
        if (type(profile) is not tuple or len(profile) != 6
                or any(type(value) is not bool for value in profile)):
            return "INCOMPLETE", ()
        if self.state in ("CONFLICT", "OUTSIDE"):
            return self.state, ()
        failed = tuple(c.origin for c in self.conditions
                       if any(bit is not None and bit != profile[3 * c.role + i]
                              for i, bit in enumerate(c.values)))
        if failed:
            return "VETO", failed
        if self.state == "ASK":
            return "ASK", ()
        if any(TRIPLES.get(profile[i:i + 3]) != part.sign
               for i, part in zip((0, 3), self.parts)):
            return "OUTSIDE", ()
        return "MATCH", ()

    def fragment(self, role, language):
        """Код только для однозначной части. Снаружи подставляются лишь
        проверенное целое число и операция из фиксированной таблицы."""
        if type(role) is not int or role not in (0, 1) or language not in ("kotlin", "python"):
            raise ValueError("Неизвестная часть или язык")
        sign = self.parts[role].sign
        if self.state == "CANCELLED" or not sign:
            return None
        return function(NAMES[role], sign, self.limit, language)

    def draft(self, language):
        if self.state == "DRAFT":
            return "\n".join(self.fragment(r, language) for r in range(2))
        return None


def main():
    parser = argparse.ArgumentParser(description="Два правила магазина для одного порога в рублях.")
    parser.add_argument("text", nargs="?", default="Бесплатная доставка от 100 ₽. Бонус до 100 ₽.")
    parser.add_argument("--limit", type=int, default=100)
    args = parser.parse_args()
    try:
        job = Order(args.limit, args.text)
    except ValueError as error:
        parser.error(str(error))
    print("Учебный магазин · доставка и бонус · один порог")
    for role, name in enumerate(("Бесплатная доставка", "Бонус")):
        part = job.parts[role]
        if part.conflict:
            print(name, "· условия расходятся —", " / ".join(part.conflict))
        elif not part.candidates:
            print(name, "· простое сравнение не подходит")
        elif part.sign:
            print(name, "· правило определено")
    while job.question:
        try:
            answer = input(job.question.text() + " [да/нет, Enter — отложить] ").strip().casefold()
        except EOFError:
            answer = ""
        if answer not in ("да", "нет", "yes", "no"):
            print("Вопрос остался открытым.")
            break
        job.reply(job.question, answer in ("да", "yes"))
    if job.state == "DRAFT":
        print("Черновик готов к проверке.")
        for language in ("python", "kotlin"):
            print(job.draft(language))


if __name__ == "__main__":
    main()
