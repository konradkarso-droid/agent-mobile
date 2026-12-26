"""Прогноз F33 и отдельный совет P05 после двух открытых проб. Очередь правок сохраняется."""

import ast
import re

import cascade_library as library
import cascade_observer
from integer_ops import int32
import self_correction


def abstain(reason):
    return dict(action="abstain", reason=reason, samples=0)


def shape(functions, sources, parent, child, *, shared=False):
    path, outer = functions[parent]
    source, inner = functions[child]
    calls = [s for s in outer["sites"] if s["kind"] == "call"]
    edits = [s for s in outer["sites"] if s["kind"] == "edit"]
    if (len(calls) != 1 or calls[0]["name"] != child or len(edits) != 1 or edits[0]["op"] != "-"
            or len(inner["sites"]) != 1 or inner["parameters"] != 2 or outer["parameters"] != 3):
        return None
    if path.endswith(".py"):
        parsed = self_correction.python_shape(sources[path], parent, child, sources[source], [])
        if not parsed or parsed[1] is not None:
            return None
        roles = parsed[0]

        def function(file, name):
            return next((f for f in ast.parse(sources[file].decode("utf-8-sig")).body
                         if isinstance(f, ast.FunctionDef) and f.name == name), None)

        caller = function(path, parent)
        target = function(source, child)
        if not caller or not target or len(target.body) != 1 or not isinstance(target.body[0], ast.Return):
            return None
        expr = target.body[0].value
        if (not isinstance(expr, ast.BinOp) or not isinstance(expr.op, ast.FloorDiv)
                or not isinstance(expr.left, ast.Name) or not isinstance(expr.right, ast.Name)
                or [expr.left.id, expr.right.id] != [p.arg for p in target.args.args]):
            return None
        local = len(caller.body) == 2
    else:
        roles = self_correction.kotlin_roles(edits[0], inner)
        names = inner.get("parameter_names", [])
        if not roles or len(names) != 2:
            return None
        # PSI даёт позиции и привязку аргументов. Ограничиваем совет
        # простой записью частного и вызовом без многострочных операндов.
        site = inner["sites"][0]
        line = sources[source].decode("utf-8-sig").splitlines()[site["line"] - 1]
        left, right = map(re.escape, names)
        if not re.search(rf"(?:=|\breturn)\s*{left}\s*/\s*{right}\s*\}}?\s*$", line):
            return None
        local = calls[0]["line"] != edits[0]["line"]
        if local:
            call = sources[path].decode("utf-8-sig").splitlines()[calls[0]["line"] - 1]
            if not re.search(rf"\bval\s+\w+\s*=\s*{re.escape(child)}\s*\(", call):
                return None
    # Повтор делимого годится только для вопроса в диалоге.
    # Опыт двух независимых операндов на него не переносим.
    if shared and len(roles) == 3 and roles[0] == roles[2] != roles[1] and all(
            type(i) is int and 0 <= i < 3 for i in roles):
        return None, roles
    if sorted(roles) != [0, 1, 2]:
        return None
    return (library.LOCAL if local else library.DISCOUNT), roles


def inspect_fork(language, window, functions, sources, public, baseline, effects, *, shared=False):
    """До испытания финальных правок. Контроль и книга уроков сюда не передаются."""
    (first, child), (second, parent), (third, rival) = window
    if (second != third or child["old"] != ("//" if language == "python" else "/")
            or child["new"] != "*" or parent["new"] != "+" or rival["new"] != "*"):
        return abstain("outside")
    name = parent["function"]
    info = shape(functions, sources, name, child["function"], shared=shared)
    if not info:
        return abstain("outside")
    form, roles = info
    normalized = []
    for target, args, expected in public:
        if target != name or len(args) != 3 or not all(map(int32, args)):
            return abstain("outside")
        normalized.append([name, [args[i] for i in roles], expected])
    prediction = cascade_observer.forecast(name, normalized, True)
    if prediction.state == "unknown":
        return abstain("insufficient_examples")
    measured = zip(normalized, baseline, effects[first, "*"], effects[second, "+"], strict=True)
    for (_, (a, b, c), _), x, y, z in measured:
        if not all(map(int32, (x, y, z))) or (x, y, z) != (a//b-c, a*b-c, a//b+c):
            return abstain("mismatch")
    return dict(name=name, form=form, roles=roles, rows=normalized, prediction=prediction)


def anticipate(language, window, functions, sources, public, baseline, effects, *, shared=False):
    try:
        info = inspect_fork(language, window, functions, sources, public, baseline, effects, shared=shared)
        if "prediction" in info and info["prediction"].state == "both":
            choose = cascade_observer.shared_probe if info["form"] is None else cascade_observer.change_probe
            return dict(risk="open_tie", function=info["name"], roles=info["roles"],
                        probe=choose(info["name"], public, info["roles"]))
    except (ValueError, RecursionError, SyntaxError, KeyError, TypeError, IndexError):
        pass
    return None


def observe(directory, language, window, functions, sources, public, baseline, effects):
    """Для совета P05 остаются прежние области двух учебных групп."""
    try:
        info = inspect_fork(language, window, functions, sources, public, baseline, effects)
        if "prediction" not in info:
            return info
        form, normalized, prediction = info["form"], info["rows"], info["prediction"]
        if any((form == library.DISCOUNT) != (row[1][2] < 0) for row in normalized):
            return abstain("outside")
        if prediction.errors < 2:
            return abstain("insufficient_examples")
        rows = library.Library(directory, language, form=form).rows
        return dict(library.advise(rows, prediction.state, normalized), form=form, state=prediction.state)
    except (OSError, ValueError, RecursionError, SyntaxError, KeyError, TypeError, IndexError):
        return abstain("unavailable")
