#!/usr/bin/env bash
set -euo pipefail
cd "$(dirname "$0")/../.."
tools/project-graph/sources.sh
jdk="${JNI_HOME:-${JAVA_HOME:-$(dirname "$(dirname "$(readlink -f "$(command -v javac)")")")}}"
src=build/graph-src
cc -std=gnu11 -Os -fPIC -shared -fvisibility=hidden -I"$jdk/include" -I"$jdk/include/linux" \
  -I"$src/core/lib/include" -I"$src/core/lib/src" -I"$src/fwcd/src" \
  app/src/main/cpp/project/tree.c "$src/core/lib/src/lib.c" "$src/fwcd/src/"{parser,scanner}.c \
  -o build/liburoboros_graph.so
