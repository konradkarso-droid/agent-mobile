"""Имена и явные параметры из дерева Python. Не импортирует модули проекта."""

import ast
import base64
import resource
import sys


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
        functions = [node for node in ast.walk(tree)
                     if isinstance(node, (ast.FunctionDef, ast.AsyncFunctionDef))]
        print(f"0\t{len(functions)}")
        for fn in sorted(functions, key=lambda x: (x.lineno, x.col_offset)):
            args = fn.args
            count = (len(args.posonlyargs) + len(args.args) + len(args.kwonlyargs)
                     + int(args.vararg is not None) + int(args.kwarg is not None))
            name = base64.b64encode(fn.name.encode()).decode("ascii")
            print(f"{fn.lineno}\t{count}\t{name}")


if __name__ == "__main__":
    main()
