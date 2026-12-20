#!/usr/bin/env bash
# Только уже установленный компилятор; ничего не скачивает и не встраивает в APK.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
kotlinc="$(command -v kotlinc)" || { echo "Нужен установленный kotlinc" >&2; exit 1; }
home="${KOTLIN_HOME:-$(cd "$(dirname "$(readlink -f "$kotlinc")")/.." && pwd)}"
compiler="$home/lib/kotlin-compiler.jar"
test -f "$compiler" || { echo "Нет kotlin-compiler.jar; укажите KOTLIN_HOME" >&2; exit 1; }
if [[ "$#" != 3 && "${1:-}" != --self-test && "$*" != --build-inventory ]]; then echo "Использование: $0 <корпус> <отложенный .kt> <вывод> | --self-test | --build-inventory" >&2; exit 64; fi
version="$("$kotlinc" -version 2>&1)"
expected="${KOTLIN_ANALYSIS_VERSION:-1.9.22}"
[[ "$version" == *"kotlinc-jvm $expected "* ]] || { echo "Ожидается явная версия анализатора $expected, получено: $version" >&2; exit 1; }
if [[ -n "${PREFIX:-}" && -d "$PREFIX/tmp" ]]; then
    tmp="$(mktemp -d "$PREFIX/tmp/uroboros-spectrum.XXXXXXXX")"
else
    tmp="$(mktemp -d)"
fi
trap 'rm -rf "$tmp"' EXIT
"$kotlinc" -cp "$compiler" -d "$tmp/spectrum.jar" "$repo/app/src/main/java/com/uroboros/util/LexemeSpectrum.kt" "$repo/app/src/main/java/com/uroboros/util/FragmentContracts.kt" "$here/SpectrumMain.kt"
# 192m — измеренный на стенде бюджет кучи, не лимит всего процесса или аттестация телефона.
heap="${KOTLIN_ANALYSIS_HEAP:-192m}"
KOTLIN_ANALYSIS_EXPECTED="$expected" java "-Xmx$heap" -cp "$tmp/spectrum.jar:$home/lib/*" SpectrumMainKt --self-test
if [[ "$*" == --build-inventory ]]; then
    mkdir -p "$repo/build"
    cp "$tmp/spectrum.jar" "$repo/build/forge-spectrum.jar"
elif [[ "${1:-}" != --self-test ]]; then
    KOTLIN_ANALYSIS_EXPECTED="$expected" java "-Xmx$heap" -cp "$tmp/spectrum.jar:$home/lib/*" SpectrumMainKt "$@"
fi
