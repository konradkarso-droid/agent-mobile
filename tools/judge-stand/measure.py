"""Локальная серия M04 на CPU. Отдельная исследовательская утилита, без выбора модели в окне."""
import argparse
from contextlib import contextmanager
import hashlib
from pathlib import Path
import struct
import subprocess
import sys
import time


def take(stream, n):
    chunk = stream.read(n)
    if len(chunk) != n:
        raise ValueError('Неполный ответ исполнителя.')
    return chunk


def size(stream):
    return struct.unpack('>I', take(stream, 4))[0]


def questions(jar, series=None):
    import io
    data = subprocess.check_output(['java', '-jar', str(jar), '--questions', *([series] if series else [])], timeout=60)
    src = io.BytesIO(data)
    expected = take(src, 64)
    count = size(src)
    if count != {None: 260, 'gaps': 16, 'people': 48, 'context': 88, 'fast': 172, 'fork': 62, 'forge': 100, 'dialogue': 84, 'reserve': 68, 'retelling': 68}[series]:
        raise ValueError('Число заданий не совпадает с выбранной серией.')
    tasks = [take(src, size(src)) for _ in range(count)]
    if src.read() or len(set(tasks)) != count:
        raise ValueError('Задания дублируются или есть лишние данные.')
    return expected, tasks


def evaluate(jar, expected, tasks, ask, series=None, trial=None):
    skip, step = (0, 2) if series else (4, 4)
    if series in ('forge', 'dialogue', 'reserve', 'retelling'):
        skip, step = 4, 4
    if series == 'fast':
        skip, step = 4, 2
    if series == 'fork':
        skip, step = 2, 3
    samples = bytearray(expected + struct.pack('>I', len(tasks)))
    for i, task in enumerate(tasks):
        ms, value = ask(task)
        samples.extend(hashlib.sha256(task).digest())
        samples.extend(struct.pack('>QI', ms, len(value)))
        samples.extend(value)
        done = i + 1 - skip
        if done > 0 and not done % step:
            print(f'Пар завершено {done // step} из {(len(tasks) - skip) // step}', file=sys.stderr, flush=True)
    if trial is not None:
        samples.extend(struct.pack('>I', len(trial)) + trial)
    return subprocess.check_output(['java', '-jar', str(jar), '--report', *([series] if series else [])],
                                   input=samples, timeout=90)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('native', type=Path)
    parser.add_argument('weights', type=Path)
    mode = parser.add_mutually_exclusive_group()
    mode.add_argument('--context', dest='series', action='store_const', const='context',
                      help='Контекст, 28 основных пар и две серии по восемь.')
    mode.add_argument('--people', dest='series', action='store_const', const='people',
                      help='Двадцать четыре пары с проверкой персон.')
    mode.add_argument('--gaps', dest='series', action='store_const', const='gaps', help='Отдельные восемь пар на нехватку сведений.')
    mode.add_argument('--retelling', dest='series', action='store_const', const='retelling')
    mode.add_argument('--reserve', dest='series', action='store_const', const='reserve')
    mode.add_argument('--forge', dest='series', action='store_const', const='forge')
    mode.add_argument('--dialogue', dest='series', action='store_const', const='dialogue')
    args = parser.parse_args()
    expected, tasks = questions(args.jar, args.series)
    with reader(args.native, args.weights, expected) as ask:
        report = evaluate(args.jar, expected, tasks, ask, args.series)
    sys.stdout.buffer.write(report)


@contextmanager
def reader(native, weights, expected):
    with weights.open('rb') as src:
        digest = hashlib.file_digest(src, 'sha256').hexdigest()
    if digest.encode() != expected:
        raise SystemExit('Ожидались исходные веса obshch2 Q4_0.')
    with subprocess.Popen([str(native.resolve()), 'sud', str(weights.resolve())],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as engine:
        def ask(task):
            start = time.monotonic_ns()
            engine.stdin.write(task)
            engine.stdin.flush()
            n = size(engine.stdout)
            if n > 12288:
                raise ValueError('Неожиданный размер ответа.')
            value = take(engine.stdout, n)
            return (time.monotonic_ns() - start) // 1_000_000, value

        try:
            yield ask
            engine.stdin.close()
            if engine.wait(timeout=30):
                raise RuntimeError('Исполнитель завершился с ошибкой.')
        finally:
            if engine.poll() is None:
                engine.kill()


if __name__ == '__main__':
    main()
