"""Две доски и происхождение контрольного ответа на тех же парных
проектах. Кэш относится только к повторному исполнению чистой функции.
Счёт в каждом режиме ведётся как при отдельных чтениях."""
from collections import Counter, defaultdict
from dataclasses import replace
from functools import lru_cache
import json
from pathlib import Path
import tempfile

import code_gap_map as gap
from construct_probe import Lessons, challenge, review_index
import research_gap as study
from source_check import Receipt, Scope, Trace, audit, learn, select


# Два разных журнала могут содержать сводки одного прибора. Все связи
# заданы стендом. Контроль без указанных родителей не считаем первичным.
CHANNELS = {
    "search": ("meter",), "meter": (), "copy": ("digest",), "digest": ("meter", "clock"),
    "clock": (), "other": ("recorder",), "recorder": (), "process": (), "rerun": (),
}


def revision(name, lang, files):
    return gap.project.describe(name, {p: lang for p in sorted(files)}, files)[1]


def score(stats, winner, key, verdict, reads):
    good = winner == key
    stats.update(cases=1, reads=reads, accepted=int(verdict == "FIT" and good),
                 missed=int(verdict == "FIT" and not good), false_veto=int(verdict == "VETO" and good),
                 rejected=int(verdict == "VETO" and not good), waiting=int(verdict == "NO_CONTROL"),
                 waiting_wrong=int(verdict == "NO_CONTROL" and not good),
                 changed=int(verdict == "CHANGED" and not good),
                 false_alarm=int(verdict == "CHANGED" and good))


def hearings(send, d, name, key, versions, raw, execute, fault, modes, weights):
    # Первая квитанция привязана к исходной копии и точному вопросу.
    # Ключ версии нужен исполнителю и оценке. Отбор получает лишь
    # метаданные, а не соответствие отпечатка набору операций.
    scope = Scope(name, versions[key], ())
    originals = [Trace(replace(scope, question=q.row), "search", f"open-{i}")
                 for i, q in enumerate(d.questions)]
    receipts = [Receipt(t, raw[t.scope.question]) for t in originals]
    after = [audit(t, r, a) for t, r, a in zip(originals, receipts, d.answers)]
    before = [audit(t, Receipt(t, a), a) for t, a in zip(originals, d.answers)]
    if "changed" in before:
        raise ValueError("Квитанция не должна находить сбой до записи")
    altered = "changed" in after
    score(modes["receipt_only"], d.winner, key, "CHANGED" if altered else "NO_CONTROL", 0)

    @lru_cache(maxsize=None)
    def hear(i, source):
        def read(row):
            if source == "version":
                return execute(d.winner, row)
            value = execute(key, row)
            if source == "meter" and d.questions[i].kind == fault:
                return not value
            if source == "broken" and type(value) is bool:
                return not value
            return value
        return study.review(send, d, i, read)

    def verify(mode, indices, sources, *, receipt=False):
        if receipt and altered:
            score(modes[mode], d.winner, key, "CHANGED", 0)
            return
        reads = 0
        for i in indices:
            question = challenge(d.questions[i]).row
            needed = replace(scope, question=question)
            traces = {
                "version": Trace(replace(needed, revision=versions[d.winner]), "other", f"version-{i}"),
                "meter": Trace(needed, "copy", f"copy-{i}"),
                "hidden": Trace(needed, "other", f"other-{i}"),
                "fresh": Trace(needed, "process", f"fresh-{i}"),
                "broken": Trace(needed, "process", f"broken-{i}"),
            }
            options = [traces[s] for s in sources]
            selected = select(needed, originals, options, CHANNELS)
            if selected is None:
                verdict = "NO_CONTROL"
                break
            source = sources[options.index(selected)]
            reads += 1
            # В отрицательном опыте оба канала на деле читают один
            # прибор, но зависимость скрыта даже от проверки происхождения.
            verdict = hear(i, "meter" if source == "hidden" else source)
            if verdict != "FIT":
                break
        score(modes[mode], d.winner, key, verdict, reads)

    # Контроль как в прежней серии общей ошибки, затем та же заявка
    # с проверкой редакции, без передачи её номера планировщику.
    score(modes["as_before"], d.winner, key, hear(0, "version"), 1)
    verify("bound_only", [0], ["version"])
    verify("known_only", [0], ["meter"])
    verify("hidden", [0], ["hidden"])
    verify("fallback", [0], ["meter", "fresh"])
    verify("receipt_then_fresh", [0], ["meter", "fresh"], receipt=True)
    verify("all", range(len(d.questions)), ["meter", "fresh"])
    if name == "shipping":
        # Порядок прежнего урока о промахах вне равенства, без дообучения.
        index = review_index(d.questions, weights)
        verify("prior", [index], ["meter", "fresh"])
    if fault == "clean":
        verify("broken_control", [0], ["broken"])
    # Для оценки сохраняем только видимую сторону решения. Редакцию,
    # первичную квитанцию и правильную версию сюда не подмешиваем.
    return hear(0, "meter")


