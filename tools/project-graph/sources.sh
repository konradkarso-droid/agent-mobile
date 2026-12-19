#!/usr/bin/env bash
# Исходники зависимостей лежат только в build, не в дереве Git.
set -euo pipefail
cd "$(dirname "$0")/../.."
mkdir -p build/graph-src
checkout() {
  local where="build/graph-src/$1" upstream="$2" rev="$3"
  if [[ ! -d "$where/.git" ]]; then git init -q "$where"; fi
  if ! git -C "$where" cat-file -e "$rev^{commit}" 2>/dev/null; then
    git -C "$where" fetch --no-tags --depth=1 "https://github.com/$upstream.git" "$rev"
  fi
  git -C "$where" checkout --quiet --detach "$rev"
  test "$(git -C "$where" rev-parse HEAD)" = "$rev"
  test -z "$(git -C "$where" status --porcelain)"
}
checkout core tree-sitter/tree-sitter da6fe9beb4f7f67beb75914ca8e0d48ae48d6406
checkout fwcd fwcd/tree-sitter-kotlin d6af96d2e23ef0a8ff5ab512864378cf08fba311
