"""P06. Вложенные разделы и встречная проверка гипотез на стенде.
Позиции двух реализаций уже сопоставлены. Метки генератора видит только
калибровка и окончательный подсчёт. Рабочая очередь и код не меняются.
"""
from collections import Counter, defaultdict
from dataclasses import dataclass
import json
from random import Random

import dependency_sections as ds

# Условия опыта. Дистанция в операциях, число учебных наблюдений,
# цена ложного предложения в единицах одного пропуска и лимит вопросов.
LOCAL = 12
MIN_CASES = 12
COST = 4
STRICT_COST = 19
BUDGET = 8
RESERVE = 2


@dataclass(frozen=True)
class Reading:
    task: str
    origin: str
    revision: int
    level: str
    marks: tuple
    points: frozenset
    intervals: frozenset
    links: tuple
    spans: tuple


def read(graph, task, origin, revision, level, *, spans=None):
    if (not task.strip() or not origin.strip() or type(revision) is not int or revision < 0
            or level not in ("whole", "local") or not graph
            or set(graph) != set(range(len(graph))) or any(
                (i and i - 1 not in targets) or any(t < 0 or t >= i for t in targets)
                for i, targets in graph.items())):
        raise ValueError("Нужна сопоставленная цепочка с источником")
    if spans is None:
        spans = () if level == "whole" else (LOCAL,) * len(graph)
    elif (level != "local" or type(spans) is not tuple or len(spans) != len(graph)
          or any(type(d) is not int or d < 1 for d in spans)):
        raise ValueError("Нужен масштаб для каждой операции локального прохода")
    selected = {i: {j for j in edges if level == "whole" or i - j <= spans[i]}
                for i, edges in graph.items()}
    points, intervals = ds.pipeline(selected)
    # Отдельно видим прямой вызов в обход стыка. Отсутствие точки
    # на необозначенном хвосте цепочки само по себе ничего не опровергает.
    changes = [0] * len(graph)
    for i, edges in selected.items():
        for j in edges:
            if j < i - 1:
                changes[j + 1] += 1
                if i + 1 < len(graph):
                    changes[i + 1] -= 1
    marks = []
    active = 0
    for pos, delta in enumerate(changes):
        active += delta
        marks.append("point" if pos in points else "band" if pos in intervals
                     else "many" if active >= 2 else "bypass" if active else "unknown")
    links = tuple(frozenset(selected[i]) for i in range(len(selected)))
    return Reading(task.strip(), origin.strip(), revision, level,
                   tuple(marks), frozenset(points), frozenset(intervals), links, spans)


@dataclass(frozen=True)
class Question:
    pos: int
    proposed: bool
    pattern: tuple


def hearing(a, b):
    if (a.task != b.task or a.origin == b.origin or a.revision != b.revision or a.level != b.level
            or a.spans != b.spans or len(a.marks) != len(b.marks)):
        raise ValueError("Нужны два разных источника одной редакции и уровня")
    exact, partial = ds.agree((a.points, a.intervals), (b.points, b.intervals))
    original = exact | partial
    questions = []
    for pos in range(1, len(a.marks)):
        votes = tuple(sorted((a.marks[pos], b.marks[pos])))
        if "point" not in votes and "band" not in votes:
            continue
        questions.append(Question(pos, pos in original, (a.level, pos in original, votes)))
    return original, questions


def independent(a, b, witness):
    # При другом адресе полная копия на данном уровне тоже не даёт нового
    # свидетельства. Неполное заимствование по графу установить нельзя.
    return (witness is not None and witness.task == a.task
            and witness.origin not in (a.origin, b.origin) and witness.links not in (a.links, b.links)
            and witness.revision == a.revision and witness.level == a.level
            and witness.spans == a.spans and len(witness.marks) == len(a.marks))


