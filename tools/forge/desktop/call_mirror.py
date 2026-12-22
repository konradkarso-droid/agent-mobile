"""Пропуск и повтор одного числового шага F33 в пределах одного файла.

Наблюдения — отдельные открытые вызовы функций. Внутреннюю трассу
произвольной программы по ним восстановить нельзя. Поэтому допускаем
только передачу аргумента, один или два прямых вызова и простой расчёт.
"""

import re

from integer_ops import int32


NAME = r"[A-Za-z_][A-Za-z_0-9]*"
HEAD = {
    "python": re.compile(rf"def +({NAME}) *\( *({NAME}) *: *int *\) *-> *int *:(?: +| *\n +)return +([^\n]+)"),
    "kotlin": re.compile(rf"fun +({NAME}) *\( *({NAME}) *: *Int *\) *: *Int *=(?: *\n)? *([^\n]+)"),
}


def shape(language, lines, fn):
    start = fn["line"] - 1
    for end in (start + 1, start + 2):
        if end > len(lines):
            break
        match = HEAD[language].fullmatch("\n".join(lines[start:end]))
        if not match or match[1] != fn["name"]:
            continue
        arg, body = match[2], match[3].rstrip(" ")
        calls = [site["name"] for site in fn["sites"] if site["kind"] == "call"]
        if not calls:
            if body == arg:
                kind = "skip"
            elif re.fullmatch(rf"{arg} *[+*-] *(?:0|[1-9][0-9]{{0,8}})", body):
                kind = "step"
            else:
                return None
        elif len(calls) <= 2 and len(set(calls)) == 1 and calls[0] != arg:
            nested = arg
            for name in calls:
                nested = f"{name}({nested})"
            if body != nested:
                return None
            kind = "once" if len(calls) == 1 else "twice"
        else:
            return None
        column = match.start(3) - (len(lines[start]) + 1 if end > start + 1 else 0)
        return dict(kind=kind, step=calls[0] if calls else None, line=end, column=column, old=body, arg=arg)
    return None


def proposal(language, sources, functions, public, failed, values, routes):
    # Вызов меняет граф. Это завершающая правка, и все оставшиеся
    # расхождения должны быть достижимы через одну и ту же функцию.
    rows = {}
    for i, (name, args, expected) in enumerate(public):
        rows.setdefault(name, []).append(i)
    targets = [name for name, ids in rows.items()
               if len(failed.intersection(ids)) >= 2 and all(name in routes[i] for i in failed)]
    if len(targets) != 1:
        return None
    target, = targets
    path = functions[target][0]
    lines = re.split(r"\r\n|\r|\n", sources[path].decode("utf-8-sig"))
    shapes, facts = {}, {}
    for name, ids in rows.items():
        file, fn = functions[name]
        if (file != path or fn["parameters"] != 1 or len(ids) < 2
                or name != target and failed.intersection(ids)):
            continue
        if not all(len(public[i][1]) == 1 and int32(public[i][1][0])
                   and int32(public[i][2]) and int32(values[i]) for i in ids):
            continue
        part = shape(language, lines, fn)
        if part:
            shapes[name] = part
            facts[name] = {public[i][1][0]: values[i] for i in ids}
    entry = shapes.get(target)
    if not entry or entry["kind"] not in ("skip", "twice"):
        return None

    options = {}
    for peer, route in shapes.items():
        step = route["step"]
        if (route["kind"] != "once" or shapes.get(step, {}).get("kind") != "step"
                or step == entry["arg"] or entry["step"] not in (None, step)):
            continue
        for i in rows[target]:
            _, (x,), expected = public[i]
            once = facts[step].get(x)
            before = x if entry["kind"] == "skip" else facts[step].get(once)
            if once != expected or facts[peer].get(x) != expected or before != values[i]:
                break
        else:
            options.setdefault(step, peer)
    # Две разные функции могли случайно совпасть на примерах.
    if len(options) != 1:
        return None
    (step, peer), = options.items()
    change = dict(path=path, function=target, action="restore_call" if entry["kind"] == "skip" else "remove_repeat",
                  line=entry["line"], column=entry["column"], old=entry["old"],
                  new=f'{step}({entry["arg"]})', mirror=peer, step=step,
                  examples=[i + 1 for i in rows[target] if i in failed])
    return (path, entry["line"], entry["column"]), change
