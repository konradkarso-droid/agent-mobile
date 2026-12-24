"""Живой отвод реплики и два ответа суда на один и тот же диалог. Только локальные файлы."""
import argparse
import hashlib
import io
from pathlib import Path
import subprocess
import sys
import tempfile

from measure import evaluate, questions, reader, size, take

WALL = Path(__file__).resolve().parents[2] / 'docs/razvilka/stena.txt'


def live_batch(tasks, wall):
    digest = hashlib.sha256(wall).hexdigest().encode()
    records = bytearray()
    for i, task in enumerate(tasks):
        src = io.BytesIO(task)
        if take(src, 1) != b'R' or take(src, size(src)) != digest:
            raise ValueError('Неверная подача разговора или другая стена.')
        head, segment = take(src, size(src)), take(src, size(src))
        if (not head or not segment or src.read() or
                any(t in head + segment for t in (b'@@', b'\x1f', b'\x1d'))):
            raise ValueError('Повреждены границы реплики.')
        records.extend(b'@@r%d\n' % i + head + b'\x1f' + segment + b'\x1d')
    return records


def collect(live, weights, expected, frames):
    with weights.open('rb') as src:
        if hashlib.file_digest(src, 'sha256').hexdigest().encode() != expected:
            raise ValueError('Для отвода нужен исходный obshch2 Q4_0.')
    tasks = [t for t in frames if t[:1] == b'R']
    if len(tasks) != 20 or len(set(tasks)) != len(tasks):
        raise ValueError('Ожидалось двадцать разных разговоров.')
    with tempfile.TemporaryDirectory() as work:
        batch, states = Path(work) / 'turns', Path(work) / 'states'
        batch.write_bytes(live_batch(tasks, WALL.read_bytes()))
        subprocess.run([live.resolve(), weights.resolve(), WALL, batch, '21', states],
                       check=True, stdout=sys.stderr)
        with states.open('rb') as src:
            # Отвод идёт на всём запросе. Время одного вызова сюда не подставляем.
            result = {task: (0, take(src, 12288)) for task in tasks}
            if src.read():
                raise ValueError('Лишние состояния в отводе.')
            return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'native', 'live', 'weights'):
        parser.add_argument(name, type=Path)
    args = parser.parse_args()
    expected, frames = questions(args.jar, 'fork')
    samples = collect(args.live, args.weights, expected, frames)
    # Сперва отпускаем модель отвода, затем загружаем ту же модель для суда.
    with reader(args.native, args.weights, expected) as ask:
        report = evaluate(args.jar, expected, frames, lambda t: samples[t] if t[:1] == b'R' else ask(t), 'fork')
    sys.stdout.buffer.write(report)


if __name__ == '__main__':
    main()
