"""Имена и явные параметры из дерева Python. Не импортирует модули проекта."""

import ast
import base64
import io
from itertools import pairwise
import keyword
import resource
import tokenize
import sys


def signature(fn, module):
    """Только явное написание типов, без импорта и вычисления аннотаций."""
    args = fn.args
    if (not isinstance(fn, ast.FunctionDef) or fn not in module or fn.decorator_list
            or getattr(fn, "type_params", None) or args.kwonlyargs or args.defaults
            or args.vararg or args.kwarg
            or any(isinstance(n, (ast.Yield, ast.YieldFrom)) for n in ast.walk(fn))):
        return "-"
    types = [arg.annotation for arg in args.posonlyargs + args.args] + [fn.returns]
    names = {"str": "text", "bool": "boolean"}
    if any(not isinstance(node, ast.Name) or node.id not in names for node in types):
        return "-"
    return ",".join(names[node.id] for node in types)


def comparison_shape(fn, predicate):
    """Операция, позиции параметров и признак пустой строки."""
    if len(fn.body) != 1 or not isinstance(fn.body[0], ast.Return):
        return "-"
    choice = fn.body[0].value
    if not predicate and not isinstance(choice, ast.IfExp):
        return "-"
    condition = choice if predicate else choice.test
    inverted = isinstance(condition, ast.UnaryOp) and isinstance(condition.op, ast.Not)
    test = condition.operand if inverted else condition
    if (not isinstance(test, ast.Compare) or len(test.ops) != 1
            or not isinstance(test.ops[0], (ast.Eq, ast.NotEq))):
        return "-"
    op = "eq" if isinstance(test.ops[0], ast.Eq) != inverted else "ne"
    names = [p.arg for p in fn.args.posonlyargs + fn.args.args]
    if len(names) != 2 or names[0] == names[1]:
        return "-"

    def parameter(node):
        return isinstance(node, ast.Name) and node.id in names

    left, right = test.left, test.comparators[0]
    if isinstance(left, ast.Constant) and left.value == "":
        arg = right
    elif isinstance(right, ast.Constant) and right.value == "":
        arg = left
    else:
        if predicate and parameter(left) and parameter(right) and left.id != right.id:
            return f"{op}:0:1"
        return "-"
    if not parameter(arg):
        return "-"
    if predicate:
        return f"{op}:{names.index(arg.id)}:empty"
    nodes = (arg, choice.body, choice.orelse)
    if not all(map(parameter, nodes)):
        return "-"
    return ":".join([op] + [str(names.index(n.id)) for n in nodes])


def units(tree, source):
    # Объявление вместе с телом, без переходов в соседнее определение.
    # Значения литералов и произвольные идентификаторы не передаются.
    lines = source.split("\n")
    for node in tree.body:
        if not isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef, ast.ClassDef)):
            continue
        fragment = "\n".join(lines[node.lineno - 1:node.end_lineno]) + "\n"
        tokens = []
        for tok in tokenize.generate_tokens(io.StringIO(fragment).readline):
            if tok.type in (tokenize.NL, tokenize.COMMENT, tokenize.ENDMARKER):
                continue
            if tok.type == tokenize.NAME and keyword.iskeyword(tok.string):
                tokens.append("KW_" + tok.string)
            else:
                tokens.append(tokenize.tok_name[tok.exact_type])
        yield " ".join(tokens)


def operators(source, tree):
    # tokenize даёт столбцы в символах. AST использует смещения в байтах UTF-8.
    found = {}
    text = source.replace("\r\n", "\n").replace("\r", "\n")
    lines = text.split("\n")
    signs = {(n.lineno, len(lines[n.lineno-1].encode()[:n.col_offset].decode()))
             for n in ast.walk(tree) if isinstance(n, ast.UnaryOp) and isinstance(n.op, (ast.USub, ast.UAdd))}
    for t, following in pairwise(tokenize.generate_tokens(io.StringIO(text).readline)):
        # Знак числа не является местом замены бинарной операции.
        if t.start in signs:
            continue
        if t.string == "is":
            line, col = t.start
            op = "is"
            if following.string == "not":
                if following.start != (line, col + 3) or t.line[col:col+6] != "is not":
                    continue
                op = "is not"
            found.setdefault(line, []).append((col, op))
        if t.string in {"+=", "-=", "+", "-", "*", "//", "%", ">", "<", ">=", "<=", "==", "!=", "and", "or", "True", "False"}:
            line, col = t.start
            found.setdefault(line, []).append((col, t.string))
    return lines, found


