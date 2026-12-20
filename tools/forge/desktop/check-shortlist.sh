#!/usr/bin/env bash
# Только результат локальной сборки. Не читаем и не исполняем входящие ZIP.
set -euo pipefail
cd "$(dirname "$0")/../../.."
bash tools/forge/desktop/build.sh
tmp=$(mktemp -d)
trap 'rm -rf "$tmp"' EXIT
java -jar build/forge-core.jar shortlist-source > "$tmp/Standalone.kt"
"${KOTLINC:-kotlinc}" "$tmp/Standalone.kt" tools/forge/desktop/VerifyShortlist.kt -include-runtime -d "$tmp/test.jar"
java -jar "$tmp/test.jar"
