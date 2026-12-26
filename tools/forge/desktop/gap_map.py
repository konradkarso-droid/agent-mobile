"""P06. Карта пропусков на двух масштабах и отдельная сверка по вызовам.
Условие стенда — известен порядок 12 разделов в четырёх модулях.
Места передач закрыты. Одна заявка читает до трёх итогов одного входа.
"""
from collections import Counter
from dataclasses import dataclass
from itertools import combinations
import json
from random import Random

import boundary_picker as picker
import section_review as review


# Номера передач с нуля, а не позиции в программе. Три раздела в модуле.
OUTER = (2, 5, 8)
WIDTH = 3
POLICIES = ("blocks", "slide", "both", "rare", "map", "local_map", "scatter")
VARIANTS = {name: (name, "none") for name in POLICIES}
VARIANTS.update({mode: ("map", mode) for mode in ("more", "target", "batch", "early", "compete")})
VARIANTS["early_local"] = ("local_map", "early")
VARIANTS["compete_local"] = ("local_map", "compete")
VARIANTS["gather"] = ("scatter", "compete")
VARIANTS["last"] = ("map", "last")


@dataclass(frozen=True)
class Page:
    row: int
    level: str
    indices: tuple


def windows(policy):
    """Одновременно доступны край модуля и соседние передачи разделов.
    Внутреннее окно может проходить через край модуля."""
    if policy not in POLICIES:
        raise ValueError("Неизвестный порядок")
    if policy not in ("blocks", "slide", "local_map"):
        yield "modules", OUTER
    stride = WIDTH if policy == "blocks" else 1
    for start in range(0, 11, stride):
        yield "sections", tuple(range(start, min(start + WIDTH, 11)))
    if policy == "scatter":
        yield "scattered", tuple(range(11))


def priority(closed, pairs, availability, count, policy):
    """Сначала число однозначных ответов или редкость. Одинаковые
    разбиения учитываются до вызова, независимо от числа их копий."""
    scarcity = ()
    if policy in ("map", "local_map", "rare", "scatter"):
        frequency = Counter(availability[pair] for pair in pairs)
        scarcity = tuple(frequency[n] for n in range(1, count + 1))
    return ((*scarcity, closed, len(pairs)) if policy == "rare"
            else (closed, *scarcity, len(pairs)))


def choose(groups, rows, policy):
    """Сравниваем только прогнозы. У одной пары одинаковые разделения
    на двух уровнях или в двух копиях входа не добавляют доступности."""
    profiles = {}
    for key, row in enumerate(rows):
        splits = tuple(tuple((a, b) for a, b in combinations(g, 2) if row[a] != row[b])
                       for g in groups)
        if any(splits):
            profiles.setdefault(splits, key)
    if not profiles:
        return None
    counts = [Counter(pair for split in profiles for pair in split[i]) for i in range(len(groups))]
    best = result = None
    for splits, key in profiles.items():
        # Приоритеты складываются, поэтому в свободной заявке достаточно
        # взять три лучших позиции. При равенстве сохраняем обычное окно.
        scores = {}
        for i, pairs in enumerate(splits):
            if not pairs:
                continue
            closed = int(len(pairs) * 2 == len(groups[i]) * (len(groups[i]) - 1))
            scores[i] = priority(closed, pairs, counts[i], len(profiles), policy)
        for level, window in windows(policy):
            indices = tuple(i for i in window if i in scores)
            # Одиночный вопрос помещается и в локальное окно.
            if not indices or (level == "modules" and len(indices) < 2):
                continue
            if level == "scattered":
                top = sorted(indices, key=scores.get, reverse=True)[:WIDTH]
                indices = tuple(sorted(top))
            score = tuple(map(sum, zip(*(scores[i] for i in indices))))
            if best is None or score > best:
                best, result = score, Page(key, level, indices)
    return result


