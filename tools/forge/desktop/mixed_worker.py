"""Доверенный обработчик функций и проектов. Входы без эталонов, пути фиксированы Sandbox."""

import ast
import base64
import json
from pathlib import Path


def python_tree(source, name):
    tree = ast.parse(source)
    if len(tree.body) != 1 or not isinstance(tree.body[0], ast.FunctionDef):
        raise ValueError()
    fn = tree.body[0]
    a = fn.args
    params = a.posonlyargs + a.args
    if (fn.name != name or fn.decorator_list or getattr(fn, "type_params", None)
            or a.defaults or a.kwonlyargs or a.vararg or a.kwarg
            or len(fn.body) != 1 or not isinstance(fn.body[0], ast.Return)
            or fn.body[0].value is None):
        raise ValueError()
    for t in [p.annotation for p in params] + [fn.returns]:
        if not isinstance(t, ast.Name) or t.id not in {"str", "bool"}:
            raise ValueError()
    names = {p.arg for p in params}
    for node in ast.walk(fn.body[0].value):
        if isinstance(node, ast.Name) and node.id in names:
            continue
        if isinstance(node, ast.Constant) and type(node.value) in (str, bool):
            continue
        if isinstance(node, ast.FormattedValue) and node.conversion == -1 and node.format_spec is None:
            continue
        if not isinstance(node, (ast.IfExp, ast.UnaryOp, ast.Not, ast.Compare, ast.Eq,
                                 ast.NotEq, ast.JoinedStr, ast.Load)):
            raise ValueError()
    return tree


def int_list(t):
    return (isinstance(t, ast.Subscript) and isinstance(t.value, ast.Name) and t.value.id == "list"
            and isinstance(t.slice, ast.Name) and t.slice.id == "int")


def int_parameters(fn):
    return {p.arg for p in fn.args.posonlyargs + fn.args.args
            if isinstance(p.annotation, ast.Name) and p.annotation.id == "int"}


def parameters(fn, arrays=False):
    a = fn.args
    if (fn.decorator_list or getattr(fn, "type_params", None) or a.defaults
            or a.kwonlyargs or a.vararg or a.kwarg):
        raise ValueError()
    args = a.posonlyargs + a.args
    for t in [p.annotation for p in args] + [fn.returns]:
        if fn.name == "__init__" and t is fn.returns and isinstance(t, ast.Constant) and t.value is None:
            continue
        if arrays and t is not fn.returns and int_list(t):
            continue
        if t is not None and not (isinstance(t, ast.Name) and t.id in {"str", "bool", "int"}):
            raise ValueError()
    return [p.arg for p in args]


def class_shape(cls):
    # В теле класса нет исполняемых инструкций. Конструктор может только
    # сохранить аргументы в поля. Запись в числовые поля проверяется отдельно.
    if cls.bases or cls.keywords or cls.decorator_list or getattr(cls, "type_params", None):
        raise ValueError()
    fields, methods, numbers = set(), set(), set()
    for fn in cls.body:
        if not isinstance(fn, ast.FunctionDef) or fn.name in methods:
            raise ValueError()
        args = parameters(fn)
        if not args or args[0] != "self":
            raise ValueError()
        methods.add(fn.name)
        if fn.name == "__init__":
            for stmt in fn.body:
                if not isinstance(stmt, ast.Assign) or len(stmt.targets) != 1:
                    raise ValueError()
                target = stmt.targets[0]
                if (not isinstance(target, ast.Attribute) or not isinstance(target.value, ast.Name)
                        or target.value.id != "self" or target.attr.startswith("__") or target.attr in fields
                        or not isinstance(stmt.value, ast.Name) or stmt.value.id not in args[1:]):
                    raise ValueError()
                fields.add(target.attr)
                if stmt.value.id in int_parameters(fn):
                    numbers.add(target.attr)
        elif fn.name.startswith("__"):
            raise ValueError()
    if methods & fields:
        raise ValueError()
    return methods - {"__init__"}, fields, numbers