def visible(d, observed, order, check):
    return (tuple(gap.tagged(observed[i]) for i in order), d.fork, d.questions,
            tuple(map(gap.tagged, d.answers)), d.winner, d.reads, check)


def calibration(send, folders, lang, sites, public, targets, forecasts, versions, execute):
    """Отдельный прогон прежних уроков на расходах. Повторный запуск
    независим от регистратора. У всех измерений одна и та же программа."""
    books = {name: Lessons() for name in ("separate", "copy", "same_control")}
    reads = 0
    for key, observed in targets.items():
        def read(row):
            return execute(key, row)

        for order in study.cases(public, 1):
            d = study.trial(send, sites, public, order, forecasts, observed, read, "side")
            if not d.questions or not d.winner:
                continue
            q, = d.questions
            packet = f"open-{reads}"
            scope = Scope("expenses", versions[key], q.row)
            reported = Receipt(Trace(scope, "search", packet), d.answers[0])
            closed = challenge(q).row
            verdict = study.review(send, d, 0, read)
            check = Receipt(Trace(replace(scope, question=closed), "process", "control"), read(closed))
            again, = gap.lab.run(folders, "expenses", key, lang, (q.row,))
            reads += 1
            for mode, source in (("separate", "rerun"), ("copy", "copy"), ("same_control", "process")):
                # Один и тот же ответ с разными заявленными связями.
                repeated = Receipt(Trace(scope, source, "second"), again)
                learn(books[mode], CHANNELS, reported, check, repeated, q, d.winner, verdict)
    return dict(repeats=reads, accepted={k: sum(b.count.values()) for k, b in books.items()},
                weights=books["separate"].freeze())


def experiment():
    samples, public, _, _ = gap.prepare(include_reserve=False)
    report, lessons = {}, {}
    with study.engine() as send, tempfile.TemporaryDirectory() as work:
        folders = gap.lab.build(Path(work), samples, {})
        for name in gap.lab.SOURCES:
            _, tables = gap.run_tables(samples, folders, name, public[name])
            for lang, peer in (("python", "kotlin"), ("kotlin", "python")):
                snapshot = samples[lang, name]
                versions = {k: revision(name, lang, files) for k, files in snapshot.versions.items()}
                if len(set(versions.values())) != len(versions):
                    raise ValueError("Не различаются редакции копий")

                @lru_cache(maxsize=None)
                def execute(k, row):
                    if row in public[name] or not gap.portable(*row):
                        raise ValueError("Повтор открытого входа или переполнение")
                    return gap.lab.run(folders, name, k, lang, (row,))[0]

                if name == "expenses":
                    lessons[lang] = calibration(send, folders, lang, snapshot.sites, public[name],
                                                tables[lang], tables[peer], versions, execute)
                results, clean = {}, {}
                for fault in ("clean", "side", "equal"):
                    modes = defaultdict(Counter)
                    kinds, counts = Counter(), Counter()
                    for key, observed in tables[lang].items():
                        for order in study.cases(public[name], 2):
                            raw = {}

                            def read(row):
                                raw[row] = execute(key, row)
                                return raw[row]

                            d = study.trial(send, snapshot.sites, public[name], order, tables[peer],
                                            observed, read, fault)
                            counts.update(cases=1, search=d.reads, generated=len(d.questions))
                            if not d.questions:
                                if d.winner != key:
                                    raise ValueError("Сбой вне изучаемой развилки")
                                continue
                            if not d.winner:
                                raise ValueError("Нет решения для парного сравнения")
                            counts.update(wrong=int(d.winner != key), reviewed=1)
                            plan = tuple(q.kind for q in d.questions)
                            kinds["/".join(plan)] += 1
                            if d.winner != key:
                                kinds["bad/" + "/".join(plan)] += 1
                            verdict = hearings(send, d, name, key, versions, raw, execute, fault, modes,
                                               lessons[lang]["weights"])
                            transcript = visible(d, observed, order, verdict)
                            if fault == "clean":
                                clean[key, order] = transcript
                            elif d.winner != key:
                                counts["same_as_clean"] += int(clean.get((d.winner, order)) == transcript)
                    results[fault] = dict(counts=counts, probes=kinds, modes=modes)
                report[name + "/" + lang] = results
    totals = {}
    for lang in ("python", "kotlin"):
        for name in gap.lab.SOURCES:
            for fault, row in report[name + "/" + lang].items():
                aggregate = totals.setdefault(lang, {}).setdefault(fault,
                    dict(counts=Counter(), modes=defaultdict(Counter)))
                aggregate["counts"].update(row["counts"])
                for label, stats in row["modes"].items():
                    if label != "prior":
                        aggregate["modes"][label].update(stats)
    return dict(projects=report, total=totals, lessons=lessons)


if __name__ == "__main__":
    print(json.dumps(experiment(), indent=2))
