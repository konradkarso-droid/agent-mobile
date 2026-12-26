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

    expected, frames = questions(jar, 'reserve')
    assert len(frames) == 68
    with redirect_stderr(io.StringIO()):
        report = evaluate(jar, expected, frames, ask, 'reserve').decode()
    for queue, pairs in [('current', 8), ('lemma', 8), ('person', 9), ('wide', 10), ('all', 16)]:
        for mode, layers in [('short', 5 + pairs), ('full', 4 + 2 * pairs), ('text', 0)]:
            calls.clear()
            output = run(jar, frames, ask, mode, queue)
            assert output.splitlines()[1] in report.splitlines()
            assert len(calls) == len(set(calls)) == layers + 2 * pairs
            assert sum(t.startswith(b'L') for t in calls) == layers
            assert sum(t.startswith(b'T') for t in calls) == 2 * pairs
            if mode != 'text':
                assert calls[:4] == frames[:4]
    assert report.count('№') == 80
    assert '0.4218' in report and '0.4293' in report
    original = frames
    expected, frames = questions(jar, 'retelling')
    assert len(frames) == len(set(frames)) == 68 and frames[:4] == original[:4]
    assert set(frames[4:]).isdisjoint(original[4:])
    calls.clear()
    with redirect_stderr(io.StringIO()):
        report = evaluate(jar, expected, frames, ask, 'retelling').decode()
    assert calls == frames
    selection = subprocess.check_output(['java', '-jar', str(jar), '--selection'], timeout=30).decode()
    assert selection in report and 'Штатные номера [3, 5, 7, 9, 10]' in selection
    assert 'из них условных 4 | добавлены [11, 13, 15]' in selection
    assert report.count('№') == 160
    whole, limited = report.split('До 2 дополнительных пар')
    assert '№15 · спор · лимит' not in whole
    assert limited.count('№15 · спор · лимит') == 2
    for part, counts in [(whole, [5, 6, 7, 8, 16]), (limited, [5, 6, 7, 7, 7])]:
        rows = [line.split(' | ') for line in part.splitlines() if ' · слой/текст' not in line
                and any(f' | {mode} | ' in line for mode in ('Два чтения', 'Короткий путь', 'Без сита'))]
        assert len(rows) == 15
        for i, count in enumerate(counts):
            for row, layers in zip(rows[i*3:i*3+3], (4 + 2*count, 5 + count, 0)):
                assert list(map(int, row[10:12])) == [layers, 2*count]
                assert int(row[-1]) == layers*10 + count*100
    # Одинаковое число запросов не позволяет подставить другую серию.
    with redirect_stderr(io.StringIO()):
        try:
            evaluate(jar, expected, original, ask, 'retelling')
        except subprocess.CalledProcessError:
            pass
        else:
            raise AssertionError('Приняты ответы другой серии.')
    # Для прежней серии отмена и нарушение порядка должны ловиться как прежде.
    _, frames = questions(jar, 'forge')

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
    print('Проверены три режима суда, пять вариантов очереди, отмена и отказ при подмене номера.')


if __name__ == '__main__':
    check(Path(sys.argv[1]).resolve())
