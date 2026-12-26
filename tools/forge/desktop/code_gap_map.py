"""P06. Различение версий трёх парных проектов по результатам вызовов.
Сначала известна таблица поведения другого языка на тех же входах.
Новые ответы открываются только по выбранным вопросам. Это стендовая
проверка переноса при готовой библиотеке, без выдачи исправления."""
from collections import Counter
from dataclasses import dataclass
from itertools import combinations, product
import json
from pathlib import Path
import tempfile

import code_gap_fixtures as lab
import integer_ops
import mixed
import project
import repair_project as repair
from gap_map import WIDTH, priority


def tagged(value):
    # В Python равенство 1 и True не означает одинаковый тип результата.
    return type(value), value


def split(keys, forecasts, available):
    """Различимые пары пересчитываются после каждого ответа. Старые
    разбиения и повторы одного разбиения не увеличивают доступность."""
    pairs = tuple(combinations(keys, 2))
    profiles = {i: frozenset((a, b) for a, b in pairs
                             if tagged(forecasts[a][i]) != tagged(forecasts[b][i]))
                for i in available}
    counts = Counter(pair for part in set(profiles.values()) for pair in part)
    return profiles, counts, len(pairs)


def choose(keys, forecasts, order, routes, policy, width):
    """На структурном уровне известен владелец операции. Маршрут связывает
    его с открытым входом. Один ответ может уточнить несколько операторов."""
    if policy == "queue":
        return order[:width]
    if policy == "route":
        active = {j for j in range(len(keys[0])) if len({k[j] for k in keys}) > 1}
        return tuple(sorted(order, key=lambda i: -len(active & routes[i]))[:width])
    if policy not in ("slide", "last", "free", "rare", "coverage"):
        raise ValueError("Неизвестный порядок")
    profiles, counts, total = split(keys, forecasts, order)
    distinct = len(set(profiles.values()))
    scattered = policy in ("free", "rare", "coverage") or policy == "last" and len(keys) <= WIDTH
    best, choice = None, ()
    # Предпочитаем короткий пакет при одинаковом разделении. При подсчёте
    # объединяем пары, чтобы три похожих теста не дали тройного выигрыша.
    for n in range(1, min(width, len(order)) + 1):
        for positions in combinations(range(len(order)), n):
            if not scattered and positions[-1] - positions[0] >= WIDTH:
                continue
            batch = tuple(order[k] for k in positions)
            pairs = frozenset().union(*(profiles[i] for i in batch))
            if not pairs:
                continue
            policy_key = policy if policy in ("rare", "coverage") else "map"
            score = priority(int(len(pairs) == total), pairs, counts, distinct, policy_key)
            if best is None or score > best:
                best, choice = score, batch
    return choice


@dataclass(frozen=True)
class Result:
    keys: tuple
    batches: tuple
    stop: str


def identify(forecasts, order, routes, policy, read, *, width=WIDTH, budget=64, extra=()):
    """Сохраняем совместные варианты целиком. Из пропуска ответа нельзя
    заключить, что оператор неверен. Дополнительная проба только при тупике."""
    if (type(width) is not int or not 1 <= width <= WIDTH or type(budget) is not int or budget < 0
            or len(routes) > 128 or not forecasts or len(set(order + extra)) != len(order + extra)
            or any(type(i) is not int or not 0 <= i < len(routes) for i in order + extra)
            or any(len(row) != len(routes) or not all(map(repair.scalar, row)) for row in forecasts.values())):
        raise ValueError("Некорректная таблица проверок")
    keys, batches = tuple(forecasts), []
    while len(keys) > 1:
        if not budget:
            return Result(keys, tuple(batches), "budget")
        batch = choose(keys, forecasts, order, routes, policy, min(width, budget))
        if not batch and extra:
            batch = choose(keys, forecasts, extra, routes, "free", 1)
            extra = ()
        if not batch:
            return Result(keys, tuple(batches), "ambiguous")
        answer = read(batch)
        if len(answer) != len(batch) or any(not repair.scalar(x) for x in answer):
            raise ValueError("Неполная проверка")
        batches.append(batch)
        budget -= len(batch)
        keys = tuple(k for k in keys if all(tagged(forecasts[k][i]) == tagged(x)
                                             for i, x in zip(batch, answer)))
        if not keys:
            return Result((), tuple(batches), "conflict")
        order = tuple(i for i in order if i not in batch)
    return Result(keys, tuple(batches), "unique")