def receiver_name(value, bindings):
    if isinstance(value, ast.Name):
        return bindings.get(value.id)
    if isinstance(value, ast.Call) and isinstance(value.func, ast.Name):
        return value.func.id
    return None


def bindings_for(fn, owner):
    # Только прямое присваивание. Повторная запись лишает переменную известного типа.
    bindings = {"self": owner} if owner else {}
    for stmt in fn.body:
        if isinstance(stmt, ast.Assign) and len(stmt.targets) == 1 and isinstance(stmt.targets[0], ast.Name):
            name = stmt.targets[0].id
            bindings[name] = None if name in bindings else receiver_name(stmt.value, {})
    for node in ast.walk(fn):
        if isinstance(node, ast.Assign) and node not in fn.body:
            for target in node.targets:
                if isinstance(target, ast.Name):
                    bindings.pop(target.id, None)
    return bindings


def locations(fn, detail, edits=None, bindings=None, nested=None):
    """Имена вызовов и места решений. Не импортируем проект и не вычисляем аргументы."""
    result = []
    stack = [(node, 0, frozenset()) for node in reversed(fn.body)]
    intrinsics = set()
    while stack and (len(result) <= 64 or nested is not None and len(nested) <= 64):
        node, depth, shadowed = stack.pop()
        if isinstance(node, (ast.ClassDef, ast.FunctionDef, ast.AsyncFunctionDef)):
            continue
        if isinstance(node, ast.Lambda):
            # Выражения по умолчанию вычисляются вне тела лямбды.
            if nested is not None and len(nested) <= 64:
                args = node.args
                local = {a.arg for a in (*args.posonlyargs, *args.args, *args.kwonlyargs,
                                         args.vararg, args.kwarg) if a is not None}
                stack.append((node.body, depth + 1, shadowed | local))
            continue
        tag = None
        # Только в графе ремонта и только внутри проверки типа.
        # Отдельный вызов type(x) остаётся внешней зависимостью.
        if (bindings is not None and isinstance(node, ast.Compare) and len(node.ops) == 1
                and isinstance(node.ops[0], (ast.Is, ast.IsNot))):
            for side in (node.left, node.comparators[0]):
                if (isinstance(side, ast.Call) and isinstance(side.func, ast.Name)
                        and side.func.id == "type" and not side.keywords and len(side.args) == 1
                        and isinstance(side.args[0], ast.Name)):
                    intrinsics.add(side)
        # Длина параметра и его представления UTF-8 вычисляются работником.
        # Для all(map(...)) в граф входит именно проверяемая функция.
        if (bindings is not None and isinstance(node, ast.Call) and isinstance(node.func, ast.Name)
                and len(node.args) == 1 and not node.keywords):
            arg = node.args[0]
            if node.func.id == "len":
                if isinstance(arg, ast.Name):
                    intrinsics.add(node)
                elif (isinstance(arg, ast.Call) and isinstance(arg.func, ast.Attribute)
                      and arg.func.attr == "encode" and isinstance(arg.func.value, ast.Name)
                      and not arg.args and not arg.keywords):
                    intrinsics.update((node, arg))
            if (node.func.id == "all" and isinstance(arg, ast.Call) and isinstance(arg.func, ast.Name)
                    and arg.func.id == "map" and len(arg.args) == 2 and not arg.keywords
                    and all(isinstance(item, ast.Name) for item in arg.args)):
                name = arg.args[0].id
                if len(name) <= 96 and not shadowed.intersection((name, "all", "map")):
                    intrinsics.update((node, arg))
                    tag = "call:" + base64.b64encode(name.encode()).decode()
        if isinstance(node, ast.Call) and node not in intrinsics:
            tag = "dynamic"
            if isinstance(node.func, (ast.Name, ast.Attribute)):
                direct = isinstance(node.func, ast.Name)
                name = node.func.id if direct else node.func.attr
                if not direct and bindings is not None:
                    owner = receiver_name(node.func.value, bindings)
                    direct = True
                    name = f"{owner}.{name}" if owner else None
                if depth and ((isinstance(node.func, ast.Name) and name in shadowed)
                              or (isinstance(node.func, ast.Attribute) and isinstance(node.func.value, ast.Name)
                                  and node.func.value.id in shadowed)):
                    name = None
                if name and len(name) <= 96:
                    tag = ("call:" if direct else "member:") + base64.b64encode(name.encode()).decode()
        elif detail:
            if isinstance(node, (ast.If, ast.IfExp, ast.Match)):
                tag = "branch"
            elif isinstance(node, (ast.For, ast.AsyncFor, ast.While)):
                tag = "loop"
            elif isinstance(node, ast.Raise):
                tag = "raise"
            elif isinstance(node, ast.Return):
                tag = "return"
        if tag and depth and len(nested) <= 64:
            nested.append(f"{depth}:{node.lineno}:{tag}")
        elif tag and not depth and len(result) <= 64:
            result.append(f"{node.lineno}:{tag}")
        stack.extend((child, depth, shadowed) for child in reversed(list(ast.iter_child_nodes(node))))
    if edits:
        lines, tokens = edits
        start = fn.body[0]
        col = len(lines[start.lineno - 1].encode()[:start.col_offset].decode())
        for line in range(start.lineno, fn.end_lineno + 1):
            for pos, op in tokens.get(line, ()):
                if line > start.lineno or pos >= col:
                    result.append(f"{line}:edit:{pos}:{op}")
                    if len(result) > 64:
                        return ";".join(result[:65])
    return ";".join(result)


