"""Дешёвые признаки риска при выборе между готовыми правками двух досок."""


import ast
import re

import call_mirror
from integer_ops import int32
from mixed_worker import bind_named, named_inputs


def compare_open(baseline, inner, outer, expected):
    """По уже измеренным ответам сравниваем два продолжения.

    Пусть исходное выражение даёт разность x, а смена знака даёт сумму s.
    Тогда произведение тех же операндов равно (s² − x²) / 4. Для замены
    внутри вызова и одновременной смены знака складываем эффекты. Вложение
    и порядок аргументов могут нарушить допущения. Это только прогноз
    очередности. Оба варианта по-прежнему проверяет обычный исполнитель.
    """
    if len(expected) < 2:
        return None
    single, pair = set(), set()
    for i, (x, y, s, goal) in enumerate(zip(baseline, inner, outer, expected, strict=True), 1):
        if any(type(n) is not int for n in (x, y, s, goal)) or (s - x) % 2:
            return None
        if s*s - x*x == 4*goal:
            single.add(i)
        if y + s - x == goal:
            pair.add(i)
    all_rows = set(range(1, len(expected) + 1))
    if single == pair == all_rows:
        return dict(reason="ambiguous", witness=None)
    if single == all_rows:
        return dict(reason="prefer_single", witness=min(single - pair))
    if single and pair == all_rows:
        # Есть риск, что первая частичная удача закрепит эту позицию.
        return dict(reason="keep_pair", witness=min(pair - single))
    return None


def window(ahead, functions):
    # На правой ветви может быть свой оператор с двумя заменами. Оба
    # остаются в очереди. Сравнение досок касается только левой и слияния.
    if len(ahead) == 3:
        return ahead
    if len(ahead) == 5:
        child, right, other, parent, last = ahead
        if (right[0] == other[0] and parent[0] == last[0] and parent[1]["old"] == "-"
                and functions[right[1]["function"]][1]["parameters"] == 1
                and functions[parent[1]["function"]][1]["parameters"] == 3
                and {s.get("name") for s in functions[parent[1]["function"]][1]["sites"]
                     if s["kind"] == "call"} == {child[1]["function"], right[1]["function"]}):
            return [child, parent, last]
    return []


def adjustment(path, fn, source):
    """Только один целый параметр и шаг с известным сдвигом или множителем."""
    lang = "python" if path.endswith(".py") else "kotlin"
    lines = re.split(r"\r\n|\r|\n", source.decode("utf-8-sig"))
    shape = call_mirror.shape(lang, lines, fn)
    if not shape or fn["parameters"] != 1:
        return None
    if shape["kind"] == "skip" and not fn["sites"]:
        return (1, 0)
    if shape["kind"] != "step" or len(fn["sites"]) != 1:
        return None
    tail = shape["old"][len(shape["arg"]):].lstrip()
    if fn["sites"][0].get("op") != tail[0]:
        return None
    number = int(tail[1:])
    if tail[0] == "*":
        return (number, 0) if number else None
    return (1, number if tail[0] == "+" else -number)


def fork(ahead, singles, effects, functions, sources, baseline, expected, public):
    if len(ahead) != 3 or not singles or singles[-1][0] != ahead[1]:
        return None
    if [m for m, _ in singles if m in ahead] != ahead[:2]:
        return None
    (first, child), (second, parent), (third, other) = ahead
    if (second != third or not second[0].endswith((".py", ".kt")) or parent["old"] != "-"
            or parent["new"] != "+" or other["new"] != "*" or child["function"] == parent["function"]):
        return None
    parent_sites = functions[parent["function"]][1]["sites"]
    child_sites = functions[child["function"]][1]["sites"]
    calls = [s["name"] for s in parent_sites if s["kind"] == "call"]
    if (len(child_sites) != 1 or len(parent_sites) not in (2, 3) or len(calls) != len(parent_sites) - 1
            or calls[0] != child["function"]):
        return None
    via = calls[1] if len(calls) == 2 else None
    scale, offset = 1, 0
    if via:
        if via not in functions or via == child["function"]:
            return None
        path, fn = functions[via]
        formula = adjustment(path, fn, sources[path])
        if formula is None:
            return None
        scale, offset = formula
    # Уточняем форму выражения, только если прогноз может изменить ход.
    # Обычный граф не сообщает, где используется каждый вход.
    review = compare_open(baseline, effects[first, child["new"]], effects[second, "+"], expected)
    if review is None:
        return None
    if second[0].endswith(".kt"):
        site = next(s for s in parent_sites if s["kind"] == "edit")
        if site.get("via") != via:
            return None
        roles = kotlin_roles(site, functions[child["function"]][1])
    else:
        roles = python_roles(sources[second[0]], parent["function"], child["function"], sources[first[0]], via=via)
    if roles is None:
        return None
    # При замене минуса плюсом разность двух измерений должна
    # равняться удвоенному внешнему операнду каждой открытой строки.
    if len(public) != len(baseline):
        return None
    for (name, args, _), before, plus in zip(public, baseline, effects[second, "+"], strict=True):
        if (name != parent["function"] or len(args) != 3 or not all(map(int32, args))
                or not int32(scale * args[roles[2]] + offset)
                or plus - before != 2 * (scale * args[roles[2]] + offset)):
            return None
    if review["reason"] == "ambiguous":
        review["roles"] = roles
        if via:
            review["adjustment"] = [scale, offset]
    return review


