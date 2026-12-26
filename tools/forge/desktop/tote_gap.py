"""Стенд Кузницы с настоящим циклом TOTE и дополнительными входами.
Повторяем запуски на ответах исполняемых копий. Считаем чтения, не время.
"""
from collections import Counter, defaultdict
from itertools import combinations
import json
from pathlib import Path
import subprocess
import sys
import tempfile

import code_gap_map as gap

HERE = Path(__file__).resolve().parent

MODES = ("LOCAL", "WIDEN", "PROJECT", "FLEX", "ONCE", "EXPLORE")


def orders(size):
    all_ids = tuple(range(size))
    for start in all_ids:
        order = all_ids[start:] + all_ids[:start]
        yield "three", 3, order
        yield "four", 4, order
    for count, series in ((1, "minus_one"), (2, "minus_two")):
        for missing in combinations(all_ids, count):
            yield series, 4, tuple(i for i in all_ids if i not in missing)


def numbers(text):
    return tuple(map(int, text.split(","))) if text else ()


def verify(mode, forecasts, observed, routes, public, order, budget, used):
    """Независимый повтор по типизированным значениям. В Kotlin считаются
    размеры групп, здесь исходная карта перебирает различимые пары."""
    size = len(public)
    local = tuple(i for i in order if public[i][0] == public[order[0]][0])
    left, wide, offers = tuple(forecasts), False, 0
    limit = {"ONCE": 1, "EXPLORE": budget}.get(mode, 0)
    trace = []
    while len(left) > 1 and len(trace) < budget:
        def pick(indices):
            return gap.choose(left, forecasts, tuple(i for i in indices if i not in trace),
                              routes, "coverage", 1)

        if mode == "PROJECT" or wide:
            choice = pick(order)
        elif mode == "LOCAL":
            choice = pick(local)
        elif mode == "WIDEN":
            choice = pick(local) or pick(order)
        else:
            # При равном охвате остаёмся на текущем масштабе.
            choice = pick(sorted(order, key=lambda i: i not in local))
        if choice:
            wide |= mode != "PROJECT" and choice[0] not in local
        elif offers < limit:
            offers += 1
            choice = pick(range(size, len(routes)))
        if not choice:
            break
        i, = choice
        if used[len(trace):len(trace) + 1] != choice:
            raise ValueError("Шаг TOTE расходится с картой проверок")
        trace.append(i)
        left = tuple(k for k in left if gap.tagged(forecasts[k][i]) == gap.tagged(observed[i]))
    if tuple(trace) != used:
        raise ValueError("Чтение после остановки")
    extra = sum(i >= size for i in used)
    if len(left) < 2:
        stop = "UNIQUE" if left else "CONFLICT"
    elif len(trace) == budget:
        stop = "LIMIT"
    else:
        stop = "UNKNOWN" if offers > extra else "STALLED"
    return left, stop, wide, offers


def inspect_trial(lines, forecasts, observed, routes, public, order, budget, key, totals):
    keys = tuple(forecasts)
    for expected in MODES:
        mode, stop, widened, offers, selected, trace = next(lines).split("\t")
        final, used = numbers(selected), numbers(trace)
        if mode != expected or any(i not in range(len(keys)) for i in final):
            raise ValueError("Неизвестный режим или версия")
        left, reason, wide, calls = verify(mode, forecasts, observed, routes, public, order, budget, used)
        if (tuple(keys[i] for i in final) != left or stop != reason or widened != str(wide).lower()
                or int(offers) != calls):
            raise ValueError("Решение расходится с журналом")
        extra = sum(i >= len(public) for i in used)
        totals[mode].update(cases=1, right=int(left == (key,)), wrong=int(len(left) == 1 and key not in left),
                            unresolved=int(len(left) != 1), reads=len(used), offers=int(offers), extra=extra,
                            second=int(extra > 1), wider=int(widened == "true"), **{stop: 1})


def replay(cp, public, routes, table, forecasts):
    # Одинаковый тип и значение получают один код. Присваиваем номера
    # сначала по прогнозам. Программа на JVM не получает ключ цели.
    codes = {}

    def encode(row):
        return ",".join(str(codes.setdefault(gap.tagged(x), len(codes))) for x in row)

    entries = ",".join(fn for fn, _ in public)
    rows = ["\t".join(["map", entries, *map(encode, forecasts.values())])]
    cases = list(orders(len(public)))
    for observed in table.values():
        for _, budget, order in cases:
            rows.append(f"run\t{budget}\t{','.join(map(str, order))}\t{encode(observed)}")
    output = subprocess.run(["java", "-cp", cp, "com.uroboros.will.GapStudyKt"],
                            input="\n".join(rows) + "\n", text=True, stdout=subprocess.PIPE,
                            check=True, timeout=90)
    lines = iter(output.stdout.splitlines())
    totals = defaultdict(lambda: defaultdict(Counter))
    for key, observed in table.items():
        for series, budget, order in cases:
            inspect_trial(lines, forecasts, observed, routes, public, order, budget, key, totals[series])
    if next(lines, None) is not None:
        raise ValueError("Лишний журнал")
    return totals


def experiment():
    sys.path.insert(0, str(HERE.parents[1] / "judge-stand"))
    try:
        from check_resume import tote_runtime
    finally:
        sys.path.pop(0)
    samples, public, rows, _ = gap.prepare()
    report = {}
    total = {}
    with tote_runtime(HERE / "GapCycle.kt", HERE / "GapStudy.kt") as (_, cp), tempfile.TemporaryDirectory() as work:
        folders = gap.lab.build(Path(work), samples, {})
        for name in gap.lab.SOURCES:
            routes, tables = gap.run_tables(samples, folders, name, rows[name])
            for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
                stats = replay(cp, public[name], routes, tables[lang], tables[peer])
                report[name + "/" + lang] = stats
                for series, modes in stats.items():
                    target = total.setdefault(lang, {}).setdefault(series, defaultdict(Counter))
                    for mode, counts in modes.items():
                        target[mode].update(counts)
    report["total"] = total
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
