"""Общий смысл операций над целыми. Совпадение на одном входе не переносится на другие."""

from dataclasses import dataclass


@dataclass(frozen=True)
class Operation:
    key: str
    python: str
    kotlin: str
    meaning: str
    # Вход, на котором обычный перенос между языками ошибочен.
    witness: tuple[int, int]


ADD = Operation("accumulate", "+=", "+=", "прибавить к текущему значению", (2147483647, 1))
SUB = Operation("deduct", "-=", "-=", "вычесть из текущего значения", (-2147483648, 1))
DIV = Operation("quotient", "//", "/", "целая часть частного", (-3, 2))
MOD = Operation("remainder", "%", "%", "остаток деления", (-3, 2))
OPERATIONS = (ADD, SUB, DIV, MOD)
UPDATE_ALTERNATIVES = {ADD: SUB, SUB: ADD}


def lookup(language, token):
    if language not in ("kotlin", "python"):
        raise ValueError("Неизвестный язык")
    return next((op for op in OPERATIONS if getattr(op, language) == token), None)


def int32(x):
    return type(x) is int and -(2**31) <= x < 2**31


def compare(op, a, b):
    """Только встроенные Int и int. Без перегрузок, строк и логических значений."""
    if not int32(a) or not int32(b) or op not in OPERATIONS:
        raise ValueError("Вход вне общего диапазона")
    if op in (DIV, MOD) and b == 0:
        return dict(status="undefined")
    if op in (ADD, SUB):
        py = kt = a + b if op == ADD else a - b
    else:
        quotient = abs(a) // abs(b) * (-1 if (a < 0) != (b < 0) else 1)
        py, kt = (a // b, quotient) if op == DIV else (a % b, a - quotient * b)
    kt = (kt + 2**31) % 2**32 - 2**31
    return dict(status="same" if py == kt else "different", python=py, kotlin=kt)
