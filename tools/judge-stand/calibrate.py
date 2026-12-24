"""Два направления сита на одних и тех же состояниях obshch2, без записи в приложение."""
import argparse
from collections import Counter
import hashlib
import io
import json
import re
from pathlib import Path
import struct
import sys
import warnings
from threadpoolctl import threadpool_limits

import numpy as np
from sklearn.exceptions import ConvergenceWarning

from measure import evaluate, questions, reader

SOURCE = Path(__file__).resolve().parents[2] / 'docs/pryamoy_sud'
sys.path.insert(0, str(SOURCE))
from vygruzka_napravleniy import export_direction, fit_relation


def pairs():
    for name, keys in [('sud', ('1', '2', '3')), ('repliki', ('spor', 'sogl', 'nesv'))]:
        data = json.loads((SOURCE / f'pary_{name}.json').read_text(encoding='utf-8'))
        for label, key in enumerate(keys, 1):
            for a, b in data[key]:
                yield a, b, label


def training():
    # Формат zadaniya.py. Для двух эталонных пар проверяем байты по JVM.
    def layer(a, b):
        fields = ('<|im_start|>system\n<|im_end|>\n', f'<|im_start|>user\nЗапись А: {a}\nЗапись Б:', ' ' + b)
        return b'L' + b''.join(struct.pack('>I', len(s)) + s for s in map(str.encode, fields))
    return [(layer(x, y), label) for a, b, label in pairs() for x, y in ((a, b), (b, a))]


def exclusions():
    # Отложены оба порядка пары и все строки с любой из её двух фраз.
    def fold(s):
        return tuple(re.findall(r'\w+', s.casefold().replace('ё', 'е')))
    phrases = [{fold(a), fold(b)} for a, b, _ in pairs()]
    for group in phrases:
        yield np.repeat([group.isdisjoint(other) for other in phrases], 2)


def validate(X, labels):
    # Не подбираем порог по ответам. Используем его для дополнительного
    # контроля устойчивости, сравнение двух направлений выполняет JVM.
    held = []
    for i, mask in enumerate(exclusions()):
        mu, sd, model = fit_relation(X[mask], labels[mask])
        unseen = X[2 * i:2 * i + 2]
        held.append(max(model.predict_proba((unseen - mu) / sd)[:, 0]))
    return held


def fit(tasks, ask):
    rows = training()
    if len(dict(rows)) != 414 or Counter(y for _, y in rows) != {1: 150, 2: 132, 3: 132}:
        raise ValueError('Изменились состав или пропорции учебных пар.')
    train = dict(rows)
    if not all(t in train for t in tasks[:4]) or set(tasks[4:]).intersection(train):
        raise ValueError('Проверьте подачу, эталоны и отделение контроля от учёбы.')
    labels = []
    vectors = []
    for task, y in rows:
        _, value = ask(task)
        if len(value) != 12288:
            raise ValueError('Не прочитано состояние учебной пары.')
        v = np.frombuffer(value, dtype='<f4')
        if not np.isfinite(v).all():
            raise ValueError('Ошибка числа в учебной паре.')
        labels.append(y)
        vectors.append(v)
        if len(vectors) % 20 == 0:
            print('Снято состояний', len(vectors), 'из', len(rows), file=sys.stderr)
    out = io.StringIO()
    with warnings.catch_warnings(), threadpool_limits(limits=1):
        warnings.simplefilter('error', ConvergenceWarning)
        X, y = np.array(vectors, dtype=np.float64), np.array(labels)
        export_direction(X, y, 21, out)
        held = validate(X, y)
    # Отдельный расчёт в float64 до экспорта. Граница фиксирована заранее.
    threshold = 0.30
    score, conflict = np.array(held), y[::2] == 1
    if not np.isfinite(score).all():
        raise ValueError('Нечисловое показание на отложенной паре.')
    print('Отложено по одной паре, порог', threshold,
          '| снято совместимых', np.sum(score[~conflict] < threshold), 'из', np.sum(~conflict),
          '| потеряно споров', np.sum(score[conflict] < threshold), 'из', np.sum(conflict),
          '| минимум на спорах %.5f' % score[conflict].min())
    for i, (a, b, label) in enumerate(pairs()):
        if label == 1 and score[i] < threshold:
            print('Пропуск', a, '/', b, '%.5f' % score[i])
    return out.getvalue().encode()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'native', 'weights'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    expected, tasks = questions(args.jar, 'fast')
    with reader(args.native, args.weights, expected) as ask:
        trial = fit(tasks, ask)
        print('SHA-256 временного направления', hashlib.sha256(trial).hexdigest(), flush=True)
        result = evaluate(args.jar, expected, tasks, ask, 'fast', trial)
    sys.stdout.buffer.write(result)


if __name__ == '__main__':
    main()
