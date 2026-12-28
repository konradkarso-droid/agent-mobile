"""Сравнение способов D02. Читаем доверенные учебные программы до
моделирования повреждения канала. Список версий берём с другого языка.
Матрица решений отделена от настоящих попыток записи во временное Кольцо.
"""
from collections import Counter, defaultdict
import json
from pathlib import Path
from statistics import median
import tempfile
from time import process_time_ns

import code_gap_map as gap
from gate_methods import Result, inspect
from gate_objection import code_profile
from gate_objection_study import check
from gate_sources_study import challenge_lesson, paths, switch
from research_gap import engine
from source_check import Receipt, Scope, Trace
from task_scale import Scale, dictionary
from task_scale_study import questions, train
from task_transfer import Case

# Условия опыта объявлены до запуска. Семь единиц хватает на разбор текста
# и две пары. Пять — на две пары и контроль канала.
POLICIES = ("one", "change", "free", "quick", "guarded", "auto")
INPUTS = {
    "shipping": questions(503),
    "ledger": tuple(("balance", args) for args in ((8,), (8, 3, -1), (8, -3, 5, 1))),
    "expenses": tuple(("qualifies", args) for _, args in questions(503)[:3])
                + (("subtotal", (7, 3)), ("subtotal", (7, 5)),
                   ("payable", (7, 3, 7)), ("payable", (7, 5, 7))),
}


def unchanged(row):
    return row


def evidence(name, revision, lang, files, raw, direct, *, linked=False, transmit=unchanged):
    graph = paths("separate")
    graph["probe"] = ()
    if direct is not None:
        graph["change"] = ("execution",) if linked else ()
    if files is not None:
        graph["source-code"] = ()
    originals = tuple(Trace(Scope(name, revision, ("initial", (origin,))), origin, origin)
                      for origin in ("execution", "check", "repeat"))

    def read(trace):
        method, requests = trace.scope.question
        if method == "source-code":
            value = code_profile(lang, revision, files)
            if value is None:
                return None
        elif method == "change":
            i, j = (INPUTS[name].index(req) for req in requests)
            delivered = transmit(direct)
            value = int(delivered[j]) - int(delivered[i])
        elif method == "control":
            value = transmit(requests)
        else:
            value = raw[INPUTS[name].index(requests[0])]
        return Receipt(trace, value)

    return originals, graph, read


def account(stats, result, correct):
    stats.update(cases=1, spent=result.spent, steps=len(result.steps))
    stats.update(result.steps)
    stats["good" if correct else "bad"] += 1
    stats[{("PASS", True): "accepted", ("PASS", False): "false",
           ("VETO", True): "rejected", ("VETO", False): "caught",
           ("DEFER", True): "delayed", ("DEFER", False): "unresolved"}[result.status, correct]] += 1


def matrix(name, lang, material, profiles):
    """Каждая совместимая ложная версия против каждой настоящей. Отдельно
    считаем правильные заявления. В обычной пробе сохраняется общий сбой."""
    tally = defaultdict(Counter)
    samples = defaultdict(list)
    for revision, files, actual, direct in material:
        for claim in profiles:
            args = evidence(name, revision, lang, None, claim, direct)
            for policy in POLICIES:
                result = inspect(INPUTS[name], claim, profiles, *args, budget=5, policy=policy)
                account(tally[policy], result, claim == actual)
            if claim != actual:
                continue
            # Цена выбора, без чтения, исполнения и сверки на устройстве.
            # На каждую редакцию один верный профиль. Все ответы совпадают.
            for repeat in range(7):
                start = repeat % len(POLICIES)
                for policy in POLICIES[start:] + POLICIES[:start]:
                    elapsed = 0

                    def timed(q):
                        nonlocal elapsed
                        t = process_time_ns()
                        r = args[-1](q)
                        elapsed += process_time_ns() - t
                        return r

                    t = process_time_ns()
                    inspect(INPUTS[name], claim, profiles, *args[:2], timed, budget=5, policy=policy)
                    samples[policy].append(process_time_ns()-t-elapsed)
    costs = {k: sum(median(v[i:i+7]) for i in range(0, len(v), 7)) for k, v in samples.items()}
    return dict(counts=tally, cpu_ns=costs, samples=samples)


