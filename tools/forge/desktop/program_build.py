"""L01/F29. Сборка небольшого консольного расчёта по открытым примерам."""

from collections import Counter
from functools import lru_cache
import io
from itertools import combinations, permutations, product
import json
import operator
import re
import zipfile

from integer_ops import int32
import mixed
import project


# Объявленные границы. В дереве до четырёх листьев, каждый вход ровно один раз.
# При |x| <= 100 даже произведение всех четырёх помещается в Int.
OPS = {"+": operator.add, "-": operator.sub, "*": operator.mul}
LIMIT = 100
LANGUAGES = ("python", "kotlin")


def valid_args(values, size):
    return (type(values) is list and len(values) == size
            and all(type(x) is int and abs(x) <= LIMIT for x in values))


def validate(job, answers):
    if (set(job) != {"mode", "project", "inputs", "output", "examples", "control"}
            or job["output"] != "integer" or type(job["project"]) is not str
            or not re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]{0,47}", job["project"])):
        raise ValueError("Нужен заказ целочисленной программы")
    labels = job["inputs"]
    if (type(labels) is not list or len(labels) not in (3, 4)
            or not all(type(label) is str and re.fullmatch(r"[a-zA-Z][a-zA-Z0-9_]{0,31}", label)
                       for label in labels) or len(set(labels)) != len(labels)):
        raise ValueError("Нужны три или четыре разных имени входов")
    seen = set()
    for rows, minimum in ((job["examples"], 1), (job["control"], 1), (answers, 0)):
        if type(rows) is not list or not minimum <= len(rows) <= 16:
            raise ValueError("Размер набора")
        for row in rows:
            if (type(row) is not list or len(row) != 2 or not valid_args(row[0], len(labels))
                    or not int32(row[1]) or tuple(row[0]) in seen):
                raise ValueError("Некорректный или повторный пример")
            seen.add(tuple(row[0]))


def value(tree, args):
    if type(tree) is int:
        return args[tree]
    op, left, right = tree
    return OPS[op](value(left, args), value(right, args))


@lru_cache(maxsize=2)
def rules(size):
    # Доска от входа строит подвыражения из непересекающихся наборов.
    # У каждого многочлена степень по каждой переменной не выше единицы.
    # Значения на всех вершинах 0/1 однозначно задают такой многочлен.
    if size not in (3, 4):
        raise ValueError("Размер программы")
    vertices = list(product((0, 1), repeat=size))
    parts = {frozenset([i]): {tuple(v[i] for v in vertices): i} for i in range(size)}
    for count in range(2, size+1):
        for indices in combinations(range(size), count):
            keys = frozenset(indices)
            options = parts[keys] = {}
            for n in range(count-1, 0, -1):
                for first in combinations(indices, n):
                    for left, a in parts[frozenset(first)].items():
                        for right, b in parts[keys.difference(first)].items():
                            for op, fn in OPS.items():
                                options.setdefault(tuple(map(fn, left, right)), (op, a, b))
    return tuple(parts[frozenset(range(size))].values())


def fits(tree, args, goal):
    # Встречная проверка от цели к первому входу. Умножение на ноль
    # снимает ограничение с другой стороны только при нулевой цели.
    while type(tree) is not int:
        op, tree, right = tree
        known = value(right, args)
        if op == "+":
            goal -= known
        elif op == "-":
            goal += known
        elif not known:
            return goal == 0
        else:
            goal, rest = divmod(goal, known)
            if rest:
                return False
    return args[tree] == goal


def infer(size, examples):
    matches = [t for t in rules(size) if all(fits(t, x, y) for x, y in examples)]
    if not matches:
        return dict(status="stopped", reason="no_rule")
    if len(matches) == 1:
        return matches[0]
    # Сначала минимизируем худший остаток. При равенстве выбираем
    # меньшее число пар, которые ответ всё ещё не сможет различить.
    probes = [*product((0, 1), repeat=size), *permutations((2, 3, 5, 7)[:size])]
    best = None
    for args in probes:
        groups = Counter(value(t, args) for t in matches)
        if len(groups) > 1:
            score = max(groups.values()), sum(n*n for n in groups.values()), args
            if best is None or score < best:
                best = score
    # Разные правила различимы хотя бы на одной вершине.
    if best is None:
        raise ValueError("Не удалось разделить правила")
    return dict(status="stopped", reason="needs_example",
                question=dict(inputs=list(best[2]), output="integer", variants=len(matches), worst=best[0]))


