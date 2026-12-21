#!/usr/bin/env bash
# Для Kotlin используем тот же закреплённый разборщик, что и при сборке APK.
set -euo pipefail
cd "$(dirname "$0")/../../.."
tools/project-graph/native.sh
u=app/src/main/java/com/uroboros
"${KOTLINC:-kotlinc}" "$u/util/"{LexemeSpectrum,LocalContinuation,FragmentContracts}.kt \
    "$u/project/"{KotlinTree,ProjectGraph,ProjectContext}.kt tools/forge/desktop/SpectrumUnits.kt \
    -include-runtime -d build/forge-units.jar
