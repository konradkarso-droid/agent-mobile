#!/usr/bin/env bash
# Один раз собрать маленький читатель на месте. Результат вне Git.
set -euo pipefail
here="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"
repo="$(cd "$here/../.." && pwd)"
[[ "$#" == 1 && "$1" == *.jar && ! -e "$1" ]] || { echo "Использование: $0 <новый reader.jar>" >&2; exit 64; }
kotlinc -include-runtime -d "$1" "$repo/app/src/main/java/com/uroboros/util/FragmentContracts.kt" "$here/FragmentPlanMain.kt"
