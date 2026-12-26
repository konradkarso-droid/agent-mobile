"""Парный опыт с коротким кодом, уточнением TOTE и двумя досками.
Контроль и оценка используют отдельные запуски той же реализации.
Общие ошибки самой программы таким способом не исключаются."""
from collections import Counter, defaultdict
from itertools import product
import json
from pathlib import Path
import tempfile

import code_gap_map as gap
from research_gap import engine
from source_check import Scope, Trace, Receipt
from task_review import investigate, review
from task_scale import TASKS, Scale, dictionary
from task_scale_study import questions, train


def score(stats, outcome, expected, verdict="RAW", checks=0):
    ready = outcome.status == "READY"
    right = ready and outcome.answer == expected
    allowed = ready and verdict in ("FIT", "RAW")
    stats.update(cases=1, search=len(outcome.receipts), checks=checks,
                 right=int(allowed and right), missed=int(allowed and not right),
                 waiting=int(not allowed and verdict != "VETO"),
                 rejected=int(verdict == "VETO" and not right),
                 false_veto=int(verdict == "VETO" and right))


def series():
    return defaultdict(lambda: defaultdict(Counter))


def run_case(send, models, revision, observed, control, truth, totals, damage=None):
    scopes = tuple(Scope("shipping", revision, q) for q in questions(100))
    closed = dict(zip(questions(201), control, strict=True))
    graph = {"execution": (), "copy": ("execution",), "rerun": ()}

    def read(scope):
        i = scopes.index(scope)
        return Receipt(Trace(scope, "execution", f"open-{i}"), observed[i] ^ (i == damage))

    def candidates(scope):
        return [Trace(scope, source, f"{source}-{scope.question}") for source in ("copy", "rerun")]

    def check(route):
        if route.source != "rerun":
            raise ValueError("Копия не может подтверждать исходное измерение")
        return Receipt(route, closed[route.scope.question])

    for name, (small, wide) in models.items():
        stats = totals[name]
        initial, final = investigate(send, small, wide, scopes, read)

        def audit(label, model, decision, mode="support"):
            verdict, cost = review(send, model, scopes, decision, graph, candidates, check, mode=mode)
            score(stats[label], decision, expected, verdict, cost)

        expected = TASKS[name](truth)
        score(stats["task"], final, expected)
        audit("support", wide, final)
        if damage is not None:
            audit("first", wide, final, "first")
            audit("all", wide, final, "all")
            continue
        score(stats["short"], initial, expected)
        audit("narrow_check", small, initial)
        audit("guard", wide, initial)
        for label, kwargs in (("one", {"extra": 1}), ("coverage", {"policy": "coverage"})):
            _, decision = investigate(send, small, wide, scopes, read, **kwargs)
            score(stats[label], decision, expected)
        direct = wide.run(scopes, read)
        score(stats["direct"], direct, expected)
        audit("direct_support", wide, direct)


def experiment():
    samples, _, _, _ = gap.prepare(include_reserve=False)
    report = {}
    with tempfile.TemporaryDirectory() as work, engine() as send:
        folders = gap.lab.build(Path(work), samples, {})
        for src, dst in (("python", "kotlin"), ("kotlin", "python")):
            signatures = train(folders, samples[src, "expenses"], src)
            target = samples[dst, "shipping"]
            gap.align(samples[src, "shipping"], target, questions(100))
            if (target.sites != ("Bonus.eligible", "Shipping.meets") or
                    set(target.versions) != set(product((">", ">=", "<", "<="), repeat=2))):
                raise ValueError("Неизвестный состав исходной серии")
            models = {task: (Scale(dictionary(signatures, signatures), task),
                             Scale(dictionary(None, signatures), task)) for task in TASKS}
            runs = {label: series() for label in ("real", "extra", "damaged")}
            for key, files in target.versions.items():
                revision = gap.project.describe("shipping", {p: dst for p in sorted(files)}, files)[1]
                observed, control, truth = (gap.lab.run(folders, "shipping", key, dst, questions(n))
                                            for n in (100, 201, -37))
                run_case(send, models, revision, observed, control, truth, runs["real"])
                # По одному разу меняем каждую из шести позиций, даже
                # если её никогда не запросят. В контроль помеха не попадает.
                for i in range(6):
                    run_case(send, models, revision, observed, control, truth, runs["damaged"], i)
            additions = sorted(set(product((False, True), repeat=3)) - signatures)
            for i, (delivery, bonus) in enumerate(product(additions, sorted(signatures))):
                row = delivery + bonus
                run_case(send, models, f"synthetic-{i}", row, row, row, runs["extra"])
            report[dst] = runs
    return report


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