def pivots(groups, policy):
    """Составляем один вход для нескольких пробелов. Не допускаем второй
    сдвиг внутри того же интервала, он может погасить первый."""
    best = ()
    score = (0, 0)
    for _, window in windows(policy):
        ready = [groups[i] for i in window if len(groups[i]) > 1]
        for size in range(1, min(len(ready), WIDTH) + 1):
            for batch in combinations(ready, size):
                if any(a[-1] > b[0] for a, b in zip(batch, batch[1:])):
                    continue
                rank = (sum(len(g) == 2 for g in batch), size)
                if rank > score:
                    score = rank
                    best = tuple(g[len(g) // 2] for g in batch)
    return best, score[0]


def target(values, chosen):
    """Сдвигаем величину операции на единицу, сохраняя знак и диапазон
    от 1 до 9. Это разделяет две половины списка мест с одинаковым
    остатком. Такое свойство сумм у произвольного кода может отсутствовать."""
    result = []
    shift = 0
    for p, value in enumerate(values):
        if p in chosen:
            delta = value - values[p - 1]
            shift += (1 if delta > 0 else -1) * (1 if abs(delta) < 9 else -1)
        result.append(value + shift)
    return tuple(result)


def accept(groups, row, indices, answer):
    if len(answer) != len(indices) or any(type(v) is not int for v in answer):
        raise ValueError("Нужны все запрошенные итоги")
    updated = list(groups)
    for i, value in zip(indices, answer):
        updated[i] = tuple(p for p in groups[i] if row[p] == value)
    return picker.ordered(updated)


@dataclass(frozen=True)
class Result:
    groups: tuple
    steps: tuple
    extra: int
    stop: str


def propose(values, groups, rows, page, policy, finish, first):
    """Решаем до расчёта нового входа. Для двух позиций достаточно
    одного сдвига. При равной оценке сохраняем готовый пример."""
    if finish == "target":
        if page is not None:
            return None
        group = min((g for g in groups if len(g) > 1), key=len)
        return target(values, (group[len(group) // 2],))
    if page is None or (finish == "early" and first):
        return target(values, pivots(groups, policy)[0])
    if finish == "compete":
        chosen, guaranteed = pivots(groups, policy)
        ready = rows[page.row]
        closed = sum(len({ready[p] for p in groups[i]}) == len(groups[i]) for i in page.indices)
        if guaranteed > closed:
            return target(values, chosen)
    return None


def run(groups, values, pool, policy, budget, read, *, finish="none", reserve=(), limit=None):
    """Общий предел на оба уровня и завершение. После чтения все оставшиеся
    позиции стыка дают один ответ для данного входа. Повторно его не выбираем."""
    if (type(budget) is not int or budget < 0 or len(groups) != 11 or policy not in POLICIES
            or finish not in ("none", "more", "target", "batch", "early", "compete", "last")
            or len(pool) != 8
            or (limit is not None and (type(limit) is not int or limit < 0))
            or (finish == "more" and len(reserve) != 8)):
        raise ValueError("Неверные условия прохода")
    if (not 2 <= len(values) - 1 <= 256
            or any(type(x) is not int for x in values)
            or any(not 1 <= abs(a - b) <= 9 for a, b in zip(values, values[1:]))
            or any(len(row) != len(values) or any(type(x) is not int for x in row)
                   for row in (*pool, *reserve))
            or any(not g or any(type(p) is not int or not 0 < p < len(values) - 1 for p in g)
                   or tuple(sorted(set(g))) != g or len({values[p] for p in g}) != 1 for g in groups)
            or picker.ordered(groups) != groups):
        raise ValueError("Нужны согласованные списки позиций и полные прогнозы")
    rows = list(pool)
    steps = []
    while True:
        if all(len(g) == 1 for g in groups):
            stop = "complete"
            break
        if len(steps) == budget or limit == 0:
            stop = "budget"
            break
        # В режиме last сбор с разных концов открывается, когда
        # оставшиеся стыки уже могут поместиться в одну заявку.
        active = policy
        mode = finish
        if finish == "last":
            mode = "compete"
            if sum(len(g) > 1 for g in groups) <= WIDTH:
                active = "scatter"
        page = choose(groups, rows, active)
        if page is None and finish == "more" and len(rows) == len(pool):
            rows.extend(reserve)
            page = choose(groups, rows, policy)
        if mode in ("target", "batch", "early", "compete") and len(rows) - len(pool) < 8:
            new = propose(values, groups, rows, page, active, mode, not steps)
            if new is not None:
                key = 0 if finish == "early" and not steps else len(rows)
                rows.insert(key, new)
                proposed = choose(groups, [new], active)
                if proposed is None:
                    raise RuntimeError("Новый вход не разделил ни одной пары")
                page = Page(key, proposed.level, proposed.indices)
        if page is None:
            stop = "indistinguishable"
            break
        if limit is not None:
            page = Page(page.row, page.level, page.indices[:limit])
            limit -= len(page.indices)
        row = rows[page.row]
        groups = accept(groups, row, page.indices, read(row, page.indices))
        steps.append((page, groups))
    return Result(groups, tuple(steps), len(rows) - len(pool), stop)


def opinion(whole, local, rules, groups):
    """Суд строит свою схему без ответов и без выбора Кузницы. Ищем на ней
    единственную опору для стыка в исходном списке. Тишина не опровергает."""
    if not all(review.independent(*series) for series in (whole, local)):
        return {}, 0
    tree = review.layout(whole, local, rules)
    outer = {module[0][0] for module in tree.modules[1:]}
    inner = {start for module in tree.modules for start, _ in module[1:]}
    owners = Counter(p for g in groups for p in g)
    votes = {}
    for i, g in enumerate(groups):
        options = (outer if i in OUTER else inner).intersection(g)
        if len(options) == 1:
            pos = next(iter(options))
            # Общий кандидат не указывает, к какой передаче относится вызов.
            if owners[pos] == 1:
                votes[i] = pos
    return votes, len(tree.outer_questions) + len(tree.inner_questions)


def score(stats, result, initial, targets):
    stats.update([result.stop])
    stats.update(pages=len(result.steps), reads=sum(len(p.indices) for p, _ in result.steps),
                 outer=sum(p.level == "modules" for p, _ in result.steps),
                 scattered=sum(p.level == "scattered" for p, _ in result.steps),
                 both=int({"modules", "sections"} <= {p.level for p, _ in result.steps}), extra=result.extra)
    for limit in (1, 2, 4, 8):
        current = result.steps[min(limit, len(result.steps)) - 1][1] if result.steps else initial
        points = picker.points(current)
        if any(targets[i] != p for i, p in points.items()):
            raise RuntimeError("Ошибка на согласованных данных")
        stats["points_" + str(limit)] += len(points)
        stats["modules_" + str(limit)] += sum(i in points for i in OUTER)
        stats["complete_" + str(limit)] += int(len(points) == len(targets))


def audit(stats, positions, votes, targets):
    for i, p in positions.items():
        verdict = "silent" if i not in votes else "support" if votes[i] == p else "dispute"
        stats[("right_" if targets[i] == p else "wrong_") + verdict] += 1


def study(seed, count, rules, *, size_ranges=None):
    rng, extra = Random(seed + 3013), Random(seed + 4021)
    report = {"tasks": Counter(), "clean": Counter(), "corrupt": Counter()}
    for whole, modules, local, targets, values, groups in picker.cases(seed, count, size_ranges=size_ranges):
        if sorted(modules) != [targets[i] for i in OUTER]:
            raise RuntimeError("Другой порядок модулей")
        pool = tuple(picker.forecasts(values, rng, 8, True))
        # Резерв готовим заранее для сравнения. К цене варианта относим
        # только те дополнительные прогнозы, которые он действительно открыл.
        reserve = tuple(picker.forecasts(values, extra, 8, True))
        votes, reads = opinion(whole, local, rules, groups)
        report["tasks"].update(programs=1, initial=len(picker.points(groups)), checks=reads,
                               steps=8 * (len(values) - 1))

        def attempt(policy, finish, labels, limit=None):
            def read(row, indices):
                return tuple(row[labels[i]] for i in indices)

            return run(groups, values, pool, policy, 8, read, finish=finish,
                       reserve=reserve if finish == "more" else (), limit=limit)

        for name, (policy, finish) in VARIANTS.items():
            result = attempt(policy, finish, targets)
            totals = report.setdefault(name, Counter())
            score(totals, result, groups, targets)
            totals["extra_steps"] += result.extra * (len(values) - 1)
            bounded = attempt(policy, finish, targets, limit=6)
            partial = picker.points(bounded.groups)
            if any(targets[i] != p for i, p in partial.items()):
                raise RuntimeError("Ошибка на неполной странице")
            totals["six_points"] += len(partial)
            totals["six_reads"] += sum(len(page.indices) for page, _ in bounded.steps)
            if name == "last":
                audit(report["clean"], picker.points(result.groups), votes, targets)

        # Как в контроле с общей ошибкой. Все ответы Кузницы используют
        # одно крайнее неверное размещение. Графы Суда не меняются.
        bad = tuple(g[0] for g in groups)
        if bad == tuple(targets):
            bad = tuple(g[-1] for g in groups)
        wrong = attempt("map", "last", bad)
        audit(report["corrupt"], picker.points(wrong.groups), votes, targets)
        report["corrupt"]["unresolved"] += len(targets) - len(picker.points(wrong.groups))
    return report


def experiment():
    calibration = review.examples("irregular", 9041 + 20000, 256, True)
    rules = review.train(((row[i], row[i + 1]) for row in calibration for i in (0, 2)),
                         review.STRICT_COST, symmetric=True)
    report = {str(offset): study(9041 + offset, 128, rules)
              for offset in (60000, 110000, 170000, 230000, 290000)}
    for offset in (350000, 410000, 470000):
        report["long_" + str(offset)] = study(9041 + offset, 128, rules, size_ranges=((18, 21),))
    report["total"] = {key: sum((series[key] for series in report.values()), Counter())
                       for key in report["60000"]}
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
