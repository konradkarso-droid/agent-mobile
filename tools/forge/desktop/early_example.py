"""F33/P05. Цена одного различающего примера до и после ремонта.

Только стенд. Ранний вариант моделирует новый заказ с дополнительной
открытой строкой. В рабочей беседе вопрос по-прежнему требует измеренной ничьей.
"""
import argparse
import json
from pathlib import Path
import tempfile

import cascade_observer
import holdout
from integer_ops import int32
import project_lessons
import repair_project
import role_transfer
import transfer_audit as bench


def propose(language, name, files, public):
    """Без контрольных строк и ответов. Только известная форма со связанными входами."""
    roles = role_transfer.layout(language, name, files, public)
    if roles is None or roles[0] != roles[2] or not 1 <= len(public) < 64:
        return None
    if any(fn != name or len(args) != 3 for fn, args, _ in public):
        return None
    probe = cascade_observer.shared_probe(name, public, roles)
    if not probe:
        return None
    single, pair = probe["predicted_single"], probe["predicted_pair"]
    if single == pair:
        return None
    return dict(inputs=probe["inputs"], single=single, pair=pair)


def extend(case, probe, answer):
    """Ограждение стенда. Закрытое пересечение отменяет опыт без подбора замены."""
    if not int32(answer) or answer not in (probe["single"], probe["pair"]):
        return None
    row = [case["name"], list(probe["inputs"]), answer]
    if any(e[:2] == row[:2] for e in case["control"] + case["public"]):
        raise ValueError("Различающий пример уже занят")
    return dict(case, public=case["public"] + [row])


def experiment(stand, language):
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        seed = bench.workspace(stand, root / "seed")
        layouts = []
        for source in bench.sources(language):
            layouts.append(role_transfer.layout(language, source["name"], source["files"], source["public"]))
            learned, _ = bench.run(seed, language, source, "teach")
            if learned["status"] != "verified" or learned.get("lesson_write") != "saved":
                raise RuntimeError("Не удалось подготовить уроки")
        book = project_lessons.Book(seed, project_lessons.scope("audit", language))
        path = book.home / book.file
        original = path.read_bytes()
        cases = dict(holdout.linked_cases(language))
        following = cases.pop("next")

        def run(key, case, memory, consult, *, reserve=False, chat=None):
            folder = bench.workspace(stand, root / key)
            saved = folder / ".stand" / book.file
            saved.write_bytes(memory)
            result, _ = bench.run(folder, language, case, "consult" if consult else None,
                                  self_correct=True, reserve_single=reserve, conversation=chat)
            return result, saved.read_bytes()

        reference, _ = run("reference", following, original, True)
        if reference["status"] != "verified" or reference.get("lesson_decision") != "supported":
            raise RuntimeError("Нет независимого эталона второго заказа")

        rows = {}
        question = None
        for goal, case in cases.items():
            probe = propose(language, case["name"], case["files"], case["public"])
            if not probe or (question is not None and probe != question):
                raise RuntimeError("Разные прогнозы на одинаковых открытых данных")
            question = probe
            # Все ответы скрещиваем со всеми целями. Ни один ответ не
            # подбирается по закрытому примеру. Сравнение без ответа отдельно.
            for mode, answer in (("skip", None), ("late", 36), ("early", 36),
                                 ("late", 60), ("early", 60), ("consult", 60)):
                key = f"{goal}-{mode}" + (f"-{answer}" if answer is not None else "")
                with repair_project.analysis_pass(reuse=True):
                    if mode in ("early", "consult"):
                        task = extend(case, probe, answer)
                        if not task:
                            raise RuntimeError("Пример не различает две правки")
                        roles = role_transfer.layout(language, task["name"], task["files"], task["public"])
                        action = role_transfer.decide(layouts, roles, task["name"], task["public"])
                        if action not in ("isolate", "consult"):
                            raise RuntimeError("Прогноз не подтверждён открытыми строками")
                        # В отдельном сравнении даём парной версии доступ к копии книги.
                        # В основном опыте ранний ответ не может опровергнуть урок.
                        if mode == "consult" and action != "consult":
                            raise RuntimeError("Урок не относится к этой версии")
                        first, snapshot = run(key, task, original, mode == "consult", reserve=action == "isolate")
                    elif mode == "late":
                        chat, turns = holdout.scripted_reply(answer)
                        first, snapshot = run(key, case, original, True, chat=chat)
                        if len(turns) != 2 or first.get("before_answer") != 4:
                            raise RuntimeError("Нарушена поздняя проверка")
                    else:
                        first, snapshot = run(key, case, original, True)
                if mode == "early" and snapshot != original:
                    raise RuntimeError("Ранний ответ изменил урок")
                second, _ = run(key + "-next", following, snapshot, True)
                if second["status"] != "verified" or second["result"] != reference["result"]:
                    raise RuntimeError("Изменился результат следующего заказа")
                rows[key] = dict(status=first["status"], trials=first["trials"],
                                 next_trials=second["trials"], changed=snapshot != original,
                                 next_decision=second.get("lesson_decision"), result=first.get("result"))
                if mode in ("early", "consult"):
                    late = rows[f"{goal}-late-{answer}"]
                    if any(rows[key][field] != late[field] for field in ("status", "result")):
                        raise RuntimeError("Ранняя проверка изменила исход или программу")
                    if mode == "early" and second.get("lesson_decision") != "supported":
                        raise RuntimeError("Урок не перенёсся")
        if path.read_bytes() != original:
            raise RuntimeError("Изменена исходная книга")
        return dict(probe=question, rows=rows)


if __name__ == "__main__":
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--language", choices=("python", "kotlin"), required=True)
    print(json.dumps(experiment(**vars(parser.parse_args())), indent=2))
