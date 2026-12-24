"""Сборка опыта с лентами из того же списка переносимых исходников, что у brain-jvm."""
import argparse
import os
from pathlib import Path
import subprocess
import sys
import tempfile

HERE = Path(__file__).resolve().parent
sys.path.insert(0, str(HERE.parent / "brain-jvm"))
import check as brain


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--libs", required=True, help="Путь к org.json, как в brain-jvm")
    args = parser.parse_args()
    compiler, deps = brain.toolchain(args.libs)
    files = [brain.SRC / name for name in brain.read_list(brain.MUST)]
    files += [brain.STUBS, brain.REPO / "app/src/test/java/com/uroboros/memory/nav/TestVerbs.kt",
              HERE / "Forecast.kt", HERE / "Persistence.kt"]
    out = brain.REPO / "build"
    out.mkdir(exist_ok=True)
    with tempfile.TemporaryDirectory() as tmp:
        subprocess.run(["javac", "-encoding", "UTF-8", "-d", tmp,
                        brain.SRC / "documents/DocumentText.java"], check=True)
        subprocess.run([compiler, "-J-Xmx3g", "-nowarn", "-cp", tmp + os.pathsep + deps,
                        "-d", tmp, *brain.extra_files(), *files], check=True)
        import zipfile
        with zipfile.ZipFile(out / "dialogue-stand.jar", "w", zipfile.ZIP_DEFLATED) as jar:
            for path in sorted(Path(tmp).rglob("*")):
                if path.is_file():
                    jar.write(path, path.relative_to(tmp))


if __name__ == "__main__":
    main()
