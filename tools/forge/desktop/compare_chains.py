"""Сравнение порядка проб F33 на искусственных цепочках. Без запуска чужого кода."""

from collections import Counter
import math
import random

import repair_project as repair


def fixture(n, additive):
    functions = {}
    route = {}
    for i in range(n):
        sites = [dict(kind="edit", line=1, column=i, op="-=" if additive else "//")]
        if i:
            sites.append(dict(kind="call", name=str(i - 1)))
        functions[str(i)] = "cost.py", dict(sites=sites)
        route[str(i)] = n - i - 1
    return functions, [route]


def value(factors, edits, additive):
    if additive:
        return sum(k if i in edits else -k for i, k in enumerate(factors))
    # Начальное число делится на произведение всех множителей. Промежуточные
    # результаты точны и укладываются в Int даже при замене всех делений.
    x = math.prod(factors)
    for i, factor in enumerate(factors):
        x = x * factor if i in edits else x // factor
    return x


def play(fixture, factors, expected, controls, chains, additive, board=repair.RepairBoards, *, on_probe=None):
    functions, routes = fixture
    before = value(factors, set(), additive)
    boards = board(routes, {0}, [before], expected=[expected] if chains else None)
    cache = {}

    def probe(group):
        mask = frozenset(int(c["function"]) for _, c in group)
        if mask not in cache:
            if len(cache) == repair.TRIALS:
                raise repair.Stop("limit")
            result = value(factors, mask, additive)
            cache[mask] = ({0} if result != expected else set()), [result]
        if on_probe is not None:
            on_probe(mask, cache[mask][1][0], bool(cache[mask][0]))
        return cache[mask]

    try:
        for group, common in boards.moves(functions, set()):
            wrong, values = probe(group)
            if wrong:
                if common is None:
                    boards.observe(group[0], values)
                elif chains:
                    boards.observe_group(values)
                continue
            if len(group) > 2 and not boards.necessary(group, common, probe):
                continue
            candidate = {int(c["function"]) for _, c in group}
            # Контрольный набор закрыт до окончательного выбора. Для каждого
            # места ровно один ненулевой эффект, остальные операции нейтральны.
            ok = all(value(xs, candidate, additive) == y for xs, y in controls)
            return ("verified" if ok else "veto"), len(cache)
        return "miss", len(cache)
    except repair.Stop as stopped:
        return str(stopped), len(cache)


def compare(count=20_000, additive=False):
    rng = random.Random(421 if additive else 420)
    fixtures = {n: fixture(n, additive) for n in range(2, 9)}
    total = Counter()
    for label in ("pair", "three", "four-six", "seven-eight", "mixed"):
        results = Counter()
        for _ in range(count):
            if label == "pair":
                n = rng.randint(2, 8)
                target = set(rng.sample(range(n), 2))
            elif label == "mixed":
                n = rng.randint(4, 8)
                start = rng.randint(0, n - 3)
                target = set(range(start, rng.randint(start + 3, n)))
            else:
                n = 3 if label == "three" else rng.randint(4, 6) if label == "four-six" else rng.randint(7, 8)
                target = set(range(n))
            factors = [rng.randint(2, 9999 if additive else 3) for _ in range(n)]
            expected = value(factors, target, additive)
            controls = []
            for i in range(n):
                xs = [0 if additive else 1] * n
                xs[i] = 5
                yes, no = (5, -5) if additive else (25, 1)
                controls.append((xs, yes if i in target else no))
            old, new = [play(fixtures[n], factors, expected, controls, mode, additive)
                        for mode in (False, True)]
            for prefix, (status, trials) in zip(("old", "new"), (old, new)):
                results[prefix + "_" + status] += 1
                results[prefix + "_trials"] += trials
            results["lost"] += old[0] == "verified" and new[0] != "verified"
            results["gained"] += old[0] != "verified" and new[0] == "verified"
        total.update(results)
        print(label, dict(results), flush=True)
    print("sum" if additive else "product", dict(total))


if __name__ == "__main__":
    compare()
    compare(additive=True)
