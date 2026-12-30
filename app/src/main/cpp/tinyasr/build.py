"""Собирает только библиотеку распознавания. Модели в сборку не входят."""
from concurrent.futures import ThreadPoolExecutor
from hashlib import sha256
from pathlib import Path
import subprocess
import sys
import time
from urllib.request import urlopen

REVISION = "39021c5372df3d311c9968583c60331e03ab097b"
TARGET = "aarch64-linux-android"
RUST = "1.96.0"
work = Path(sys.argv[1]).resolve()
source = work / REVISION


def fetch(line):
    checksum, name = line.split()
    path = source / name
    if path.is_file() and sha256(path.read_bytes()).hexdigest() == checksum:
        return
    path.parent.mkdir(parents=True, exist_ok=True)
    for attempt in range(3):
        try:
            with urlopen(f"https://raw.githubusercontent.com/dkaraush/tinyasr/{REVISION}/{name}", timeout=45) as response:
                data = response.read()
            break
        except OSError:
            if attempt == 2:
                raise
            time.sleep(2)
    if sha256(data).hexdigest() != checksum:
        raise ValueError(f"TinyASR — не совпадает SHA-256 файла {name}")
    path.write_bytes(data)


manifest = Path(__file__).with_name("sources.sha256")
with ThreadPoolExecutor(max_workers=4) as pool:
    list(pool.map(fetch, manifest.read_text().splitlines()))

# Повторная сборка с установленным набором инструментов обходится без сети.
installed = subprocess.run(["rustup", "target", "list", "--installed", "--toolchain", RUST],
                           capture_output=True, text=True)
if TARGET not in installed.stdout.splitlines():
    subprocess.run(["rustup", "toolchain", "install", RUST, "--profile", "minimal",
                    "--target", TARGET, "--no-self-update"], check=True)
subprocess.run(["cargo", "+" + RUST, "build", "--release", "--lib", "--offline",
                "--features", "c-api", "--target", TARGET, "--target-dir", str(work / "target")],
               cwd=source, check=True)
(work / "tinyasr.h").write_bytes((source / "include/tinyasr.h").read_bytes())

# В общий архив входят готовый C API и наш доступ к детектору. Проверенные
# исходники и заголовки TinyASR остаются неизменными.
out = work / "target" / TARGET / "release"
subprocess.run(["rustc", "+" + RUST, "--edition=2024", "--crate-type=staticlib",
                "--target", TARGET, "-O", "-C", "panic=abort",
                "--extern", f"tinyasr={out / 'libtinyasr.rlib'}",
                str(Path(__file__).with_name("probe.rs")), "-o", str(out / "libtiny_voice.a")],
               check=True)