def ring_study(send, lang, material, profiles, history, forms):
    totals = defaultdict(Counter)
    runs = defaultdict(Counter)
    wide = Scale(dictionary(None, forms), "profile")
    base = {s: Scale(dictionary(forms-{s}, forms), "profile") for s in forms}
    for revision, files, actual, direct in material:
        initial, control, repeat, truth = history[revision]
        if initial != actual or truth != actual:
            raise ValueError("Разные ответы на эквивалентных входах")
        for damaged in (False, True):
            def channel(row):
                return switch(row, 1) if damaged else row

            case = Case(revision, channel(initial))
            for route in ("both", "contrast", "ordinary", "linked", "hidden", "hidden_code",
                          "clean_probe", "changed_probe", "selective", "upstream"):
                code = files if route in ("both", "hidden_code") else None
                raw = (actual if route == "clean_probe" else
                       switch(actual, 1) if route == "changed_probe" else channel(actual))
                def transmit(row):
                    # Та же функция для рабочих показаний и контрольной
                    # посылки. Избирательный сбой не задевает ровную строку.
                    if route in ("hidden", "hidden_code") or (route == "selective" and row[0] != row[2]):
                        return channel(row)
                    return row

                before = channel(direct) if route == "upstream" else direct
                checks = evidence("shipping", revision, lang, code, raw,
                                  None if route == "ordinary" else before,
                                  linked=route == "linked", transmit=transmit)
                for policy in ("previous", "one", "free", "zeros", "quick", "guarded", "auto"):
                    if policy == "zeros" and route not in ("hidden", "selective", "upstream"):
                        continue
                    if policy == "previous" and route not in ("both", "contrast"):
                        continue
                    key = f"{route}/{policy}"
                    observed = []

                    def guard(subject, result, graph):
                        if result.status != "READY" or result.answer != subject.row:
                            raise ValueError("Невоспроизводимое заявление")
                        if policy == "previous":
                            decision, log = check(subject, forms-{subject.row[:3]}, lang,
                                                  graph, raw, code, "diverse", result.answer)
                            steps = tuple("source-code" if i == "source-code" else "probe" for i in log)
                            observed.append((steps, len(steps)+2*steps.count("source-code")))
                            return "VETO" if decision.endswith("_VETO") else decision
                        verdict = inspect(INPUTS["shipping"], result.answer, profiles, *checks, policy=policy)
                        observed.append((verdict.steps, verdict.spent))
                        return verdict.status

                    outcome, stored = challenge_lesson(
                        send, lang, case, channel(control), channel(repeat), forms,
                        base[case.row[:3]], wide, "all_wrong" if damaged else "clean", guard=guard)
                    steps, price = observed.pop()
                    runs[key][" / ".join(steps) or "-"] += 1
                    if not stored and outcome not in ("VETO", "DEFER"):
                        raise ValueError("Решение Кольца требует отдельного учёта")
                    account(totals[key], Result("PASS" if stored else outcome, steps, price, None),
                            case.row[:3] == truth[:3])
    return dict(counts=totals, paths=runs)


def experiment():
    samples, _, _, _ = gap.prepare(include_reserve=False)
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        folders = gap.lab.build(Path(work), samples, {})
        for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
            results = report[lang] = {}
            for name, inputs in INPUTS.items():
                target = samples[lang, name]
                gap.align(samples[peer, name], target, inputs)
                profiles = tuple(gap.lab.run(folders, name, key, peer, inputs)
                                 for key in samples[peer, name].versions)
                material, history = [], {}
                for key, files in target.versions.items():
                    revision = gap.project.describe(name, {p: lang for p in sorted(files)}, files)[1]
                    actual = gap.lab.run(folders, name, key, lang, inputs)
                    # Ещё одно исполнение. Для магазина меняем порог.
                    other = questions(701) if name == "shipping" else inputs
                    direct = gap.lab.run(folders, name, key, lang, other)
                    if actual != direct:
                        raise ValueError("Контрольный вход не сохраняет профиль")
                    material.append((revision, files, actual, direct))
                    if name == "shipping":
                        history[revision] = tuple(gap.lab.run(folders, name, key, lang, questions(n))
                                                  for n in (100, 201, 100, -37))
                if len(set(profiles)) != len(profiles) or {r[2] for r in material} != set(profiles):
                    raise ValueError("Неполная или неоднозначная таблица")
                results[name] = matrix(name, lang, material, profiles)
                if name == "shipping":
                    forms = train(folders, samples[peer, "expenses"], peer)
                    results["ring"] = ring_study(send, lang, material, profiles, history, forms)
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