def train(cases, cost=COST, *, symmetric=False):
    """Цена замены относительно исходного решения. Гипотеза об исключении
    может как снять старый стык, так и вернуть пропущенный."""
    history = defaultdict(Counter)
    for (a, b, witness), truth in cases:
        _, questions = hearing(a, b)
        if not independent(a, b, witness):
            continue
        for q in questions:
            history[q.pattern][witness.marks[q.pos], q.pos in truth] += 1
    rules = {}
    for pattern, counts in history.items():
        _, proposed, _ = pattern
        gain, flip = 0, set()
        for mark in ("point", "band", "bypass", "many"):
            yes, no = counts[mark, True], counts[mark, False]
            if yes + no < MIN_CASES:
                continue
            # Снятие требует видимого обхода. Для добавления нужен
            # независимый стык или интервал. Молчание не даёт голоса.
            # При защите обоих решений такой же порог нужен для снятия.
            benefit = no - cost * yes if symmetric else cost * no - yes
            if proposed and mark in ("bypass", "many") and benefit > 0:
                gain += benefit
                flip.add(mark)
            if not proposed and mark in ("point", "band") and yes > cost * no:
                gain += yes - cost * no
                flip.add(mark)
        if flip:
            rules[pattern] = (gain / sum(counts.values()), frozenset(flip))
    return rules


def shared_rules(left, right):
    """Переносим только одинаковое решение при том же ответе свидетеля.
    Приоритет не выше меньшей оценки на двух учебных сериях."""
    shared = {}
    for key in left.keys() & right.keys():
        common = left[key][1] & right[key][1]
        if common:
            shared[key] = (min(left[key][0], right[key][0]), common)
    return shared


def plan(questions, rules, budget, blocked, policy):
    if type(budget) is not int or budget < 0 or policy not in ("ordered", "ranked", "reserve"):
        raise ValueError("Неверный бюджет или порядок")
    eligible = [q for q in questions if q.pos not in blocked and q.pattern in rules]
    if policy != "ordered":
        eligible.sort(key=lambda q: -rules[q.pattern][0])
    if policy == "reserve":
        # Если проверять нечего, остаток доступен для пропусков.
        defended = [q for q in eligible if q.proposed][:min(RESERVE, budget)]
        eligible = defended + [q for q in eligible if q not in defended]
    return eligible[:budget]


def review(a, b, rules, witness, *, budget=BUDGET, blocked=frozenset(), policy="reserve"):
    """Строим заново по актуальным показаниям. Независимый
    источник открываем только в уже выбранных позициях."""
    original, questions = hearing(a, b)
    selected = plan(questions, rules, budget, blocked, policy)
    if not independent(a, b, witness):
        return original, ()
    swaps = {q.pos for q in selected if witness.marks[q.pos] in rules[q.pattern][1]}
    return original ^ swaps, tuple(q.pos for q in selected)


def nested(graph, sizes, rng):
    """Четыре модуля, в каждом три раздела. Агрегирующие вызовы
    идут через разделы, иногда оборачивают только часть модуля."""
    start, truth = 0, set()
    for i in range(0, len(sizes), 3):
        end = start + sum(sizes[i:i + 3]) - 1
        if start:
            truth.add(start)
        graph[end].add(start + int(rng.random() < 0.25))
        start = end + 1
    return truth


def examples(mode, seed, count, hierarchy=False, *, size_ranges=None):
    # Первые два графа прежних серий сохраняем побитно. У третьего
    # и у добавленных обобщающих вызовов отдельные генераторы.
    rng, third, outer = Random(seed), Random(seed + 117), Random(seed + 517)
    for case in range(count):
        if size_ranges is None:
            sizes = ds.lengths(rng) if mode == "mixed" else [rng.randint(4, 18) for _ in range(12)]
        else:
            low, high = size_ranges[case % len(size_ranges)]
            sizes = [rng.randint(low, high) for _ in range(12)]
        first, truth = ds.profile(rng, mode, sizes)
        second, _ = ds.profile(rng, mode, sizes)
        extra, _ = ds.profile(third, mode, sizes)
        graphs = (first, second, extra)
        if hierarchy:
            for graph in graphs:
                modules = nested(graph, sizes, outer)

        def views(level):
            task = f"{mode}-{seed}-{case}-{'nested' if hierarchy else 'flat'}"
            return tuple(read(g, task, label, 1, level) for label, g in zip("ABC", graphs))

        if hierarchy:
            yield views("whole"), modules, views("local"), truth
        else:
            yield views("whole"), truth


def score(report, name, before, after, truth, asked=0):
    stats = report.setdefault(name, Counter())
    stats.update(right=len(after & truth), wrong=len(after - truth), missed=len(truth - after),
                 restored=len((after - before) & truth), added_wrong=len(after - before - truth),
                 removed_wrong=len(before - after - truth), lost=len((before - after) & truth), asked=asked)


