#!/usr/bin/env bash
# Выполняется самим владельцем. Сборка не создаёт и не заменяет ключ.
set -euo pipefail
umask 077
export LC_ALL=C
root="$HOME/.local/share/uroboros-apk"
mkdir -p "$root"
cd "$root"
for tool in java keytool kotlinc aapt2 zipalign apksigner zip unzip timeout sha256sum base64; do
    command -v "$tool" >/dev/null || { echo "Не найден $tool" >&2; exit 1; }
done
d8="${PREFIX:-}/share/java/d8.jar"
[[ -r "$d8" ]] || d8="${ANDROID_HOME:-}/build-tools/34.0.0/lib/d8.jar"
[[ -r "$d8" ]] || { echo 'Не найден d8.jar' >&2; exit 1; }

# Платформу можно принести из уже подготовленного SDK. Загрузка только по
# явному выбору при подготовке. Во время сборки используется локальная копия.
tmp=$(mktemp -d "$root/.prep.XXXXXXXX")
trap 'rm -rf -- "$tmp"' EXIT
if [[ "${1:-}" == --fetch-platform ]]; then
    jar_sha=6cea1df3efb77103ac3e2beb9bf4718964b0e0869ab16d39d29d5cbae1c147ad
    if [[ -f android.jar ]] && echo "$jar_sha  android.jar" | sha256sum -c --status -; then
        echo 'Платформа Android 34 уже подготовлена. Загрузка не нужна.'
    else
        echo 'Скачиваю платформу Android 34 (около 61 МиБ). На загрузку отведено до четырёх минут.'
        curl -fL --progress-bar --proto '=https' --proto-redir '=https' --max-time 240 \
            https://dl.google.com/android/repository/platform-34-ext7_r03.zip -o "$tmp/sdk.zip"
        echo 'Проверяю архив и извлекаю android.jar…'
        echo "16fdb74c55e59ae3ef52def135aec713508467bd56d7dabcd8c9be31fa8b20f3  $tmp/sdk.zip" | sha256sum -c -
        unzip -p "$tmp/sdk.zip" android-34/android.jar >"$tmp/android.jar"
        echo "$jar_sha  $tmp/android.jar" | sha256sum -c -
    fi
else
    platform="${1:-${ANDROID_HOME:-}/platforms/android-34/android.jar}"
    test -r "$platform" || { echo 'Укажите абсолютный путь к android.jar из SDK 34' >&2; exit 1; }
    cp "$platform" "$tmp/android.jar"
fi
if [[ -f "$tmp/android.jar" ]]; then
    unzip -tq "$tmp/android.jar" >/dev/null
    mv "$tmp/android.jar" android.jar
fi
if [[ ! -e expenses ]]; then
    echo 'Создаю ключ для «Расходов»…'
    mkdir "$tmp/expenses"
    (
        cd "$tmp/expenses"
        head -c 36 /dev/urandom | base64 >pass
        keytool -genkeypair -alias expenses -dname 'CN=Local Expenses' -keyalg RSA -keysize 3072 \
            -validity 10000 -storetype PKCS12 -keystore owner.p12 -storepass:file pass
        keytool -exportcert -alias expenses -keystore owner.p12 -storepass:file pass | sha256sum | cut -d' ' -f1 >cert
    )
    mv -T "$tmp/expenses" expenses
fi
echo 'Проверяю сертификат владельца…'
cd expenses
actual=$(keytool -exportcert -alias expenses -keystore owner.p12 -storepass:file pass | sha256sum | cut -d' ' -f1)
[[ "$actual" == "$(cat cert)" ]] || { echo 'Сертификат изменился. Ключ не заменён.' >&2; exit 1; }
echo "Подготовлено. Сертификат SHA-256 $actual"
