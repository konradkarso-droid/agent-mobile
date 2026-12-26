"""P06. Парное исследование построенных вопросов. Одна JVM ведёт TOTE
и слушание, ответы исполняемых копий остаются на стороне опыта."""
from collections import Counter, defaultdict
from contextlib import contextmanager
from dataclasses import dataclass
from functools import lru_cache
from itertools import combinations
import json
from pathlib import Path
import subprocess
import sys
import tempfile

import code_gap_map as gap
from construct_probe import Lessons, Transfer, challenge, construct, review_index

HERE = Path(__file__).resolve().parent


@contextmanager
def engine():
    sys.path.insert(0, str(HERE.parents[1] / "judge-stand"))
    try:
        from check_resume import tote_runtime
    finally:
        sys.path.pop(0)
    with tote_runtime(HERE / "GapCycle.kt", HERE / "ResearchStudy.kt", HERE / "CalendarStudy.kt") as (_, cp):
        with subprocess.Popen(["java", "-cp", cp, "com.uroboros.will.ResearchStudyKt"],
                              stdin=subprocess.PIPE, stdout=subprocess.PIPE, text=True) as proc:
            def exchange(*args):
                print(*args, sep="\t", file=proc.stdin, flush=True)
                reply = proc.stdout.readline()
                if not reply:
                    raise RuntimeError("Нет решения TOTE")
                return reply.rstrip("\r\n").split("\t")
            try:
                yield exchange
            finally:
                proc.stdin.close()
                if proc.wait(timeout=10):
                    raise RuntimeError("Ошибка JVM")


@dataclass(frozen=True)
class Decision:
    winner: tuple
    fork: tuple
    questions: tuple
    answers: tuple
    reads: int
    stop: str


def trial(send, sites, public, order, forecasts, observed, read, fault):
    keys = tuple(forecasts)
    codes = {}

    def encode(v):
        return codes.setdefault(gap.tagged(v), len(codes))

    def column(values):
        return ",".join(str(encode(v)) for v in values)

    fields = send("trial", ",".join(fn for fn, _ in public), ",".join(map(str, order)),
                  *(column(row) for row in forecasts.values()))
    left, fork, questions, answers, used = keys, (), [], [], []
    while fields[0] != "done":
        command, data = fields
        if command == "build":
            if tuple(keys[int(i)] for i in data.split(",")) != left or len(used) >= 4:
                raise ValueError("Нарушена область построения")
            if any(len({gap.tagged(forecasts[k][i]) for k in left}) > 1 for i in order):
                raise ValueError("Остался открытый способ различить версии")
            if not fork:
                fork = left
            q = construct(sites, left, [public[i] for i in order] + [x.row for x in questions])
            if q is None:
                fields = send("-")
                continue
            if q.row in public:
                raise ValueError("Повтор доступного или удалённого входа")
            questions.append(q)
            fields = send(column(q.predict(k) for k in keys))
            continue
        i = int(data)
        if command != "read" or i in used or len(used) >= 4:
            raise ValueError("Лишнее чтение")
        used.append(i)
        if i in order:
            value = observed[i]
            predictions = {k: forecasts[k][i] for k in left}
        else:
            if i != len(public) + len(answers):
                raise ValueError("Недоступный вопрос")
            q = questions[len(answers)]
            value = read(q.row)
            predictions = {k: q.predict(k) for k in left}
            # Внесённая неисправность регистратора для одного класса сравнений.
            if q.kind == fault:
                if type(value) is not bool:
                    raise ValueError("Ожидался результат сравнения")
                value = not value
            answers.append(value)
        left = tuple(k for k in left if gap.tagged(predictions[k]) == gap.tagged(value))
        fields = send(encode(value))
    if (tuple(keys[int(i)] for i in fields[2].split(",") if i) != left or int(fields[3]) != len(used)
            or (fields[1] == "UNIQUE") != (len(left) == 1) or len(answers) != len(questions)):
        raise ValueError("Журнал TOTE расходится с ответами")
    return Decision(left[0] if len(left) == 1 else (), fork, tuple(questions), tuple(answers), len(used), fields[1])


def review(send, decision, index, read, *, ordinary=False):
    # Доска А заново различает уцелевшие после открытых входов сочетания.
    # Число можно представить несколькими битами, но платим за один ответ.
    d = decision
    tests = [(i, tag) for i, q in enumerate(d.questions)
             for tag in dict.fromkeys(gap.tagged(q.predict(k)) for k in d.fork)]
    signature = "".join(str(int(gap.tagged(d.answers[i]) == tag)) for i, tag in tests)
    witness = challenge(d.questions[index], ordinary)
    if witness.row in {q.row for q in d.questions}:
        raise ValueError("Контроль повторяет вопрос")
    prediction = gap.tagged(witness.predict(d.winner))
    versions = ["".join(str(int(gap.tagged(d.questions[i].predict(k)) == tag)) for i, tag in tests)
                + str(int(gap.tagged(witness.predict(k)) == prediction)) for k in d.fork]
    status, chosen = send("court", signature, *versions)
    if status != "selected" or d.fork[int(chosen)] != d.winner:
        raise ValueError("Доска А не подтвердила выбор TOTE")
    actual = read(witness.row)
    same = gap.tagged(actual) == prediction
    status, verdict = send("-" if actual is None else int(same))
    if status != "stop" or verdict != ("NO_CONTROL" if actual is None else "FIT" if same else "VETO"):
        raise ValueError("Расхождение независимого сравнения и решения Суда")
    return verdict


