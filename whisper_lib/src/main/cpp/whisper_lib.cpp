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
#include <cstdio>
#include <cstdint>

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
int g_last_dropped = 0;                     // guarded by g_mutex
// Сколько речи оставил VAD последнего успешного распознавания, мс.
// -1 — VAD был выключен; 0 — включён, но речи не нашёл. guarded by g_mutex.
jlong g_last_vad_ms = -1;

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
    g_last_dropped = 0;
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
    g_last_dropped = 0;
    g_last_vad_ms = -1;
    g_last_error.clear();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeTranscribe(
        JNIEnv * env, jobject, jfloatArray samples, jstring language, jint threads,
        jstring vadModelPath, jstring vadParams) {
    std::lock_guard<std::mutex> lock(g_mutex);
    g_last_segments = 0;
    g_last_dropped = 0;
    g_last_vad_ms = -1;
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

    // Путь модели VAD (Silero, уже собран в этом пине v1.9.6 — раньше был
    // просто не выставлен, разбор тракта PR #254, замечание B). null или
    // пустая строка — VAD выключен. Путь обязан быть настоящим файлом,
    // НЕ /proc/self/fd: контекст VAD whisper открывает при ПЕРВОМ
    // распознавании (кэш в состоянии), когда SAF-дескриптор модели слов
    // уже закрыт — копию в filesDir делает вызвавший (WhisperOnPhone).
    const char * c_vad = nullptr;
    if (vadModelPath != nullptr) {
        c_vad = env->GetStringUTFChars(vadModelPath, nullptr);
        if (c_vad == nullptr) {
            env->ReleaseStringUTFChars(language, c_lang);
            fail("путь модели VAD не прочитан", nullptr);
            return nullptr;
        }
    }
    const bool vad_on = c_vad != nullptr && c_vad[0] != '\0';

    // Пороги VAD — строкой «порог;мин-речь-мс;мин-тишь-мс;макс-речь-с;запас-мс»
    // (пятый параметр, телефон читает «пороги-vad.txt» из папки моделей —
    // свип порогов
    // без пересборки, живой замер и решение владельца — ZAMER_SLOV).
    // null/пусто/битая строка — объявленные дефолты ниже: файл настройки, не
    // договор; битая строка молча не роняет распознавание.
    float vad_threshold = 0.5f, vad_min_speech_ms = 250, vad_min_sil_ms = 300,
          vad_max_speech_s = 28.0f, vad_pad_ms = 200;
    const char * c_vadp = nullptr;
    if (vadParams != nullptr) {
        c_vadp = env->GetStringUTFChars(vadParams, nullptr);
        if (c_vadp == nullptr) {
            if (c_vad != nullptr) env->ReleaseStringUTFChars(vadModelPath, c_vad);
            env->ReleaseStringUTFChars(language, c_lang);
            fail("пороги VAD не прочитаны", nullptr);
            return nullptr;
        }
        if (c_vadp[0] != '\0') {
            float a, b, c, d, e;
            if (std::sscanf(c_vadp, "%f;%f;%f;%f;%f", &a, &b, &c, &d, &e) == 5 &&
                a > 0.0f && a <= 1.0f && b > 0.0f && c > 0.0f && d > 1.0f && d <= 30.0f && e >= 0.0f) {
                vad_threshold = a; vad_min_speech_ms = b; vad_min_sil_ms = c;
                vad_max_speech_s = d; vad_pad_ms = e;
            }
        }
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

    // --- один кандидат, без температурного додумывания (PR #254, C).
    // Дефолт temperature_inc > 0 включает fallback: неуверенный участок
    // перегоняется с поднятой температурой и модель начинает СОЧИНЯТЬ —
    // для агента честное «не разобрал» лучше выдуманной фразы.
    wparams.greedy.best_of  = 1;
    wparams.temperature_inc = 0.0f;
    // --- не-речевые токены ([музыка], титры, аплодисменты) не спрашиваем.
    wparams.suppress_nst   = true;
    wparams.suppress_blank = true;

    // --- VAD: тишина и музыка отрезаются ДО декодирования — меньше
    // галлюцинаций и лишних 30-секундных окон. Пороги ОБЪЯВЛЕНЫ, не
    // замерены: живой замер и решение владельца —
    // docs/checklist/VAD_SLOV_2026-12-15.md.
    if (vad_on) {
        wparams.vad            = true;
        wparams.vad_model_path = c_vad;
        wparams.vad_params     = whisper_vad_default_params();
        wparams.vad_params.threshold               = vad_threshold;   // черта речи
        wparams.vad_params.min_speech_duration_ms  = (int) vad_min_speech_ms;  // короче — не речь
        wparams.vad_params.min_silence_duration_ms = (int) vad_min_sil_ms;    // вдох не рвёт фразу
        wparams.vad_params.max_speech_duration_s   = vad_max_speech_s;        // окно whisper 30 с
        wparams.vad_params.speech_pad_ms           = (int) vad_pad_ms;        // запас согласным
        wparams.vad_params.samples_overlap         = 0.10f;
        g_last_vad_ms = -2;  // считаем ниже; -2 — «включён, ещё не считан»
    } else {
        g_last_vad_ms = -1;  // VAD выключен — сумма не определена
    }

    jfloat * pcm = env->GetFloatArrayElements(samples, nullptr);
    if (pcm == nullptr) {
        if (c_vadp != nullptr) env->ReleaseStringUTFChars(vadParams, c_vadp);
        if (c_vad != nullptr) env->ReleaseStringUTFChars(vadModelPath, c_vad);
        env->ReleaseStringUTFChars(language, c_lang);
        fail("нет памяти под сэмплы", nullptr);
        return nullptr;
    }
    const int rc = whisper_full(g_ctx, wparams, pcm, n);
    env->ReleaseFloatArrayElements(samples, pcm, JNI_ABORT);
    if (rc != 0) {
        if (c_vadp != nullptr) env->ReleaseStringUTFChars(vadParams, c_vadp);
        if (c_vad != nullptr) env->ReleaseStringUTFChars(vadModelPath, c_vad);
        env->ReleaseStringUTFChars(language, c_lang);
        // При включённом VAD ненулевой код whisper_full — отказ его блока
        // (пин: return -1 после неудачи whisper_vad — модель VAD не открылась
        // или не посчиталась); без VAD — общий отказ декодирования.
        fail(vad_on ? "VAD-модель не открылась — файл битый или не Silero"
                    : "распознавание не удалось", nullptr);
        return nullptr;
    }

    // Текст собирается из участков, где модель сама НЕ сказала «это не
    // речь»: no_speech_prob > 0.6 — снят (PR #254, C). Снятые не
    // теряются молча: их число — отдельная ручка для строки причины.
    const int n_segments = whisper_full_n_segments(g_ctx);
    std::string text;
    int kept = 0, dropped = 0;
    for (int i = 0; i < n_segments; i++) {
        if (whisper_full_get_segment_no_speech_prob(g_ctx, i) > 0.6f) { dropped++; continue; }
        text += whisper_full_get_segment_text(g_ctx, i);
        kept++;
    }
    g_last_segments = kept;
    g_last_dropped  = dropped;
    // Сколько речи VAD оставил (мс): сумма участков на ИСХОДНОЙ шкале записи —
    // владельцу видно, что отрезано, при свипе порогов (ZAMER_SLOV). t0/t1
    // сегментов — сантисекунды, как у участков whisper.
    if (g_last_vad_ms == -2) {
        const int n_vad = whisper_full_n_vad_segments(g_ctx);
        jlong kept_ms = 0;
        for (int i = 0; i < n_vad; i++) {
            const int64_t a = whisper_full_get_vad_segment_t0(g_ctx, i);
            const int64_t b = whisper_full_get_vad_segment_t1(g_ctx, i);
            if (b > a) kept_ms += (jlong) ((b - a) * 10);
        }
        g_last_vad_ms = kept_ms;
    }
    if (c_vadp != nullptr) env->ReleaseStringUTFChars(vadParams, c_vadp);
    if (c_vad != nullptr) env->ReleaseStringUTFChars(vadModelPath, c_vad);
    env->ReleaseStringUTFChars(language, c_lang);
    return env->NewStringUTF(text.c_str());
}

extern "C" JNIEXPORT jint JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLastSegments(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_last_segments;
}

// Снятые по «не речь» участки последнего успешного распознавания — для
// строки причины молчания («речь не найдена (снято участков: N)»).
extern "C" JNIEXPORT jint JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLastDropped(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_last_dropped;
}

// Сколько речи (мс) VAD оставил в последнем успешном распознавании —
// строке слов видна цена порогов при свипе (ZAMER_SLOV). -1 — VAD выключен.
extern "C" JNIEXPORT jlong JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLastVadMs(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    return g_last_vad_ms;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_uroboros_whisper_1lib_WhisperLib_nativeLastError(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_mutex);
    if (g_last_error.empty()) return nullptr;
    return env->NewStringUTF(g_last_error.c_str());
}
