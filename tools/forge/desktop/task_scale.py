"""Квантование поведения двух правил под вопрос. Словарь состоит из
наблюдаемых троек (выше, на пороге, ниже). Результат относится только
к выбранному словарю. Короткий код не заменяет квитанции измерений.
"""
from dataclasses import dataclass
from functools import lru_cache
from itertools import combinations, permutations, product

import code_gap_map as gap
import level_choice
from source_check import Receipt, Scope, Trace


FUNCTIONS = ("free_delivery", "bonus")
POSITIONS = tuple(range(6))
TASKS = {
    "above": lambda row: row[0],
    "equal": lambda row: row[1],
    "same": lambda row: row[:3] == row[3:],
    "delivery_only": lambda row: any(a and not b for a, b in zip(row[:3], row[3:])),
    "profile": lambda row: row,
}


def identifier(value):
    return type(value) is str and bool(value) and value == value.strip()


def dictionary(delivery=None, bonus=None):
    """Без подтверждённого ограничения оставляем все восемь троек
    для данной функции. Пустая выборка не задаёт допустимый словарь."""
    def forms(rows):
        if rows is None:
            return tuple(product((False, True), repeat=3))
        if not rows or any(len(row) != 3 or any(type(v) is not bool for v in row) for row in rows):
            raise ValueError("Нужны полные булевы тройки")
        return sorted(set(rows))

    return tuple(a + b for a, b in product(forms(delivery), forms(bonus)))


def fixed_order(table, labels):
    """Лучший неизменный порядок для этой задачи. Осталась ли пара с
    разными требуемыми результатами и одинаковыми уже прочитанными битами?
    Считаем число всё ещё неоднозначных случаев для каждого префикса."""
    keys = tuple(table)
    splits, _, _ = gap.split(keys, table, POSITIONS)
    pairs = {(a, b) for a, b in combinations(keys, 2) if labels[a] != labels[b]}

    @lru_cache(maxsize=None)
    def pending(mask):
        open_pairs = pairs.difference(*(splits[i] for i in POSITIONS if mask & (1 << i)))
        return len({key for pair in open_pairs for key in pair})

    costs = {}
    for order in permutations(POSITIONS):
        mask = total = 0
        for i in order:
            count = pending(mask)
            if not count:
                break
            total += count
            mask |= 1 << i
        n = mask.bit_count()
        costs[order[:n]] = (n, total)
    return level_choice.best_cost(costs, None)


@dataclass(frozen=True)
class Code:
    # Задача и словарь общие для серии. Одна и та же цепочка битов
    # в другом дереве может отвечать на совершенно другой вопрос.
    task: str
    domain: int
    size: int
    bits: int


@dataclass(frozen=True)
class Result:
    status: str
    answer: object
    receipts: tuple
    code: Code | None = None


def pack(values):
    bits = 0
    for value in values:
        bits = (bits << 1) | int(value)
    return bits


