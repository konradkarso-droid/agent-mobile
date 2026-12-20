"""Ограниченный язык замен. Получает только данные через штатный вход Sandbox."""

import json
from pathlib import Path
import sys


def verify(order):
    program = order["program"]
    rules = order["rules"]
    allowed = {rules[i:i + 2] for i in range(0, len(rules), 2)}
    operations = [program[i:i + 2] for i in range(0, len(program), 2)]
    if not (len(program) == 2 * order["steps"] <= 14 and all(op in allowed for op in operations)):
        raise ValueError("Недопустимая программа замен")
    tests = order["tests"]
    if not 1 <= len(tests) <= 16:
        raise ValueError("Число проверок вне границ")

    def apply(text):
        for before, after in operations:
            text = text.replace(before, after)
        return text

    initial = apply(order["input"]) == order["goal"]
    passed = sum(apply(text) == expected for text, expected in tests)
    return {"initial": initial, "passed": passed, "total": len(tests)}


if __name__ == "__main__":
    if sys.argv[1:] != ["--script", "/model/steps.json"]:
        raise SystemExit("Требуется вход Sandbox для заказа")
    print(json.dumps(verify(json.loads(Path(sys.argv[2]).read_bytes()))))