def record(totals, d, key, verdict):
    accepted = bool(d.winner) and verdict in ("FIT", "RAW")
    totals.update(cases=1, search=d.reads, generated=len(d.answers),
                  checks=int(verdict not in ("RAW", "SKIP")), right=int(accepted and d.winner == key),
                  wrong=int(accepted and d.winner != key), stopped=int(not accepted),
                  false_veto=int(verdict == "VETO" and d.winner == key))


def cases(public, count):
    for missing in combinations(range(len(public)), count):
        yield tuple(i for i in range(len(public)) if i not in missing)


def rotation_errors(history, rows):
    """После опыта меняем начальную позицию. Пока урок не снят, виден
    только исход режима с опытом. После паузы виден обычный ответ."""
    histogram = Counter()
    for start in range(len(rows)):
        gate = Transfer(history)
        errors = 0
        for questions, old, learned, wrong in rows[start:] + rows[:start]:
            verdict = old if gate.paused else learned
            index = gate.choose(questions)
            gate.observe(questions[index], verdict)
            errors += int(wrong and verdict == "FIT")
        histogram[errors] += 1
    return histogram


def experiment():
    samples, public, _, _ = gap.prepare(include_reserve=False)
    totals = defaultdict(lambda: defaultdict(lambda: defaultdict(Counter)))
    history, distinct, calendar, rotations = {}, {}, {}, {}
    with engine() as send, tempfile.TemporaryDirectory() as work:
        for damage in ("false", "true"):
            title, label, *values = send("calendar", damage)
            if (title, label) != ("calendar", damage):
                raise ValueError("Нет ответа календаря")
            fields = ("cases", "reads", "missing", "wrong", "ordinary", "target", "false_veto")
            calendar[damage] = dict(zip(fields, map(int, values), strict=True))
        folders = gap.lab.build(Path(work), samples, {})
        for name in gap.lab.SOURCES:
            _, tables = gap.run_tables(samples, folders, name, public[name])
            for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
                sites = samples[lang, name].sites
                predictions = tables[peer]

                @lru_cache(maxsize=None)
                def execute(key, row):
                    if row in public[name] or not gap.portable(*row):
                        raise ValueError("Недопустимый вход")
                    return gap.lab.run(folders, name, key, lang, (row,))[0]

                # Обучение только на расходах с одним удалённым тестом.
                # После фиксации истории результаты следующих задач её не меняют.
                if name == "expenses":
                    lessons = Lessons()
                    for key, observed in tables[lang].items():
                        for order in cases(public[name], 1):
                            def read(row):
                                return execute(key, row)
                            d = trial(send, sites, public[name], order, predictions, observed, read, "side")
                            if d.questions and d.winner:
                                verdict = review(send, d, 0, read)
                                q = d.questions[0]
                                repeated, = gap.lab.run(folders, name, key, lang, (q.row,))
                                lessons.observe((key, q.row), q, d.answers[0], verdict, repeated)
                    history[lang] = dict(weights=lessons.freeze(), seen=lessons.count, errors=lessons.errors)

                prior = history[lang]["weights"] if name != "expenses" else {}
                # На каждый вид повреждения своя последовательность наблюдений.
                gates = defaultdict(lambda: Transfer(prior))
                reviews = defaultdict(list)
                for key, observed in tables[lang].items():
                    for order in cases(public[name], 2):
                        def read(row):
                            return execute(key, row)
                        for fault in ("clean", "side", "equal"):
                            d = trial(send, sites, public[name], order, predictions, observed, read, fault)
                            if fault == "clean" and d.winner and d.winner != key:
                                raise ValueError("Ложный выбор на чистой серии")
                            series = [fault]
                            if fault == "side":
                                series.append("shared")
                            if fault == "clean":
                                series.append("witness")
                            for series_id in series:
                                scores = totals[name + "/" + lang][series_id]
                                verdicts = {}
                                record(scores["raw"], d, key, "RAW")
                                for mode in ("ordinary", "target", "learned", "guarded"):
                                    if not d.questions or not d.winner:
                                        record(scores[mode], d, key, "RAW" if d.winner else "SKIP")
                                        continue
                                    gate = gates[series_id]
                                    index = (gate.choose(d.questions) if mode == "guarded" else
                                             review_index(d.questions, prior if mode == "learned" else {}))

                                    def witness(row):
                                        # Общая ошибка подменяет также источник сверки.
                                        if series_id == "shared":
                                            return execute(d.winner, row)
                                        value = read(row)
                                        return not value if series_id == "witness" and type(value) is bool else value

                                    verdict = review(send, d, index, witness, ordinary=mode == "ordinary")
                                    verdicts[mode] = verdict
                                    if mode == "guarded":
                                        scores[mode]["paused"] += int(gate.paused)
                                        gate.observe(d.questions[index], verdict)
                                    record(scores[mode], d, key, verdict)
                                if name == "shipping" and verdicts:
                                    reviews[series_id].append((d.questions, verdicts["target"], verdicts["learned"],
                                                               d.winner != key))
                if reviews:
                    rotations[lang] = {s: rotation_errors(prior, rows) for s, rows in reviews.items()}
                distinct[name + "/" + lang] = execute.cache_info().misses
    aggregate = defaultdict(lambda: defaultdict(lambda: defaultdict(Counter)))
    for case, series in totals.items():
        lang = case.split("/")[1]
        for scenario, modes in series.items():
            for mode, counts in modes.items():
                aggregate[lang][scenario][mode].update(counts)
    return dict(training=history, executions=distinct, projects=totals, total=aggregate,
                calendar=calendar, rotations=rotations)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