def probes(name):
    """Объявленные малые числа. Включают равенство аргументов и значение
    по обе стороны порога. Содержимое открытых и контрольных тестов не нужно."""
    for fn, arity in lab.ENTRIES[name].items():
        if arity:
            for args in product((2, 3, 5), repeat=arity):
                yield fn, args


def align(a, b, rows):
    if (a.sites != b.sites or a.routes != b.routes or a.versions.keys() != b.versions.keys()):
        raise ValueError("Не совпадают владельцы, варианты или зависимости")
    # Контроль функциональной карты по реальным исполнениям проводится
    # отдельно. Статический путь допускает неисполненную ветвь.
    return tuple(frozenset(i for i, owner in enumerate(a.sites) if owner in a.routes[fn])
                 for fn, _ in rows)


def portable(fn, args):
    """Только закреплённые версии. Проверяем до сверки даже промежуточный
    результат каждого допустимого варианта, пока его ещё нельзя исключить."""
    if not all(map(integer_ops.int32, args)):
        return False
    if fn == "balance":
        for op in (integer_ops.ADD, integer_ops.SUB):
            amount = args[0]
            for delta in args[1:]:
                pair = integer_ops.compare(op, amount, delta)
                if pair["status"] != "same":
                    return False
                amount = pair["python"]
    if fn in ("subtotal", "payable"):
        a, b = args[:2]
        return all(map(integer_ops.int32, (a + b, a - b, a * b)))
    return True


def stress(folders):
    # Проверяем на самих двух версиях счёта. В обычный подбор эти
    # значения не попадают. У Kotlin разные операции могут дать один ноль.
    row = ("balance", (-(2**31), -(2**31)))
    observed = {}
    for language in ("python", "kotlin"):
        observed[language] = {(op,): lab.run(folders, "ledger", (op,), language, (row,), overflow=True)
                              for op in ("+=", "-=")}
    # Намеренно смотрим, что дало бы совпадение без проверки диапазона.
    raw = tuple(k for k, v in observed["python"].items() if v == observed["kotlin"][("+=",)])
    if portable(*row) or raw != (("-=",),):
        raise RuntimeError("Не воспроизведена ошибка переноса")
    return dict(blocked=True, unguarded=raw,
                values={lang: {k[0]: v[0] for k, v in rows.items()} for lang, rows in observed.items()})


def verify_routes(table, routes):
    for i, route in enumerate(routes):
        seen = {}
        for key, answers in table.items():
            projection = tuple(key[j] for j in sorted(route))
            value = tagged(answers[i])
            if seen.setdefault(projection, value) != value:
                raise ValueError("Изменение результата вне предсказанного пути")


def next_step(result, forecasts, available, reserve):
    """Диагноз по оставшимся прогнозам. Бюджет на новый вызов не выдаём."""
    if len(result.keys) < 2:
        return result.stop
    for label, inputs in (("open", available), ("reserve", reserve)):
        if any(len({tagged(forecasts[k][i]) for k in result.keys}) > 1 for i in inputs):
            return label
    return "unknown"


def best_remaining(table, size):
    """После опыта перебираем все наборы открытых ответов. Для каждой
    версии считаем, сколько кандидатов останется даже в лучшем случае.
    Подбору этот недостижимый заранее выбор вопросов не передаётся."""
    limits = []
    for n in range(size + 1):
        best = {k: len(table) for k in table}
        for indices in combinations(range(size), n):
            patterns = {k: tuple(tagged(row[i]) for i in indices) for k, row in table.items()}
            counts = Counter(patterns.values())
            for key, pattern in patterns.items():
                best[key] = min(best[key], counts[pattern])
        limits.append(Counter(best.values()))
    return limits


