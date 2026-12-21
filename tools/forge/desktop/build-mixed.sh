#!/usr/bin/env bash
# Собирает только доверенный обработчик. Исходники проекта сюда не попадают.
set -euo pipefail
cd "$(dirname "$0")"
: "${KOTLIN_HOME:?Нужен Kotlin 1.9.22}" "${JAVA_HOME:?Нужен OpenJDK 17}"
out=../../../build
mkdir -p "$out"
"$KOTLIN_HOME/bin/kotlinc" -cp "$KOTLIN_HOME/lib/kotlin-compiler.jar" Mixed.kt -d "$out/mixed.jar"
cc -Wall -Wextra -Werror -O2 -shared -fPIC -I"$JAVA_HOME/include" -I"$JAVA_HOME/include/linux" \
  mixed_jvm.c -L"$JAVA_HOME/lib/server" -Wl,-rpath,"$JAVA_HOME/lib/server" -ljvm -o "$out/mixed.so"
