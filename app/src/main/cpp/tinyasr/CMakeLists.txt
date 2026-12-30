# Статическая библиотека Rust собирается для единственного ABI приложения.
find_package(Python3 REQUIRED COMPONENTS Interpreter)
find_program(RUSTUP rustup REQUIRED)
set(work "${CMAKE_CURRENT_BINARY_DIR}/tiny")
set(lib "${work}/target/aarch64-linux-android/release/libtiny_voice.a")
add_custom_command(OUTPUT "${lib}" "${work}/tinyasr.h"
    COMMAND "${Python3_EXECUTABLE}" "${CMAKE_CURRENT_SOURCE_DIR}/build.py" "${work}"
    DEPENDS build.py sources.sha256 probe.rs
    VERBATIM)
add_custom_target(tinyasr_core DEPENDS "${lib}" "${work}/tinyasr.h")
add_library(uroboros_tinyasr SHARED bridge.c)
add_dependencies(uroboros_tinyasr tinyasr_core)
target_include_directories(uroboros_tinyasr PRIVATE "${work}")
target_compile_options(uroboros_tinyasr PRIVATE -Os -fvisibility=hidden)
target_link_options(uroboros_tinyasr PRIVATE "-Wl,-z,max-page-size=16384" "-Wl,--exclude-libs,ALL")
target_link_libraries(uroboros_tinyasr PRIVATE "${lib}" log dl m)
