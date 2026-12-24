"""Дешёвые признаки риска при выборе между готовыми правками двух досок."""


import ast
import re

import call_mirror
from integer_ops import int32
from mixed_worker import bind_named, named_inputs


def compare_open(baseline, inner, outer, expected):
    """По уже измеренным ответам сравниваем два продолжения.

    Доска А восстанавливает операнды по сумме и разности и прогнозирует
    их произведение. Доска Б идёт от требуемого ответа назад. Для суммы
    нужен левый операнд goal − right. Его сверяем с уже измеренной правкой
    внутреннего вызова. При ничьей нужны обе реальные пробы и внешний ответ.
    """
    if not expected:
        return None
    single, pair = set(), set()
    for i, (x, y, s, goal) in enumerate(zip(baseline, inner, outer, expected, strict=True), 1):
        if any(type(n) is not int for n in (x, y, s, goal)) or (s - x) % 2:
            return None
        right = (s - x) // 2
        left = x + right
        repaired = y + right
        if not all(map(int32, (left, right, repaired))):
            return None
        if left * right == goal:
            single.add(i)
        # Две разности убирают по одному ОБЩЕМУ слагаемому.
        # y - x = (исправленное - right) - (левое - right)
        # goal - s = goal - (левое + right). Для пары они должны совпасть.
        # Разности вычисляет Python без потери разряда. Сами операнды
        # проверены выше. Деление, множитель и округление не сокращаем.
        if goal - s == y - x:
            pair.add(i)
    all_rows = set(range(1, len(expected) + 1))
    if single == pair == all_rows:
        return dict(reason="ambiguous", witness=None)
    if len(expected) < 2:
        return None
    if single == all_rows:
        return dict(reason="prefer_single", witness=min(single - pair))
    if single and pair == all_rows:
        # Есть риск, что первая частичная удача закрепит эту позицию.
        return dict(reason="keep_pair", witness=min(pair - single))
    return None


def window(ahead, functions):
    # При нескольких шагах поправки её одиночные пробы могут чередоваться.
    # Находим вычитание по графу и позиции, не переставляя очередь доски А.
    if len(ahead) == 3:
        return ahead
    if len(ahead) not in (5, 7, 9):
        return []
    child = ahead[0]
    left = child[1]["function"]
    parents = {edit["function"] for _, edit in ahead if functions[edit["function"]][1]["parameters"] == 3}
    if len(parents) != 1:
        return []
    parent, = parents
    sites = functions[parent][1]["sites"]
    calls = [s["name"] for s in sites if s["kind"] == "call"]
    edits = [s for s in sites if s["kind"] == "edit"]
    # Одна замена слева, по две на вычитании и на каждом шаге справа.
    # Вложенный вызов и операция в скобках занимают разные места графа.
    if ((len(ahead), len(calls), len(edits)) not in ((5,2,1), (7,3,1), (7,2,2), (9,4,1), (9,3,2))
            or calls[0] != left or edits[0]["op"] != "-"
            or any(name not in functions or functions[name][1]["parameters"] != 1 for name in calls[1:])):
        return []
    key = functions[parent][0], edits[0]["line"], edits[0]["column"]
    merge = [move for move in ahead if move[0] == key]
    return [child, *merge] if len(merge) == 2 else []


def linear_step(op, number):
    if op == "*":
        return (number, 0)
    return (1, number if op == "+" else -number)


def adjusted(value, steps):
    # Переполнение на внутреннем шаге нельзя скрыть обратным сдвигом.
    for scale, offset in steps:
        value = value * scale + offset
        if not int32(value):
            return None
    return value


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
    return linear_step(tail[0], int(tail[1:]))


def consistent_steps(helpers, steps, singles, effects, inputs, left):
    # Замены в вызовах уже проверены доской А. Если итоговая поправка
    # совпала случайно, её разложение может противоречить этим пробам.
    for (key, edit), _ in singles:
        name = edit["function"]
        if name not in helpers:
            continue
        index = helpers.index(name)
        scale, offset = steps[index]
        number = scale if edit["old"] == "*" else abs(offset)
        changed = steps.copy()
        changed[index] = linear_step(edit["new"], number)
        values = effects[key, edit["new"]]
        for x, first, observed in zip(inputs, left, values, strict=True):
            right = adjusted(x, changed)
            if right is None or not int32(observed) or first - right != observed:
                return False
    return True


