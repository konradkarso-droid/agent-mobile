#!/usr/bin/env bash
# ============================================================================
# Скачать Concentus для настольного стенда: единственный чистый JVM-декодер
# и энкодер Opus (порт libopus на Java). Как у GGUF: бинарник НЕ в репо —
# приносит этот скрипт в tools/audio/vendor/ (строка в .gitignore).
#
# Источник: Maven Central, io.github.jaredmdobson:concentus:1.0.2
# (порт github.com/lostromb/concentus, лицензия — как у Opus, BSD-3).
# При лимите Central (HTTP 429) пробуется зеркало Aliyun, затем jitpack.
# Проверка: java -cp tools/audio/vendor/concentus-1.0.2.jar … RoundTrip.
# ============================================================================
set -euo pipefail

HERE="$(cd "$(dirname "${BASH_SOURCE[0]}")" && pwd)"   # .../tools/audio
VENDOR="$HERE/vendor"
mkdir -p "$VENDOR"
JAR="$VENDOR/concentus-1.0.2.jar"
VER="1.0.2"

if [ -f "$JAR" ] && python3 -c "import zipfile,sys; zipfile.ZipFile('$JAR')" 2>/dev/null; then
    echo "Concentus уже на месте: $JAR"
    exit 0
fi

PATHS=(
    "https://repo1.maven.org/maven2/io/github/jaredmdobson/concentus/$VER/concentus-$VER.jar"
    "https://maven.aliyun.com/repository/public/io/github/jaredmdobson/concentus/$VER/concentus-$VER.jar"
)

ok=0
for url in "${PATHS[@]}"; do
    echo "качаю: $url"
    if curl -sS --fail --retry 2 -o "$JAR.tmp" "$url" 2>/dev/null; then
        if python3 -c "import zipfile; zipfile.ZipFile('$JAR.tmp')" 2>/dev/null; then
            mv "$JAR.tmp" "$JAR"
            ok=1
            break
        fi
    fi
    rm -f "$JAR.tmp"
    echo "не вышло, пробую следующее зеркало…"
done

if [ "$ok" != 1 ]; then
    echo "ОТКАЗ: Concentus не скачан ни с одного зеркала." >&2
    echo "Декод Ogg на стенде будет честно отказывать (OggOpus.HOW)." >&2
    exit 1
fi

echo "готово: $JAR"
echo "классов в jar: $(python3 -c "import zipfile; print(len([n for n in zipfile.ZipFile('$JAR').namelist() if n.endswith('.class')]))")"
echo "проверка круга: java -cp \"$JAR:…классы стенда\" com.uroboros.audio.jvm.RoundTrip"
