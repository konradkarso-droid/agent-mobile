#!/usr/bin/env bash
# Только уже установленный компилятор; ничего не скачивает и не встраивает в APK.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
kotlinc="$(command -v kotlinc)" || { echo "Нужен установленный kotlinc 1.9.22" >&2; exit 1; }
home="$(cd "$(dirname "$(readlink -f "$kotlinc")")/.." && pwd)"
compiler="$home/lib/kotlin-compiler.jar"
test -f "$compiler" || { echo "Не найден kotlin-compiler.jar в установленном Kotlin" >&2; exit 1; }
if [[ "$#" != 3 && "${1:-}" != --self-test ]]; then echo "Использование: $0 <корпус> <отложенный .kt> <вывод> | --self-test" >&2; exit 64; fi
version="$("$kotlinc" -version 2>&1)"
[[ "$version" == *"1.9.22"* ]] || { echo "Версия анализатора должна совпадать с проектом: $version" >&2; exit 1; }
tmp="$(mktemp -d)"
trap 'rm -rf "$tmp"' EXIT
"$kotlinc" -cp "$compiler" -d "$tmp" "$repo/app/src/main/java/com/uroboros/util/LexemeSpectrum.kt" "$here/SpectrumMain.kt"
"$home/bin/kotlin" -cp "$tmp:$compiler" SpectrumMainKt "$@"
