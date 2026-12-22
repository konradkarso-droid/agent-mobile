"""Сравнение порядка проб на искусственных задачах F33 без запуска программ.

Две открытые строки, затем отдельный контроль каждой позиции. Считаем
обращения за проверкой кандидата, включая опровергнутые прогнозы.
"""

from collections import Counter
import random

import compare_chains
import repair_project as repair


def play(graph, rows, goal, *, urgent=False, high_cost=False, trap=False):
    functions, path = graph

    def answers(changes):
        result = [compare_chains.value(xs, changes, True) for xs in rows]
        # Нелинейный случай. Вместе две замены дают иной эффект, чем
        # сумма их одиночных эффектов. Третья замена достаточна сама.
        if trap and {0, 1} <= changes:
            result = [x + 1 for x in result]
        return result

    wanted = answers(goal)
    board = repair.RepairBoards(path * len(rows), set(range(len(rows))), answers(set()), expected=wanted)
    seen = {}
    relay = None
    for group, common in board.moves(functions, set(), urgent=urgent, high_cost=high_cost):
        edits = frozenset(c["function"] for _, c in group)
        positions = {int(i) for i in edits}
        if edits not in seen:
            if len(seen) == repair.TRIALS:
                return "limit", len(seen), relay
            seen[edits] = answers(positions)
        actual = seen[edits]
        if board.relay:
            relay = "hit" if actual == wanted else "miss"
        if actual == wanted:
            # Отдельные единичные входы определяют каждую позицию.
            # Здесь измеряем только одиночные правки и пары.
            if len(group) > 2:
                raise AssertionError("Вне области опыта")
            for i in range(len(functions)):
                xs = [int(j == i) for j in range(len(functions))]
                if compare_chains.value(xs, positions, True) != compare_chains.value(xs, goal, True):
                    return "veto", len(seen), relay
            return "verified", len(seen), relay
        if common is None:
            board.observe(group[0], actual)
        else:
            board.observe_group(actual)
    return "no_progress", len(seen), relay


def compare(count=3000):
    rng = random.Random(432)
    other = random.Random(124)
    fixtures = {n: compare_chains.fixture(n, True) for n in range(3, 23)}
    result = {}
    for kind in ("pair", "long", "single", "trap"):
        stats = Counter()
        for _ in range(count):
            n = rng.randint(16, 22) if kind == "long" else rng.randint(3, 8)
            # В первой строке разные подмножества имеют разные суммы.
            # Второй открытый пример берём независимо от первого.
            factors = rng.sample([2**i for i in range(n)], n)
            goal = set(rng.sample(range(n), 1 if kind == "single" else 2))
            rows = [factors, [other.randint(1, 100000) for _ in range(n)]]
            if kind == "trap":
                for row in rows:
                    row[2] = row[0] + row[1]
                goal = {2}
            args = fixtures[n], rows, goal
            for label, urgent, high in (("prior", False, True), ("normal", False, False),
                                        ("urgent", True, False), ("careful", True, True)):
                run = play(*args, urgent=urgent, high_cost=high, trap=kind == "trap")
                if label == "prior":
                    prior = run
                elif high:
                    assert run == prior
                status, trials, relay = run
                stats[label + "_trials"] += trials
                stats[label + "_" + status] += 1
                if relay:
                    stats[label + "_" + relay] += 1
                stats[label + "_lost"] += prior[0] == "verified" and status != "verified"
        result[kind] = stats
    return result


if __name__ == "__main__":
    for name, stats in compare().items():
        print(name, dict(stats))
