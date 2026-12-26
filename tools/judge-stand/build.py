"""Сборка стенда из исходников приложения. Сети и Android SDK не требует."""
from pathlib import Path
import re
import shutil
import subprocess
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[1]
MAIN = ROOT / 'app/src/main'
LAB = ROOT / 'app/src/test/java/com/uroboros/memory/judge/lab'
OUT = ROOT / 'build/judge-stand.jar'


def vocabulary(tmp):
    # Берём именно границы и список приложения, без зависимостей базы и поиска.
    memory = MAIN / 'java/com/uroboros/memory'
    hourglass = (memory / 'HourglassMemory.kt').read_text(encoding='utf-8')
    meaning = (memory / 'nav/Meaning.kt').read_text(encoding='utf-8')
    def one(pattern, text):
        match, = re.findall(pattern, text, re.MULTILINE)
        return match
    words = tmp / 'Words.kt'
    words.write_text('package com.uroboros.memory\n' +
                     one(r'^internal const val MIN_WORD_LENGTH = [0-9]+$', hourglass) + '\n' +
                     one(r'^internal val STOP_WORDS = setOf\((?s:.*?)^\)$', hourglass), encoding='utf-8')
    threshold = tmp / 'Meaning.kt'
    threshold.write_text('package com.uroboros.memory.nav\nobject Meaning { ' +
                         one(r'^[ ]*const val NOUN_CLOSE = [0-9.]+$', meaning) + ' }', encoding='utf-8')
    return [words, threshold]


def main():
    compiler = shutil.which('kotlinc')
    if not compiler:
        raise SystemExit('Нужен kotlinc в PATH. В проекте используется Kotlin 1.9.22.')
    names = (HERE / 'sources.txt').read_text(encoding='utf-8').splitlines()
    sources = [MAIN / 'java/com/uroboros' / name for name in names]
    sources += [HERE / 'JournalStub.kt', HERE / 'Stand.kt', HERE / 'CourtSession.kt', HERE / 'FalconStudy.kt',
                HERE / 'AbsenceStudy.kt', HERE / 'ExpectedStudy.kt', HERE / 'DissentStudy.kt', HERE / 'LateStudy.kt', HERE / 'LessonStudy.kt', HERE / 'LessonReplay.kt', HERE / 'RevisionStudy.kt', HERE / 'ForgeDemo.kt', HERE / 'ForgeCases.kt', HERE / 'ForgeBench.kt', HERE / 'ObshchStudy.kt', HERE / 'WordStudy.kt']
    sources += sorted(p for p in LAB.glob('*.kt') if not p.name.endswith('Test.kt'))
    sources += [HERE / "AdvanceStudy.kt", HERE / "AdvanceCost.kt", HERE / "ContextChange.kt", HERE / "RevisionScenes.kt", HERE / "RevisionDialogue.kt"]
    OUT.parent.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory(dir=OUT.parent) as tmp:
        jar = Path(tmp) / 'stand.jar'
        sources += [HERE.parent / 'brain-jvm/RoomStubs.kt', *vocabulary(Path(tmp))]
        subprocess.run([compiler, '-nowarn', '-include-runtime', '-d', str(jar),
                        *(str(p) for p in sources)], check=True)
        with zipfile.ZipFile(jar, 'a', compression=zipfile.ZIP_DEFLATED) as z:
            for name in ('lemma_forms.txt', 'verb_person_stems.txt', 'word_stencil6.bin',
                         'meaning_vectors.bin', 'meaning_vectors_SOURCE.md',
                         'judge/pryamoy_sud.txt', 'judge/pryamoy_sud_SOURCE.md',
                         'razvilka/razvilka.txt', 'razvilka/razvilka_SOURCE.md',
                         'lemma_forms_SOURCE.md', 'verb_person_stems_SOURCE.md', 'word_stencil6_SOURCE.md'):
                z.write(MAIN / 'assets' / name, name)
        subprocess.run(['java', '-jar', str(jar), '--test'], check=True)
        jar.replace(OUT)
    print(OUT)


if __name__ == '__main__':
    main()
