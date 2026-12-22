"""Опыт F33 на доверенном снимке этого репозитория. Рабочие файлы не меняются."""

import argparse
import hashlib
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / "tools/brain-jvm"))
import check as brain

LOST = "memory/desk/Promises.kt"
MAIN = "com.uroboros.will.forge.BuildRulesKt"
LIBS = {
    "junit.jar": "8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3",
    "hamcrest-core.jar": "66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9",
    "json.jar": "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed",
}


def run(folder, *args, refusal=None):
    proc = subprocess.run(args, cwd=folder, text=True, capture_output=True, timeout=600)
    if refusal is not None:
        if proc.returncode == 0 or refusal not in proc.stdout or (folder / "Promises.kt").exists():
            raise RuntimeError(f"Не подтверждён отказ {refusal}\n{proc.stdout}\n{proc.stderr}")
        print("STOP", refusal, flush=True)
    elif proc.returncode:
        raise RuntimeError(proc.stdout + proc.stderr)
    return proc.stdout


def build(work, compiler):
    # В каталоге построения отсутствуют оригинал, тесты, словарь и контрольные ответы.
    source = work / "builder"
    source.mkdir()
    shutil.copyfile(brain.SRC / "will/forge/ForgeCore.kt", source / "ForgeCore.kt")
    shutil.copyfile(HERE / "BuildRules.kt", source / "BuildRules.kt")
    jar = source / "builder.jar"
    run(source, compiler, "-nowarn", "ForgeCore.kt", "BuildRules.kt", "-d", jar)
    rules = (HERE / "rules.txt").read_text()
    for i, (text, args, refusal) in enumerate((
        (rules.replace("+14\n-15", "+14"), [], "days AMBIGUOUS"),
        (rules.replace("+14\n-15", "+14\n-14"), [], "days EXHAUSTED"),
        (rules, ["1"], "action BUDGET"),
        (rules.replace("+14\n-15", "+9\n-10"), [], None),
        (rules, [], None),
    )):
        trial = work / f"trial-{i}"
        trial.mkdir()
        (trial / "rules.txt").write_text(text)
        shutil.copyfile(HERE / "Promises.kt.in", trial / "Promises.kt.in")
        log = run(trial, "kotlin", "-cp", jar, MAIN, *args, refusal=refusal)
    draft = trial / "Promises.kt"
    normal = draft.read_text()
    alternate = (work / "trial-3/Promises.kt").read_text()
    if "const val DAYS = 14" not in normal or alternate != normal.replace("const val DAYS = 14", "const val DAYS = 9"):
        raise ValueError("Смена срока должна изменить только срок")
    print("DAYS 14 -> 9 OK")
    print(log, end="", flush=True)
    return draft


def evaluate(work, generated, compiler, libs):
    # Копируем только явные исходники JVM. Даже при наличии старой сборки
    # в репозитории её классы в путь компилятора не попадают.
    folder = work / "accept"
    folder.mkdir()
    files = []
    def add(src, name):
        dest = folder / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, dest)
        files.append(name)

    required = brain.read_list(brain.MUST)
    if LOST not in required:
        raise ValueError("Изменился состав проверяемого модуля")
    for name in required:
        if name != LOST:
            add(brain.SRC / name, "main/" + name)
    for extra in map(Path, brain.extra_files()):
        add(extra, str(extra.relative_to(ROOT)))
    add(brain.STUBS, "RoomStubs.kt")
    add(generated, "main/" + LOST)
    for test in ("memory/nav/TestVerbs.kt", "memory/desk/PromisesTest.kt", "gate/ChatPromisesTest.kt"):
        add(ROOT / "app/src/test/java/com/uroboros" / test, "tests/" + test)
    add(HERE / "Probe.kt", "Probe.kt")
    assets = folder / "app/src/main/assets"
    assets.mkdir(parents=True)
    shutil.copyfile(ROOT / "app/src/main/assets/lemma_forms.txt", assets / "lemma_forms.txt")
    (folder / "inputs").write_text("\n".join(files))
    run(folder, compiler, "-J-Xmx3g", "-nowarn", "-cp", libs, "-d", "classes", "@inputs")
    cmd = ["kotlin", "-cp", "classes:" + libs]
    log = run(folder, *cmd, "org.junit.runner.JUnitCore", "com.uroboros.memory.desk.PromisesTest",
              "com.uroboros.gate.ChatPromisesTest")
    print(log, end="", flush=True)
    if "OK (35 tests)" not in log or "." * 35 not in log.splitlines():
        raise ValueError("Изменился набор штатных тестов")
    actual = run(folder, *cmd, "com.uroboros.forgecheck.ProbeKt").splitlines()
    expected = (HERE / "reference.tsv").read_text().splitlines()
    if len(actual) != 385 or len(expected) != 385:
        raise ValueError("Изменился контрольный набор")
    failed = []
    for line, reference in zip(actual, expected):
        key, digest = reference.split("\t")
        if line.partition("\t")[0] != key or hashlib.sha256(line.encode()).hexdigest() != digest:
            failed.append(key)
    print(f"F33 Promises {len(actual) - len(failed)}/{len(actual)}", flush=True)
    if failed:
        raise ValueError(f"Расхождения в наблюдениях {failed[:10]}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--libs", type=Path, required=True)
    args = parser.parse_args()
    libs = []
    for name, expected in LIBS.items():
        path = (args.libs / name).resolve(strict=True)
        if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError("Не та версия " + name)
        libs.append(str(path))
    compiler, classpath = brain.toolchain(":".join(libs))
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        generated = build(work, compiler)
        evaluate(work, generated, compiler, classpath)


if __name__ == "__main__":
    main()