def main():
    # Объявленный предел для разбора одного снимка в отдельном процессе.
    resource.setrlimit(resource.RLIMIT_AS, (256 << 20, 256 << 20))
    for line in sys.stdin.buffer:
        source = base64.b64decode(line.rstrip(), validate=True).decode("utf-8-sig")
        if sys.argv[1:] == ["--tokens"]:
            source = source.replace("\r\n", "\n").replace("\r", "\n")
            for row in units(ast.parse(source), source):
                print(row)
            print("-")
            continue
        try:
            tree = ast.parse(source)
        except SyntaxError:
            print("1\t0")
            continue
        edits = operators(source, tree) if sys.argv[1:] == ["--repair"] else None
        graph = sys.argv[1:] in (["--graph"], ["--repair"], ["--layers"])
        owners = {fn: cls.name for cls in tree.body if isinstance(cls, ast.ClassDef)
                  for fn in cls.body if isinstance(fn, ast.FunctionDef)} if graph else {}
        module = set(tree.body)
        functions = [node for node in ast.walk(tree)
                     if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))]
        print(f"0\t{len(functions)}")
        for fn in sorted(functions, key=lambda x: (x.lineno, x.col_offset)):
            args = fn.args
            count = (len(args.posonlyargs) + len(args.args) + len(args.kwonlyargs)
                     + int(args.vararg is not None) + int(args.kwarg is not None))
            owner = owners.get(fn)
            key = f"{owner}.{fn.name}" if owner else fn.name
            name = base64.b64encode(key.encode()).decode("ascii")
            types = signature(fn, module)
            fields = [str(fn.lineno), str(count), name, types]
            if sys.argv[1:] == ["--choices"]:
                eligible = types in ("text,text,text", "text,text,boolean") and len(tree.body) == 1
                fields.append(comparison_shape(fn, types == "text,text,boolean") if eligible else "-")
            if sys.argv[1:] in (["--detail"], ["--trace"], ["--graph"], ["--repair"], ["--layers"]):
                fields.append(locations(fn, sys.argv[1] == "--detail", edits, bindings_for(fn, owner) if graph else None))
            if sys.argv[1:] == ["--layers"]:
                nested = []
                fields.append(locations(fn, False, bindings=bindings_for(fn, owner), nested=nested))
                fields.append(";".join(nested))
            print("\t".join(fields))


if __name__ == "__main__":
    main()
