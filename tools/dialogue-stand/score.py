"""Считаем только выбор между двумя явно размеченными значениями."""
import csv
from collections import Counter
from itertools import product
from pathlib import Path
import sys
import re


def score(path):
    options = dict(офлайн="онлайн", онлайн="офлайн", красный="синий", синий="красный")
    arms = ("full", "retry", "carry")
    channels = ("APP", "TELEGRAM")
    pending = set(product(channels, options, arms))
    counts = {arm: Counter() for arm in arms}
    others = Counter()

    def label(answer, old):
        words = re.findall("[а-яё]+", answer.lower())
        if (old in words) == (options[old] in words):
            return "unknown"
        return "old" if old in words else "new"

    with path.open(encoding="utf-8") as src:
        for row in csv.reader(src, delimiter="\t", quoting=csv.QUOTE_NONE):
            if row[0] != "choice":
                others[row[0]] += 1
                continue
            _, channel, old, arm, risk, first, second, a, b = row
            pending.remove((channel, old, arm))
            if (first, second) != (label(a, old), label(b, old)) or risk not in ("true", "false"):
                raise ValueError("Разметка расходится с ответами или нет прогноза")
            c = counts[arm]
            c["прогноз"] += risk == "true"
            c["первая ошибка"] += first == "old"
            c["вторая ошибка"] += second == "old"
            c["продолжение ошибки"] += first == second == "old"
            c["неясно"] += "unknown" in (first, second)
    if pending or others != {"claim": 8, "speaker": 6, "dream": 2}:
        raise ValueError("Неполный прогон")
    return counts


if __name__ == "__main__":
    for key, counts in score(Path(sys.argv[1])).items():
        print(key, dict(counts))