class Scale:
    """Полный перебор только на шести признаках. До первого чтения строим
    дерево. На развилке сначала защищаем худшую длину, затем минимизируем
    сумму чтений при равных весах различных вариантов поведения."""
    def __init__(self, rows, task):
        if not rows or any(len(row) != 6 or any(type(v) is not bool for v in row) for row in rows):
            raise ValueError("Нужны шесть булевых признаков")
        self.table = dict(enumerate(sorted(set(rows))))
        self.task = task
        self.domain = sum(1 << pack(row) for row in self.table.values())
        self.labels = {k: TASKS[task](row) for k, row in self.table.items()}
        self.fixed = fixed_order(self.table, self.labels)
        self.root = tuple(self.table)
        self.questions = {}
        self.cost = self._plan(self.root)

    def _plan(self, left):
        if left in self.questions:
            return self.questions[left][1]
        if len({self.labels[k] for k in left}) == 1:
            return 0, 0
        costs = {}
        for i in POSITIONS:
            yes = tuple(k for k in left if self.table[k][i])
            if not yes or len(yes) == len(left):
                continue
            no = tuple(k for k in left if not self.table[k][i])
            a, b = self._plan(yes), self._plan(no)
            costs[i] = (1 + max(a[0], b[0]), len(left) + a[1] + b[1])
        # Не менять порядок без выигрыша, как при выборе масштаба разделов.
        default = next((i for i in self.fixed if i in costs), None)
        first = level_choice.best_cost(costs, default)
        self.questions[left] = first, costs[first]
        return costs[first]

    def decode(self, code):
        """Только код автоматического режима и то же дерево. Путь
        должен закончиться точно в листе, включая случай нулевой длины."""
        if not isinstance(code, Code) or (code.task, code.domain) != (self.task, self.domain):
            raise ValueError("Другая задача или словарь")
        size, bits = code.size, code.bits
        if (type(size) is not int or type(bits) is not int or not 0 <= size <= 6
                or not 0 <= bits < (1 << size)):
            raise ValueError("Неверная длина или значение")
        left = self.root
        for offset in reversed(range(size)):
            if left not in self.questions:
                raise ValueError("Лишний ответ")
            i = self.questions[left][0]
            left = tuple(k for k in left if self.table[k][i] == ((bits >> offset) & 1))
        if left in self.questions:
            raise ValueError("Недостаточно ответов")
        return self.labels[left[0]]

    def run(self, scopes, read, *, mode="auto", budget=6):
        """Общий лимит на всю ветвь. Получатель видит только запрошенный вход.
        Неизвестный ответ отличаем от отрицательного. При нарушении области
        измерения или исчерпании словаря прогноз запрещён."""
        if mode not in ("auto", "fixed", "early") or type(budget) is not int or budget < 0:
            raise ValueError("Неверный режим или бюджет")
        validate(scopes)
        left, log = self.root, []
        while left:
            answers = {self.labels[k] for k in left}
            if len(answers) == 1 and (mode != "fixed" or len(log) == len(self.fixed)):
                code = None
                if mode == "auto":
                    code = Code(self.task, self.domain, len(log), pack(r.value for r in log))
                return Result("READY", answers.pop(), tuple(log), code)
            if len(log) == budget:
                return Result("LIMIT", None, tuple(log))
            i = self.questions[left][0] if mode == "auto" else self.fixed[len(log)]
            receipt = read(scopes[i])
            if receipt is None:
                return Result("MISSING", None, tuple(log))
            if not valid_receipt(receipt, scopes[i], log):
                return Result("INVALID", None, tuple(log))
            log.append(receipt)
            left = tuple(k for k in left if self.table[k][i] == receipt.value)
        return Result("CONFLICT", None, tuple(log))


def valid_receipt(receipt, scope, log):
    return (isinstance(receipt, Receipt) and isinstance(receipt.trace, Trace)
            and receipt.trace.scope == scope and receipt.trace.direct is True
            and gap.portable(*scope.question) and gap.portable(*receipt.trace.scope.question)
            and identifier(receipt.trace.source) and identifier(receipt.trace.packet)
            and all(r.trace.packet != receipt.trace.packet for r in log)
            and type(receipt.value) is bool)


def validate(scopes):
    if (len(scopes) != 6 or any(not isinstance(s, Scope) for s in scopes)
            or not identifier(scopes[0].project) or not identifier(scopes[0].revision)
            or len({(s.project, s.revision) for s in scopes}) != 1):
        raise ValueError("Нужна одна редакция проекта")
    for i, scope in enumerate(scopes):
        if (type(scope.question) is not tuple or len(scope.question) != 2
                or type(scope.question[1]) is not tuple or len(scope.question[1]) != 2):
            raise ValueError("Нужны функция и два аргумента")
        fn, (a, b) = scope.question
        if (fn != FUNCTIONS[i // 3] or not gap.portable(fn, (a, b))
                or (a, b) != scopes[i % 3].question[1] or b != scopes[0].question[1][1]
                or (a > b) - (a < b) != (1, 0, -1)[i % 3]):
            raise ValueError("Вход не соответствует позиции в словаре")