def measure(table, other, routes, size):
    """Повторяем задачу для каждой скрытой версии и всех циклических
    сдвигов открытых примеров. Эталон версии доступен только при оценке."""
    report = {"after_three": Counter(), "after_removal": Counter()}
    reserve = tuple(range(size, len(routes)))
    for key, answers in table.items():
        def read(batch):
            return tuple(answers[i] for i in batch)

        for start in range(size):
            order = tuple((start + j) % size for j in range(size))
            for width in range(1, WIDTH + 1):
                for policy in ("queue", "route", "slide", "rare", "last", "free", "coverage"):
                    result = identify(other, order, routes, policy, read, width=width)
                    stats = report.setdefault(policy + str(width), Counter())
                    short = identify(other, order, routes, policy, read, width=width, budget=3)
                    if policy == "coverage" and width == 1:
                        step = next_step(short, other, order, reserve)
                        report["after_three"][f"{step}/{len(short.keys)}"] += 1
                    stats.update(trials=1, under_three=int(short.keys == (key,)),
                                 wrong_three=int(len(short.keys) == 1 and key not in short.keys),
                                 missed_three=int(len(short.keys) != 1), requests=len(result.batches),
                                 reads=sum(map(len, result.batches)), right=int(result.keys == (key,)),
                                 wrong=int(len(result.keys) == 1 and key not in result.keys),
                                 missed=int(len(result.keys) != 1))
        # Убираем по одному тесту без подсказки, какая версия скрыта.
        for omitted in range(size):
            order = tuple(i for i in range(size) if i != omitted)
            for mode, extra in (("missing", ()), ("replace", reserve)):
                result = identify(other, order, routes, "last", read, extra=extra)
                if mode == "missing":
                    step = next_step(result, other, order, reserve)
                    report["after_removal"][f"{step}/{len(result.keys)}"] += 1
                report.setdefault(mode, Counter()).update(
                    trials=1, right=int(result.keys == (key,)), missed=int(len(result.keys) != 1),
                    wrong=int(len(result.keys) == 1 and key not in result.keys),
                    extra=sum(i >= size for batch in result.batches for i in batch))
    report["best_remaining"] = best_remaining(table, size)
    return report


def prepare(*, include_reserve=True):
    samples, public, rows, suites = {}, {}, {}, {}
    for name in lab.SOURCES:
        suite = mixed.read_controls(project.HERE / name / "tests.json")
        suites[name] = suite
        public[name] = lab.inputs(name, suite)
        rows[name] = public[name] + (tuple(probes(name)) if include_reserve else ())
        if not all(portable(*row) for row in rows[name]):
            raise ValueError("Разные правила вычисления на этих входах")
        if len(set(rows[name])) != len(rows[name]):
            raise ValueError("Дополнительная проба повторяет открытую")
        for lang in ("python", "kotlin"):
            samples[lang, name] = lab.snapshot(name, lang, suite)

    return samples, public, rows, suites


def run_tables(samples, folders, name, inputs):
    left, right = samples["python", name], samples["kotlin", name]
    routes = align(left, right, inputs)
    tables = {}
    for lang in ("python", "kotlin"):
        tables[lang] = {key: lab.run(folders, name, key, lang, inputs) for key in left.versions}
        verify_routes(tables[lang], routes)
    return routes, tables


