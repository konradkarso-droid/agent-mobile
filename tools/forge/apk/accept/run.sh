#!/usr/bin/env bash
# Только одноразовый эмулятор F32. Не выбираем «первое» устройство из adb devices.
set -euo pipefail
dir="$1"
package=org.forge.expenses.local
testPackage=org.forge.expenses.test
blocked() { echo "F32 BLOCKED · $*" >&2; exit 2; }
device() { timeout 70 adb -s emulator-5554 "$@"; }

[[ "${GITHUB_ACTIONS:-}" == true && "${F32_RUNNER:-}" == github-hosted ]] || blocked 'нужен одноразовый стенд GitHub'
[[ "$(device emu avd name | tr -d '\r' | sed -n '1p')" == forge_f32 ]] || blocked 'чужой эмулятор'
[[ "$(device shell getprop ro.boot.qemu)" == 1 || "$(device shell getprop ro.kernel.qemu)" == 1 ]] || blocked 'нет признака эмулятора'
[[ "$(device shell getprop sys.boot_completed)" == 1 ]] || blocked 'загрузка не завершена'
installed=$(device shell pm list packages) || blocked 'диспетчер пакетов недоступен'
[[ "$installed" == *package:android* && "$installed" != *"package:$package"* && "$installed" != *"package:$testPackage"* ]] || blocked 'нужен чистый образ'

device shell cmd connectivity airplane-mode enable
device shell svc wifi disable
device shell svc data disable
[[ "$(device shell settings get global airplane_mode_on)" == 1 ]] || blocked 'режим полёта не подтверждён'
echo 'F32 READY · forge_f32'
# Обе версии собраны в этом прогоне без разрешения INTERNET.
install_apk() {
    local file="$1"
    shift
    device install --no-streaming "$@" "$dir/$file.apk" | grep -Fx 'Success'
    echo "F32 INSTALL PASS $file"
}
phase() {
    local stage="$1" report="$dir/$1.report"
    device shell am force-stop "$package"
    device shell am instrument -w -r -e phase "$stage" \
        "$testPackage/$testPackage.ExpenseCheck" | tr -d '\r' | tee "$report"
    grep -Fxq "INSTRUMENTATION_STATUS: F32=$stage экран открыт" "$report" || {
        echo "F32 LAUNCH FAIL $stage"; exit 1;
    }
    echo "F32 LAUNCH PASS $stage"
    grep -Fxq "INSTRUMENTATION_RESULT: F32=$stage PASS" "$report" &&
        grep -Fxq 'INSTRUMENTATION_CODE: -1' "$report" || {
        echo "F32 BEHAVIOR FAIL $stage"; exit 1;
    }
    echo "F32 BEHAVIOR PASS $stage"
}
install_apk diagram
install_apk check
phase create
phase restart
install_apk simple -r
phase update
phase afterUndo
echo 'F32 ACCEPT PASS'
