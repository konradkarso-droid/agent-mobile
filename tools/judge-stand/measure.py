"""Локальная серия M04 на CPU. Отдельная исследовательская утилита, без выбора модели в окне."""
import argparse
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


def questions(jar, gaps=False):
    import io
    data = subprocess.check_output(['java', '-jar', str(jar), '--questions', *(['gaps'] if gaps else [])], timeout=60)
    src = io.BytesIO(data)
    expected = take(src, 64)
    count = size(src)
    if count != (16 if gaps else 260):
        raise ValueError('Число заданий не совпадает с выбранной серией.')
    tasks = [take(src, size(src)) for _ in range(count)]
    if src.read() or len(set(tasks)) != count:
        raise ValueError('Задания дублируются или есть лишние данные.')
    return expected, tasks


def evaluate(jar, expected, tasks, ask, gaps=False):
    skip, step = (0, 2) if gaps else (4, 4)
    samples = bytearray(expected + struct.pack('>I', len(tasks)))
    for i, task in enumerate(tasks):
        ms, value = ask(task)
        samples.extend(hashlib.sha256(task).digest())
        samples.extend(struct.pack('>QI', ms, len(value)))
        samples.extend(value)
        done = i + 1 - skip
        if done > 0 and not done % step:
            print(f'Пар завершено {done // step} из {(len(tasks) - skip) // step}', file=sys.stderr, flush=True)
    return subprocess.check_output(['java', '-jar', str(jar), '--report', *(['gaps'] if gaps else [])],
                                   input=samples, timeout=90)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('jar', type=Path)
    parser.add_argument('native', type=Path)
    parser.add_argument('weights', type=Path)
    parser.add_argument('--gaps', action='store_true', help='Отдельные восемь пар на нехватку сведений.')
    args = parser.parse_args()
    expected, tasks = questions(args.jar, args.gaps)
    with args.weights.open('rb') as src:
        digest = hashlib.file_digest(src, 'sha256').hexdigest()
    if digest.encode() != expected:
        raise SystemExit('Ожидались исходные веса obshch2 Q4_0.')
    with subprocess.Popen([str(args.native.resolve()), 'sud', str(args.weights.resolve())],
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
            report = evaluate(args.jar, expected, tasks, ask, args.gaps)
            engine.stdin.close()
            if engine.wait(timeout=30):
                raise RuntimeError('Исполнитель завершился с ошибкой.')
            sys.stdout.buffer.write(report)
        finally:
            if engine.poll() is None:
                engine.kill()


if __name__ == '__main__':
    main()
