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
git ls-tree -r --name-only "$revision" -- docs/orders/ | while IFS= read -r path; do
    [[ "$path" =~ ^docs/orders/[a-z0-9][a-z0-9-]{2,63}\.md$ ]] || continue
    if git grep -q '^~~~forge-intake$' "$revision" -- "$path"; then
        git show "$revision:$path" > "$out/${path##*/}"
    fi
done
printf '%s\n' "$revision" > "$out/revision"
