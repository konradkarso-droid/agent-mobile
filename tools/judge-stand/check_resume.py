"""Возобновление одной задачи в отдельных JVM. Запускать после build.py."""
from contextlib import contextmanager
import os
from pathlib import Path
import re
import shutil
import subprocess
import tempfile

from build import HERE, MAIN, OUT, ROOT


@contextmanager
def tote_runtime(*extra):
    compiler = shutil.which('kotlinc')
    if not compiler or not OUT.is_file():
        raise SystemExit('Нужны kotlinc в PATH и собранный через build.py стенд.')
    kotlin = Path(os.environ.get('KOTLIN_HOME') or Path(compiler).resolve().parents[1])
    coroutines = kotlin / 'lib/kotlinx-coroutines-core-jvm.jar'
    if not coroutines.is_file():
        raise SystemExit('Укажите KOTLIN_HOME с библиотекой kotlinx-coroutines-core-jvm.jar.')
    main_src = MAIN / 'java/com/uroboros'
    with tempfile.TemporaryDirectory() as work:
        root = Path(work)
        zone = root / 'Zone.kt'
        watchdog = (main_src / 'safety/DeviceSafetyWatchdog.kt').read_text(encoding='utf-8')
        enum, = re.findall(r'^enum class SafetyZone \{.*?^\}', watchdog, re.M | re.S)
        zone.write_text('package com.uroboros.safety\n' + enum, encoding='utf-8')
        sources = [zone, main_src / 'safety/SafetyZoneSource.kt', *extra]
        sources += [main_src / 'will' / (name + '.kt') for name in
                    ('ToteEngine', 'EnergyBudget', 'PendingQuerySource', 'QueryUrgencyClassifier')]
        classes = root / 'classes'
        cp = os.pathsep.join(map(str, (OUT, coroutines)))
        subprocess.run([compiler, '-cp', cp, f'-Xfriend-paths={OUT}', '-d', str(classes),
                        *map(str, sources)], check=True)

        yield root, str(classes) + os.pathsep + cp


def main():
    tests = ROOT / 'app/src/test/java/com/uroboros/will'
    with tote_runtime(tests / 'NestedCourt.kt', tests / 'ResumeCycle.kt', HERE / 'ResumeStudy.kt') as (root, cp):
        def run(directory, step):
            subprocess.run(['java', '-cp', cp,
                            'com.uroboros.will.ResumeStudyKt', str(directory), step], check=True)

        local = root / 'local'
        for step in ('start', 'resume', 'local', 'done'):
            run(local, step)
        # Второй опыт. Меняем исполнителя только после остановки процесса.
        phone, server = root / 'phone', root / 'server'
        for step in ('start', 'resume', 'release', 'old'):
            run(phone, step)
        phone.rename(server)
        for step in ('control', 'done'):
            run(server, step)


if __name__ == '__main__':
    main()