def checked_inputs(fn, compiled):
    # Аннотация Python сама по себе не гарантирует целочисленный аргумент.
    params = fn.args.posonlyargs + fn.args.args
    numeric = int_parameters(fn)
    arrays = {p.arg for p in params if int_list(p.annotation)}
    if not numeric and not arrays:
        return compiled

    def checked(*args):
        for p, arg in zip(params, args):
            if p.arg in numeric and type(arg) is not int:
                raise ValueError()
            if p.arg in arrays and (type(arg) is not list or len(arg) > 64
                                    or any(type(v) is not int for v in arg)):
                raise ValueError()
        return compiled(*args)
    return checked


def loop_action(loop, arrays, receivers, args):
    # Один проход по входу с одним вызовом метода на элемент.
    if (not isinstance(loop.iter, ast.Name) or loop.iter.id not in arrays or loop.orelse
            or not isinstance(loop.target, ast.Name) or loop.target.id in receivers
            or loop.target.id in args or len(loop.body) != 1 or not isinstance(loop.body[0], ast.Expr)):
        raise ValueError()
    call = loop.body[0].value
    if (not isinstance(call, ast.Call) or not isinstance(call.func, ast.Attribute)
            or not isinstance(call.func.value, ast.Name) or call.func.value.id not in receivers
            or len(call.args) != 1 or not isinstance(call.args[0], ast.Name)
            or call.args[0].id != loop.target.id or call.keywords):
        raise ValueError()
    return loop.body[0]


def same_kind(left, right):
    return type(left) is type(right)


def checked_length(x, encoded):
    if type(x) is str:
        return len(x.encode()) if encoded else len(x)
    if type(x) is list and not encoded:
        return len(x)
    raise ValueError()


def all_ints(predicate, values):
    # Один ограниченный проход. Пустой список проходит, как у all.
    if type(values) is not list or len(values) > 64:
        raise ValueError()
    for value in values:
        if type(value) is not int:
            raise ValueError()
        result = predicate(value)
        if type(result) is not bool:
            raise ValueError()
        if not result:
            return False
    return True


class ScalarChecks(ast.NodeTransformer):
    """Только сравнение типов прямых параметров. В коде проекта нет
    встроенной функции type и возможности получить объект типа.
    """

    def __init__(self, fn, args, symbols, classes):
        self.symbols = symbols
        self.classes = classes
        self.args = args
        self.bound = set(args) | {n.id for n in ast.walk(fn)
                                  if isinstance(n, ast.Name) and isinstance(n.ctx, ast.Store)}
        self.checks = set()

    def operand(self, node):
        if (not isinstance(node, ast.Call) or not isinstance(node.func, ast.Name)
                or node.func.id != "type" or node.keywords or len(node.args) != 1
                or not isinstance(node.args[0], ast.Name) or node.args[0].id not in self.args):
            raise ValueError()
        return node.args[0]

    def visit_Call(self, node):
        if not isinstance(node.func, ast.Name) or node.func.id not in {"len", "all"}:
            return self.generic_visit(node)
        if node.keywords or len(node.args) != 1:
            raise ValueError()
        arg = node.args[0]
        if node.func.id == "len":
            encoded = isinstance(arg, ast.Call)
            if encoded:
                if (not isinstance(arg.func, ast.Attribute) or arg.func.attr != "encode"
                        or arg.args or arg.keywords):
                    raise ValueError()
                arg = arg.func.value
            helper = "__forge_length"
            reserved = {"len", helper}
            args = [arg, ast.Constant(encoded)]
        else:
            # Функция должна быть объявлена в снимке. Из параметра или
            # атрибута нельзя взять произвольную функцию для вызова.
            if (not isinstance(arg, ast.Call) or not isinstance(arg.func, ast.Name)
                    or arg.func.id != "map" or arg.keywords or len(arg.args) != 2):
                raise ValueError()
            predicate, arg = arg.args
            if (not isinstance(predicate, ast.Name) or predicate.id not in self.symbols
                    or predicate.id in self.bound or predicate.id in self.classes):
                raise ValueError()
            helper = "__forge_all_ints"
            reserved = {"all", "map", helper}
            args = [predicate, arg]
        if (not isinstance(arg, ast.Name) or arg.id not in self.args
                or reserved.intersection(self.bound) or reserved.intersection(self.symbols)):
            raise ValueError()
        name = ast.Name(helper, ast.Load())
        call = ast.Call(name, args, [])
        self.checks.update((name, call))
        return ast.fix_missing_locations(ast.copy_location(call, node))

    def visit_Compare(self, node):
        if not any(isinstance(op, (ast.Is, ast.IsNot)) for op in node.ops):
            return self.generic_visit(node)
        if len(node.ops) != 1 or "type" in self.bound:
            raise ValueError()
        left = self.operand(node.left)
        right = node.comparators[0]
        samples = {"int": 0, "bool": False, "str": ""}
        if isinstance(right, ast.Name) and right.id == "list" and right.id not in self.bound:
            right = ast.List([], ast.Load())
            self.checks.add(right)
        elif isinstance(right, ast.Name) and right.id in samples and right.id not in self.bound:
            right = ast.Constant(samples[right.id])
        else:
            right = self.operand(right)
        # Разрешаем только созданные здесь узлы. Одноимённый вызов из
        # исходника будет отклонён общей проверкой имён.
        name = ast.Name("__forge_same_kind", ast.Load())
        call = ast.Call(name, [left, right], [])
        self.checks.update((name, call))
        result = ast.UnaryOp(ast.Not(), call) if isinstance(node.ops[0], ast.IsNot) else call
        return ast.fix_missing_locations(ast.copy_location(result, node))

    def visit_BinOp(self, node):
        # Границы целых задают степенью двойки. Произвольные степени
        # и показатели из входных данных по-прежнему недопустимы.
        if (isinstance(node.op, ast.Pow) and isinstance(node.left, ast.Constant)
                and type(node.left.value) is int and node.left.value == 2
                and isinstance(node.right, ast.Constant) and type(node.right.value) is int
                and 0 <= node.right.value <= 31):
            return ast.copy_location(ast.Constant(1 << node.right.value), node)
        return self.generic_visit(node)


