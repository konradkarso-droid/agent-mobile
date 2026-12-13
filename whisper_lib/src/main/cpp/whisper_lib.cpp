// JNI bridge for com.uroboros.whisper_lib. Wraps whisper.cpp (pinned
// submodule, v1.9.6) and exposes a flat surface to Kotlin via WhisperLib:
// load model, transcribe PCM, last error. One whisper context per process;
// concurrent calls are serialized by a mutex — whisper_full is not
// thread-safe and the app has one words engine.
//
// PCM contract: mono, 16 kHz, float samples in [-1, 1] — exactly what
// whisper_full expects; resampling is NOT done here (the audio layer
// already works on a 16 kHz grid, see docs/audio.md).

#include <jni.h>
#include <mutex>
#include <string>

#include <unistd.h>

#ifdef __ANDROID__
#include <android/log.h>
#define LOGE(...) __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__)
#else
// Тот же файл собирается настольным стендом для проверки моста (см.
// whisper_lib/README.md) — на хосте нет liblog, диагностика идёт в stderr.
#include <cstdio>
#define LOGE(...) do { std::fprintf(stderr, "[whisper_lib] " __VA_ARGS__); std::fprintf(stderr, "\n"); } while (0)
#endif

#include "whisper.h"

#define TAG "whisper_lib"

namespace {

std::mutex g_mutex;
whisper_context * g_ctx = nullptr;          // guarded by g_mutex
std::string g_last_error;                  // guarded by g_mutex
int g_last_segments = 0;                    // guarded by g_mutex

// Remember a failure for nativeLastError(): the caller shows this string
// in the «Подробно» line as the reason the engine stayed silent.
void fail(const char * what, const char * detail) {
    g_last_error = std::string(what) + (detail && detail[0] ? std::string(": ") + detail : "");
    LOGE("%s", g_last_error.c_str());
}

} // namespace

// Общее тело загрузки: открыть модель whisper GGML по уже проверенному
// пути. Зывается только под g_mutex — из nativeLoad и nativeLoadFromFd.
static jboolean loadLocked(const char * path) {
    if (g_ctx != nullptr) {
        whisper_free(g_ctx);
        g_ctx = nullptr;
    }
    g_last_segments = 0;
    // CPU only: use_gpu=false — на телефоне GPU-бэкенды для whisper не
    // собираются (см. CMakeLists.txt), включать здесь нечего.
    whisper_context_params cparams = whisper_context_default_params();
    cparams.use_gpu = false;
    g_ctx = whisper_init_from_file_with_params(path, cparams);
    if (g_ctx == nullptr) {
        // Точная причина — в логе whisper (logcat / stderr); строка ниже —
        // то, что увидит человек в «Подробно».
        fail("модель слов не открылась — файл битый или не whisper GGML", path);
        return JNI_FALSE;
    }
    g_last_error.clear();
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLoad(JNIEnv * env, jobject, jstring path) {
    std::lock_guard<std::mutex> lock(g_mutex);
    const char * c_path = env->GetStringUTFChars(path, nullptr);
    if (c_path == nullptr) {
        fail("модель слов не открылась", "нет памяти под путь");
        return JNI_FALSE;
    }
    const jboolean ok = loadLocked(c_path);
    env->ReleaseStringUTFChars(path, c_path);
    return ok;
}

// Модель по дескриптору файла — тот же приём, что nativeLoadModelFromFd у
// gguf_lib: SAF отдаёт content:// Uri, пути к файлу нет, но дескриптор
// открывается; /proc/self/fd/N — честный путь к нему. Загрузка
// синхронная: whisper читает модель до возврата, свой dup живёт до неё.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLoadFromFd(JNIEnv *, jobject, jint fd) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (fd < 0) {
        fail("дескриптор модели слов не открыт", nullptr);
        return JNI_FALSE;
    }
    int owned = dup(fd);
    if (owned < 0) {
        fail("дескриптор модели слов не удержан", nullptr);
        return JNI_FALSE;
    }
    // Каналы SAF-провайдеров не ищутся — whisper читает файл fseek'ом;
    // такой вход честно не принимать сразу, а не падать на середине.
    if (lseek(owned, 0, SEEK_CUR) == (off_t) -1) {
        fail("файл модели слов не ищется — SAF отдал канал, а не файл", nullptr);
        close(owned);
        return JNI_FALSE;
    }
    char path[64];
    std::snprintf(path, sizeof(path), "/proc/self/fd/%d", owned);
    const jboolean ok = loadLocked(path);
    // Закрываем свой dup, а не чужой дескриптор: оригинал держит вызвавший.
    close(owned);
    return ok;
}

extern "C" JNIEXPORT void JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_ctx != nullptr) {
        whisper_free(g_ctx);
        g_ctx = nullptr;
    }
    g_last_segments = 0;
    g_last_error.clear();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeTranscribe(
        JNIEnv * env, jobject, jfloatArray samples, jstring language, jint threads) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_last_segments = 0;
    if (g_ctx == nullptr) {
        fail("модель слов не загружена", nullptr);
        return nullptr;
    }
    const jsize n = env->GetArrayLength(samples);
    if (n <= 0) {
        // Пустая запись — не ошибка движка: слов нет, но и падать нечему.
        return env->NewStringUTF("");
    }

    const char * c_lang = env->GetStringUTFChars(language, nullptr);
    if (c_lang == nullptr) {
        fail("язык записи не прочитан", nullptr);
        return nullptr;
    }
    if (whisper_lang_id(c_lang) < 0 && std::string(c_lang) != "auto") {
        env->ReleaseStringUTFChars(language, c_lang);
        fail("неизвестный язык записи", c_lang);
        return nullptr;
    }

    whisper_full_params wparams = whisper_full_default_params(WHISPER_SAMPLING_GREEDY);
    wparams.language = c_lang;
    wparams.n_threads = threads > 0 ? threads : 4;
    // Каждая запись самостоятельна: без контекста прошлых прогонов и без
    // меток времени — голосовые друг друга не продолжают, а строки метки
    // не отдаёт (договор AsrText — только текст и число участков).
    wparams.no_context = true;
    wparams.no_timestamps = true;
    wparams.print_progress = false;
    wparams.print_realtime = false;
    wparams.print_special = false;
    wparams.print_timestamps = false;

    jfloat * pcm = env->GetFloatArrayElements(samples, nullptr);
    if (pcm == nullptr) {
        env->ReleaseStringUTFChars(language, c_lang);
        fail("нет памяти под сэмплы", nullptr);
        return nullptr;
    }
    const int rc = whisper_full(g_ctx, wparams, pcm, n);
    env->ReleaseFloatArrayElements(samples, pcm, JNI_ABORT);
    env->ReleaseStringUTFChars(language, c_lang);
    if (rc != 0) {
        fail("распознавание не удалось", nullptr);
        return nullptr;
    }

    const int n_segments = whisper_full_n_segments(g_ctx);
    g_last_segments = n_segments;
    std::string text;
    for (int i = 0; i < n_segments; i++) {
        text += whisper_full_get_segment_text(g_ctx, i);
    }
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLastSegments(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_last_segments;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLastError(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_last_error.empty()) return nullptr;
    return env->NewStringUTF(g_last_error.c_str());
}
