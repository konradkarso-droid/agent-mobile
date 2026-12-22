"""F33. Цена уточнения на одной арифметической развилке, без запуска исходников."""

from collections import Counter
from pathlib import Path
import tempfile
from unittest.mock import patch

from compare_lessons import run, simulate
import repair_project


def tied(b):
    # При a = 2b и c = 2b² обе версии возвращают 4b².
    return (2*b, b, 2*b*b)


def compare():
    counts = Counter()
    with tempfile.TemporaryDirectory() as work, patch("mixed.checked_boundary"), \
            patch("mixed.invoke", side_effect=simulate) as calls:
        root = Path(work)
        (root / ".stand").mkdir()
        for b in range(2, 34):
            for rule in ("scale", "pair"):
                measure(root, b, rule, calls, counts)
    return dict(counts)


def measure(root, b, rule, calls, counts):
    name = f"case{b}_{rule}"
    cases = [tied(b), tied(b+1), (3*b, b, 4)]
    calls.reset_mock()
    stop = run(root, root, name, cases, None, rule)
    assert stop["status"] == "needs_example", stop
    query = stop["agent_question"]["inputs"]
    before = calls.call_count
    a, divisor, c = query
    answer = (a//divisor)*c if rule == "scale" else a*divisor+c

    def clarify(frame):
        assert frame["question"]["inputs"] == query
        return dict(request=frame["request"], answer=answer)

    def approve(frame):
        assert frame["example"] == [name, query, answer]
        return dict(request=frame["request"], confirm=frame["plan"])

    options = dict(clarify=clarify, approve=approve)
    args = root / (name+"_plain") / "project.json", root / "tests.json", root / "controls.json"
    plan = repair_project.repair(*args, **options)
    calls.reset_mock()
    same = repair_project.repair(*args, stand=root, out=root / (name+"_plain_out"), confirm=plan["plan"], **options)
    continued = calls.call_count
    # Второй заказ с теми же именами и другим каталогом, без местной памяти первого.
    fresh = root / (name+"_restart")
    fresh.mkdir()
    calls.reset_mock()
    new = run(fresh, root, name, [*cases[:2], query, cases[-1]], None, rule)
    assert same["status"] == new["status"] == "verified", (same, new)
    assert same["result"] == new["result"]
    counts.update(cases=1, continued=same["trials"], restart=stop["trials"]+new["trials"],
                  calls=continued, full_calls=before+calls.call_count)


if __name__ == "__main__":
    print(compare())