def named_inputs(fn, count):
    """Только явные целочисленные параметры обычной функции верхнего уровня."""
    a = fn.args
    if (len(a.args) != count or a.posonlyargs or a.kwonlyargs or a.vararg or a.kwarg or a.defaults
            or fn.decorator_list or not isinstance(fn.returns, ast.Name) or fn.returns.id != "int"):
        return None
    names = [arg.arg for arg in a.args]
    if len(set(names)) == count and int_parameters(fn) == set(names):
        return names
    return None


def bind_named(fn, targets):
    # Перестановка допустима только для чтения двух входных переменных.
    # Вычисляемые аргументы могли бы зависеть от порядка вычисления.
    if len(fn.body) != 1 or not isinstance(fn.body[0], ast.Return):
        return
    expr = fn.body[0].value
    if not (isinstance(expr, ast.BinOp) and isinstance(expr.op, (ast.Sub, ast.Add, ast.Mult))
            and isinstance(expr.left, ast.Call) and expr.left.keywords):
        return
    call = expr.left
    inputs = named_inputs(fn, 3)
    if (not inputs or not isinstance(expr.right, ast.Name) or expr.right.id not in inputs
            or not isinstance(call.func, ast.Name) or call.func.id in inputs
            or call.args or len(call.keywords) != 2):
        return
    order = targets.get(call.func.id)
    values = {k.arg: k.value for k in call.keywords}
    if (not order or set(values) != set(order)
            or not all(isinstance(v, ast.Name) and v.id in inputs for v in values.values())):
        return
    # Снимок не изменяется. Обычная проверка тела и типов остаётся обязательной.
    call.args = [values[name] for name in order]
    call.keywords = []


