# agent-audio-lib — аудио-слой «услышать и оценить»

Лёгкий аудио-слой для agent-mobile: ноль новых зависимостей, только код.
План и где сверено — в `docs/audio.md`.

## Куда ложатся файлы (корень архива = корень репозитория)

| Путь в архиве | Куда в репозитории |
|---|---|
| `app/src/main/java/com/uroboros/audio/*.kt` | код слоя, Android-сборка видит его как обычный Kotlin-источник |
| `app/src/test/java/com/uroboros/audio/*Test.kt` | юнит-тесты (JUnit 4), идут в существующий CI |
| `desktop/com/uroboros/audio/jvm/*.kt` | **НЕ в Android-сборку**: настольный слой (javax.sound, стенд `AudioBench`, декод `OggOpus`, круг `RoundTrip`) |
| `tools/audio/gen_bench_wavs.py` | синтетика для прогона стенда (python3, stdlib) |
| `tools/audio/get_concentus.sh` | скачать Concentus (чистый JVM-Opus) для стенда — jar НЕ в репо (`tools/audio/vendor/`, в .gitignore) |
| `docs/audio.md` | документ слоя |

## Проверка

- Тесты: `./gradlew :app:testDebugUnitTest` — 66 тестов, новых зависимостей
  в `build.gradle.kts` добавлять не нужно.
- Стенд на десктопе (любой JVM): собрать `desktop` + `audio` в jar и
  `java -cp … com.uroboros.audio.jvm.AudioBench файл.{wav,ogg,opus} [--играть]`.
- Синтетика для прогона стенда: `python3 tools/audio/gen_bench_wavs.py`
  → три WAV (голосовое, трек, тишина) в `/tmp`; каталог можно передать
  аргументом.
- Декод Ogg на стенде: `bash tools/audio/get_concentus.sh` качает
  Concentus 1.0.2 (Maven Central; при лимите — зеркало) в
  `tools/audio/vendor/`, в репо jar не лежит. Круг транспорта:
  `java -cp … com.uroboros.audio.jvm.RoundTrip` — PCM → Opus → Ogg → PCM,
  длины байт-в-байт, корреляция огибающей печатается числом.
- Локальная проверка без Gradle — компилятором проекта: kotlinc 1.9.22 (K1)
  + JUnitCore; более новый K2 молча принимает то, что K1 не собирает
  (составное присваивание по индексу с Int-правой частью — переписано
  явно), поэтому сверяться надо версией из `build.gradle.kts`.

## Чего в архиве нет и куда это заведено

Модели (Silero VAD ~2 МБ, whisper base Q5_1 ~57 МБ) и jar Concentus —
бинарники, в репо не кладутся: модели скачивает приложение, Concentus —
скрипт стенда. Контракты движков — `audio/Engines.kt`, декод на Android —
MediaCodec (платформенный слой, план подключений — `docs/audio.md`,
раздел «Порядок работ»).