def review_fork(ahead, singles, effects, functions, sources, baseline, expected, public):
    """Другие функции не входят в уравнение развилки. Их проверка остаётся обязательной."""
    if len(ahead) != 3 or len(public) != len(baseline):
        return None
    target = ahead[1][1]["function"]
    indices = [i for i, row in enumerate(public) if row[0] == target]
    if len(indices) == len(public):
        return fork(ahead, singles, effects, functions, sources, baseline, expected, public)
    if not indices:
        return None
    for i, row in enumerate(public):
        if row[0] != target:
            for values in (baseline, *effects.values()):
                if type(values[i]) is not type(expected[i]) or values[i] != expected[i]:
                    return None

    def select(rows):
        return [rows[i] for i in indices]

    # Только прогноз. Исполнитель по-прежнему получает весь открытый набор.
    review = fork(ahead, singles, {key: select(row) for key, row in effects.items()},
                  functions, sources, select(baseline), select(expected), select(public))
    if review and review["witness"] is not None:
        review["witness"] = indices[review["witness"] - 1] + 1
    return review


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
    edits = [s for s in parent_sites if s["kind"] == "edit"]
    if (len(child_sites) != 1 or not 1 <= len(calls) <= 4 or calls[0] != child["function"]
            or not edits or (edits[0]["line"], edits[0]["column"]) != second[1:]):
        return None
    # Уточняем форму выражения, только если прогноз может изменить ход.
    review = compare_open(baseline, effects[first, child["new"]], effects[second, "+"], expected)
    if review is None:
        return None
    if len(public) != len(baseline) or any(
            name != parent["function"] or len(args) != 3 or not all(map(int32, args))
            for name, args, _ in public):
        return None
    helpers = calls[1:]
    if len(set(helpers)) != len(helpers):
        return None
    if second[0].endswith(".kt"):
        site = edits[0]
        if [site[k] for k in ("via", "inner", "deepest") if k in site] != helpers:
            return None
        roles = kotlin_roles(site, functions[child["function"]][1])
        tail = site.get("tail")
    else:
        shape = python_shape(sources[second[0]], parent["function"], child["function"], sources[first[0]], helpers)
        roles, tail = shape or (None, None)
    if roles is None:
        # Измерения могут предупредить о ничьей и без точной привязки
        # аргументов. Разрешаем только сверить две имеющиеся правки.
        # Ни выбор победителя, ни прогноз нового входа отсюда не следуют.
        if review["reason"] != "ambiguous" or helpers or len(edits) != 1 or tail is not None:
            return None
        call, = (s for s in parent_sites if s["kind"] == "call")
        if call["line"] >= edits[0]["line"]:
            return None
        # Один и тот же вход должен объяснять вычитаемое на всех строках.
        # Совпадение совместимо с передачей через переменные, но не
        # устанавливает, как переданы остальные параметры.
        plus = effects[second, "+"]
        if any(all(after - before == 2 * args[k] for (_, args, _), before, after in
                   zip(public, baseline, plus, strict=True)) for k in range(3)):
            return dict(review, roles=None)
        return None
    if len(edits) != 1 + int(tail is not None):
        return None
    # В графе родитель идёт первым, вычисление начинается с внутреннего вызова.
    steps = []
    for via in reversed(helpers):
        if via not in functions or via == child["function"]:
            return None
        path, fn = functions[via]
        steps.append(adjustment(path, fn, sources[path]))
    if tail:
        if len(helpers) not in (1, 2) or edits[1]["op"] != tail[0]:
            return None
        steps.append(linear_step(*tail))
    if any(step is None or step[0] == 0 for step in steps):
        return None
    # При замене минуса плюсом разность двух измерений должна
    # равняться удвоенному внешнему операнду каждой открытой строки.
    inputs, left = [], []
    for (_, args, _), before, plus in zip(public, baseline, effects[second, "+"], strict=True):
        operand = adjusted(args[roles[2]], steps)
        if operand is None or plus - before != 2 * operand or not int32(before + operand):
            return None
        inputs.append(args[roles[2]])
        left.append(before + operand)
    if len(steps) >= 2 and not consistent_steps(helpers[::-1], steps, singles, effects, inputs, left):
        return None
    if review["reason"] == "ambiguous":
        review["roles"] = roles
        if steps:
            scale, offset = 1, 0
            for factor, shift in steps:
                scale, offset = factor * scale, factor * offset + shift
            review["adjustment"] = [scale, offset]
            if len(steps) > 1:
                review["steps"] = [list(step) for step in steps]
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
    shape = python_shape(source, name, callee, definition, [via] if via else [])
    return shape[0] if shape else None


