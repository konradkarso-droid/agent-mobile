"""Построение дерева решений из исчерпывающей таблицы. Только стандартная библиотека."""
import argparse
from functools import lru_cache
import json
from pathlib import Path
import re


def infer(spec):
    names, cases = spec["features"], spec["cases"]
    if (type(names) is not list or not 1 <= len(names) <= 6 or
            not all(isinstance(s, str) and re.fullmatch("[a-z][a-z0-9_]{0,30}", s) for s in names)
            or len(set(names)) != len(names)):
        raise ValueError("Нужно от одного до шести разных признаков")
    n = len(names)
    if type(cases) is not list or len(cases) != 2**n:
        raise ValueError("Неполная или избыточная таблица")
    rows = {}
    for pair in cases:
        if not isinstance(pair, list) or len(pair) != 2:
            raise ValueError("Ожидалась пара вход и выход")
        key, value = pair
        if (not isinstance(key, str) or not re.fullmatch("[01]" * n, key) or key in rows
                or not isinstance(value, str) or not re.fullmatch("[A-Z][A-Z_0-9]{0,31}", value)):
            raise ValueError("Неверная либо повторная строка")
        rows[key] = value

    @lru_cache(None)
    def solve(keys):
        labels = {rows[key] for key in keys}
        if len(labels) == 1:
            return 0, labels.pop()
        best = None
        for i in range(n):
            yes = tuple(k for k in keys if k[i] == "1")
            if not yes or len(yes) == len(keys):
                continue
            a, positive = solve(yes)
            b, negative = solve(tuple(k for k in keys if k[i] == "0"))
            cost = 1 + a + b
            if best is None or cost < best[0]:
                best = cost, (i, positive, negative)
        return best
    return solve(tuple(sorted(rows)))[1]


def emit(tree, language, tests, prefix=""):
    if isinstance(tree, str):
        return prefix + tree if prefix else json.dumps(tree)
    i, yes, no = tree
    a = emit(yes, language, tests, prefix)
    b = emit(no, language, tests, prefix)
    if language == "python":
        return f"({a} if {tests[i]} else {b})"
    if language == "kotlin":
        return f"(if ({tests[i]}) {a} else {b})"
    raise ValueError(language)


def program(spec, language):
    tree = infer(spec)
    n = len(spec["features"])
    fields = " ".join(spec["features"])
    if language == "python":
        expr = emit(tree, language, [f'bits[{i}] == "1"' for i in range(n)])
        return (f'# {fields}\nimport sys\n\ndef decide(bits):\n'
                f'    if len(bits) != {n} or set(bits) - set("01"):\n'
                f'        raise ValueError("expected {n} bits")\n'
                f'    return {expr}\n\nif __name__ == "__main__":\n'
                '    for row in sys.argv[1:]:\n        print(decide(row))\n')
    if language == "kotlin":
        expr = emit(tree, language, [f"bits[{i}] == '1'" for i in range(n)])
        return (f'// {fields}\nfun decide(bits: String): String {{\n'
                f'    require(bits.length == {n} && bits.all {{ it in "01" }})\n'
                f'    return {expr}\n}}\n\n'
                'fun main(args: Array<String>) = args.forEach { println(decide(it)) }\n')
    raise ValueError(language)


# Смысл столбцов задаёт контракт вызывающего кода. Текст из таблиц не исполняется.
SLOTS = {
    "selection": ({"cut": "incomplete", "present": "left.isNotEmpty()", "multiple": "left.size > 1"},
                  "Decision.", {"UNIQUE", "AMBIGUOUS", "EXHAUSTED", "BUDGET"}),
    "effect": ({"before": "a.failed", "after": "b.failed"},
               "Effect.", {"BOTH_PASS", "BOTH_FAIL", "APPEARED", "CLEARED"}),
}


def frame(source):
    for name, head, following in (
            ("effect", "            return ", "\n        }\n    }\n\n    enum class Decision"),
            ("selection", "            val decision = ", "\n            return Selection(decision,")):
        marker = head + "when {"
        if source.count(marker) != 1:
            raise ValueError(f"Изменилась форма {name}")
        start = source.index(marker) + len(head)
        stop = source.index(following, start)
        if source[start:stop].count("\n            }") != 1:
            raise ValueError(name)
        source = source[:start] + f"@{name}@" + source[stop:]
    return source


def restore(template, specifications):
    if set(specifications) != set(SLOTS):
        raise ValueError("Неверный комплект таблиц")
    for slot, (features, prefix, allowed) in SLOTS.items():
        spec = specifications[slot]
        tree = infer(spec)
        tag = f"@{slot}@"
        if (template.count(tag) != 1 or list(features) != spec["features"]
                or {value for _, value in spec["cases"]} != allowed):
            raise ValueError(f"Неверный контракт {slot}")
        template = template.replace(tag, emit(tree, "kotlin", list(features.values()), prefix))
    return template


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("table", type=Path)
    parser.add_argument("out", type=Path)
    args = parser.parse_args()
    lang = {".py": "python", ".kt": "kotlin"}[args.out.suffix]
    text = program(json.loads(args.table.read_text(encoding="utf-8")), lang)
    with args.out.open("x", encoding="utf-8") as output:
        output.write(text)
