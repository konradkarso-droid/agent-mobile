"""Имена и явные параметры из дерева Python. Не импортирует модули проекта."""

import ast
import base64
import resource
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


def main():
    # Объявленный предел для разбора одного снимка в отдельном процессе.
    resource.setrlimit(resource.RLIMIT_AS, (256 << 20, 256 << 20))
    for line in sys.stdin.buffer:
        source = base64.b64decode(line.rstrip(), validate=True).decode("utf-8-sig")
        try:
            tree = ast.parse(source)
        except SyntaxError:
            print("1\t0")
            continue
        module = set(tree.body)
        functions = [node for node in ast.walk(tree)
                     if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))]
        print(f"0\t{len(functions)}")
        for fn in sorted(functions, key=lambda x: (x.lineno, x.col_offset)):
            args = fn.args
            count = (len(args.posonlyargs) + len(args.args) + len(args.kwonlyargs)
                     + int(args.vararg is not None) + int(args.kwarg is not None))
            name = base64.b64encode(fn.name.encode()).decode("ascii")
            print(f"{fn.lineno}\t{count}\t{name}\t{signature(fn, module)}")


if __name__ == "__main__":
    main()