def kotlin_roles(site, target):
    if "named" not in site:
        return site.get("roles")
    formal = target.get("parameter_names")
    if formal and set(formal) == set(site["named"]):
        bindings = dict(zip(site["named"], site["written"][:2], strict=True))
        return [bindings[formal[0]], bindings[formal[1]], site["written"][2]]
    return None


def python_roles(source, name, callee, definition=None, *, via=None):
    tree = ast.parse(source.decode("utf-8-sig"))
    fn = next((f for f in tree.body if isinstance(f, ast.FunctionDef) and f.name == name), None)
    if (not fn or len(fn.body) != 1 or not isinstance(fn.body[0], ast.Return) or len(fn.args.args) != 3
            or fn.args.posonlyargs or fn.args.kwonlyargs or fn.args.defaults or fn.args.vararg
            or fn.args.kwarg or fn.decorator_list):
        return None
    expr = fn.body[0].value
    if (definition is not None and isinstance(expr, ast.BinOp) and isinstance(expr.left, ast.Call)
            and expr.left.keywords):
        other = tree if definition is source else ast.parse(definition.decode("utf-8-sig"))
        target = next((f for f in other.body if isinstance(f, ast.FunctionDef) and f.name == callee), None)
        if target:
            bind_named(fn, {callee: named_inputs(target, 2)})
    if via is not None:
        if not isinstance(expr, ast.BinOp):
            return None
        side = expr.right
        if (not isinstance(side, ast.Call) or not isinstance(side.func, ast.Name)
                or side.func.id != via or side.keywords or len(side.args) != 1):
            return None
        expr.right = side.args[0]
    names = [a.arg for a in fn.args.args]
    if not (isinstance(expr, ast.BinOp) and isinstance(expr.op, ast.Sub)
            and isinstance(expr.left, ast.Call) and isinstance(expr.left.func, ast.Name)
            and expr.left.func.id == callee and not expr.left.keywords
            and isinstance(expr.right, ast.Name)
            and len(expr.left.args) == 2 and all(isinstance(arg, ast.Name) for arg in expr.left.args)
            and len(set(names)) == 3):
        return None
    refs = [*expr.left.args, expr.right]
    if all(ref.id in names for ref in refs):
        return [names.index(ref.id) for ref in refs]
    return None


def question(public, baseline, function, roles, adjustment=(1, 0)):
    """Ищем соседний вход по открытым измерениям. Проверяемый ответ
    должен прийти извне. Предсказания досок не попадают в набор проверки.
    """
    left, right, outside = roles
    scale, offset = adjustment
    if outside in (left, right):
        # Один вход влияет на оба операнда. Сохраняем обе версии до
        # независимого примера, не подсказываем неверную точку проверки.
        return None
    for (name, args, goal), before in zip(public, baseline, strict=True):
        if name != function or len(args) != 3 or not all(map(int32, args)):
            continue
        # Меняем только внешний операнд. Номер в исходной сигнатуре
        # остаётся тем же и в вопросе, и при повторной проверке обеих версий.
        operand = scale * args[outside] + offset
        factor = before + operand
        if not int32(factor) or factor == 1 or factor * operand != goal:
            continue
        for delta in (1, -1):
            sample = args.copy()
            sample[outside] += delta
            single, pair = goal + factor * scale * delta, goal + scale * delta
            if (all(map(int32, (sample[outside], operand + scale * delta, single, pair)))
                    and not any(row[:2] == [name, sample] for row in public)):
                return dict(function=name, inputs=sample, predicted_single=single, predicted_pair=pair)
    return None
