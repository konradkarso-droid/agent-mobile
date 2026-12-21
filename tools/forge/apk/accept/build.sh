#!/usr/bin/env bash
# Работает из check.sh в новой временной папке с одноразовым ключом.
set -euo pipefail
src="$(realpath "$(dirname "$0")")"
cd "${1:?нужна временная папка проверки}"
android="$ANDROID_HOME/platforms/android-34/android.jar"
key=".local/share/uroboros-apk/expenses"
mkdir classes
javac -encoding UTF-8 -source 8 -target 8 -cp "$android" -d classes "$src/ExpenseCheck.java"
d8 --min-api 29 --lib "$android" --output . classes/org/forge/expenses/test/*.class
aapt2 link -I "$android" --manifest "$src/AndroidManifest.xml" --min-sdk-version 29 \
    --target-sdk-version 34 --version-code 1 --version-name 1.0 -o probe.apk
zip -q probe.apk classes.dex
zipalign -f 4 probe.apk aligned.apk
apksigner sign --ks "$key/owner.p12" --ks-key-alias expenses --ks-pass "file:$key/pass" \
    --out check.apk aligned.apk
apksigner verify check.apk
