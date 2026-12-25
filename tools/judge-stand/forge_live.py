"""Одна серия с настоящими пропусками вызовов. Только местный исполнитель M04."""
import argparse
from pathlib import Path
import struct
import subprocess
import time

from measure import questions, reader, size


def run(jar, tasks, ask, mode, reserve=None):
    if mode not in ('short', 'full', 'text'):
        raise ValueError('Неизвестный режим сита.')
    flags = [] if reserve is None else [reserve]
    with subprocess.Popen(['java', '-jar', str(jar), '--forge-live', mode, *flags],
                          stdin=subprocess.PIPE, stdout=subprocess.PIPE) as client:
        try:
            last = -1
            while True:
                index = size(client.stdout)
                if index == 0xffffffff:
                    result = client.stdout.read(8192)
                    if len(result) == 8192 or client.wait(timeout=15):
                        raise RuntimeError('Стенд не завершил отчёт.')
                    return result.decode()
                if not last < index < len(tasks):
                    raise ValueError('Нарушена последовательность вызовов.')
                last = index
                ms, value = ask(tasks[index])
                client.stdin.write(struct.pack('>IQI', index, ms, len(value)) + value)
                client.stdin.flush()
        finally:
            if client.poll() is None:
                client.kill()


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    for name in ('jar', 'native', 'weights'):
        parser.add_argument(name, type=Path)
    parser.add_argument('--mode', choices=['short', 'full', 'text'], default='short')
    parser.add_argument('--reserve', choices=('current', 'lemma', 'person', 'wide', 'all'), help='Новая серия и способ отбора пар')
    args = parser.parse_args()
    expected, tasks = questions(args.jar, 'reserve' if args.reserve else 'forge')
    with reader(args.native, args.weights, expected) as ask:
        started = time.monotonic()
        result = run(args.jar, tasks, ask, args.mode, args.reserve)
    print(result, end='')
    print('Весь прогон с запуском JVM и исполнителя, секунд', round(time.monotonic() - started, 2))


if __name__ == '__main__':
    main()
