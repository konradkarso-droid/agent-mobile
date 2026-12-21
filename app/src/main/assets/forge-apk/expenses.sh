#!/usr/bin/env bash
# Вход — только архив из ExpenseProject. Не распаковываем произвольные пути,
# не исполняем Gradle, проверки или код приложения в окружении владельца.
set -euo pipefail
umask 077
export LC_ALL=C
exec 3>&1
exec >/dev/null 2>&1
fail() { printf 'FORGE_ERR %s\n' "$1" >&3; exit 1; }
for tool in java kotlinc aapt2 zipalign apksigner unzip zip base64 timeout sha256sum; do
    command -v "$tool" >/dev/null || fail "$tool"
done
d8="${PREFIX:-}/share/java/d8.jar"
[[ -r "$d8" ]] || d8="${ANDROID_HOME:-}/build-tools/34.0.0/lib/d8.jar"
[[ -r "$d8" ]] || fail d8
stdlib="$(dirname "$(readlink -f "$(command -v kotlinc)")")/../lib/kotlin-stdlib.jar"
[[ -r "$stdlib" ]] || stdlib="${PREFIX:-}/opt/kotlin/lib/kotlin-stdlib.jar"
[[ -r "$stdlib" ]] || fail stdlib
root="$HOME/.local/share/uroboros-apk"
android="$root/android.jar"
key="$root/expenses"
[[ -r "$android" ]] || fail platform
[[ -r "$key/owner.p12" && -r "$key/pass" ]] || fail key
cert=$(cat "$key/cert") || fail stored
[[ "$cert" =~ ^[0-9a-f]{64}$ ]] || fail stored
[[ "$3" == first || "$3" == "$cert" ]] || fail signer
work=$(mktemp -d "$root/.job.XXXXXXXX") || fail space
trap 'rm -rf -- "$work"' EXIT
trap 'exit 1' HUP TERM INT
cd "$work"
printf '%s' "$1" | base64 -d >source.zip || fail source
digest() { sha256sum "$1" | cut -d' ' -f1; }
[[ "$(digest source.zip)" == "$2" ]] || fail source
extract() { unzip -p source.zip "Expenses/app/src/main/$1" >"$2" && test -s "$2" || fail source; }
extract AndroidManifest.xml raw.xml
sed 's/<manifest /<manifest package="org.forge.expenses.local" /' raw.xml >AndroidManifest.xml
for name in Amount Ledger Storage MainActivity Chart; do
    if [[ "$name" == Chart && "$4" == simple ]]; then continue; fi
    extract "java/org/forge/expenses/$name.kt" "$name.kt"
done
timeout -k 3 12 aapt2 link -I "$android" --manifest AndroidManifest.xml --min-sdk-version 29 \
    --target-sdk-version 34 --version-code 1 --version-name 1.0 -o base.apk || fail resources
export JDK_JAVA_OPTIONS='-Dorg.fusesource.jansi.internal.CLibrary.disable=true -XX:ActiveProcessorCount=2'
timeout -k 3 75 kotlinc -nowarn -cp "$android" ./*.kt -d app.jar || fail compile
cat >keep.pro <<'RULES'
-keep class org.forge.expenses.MainActivity { public <init>(); }
-dontwarn org.jetbrains.annotations.**
RULES
timeout -k 3 80 java -Xmx640m -cp "$d8" com.android.tools.r8.R8 --release \
    --min-api 29 --lib "$android" --pg-conf keep.pro --output . app.jar "$stdlib" || fail dex
zip -q base.apk classes.dex || fail dex
zipalign -f 4 base.apk aligned.apk || fail align
timeout -k 3 15 apksigner sign --ks "$key/owner.p12" --ks-key-alias expenses \
    --ks-pass "file:$key/pass" --out expenses.apk aligned.apk || fail sign
# У apksigner 34 и 37 разные подписи строк отчёта. Берём сам сертификат
# из проверенного APK и считаем отпечаток тех же байтов, что и при подготовке.
proof=$(timeout -k 3 15 apksigner verify --print-certs-pem expenses.apk) || fail verify
state=before
body=
while IFS= read -r line; do
    case "${line%$'\r'}" in
        '-----BEGIN CERTIFICATE-----')
            [[ "$state" == before ]] || fail certificate
            state=inside ;;
        '-----END CERTIFICATE-----')
            [[ "$state" == inside && -n "$body" ]] || fail certificate
            state=after ;;
        *)
            if [[ "$state" == inside ]]; then body+="${line%$'\r'}"; fi ;;
    esac
done <<<"$proof"
[[ "$state" == after ]] || fail certificate
actual=$(printf '%s' "$body" | base64 -d | sha256sum | cut -d' ' -f1) || fail certificate
[[ "$actual" == "$cert" ]] || fail signature
meta=$(aapt2 dump badging expenses.apk) || fail package
[[ "$meta" == "package: name='org.forge.expenses.local' "* ]] || fail package
[[ "$meta" == *"launchable-activity: name='org.forge.expenses.MainActivity'"* && "$meta" != *"uses-permission:"* ]] || fail package
# Оставляем запас до предела ответа Termux. Частичный пакет не выдаём.
(( $(wc -c <expenses.apk) <= 65536 )) || fail size
printf 'FORGE_APK1 %s %s %s ' "$2" "$cert" "$(digest expenses.apk)" >&3
base64 -w 0 expenses.apk >&3
