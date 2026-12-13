cmake_minimum_required(VERSION 3.22.1)
project("whisper_lib")

# Release-оптимизации и те же оговорки, что у gguf_lib: ускорять слияния
# операций можно, ассоциативную математику (−ffast-math) нельзя — она
# ломает точность сжатого вывода.
set(CMAKE_BUILD_TYPE Release CACHE STRING "" FORCE)
add_compile_options(
    -ffp-contract=fast
    -fno-math-errno
    -fno-signed-zeros
    -fno-trapping-math
    -fvisibility=hidden
    -fomit-frame-pointer
    -ffunction-sections
    -fdata-sections
)

# Путь к whisper.cpp (подмодуль, пин v1.9.6 — см. whisper_lib/README.md).
set(WHISPER_DIR "${CMAKE_CURRENT_SOURCE_DIR}/whisper.cpp")

# Сборка whisper.cpp без примеров, тестов и сервера; CPU-бэкенд, без
# OpenMP (в NDK нет рантайма), без динамической загрузки бэкендов — всё
# линкуется в один libwhisper_lib.so, как у gguf_lib. GGML_NATIVE=OFF:
# кросс-сборка не должна смотреть на процессор сборочной машины.
set(WHISPER_BUILD_EXAMPLES OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_TESTS    OFF CACHE BOOL "" FORCE)
set(WHISPER_BUILD_SERVER   OFF CACHE BOOL "" FORCE)
set(GGML_CPU      ON  CACHE BOOL "" FORCE)
set(GGML_OPENMP   OFF CACHE BOOL "" FORCE)
set(GGML_BACKEND_DL OFF CACHE BOOL "" FORCE)
set(GGML_NATIVE   OFF CACHE BOOL "" FORCE)
set(GGML_LTO      OFF CACHE BOOL "" FORCE)
set(BUILD_SHARED_LIBS OFF CACHE BOOL "" FORCE)
add_subdirectory(${WHISPER_DIR} ${CMAKE_CURRENT_BINARY_DIR}/whisper)

add_library(${CMAKE_PROJECT_NAME} SHARED
    whisper_lib.cpp)

target_include_directories(${CMAKE_PROJECT_NAME} PRIVATE
    ${WHISPER_DIR}/include)

target_compile_options(${CMAKE_PROJECT_NAME} PRIVATE -O3 -DNDEBUG)

target_link_libraries(${CMAKE_PROJECT_NAME}
    whisper
    android
    log)
