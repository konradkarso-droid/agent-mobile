"""Дешёвые признаки риска при выборе между готовыми правками двух досок."""


import ast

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


def fork(ahead, singles, effects, functions, sources, baseline, expected, public):
    # Только два связанных узла и ровно три одиночные замены. В сложной
    # ветке те же числа могут относиться к разным местам вычисления.
    if len(ahead) != 3 or len(singles) != 2 or [move for move, _ in singles] != ahead[:2]:
        return None
    (first, child), (second, parent), (third, other) = ahead
    if (second != third or not second[0].endswith((".py", ".kt")) or parent["old"] != "-"
            or parent["new"] != "+" or other["new"] != "*" or child["function"] == parent["function"]):
        return None
    parent_sites = functions[parent["function"]][1]["sites"]
    child_sites = functions[child["function"]][1]["sites"]
    if (len(child_sites) != 1 or len(parent_sites) != 2
            or not any(s.get("name") == child["function"] for s in parent_sites)):
        return None
    # Уточняем форму выражения, только если прогноз может изменить ход.
    # Обычный граф не сообщает, где используется каждый вход.
    review = compare_open(baseline, effects[first, child["new"]], effects[second, "+"], expected)
    if review is None:
        return None
    if second[0].endswith(".kt"):
        site = next(s for s in parent_sites if s["kind"] == "edit")
        roles = kotlin_roles(site, functions[child["function"]][1])
    else:
        roles = python_roles(sources[second[0]], parent["function"], child["function"], sources[first[0]])
    if roles is None:
        return None
    # При замене минуса плюсом разность двух измерений должна
    # равняться удвоенному внешнему операнду каждой открытой строки.
    if len(public) != len(baseline):
        return None
    for (name, args, _), before, plus in zip(public, baseline, effects[second, "+"], strict=True):
        if (name != parent["function"] or len(args) != 3 or not all(map(int32, args))
                or plus - before != 2 * args[roles[2]]):
            return None
    if review["reason"] == "ambiguous":
        review["roles"] = roles
    return review


def kotlin_roles(site, target):
    if "named" not in site:
        return site.get("roles")
    formal = target.get("parameter_names")
    if formal and set(formal) == set(site["named"]):
        bindings = dict(zip(site["named"], site["written"][:2], strict=True))
        return [bindings[formal[0]], bindings[formal[1]], site["written"][2]]
    return None


def python_roles(source, name, callee, definition=None):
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


def question(public, baseline, function, roles):
    """Ищем соседний вход по открытым измерениям. Проверяемый ответ
    должен прийти извне. Предсказания досок не попадают в набор проверки.
    """
    left, right, outside = roles
    if outside in (left, right):
        # Один вход влияет на оба операнда. Сохраняем обе версии до
        # независимого примера, не подсказываем неверную точку проверки.
        return None
    for (name, args, goal), before in zip(public, baseline, strict=True):
        if name != function or len(args) != 3 or not all(map(int32, args)):
            continue
        # Меняем только внешний операнд. Номер в исходной сигнатуре
        # остаётся тем же и в вопросе, и при повторной проверке обеих версий.
        factor = before + args[outside]
        if not int32(factor) or factor == 1 or factor * args[outside] != goal:
            continue
        for delta in (1, -1):
            sample = args.copy()
            sample[outside] += delta
            single, pair = goal + factor * delta, goal + delta
            if (all(map(int32, (sample[outside], single, pair)))
                    and not any(row[:2] == [name, sample] for row in public)):
                return dict(function=name, inputs=sample, predicted_single=single, predicted_pair=pair)
    return None
