"""Когда одного выгодного хода недостаточно. Отдельная серия на
синтетических таблицах. В полные замеры проектов F33 она не входит."""
from collections import Counter, defaultdict
from itertools import combinations, product
import json
from random import Random
from time import process_time_ns

from gate_methods import inspect
from source_check import Receipt, Scope, Trace


def experiment():
    # Размер выбран после разведки на других наборах. Новая выборка и
    # номера объявлены отдельно. Частота выигрыша относится лишь к ней.
    inputs = tuple(("f", (i,)) for i in range(5))
    pairs = tuple(combinations(range(len(inputs)), 2))
    universe = tuple(product((False, True), repeat=len(inputs)))
    modes = ("quick", "guarded", "auto")
    graph = {"execution": (), "change": (), "probe": ()}
    counts = defaultdict(Counter)
    first, cost = None, Counter()
    for seed in range(10000, 10512):
        profiles = Random(seed).sample(universe, 12)
        scope = Scope("synthetic", str(seed), ("open", seed))
        originals = (Trace(scope, "execution", "original"),)
        for k, claim in enumerate(profiles):
            # Независимый перебор всех сочетаний двух пар. Третье место
            # и пятая единица стоимости зарезервированы для контроля.
            different = [{x for x in profiles if x[j]-x[i] != claim[j]-claim[i]} for i, j in pairs]
            possible = any(len(a | b) == len(profiles)-1 for a, b in combinations(different, 2))
            paths, passed = {}, {}
            start = (seed+k) % len(modes)
            for mode in modes[start:]+modes[:start]:
                path = []

                def read(trace):
                    method, questions = trace.scope.question
                    if method == "control":
                        return Receipt(trace, questions)
                    ids = [args[0] for _, args in questions]
                    values = [claim[i] for i in ids]
                    path.append(ids)
                    return Receipt(trace, values[0] if method == "probe" else values[1]-values[0])

                begin = process_time_ns()
                r = inspect(inputs, claim, profiles, originals, graph, read, budget=5, policy=mode)
                cost[mode] += process_time_ns()-begin
                ok = r.status == "PASS"
                if (r.spent > 5 or len(r.steps) > 3 or r.status == "VETO"
                        or (ok and not possible) or (mode != "quick" and possible != ok)):
                    raise ValueError("Разошлись с независимым перебором пар")
                counts[mode].update(cases=1, passed=int(ok), spent=r.spent, steps=len(r.steps))
                paths[mode], passed[mode] = path, ok
            if first is None and passed["auto"] and not passed["quick"]:
                first = dict(seed=seed, claim=k, profiles=profiles, paths=paths)
    return dict(counts=counts, cpu_with_replay_ns=cost, example=first)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
