"""Открытые примеры F33 из источников, выбранных вне ремонтируемого кода.

Файл с тестами не импортируем. Распознаём только явно записанные целые
числа. Совпадение разных файлов не доказывает независимость их авторов.
"""

import ast
import hashlib
import json
import os
import re

import integer_ops
import project


# Объявленные пределы на дополнительное чтение при подтверждении заказа.
MAX_FILES, MAX_BYTES = 8, 32768
NAME = r"[a-zA-Z_]\w{0,95}"
NUMBER = r"-?[0-9]{1,10}"
LINE = re.compile(rf"({NAME})\(\s*({NUMBER})\s*,\s*({NUMBER})(?:\s*,\s*({NUMBER}))?\s*\)"
                  rf"\s*(?:==|=|→|->|=>)\s*({NUMBER})", re.ASCII)


def snapshot(manifest, sources, paths):
    if not paths:
        return {}
    if len(paths) > MAX_FILES or len(set(paths)) != len(paths):
        raise ValueError("Нужно до восьми разных источников")
    files = {}
    root = os.open(manifest.parent, os.O_RDONLY | os.O_DIRECTORY)
    try:
        for path in paths:
            if (not isinstance(path, str) or not path.isprintable() or len(path) > 512
                    or "\\" in path or any(piece in ("", ".", "..") for piece in path.split("/"))
                    or path in sources or path == manifest.name
                    or not path.endswith((".json", ".txt", ".md", ".py"))):
                raise ValueError("Нужен отдельный открытый источник внутри проекта")
            files[path] = project.read_file(root, path, MAX_BYTES)
    finally:
        os.close(root)
    return files


def revision(files):
    return [(path, hashlib.sha256(data).hexdigest()) for path, data in files.items()]


def integer(node):
    if isinstance(node, ast.Constant) and type(node.value) is int:
        return node.value
    if (isinstance(node, ast.UnaryOp) and isinstance(node.op, ast.USub)
            and isinstance(node.operand, ast.Constant) and type(node.operand.value) is int):
        return -node.operand.value
    return None


def assertions(text):
    # Прямые assert на уровне модуля и в простых test_* без условий,
    # параметров и декораторов. Не принимаем вызовы из строк или комментариев.
    try:
        tree = ast.parse(text)
    except (SyntaxError, RecursionError, ValueError) as error:
        raise ValueError("Не удалось разобрать открытый тест") from error
    for node in tree.body:
        body = [node]
        if (isinstance(node, ast.FunctionDef) and node.name.startswith("test_")
                and not node.decorator_list and not node.args.args and not node.args.posonlyargs
                and not node.args.kwonlyargs and not node.args.vararg and not node.args.kwarg):
            body = node.body
            if ast.get_docstring(node) is not None:
                body = body[1:]
            if not all(isinstance(item, ast.Assert) for item in body):
                continue
        for statement in body:
            if not isinstance(statement, ast.Assert):
                continue
            expr = statement.test
            if (isinstance(expr, ast.Compare) and len(expr.ops) == 1 and isinstance(expr.ops[0], ast.Eq)
                    and isinstance(expr.left, ast.Call) and isinstance(expr.left.func, ast.Name)
                    and not expr.left.keywords and len(expr.left.args) in (2, 3)):
                yield statement.lineno, [expr.left.func.id, [integer(x) for x in expr.left.args],
                                         integer(expr.comparators[0])]


def rows(path, raw):
    text = raw.decode("utf-8-sig")
    if path.endswith(".py"):
        yield from assertions(text)
    elif path.endswith(".json"):
        examples = json.loads(text, object_pairs_hook=project.unique)
        if isinstance(examples, dict) and set(examples) == {"examples"}:
            examples = examples["examples"]
        if not isinstance(examples, list):
            raise ValueError("Нужен список открытых примеров")
        yield from enumerate(examples, 1)
    else:
        for index, line in enumerate(text.splitlines(), 1):
            line = line.strip()
            if line.startswith("`") and line.endswith("`"):
                line = line[1:-1]
            match = LINE.fullmatch(line)
            if match:
                name, a, b, c, answer = match.groups()
                yield index, [name, [int(x) for x in (a, b, c) if x is not None], int(answer)]


def collect(files, public, control):
    """Исключаем пересечение наборов до поиска. Содержимое контроля
    не участвует в выборе примера, подсказке или тексте вопроса.
    """
    blocked = {json.dumps(row[:2]) for row in control}
    known = {json.dumps(row[:2]): row[2] for row in public}
    result = {}
    for path, raw in files.items():
        for number, row in rows(path, raw):
            if (not isinstance(row, list) or len(row) != 3 or not isinstance(row[0], str)
                    or not re.fullmatch(NAME, row[0], re.ASCII) or not isinstance(row[1], list)
                    or len(row[1]) not in (2, 3) or not all(integer_ops.int32(x) for x in [*row[1], row[2]])):
                if path.endswith(".json"):
                    raise ValueError("Нужны целые аргументы и ответ для примера F33")
                continue
            key = json.dumps(row[:2])
            if key in blocked:
                raise ValueError("Открытые источники пересекаются с контролем")
            if key in known and type(known[key]) is int and known[key] == row[2]:
                continue
            group = result.setdefault(row[0], {})
            if key not in group:
                group[key] = dict(row=row, source=path, number=number, conflict=key in known)
            if group[key]["row"][2] != row[2]:
                group[key]["conflict"] = True
    return result


def ask(function, question, reason):
    # Агенту не передаём ни прогнозов досок, ни содержимого документов.
    args = question["inputs"] if question else None
    target = f"{function}({', '.join(map(str, args))})" if args else function
    if reason == "conflict":
        text = f"В открытых примерах разные ответы. Какой результат требуется для {target}?"
    elif reason == "neither":
        text = f"Обе правки расходятся с требованиями. Уточни правило для {target}."
    elif args and "unchanged" in question:
        # Только уже известный пример. Предсказания обеих правок остаются внутри.
        old = ", ".join(map(str, question["reference"]))
        value = question["unchanged"]
        text = (f"Обе правки подходят. Для {function}({old}) было {value}. "
                f"Для {target} результат остался таким же или изменился?")
        return dict(function=function, inputs=args, reason=reason, text=text, unchanged=value)
    elif args:
        text = f"Какой результат должен получиться для {target}?"
    else:
        text = f"Нужен ещё один пример для {function} с ожидаемым результатом."
    return dict(function=function, inputs=args, reason=reason, text=text)
