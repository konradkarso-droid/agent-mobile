#!/usr/bin/env bash
# Только объекты коммита, включая при локальной сборке с изменённой рабочей копией.
# Не включаем личную переписку и произвольные документы. Проверка
# ссылок на свидетельства остаётся у владельца.
set -euo pipefail
cd "$(dirname "$0")/../.."
out=app/build/generated/project/assets/forge-orders
mkdir -p "$out"
find "$out" -maxdepth 1 -type f -delete
if ! revision=$(git rev-parse --verify 'HEAD^{commit}' 2>/dev/null); then
    echo 'Кузница: без Git источник заказов недоступен' >&2
    exit 0
fi
git show "$revision:CHECKLIST.md" > "$out/CHECKLIST.md"
# Карта в workflow — последовательность пар с завершающей запятой.
# Оставляем весь блок, в том числе ошибки. Проверяет читатель в приложении.
git show "$revision:.github/workflows/audit.yml" | awk '
    /^      MAP: \|$/ { active=1; next }
    active && /^        / { print; next }
    active { active=0 }
' > "$out/audit.map"
git ls-tree -r --name-only "$revision" -- docs/orders/ | while IFS= read -r path; do
    [[ "$path" =~ ^docs/orders/[a-z0-9][a-z0-9-]{2,63}\.md$ ]] || continue
    if git grep -q '^~~~forge-intake$' "$revision" -- "$path"; then
        order="$out/${path##*/}"
        git show "$revision:$path" > "$order"
        # Имя ресурса однозначно задаётся путём. Нет подстановки по позиции.
        deps=$(sed -n '/^~~~forge-intake$/,/^~~~$/s/^dependencies: //p' "$order")
        IFS=, read -ra sources <<< "$deps"
        # Максимум 16 файлов вместе с главным. Общий объём повторно проверяется при допуске.
        if (( ${#sources[@]} <= 15 )); then
            for dep in "${sources[@]}"; do
                [[ "$dep" =~ ^([a-zA-Z0-9_]+/)*[a-zA-Z0-9_]+\.kt$ ]] || continue
                obj="$revision:app/src/main/java/com/uroboros/$dep"
                if git cat-file -e "$obj" 2>/dev/null && (( $(git cat-file -s "$obj") <= 8192 )); then
                    git show "$obj" > "${order%.md}.dep.${dep//\//.}"
                fi
            done
        fi
        draft=$(sed -n '/^~~~forge-intake$/,/^~~~$/s/^draft: //p' "$order")
        if [[ "$draft" =~ ^([a-zA-Z0-9_]+/)*[a-zA-Z0-9_]+\.kt$ ]]; then
            source_path="app/src/main/java/com/uroboros/$draft"
            # Явный учебный образец из того же коммита, вне исходников APK.
            if [[ ( "$path" == docs/orders/forge-counterexamples.md || "$path" == docs/orders/forge-core.md ) &&
                  "$draft" == util/TextFold.kt ]]; then
                source_path=tools/forge/fixtures/forge-counterexamples.kt
            fi
            if git cat-file -e "$revision:$source_path" 2>/dev/null; then
                git show "$revision:$source_path" > "${order%.md}.kt"
            fi
        fi
    fi
done
printf '%s\n' "$revision" > "$out/revision"
