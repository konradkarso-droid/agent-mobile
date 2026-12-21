#!/usr/bin/env bash
# Проверяем тот же сценарий, что вызывается из приложения. Только синтетические
# объявления. Временный HOME не затрагивает сохранённые результаты владельца.
set -euo pipefail
cd "$(dirname "$0")/../.."
work=$(mktemp -d)
trap 'rm -rf -- "$work"' EXIT
script=$(cat app/src/main/assets/forge/module.sh)
step() { HOME="$work" bash -c "$script" _ "$@"; }
encode() { printf '%s' "$1" | base64 | tr -d '\n'; }
proofs=()
entry="n"
for slot in 1 2 3; do
    files=()
    for ((i=(slot-1)*15; i<slot*15 && i<43; i++)); do
        files+=("$(encode "package forge.generated
internal fun f$i(n: Int): Int = n+1")")
        entry="f$i($entry)"
    done
    result=$(step "$slot" - "${files[@]}")
    [[ $result =~ ^BUILT\ ([a-f0-9]{64}:[a-f0-9]{64})$ ]]
    proofs+=("${result#* }")
done
main=$(encode "package forge.generated
fun transform(n: Int): Int = $entry")
link() { step 0 "$(IFS=,; echo "${proofs[*]}")" "$main"; }
[[ $(link) == LINKED ]]
[[ $(step 3 "${proofs[2]}" "${files[@]}") == "REUSED ${proofs[2]}" ]]
printf 'broken' > "$work/uroboros_tote/parts/part3.jar"
if link; then echo 'Принят испорченный JAR' >&2; exit 1; fi
result=$(step 3 "${proofs[2]}" "${files[@]}")
[[ $result == "BUILT "* ]]
proofs[2]=${result#* }
[[ $(link) == LINKED ]]
echo "44 файла. Повтор, отказ при подмене и пересборка прошли."
