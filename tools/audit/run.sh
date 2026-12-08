#!/usr/bin/env bash
# ============================================================================
# Запуск архитектурного прибора (tools/audit/Audit.kt) одной командой из
# корня репозитория: ./tools/audit/run.sh
# Без Android и без сети: нужен только локальный kotlinc и java.
# Полная документация, границы прибора и коды выхода — tools/audit/README.md.
#
# Аргументы (передаются прибору):
#   --map <путь>      где читать MAP (умолчание: .github/workflows/audit.yml
#                     репозитория, из которого запущен скрипт);
#   --root <путь>     корень исходников (умолчание: app/src/main/java/com/uroboros);
#   --baseline <путь> базлайн канала A (умолчание: tools/audit/baseline-A.txt);
#   --emit-baseline <путь> переснять базлайн: записать текущий список канала A
#                     в файл (регрессия в этом прогоне не сверяется).
# Примеры см. в tools/audit/README.md («проверка чужой ветки»).
# ============================================================================
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # .../tools/audit
REPO_ROOT="$(cd "$HERE/../.." && pwd)"                 # корень репозитория

MAP_DEFAULT="$REPO_ROOT/.github/workflows/audit.yml"
ROOT_DEFAULT="$REPO_ROOT/app/src/main/java/com/uroboros"
BASELINE_DEFAULT="$HERE/baseline-A.txt"

# --- аргументы (умолчания заполняются только если флаг не передан) ---
MAP_ARG=""; ROOT_ARG=""; BASELINE_ARG=""; EMIT_ARG=""
while [ $# -gt 0 ]; do
  case "$1" in
    --map)      [ $# -ge 2 ] || { echo "run.sh: у --map нет значения" >&2; exit 64; }; MAP_ARG="$2"; shift 2 ;;
    --root)     [ $# -ge 2 ] || { echo "run.sh: у --root нет значения" >&2; exit 64; }; ROOT_ARG="$2"; shift 2 ;;
    --baseline) [ $# -ge 2 ] || { echo "run.sh: у --baseline нет значения" >&2; exit 64; }; BASELINE_ARG="$2"; shift 2 ;;
    --emit-baseline) [ $# -ge 2 ] || { echo "run.sh: у --emit-baseline нет значения" >&2; exit 64; }; EMIT_ARG="$2"; shift 2 ;;
    *) echo "run.sh: неизвестный аргумент: $1 (допустимы --map, --root, --baseline, --emit-baseline)" >&2; exit 64 ;;
  esac
done
[ -n "$MAP_ARG" ] || MAP_ARG="$MAP_DEFAULT"
[ -n "$ROOT_ARG" ] || ROOT_ARG="$ROOT_DEFAULT"
[ -n "$BASELINE_ARG" ] || BASELINE_ARG="$BASELINE_DEFAULT"

# --- компилятор Kotlin: PATH, затем $KOTLINC_HOME (Termux: pkg install kotlin) ---
KOTLINC_BIN="$(command -v kotlinc 2>/dev/null || true)"
if [ -z "$KOTLINC_BIN" ] && [ -n "${KOTLINC_HOME:-}" ] && [ -x "${KOTLINC_HOME}/bin/kotlinc" ]; then
  KOTLINC_BIN="${KOTLINC_HOME}/bin/kotlinc"
fi
if [ -z "$KOTLINC_BIN" ]; then
  echo "run.sh: kotlinc не найден. Прибор — чистый Kotlin на JVM, для сборки нужен локальный" >&2
  echo "компилятор: установи kotlin (Termux: pkg install kotlin; GitHub CI ставит свой," >&2
  echo "см. .github/workflows/audit.yml) или укажи каталог через KOTLINC_HOME." >&2
  exit 70
fi
JAVA_BIN="$(command -v java 2>/dev/null || true)"
if [ -z "$JAVA_BIN" ]; then
  echo "run.sh: java не найдена в PATH — прибор исполняется на JVM." >&2
  exit 70
fi

# --- сборка (кэш: пересобираем, только если исходник новее jar) ---
BUILD_DIR="$HERE/build"
JAR="$BUILD_DIR/audit.jar"
mkdir -p "$BUILD_DIR"
if [ ! -f "$JAR" ] || [ "$HERE/Audit.kt" -nt "$JAR" ]; then
  echo "run.sh: компилирую прибор (kotlinc)…" >&2
  "$KOTLINC_BIN" "$HERE/Audit.kt" -include-runtime -d "$JAR"
fi

# --- запуск ---
TOOL_ARGS=(--map "$MAP_ARG" --root "$ROOT_ARG")
if [ -n "$EMIT_ARG" ]; then
  TOOL_ARGS+=(--emit-baseline "$EMIT_ARG")
else
  TOOL_ARGS+=(--baseline "$BASELINE_ARG")
fi
exec "$JAVA_BIN" -jar "$JAR" "${TOOL_ARGS[@]}"
