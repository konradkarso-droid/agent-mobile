"""P06. Гипотезы о границах разделов по полному графу прямых вызовов.
Стенд не исполняет исходники, не изменяет план и не запрашивает ответы.
"""
from collections import Counter, deque
from dataclasses import dataclass
from itertools import groupby
import json
from random import Random

import project
import repair_project as repair
import transition_window as window


def analyze(language, sources):
    # F33 отвергает неполный граф, циклы, неизвестные и неоднозначные вызовы.
    functions, _ = repair.analyze(language, sources, [])
    graph = {name: set() for name in functions}
    for name, (_, fn) in functions.items():
        for call in repair.calls(fn):
            if call in functions:
                graph[name].add(call)
            elif language == "python" and call + ".__init__" in functions:
                # Разборщик видит вызов класса и отдельное объявление конструктора.
                graph[name].add(call + ".__init__")
    return graph



@dataclass(frozen=True)
class Sections:
    components: frozenset
    cuts: frozenset
    uncertain: frozenset


def bridges(neighbors):
    """Мосты в неориентированном графе. Обход без рекурсии."""
    seen, low, result = {}, {}, set()
    for start in neighbors:
        if start in seen:
            continue
        seen[start] = low[start] = len(seen)
        stack = [(start, None, iter(neighbors[start]))]
        while stack:
            node, parent, children = stack[-1]
            child = next(children, None)
            if child is None:
                stack.pop()
                if parent is not None:
                    low[parent] = min(low[parent], low[node])
                    if low[node] > seen[parent]:
                        result.add(frozenset((parent, node)))
            elif child not in seen:
                seen[child] = low[child] = len(seen)
                stack.append((child, node, iter(neighbors[child])))
            elif child != parent:
                low[node] = min(low[node], seen[child])
    return result


def detect(graph):
    """На входе только функции и вызовы. Файлы, порядок, номера строк,
    образцы ответов и ожидаемая длина разделов не нужны."""
    if None in graph:
        raise ValueError("Нет имени функции")
    neighbors = {name: set() for name in graph}
    indegree = Counter()
    for caller, targets in graph.items():
        for target in targets:
            if target not in graph or target is None:
                raise ValueError("Неизвестный вызов")
            neighbors[caller].add(target)
            neighbors[target].add(caller)
            indegree[target] += 1
    order = [n for n in graph if indegree[n] == 0]
    for node in order:
        for target in graph[node]:
            indegree[target] -= 1
            if not indegree[target]:
                order.append(target)
    if len(order) != len(graph):
        raise ValueError("Цикл вызовов")

    remaining = set(graph)
    components = set()
    while remaining:
        group = [remaining.pop()]
        for node in group:
            fresh = neighbors[node] & remaining
            remaining.difference_update(fresh)
            group.extend(fresh)
        components.add(frozenset(group))

    # Убираем концевые ветви. Уцелевший мост должен связывать две
    # области с альтернативными путями, а не просто вести в один лист.
    leaves = deque(n for n, edges in neighbors.items() if len(edges) < 2)
    while leaves:
        node = leaves.popleft()
        for other in neighbors.pop(node):
            neighbors[other].remove(node)
            if len(neighbors[other]) == 1:
                leaves.append(other)
    links = bridges(neighbors)
    core = {u for u in neighbors if any(frozenset((u, v)) not in links for v in neighbors[u])}
    directed = {(u, v) if v in graph[u] else (v, u) for u, v in links}
    incoming = Counter(v for _, v in directed)
    # Несколько мостов подряд оставляют интервал. Не выбираем край
    # по имени и не делим общую зависимость между несколькими владельцами.
    cuts = {(u, v) for u, v in directed if u in core and v in core and incoming[v] == 1}
    return Sections(frozenset(components), frozenset(cuts), frozenset(directed - cuts))


def fixtures():
    report = {}
    for name in ("expenses", "ledger", "shipping"):
        for lang in ("python", "kotlin"):
            manifest = project.HERE / name / lang / "project.json"
            _, _, sources, _ = project.read_snapshot(manifest, language=lang)
            found = detect(analyze(lang, sources))
            report[name + "/" + lang] = dict(groups=sorted(sorted(c) for c in found.components),
                                            cuts=sorted(found.cuts), uncertain=sorted(found.uncertain))
    return report


def lengths(rng):
    sizes = [4, 5, 6, 6, 7, 8, 8, 9, 10, 10, 11, 12]
    rng.shuffle(sizes)
    return sizes


