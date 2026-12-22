"""P05. Парный опыт на подготовленном стенде, включая остановленные заказы."""

import json
from pathlib import Path
import tempfile

import compare_lessons
import linked_check
import self_check


def comparison(plain, consult):
    # Одинаковое число проб может скрывать потерю единственной верной выдачи.
    both = plain["status"] == consult["status"] == "verified"
    if both and plain["result"] != consult["result"]:
        outcome = "different"
    elif both:
        outcome = "same"
    elif plain["status"] == "verified":
        outcome = "lost"
    elif consult["status"] == "verified":
        outcome = "gained"
    else:
        outcome = "stopped"
    relay = next((r for r in consult.get("relays", []) if r["reason"] == "lesson"), None)
    return dict(corrections=[r.get("corrections", []) for r in (plain, consult)],
                outcome=outcome, status=[plain["status"], consult["status"]],
                trials=[plain.get("trials"), consult.get("trials")],
                open_match=relay["matched"] if relay else None,
                refuted=consult.get("lesson_write") == "refuted", decision=consult.get("lesson_decision"))


def linked_case(original):
    clean = linked_check.fragments(original)
    source = clean["integer_ops.py"]
    if source.count(" is int ") != 1:
        raise ValueError("Изменилось правило int32")
    damaged = {**clean, "integer_ops.py": source.replace(" is int ", " is not int ")}
    return dict(name="linked", files=damaged, public=linked_check.PUBLIC,
                control=linked_check.CONTROL, reference=clean)


def audit(stand, *, self_correct=False):
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        # Только Sandbox берём с подготовленного стенда. Обе памяти с нуля,
        # включая опровержения. После опыта они удаляются вместе с копиями.
        home = root / ".stand"
        home.mkdir()
        (home / "Sandbox").symlink_to(stand.resolve() / ".stand/Sandbox", target_is_directory=True)
        setup = 0
        # Два разных профиля по числу приближающих замен. По два голоса на каждый.
        for sign, suffix in ((1, "fee"), (-1, "discount")):
            for name, rows in (("delivery", [(12, 3, 2), (24, 4, 3), (11, 2, 3)]),
                               ("price", [(10, 4, 2), (15, 2, 3), (9, 3, 1)])):
                cases = [(a, b, sign*c) for a, b, c in rows]
                r = compare_lessons.run(root, root, name + suffix, cases, "teach", self_correct=self_correct)
                if r["status"] != "verified" or r.get("lesson_write") != "saved":
                    raise RuntimeError(f"Нет подтверждения для {name + suffix} ({r['status']})")
                setup += r["trials"]

        pairs = {}
        followups = {}
        roles = (None, "consult")

        def measure(name, rows, kind):
            pairs[name] = comparison(*(compare_lessons.run(
                root, root, name, rows, role, kind, self_correct=self_correct) for role in roles))
            if pairs[name]["status"] == ["needs_example"] * 2:
                # Только учебная серия. Условие задачи заранее задаёт ответ.
                # Прогнозы обеих досок и ответы контроля сюда не передаются.
                question = pairs[name]["corrections"][0][-1]["question"]
                if question:
                    extended = [*rows[:-1], tuple(question["inputs"]), rows[-1]]
                    fresh = root / (name + "_followup") / root.name
                    fresh.mkdir(parents=True)
                    followups[name] = comparison(*(compare_lessons.run(
                        fresh, root, name, extended, role, kind, self_correct=True) for role in roles))

        original = self_check.snapshot()
        case = linked_case(original)
        pairs["linked"] = comparison(*(compare_lessons.run_project(
            root, root, role=role, self_correct=self_correct, **case) for role in roles))
        if original != self_check.snapshot():
            raise ValueError("Снимок Кузницы изменился")

        normal = [(18, 3, 4), (20, 4, 2), (14, 2, 3)]
        measure("invoice", normal, "pair")
        measure("healthy", normal, "healthy")
        measure("outside", normal, "unreachable")
        # Перемножение эффектов предсказывает успех. У исполняемой пары
        # другой ответ. Без самопроверки опыт будет опровергнут.
        measure("extra", [(2, 2, -2), (6, 3, -6), (18, 3, 4)], "scale")

        # На первых двух входах (a // b) * c == a * b + c. Дополнительный
        # открытый пример задан до опыта. Контроль в обеих задачах независим.
        shared = [(12, 3, 12), (6, 2, 6)]
        control = [(18, 3, 4)]
        # Два возможных задания на одних входах. Пока опровержения нет,
        # проверяем и случай, где именно подсказка спасает выдачу.
        separated = shared + [(20, 4, 2)]
        measure("mirror", shared + control, "pair")
        measure("partial", separated + control, "pair")
        measure("distinct", separated + control, "scale")
        measure("ambiguous", shared + control, "scale")
        # Новый проект в той же группе. Закрытый ответ предыдущего
        # проекта не участвует в подборе.
        measure("later", [(4, 2, 8), (10, 2, 5), (21, 3, 5)], "scale")

        # Проверяем также цену широкого запрета на удачной прежде форме.
        measure("invoice_again", normal, "pair")
        return dict(setup_trials=setup, pairs=pairs, followups=followups)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    parser.add_argument("--self-correct", action="store_true", help="Включить самопроверку развилок F33")
    print(json.dumps(audit(**vars(parser.parse_args())), ensure_ascii=False, indent=2))
