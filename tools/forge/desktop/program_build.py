"""L01/F29. Сборка небольшого консольного расчёта по открытым примерам."""

from collections import Counter
from dataclasses import dataclass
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


# Объявленные границы. До четырёх листьев, каждый вход не более одного раза.
# При |x| <= 100 даже произведение всех четырёх помещается в Int.
OPS = {"+": operator.add, "-": operator.sub, "*": operator.mul}
COMPARE = {"<": operator.lt, "<=": operator.le, ">": operator.gt, ">=": operator.ge}
GAPS = {-1: "below", 0: "equal", 1: "above"}
LIMIT = 100
LANGUAGES = ("python", "kotlin")


def valid_args(values, size):
    return (type(values) is list and len(values) == size
            and all(type(x) is int and abs(x) <= LIMIT for x in values))


def validate(job, answers):
    if (type(job.get("conditional", False)) is not bool
            or set(job) - {"conditional"} != {"mode", "project", "inputs", "output", "examples", "control"}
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


@dataclass(frozen=True)
class Branch:
    base: int | tuple
    threshold: int
    adjustment: int
    op: str
    comparison: str

    def select(self, args):
        if COMPARE[self.comparison](value(self.base, args), args[self.threshold]):
            return self.op, self.base, self.adjustment
        return self.base

    def informative(self, args):
        base = value(self.base, args)
        return OPS[self.op](base, args[self.adjustment]) != base


def value(tree, args):
    if isinstance(tree, Branch):
        tree = tree.select(args)
    if type(tree) is int:
        return args[tree]
    op, left, right = tree
    return OPS[op](value(left, args), value(right, args))


@lru_cache(maxsize=2)
def arithmetic_parts(size):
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
    return {keys: tuple(options.values()) for keys, options in parts.items()}


@lru_cache(maxsize=4)
def rules(size, conditional=False):
    parts = arithmetic_parts(size)
    indices = frozenset(range(size))
    if not conditional:
        return parts[indices]
    # Оба исхода развилки сами по себе остаются кандидатами. Вершины
    # 0/1 различают многочлены, но склеивать по ним условия нельзя.
    plain = tuple(t for group in parts.values() for t in group)
    branches = (Branch(base, limit, change, op, cmp)
                for limit, change in permutations(range(size), 2)
                for base in parts[indices - {limit, change}]
                for op in OPS for cmp in COMPARE)
    return plain + tuple(branches)


def fits(tree, args, goal):
    # Встречная проверка от цели к первому входу. Умножение на ноль
    # снимает ограничение с другой стороны только при нулевой цели.
    if isinstance(tree, Branch):
        # Проверяем границу независимо от прямого выбора Branch.select.
        gap = value(tree.base, args) - args[tree.threshold]
        adjust = (tree.comparison in ("<", "<=") if gap < 0 else
                  tree.comparison in (">", ">=") if gap > 0 else
                  tree.comparison in ("<=", ">="))
        tree = (tree.op, tree.base, tree.adjustment) if adjust else tree.base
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


def nearby(tree, size, examples, gap):
    # Меняем только порог. Нулевая доплата или множитель 1 скроют ошибку.
    for args in [x for x, _ in examples] + [[2, 3, 5, 7][:size]]:
        limit = value(tree.base, args) - gap
        if abs(limit) <= LIMIT and tree.informative(args):
            probe = list(args)
            probe[tree.threshold] = limit
            return tuple(probe)
    raise ValueError("Нет точки для проверки границы")


def witnesses(tree, examples):
    seen = {}
    for index, (args, _) in enumerate(examples, 1):
        gap = value(tree.base, args) - args[tree.threshold]
        if gap in GAPS and tree.informative(args):
            seen.setdefault(GAPS[gap], index)
    return seen


def reconcile(size, examples, conditional):
    """А считает от входа, Б проверяет от цели. Только открытые строки."""
    def agrees(tree, row):
        args, wanted = examples[row]
        forward = value(tree, args) == wanted
        if forward != fits(tree, args, wanted):
            return None
        return forward

    rejected = []
    matches = []
    for tree in rules(size, conditional):
        for row in range(len(examples)):
            result = agrees(tree, row)
            if result is None:
                return dict(status="stopped", reason="board_disagreement", row=row + 1)
            if not result:
                rejected.append((tree, row))
                break
        else:
            matches.append(tree)
    if matches:
        return matches

    # Тупик. Проверяем предположение, что достаточно уточнить одну строку.
    # До первого отказа обе доски уже согласны. Второй отказ исключает
    # эту гипотезу. Нельзя удалять пример или назначать ответ за владельца.
    revisions = Counter()
    for tree, first in rejected:
        for row in range(first + 1, len(examples)):
            result = agrees(tree, row)
            if result is None:
                return dict(status="stopped", reason="board_disagreement", row=row + 1)
            if not result:
                break
        else:
            revisions[first + 1] += 1
    return dict(status="stopped", reason="no_rule",
                review=[dict(row=i, variants=count) for i, count in sorted(revisions.items())])


def replan(matches, examples, probes, best):
    """Можно ли тем же вопросом закрыть ещё и недостающую проверку порога?"""
    missing = {}
    for i, tree in enumerate(matches):
        if isinstance(tree, Branch):
            seen = witnesses(tree, examples)
            missing[i] = {gap for gap, name in GAPS.items() if name not in seen}
    if not any(missing.values()):
        return best
    def covered(args):
        return {i for i, gaps in missing.items() if gaps and matches[i].informative(args)
                and value(matches[i].base, args) - args[matches[i].threshold] in gaps}

    previous = tuple(value(t, best[-1]) for t in matches)
    required = covered(best[-1])
    winner = best
    gain = 0
    for args, priority in probes.items():
        extra = covered(args)
        if not required < extra or len(extra) - len(required) < gain:
            continue
        # Каждый новый ответ однозначно восстанавливает прежнее разделение.
        # Нельзя склеить даже одну уже различимую пару ради удобной границы.
        old = {}
        outputs = [value(t, args) for t in matches]
        if any(old.setdefault(new, prev) != prev for new, prev in zip(outputs, previous, strict=True)):
            continue
        groups = Counter(outputs)
        score = max(groups.values()), sum(n*n for n in groups.values()), priority, args
        if len(extra) - len(required) > gain or score < winner:
            winner, gain = score, len(extra) - len(required)
    return winner


def infer(size, examples, conditional=False, *, revisit=True):
    matches = reconcile(size, examples, conditional)
    if isinstance(matches, dict):
        return matches
    if len(matches) == 1:
        tree = matches[0]
        if isinstance(tree, Branch):
            seen = witnesses(tree, examples)
            for gap in (0, -1, 1):
                if GAPS[gap] not in seen:
                    args = nearby(tree, size, examples, gap)
                    return dict(status="stopped", reason="needs_example",
                                question=dict(inputs=list(args), output="integer", variants=1,
                                              worst=1, purpose="boundary", gap=gap))
        return tree
    # Сначала минимизируем худший остаток. При равенстве выбираем
    # меньшее число пар, которые ответ всё ещё не сможет различить.
    probes = {}
    for tree in matches:
        if isinstance(tree, Branch):
            for gap in (0, -1, 1):
                probes.setdefault(nearby(tree, size, examples, gap), 0)
    for args in [*product((0, 1), repeat=size), *permutations((2, 3, 5, 7)[:size])]:
        probes.setdefault(args, 1)
    best = None
    for args, priority in probes.items():
        groups = Counter(value(t, args) for t in matches)
        if len(groups) > 1:
            score = max(groups.values()), sum(n*n for n in groups.values()), priority, args
            if best is None or score < best:
                best = score
    if best is None:
        return dict(status="stopped", reason="indistinguishable")
    if conditional and revisit:
        best = replan(matches, examples, probes, best)
    return dict(status="stopped", reason="needs_example",
                question=dict(inputs=list(best[-1]), output="integer", variants=len(matches), worst=best[0]))


def sources(tree, size, language):
    # В исходники попадают только позиции, операции из OPS и постоянные имена.
    python = language == "python"
    variables = "abcd"[:size]
    parts = {}

    def step(node):
        if type(node) is int:
            return variables[node]
        op, left, right = node
        return operation(op, step(left), step(right))

    def operation(op, a, b):
        name = {"+": "add", "-": "subtract", "*": "multiply"}[op]
        parts[name] = (f"def {name}(x: int, y: int) -> int: return x {op} y" if python else
                       f"fun {name}(x: Int, y: Int): Int = x {op} y")
        return f"{name}({a}, {b})"

    params = ", ".join(f"{k}: int" if python else f"{k}: Int" for k in variables)
    if isinstance(tree, Branch):
        base = step(tree.base)
        condition = f"base {tree.comparison} {variables[tree.threshold]}"
        changed = operation(tree.op, "base", variables[tree.adjustment])
        body = (f"\n    base = {base}\n    return {changed} if {condition} else base" if python else
                f" {{\n    val base = {base}\n    return if ({condition}) {changed} else base\n}}")
    else:
        expression = step(tree)
        if not parts:
            parts["identity"] = ("def identity(x: int) -> int: return x" if python else
                                 "fun identity(x: Int): Int = x")
            expression = f"identity({expression})"
        body = f"\n    return {expression}" if python else f" = {expression}"
    helpers = "\n".join(parts.values())+"\n"
    if python:
        imports = ", ".join(parts)
        main = f"from parts import {imports}\n\ndef calculate({params}) -> int:{body}\n"
        return {"parts.py": helpers, "calculation.py": main}
    return {"Parts.kt": helpers, "Calculation.kt": f"fun calculate({params}): Int{body}\n"}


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
    if isinstance(tree, Branch):
        base = formula(tree.base, labels)
        return (f"если {base} {tree.comparison} {labels[tree.threshold]}, "
                f"то {base} {tree.op} {labels[tree.adjustment]}, иначе {base}")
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
    tree = infer(size, examples, job.get("conditional", False))
    if isinstance(tree, dict):
        return tree, None
    programs = {lang: sources(tree, size, lang) for lang in LANGUAGES}
    try:
        boundary = mixed.checked_boundary(stand)
    except FileNotFoundError:
        # Стенд ещё не установлен. Запуск без проверенной границы запрещён.
        boundary = None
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
    if job.get("conditional"):
        scores["conditional"] = isinstance(tree, Branch)
        if isinstance(tree, Branch):
            scores["boundary"] = witnesses(tree, examples)
    return package(job, examples, programs, scores, tree)
