"""P06. Выбор дальности вызовов до встречной проверки.
Отдельные серии для правил Суда, подбора масштаба и оценки."""
from collections import Counter
from dataclasses import dataclass
import json

import level_choice
import section_review as review


# Объявленные варианты стенда. Ничья сохраняет исходное окно.
DEFAULT = review.LOCAL
WIDTHS = (DEFAULT, 6, 9, 15, 18, 24, 30)
NEIGHBORS = 32
# Дополнительная серия с разной длиной разделов в разных программах.
SIZE_RANGES = ((4, 8), (4, 18), (8, 24))


@dataclass(frozen=True)
class Sample:
    task: str
    shape: tuple
    # Для каждой дальности — число пропусков и ложных стыков.
    errors: dict


def regions(a, b):
    """Делим только по исходным гипотезам двух схем. Третья не участвует."""
    if a.level != "whole":
        raise ValueError("Нужен полный граф")
    proposed, _ = review.hearing(a, b)
    ends = [0, *sorted(proposed), len(a.links)]
    return list(zip(ends, ends[1:]))


def shape(a, b, bounds):
    """Распределение длин обходных вызовов внутри предполагаемой области."""
    start, end = bounds
    lengths = sorted(i - j for view in (a, b) for i in range(start, end)
                     for j in view.links[i] if start <= j < i - 1)
    if not lengths:
        return ()
    return tuple(lengths[(len(lengths) - 1) * k // 8] for k in range(9))


def choose(samples, task, features, *, guard=False):
    """Цена как в P06. Здесь сравниваем число ошибок на других цепочках.
    В осторожном варианте отдельно защищаем оба вида ошибок в сумме."""
    if not features:
        return DEFAULT
    pool = [s for s in samples if s.task != task and s.shape]
    if len(pool) < NEIGHBORS:
        return DEFAULT

    def distance(sample):
        return sum(abs(x - y) for x, y in zip(features, sample.shape))

    nearest = sorted(pool, key=distance)[:NEIGHBORS]
    totals = {width: (sum(s.errors[width][0] for s in nearest),
                      sum(s.errors[width][1] for s in nearest)) for width in WIDTHS}
    base_miss, base_wrong = totals[DEFAULT]
    costs = {width: miss + review.COST * wrong for width, (miss, wrong) in totals.items()
             if not guard or (miss <= base_miss and wrong <= base_wrong)}
    return level_choice.best_cost(costs, DEFAULT)


def select(a, b, samples, *, regional, guard=False):
    areas = regions(a, b)
    if not regional:
        areas = [(0, len(a.links))]
    result = []
    for bounds in areas:
        width = choose(samples, a.task, shape(a, b, bounds), guard=guard)
        result.extend([width] * (bounds[1] - bounds[0]))
    return tuple(result)


def project(view, spans):
    if view.level != "whole":
        raise ValueError("Повторная фильтрация теряет длинные вызовы")
    graph = dict(enumerate(view.links))
    return review.read(graph, view.task, view.origin, view.revision, "local", spans=spans)


def run(whole, spans, rules):
    local = tuple(project(view, spans) if view is not None else None for view in whole)
    tree = review.layout(whole, local, rules)
    cuts = {start for group in tree.modules for start, _ in group if start}
    return cuts, len(tree.outer_questions) + len(tree.inner_questions)


def fixed(whole, rules):
    n = len(whole[0].links)
    return {width: run(whole, (width,) * n, rules) for width in WIDTHS}


def calibrate(cases, rules):
    programs, parts = [], []
    for whole, _, _, truth in cases:
        a, b, _ = whole
        outcomes = fixed(whole, rules)

        def sample(bounds):
            positions = set(range(*bounds))
            errors = {w: (len((truth - cuts) & positions), len((cuts - truth) & positions))
                      for w, (cuts, _) in outcomes.items()}
            return Sample(a.task, shape(a, b, bounds), errors)

        programs.append(sample((0, len(a.links))))
        parts.extend(sample(bounds) for bounds in regions(a, b))
    return programs, parts


def evaluate(cases, rules, programs, parts):
    """Перебор фиксированных вариантов только для сравнения после выбора.
    Каждая политика в опыте работает отдельно с тем же лимитом."""
    report = {}
    # Отдельный постоянный соперник выбран до проверочной серии.
    constant = level_choice.best_cost({
        w: sum(s.errors[w][0] + review.COST * s.errors[w][1] for s in programs)
        for w in WIDTHS}, DEFAULT)
    for whole, _, _, truth in cases:
        a, b, _ = whole
        plans = {}
        for label, regional, pool in (("program", False, programs), ("region", True, parts)):
            for guard in (False, True):
                name = label + ("_guard" if guard else "")
                plans[name] = select(a, b, pool, regional=regional, guard=guard)
        outcomes = fixed(whole, rules)
        original = outcomes[DEFAULT][0]
        for width, (cuts, asked) in outcomes.items():
            review.score(report, str(width), original, cuts, truth, asked)
        for name, spans in plans.items():
            cuts, asked = run(whole, spans, rules)
            review.score(report, name, original, cuts, truth, asked)
            report[name].update(changed=int(any(d != DEFAULT for d in spans)),
                                several=int(len(set(spans)) > 1))
        reachable = set().union(*(cuts for cuts, _ in outcomes.values()))
        report.setdefault("diagnostic", Counter()).update(
            recoverable=len((truth - original) & reachable), outside=len(truth - reachable))
    report["diagnostic"]["constant"] = constant
    return report


def narrow(windows, common):
    """Пересечение непрерывных общих интервалов, содержащих позицию.
    Повтор интервала на нескольких масштабах ничего не прибавляет."""
    for start in common:
        if start - 1 in common:
            continue
        end = start + 1
        while end in common:
            end += 1
        for pos in range(start, end):
            lo, hi = windows.get(pos, (start, end))
            windows[pos] = max(lo, start), min(hi, end)


def breakdown(whole, rules, truth):
    """Только разбор после оценки. Все одинаковые по составу графы
    дают один результат. Ни одна подсказка не возвращается в выбор."""
    n = len(whole[0].links)
    distances = {i - j for view in whole for i, calls in enumerate(view.links) for j in calls}
    original, _ = run(whole, (DEFAULT,) * n, rules)
    missing = truth - original
    outer, asked = review.review(*whole[:2], rules, whole[2])
    reachable, unlimited, pair, either, with_point = set(), set(), set(), set(), set()
    windows, isolated = {}, set()
    for d in sorted(distances):
        local = tuple(project(view, (d,) * n) for view in whole)
        options = [v.points | v.intervals for v in local[:2]]
        either.update(options[0] | options[1])
        common = options[0] & options[1]
        pair.update(common)
        common_bands = local[0].intervals & local[1].intervals
        isolated.update(pos for pos in common_bands
                        if pos - 1 not in common_bands and pos + 1 not in common_bands)
        narrow(windows, common_bands)
        with_point.update(common & (local[0].points | local[1].points))
        normal, _ = review.review(*local[:2], rules, local[2],
                                  budget=review.BUDGET - len(asked), blocked=outer)
        free, _ = review.review(*local[:2], rules, local[2], budget=n, blocked=outer)
        reachable.update(normal)
        unlimited.update(free)
    remaining = missing - reachable
    bands = (remaining - unlimited) & (pair - with_point)
    single = {pos for pos, (lo, hi) in windows.items() if hi == lo + 1} - with_point
    # Единичное пересечение — всё ещё вопрос. Показываем, сколько ошибок
    # добавило бы принятие всех таких гипотез сверх исходного окна.
    details = dict(single=len(bands & single), wider=len(bands - single),
                   only_after_intersection=len((bands & single) - isolated),
                   extra_right=len(single & missing), extra_wrong=len(single - truth - original))
    counts = dict(missing=len(missing), any_scale=len(missing & reachable),
                  more_questions=len(remaining & unlimited),
                  point=len((remaining - unlimited) & with_point), bands=len(bands),
                  one=len((remaining - unlimited - pair) & either),
                  neither=len(remaining - unlimited - either))
    return counts, details, frozenset(bands - single)


def diagnose(whole, rules, truth):
    counts, details, _ = breakdown(whole, rules, truth)
    return counts, details


def experiment():
    report = {}
    for mode, seed in (("mixed", 50137), ("irregular", 9041)):
        def cases(offset, count, ranges=None):
            return review.examples(mode, seed + offset, count, True, size_ranges=ranges)

        rules = review.train(((row[i], row[i + 1]) for row in cases(20000, 256)
                              for i in (0, 2)), review.STRICT_COST, symmetric=True)
        programs, parts = calibrate(cases(70000, 128), rules)
        for label, offset in (("previous", 60000), ("fresh", 80000)):
            report[mode + "_" + label] = evaluate(cases(offset, 128), rules, programs, parts)
        misses, overlap = Counter(), Counter()
        for whole, _, _, truth in cases(60000, 128):
            counts, details = diagnose(whole, rules, truth)
            misses.update(counts)
            overlap.update(details)
        report[mode + "_misses"] = misses
        report[mode + "_overlap"] = overlap
        # Меняем размеры в нерегулярных графах. Правила пересмотра прежние.
        if mode == "irregular":
            programs, parts = calibrate(cases(90000, 144, SIZE_RANGES), rules)
            report["different_sizes"] = evaluate(cases(100000, 144, SIZE_RANGES), rules, programs, parts)
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
