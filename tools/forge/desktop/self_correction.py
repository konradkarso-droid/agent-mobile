"""Дешёвые признаки риска при выборе между готовыми правками двух досок."""


import ast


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


def fork(ahead, singles, effects, functions, sources, baseline, expected):
    # Только два связанных узла и ровно три одиночные замены. В сложной
    # ветке те же числа могут относиться к разным местам вычисления.
    if len(ahead) != 3 or len(singles) != 2 or [move for move, _ in singles] != ahead[:2]:
        return None
    (first, child), (second, parent), (third, other) = ahead
    if (second != third or not second[0].endswith(".py") or parent["old"] != "-"
            or parent["new"] != "+" or other["new"] != "*" or child["function"] == parent["function"]):
        return None
    parent_sites = functions[parent["function"]][1]["sites"]
    child_sites = functions[child["function"]][1]["sites"]
    if (len(child_sites) != 1 or len(parent_sites) != 2
            or not any(s.get("name") == child["function"] for s in parent_sites)):
        return None
    # Вычитание в обратном порядке, составной операнд или повторное
    # использование последнего аргумента требуют другой модели.
    tree = ast.parse(sources[second[0]].decode("utf-8"))
    fn = next((f for f in tree.body if isinstance(f, ast.FunctionDef) and f.name == parent["function"]), None)
    if not fn or len(fn.body) != 1 or not isinstance(fn.body[0], ast.Return) or len(fn.args.args) != 3:
        return None
    expr = fn.body[0].value
    names = [a.arg for a in fn.args.args]
    if not (isinstance(expr, ast.BinOp) and isinstance(expr.op, ast.Sub)
            and isinstance(expr.left, ast.Call) and isinstance(expr.left.func, ast.Name)
            and expr.left.func.id == child["function"] and not expr.left.keywords
            and isinstance(expr.right, ast.Name) and expr.right.id == names[2]
            and len(expr.left.args) == 2 and all(isinstance(arg, ast.Name) for arg in expr.left.args)
            and [arg.id for arg in expr.left.args] == names[:2]):
        return None
    return compare_open(baseline, effects[first, child["new"]], effects[second, "+"], expected)


def question(public, baseline, function):
    """Ищем соседний вход по открытым измерениям. Проверяемый ответ
    должен прийти извне. Предсказания досок не попадают в набор проверки.
    """
    for (name, args, goal), before in zip(public, baseline, strict=True):
        if name != function or len(args) != 3 or not all(type(v) is int for v in args):
            continue
        a, b, c = args
        # До правки ответ равен f(a,b) − c. При изменении c на единицу
        # одиночная правка меняет результат на f(a,b), а пара — на единицу.
        factor = before + c
        if factor == 1:
            continue
        for delta in (1, -1):
            sample = [a, b, c + delta]
            single, pair = goal + factor * delta, goal + delta
            if (all(-2**31 <= v < 2**31 for v in (sample[2], single, pair))
                    and not any(row[:2] == [name, sample] for row in public)):
                return dict(function=name, inputs=sample, predicted_single=single, predicted_pair=pair)
    return None
