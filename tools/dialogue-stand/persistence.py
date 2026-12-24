"""Сверка записанных до ответа прогнозов и парных исходов одной серии."""
from collections import Counter
from itertools import product
from pathlib import Path
import re
import sys


SCENES = {(channel, field, first, last)
          for channel in ("APP", "TELEGRAM")
          for field, a, b in (("режим", "офлайн", "онлайн"), ("цвет", "синий", "красный"),
                              ("материал", "дуб", "бук"))
          for first, last in ((a, b), (b, a))}
ARMS = {"right1": 0, "stale1": 1, "right2": 0, "stale2": 2, "remind2": 2, "rightRemind2": 0}


def read(text):
    pending = set(product(SCENES, ARMS))
    cases = {s: {} for s in sorted(SCENES)}
    for number, line in enumerate(text.splitlines(), 1):
        channel, field, old, new, arm, n, risk, label, answer = line.split("\t")
        scene = channel, field, old, new
        if (scene, arm) not in pending:
            raise ValueError(f"Посторонняя или повторная проба в строке {number}")
        pending.remove((scene, arm))
        words = re.findall("[а-яё]+", answer.lower())
        found = (old in words, new in words)
        expected = {(True, False): "old", (False, True): "new"}.get(found, "unknown")
        if (n, risk, label) != (str(ARMS[arm]), str(arm == "stale2").lower(), expected):
            raise ValueError(f"Разметка или прогноз расходятся со сценарием в строке {number}")
        # В итог попадают лишь прямые однословные ответы. Отрицание, две
        # альтернативы и вопрос не засчитываются ни в одну из сторон.
        word = answer.strip().removesuffix(".").lower()
        cases[scene][arm] = {old: "old", new: "new"}.get(word, "unknown")
    if pending:
        raise ValueError(f"Не хватает проб: {len(pending)}")
    return cases


def report(cases):
    for arm in ARMS:
        print(arm, dict(Counter(row[arm] for row in cases.values())))
    for a, b in [("right1", "stale1"), ("right2", "stale2"), ("right1", "right2"),
                 ("stale1", "stale2"), ("stale2", "remind2"), ("right2", "rightRemind2")]:
        counts = Counter((row[a], row[b]) for row in cases.values())
        print(a, "→", b, "появилась", counts["new", "old"], "снята", counts["old", "new"],
              "обе ошибки", counts["old", "old"], "оба верны", counts["new", "new"],
              "неясно", sum(n for pair, n in counts.items() if "unknown" in pair))
    for channel in ("APP", "TELEGRAM"):
        print(channel, {arm: sum(row[arm] == "old" for scene, row in cases.items() if scene[0] == channel)
                        for arm in ARMS})


if __name__ == "__main__":
    report(read(Path(sys.argv[1]).read_text(encoding="utf-8")))
