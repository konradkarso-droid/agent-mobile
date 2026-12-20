#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../../.."
src=app/src/main/java/com/uroboros
mkdir -p build
out=build/forge-core.jar
"${KOTLINC:-kotlinc}" "$src"/util/{PromptBudget,LexemeSpectrum}.kt \
    "$src"/will/forge/{ChecklistGraph,Counterexamples,ForgeCore,ForgeIntake,ForgeLayout,ShortlistStudy}.kt \
    tools/forge/desktop/Main.kt -include-runtime -d "$out"
python3 - "$out" <<'PY'
import sys, zipfile
with zipfile.ZipFile(sys.argv[1], 'a') as jar:
    jar.write('tools/forge/fixtures/forge-counterexamples.kt', 'fixture.kt')
    jar.write("app/src/main/java/com/uroboros/util/LocalContinuation.kt", "continuation.kt")
PY
java -jar "$out" demo
java -jar "$out" shortlist
