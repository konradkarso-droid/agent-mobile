"""Воспроизведение общего сбоя перед записью P06 на доверенных примерах.
Граф намеренно скрывает связь испорченных измерений. Оценочные ответы
и ключ версии не передаются ни доскам, ни проверке текста программы.
"""
from collections import Counter, defaultdict
import json
from pathlib import Path
import tempfile

import code_gap_map as gap
from gate_objection import challenge, code_profile
from gate_sources_study import challenge_lesson, paths, run, switch
from research_gap import engine
from source_check import Receipt, Trace
from task_review import witness
from task_scale import Scale, TASKS, dictionary
from task_scale_study import questions, train
from task_transfer import Case


def check(case, forms, language, graph, fresh, files, policy, claim):
    # Повторный запуск мог пользоваться прежним трактом сбора.
    # Его совпадение не подтверждает независимость от кода.
    graph = dict(graph, probe=(), copy=("execution",), **{"source-code": ()})
    original = []
    for i, scope in enumerate(case.scopes):
        original += [Trace(scope, "execution", f"open-{i}"),
                     Trace(witness(scope), "check", f"check-{i}"),
                     Trace(scope, "repeat", f"repeat-{i}")]

    def candidates(scope):
        pos = questions(503).index(scope.question)
        return Trace(scope, "copy", f"alias-{pos}"), Trace(scope, "probe", f"probe-{pos}")

    def read(trace):
        if trace.source != "probe":
            raise ValueError("Копия не должна участвовать")
        return Receipt(trace, fresh[questions(503).index(trace.scope.question)])

    return challenge(case.scopes, claim, forms, language, graph, original,
                     candidates, read, lambda: files, policy=policy)


def compare(send, language, forms, cases, observations):
    # Воспроизводим и прежний Суд на тех же байтах, включая его ошибки.
    legacy = run(send, language, forms, cases)
    base = {s: Scale(dictionary(forms-{s}, forms), "profile") for s in forms}
    wide = Scale(dictionary(None, forms), "profile")
    lessons, stress = defaultdict(Counter), defaultdict(Counter)
    for original, checks, replay, truth in cases:
        revision = original.scopes[0].revision
        fresh, files = observations[revision]
        # Оценка вклада одного текста. Она ничего не разрешает записать.
        code = code_profile(language, revision, files)
        stress["code_only"].update(cases=1, matches=int(code == original.row),
                                   catches=int(code is not None and code != switch(original.row, 1)))
        for name, damaged, shared, with_code, strategy in (
                ("clean", False, False, True, "diverse"),
                ("clean_missing", False, False, False, "diverse"),
                ("fresh", True, False, True, "diverse"),
                ("queue_shared", True, True, True, "queue"),
                ("diverse_shared", True, True, True, "diverse"),
                ("shared_missing", True, True, False, "diverse")):
            case = Case(revision, switch(original.row, 1)) if damaged else original
            readings = switch(fresh, 1) if shared else fresh
            stats = lessons[name]

            def guard(subject, result, graph):
                if result.status != "READY" or result.answer != subject.row:
                    raise ValueError("Нет воспроизводимого полного профиля")
                decision, log = check(subject, forms-{subject.row[:3]}, language, graph,
                                      readings, files if with_code else None, strategy, result.answer)
                if len(log) > 3:
                    raise ValueError("Превышено число дополнительных проверок")
                stats.update(extra=len(log), code=int("source-code" in log))
                return decision

            outcome, stored = challenge_lesson(
                send, language, case, switch(checks, 1) if damaged else checks,
                switch(replay, 1) if damaged else replay, forms, base[case.row[:3]],
                wide, "all_wrong" if damaged else "clean", guard=guard)
            stats.update(cases=1, **{outcome: 1}, stored=int(stored),
                         wrong_saved=int(stored and case.row[:3] != truth[:3]))

        # Отдельная серия на полных наблюдениях: одиночный сбой в любой
        # позиции. Число затронутых ответов не равно числу записей Кольца.
        for i in range(6):
            row = switch(original.row, i)
            case = Case(revision, row)
            affected = sum(task(row) != task(truth) for task in TASKS.values())
            family = "familiar" if row[:3] in forms and row[3:] in forms else "novel"
            for mode, readings, source in [("fresh", fresh, files),
                                           ("shared", switch(fresh, i), files),
                                           ("missing", switch(fresh, i), None)]:
                verdict, _ = check(case, forms, language, paths("separate"), readings,
                                   source, "diverse", row)
                stress[mode].update(cases=1, answers=affected, **{verdict: affected,
                                    family+"_"+verdict: affected})
    return dict(legacy=legacy, lessons=lessons, stress=stress)


def experiment():
    samples, _, _, _ = gap.prepare(include_reserve=False)
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        folders = gap.lab.build(Path(work), samples, {})
        for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
            forms = train(folders, samples[peer, "expenses"], peer)
            target = samples[lang, "shipping"]
            gap.align(samples[peer, "shipping"], target, questions(100))
            cases, observations = [], {}
            for key, files in target.versions.items():
                revision = gap.project.describe("shipping", {p: lang for p in sorted(files)}, files)[1]
                row, checks, repeat, truth, fresh = (
                    gap.lab.run(folders, "shipping", key, lang, questions(n))
                    for n in (100, 201, 100, -37, 503))
                cases.append((Case(revision, row), checks, repeat, truth))
                observations[revision] = fresh, files
            if len(cases) != 16 or {c.row for c, *_ in cases} != set(dictionary(forms, forms)):
                raise ValueError("Не все исходные варианты")
            report[lang] = compare(send, lang, forms, cases, observations)
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
