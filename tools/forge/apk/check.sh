#!/usr/bin/env bash
# Локальная проверка вне телефона. Не используем настоящее хранилище владельца.
set -euo pipefail
cd "$(dirname "$0")/../../.."
: "${ANDROID_HOME:?Укажите Android SDK с платформой и Build Tools 34.0.0}"
export ANDROID_HOME="$(realpath "$ANDROID_HOME")"
export PATH="$ANDROID_HOME/build-tools/34.0.0:$PATH"
tmp=$(mktemp -d)
trap 'rm -rf -- "$tmp"' EXIT
host_home="$HOME"
export HOME="$tmp"
src=app/src/main/java/com/uroboros
kotlinc "$src"/util/TextFold.kt "$src"/will/forge/{ChecklistGraph,ApplicationModules,ApplicationPlan,ExpenseProject,ExpenseApk}.kt \
    tools/forge/apk/Probe.kt -include-runtime -d "$tmp/probe.jar"
bash tools/forge/apk/prepare.sh
cp "$tmp/.local/share/uroboros-apk/expenses/cert" "$tmp/first"
bash tools/forge/apk/prepare.sh
cmp "$tmp/first" "$tmp/.local/share/uroboros-apk/expenses/cert"
# Проверку выполняет настоящий apksigner. Сборщику оставляем только PEM,
# чтобы возврат к разбору заголовка Signer #1 был виден и в CI с SDK 34.
mkdir "$tmp/probe-bin"
cat >"$tmp/probe-bin/apksigner" <<'SH'
#!/usr/bin/env bash
set -euo pipefail
if [[ "$1" == verify ]]; then
    "$real_signer" "$@" | sed -n '/^-----BEGIN CERTIFICATE-----$/,/^-----END CERTIFICATE-----$/p'
else
    exec "$real_signer" "$@"
fi
SH
chmod +x "$tmp/probe-bin/apksigner"
real_signer="$(command -v apksigner)" PATH="$tmp/probe-bin:$PATH" java -jar "$tmp/probe.jar"
for name in diagram simple; do
    apksigner verify --verbose "$tmp/$name.apk"
    aapt2 dump xmltree "$tmp/$name.apk" --file AndroidManifest.xml | grep -F '="Расходы · Кузница"'
    unzip -p "$tmp/$name.apk" classes.dex >"$tmp/$name.dex"
    test -s "$tmp/$name.dex"
done
if cmp -s "$tmp/diagram.dex" "$tmp/simple.dex"; then echo 'Одинаковый код двух вариантов' >&2; exit 1; fi
echo 'F31 BUILD PASS'
if [[ "${1:-}" == --accept ]]; then
    bash tools/forge/apk/accept/build.sh "$tmp"
    # adb читает ключ консоли эмулятора из домашней папки запустившего его процесса.
    HOME="$host_home" bash tools/forge/apk/accept/run.sh "$tmp"
fi