def validate_body(fn, owner, classes, symbols):
    args = parameters(fn, arrays=owner is None)
    if owner and len(fn.body) == 1 and isinstance(fn.body[0], ast.AugAssign):
        step = fn.body[0]
        field = step.target
        if (not isinstance(step.op, (ast.Add, ast.Sub)) or not isinstance(field, ast.Attribute)
                or not isinstance(field.value, ast.Name) or field.value.id != "self"
                or field.attr not in classes[owner][2] or not isinstance(step.value, ast.Name)
                or step.value.id not in int_parameters(fn)):
            raise ValueError()
        return
    receivers = {"self": owner} if owner else {}
    for stmt in fn.body:
        if (isinstance(stmt, ast.Assign) and len(stmt.targets) == 1 and isinstance(stmt.targets[0], ast.Name)
                and isinstance(stmt.value, ast.Call) and isinstance(stmt.value.func, ast.Name)
                and stmt.value.func.id in classes):
            receivers[stmt.targets[0].id] = stmt.value.func.id
    syntax = (ast.Return, ast.Assign, ast.If, ast.IfExp, ast.Name, ast.Load, ast.Store,
              ast.UnaryOp, ast.Not, ast.USub, ast.BinOp, ast.Add, ast.Sub, ast.Mult,
              ast.FloorDiv, ast.Mod, ast.BoolOp, ast.And, ast.Or, ast.Compare, ast.Eq,
              ast.NotEq, ast.Lt, ast.LtE, ast.Gt, ast.GtE, ast.JoinedStr)
    arrays = {p.arg for p in fn.args.posonlyargs + fn.args.args if int_list(p.annotation)}
    loops = [stmt for stmt in fn.body if isinstance(stmt, ast.For)]
    if len(loops) > 1:
        raise ValueError()
    permitted = set()
    if owner is None:
        checks = ScalarChecks(fn, args, symbols, classes)
        for stmt in fn.body:
            checks.visit(stmt)
        if checks.checks and ("type" in symbols or "__forge_same_kind" in checks.bound):
            raise ValueError()
        permitted.update(checks.checks)
    for loop in loops:
        permitted.update((loop, loop_action(loop, arrays, receivers, args)))
    calls = set()
    seen = set(args)
    for stmt in fn.body:
        for node in ast.walk(stmt):
            if node in permitted:
                continue
            if isinstance(node, ast.Name):
                if node.id in arrays and (not loops or node is not loops[0].iter):
                    raise ValueError()
                if node.id.startswith("__"):
                    raise ValueError()
                if isinstance(node.ctx, ast.Store):
                    if node.id in receivers and (node.id in seen or node.id == "self"):
                        raise ValueError()
                    seen.add(node.id)
            if isinstance(node, syntax):
                continue
            if isinstance(node, ast.Constant) and type(node.value) in (str, bool, int):
                continue
            if isinstance(node, ast.FormattedValue) and node.conversion == -1 and node.format_spec is None:
                continue
            if isinstance(node, ast.Call) and not node.keywords:
                if isinstance(node.func, ast.Name) and node.func.id in symbols:
                    continue
                if isinstance(node.func, ast.Attribute):
                    value = node.func.value
                    target = None
                    if isinstance(value, ast.Name):
                        target = receivers.get(value.id)
                    elif isinstance(value, ast.Call) and isinstance(value.func, ast.Name):
                        target = value.func.id
                    if target in classes and node.func.attr in classes[target][0]:
                        calls.add(node.func)
                        continue
            if isinstance(node, ast.Attribute) and isinstance(node.ctx, ast.Load):
                if node in calls or (owner and isinstance(node.value, ast.Name) and node.value.id == "self"
                                     and node.attr in classes[owner][1]):
                    continue
            raise ValueError()


