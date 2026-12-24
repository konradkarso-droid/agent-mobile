"""Проверка двух серий на искусственных состояниях. Модель и сеть не нужны."""
from contextlib import redirect_stderr
import io
from pathlib import Path
import subprocess
import sys
import zipfile

import numpy as np

from calibrate import exclusions, fit, pairs, training
from measure import evaluate, questions
from measure_fork import WALL, live_batch


def opposite(raw, key):
    lines = dict((line.split()[0], np.array(line.split()[1:], dtype=float))
                 for line in raw.decode().splitlines() if line.startswith(('mu ', 'sd ', key + ' ')))
    def vector(k):
        return (lines['mu'] + k * lines['sd'] * lines[key]).astype('<f4').tobytes()
    return vector(100), vector(-100)


def reject(call):
    try:
        call()
    except (ValueError, subprocess.CalledProcessError):
        return
    raise AssertionError('Испорченная серия была принята.')


jar = Path(sys.argv[1]).resolve()
model, fast = questions(jar, 'fast')
other, fork = questions(jar, 'fork')
assert model == other and all(t[:1] == b'L' for t in fast)
assert [t[:1] for t in fork] == [b'L'] * 2 + [b'R', b'T', b'T'] * 20
with zipfile.ZipFile(jar) as archive:
    direction = archive.read('judge/pryamoy_sud.txt')
    up, down = opposite(direction, 'w_spor')
    no, yes = opposite(archive.read('razvilka/razvilka.txt'), 'w')
train = dict(training())
rows = list(pairs())
for i, mask in enumerate(exclusions()):
    assert len(mask) == 414 and not mask[2*i] and np.array_equal(mask[::2], mask[1::2])
    for j, (a, b, _) in enumerate(rows):
        if a in rows[i][:2] or b in rows[i][:2]:
            assert not mask[2*j]
assert [train[x] for x in fast[:4]] == [1, 1, 3, 3]
assert not set(fast[4:]).intersection(train)
reject(lambda: fit(fast + [next(iter(train))], None))
reject(lambda: fit(fast, lambda _: (0, b'')))
reject(lambda: fit(fast, lambda _: (0, np.full(3072, np.nan, '<f4').tobytes())))
live = fork[2::3]
assert live_batch(live, WALL.read_bytes()).count(b'\x1d') == 20
reject(lambda: live_batch(live, b''))
reject(lambda: live_batch([live[0] + b'!'], WALL.read_bytes()))
reject(lambda: live_batch(fast[:1], WALL.read_bytes()))


def probe(t):
    if t[:1] == b'T':
        return 1, b'1'
    if t[:1] == b'R' or t in fork[:2]:
        return 1, yes if t == fork[0] else no
    return 1, up if t in fast[:2] else down


with redirect_stderr(io.StringIO()):
    direct = evaluate(jar, model, fast, probe, 'fast', direction).decode()
    combined = evaluate(jar, model, fork, probe, 'fork').decode()
    missing = evaluate(jar, model, fork, lambda t: (1, b'') if t[:1] == b'T' else probe(t), 'fork').decode()
    refused = evaluate(jar, model, fork, lambda t: (1, no) if t == fork[0] else probe(t), 'fork').decode()

assert 'Все пары | 64 | 32 | 32 / 32 | 32 / 32' in direct
assert 'Все пары | 20 | 8 | 12 / 12 | 8 / 8' in direct
assert 'Споры · пар 8, две единицы 8' in combined
assert 'Совместимые · пар 12, две единицы 12' in combined
assert missing.count('дополнительно 0, без показания') == 2 and 'не прочитано 12' in missing
assert refused.count('дополнительно 0, без показания') == 2 and 'без показания 12' in refused
print('Проверены два направления, отказ на повреждённых входах и молчание при отсутствии ответа или эталона.')
