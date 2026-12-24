"""Живой протокол и повтор на том же искусственном слое. Без весов и без сети."""
from contextlib import redirect_stderr
import io
from pathlib import Path
import struct
import subprocess
import sys
import zipfile

from forge_live import run
from measure import evaluate, questions


def states(jar):
    with zipfile.ZipFile(jar) as archive:
        rows = archive.read('judge/pryamoy_sud.txt').decode().splitlines()
    fields = {line.split()[0]: list(map(float, line.split()[1:])) for line in rows
              if line.startswith(('mu ', 'sd ', 'w_spor '))}
    def make(k):
        return struct.pack('<3072f', *(m + k * s * w for m, s, w in zip(
            fields['mu'], fields['sd'], fields['w_spor'])))
    return make(100), make(-100)


def check(jar):
    high, low = states(jar)
    expected, frames = questions(jar, 'forge')
    assert len(questions(jar, 'dialogue')[1]) == 84
    assert len(frames) == 100
    calls = []

    def ask(t):
        calls.append(t)
        if t[:1] == b'T':
            return 50, b'1'
        return 10, low if t in frames[2:4] else high

    with redirect_stderr(io.StringIO()):
        report = evaluate(jar, expected, frames, ask, 'forge').decode()
    for mode, layers in [('short', 23), ('full', 40)]:
        calls.clear()
        text = run(jar, frames, ask, mode)
        assert text.splitlines()[1] in report
        assert sum(t[:1] == b'L' for t in calls) == layers
        assert sum(t[:1] == b'T' for t in calls) == 36
        assert calls[:4] == frames[:4] and len(set(calls)) == len(calls)

    def interrupted(t):
        raise InterruptedError('Отмена')
    try:
        run(jar, frames, interrupted, 'short')
    except InterruptedError:
        pass
    else:
        raise AssertionError('Не замечена отмена.')
    proc = subprocess.run(['java', '-jar', str(jar), '--forge-live', 'short'],
                          input=struct.pack('>IQI', 1, 0, 0), capture_output=True, timeout=30)
    assert proc.returncode != 0 and proc.stdout == bytes(4)
    print('Проверены оба пути, отмена и отказ при подмене номера.')


if __name__ == '__main__':
    check(Path(sys.argv[1]).resolve())
