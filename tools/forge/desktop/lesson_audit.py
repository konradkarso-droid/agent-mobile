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
    return dict(outcome=outcome, status=[plain["status"], consult["status"]],
                trials=[plain.get("trials"), consult.get("trials")],
                open_match=relay["matched"] if relay else None,
                refuted=consult.get("lesson_write") == "refuted", decision=consult.get("lesson_decision"))


def audit(stand):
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
                r = compare_lessons.run(root, root, name + suffix, cases, "teach")
                if r["status"] != "verified" or r.get("lesson_write") != "saved":
                    raise RuntimeError(f"Нет подтверждения для {name + suffix} ({r['status']})")
                setup += r["trials"]

        pairs = {}
        roles = (None, "consult")

        def measure(name, rows, kind):
            pairs[name] = comparison(*(compare_lessons.run(root, root, name, rows, role, kind)
                                       for role in roles))

        original = self_check.snapshot()
        clean = linked_check.fragments(original)
        source = clean["integer_ops.py"]
        if source.count(" is int ") != 1:
            raise ValueError("Изменилось правило int32")
        damaged = {**clean, "integer_ops.py": source.replace(" is int ", " is not int ")}
        pairs["linked"] = comparison(*(compare_lessons.run_project(
            root, root, "linked", damaged, linked_check.PUBLIC, linked_check.CONTROL, role, reference=clean)
            for role in roles))
        if original != self_check.snapshot():
            raise ValueError("Снимок Кузницы изменился")

        normal = [(18, 3, 4), (20, 4, 2), (14, 2, 3)]
        measure("invoice", normal, "pair")
        measure("healthy", normal, "healthy")
        measure("outside", normal, "unreachable")
        # Перемножение наблюдаемых эффектов даёт точный прогноз, но у
        # исполняемой пары другой ответ. Отрицательный профиль опровергнут.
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
        # Новый проект в той же группе после отказа, без повторного подбора
        # по закрытому ответу предыдущего проекта.
        measure("later", [(4, 2, 8), (10, 2, 5), (21, 3, 5)], "scale")

        # Проверяем также цену широкого запрета на удачной прежде форме.
        measure("invoice_again", normal, "pair")
        return dict(setup_trials=setup, pairs=pairs)


if __name__ == "__main__":
    import argparse
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--stand", type=Path, required=True)
    print(json.dumps(audit(parser.parse_args().stand), ensure_ascii=False, indent=2))