def experiment():
    samples, public, rows, suites = prepare()
    report, choices, errors = {}, {}, {}
    with tempfile.TemporaryDirectory() as work:
        implicit = lab.snapshot("shipping", "kotlin", suites["shipping"], implicit=True)
        align(samples["kotlin", "shipping"], implicit, rows["shipping"])
        bare = implicit.versions
        folders = lab.build(Path(work), samples, bare)
        for name in lab.SOURCES:
            left = samples["python", name]
            routes, tables = run_tables(samples, folders, name, rows[name])
            if name == "shipping":
                # Убираем только явное this. Эти ответы не участвуют
                # в выборе примера, подсказках и контроле исправления.
                windows = Counter(lab.lexical(Path(work), bare, "kotlin"))
                comparisons = 0
                for key in bare:
                    actual = lab.run(folders, "bare", key, "kotlin", rows[name])
                    if tuple(map(tagged, actual)) != tuple(map(tagged, tables["kotlin"][key])):
                        raise ValueError("При удалении this изменился ответ")
                    comparisons += len(actual)
                report["without_this"] = dict(ambiguous_windows=sum(n for n in windows.values() if n > 1),
                                              structural=len(bare), matched=comparisons)
            # Уровень лексем знает замены операторов, но теряет владельцев.
            lexical = Counter(tuple(sorted(k)) for k in left.versions)
            expected = suites[name]
            size = len(public[name])
            for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
                windows = Counter(lab.lexical(Path(work), samples[lang, name].versions, lang))
                stats = measure(tables[lang], tables[peer], routes, size)
                result = identify(tables[peer], tuple(range(size)), routes, "last",
                                  lambda ids: tuple(expected[i][2] for i in ids))
                stats["project"] = dict(
                    versions=len(left.versions), ambiguous_lexical=sum(n for n in lexical.values() if n > 1),
                    ambiguous_windows=sum(n for n in windows.values() if n > 1),
                    sites=list(left.sites), runs=len(rows[name]) * len(left.versions),
                    stop=result.stop, selected=result.keys, reads=sum(map(len, result.batches)))
                # Отдельный отрицательный контроль. Ответы двух языков
                # совпадают, но хотя бы одно требование владельца нарушено.
                errors[lang, name] = tuple(
                    k for k, values in tables[lang].items()
                    if all(tagged(x) == tagged(y) for x, y in zip(values[:size], tables[peer][k]))
                    and any(tagged(x) != tagged(row[2]) for x, row in zip(values, expected)))
                report[name + "/" + lang] = stats
                if len(result.keys) == 1:
                    choices[lang, name] = result.keys[0]

        # Только после фиксации всех решений запускаем кандидатов заново.
        # Ни корректировка, ни запасная попытка по ответу контроля не допускаются.
        controls = {name: mixed.read_controls(project.HERE / name / "controls.json") for name in lab.SOURCES}
        for (lang, name), key in choices.items():
            tests = suites[name]
            control = controls[name]
            checks = lab.inputs(name, control)
            if set(checks).intersection(rows[name]):
                raise ValueError("Контроль пересекается с выбором")
            stats = report[name + "/" + lang]["project"]
            for label, inputs, suite in (("open", public[name], tests), ("control", checks, control)):
                actual = lab.run(folders, name, key, lang, inputs)
                matches = sum(tagged(x) == tagged(case[2]) for x, case in zip(actual, suite))
                stats[label] = matches, len(actual)
                if matches != len(actual):
                    stats["stop"] = label + "_failed"
                    break
            else:
                stats["stop"] = "verified"
        # По этим наблюдениям не меняем выбор. Цена дополнительных
        # запусков имитации общей ошибки отделена от проверки кандидата.
        for (lang, name), keys in errors.items():
            tests = controls[name]
            checks = lab.inputs(name, tests)
            missed = []
            for key in keys:
                actual = lab.run(folders, name, key, lang, checks)
                if all(tagged(x) == tagged(row[2]) for x, row in zip(actual, tests)):
                    missed.append(key)
            report[name + "/" + lang]["audit"] = dict(
                shared=len(keys), rejected=len(keys) - len(missed), missed=missed)
        # Отдельная проба после разбора промаха. Не засчитываем её
        # в исходные контрольные ответы и не используем для подбора.
        for lang in ("python", "kotlin"):
            name = "shipping"
            audit = report[name + "/" + lang]["audit"]
            probe = (("bonus", (43, 42)),)
            audit["extra_rejected"] = sum(lab.run(folders, name, key, lang, probe)[0] is False
                                          for key in audit["missed"])
            if (lang, name) in choices:
                audit["extra_pass"] = lab.run(folders, name, choices[lang, name], lang, probe)[0] is True
        report["overflow"] = stress(folders)
    report["total"] = {}
    for lang in ("python", "kotlin"):
        metrics = {"audit": Counter()}
        for name in lab.SOURCES:
            case = report[name + "/" + lang]
            for label, stats in case.items():
                if isinstance(stats, Counter):
                    metrics.setdefault(label, Counter()).update(stats)
            audit = case["audit"]
            metrics["audit"].update(shared=audit["shared"], rejected=audit["rejected"],
                                    missed=len(audit["missed"]))
        report["total"][lang] = metrics
    return report


if __name__ == "__main__":
    results = experiment()
    print(json.dumps(results, indent=2))
    if any(v["project"]["stop"] != "verified" for v in results.values() if "project" in v):
        raise SystemExit("Не все выбранные версии прошли проверку")