def compare(cases, rules, strict, protected):
    result = {}
    for (a, b, witness), truth in cases:
        before, _ = hearing(a, b)
        score(result, "base", before, before, truth)
        for name, book, policy in (("ordered", rules, "ordered"), ("ranked", rules, "ranked"),
                                   ("reserve", rules, "reserve"), ("strict", strict, "reserve"),
                                   ("protected", protected, "reserve")):
            after, asked = review(a, b, book, witness, policy=policy)
            score(result, name, before, after, truth, len(asked))
    return result


@dataclass(frozen=True)
class Layout:
    modules: tuple
    outer_questions: tuple
    inner_questions: tuple


def layout(whole, local, rules):
    """Модуль содержит непрерывные полуинтервалы разделов [начало, конец).
    Внутренний проход не может снять внешнюю границу и получает остаток мест."""
    if (len(whole) != 3 or len(local) != 3 or any(
            x.level != "whole" or y.level != "local" or x.task != y.task
            or x.revision != y.revision or x.origin != y.origin or len(x.marks) != len(y.marks)
            for x, y in zip(whole[:2], local[:2]))):
        raise ValueError("Разные цепочки на двух уровнях")
    outer, oq = review(*whole[:2], rules, whole[2])
    inner, iq = review(*local[:2], rules, local[2], budget=BUDGET - len(oq), blocked=outer)
    ends = sorted(outer | inner) + [len(whole[0].marks)]
    modules, current, start = [], [], 0
    for end in ends:
        current.append((start, end))
        if end in outer or end == ends[-1]:
            modules.append(tuple(current))
            current = []
        start = end
    return Layout(tuple(modules), oq, iq)


def hierarchy(cases, rules):
    report = {}
    for whole, modules, local, parts in cases:
        large, _ = hearing(*whole[:2])
        small, _ = hearing(*local[:2])
        tree = layout(whole, local, rules)
        outer = {module[0][0] for module in tree.modules[1:]}
        all_parts = {start for module in tree.modules for start, _ in module if start}
        oq, iq = tree.outer_questions, tree.inner_questions
        score(report, "whole", large, large, modules)
        score(report, "modules_review", large, outer, modules, len(oq))
        score(report, "flat", large, large, parts)
        score(report, "nested", large, large | small, parts)
        score(report, "nested_review", large | small, all_parts, parts, len(oq) + len(iq))
    return report


def experiment():
    report = {}
    books = {}
    for mode, seed in (("mixed", 50137), ("irregular", 9041)):
        calibration = list(examples(mode, seed + 10000, 256))
        rules = train(calibration)
        strict = train(calibration, STRICT_COST)
        protected = train(calibration, STRICT_COST, symmetric=True)
        books[mode] = protected
        report[mode] = compare(examples(mode, seed, 128), rules, strict, protected)
        report[mode + "_fresh"] = compare(examples(mode, seed + 50000, 128), rules, strict, protected)
        calibration = list(examples(mode, seed + 20000, 256, True))
        levels = train(((row[i], row[i + 1]) for row in calibration for i in (0, 2)),
                       STRICT_COST, symmetric=True)
        report[mode + "_nested"] = hierarchy(examples(mode, seed + 60000, 128, True), levels)
    # Отдельная серия на перенос. Правила выбраны по другому виду графов.
    shared = shared_rules(books["mixed"], books["irregular"])
    for source, target, seed in (("mixed", "irregular", 7723), ("irregular", "mixed", 7817)):
        transfer = {}
        for (a, b, witness), truth in examples(target, seed, 128):
            before, _ = hearing(a, b)
            after, asked = review(a, b, books[source], witness)
            score(transfer, "base", before, before, truth)
            score(transfer, "protected", before, after, truth, len(asked))
            agreed, reads = review(a, b, shared, witness)
            score(transfer, "shared", before, agreed, truth, len(reads))
        report[source + "_to_" + target] = transfer
    for mode, seed in (("mixed", 92033), ("irregular", 92897)):
        fresh = {}
        for (a, b, witness), truth in examples(mode, seed, 128):
            before, _ = hearing(a, b)
            score(fresh, "base", before, before, truth)
            for name, book in (("own", books[mode]), ("shared", shared)):
                after, asked = review(a, b, book, witness)
                score(fresh, name, before, after, truth, len(asked))
        report[mode + "_check"] = fresh
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