def profile(rng, mode, sizes=None):
    """Модель цепочки из 12 разделов разного размера. Ответы для
    оценки доступны только генератору, границы ищутся по вызовам."""
    if sizes is None:
        sizes = lengths(rng)
    graph = {i: {i - 1} if i else set() for i in range(sum(sizes))}
    truth = set()
    start = 0
    for size in sizes:
        end = start + size - 1
        if start:
            truth.add(start)
        if mode == "clean":
            graph[end].add(start)
        elif mode == "mixed":
            # Обёртки на стыках, две подзадачи внутри одного раздела
            # и прямой вызов в обход границы — разные источники ошибок.
            if size >= 6 and rng.random() < 0.25:
                mid = start + size // 2
                graph[mid - 1].add(start)
                graph[end].add(mid)
            else:
                graph[end].add(start + int(rng.random() < 0.25))
            if start and rng.random() < 0.25:
                graph[end].add(start - 2)
        elif mode == "irregular":
            # Обходы произвольной длины внутри раздела и через его границу.
            for _ in range(rng.randint(1, size // 2)):
                target = rng.randint(start, end - 2)
                graph[rng.randint(target + 2, end)].add(target)
            if start and rng.random() < 0.25:
                graph[rng.randint(start + 1, end)].add(start - rng.randint(1, 4))
        elif mode != "line":
            raise ValueError("Неизвестная структура")
        start = end + 1
    return graph, truth


def source(graph, language):
    """Короткая проверка переноса рёбер через AST и PSI. Синтаксические
    примеры не исполняются и не используются как ответы расчёта."""
    lines = []
    for node, targets in graph.items():
        expr = " + ".join(f"f{i}(x)" for i in sorted(targets)) or "x"
        if language == "kotlin":
            lines.append(f"fun f{node}(x: Int): Int = {expr}")
        else:
            lines.append(f"def f{node}(x: int) -> int: return {expr}")
    return {"Chain." + ("kt" if language == "kotlin" else "py"): "\n".join(lines).encode()}


def pipeline(graph):
    """Лишь в модели расчёта номер операции известен вне разбиения."""
    found = detect(graph)
    if any(u != v + 1 for u, v in found.cuts):
        raise ValueError("Граница не является соседней парой расчёта")
    return {u for u, _ in found.cuts}, {u for u, v in found.uncertain if u == v + 1}


def measure(count=64):
    report = {}
    geometry, inputs = Random(1349), Random(10377)
    for run in range(count):
        amounts, balances, signs = window.example(inputs, 96)
        n = len(amounts)
        order = list(range(n))
        inputs.shuffle(order)
        for mode in ("clean", "mixed", "line"):
            graph, truth = profile(geometry, mode)
            proposed, uncertain = pipeline(graph)
            stats = report.setdefault(mode, Counter())
            stats.update(actual=len(truth), found=len(proposed), correct=len(proposed & truth),
                         missed=len(truth - proposed - uncertain), ambiguous=len(uncertain & truth),
                         wrong=len(proposed - truth), regular_hits=len(truth & set(range(8, n, 8))))
            # При равном числе дополнительных открытых примеров сравниваем
            # те же операции и тот же порядок. Ни один итог не выводится из ребра.
            k = len(proposed)
            regular = {round(i * n / (k + 1)) for i in range(1, k + 1)}
            for label, positions in (("none", set()), ("cuts", proposed), ("even", regular)):
                public = tuple(x if i in (0, n) or i in positions else None
                               for i, x in enumerate(balances))
                totals = window.trial(window.Spec(amounts, public), order, signs.__getitem__, run % 4)
                stats[label] += totals["rare_four"]
                stats[label + "_frequent"] += totals["all_four"]
    return report


def single_match(points, uncertain):
    # Непрерывная полоса на линейной шкале операций. Ничья не даёт
    # основания выбрать один из нескольких предложенных стыков.
    matches = set()
    for _, run in groupby(enumerate(sorted(uncertain)), lambda pair: pair[1] - pair[0]):
        inside = points.intersection(pos for _, pos in run)
        if len(inside) == 1:
            matches.update(inside)
    return matches


def agree(a, b):
    """Только для двух уже сопоставленных по операциям цепочек.
    Совпадение точной гипотезы с интервалом отмечаем отдельно."""
    first, maybe_first = a
    second, maybe_second = b
    exact = first & second
    partial = single_match(first, maybe_second) | single_match(second, maybe_first)
    return exact, partial


def paired(mode, count=128):
    # Один порядок операций, общая разметка для подсчёта и две независимо
    # сгенерированные структуры. Повтор первого графа — контроль зависимости.
    rng = Random(50137 if mode == "mixed" else 9041)
    report = {}
    for _ in range(count):
        sizes = lengths(rng) if mode == "mixed" else [rng.randint(4, 18) for _ in range(12)]
        left, truth = profile(rng, mode, sizes)
        right, _ = profile(rng, mode, sizes)
        a, b = pipeline(left), pipeline(right)
        exact, partial = agree(a, b)
        for label, proposed in (("one", a[0]), ("copy", agree(a, a)[0]),
                                ("both", exact), ("with_interval", exact | partial),
                                ("any_match", exact | (a[0] & b[1]) | (b[0] & a[1]))):
            stats = report.setdefault(label, Counter())
            stats.update(correct=len(proposed & truth), wrong=len(proposed - truth),
                         missed=len(truth - proposed))
    return report


if __name__ == "__main__":
    print(json.dumps({"fixtures": fixtures(), "study": measure(),
                      "paired": paired("mixed"), "irregular": paired("irregular")}, indent=2))
