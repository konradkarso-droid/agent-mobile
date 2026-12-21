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


def python_project(program, tests):
    """Связываем только явные импорты из снимка. Модули с диска не загружаем."""
    modules, links, functions = {}, [], {}
    syntax = (ast.Return, ast.Assign, ast.If, ast.IfExp, ast.Name, ast.Load, ast.Store,
              ast.UnaryOp, ast.Not, ast.USub, ast.BinOp, ast.Add, ast.Sub, ast.Mult,
              ast.FloorDiv, ast.Mod, ast.BoolOp, ast.And, ast.Or, ast.Compare, ast.Eq,
              ast.NotEq, ast.Lt, ast.LtE, ast.Gt, ast.GtE, ast.JoinedStr)
    for path, text in program.items():
        module = path[:-3].replace("/", ".")
        if module in modules or not all(p.isidentifier() for p in path[:-3].split("/")):
            raise ValueError()
        scope = {"__builtins__": {}, "str": str, "bool": bool, "int": int}
        modules[module] = scope
        tree = ast.parse(text)
        body = []
        for fn in tree.body:
            if isinstance(fn, ast.ImportFrom) and not fn.level and fn.module:
                for alias in fn.names:
                    if alias.asname or alias.name == "*":
                        raise ValueError()
                    links.append((scope, fn.module, alias.name))
                continue
            if not isinstance(fn, ast.FunctionDef):
                raise ValueError()
            a = fn.args
            if (fn.name in scope or fn.name in functions or fn.decorator_list
                    or getattr(fn, "type_params", None) or a.defaults or a.kwonlyargs or a.vararg or a.kwarg):
                raise ValueError()
            for t in [p.annotation for p in a.posonlyargs + a.args] + [fn.returns]:
                if t is not None and not (isinstance(t, ast.Name) and t.id in {"str", "bool", "int"}):
                    raise ValueError()
            for stmt in fn.body:
                for node in ast.walk(stmt):
                    if isinstance(node, syntax):
                        continue
                    if isinstance(node, ast.Constant) and type(node.value) in (str, bool, int):
                        continue
                    if isinstance(node, ast.FormattedValue) and node.conversion == -1 and node.format_spec is None:
                        continue
                    if isinstance(node, ast.Call) and isinstance(node.func, ast.Name) and not node.keywords:
                        continue
                    raise ValueError()
            functions[fn.name] = scope
            body.append(fn)
        tree.body = body
        exec(compile(tree, "part.py", "exec"), scope)
    for scope, module, name in links:
        if module not in modules or functions.get(name) is not modules[module] or name in scope:
            raise ValueError()
        scope[name] = modules[module][name]
    return [functions[name][name](*args) for name, args in tests]


def encode(value):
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
