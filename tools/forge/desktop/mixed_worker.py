"""Доверенный обработчик одной функции. Входы без эталонов, пути фиксированы Sandbox."""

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


def encode(value):
    if type(value) is bool:
        return "t" if value else "f"
    return "s" + base64.b64encode(value.encode()).decode()


def decode(value):
    if value in ("t", "f"):
        return value == "t"
    if not value.startswith("s"):
        raise ValueError()
    return base64.b64decode(value[1:], validate=True).decode()


def run(job):
    name, rows = job["name"], job["inputs"]
    if job["language"] == "python":
        tree = python_tree(job["source"], name)
        scope = {"__builtins__": {}, "str": str, "bool": bool}
        exec(compile(tree, "part.py", "exec"), scope)
        return [scope[name](*args) for args in rows]

    import ctypes
    Path("/tmp/Part.kt").write_text(job["source"], encoding="utf-8")
    lines = [name] + ["\t".join(map(encode, args)) for args in rows]
    Path("/tmp/args").write_text("\n".join(lines) + "\n", encoding="ascii")
    status = ctypes.CDLL("/model/mixed.so").run_mixed()
    if status:
        raise SystemExit(10 + status)
    return [decode(s) for s in Path("/tmp/result").read_text(encoding="ascii").splitlines()]


if __name__ == "__main__":
    try:
        # Единственный вход — файл, смонтированный штатной границей после установки печати.
        result = run(json.loads(Path("/model/steps.json").read_bytes()))
        if any(type(x) not in (str, bool) or isinstance(x, str) and len(x) > 1024 for x in result):
            raise ValueError()
        print(json.dumps(result), flush=True)
    except ValueError:
        raise SystemExit(12)
    except Exception:
        raise SystemExit(18)
