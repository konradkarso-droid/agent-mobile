"""До утраты файлов подготовить отдельный, неполный по замыслу снимок F33."""
from pathlib import Path
import shutil
import hashlib
import sys

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE))
import run
import seed


def prepare(dest):
    if dest.exists():
        raise FileExistsError(dest)
    source = run.brain.SRC
    excluded = {source / run.LOST, source / run.CORE}
    files = [source / name for name in run.brain.read_list(run.brain.MUST)]
    files += [source / "documents/DocumentText.java", run.brain.MUST, run.brain.STUBS,
              Path(run.brain.__file__), run.ROOT / "app/src/main/assets/lemma_forms.txt"]
    files += run.model_files()
    files += [run.ROOT / "app/src/test/java/com/uroboros" / name for name in run.TESTS]
    files += [HERE / name for name in ("run.py", "seed.py", "decisions.json", "example.json",
              "BuildRules.kt", "Probe.kt", "RecoveryTest.kt", "Promises.kt.in", "rules.txt",
              "reference.tsv", "README.md", "test_seed.py")]
    files += [run.ROOT / name for name in ("LICENSE", "NOTICE") if (run.ROOT / name).is_file()]
    skeleton = seed.frame((source / run.CORE).read_text(encoding="utf-8"))
    dest.mkdir()
    for path in sorted(set(files) - excluded):
        target = dest / path.relative_to(run.ROOT)
        target.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(path, target)
    (dest / HERE.relative_to(run.ROOT) / "ForgeCore.kt.in").write_text(skeleton, encoding="utf-8")
    inventory = [hashlib.sha256(p.read_bytes()).hexdigest() + "  " + p.relative_to(dest).as_posix()
                 for p in sorted(dest.rglob("*")) if p.is_file()]
    (dest / "blueprint.sha256").write_text("\n".join(inventory) + "\n", encoding="utf-8")


if __name__ == "__main__":
    prepare(Path(sys.argv[1]))
