"""Сборка стенда из исходников приложения. Сети и Android SDK не требует."""
from pathlib import Path
import shutil
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MAIN = ROOT / 'app/src/main'
LAB = ROOT / 'app/src/test/java/com/uroboros/memory/judge/lab'
OUT = ROOT / 'build/judge-stand.jar'


def main():
    compiler = shutil.which('kotlinc')
    if not compiler:
        raise SystemExit('Нужен kotlinc в PATH. В проекте используется Kotlin 1.9.22.')
    names = (HERE / 'sources.txt').read_text(encoding='utf-8').splitlines()
    sources = [MAIN / 'java/com/uroboros' / name for name in names]
    sources += [HERE / 'JournalStub.kt', HERE / 'Stand.kt']
    sources += sorted(p for p in LAB.glob('*.kt') if not p.name.endswith('Test.kt'))
    OUT.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT.parent) as tmp:
        jar = Path(tmp) / 'stand.jar'
        subprocess.run([compiler, '-nowarn', '-include-runtime', '-d', str(jar),
                        *(str(p) for p in sources)], check=True)
        with zipfile.ZipFile(jar, 'a', compression=zipfile.ZIP_DEFLATED) as z:
            for name in ('lemma_forms.txt', 'verb_person_stems.txt', 'word_stencil6.bin',
                         'razvilka/razvilka.txt', 'razvilka/razvilka_SOURCE.md',
                         'lemma_forms_SOURCE.md', 'verb_person_stems_SOURCE.md', 'word_stencil6_SOURCE.md'):
                z.write(MAIN / 'assets' / name, name)
        subprocess.run(['java', '-jar', str(jar), '--test'], check=True)
        jar.replace(OUT)
    print(OUT)


if __name__ == '__main__':
    main()