def python_shape(source, name, callee, definition, helpers):
    tree = ast.parse(source.decode("utf-8-sig"))
    fn = next((f for f in tree.body if isinstance(f, ast.FunctionDef) and f.name == name), None)
    if (not fn or len(fn.body) not in (1, 2) or not isinstance(fn.body[-1], ast.Return) or len(fn.args.args) != 3
            or fn.args.posonlyargs or fn.args.kwonlyargs or fn.args.defaults or fn.args.vararg
            or fn.args.kwarg or fn.decorator_list):
        return None
    names = [a.arg for a in fn.args.args]
    expr = fn.body[-1].value
    if not isinstance(expr, ast.BinOp) or callee in names:
        return None
    left = expr.left
    if len(fn.body) == 2:
        # Единственное присваивание должно питать именно левый операнд
        # результата. Одинаковое имя у параметра не доказывает эту связь.
        assignment = fn.body[0]
        if (not isinstance(assignment, ast.Assign) or len(assignment.targets) != 1
                or not isinstance(assignment.targets[0], ast.Name) or not isinstance(left, ast.Name)
                or assignment.targets[0].id != left.id or left.id in names):
            return None
        left = assignment.value
    if not isinstance(left, ast.Call) or not isinstance(left.func, ast.Name) or left.func.id != callee:
        return None
    if definition is not None and left.keywords and len(fn.body) == 1:
        other = tree if definition is source else ast.parse(definition.decode("utf-8-sig"))
        target = next((f for f in other.body if isinstance(f, ast.FunctionDef) and f.name == callee), None)
        if target:
            bind_named(fn, {callee: named_inputs(target, 2)})
    tail = None
    side = expr.right
    if isinstance(side, ast.BinOp):
        op = {ast.Add: "+", ast.Sub: "-", ast.Mult: "*"}.get(type(side.op))
        if (len(helpers) not in (1, 2) or not op or not isinstance(side.right, ast.Constant)
                or type(side.right.value) is not int or not 0 <= side.right.value < 10**9):
            return None
        tail = op, side.right.value
        side = side.left
    for via in helpers:
        if (not isinstance(side, ast.Call) or not isinstance(side.func, ast.Name)
                or side.func.id != via or side.keywords or len(side.args) != 1):
            return None
        side = side.args[0]
    if not (isinstance(expr.op, ast.Sub) and not left.keywords and isinstance(side, ast.Name)
            and len(left.args) == 2 and all(isinstance(arg, ast.Name) for arg in left.args)
            and len(set(names)) == 3):
        return None
    refs = [*left.args, side]
    if not set(helpers).intersection(names) and all(ref.id in names for ref in refs):
        return [names.index(ref.id) for ref in refs], tail
    return None


def question(public, baseline, function, roles, adjustment=(1, 0), *, steps=None):
    """Ищем соседний вход по открытым измерениям. Проверяемый ответ
    должен прийти извне. Предсказания досок не попадают в набор проверки.
    """
    if roles is None:
        return None
    left, right, outside = roles
    steps = steps or [adjustment]
    if outside in (left, right):
        # Один вход влияет на оба операнда. Сохраняем обе версии до
        # независимого примера, не подсказываем неверную точку проверки.
        return None
    # Сначала пробуем соседей ошибочных строк. Остальные входы
    # остаются запасными и не могут быть предложены повторно.
    rows = sorted(zip(public, baseline, strict=True), key=lambda row: row[0][2] == row[1])
    for (name, args, goal), before in rows:
        if name != function or len(args) != 3 or not all(map(int32, args)):
            continue
        # Меняем только внешний операнд. Номер в исходной сигнатуре
        # остаётся тем же и в вопросе, и при повторной проверке обеих версий.
        operand = adjusted(args[outside], steps)
        if operand is None:
            continue
        factor = before + operand
        if not int32(factor) or factor == 1 or factor * operand != goal:
            continue
        for delta in (1, -1):
            sample = args.copy()
            sample[outside] += delta
            if not int32(sample[outside]):
                continue
            changed = adjusted(sample[outside], steps)
            if changed is None or changed == operand:
                continue
            single, pair = factor * changed, goal + changed - operand
            if (int32(single) and int32(pair)
                    and not any(row[:2] == [name, sample] for row in public)):
                return dict(function=name, inputs=sample, predicted_single=single, predicted_pair=pair)
    return None
