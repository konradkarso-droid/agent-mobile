"""Проверка порядка двух целых операндов в пределах одного снимка F33.

Сопоставляем роли по номеру параметра. Никакого копирования исходника
из соседней функции. Читаем только объявления с открытыми примерами.
"""

import re

import integer_ops


NAME = r"[A-Za-z_][A-Za-z_0-9]*"
# Только два параметра без значений по умолчанию и одно простое выражение.
# Имена и позиции объявлений уже известны из AST или PSI.
PYTHON = re.compile(
    rf"def +({NAME}) *\( *({NAME}) *: *int *, *({NAME}) *: *int *\) *-> *int *:"
    rf"(?: +| *\n +)return +({NAME}) *(-|//|%) *({NAME}) *")
KOTLIN = re.compile(
    rf"fun +({NAME}) *\( *({NAME}) *: *Int *, *({NAME}) *: *Int *\) *: *Int *="
    rf"(?: *\n)? *({NAME}) *(-|/|%) *({NAME}) *")


def expression(language, lines, fn):
    if fn["parameters"] != 2 or "." in fn["name"]:
        return None
    start = fn["line"] - 1
    pattern = PYTHON if language == "python" else KOTLIN
    for end in (start + 1, start + 2):
        if end > len(lines):
            break
        match = pattern.fullmatch("\n".join(lines[start:end]))
        if not match:
            continue
        name, first, second, x, op, y = match.groups()
        if name != fn["name"] or first == second or {x, y} != {first, second}:
            return None
        offset = 0 if end == start + 1 else len(lines[start]) + 1
        old = match.string[match.start(4):match.end(6)]
        new = y + match.string[match.end(4):match.start(6)] + x
        return dict(op=op, reverse=x == second, line=end, operator=match.start(5)-offset,
                    column=match.start(4)-offset, old=old, new=new)
    return None


def value(language, op, a, b):
    if op == "-":
        return integer_ops.compare(integer_ops.SUB, a, b)[language]
    return integer_ops.compare(integer_ops.lookup(language, op), a, b).get(language)


def proposals(language, sources, functions, public, failed, baseline, used):
    # Две различающие строки для каждой гипотезы. Равные операнды
    # и совпадение при переполнении не свидетельствуют о порядке.
    rows = {}
    for i, (name, args, expected) in enumerate(public):
        rows.setdefault(name, []).append(i)
    lines, formulas = {}, {}
    for name, indices in rows.items():
        path, fn = functions[name]
        if len(indices) < 2 or any(
                len(public[i][1]) != 2 or not all(integer_ops.int32(x) for x in (*public[i][1], public[i][2], baseline[i]))
                for i in indices):
            continue
        if path not in lines:
            lines[path] = re.split(r"\r\n|\r|\n", sources[path].decode("utf-8-sig"))
        formula = expression(language, lines[path], fn)
        if formula:
            formulas[name] = formula

    for name, formula in formulas.items():
        wrong = failed.intersection(rows[name])
        if len(wrong) < 2:
            continue
        path, fn = functions[name]
        op = formula["op"]
        key = path, formula["line"], formula["operator"]
        if key in used or fn["sites"] != [dict(kind="edit", op=op, line=key[1], column=key[2])]:
            continue
        for i in rows[name]:
            _, args, expected = public[i]
            a, b = reversed(args) if formula["reverse"] else args
            if value(language, op, a, b) != baseline[i] or value(language, op, b, a) != expected:
                break
        else:
            evidence = {(tuple(public[i][1]), public[i][2]) for i in wrong}
            change = dict(path=path, function=name, action="swap_operands",
                          **{k: formula[k] for k in ("line", "column", "old", "new")})
            for peer, other in formulas.items():
                if (op != other["op"] or formula["reverse"] == other["reverse"]
                        or not failed.isdisjoint(rows[peer])):
                    continue
                matches = {(tuple(public[i][1]), baseline[i]) for i in rows[peer]}
                if len(evidence & matches) >= 2:
                    change["mirror"] = peer
                    break
            yield key, change