def python_project(program, tests):
    """Связываем только явные импорты из снимка. Модули с диска не загружаем."""
    modules, links, symbols, classes = {}, [], {}, {}
    for path, text in program.items():
        module = path[:-3].replace("/", ".")
        if module in modules or not all(p.isidentifier() for p in path[:-3].split("/")):
            raise ValueError()
        scope = {"__builtins__": {"__build_class__": __build_class__}, "__name__": module,
                 "str": str, "bool": bool, "int": int, "list": list,
                 "__forge_same_kind": same_kind, "__forge_length": checked_length,
                 "__forge_all_ints": all_ints}
        tree = ast.parse(text)
        modules[module] = scope, tree
        body = []
        for item in tree.body:
            if isinstance(item, ast.ImportFrom) and not item.level and item.module:
                for alias in item.names:
                    if alias.asname or alias.name == "*":
                        raise ValueError()
                    links.append((scope, item.module, alias.name))
                continue
            if (not isinstance(item, (ast.FunctionDef, ast.ClassDef)) or item.name.startswith("__")
                    or item.name in scope or item.name in symbols):
                raise ValueError()
            if isinstance(item, ast.ClassDef):
                classes[item.name] = class_shape(item)
            symbols[item.name] = scope
            body.append(item)
        tree.body = body
    targets = {fn.name: named_inputs(fn, 2) for _, tree in modules.values()
               for fn in tree.body if isinstance(fn, ast.FunctionDef)}
    for scope, tree in modules.values():
        for item in tree.body:
            if isinstance(item, ast.ClassDef):
                for fn in item.body:
                    if fn.name != "__init__":
                        validate_body(fn, item.name, classes, symbols)
            else:
                bind_named(item, targets)
                validate_body(item, None, classes, symbols)
    for scope, tree in modules.values():
        exec(compile(tree, "part.py", "exec"), scope)
        for item in tree.body:
            value = scope[item.name]
            if isinstance(item, ast.ClassDef):
                for fn in item.body:
                    setattr(value, fn.name, checked_inputs(fn, vars(value)[fn.name]))
            else:
                scope[item.name] = checked_inputs(item, value)
    for scope, module, name in links:
        if module not in modules or symbols.get(name) is not modules[module][0] or name in scope:
            raise ValueError()
        scope[name] = modules[module][0][name]
    return [symbols[name][name](*args) for name, args in tests]


def encode(value):
    if type(value) is list:
        if len(value) > 64 or any(type(n) is not int or not -(2**31) <= n < 2**31 for n in value):
            raise ValueError()
        return "a" + ",".join(map(str, value))
    if type(value) is int:
        return "i" + str(value)
    if type(value) is bool:
        return "t" if value else "f"
    return "s" + base64.b64encode(value.encode()).decode()


def decode(value):
    if value.startswith("i"):
        return int(value[1:])
    if value in ("t", "f"):
        return value == "t"
    if not value.startswith("s"):
        raise ValueError()
    return base64.b64decode(value[1:], validate=True).decode()


def run(job):
    if "program" in job:
        sources, tests = job["program"], job["tests"]
        if job["language"] == "python":
            return python_project(sources, tests)
        for i, source in enumerate(sources.values()):
            Path(f"/tmp/Part{i}.kt").write_text(source, encoding="utf-8")
        lines = ["<project>", str(len(sources))]
        lines.extend("\t".join([name, *map(encode, args)]) for name, args in tests)
    else:
        name, rows = job["name"], job["inputs"]
        if job["language"] == "python":
            tree = python_tree(job["source"], name)
            scope = {"__builtins__": {}, "str": str, "bool": bool}
            exec(compile(tree, "part.py", "exec"), scope)
            return [scope[name](*args) for args in rows]
        Path("/tmp/Part.kt").write_text(job["source"], encoding="utf-8")
        lines = [name] + ["\t".join(map(encode, args)) for args in rows]

    import ctypes
    Path("/tmp/args").write_text("\n".join(lines) + "\n", encoding="ascii")
    status = ctypes.CDLL("/model/mixed.so").run_mixed()
    if status:
        raise SystemExit(10 + status)
    return [decode(s) for s in Path("/tmp/result").read_text(encoding="ascii").splitlines()]


if __name__ == "__main__":
    try:
        # Единственный вход — файл, смонтированный штатной границей после установки печати.
        result = run(json.loads(Path("/model/steps.json").read_bytes()))
        if any(type(x) not in (str, bool, int) or type(x) is int and x.bit_length() > 32
               or isinstance(x, str) and len(x) > 1024 for x in result):
            raise ValueError()
        print(json.dumps(result), flush=True)
    except ValueError:
        raise SystemExit(12)
    except Exception:
        raise SystemExit(18)
