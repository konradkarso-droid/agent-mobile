"""Опыт F33 на доверенном снимке этого репозитория. Рабочие файлы не меняются."""

import argparse
import hashlib
import json
import os
import re
from pathlib import Path
import shutil
import subprocess
import sys
import tempfile
import zipfile

HERE = Path(__file__).resolve().parent
ROOT = HERE.parents[2]
sys.path.insert(0, str(ROOT / "tools/brain-jvm"))
import check as brain
sys.path.insert(0, str(HERE))
import seed

KOTLIN_SHA = "88b39213506532c816ff56348c07bbeefe0c8d18943bffbad11063cf97cac3e6"
CORE = "will/forge/ForgeCore.kt"
TESTS = ("memory/nav/TestVerbs.kt", "memory/desk/PromisesTest.kt", "gate/ChatPromisesTest.kt")


def model_files():
    # Нормализуем разделители также на Windows.
    return [p for d in brain.EXTRA_MODEL_DIRS for p in sorted((ROOT / d).rglob("*.kt"))
            if "models" in p.parts and not re.search(r"^import androidx?\.", p.read_text(encoding="utf-8"), re.M)]


LOST = "memory/desk/Promises.kt"
MAIN = "com.uroboros.will.forge.BuildRulesKt"
LIBS = {
    "junit.jar": "8e495b634469d64fb8acfa3495a065cbacc8a0fff55ce1e31007be4c16dc57d3",
    "hamcrest-core.jar": "66fdef91e9739348df7a096aa384a5685f4e875584cce89386a7a47251c4d8e9",
    "json.jar": "3cf6cd6892e32e2b4c1c39e0f52f5248a2f5b37646fdfbb79a66b46b618414ed",
}


def run(folder, *args, refusal=None):
    env = dict(os.environ, JAVA_TOOL_OPTIONS="-Dfile.encoding=UTF-8")
    proc = subprocess.run(args, cwd=folder, encoding="utf-8", capture_output=True, timeout=600, env=env)
    if refusal is not None:
        if proc.returncode == 0 or refusal not in proc.stdout or (folder / "Promises.kt").exists():
            raise RuntimeError(f"Не подтверждён отказ {refusal}\n{proc.stdout}\n{proc.stderr}")
        print("STOP", refusal, flush=True)
    elif proc.returncode:
        raise RuntimeError(proc.stdout + proc.stderr)
    return proc.stdout


def compile_kt(folder, kotlin, *args):
    run(folder, "java", "-Xmx3g", "-cp", kotlin / "lib/*", "org.jetbrains.kotlin.cli.jvm.K2JVMCompiler",
        "-kotlin-home", kotlin, "-nowarn", *args)


def build(work, kotlin, core):
    # В каталоге построения отсутствуют оригинал, тесты, словарь и контрольные ответы.
    source = work / "builder"
    source.mkdir()
    shutil.copyfile(core, source / "ForgeCore.kt")
    shutil.copyfile(HERE / "BuildRules.kt", source / "BuildRules.kt")
    jar = source / "builder.jar"
    compile_kt(source, kotlin, "ForgeCore.kt", "BuildRules.kt", "-d", jar)
    rules = (HERE / "rules.txt").read_text(encoding="utf-8")
    for i, (text, args, refusal) in enumerate((
        (rules.replace("+14\n-15", "+14"), [], "days AMBIGUOUS"),
        (rules.replace("+14\n-15", "+14\n-14"), [], "days EXHAUSTED"),
        (rules, ["1"], "action BUDGET"),
        (rules.replace("+14\n-15", "+9\n-10"), [], None),
        (rules, [], None),
    )):
        trial = work / f"trial-{i}"
        trial.mkdir()
        (trial / "rules.txt").write_text(text, encoding="utf-8")
        shutil.copyfile(HERE / "Promises.kt.in", trial / "Promises.kt.in")
        log = run(trial, "java", "-cp", str(jar) + os.pathsep + str(kotlin / "lib/kotlin-stdlib.jar"), MAIN, *args, refusal=refusal)
    draft = trial / "Promises.kt"
    normal = draft.read_text(encoding="utf-8")
    alternate = (work / "trial-3/Promises.kt").read_text(encoding="utf-8")
    if "const val DAYS = 14" not in normal or alternate != normal.replace("const val DAYS = 14", "const val DAYS = 9"):
        raise ValueError("Смена срока должна изменить только срок")
    print("DAYS 14 -> 9 OK")
    print(log, end="", flush=True)
    return draft


