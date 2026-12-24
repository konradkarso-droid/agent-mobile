#!/usr/bin/env bash
# Обычные JVM-тесты проходят до R8. Проверяем метод, который нативный
# синтез ищет у объекта обратного вызова, в уже собранном APK.
set -euo pipefail
apk=${1:?Укажите путь к release APK}
dexdump=${DEXDUMP:-}
if [[ -z "$dexdump" ]]; then
    dexdump=$(find "${ANDROID_HOME:?}/build-tools" -type f -name dexdump | sort -V | tail -n 1)
fi
if [[ ! -x "$dexdump" ]]; then
    echo "Не найден dexdump из Android build-tools" >&2
    exit 1
fi

if ! "$dexdump" "$apk" | awk '
    /: \(in L/ { own = index($0, "(in Lcom/uroboros/audio/android/RuslanCallback;)"); invoke = 0 }
    own && $1 == "name" { invoke = ($3 == "\047invoke\047") }
    own && invoke && $1 == "type" && $3 == "\047([F)Ljava/lang/Integer;\047" { found = 1 }
    END { exit !found }
'; then
    echo 'В APK не найден метод RuslanCallback.invoke([F)Ljava/lang/Integer;' >&2
    exit 1
fi
echo 'Вход JNI для «Руслана» сохранился после R8'
