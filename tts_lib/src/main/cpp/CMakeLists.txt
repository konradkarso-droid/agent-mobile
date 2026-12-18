cmake_minimum_required(VERSION 3.22.1)
project("tts_lib")

# Рецепт — официальный скрипт k2-fsa/sherpa-onnx build-android-arm64-v8a.sh
# (пин v1.13.8, тот же, что проверен моделью ruslan на стенде): те же флаги.
# Отличие от скрипта одно: WEBSOCKET выключен — сокеты голосу не нужны, и
# их сборка тянула бы лишнюю зависимость (asio).
#
# onnxruntime НЕ качается отсюда: при Android + arm64 + BUILD_SHARED_LIBS
# подмодуль сам скачивает официальный предсобранный пакет своим пином
# SHA256 (cmake/onnxruntime-android-aarch64.cmake) — пин в двух местах
# разошёлся бы молча, одного достаточно. Кэш конфигурации держит распаковку
# в build-каталоге; сборка без сети — положить onnxruntime-android-*.zip в
# тот же каталог (список мест — в onnxruntime.cmake самого подмодуля).

set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)

set(SHERPA_ONNX_ENABLE_TTS ON CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_SPEAKER_DIARIZATION OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_BINARY OFF CACHE BOOL "" FORCE)
set(BUILD_PIPER_PHONMIZE_EXE OFF CACHE BOOL "" FORCE)
set(BUILD_PIPER_PHONMIZE_TESTS OFF CACHE BOOL "" FORCE)
set(BUILD_ESPEAK_NG_EXE OFF CACHE BOOL "" FORCE)
set(BUILD_ESPEAK_NG_TESTS OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS ON CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_PYTHON OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_TESTS OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_CHECK OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_PORTAUDIO OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_JNI ON CACHE BOOL "" FORCE)
set(SHERPA_ONNX_LINK_LIBSTDCPP_STATICALLY OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_C_API OFF CACHE BOOL "" FORCE)
set(SHERPA_ONNX_ENABLE_WEBSOCKET OFF CACHE BOOL "" FORCE)

# Подмодуль (пин v1.13.8 — как whisper.cpp у whisper_lib). Итог сборки —
# libsherpa-onnx-jni.so (ядро sherpa внутри) и libonnxruntime.so рядом.
# Подмена ORT на CPU-only сборку кузницы (релиз ort-cpu-1.28.2): без NNAPI EP
# и ML-опсов, contrib и полный opset сохранены. FetchContent-объявление ДО
# add_subdirectory: первое объявление выигрывает, пин SHA256 не даёт молча
# подменить содержимое. Размер 6777154 байт против 22249560 официального;
# хэш — пересборка релиза после #301 (в паке все session-заголовки).
include(FetchContent)
FetchContent_Declare(onnxruntime
  URL https://github.com/konradkarso-droid/agent-mobile/releases/download/ort-cpu-1.28.2/onnxruntime-android-arm64-cpu-only-1.28.2.zip
  URL_HASH SHA256=b0e60037816a1feefd0e36fa59698314fcfb8200c8810ee2da13140ed71439e5
)

add_subdirectory(sherpa-onnx ${CMAKE_CURRENT_BINARY_DIR}/sherpa)

# Sherpa 1.13.8 на Android API >= 27 безусловно ссылается на NNAPI API.
# CPU-only ORT не экспортирует его: локальный адаптер сообщает об отсутствии
# провайдера, чтобы sherpa штатно продолжил на CPU. Подмодуль не изменяем.
if(ANDROID)
  target_sources(sherpa-onnx-core PRIVATE "${CMAKE_CURRENT_SOURCE_DIR}/ort_cpu_only_nnapi.cc")
endif()
