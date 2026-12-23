#!/usr/bin/env bash
# Сборка индекса на Linux. На телефоне нужен только малый читатель и разбор изменившегося текста.
set -euo pipefail
cd "$(dirname "$0")/../.."
tools/project-graph/native.sh
u=app/src/main/java/com/uroboros
out=app/build/generated/project/assets
mkdir -p "$out"
# Удаляем ресурсы прежней сборки при обновлении без clean.
rm -f "$out"/project.{graph,routes,tokens}.gz
tools/forge/pack-orders.sh
cp build/graph-src/core/LICENSE "$out/tree-sitter-LICENSE.txt"
cp build/graph-src/fwcd/LICENSE "$out/fwcd-LICENSE.txt"
if [[ -n "${GRAPH_COMPILER_CP:-}" ]]; then
  compiler=(java -cp "$GRAPH_COMPILER_CP" org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -no-stdlib -no-reflect -cp "$GRAPH_COMPILER_CP")
  runner=(java -Djava.library.path=build -cp "build/graph-classes:$GRAPH_COMPILER_CP")
else
  compiler=(kotlinc)
  runner=(kotlin -J-Djava.library.path=build -cp build/graph-classes)
fi
"${compiler[@]}" "$u/util/"{FragmentContracts,LexemeSpectrum,LocalContinuation}.kt "$u/project/"{ProjectContext,ProjectGraph,GraphSnapshot,KotlinTree,ProjectStudy}.kt \
  tools/project-graph/BuildGraph.kt -d build/graph-classes
revision=$(git rev-parse HEAD 2>/dev/null || echo dirty)
if [[ -n "$(git status --porcelain -- app/src docs/orders)" ]]; then revision=dirty; fi
"${runner[@]}" BuildGraphKt "$revision" "$out"