def sources(tree, size, language):
    # В исходники попадают только позиции, операции из OPS и постоянные имена.
    python = language == "python"
    variables = "abcd"[:size]
    parts = {}

    def step(node):
        if type(node) is int:
            return variables[node]
        op, left, right = node
        a, b = step(left), step(right)
        name = {"+": "add", "-": "subtract", "*": "multiply"}[op]
        parts[name] = (f"def {name}(x: int, y: int) -> int: return x {op} y" if python else
                       f"fun {name}(x: Int, y: Int): Int = x {op} y")
        return f"{name}({a}, {b})"

    expression = step(tree)
    params = ", ".join(f"{k}: int" if python else f"{k}: Int" for k in variables)
    if python:
        imports = ", ".join(parts)
        main = f"from parts import {imports}\n\ndef calculate({params}) -> int:\n    return {expression}\n"
        return {"parts.py": "\n".join(parts.values())+"\n", "calculation.py": main}
    return {"Parts.kt": "\n".join(parts.values())+"\n",
            "Calculation.kt": f"fun calculate({params}): Int = {expression}\n"}


def launchers(size):
    pattern = "-?(0|[1-9][0-9]{0,2})"
    error = f"Нужно {size} целых числа от -{LIMIT} до {LIMIT}"
    args = ", ".join(f"values[{i}]" for i in range(size))
    return {"python/main.py": f'''import re
import sys
from calculation import calculate

if __name__ == "__main__":
    args = sys.argv[1:]
    if len(args) != {size} or not all(re.fullmatch("{pattern}", x) and abs(int(x)) <= {LIMIT} for x in args):
        sys.exit("{error}")
    print(calculate(*map(int, args)))
''', "kotlin/Main.kt": f'''fun main(args: Array<String>) {{
    val number = Regex("{pattern}")
    if (args.size != {size} || !args.all {{ number.matches(it) && it.toInt() in -{LIMIT}..{LIMIT} }}) {{
        System.err.println("{error}")
        kotlin.system.exitProcess(1)
    }}
    val values = args.map {{ it.toInt() }}
    println(calculate({args}))
}}
'''}


def formula(tree, labels):
    if type(tree) is int:
        return labels[tree]
    op, a, b = tree
    return f"({formula(a, labels)} {op} {formula(b, labels)})"


def package(job, examples, programs, scores, tree):
    files = launchers(len(job["inputs"]))
    for language, program in programs.items():
        files.update({language+"/"+k: v for k, v in program.items()})
    name = job["project"]
    manifest = dict(project=name, languages=list(LANGUAGES), files=sorted(files))
    paths = project.selection(json.dumps(manifest).encode())[1]
    revision = project.describe(name, paths, {k: v.encode() for k,v in files.items()})[1]
    receipt = dict(status="passed", revision=revision, checked="calculate", **scores)
    inputs, result = examples[0]
    args = " ".join(map(str, inputs))
    files["README.txt"] = (f"{name}\nПорядок аргументов — {', '.join(job['inputs'])}.\n"
                           f"Расчёт — {formula(tree, job['inputs'])}.\n"
                           f"Целые числа от -{LIMIT} до {LIMIT} без ведущих нулей.\n"
                           f"python3 python/main.py {args}\n"
                           f"kotlinc kotlin/*.kt -include-runtime -d app.jar\njava -jar app.jar {args}\n"
                           f"Ожидаемый результат — {result}.\n"
                           "В Sandbox проверены функции расчёта. Ввод из терминала проверяется отдельно.\n")
    files["project.json"] = json.dumps(manifest)
    files["examples.json"] = json.dumps(dict(inputs=job["inputs"], examples=examples))
    files["receipt.json"] = json.dumps(receipt)
    stream = io.BytesIO()
    with zipfile.ZipFile(stream, "w", compression=zipfile.ZIP_DEFLATED) as z:
        for path, content in files.items():
            z.writestr(path, content.encode())
    return receipt, stream.getvalue()


def evaluate(stand, job, answers):
    from repair_project import observe
    validate(job, answers)
    examples = job["examples"] + answers
    size = len(job["inputs"])
    tree = infer(size, examples)
    if isinstance(tree, dict):
        return tree, None
    programs = {lang: sources(tree, size, lang) for lang in LANGUAGES}
    boundary = mixed.checked_boundary(stand)
    if boundary is None:
        return dict(status="blocked"), None
    scores = {}
    for group, rows in (("open", examples), ("control", job["control"])):
        suite = [["calculate", x, y] for x, y in rows]
        counts = scores[group] = dict(total=len(rows))
        for lang, files in programs.items():
            result = observe(boundary, lang, {k: v.encode() for k, v in files.items()}, suite)
            if isinstance(result, dict):
                return result, None
            counts[lang] = sum(int32(v) and v == y for v, (_, y) in zip(result, rows, strict=True))
        if any(counts[lang] != len(rows) for lang in LANGUAGES):
            return dict(status="mismatch", **scores), None
    return package(job, examples, programs, scores, tree)