def evaluate(work, generated, kotlin, libs, core):
    # Копируем только явные исходники JVM. Даже при наличии старой сборки
    # в репозитории её классы в путь компилятора не попадают.
    folder = work / "accept"
    folder.mkdir()
    shutil.copyfile(brain.SRC / "documents/DocumentText.java", folder / "DocumentText.java")
    run(folder, "javac", "-encoding", "UTF-8", "-d", "classes", "DocumentText.java")
    libs = "classes" + os.pathsep + libs
    files = []
    def add(src, name):
        dest = folder / name
        dest.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(src, dest)
        files.append(name)

    required = brain.read_list(brain.MUST)
    if LOST not in required or CORE not in required:
        raise ValueError("Изменился состав проверяемого модуля")
    for name in required:
        if name != LOST:
            add(core if name == CORE else brain.SRC / name, "main/" + name)
    for extra in model_files():
        add(extra, extra.relative_to(ROOT).as_posix())
    add(brain.STUBS, "RoomStubs.kt")
    add(generated, "main/" + LOST)
    for test in TESTS:
        add(ROOT / "app/src/test/java/com/uroboros" / test, "tests/" + test)
    add(HERE / "Probe.kt", "Probe.kt")
    add(HERE / "RecoveryTest.kt", "RecoveryTest.kt")
    assets = folder / "app/src/main/assets"
    assets.mkdir(parents=True)
    shutil.copyfile(ROOT / "app/src/main/assets/lemma_forms.txt", assets / "lemma_forms.txt")
    (folder / "inputs").write_text("\n".join(files))
    compile_kt(folder, kotlin, "-cp", libs, "-d", "classes", "@inputs")
    cmd = ["java", "-cp", libs + os.pathsep + str(kotlin / "lib/kotlin-stdlib.jar")]
    print(run(folder, *cmd, "com.uroboros.forgecheck.RecoveryTestKt"), end="", flush=True)
    log = run(folder, *cmd, "org.junit.runner.JUnitCore", "com.uroboros.memory.desk.PromisesTest",
              "com.uroboros.gate.ChatPromisesTest")
    print(log, end="", flush=True)
    if "OK (35 tests)" not in log or "." * 35 not in log.splitlines():
        raise ValueError("Изменился набор штатных тестов")
    actual = run(folder, *cmd, "com.uroboros.forgecheck.ProbeKt").splitlines()
    expected = (HERE / "reference.tsv").read_text(encoding="utf-8").splitlines()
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


def verify_snapshot():
    inventory = (ROOT / "blueprint.sha256").read_text(encoding="utf-8").splitlines()
    paths = (p for p in sorted(ROOT.rglob("*")) if p.is_file())
    actual = [hashlib.sha256(p.read_bytes()).hexdigest() + "  " + p.relative_to(ROOT).as_posix()
              for p in paths if p != ROOT / "blueprint.sha256"]
    if sorted(actual) != sorted(inventory):
        raise ValueError("Изменился состав или содержимое снимка F33")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--libs", type=Path, required=True)
    parser.add_argument("--recover", type=Path, help="Два отсутствующих файла в новый каталог")
    tool = parser.add_mutually_exclusive_group()
    tool.add_argument("--kotlin-home", type=Path)
    tool.add_argument("--compiler-zip", type=Path, help="Официальный архив Kotlin 1.9.22")
    args = parser.parse_args()
    if args.recover and (args.recover.exists() or args.recover.is_symlink() or
                         any((brain.SRC / name).exists() for name in (CORE, LOST))):
        parser.error("Нужны снимок без обоих оригиналов и новый каталог результата")
    if args.recover:
        verify_snapshot()
    libs = []
    for name, expected in LIBS.items():
        path = (args.libs / name).resolve(strict=True)
        if hashlib.sha256(path.read_bytes()).hexdigest() != expected:
            raise ValueError("Не та версия " + name)
        libs.append(str(path))
    with tempfile.TemporaryDirectory() as temp:
        work = Path(temp)
        if args.compiler_zip:
            with args.compiler_zip.open("rb") as archive:
                if hashlib.file_digest(archive, "sha256").hexdigest() != KOTLIN_SHA:
                    raise ValueError("Неверная версия компилятора")
                archive.seek(0)
                with zipfile.ZipFile(archive) as source:
                    source.extractall(work)
            kotlin = work / "kotlinc"
        elif args.kotlin_home:
            kotlin = args.kotlin_home.resolve(strict=True)
        else:
            compiler, _ = brain.toolchain("")
            kotlin = Path(compiler).resolve().parents[1]
        classpath = os.pathsep.join([str(kotlin / "lib/kotlinx-coroutines-core-jvm.jar"), *libs])
        core = brain.SRC / CORE
        if args.recover:
            core = work / "ForgeCore.kt"
            core.write_text(seed.restore((HERE / "ForgeCore.kt.in").read_text(encoding="utf-8"),
                                         json.loads((HERE / "decisions.json").read_text(encoding="utf-8"))),
                            encoding="utf-8")
        generated = build(work, kotlin, core)
        evaluate(work, generated, kotlin, classpath, core)
        if args.recover:
            verify_snapshot()
            args.recover.mkdir()
            for path, dest in ((core, CORE), (generated, LOST)):
                target = args.recover / brain.SRC.relative_to(ROOT) / dest
                target.parent.mkdir(parents=True)
                with target.open("xb") as out:
                    out.write(path.read_bytes())
            print("F33 verified", args.recover)


if __name__ == "__main__":
    main()
