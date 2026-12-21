// JNI bridge for com.dark.gguf_lib. Wraps llama.cpp + the tool-neuron engine
// helpers (thread-engine, rag-engine, mtmd) and exposes a flat C-callable
// surface to Kotlin via GGUFNativeLib.

#include <jni.h>
#include <string>
#include <vector>
#include <algorithm>
#include <atomic>
#include <mutex>
#include <cstdarg>
#include <cstring>
#include <cstdio>
#include <cmath>
#include <chrono>
#include <random>
#include <new>

#include <unistd.h>
#include <errno.h>
#include <sched.h>
#include <time.h>
#include <android/log.h>

#include "llama.h"
#include "common.h"
#include "sampling.h"
#include "chat.h"
#include "ggml-backend.h"
#include "ggml-cpu.h"
#ifdef GGML_USE_VULKAN
#include "ggml-vulkan.h"
#endif

#include "thread-engine.h"
#include "power-engine.h"
#include "rag-engine.h"
#include "vt_cache.h"
#include "vlm_kv_cache.h"
#include "rag_ingest/rag_ingest.h"
#include "text_digest/text_digest.h"
#include "record_splice/record_splice.h"
#include "state_read/state_read.h"
#include "error_tracker.h"
#include <sys/auxv.h>
#if defined(__aarch64__)
#include <asm/hwcap.h>
#endif
#ifndef HWCAP2_I8MM
#define HWCAP2_I8MM (1 << 13)
#endif
#ifndef HWCAP_ASIMDDP
#define HWCAP_ASIMDDP (1 << 20)
#endif
#include "mtmd.h"
#include "mtmd-helper.h"

#include <nlohmann/json.hpp>

#define TAG "gguf_lib"

// In-memory debug log buffer, mirrors every LOGI/LOGW/LOGE call so the UI
// can display it without adb/logcat access.
static std::mutex g_debug_log_mutex;
static std::string g_debug_log;
static const size_t MAX_DEBUG_LOG_SIZE = 64 * 1024;

static void capture_log(const char* level, const char* fmt, ...) {
    char buf[1024];
    va_list args;
    va_start(args, fmt);
    vsnprintf(buf, sizeof(buf), fmt, args);
    va_end(args);
    std::lock_guard<std::mutex> lock(g_debug_log_mutex);
    g_debug_log += level;
    g_debug_log += ": ";
    g_debug_log += buf;
    g_debug_log += "\n";
    if (g_debug_log.size() > MAX_DEBUG_LOG_SIZE) {
        g_debug_log.erase(0, g_debug_log.size() - MAX_DEBUG_LOG_SIZE / 2);
    }
}
#define LOGI(...) do { __android_log_print(ANDROID_LOG_INFO,  TAG, __VA_ARGS__); capture_log("I", __VA_ARGS__); } while (0)
#define LOGW(...) do { __android_log_print(ANDROID_LOG_WARN,  TAG, __VA_ARGS__); capture_log("W", __VA_ARGS__); } while (0)
#define LOGE(...) do { __android_log_print(ANDROID_LOG_ERROR, TAG, __VA_ARGS__); capture_log("E", __VA_ARGS__); } while (0)

using json = nlohmann::ordered_json;

static void llama_android_log_callback(enum ggml_log_level level, const char * text, void * /*user_data*/) {
    if (text == nullptr || text[0] == '\0') return;
    size_t len = strlen(text);
    char buf[2048];
    if (len >= sizeof(buf)) len = sizeof(buf) - 1;
    memcpy(buf, text, len);
    while (len > 0 && (buf[len-1] == '\n' || buf[len-1] == '\r')) len--;
    buf[len] = '\0';
    if (len == 0) return;

    switch (level) {
        case GGML_LOG_LEVEL_ERROR: LOGE("%s", buf); break;
        case GGML_LOG_LEVEL_WARN:  LOGW("%s", buf); break;
        case GGML_LOG_LEVEL_DEBUG:
        case GGML_LOG_LEVEL_CONT:  break;
        default:                   LOGI("%s", buf); break;
    }
}

static std::once_flag g_backend_init_flag;

static void ensure_backend_init() {
    std::call_once(g_backend_init_flag, [] {
        llama_log_set(llama_android_log_callback, nullptr);
        llama_backend_init();

        // ggml's static-link build only auto-registers CPU. With GGML_BACKEND_DL=OFF
        // (our config — single .so, no separate libggml-vulkan.so to dlopen), the
        // Vulkan backend stays silent unless we call its reg() manually here.
#ifdef GGML_USE_VULKAN
        if (auto * reg = ggml_backend_vk_reg()) {
            ggml_backend_register(reg);
            LOGI("Vulkan backend registered (devices=%zu)",
                 ggml_backend_reg_dev_count(reg));
        } else {
            LOGW("Vulkan backend reg returned null (libvulkan missing or device unsupported)");
        }
#endif
        LOGI("ggml backends registered: %zu, devices: %zu",
             ggml_backend_reg_count(), ggml_backend_dev_count());

        // Enumerate registered backends and devices. With GGML_CPU_ALL_VARIANTS,
        // ggml ships 7 .so variants (armv8.0..armv9.2+sme2) and dynamically picks
        // the best one at runtime via getauxval(AT_HWCAP). Surfacing the choice
        // here is the only way to confirm KleidiAI / armv9 features actually
        // engaged on the device — without this log, a fallback to armv8.0 is
        // silent and looks identical from the Java side.
        for (size_t i = 0; i < ggml_backend_reg_count(); i++) {
            ggml_backend_reg_t r = ggml_backend_reg_get(i);
            if (r) {
                LOGI("  backend[%zu]: %s (%zu device(s))",
                     i, ggml_backend_reg_name(r), ggml_backend_reg_dev_count(r));
            }
        }
        for (size_t i = 0; i < ggml_backend_dev_count(); i++) {
            ggml_backend_dev_t d = ggml_backend_dev_get(i);
            if (d) {
                LOGI("  device[%zu]: %s | %s",
                     i, ggml_backend_dev_name(d), ggml_backend_dev_description(d));
            }
        }
    });
}

// ── Image quality presets ───────────────────────────────────────────────
//
// Maps the 3-level Kotlin enum to a max-side-px target. The native side
// downsamples the decoded bitmap to this max dimension (preserving aspect
// ratio) before handing it to mtmd. The projector then does its own internal
// resize to the model's preferred input size — feeding it a smaller bitmap
// just means less work in the projector + smaller token counts.
//
// LOW    — heavy downscale, lowest fidelity, fastest encode
// MEDIUM — sane mobile default, matches LFM2-VL's native ~512² regime
// HIGH   — passthrough; no resize
constexpr int IMG_Q_LOW    = 0;
constexpr int IMG_Q_MEDIUM = 1;
constexpr int IMG_Q_HIGH   = 2;

static int max_side_for_quality(int q) {
    switch (q) {
        case IMG_Q_LOW:    return 384;
        case IMG_Q_MEDIUM: return 768;
        case IMG_Q_HIGH:   return 0;        // 0 = no cap
        default:           return 768;       // unknown → MEDIUM
    }
}

// Plain bilinear downsample of a packed RGB image. Assumes 3 channels per
// pixel, src layout = row-major. Writes into caller-provided dst buffer of
// size dw*dh*3. Upscaling is allowed but uncommon — this is meant for
// downscale-before-encode.
static void resize_rgb_bilinear(const unsigned char * src, int sw, int sh,
                                unsigned char * dst, int dw, int dh) {
    if (dw <= 0 || dh <= 0 || sw <= 0 || sh <= 0) return;
    const float fx = (float)sw / (float)dw;
    const float fy = (float)sh / (float)dh;
    for (int y = 0; y < dh; y++) {
        const float sy_f = (y + 0.5f) * fy - 0.5f;
        int sy0 = (int)std::floor(sy_f);
        int sy1 = sy0 + 1;
        const float wy1 = sy_f - sy0;
        const float wy0 = 1.0f - wy1;
        if (sy0 < 0) sy0 = 0;
        if (sy1 >= sh) sy1 = sh - 1;

        for (int x = 0; x < dw; x++) {
            const float sx_f = (x + 0.5f) * fx - 0.5f;
            int sx0 = (int)std::floor(sx_f);
            int sx1 = sx0 + 1;
            const float wx1 = sx_f - sx0;
            const float wx0 = 1.0f - wx1;
            if (sx0 < 0) sx0 = 0;
            if (sx1 >= sw) sx1 = sw - 1;

            const unsigned char * p00 = src + (sy0 * sw + sx0) * 3;
            const unsigned char * p01 = src + (sy0 * sw + sx1) * 3;
            const unsigned char * p10 = src + (sy1 * sw + sx0) * 3;
            const unsigned char * p11 = src + (sy1 * sw + sx1) * 3;
            unsigned char *       dp  = dst + (y   * dw + x  ) * 3;

            for (int c = 0; c < 3; c++) {
                const float v = wy0 * (wx0 * p00[c] + wx1 * p01[c])
                              + wy1 * (wx0 * p10[c] + wx1 * p11[c]);
                dp[c] = (unsigned char)(v + 0.5f);
            }
        }
    }
}

// If the bitmap's longer side exceeds the quality preset's cap, replace it
// with a downsampled bitmap (caller-owned). Returns the bitmap to use — the
// original if no resize was needed (and not freed), or a freshly allocated
// one with the original freed.
static mtmd_bitmap * apply_image_quality(mtmd_bitmap * src, int quality) {
    if (!src) return nullptr;
    const int max_side = max_side_for_quality(quality);
    if (max_side <= 0) return src;            // HIGH = passthrough

    const uint32_t nx = mtmd_bitmap_get_nx(src);
    const uint32_t ny = mtmd_bitmap_get_ny(src);
    const uint32_t longer = std::max(nx, ny);
    if (longer <= (uint32_t)max_side) return src;

    const float scale = (float)max_side / (float)longer;
    const int new_nx = std::max(1, (int)std::round(nx * scale));
    const int new_ny = std::max(1, (int)std::round(ny * scale));

    std::vector<unsigned char> dst((size_t)new_nx * new_ny * 3);
    resize_rgb_bilinear(mtmd_bitmap_get_data(src), (int)nx, (int)ny,
                        dst.data(), new_nx, new_ny);

    mtmd_bitmap * resized = mtmd_bitmap_init((uint32_t)new_nx, (uint32_t)new_ny, dst.data());
    if (!resized) return src;                 // alloc failure — keep original

    LOGI("apply_image_quality: q=%d resized %ux%u → %dx%d",
         quality, nx, ny, new_nx, new_ny);
    mtmd_bitmap_free(src);
    return resized;
}

// Cached StreamCallback method IDs. JNI GetObjectClass + GetMethodID are
// re-done only when a different callback class shows up; the hot path is a
// single IsSameObject check per generate call.
static jclass    g_cb_class            = nullptr;
static jmethodID g_onToken             = nullptr;
static jmethodID g_onDone              = nullptr;
static jmethodID g_onError             = nullptr;
static jmethodID g_onMetrics           = nullptr;
static jmethodID g_onProgress          = nullptr;
static jmethodID g_onTokenBytes        = nullptr; // zero-copy byte[] fast path
static jmethodID g_onVlmStageMetrics   = nullptr;
static jmethodID g_onVlmCacheStatus    = nullptr; // VT cache hit/miss feedback
static jmethodID g_onVlmKvCacheStatus  = nullptr; // VLM-KV cache hit/miss feedback

static jclass    g_embed_cb_class   = nullptr;
static jmethodID g_embed_onComplete = nullptr;
static jmethodID g_embed_onError    = nullptr;

// VlmPrewarmCallback — separate cache because the class is distinct from
// StreamCallback and lookups happen on a different (background) call site.
static jclass    g_pw_cb_class      = nullptr;
static jmethodID g_pw_onStarted     = nullptr;
static jmethodID g_pw_onChunkStart  = nullptr;
static jmethodID g_pw_onChunkDone   = nullptr;
static jmethodID g_pw_onStateStored = nullptr;
static jmethodID g_pw_onDone        = nullptr;
static jmethodID g_pw_onError       = nullptr;

static bool ensure_prewarm_callback_methods(JNIEnv * env, jobject callback) {
    if (!callback) return false;
    jclass cls = env->GetObjectClass(callback);
    if (g_pw_cb_class && env->IsSameObject(cls, g_pw_cb_class)) {
        env->DeleteLocalRef(cls);
        return true;
    }
    if (g_pw_cb_class) env->DeleteGlobalRef(g_pw_cb_class);
    g_pw_cb_class      = (jclass)env->NewGlobalRef(cls);
    g_pw_onStarted     = env->GetMethodID(cls, "onStarted",     "(I)V");
    g_pw_onChunkStart  = env->GetMethodID(cls, "onChunkStart",  "(IIZ)V");
    g_pw_onChunkDone   = env->GetMethodID(cls, "onChunkDone",   "(IIFF)V");
    g_pw_onStateStored = env->GetMethodID(cls, "onStateStored", "(JI)V");
    g_pw_onDone        = env->GetMethodID(cls, "onDone",        "(JZ)V");
    g_pw_onError       = env->GetMethodID(cls, "onError",       "(Ljava/lang/String;)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(cls);
    return g_pw_onStarted && g_pw_onDone;
}

static bool ensure_callback_methods(JNIEnv * env, jobject callback) {
    jclass cls = env->GetObjectClass(callback);
    if (g_cb_class && env->IsSameObject(cls, g_cb_class)) {
        env->DeleteLocalRef(cls);
        return true;
    }
    if (g_cb_class) env->DeleteGlobalRef(g_cb_class);
    g_cb_class = (jclass)env->NewGlobalRef(cls);
    g_onToken    = env->GetMethodID(cls, "onToken",    "(Ljava/lang/String;)V");
    g_onDone     = env->GetMethodID(cls, "onDone",     "()V");
    g_onError    = env->GetMethodID(cls, "onError",    "(Ljava/lang/String;)V");
    g_onMetrics  = env->GetMethodID(cls, "onMetrics",  "(FFFIIFFFF)V");
    g_onProgress = env->GetMethodID(cls, "onProgress", "(F)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    g_onTokenBytes = env->GetMethodID(cls, "onTokenBytes", "([BI)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    g_onVlmStageMetrics = env->GetMethodID(cls, "onVlmStageMetrics", "(FFI)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    g_onVlmCacheStatus = env->GetMethodID(cls, "onVlmCacheStatus", "(ZII)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    g_onVlmKvCacheStatus = env->GetMethodID(cls, "onVlmKvCacheStatus", "(ZI)V");
    if (env->ExceptionCheck()) env->ExceptionClear();
    env->DeleteLocalRef(cls);
    return g_onToken && g_onDone && g_onError;
}

static bool ensure_embed_callback_methods(JNIEnv * env, jobject callback) {
    jclass cls = env->GetObjectClass(callback);
    if (g_embed_cb_class && env->IsSameObject(cls, g_embed_cb_class)) {
        env->DeleteLocalRef(cls);
        return true;
    }
    if (g_embed_cb_class) env->DeleteGlobalRef(g_embed_cb_class);
    g_embed_cb_class = (jclass)env->NewGlobalRef(cls);
    g_embed_onComplete = env->GetMethodID(cls, "onComplete", "(Lcom/dark/gguf_lib/models/EmbeddingResult;)V");
    g_embed_onError    = env->GetMethodID(cls, "onError",    "(Ljava/lang/String;)V");
    env->DeleteLocalRef(cls);
    return g_embed_onComplete && g_embed_onError;
}

/*
 * ГДЕ ШЁЛ ОБСЧЁТ. Android держит процесс в группе по тому, что он сейчас
 * для человека: «top-app» — на экране, «foreground» — служба без экрана,
 * «background» и прочие — фон. Каждой группе разрешён свой набор ядер; какой —
 * решает прошивка телефона, и в фоне он бывает уже, чем на экране. Потоки
 * обсчёта ждут друг друга на каждом шаге, поэтому если их больше, чем
 * разрешённых ядер, обсчёт замедляется не пропорционально, а в разы.
 *
 * Здесь записывается то, что сказала система в момент обсчёта: имя группы
 * потока, который обсчитывает, и сколько ядер ему разрешено — всех и из
 * быстрых (как их делит движок, apply_thread_mode).
 *
 * ЧЕГО НЕ УМЕЕТ. Частоты ядер не видит: в фоне прошивка может не урезать
 * ядра, а только не поднимать частоты, и тогда «дано все» при медленном
 * обсчёте значит именно это. Читается поток, который зовёт обсчёт. Рабочие
 * потоки движка живут в той же группе (Android переводит процесс целиком), и
 * своих наборов ядер у них нет: в ggml просьба о ядрах собирается только при
 * __gnu_linux__, а компилятор Android его не объявляет, так что маска
 * build_threadpool ни на что не ставит. Поэтому «быстрых N» значит «N
 * быстрых ядер разрешено», а не «обсчёт шёл на них». По этому чтению
 * движок и урезает потоки на ход — «ПОТОКИ ПО ДАННЫМ ЯДРАМ». Не
 * прочиталось — поле пустое или -1, и строка экрана так и говорит.
 *
 * Поля простые (массив знаков, а не std::string): разбивку последней
 * генерации экран читает без gen_mutex, пока идёт следующая, — недочитанная
 * строка даст неверное слово, но не падение. Последний знак имени всегда ноль.
 */
struct cpu_place {
    char group[32] = {0};   // имя группы из /proc/thread-self/cpuset, без «/»; пусто — не прочиталось
    int  cpus      = -1;    // разрешено ядер всего; -1 — не прочиталось
    int  fast      = -1;    // из них быстрых; -1 — не прочиталось или быстрые не известны
};

// Singleton engine state. One model at a time. gen_mutex guards everything;
// the cancel_flag is the only field touched outside the mutex (atomic).
static struct {
    llama_model    * model   = nullptr;
    llama_context  * ctx     = nullptr;
    common_sampler * sampler = nullptr;

    common_chat_templates_ptr chat_templates;
    common_params_sampling    sampling_params;

    // Запрет восточноазиатских письменностей в выдаче. Живёт отдельно от
    // sampling_params.logit_bias: тот заменяется целиком вызовом
    // nativeSetLogitBias, и запрет пропал бы вместе с ним. Смысл и границы —
    // у build_script_ban.
    std::vector<llama_logit_bias> script_ban;
    std::vector<uint8_t>          script_ban_mask;   // по номеру токена: 1 = запрещён
    int                           script_ban_state = 0;  // SCRIPT_BAN_*
    uint64_t                      last_ban_hits    = 0;  // см. count_script_ban_hit

    // Перевод иероглифов в скобках (см. gloss_grammar). Просит вызывающий —
    // только для разговора; проверка правила — при загрузке модели.
    bool                          gloss_requested  = false;
    bool                          gloss_grammar_ok = false;
    int                           gloss_state      = 0;  // GLOSS_* последней сборки сэмплера
    uint64_t                      last_gloss_spans = 0;  // см. count_gloss_span
    bool                          last_token_cjk   = false;

    // Отчёт о первом шаге последней генерации разговора (см. first_step_report).
    std::string                   last_first_step;

    // Текст последнего запроса разговора после шаблона — ровно то, что ушло в
    // токенизатор (см. nativeGetLastConversationPrompt).
    std::string                   last_conversation_prompt;

    // Текст, который штраф DRY должен «помнить» до ответа (см.
    // nativeSetDryHistory). Разовый: забирается следующей генерацией разговора
    // и очищается, даже если DRY выключен. last_dry_fed — сколько токенов
    // проведено через цепочку в последней генерации разговора (0 — не было).
    std::string                   dry_history;
    int                           last_dry_fed     = 0;

    // Записи хода, разобранные приложением на строки (см. nativeSetRecordPlan
    // и record_splice.h). Разовое задание, как dry_history: забирается
    // следующей генерацией разговора и очищается. last_record_report — отчёт
    // о записях последней генерации разговора (JSON, пусто — плана не было).
    std::string                   record_plan;
    std::string                   last_record_report;
    // Склейка готовых записей: папка кусков этой загрузки и отпечаток загрузки
    // (см. nativeSetRecordChunkDir). splice_ready — контекст создан с тремя
    // последовательностями общего кэша (у моделей с Mamba-слоями — нет).
    std::string                   chunk_dir;
    std::string                   chunk_identity;
    bool                          splice_ready = false;
    // Можно ли откатить обсчитанное к середине, отрезав хвост. У моделей с
    // Mamba-слоями нельзя: их состояние — одна сводка всего прочитанного, без
    // промежуточных точек. Им дисковый кэш стены пишется ровно по границе
    // стены, и при любом расхождении ход откатывается к этому снимку — см.
    // «Переиспользование обсчитанного» в nativeGenerateStreamMultiTurn.
    bool                          tail_cut_ok = true;
    // Снимок ленты (только у моделей с Mamba-слоями) — см. «СНИМОК ЛЕНТЫ» у
    // ribbon_snap_take. stable_messages — разовое задание следующей генерации
    // разговора (nativeSetStableMessages): сколько сообщений ленты, не считая
    // стены, не изменится на следующем ходе; -1 — задания нет.
    int                           stable_messages = -1;
    std::vector<uint8_t>          ribbon_snap;          // состояние после ribbon_snap_tokens
    std::vector<llama_token>      ribbon_snap_tokens;   // пусто — снимка нет
    // Чтение состояния слоя (см. state_read.h и nativeReadLayerMean). Обратный
    // вызов стоит в контексте всегда, взводится только на время чтения.
    state_read::Hook              read_hook;
    std::string                   last_read_why;
    // Живой отвод слоя по реплике (см. nativeSetLiveRead): задание следующей
    // генерации разговора и итог последнего взведённого отвода.
    int                           live_layer = -1;   // -1 — задания нет
    std::string                   live_segment;
    int                           output_prefix = 0; // 0 — обычное чтение входной реплики
    bool                          output_cpu = false;
    std::vector<float>            live_mean;
    std::string                   live_why = "отвода ещё не было";

    std::string system_prompt;
    std::string chat_template_override;

    // Накладка (LoRA) к модели — см. nativeSetAdapterFd.
    int                  adapter_fd    = -1;       // наш dup, ждёт ближайшей загрузки; -1 — не просили
    llama_adapter_lora * adapter       = nullptr;  // освобождается вместе с моделью
    int                  adapter_state = 0;        // ADAPTER_* последней загрузки

    // 0 = power_saving, 1 = balanced, 2 = performance — drives thread-engine
    int thread_mode = 1;

    std::atomic<bool> cancel_flag{false};
    std::mutex        gen_mutex;

    // Работа модели под gen_mutex (см. GenHold): с какого мгновения замок
    // держит нынешняя работа, 0 — никакая; сколько последняя работа ждала
    // замка, -1 — работы ещё не было. Атомарные: потолок сторожа и прибор
    // читают их без gen_mutex (nativeComputeHeldMs, nativeLastHoldWaitMs).
    // Замок может сменить владельца между двумя чтениями. Начало и код
    // работы публикуем одним числом, младший байт отведён для кода.
    std::atomic<int64_t> hold_stamp{0};
    std::atomic<int64_t> hold_wait_ms{-1};

    int                      n_past = 0;
    std::vector<llama_token> prev_prompt_tokens;
    int                      n_system_tokens = 0;

    std::string prompt_cache_dir;
    bool        thinking_enabled = true;

    // StreamingLLM-style eviction. nWindow=0 disables → context shift fallback.
    int  kv_n_sink        = 4;
    int  kv_n_window      = 0;
    bool kv_evict_at_full = false;

    // Defaults captured from the last load() — used when the user passes -1
    // for runtime knobs. Lets the caller revert to model-load defaults.
    bool use_mmap  = true;
    bool use_mlock = false;

    // Per-stage decode timings (microseconds) from the LAST completed generate.
    // Surfaced via nativeGetLastDecodeBreakdown(). Reset at the top of each
    // streaming generate function so the breakdown is per-call, not cumulative.
    uint64_t last_sample_us   = 0;
    uint64_t last_detok_us    = 0;
    uint64_t last_stop_us     = 0;
    uint64_t last_decode_us   = 0;
    uint64_t last_decode_tokens = 0;

    // Обсчёт запроса последнего вызова: сколько НОВЫХ токенов (сверх
    // совпавшего начала) посчитано и за сколько микросекунд. Отдельно от
    // last_decode_* — то выдача ответа, у них разная природа и скорость.
    uint64_t last_prompt_eval_us     = 0;
    uint64_t last_prompt_eval_tokens = 0;

    // Где шёл обсчёт запроса последнего вызова — в начале и в конце (за
    // обсчёт процесс может уйти с экрана или вернуться). См. «ГДЕ ШЁЛ ОБСЧЁТ».
    cpu_place eval_place_start;
    cpu_place eval_place_end;
    // Быстрые ядра по делению движка; пусто — устройство без деления.
    // Ставится в apply_thread_mode (под gen_mutex); fast_cores_n — их число
    // для разбивки, которая читается без замка.
    std::vector<int> fast_cores;
    int fast_cores_n = 0;

    // Обсчёт запроса только на быстрых ядрах (см. apply_thread_mode).
    bool batch_on_fast_cores = true;

    // Потоков на выдачу, заданных снаружи (nativeSetGenerationThreads);
    // 0 — сколько решил движок по режиму. gen_threads_applied — сколько
    // поставил последний apply_thread_mode (на отдельный ход его может
    // урезать fit_threads_to_place); атомарное, потому что читается без
    // gen_mutex (см. nativeGetGenerationThreads).
    int gen_threads_override = 0;
    std::atomic<int> gen_threads_applied{0};

    // Потоков по режиму (apply_thread_mode) — и сколько стоит на деле после
    // поправки по данным ядрам (fit_threads_to_place). Атомарные: разбивка
    // читается без gen_mutex.
    std::atomic<int> threads_gen_cfg{0};
    std::atomic<int> threads_batch_cfg{0};
    std::atomic<int> threads_gen_now{0};
    std::atomic<int> threads_batch_now{0};

    // Explicit ggml threadpool, pre-spawned at model load and re-spawned on
    // setThreadMode. nullptr = let ggml create an implicit on-demand pool
    // (the historical behavior — slower because threads are spawned each
    // llama_decode call). batch pool is separate so prompt-eval can use a
    // wider thread count than single-token decode.
    ggml_threadpool_t threadpool       = nullptr;
    ggml_threadpool_t threadpool_batch = nullptr;

    // Auto-mode: when true, requested_mode is what the user asked for but
    // effective mode at the next apply_thread_mode() is whatever the power-
    // engine recommends given current thermal state. Lets the user keep
    // "PERFORMANCE" selected without the SoC actually hitting tjmax.
    bool auto_mode      = false;
    int  requested_mode = 1; // mirror of thread_mode prior to auto-derate
} g_state;

// ЗАМОК ГЕНЕРАЦИИ ДЛЯ РАБОТЫ МОДЕЛИ. Всё, что гоняет модель (ответ, куски,
// чтение слоя, прогрев, картинки), берёт gen_mutex через GenHold, а не голым
// lock_guard. Так потолок непрерывной работы у сторожа (снаружи, через
// nativeComputeHeldMs) меряет время, пока модель работает на этот вызов, а
// не ожидание в очереди за чужим, и не обнуляется чужим концом. Вход, который
// гоняет модель мимо GenHold, остаётся без потолка — поэтому это правило, а
// не удобство. Короткие настройки под замком (выборка, стена, потоки, снимок)
// берут его, как прежде: их время потолок не считает.
//
// Часы — CLOCK_BOOTTIME, те же, что SystemClock.elapsedRealtime: идут и во
// сне телефона, и пока прошивка держит процесс замороженным. Это стенное
// время, а не процессорное: замороженный вызов копит потолок, не нагревая
// телефон.
static int64_t boottime_ms() {
    struct timespec ts{};
    clock_gettime(CLOCK_BOOTTIME, &ts);
    return (int64_t)ts.tv_sec * 1000 + ts.tv_nsec / 1000000;
}

struct GenHold {
    std::unique_lock<std::mutex> lock;
    explicit GenHold(int work = 0) {
        const int64_t asked = boottime_ms();
        lock = std::unique_lock<std::mutex>(g_state.gen_mutex);
        const int64_t got = boottime_ms();
        g_state.hold_wait_ms.store(got - asked);
        g_state.hold_stamp.store((got << 8) | (work & 255));
    }
    // Отметка снимается раньше, чем замок отпускается (поле lock разрушается
    // после тела деструктора): следующая работа ставит свою, а не видит чужую.
    ~GenHold() { g_state.hold_stamp.store(0); }
    GenHold(const GenHold &) = delete;
    GenHold & operator=(const GenHold &) = delete;
};

static void kv_evict_streaming();

// ЧЕГО СБОРКА ТРЕБУЕТ ОТ ПРОЦЕССОРА — и есть ли это у нынешнего. Требования
// объявляет CMakeLists.txt (UROBOROS_CPU_NEEDS_*, рядом с GGML_CPU_ARM_ARCH,
// там же почему). Ядра ggml собраны с этими командами, и процессор без них
// падает с SIGILL посреди счёта — приложение просто закрывается. Проверка
// стоит перед каждой загрузкой модели: на чужом процессоре загрузка
// отказывается, и причина видна словами. Пустая строка — всё есть.
// Чего не умеет: проверяет только объявленное; команды, добавленные во
// флаги сборки без объявления здесь, не сверяются.
static const char * cpu_missing_for_build() {
#if defined(__aarch64__)
#  if defined(UROBOROS_CPU_NEEDS_DOTPROD)
    if (!(getauxval(AT_HWCAP) & HWCAP_ASIMDDP)) return "dotprod";
#  endif
#  if defined(UROBOROS_CPU_NEEDS_I8MM)
    if (!(getauxval(AT_HWCAP2) & HWCAP2_I8MM)) return "i8mm";
#  endif
#endif
    return "";
}

// Отказ загрузки на чужом процессоре: запись для ErrorTracker и true.
static bool cpu_refuses_load(const char * where) {
    const char * missing = cpu_missing_for_build();
    if (!*missing) return false;
    char msg[160];
    snprintf(msg, sizeof(msg), "Сборка требует команды процессора %s, у этого процессора её нет", missing);
    tn_error_set_last(TN_ERR_MODEL_LOAD, where, msg);
    LOGE("%s: %s", where, msg);
    return true;
}

static float read_proc_status_mb(const char * key) {
    FILE * f = fopen("/proc/self/status", "r");
    if (!f) return 0.f;
    char line[256];
    size_t key_len = strlen(key);
    float kb = 0.f;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, key, key_len) == 0 && line[key_len] == ':') {
            long v = 0;
            if (sscanf(line + key_len + 1, " %ld", &v) == 1) kb = (float)v;
            break;
        }
    }
    fclose(f);
    return kb / 1024.f;
}

static float read_mem_total_mb() {
    FILE * f = fopen("/proc/meminfo", "r");
    if (!f) return 0.f;
    char line[256];
    float kb = 0.f;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, "MemTotal:", 9) == 0) {
            long v = 0;
            if (sscanf(line + 9, " %ld", &v) == 1) kb = (float)v;
            break;
        }
    }
    fclose(f);
    return kb / 1024.f;
}

// Reports RESIDENT memory (VmRSS / VmHWM), not virtual size. mmap'd model
// files inflate VmPeak by the entire on-disk size even when pages aren't
// resident — so the prior VmPeak-based reading over-reported by GBs.
//
// peak_mb now = VmHWM (peak resident pages); mem_pct compares against
// MemTotal so the percentage reflects what fraction of physical RAM the
// process has actually pulled in.
static void compute_memory_metrics(float & model_mb, float & ctx_mb, float & peak_mb, float & mem_pct) {
    model_mb = g_state.model ? (float)llama_model_size(g_state.model) / (1024.f * 1024.f) : 0.f;
    ctx_mb   = g_state.ctx   ? (float)llama_state_get_size(g_state.ctx) / (1024.f * 1024.f) : 0.f;
    peak_mb  = read_proc_status_mb("VmHWM");
    float total_mb = read_mem_total_mb();
    mem_pct  = (total_mb > 0.f && peak_mb > 0.f) ? (peak_mb / total_mb) * 100.f : 0.f;
}

static float read_mem_available_mb() {
    FILE * f = fopen("/proc/meminfo", "r");
    if (!f) return 0.f;
    char line[256];
    float kb = 0.f;
    while (fgets(line, sizeof(line), f)) {
        if (strncmp(line, "MemAvailable:", 13) == 0) {
            long v = 0;
            if (sscanf(line + 13, " %ld", &v) == 1) kb = (float)v;
            break;
        }
    }
    fclose(f);
    return kb / 1024.f;
}

static ggml_type cache_type_from_string(const std::string & s) {
    if (s == "f32")  return GGML_TYPE_F32;
    if (s == "f16")  return GGML_TYPE_F16;
    if (s == "q8_0") return GGML_TYPE_Q8_0;
    if (s == "q4_0") return GGML_TYPE_Q4_0;
    if (s == "q4_1") return GGML_TYPE_Q4_1;
    if (s == "q5_0") return GGML_TYPE_Q5_0;
    if (s == "q5_1") return GGML_TYPE_Q5_1;
    return GGML_TYPE_Q8_0;
}

// Build a ggml_threadpool from a tn_thread_config slot (gen or batch). Returns
// nullptr if n_threads <= 1 — ggml is happy to run inline on the calling
// thread in that case, no need to spawn a worker pool.
//
// affinity is best-effort. cpumask is a *hint* — strict_cpu is forced false
// because (a) on Android, the foreground/background cpuset can refuse the
// requested CPUs (sched_setaffinity returns EPERM), (b) strict=true pins
// each worker to ONE core, which defeats the goal of sharing L3 within the
// perf cluster. With strict=false ggml gives every worker the same mask and
// lets the kernel place them within it.
//
// priority is *aspirational*. On Android we never get CAP_SYS_NICE, so
// HIGH/REALTIME (which would map to SCHED_FIFO) silently fail in
// pthread_setschedparam. Clamp to NORMAL or LOW — the only two policies the
// kernel will accept without capabilities.
static ggml_threadpool_t build_threadpool(int n_threads,
                                          const bool * cpumask,
                                          tn_thread_priority prio,
                                          int poll,
                                          bool /*strict_unused*/) {
    if (n_threads <= 1) return nullptr;

    ggml_threadpool_params p;
    ggml_threadpool_params_init(&p, n_threads);

    bool any = false;
    for (int i = 0; i < TN_MAX_CPUS && i < GGML_MAX_N_THREADS; i++) {
        p.cpumask[i] = cpumask[i];
        if (cpumask[i]) any = true;
    }
    if (!any) {
        std::memset(p.cpumask, 0, sizeof(p.cpumask));
    }

    // Map TN priorities onto ggml priorities, clamping HIGH/REALTIME (which
    // ggml would route through SCHED_FIFO) down to NORMAL on Android — we
    // lack CAP_SYS_NICE so SCHED_FIFO returns EPERM and the worker keeps its
    // inherited scheduler class anyway. Cleaner to ask for NORMAL up-front
    // than to log a confusing "priority failed" warning every load.
    switch (prio) {
        case TN_PRIO_LOW:      p.prio = GGML_SCHED_PRIO_LOW;    break;
        case TN_PRIO_HIGH:
        case TN_PRIO_MEDIUM:
        case TN_PRIO_REALTIME:
        case TN_PRIO_NORMAL:
        default:               p.prio = GGML_SCHED_PRIO_NORMAL; break;
    }
    p.poll        = (uint32_t)(poll < 0 ? 0 : (poll > 100 ? 100 : poll));
    p.strict_cpu  = false;
    p.paused      = false;

    return ggml_threadpool_new(&p);
}

// mode: 0=power_saving, 1=balanced, 2=performance.
//
// Always rebuilds both threadpools. Free-and-recreate is cheap (the pool is
// just N pthreads + a couple of futexes) and avoids an "is the cpumask the
// same as before" comparison that would have to canonicalize identical zero
// masks. Called both at load time (via load_model) and live from JNI on user
// pref changes.
static void apply_thread_mode(int mode) {
    tn_thread_config cfg = tn_thread_config_for_mode((tn_thread_mode)mode);
    g_state.thread_mode = mode;
    g_state.fast_cores.clear();
    for (int i = 0; i < cfg.n_perf_core_ids; i++) g_state.fast_cores.push_back((int)cfg.perf_core_ids[i]);
    g_state.fast_cores_n = (int)g_state.fast_cores.size();

    // ОБСЧЁТ ЗАПРОСА — ТОЛЬКО НА БЫСТРЫХ ЯДРАХ. Режим «производительность»
    // движка отдаёт обсчёт всем ядрам, слабым тоже (thread-engine.cpp,
    // TN_THREAD_PERFORMANCE: n_threads_batch = n_total). Пачка делится между
    // потоками поровну, и все ждут самый медленный, — на телефоне с четырьмя
    // слабыми ядрами (Snapdragon 865: 1 сильное, 3 средних, 4 слабых) это
    // подозрение на медленный обсчёт. Здесь поток обсчёта ставится на каждое
    // быстрое ядро и только на них. Выключается nativeSetBatchOnFastCores(false).
    // Чего не умеет: «быстрые» — как их делит движок (по самому большому
    // разрыву частот); устройство без деления на кластеры остаётся как было.
    if (g_state.batch_on_fast_cores && cfg.n_perf_core_ids > 0 &&
        cfg.n_perf_core_ids < cfg.n_threads_batch) {
        cfg.n_threads_batch = cfg.n_perf_core_ids;
        std::memset(cfg.cpumask_batch, 0, sizeof(cfg.cpumask_batch));
        for (int i = 0; i < cfg.n_perf_core_ids; i++) {
            int c = (int)cfg.perf_core_ids[i];
            if (c >= 0 && c < TN_MAX_CPUS) cfg.cpumask_batch[c] = true;
        }
    }

    // ПОТОКИ НА ВЫДАЧУ — ЧИСЛОМ СНАРУЖИ. Режим «производительность» движка
    // ставит выдаче не больше трёх потоков на любом процессоре
    // (thread-engine.cpp, TN_THREAD_PERFORMANCE). Где потолок скорости
    // выдачи, зависит от памяти и ядер конкретного телефона и находится
    // только замером, поэтому число задаёт приложение. Ядра — сперва быстрые,
    // за ними медленные; больше ядер, чем есть, не ставится.
    // Чего не умеет: выбрать число само — ищет его человек по скорости выдачи.
    if (g_state.gen_threads_override > 0) {
        int np = cfg.n_perf_core_ids;
        int ne = cfg.n_efficiency_core_ids;
        int total = np + ne > 0 ? np + ne : g_state.gen_threads_override;
        int n = std::min(g_state.gen_threads_override, total);
        cfg.n_threads_generation = n;
        std::memset(cfg.cpumask_generation, 0, sizeof(cfg.cpumask_generation));
        int put = 0;
        for (int i = 0; i < np && put < n; i++, put++) {
            int c = (int)cfg.perf_core_ids[i];
            if (c >= 0 && c < TN_MAX_CPUS) cfg.cpumask_generation[c] = true;
        }
        for (int i = 0; i < ne && put < n; i++, put++) {
            int c = (int)cfg.efficiency_core_ids[i];
            if (c >= 0 && c < TN_MAX_CPUS) cfg.cpumask_generation[c] = true;
        }
    }
    g_state.gen_threads_applied = cfg.n_threads_generation;
    g_state.threads_gen_cfg = cfg.n_threads_generation;
    g_state.threads_batch_cfg = cfg.n_threads_batch;
    g_state.threads_gen_now = cfg.n_threads_generation;
    g_state.threads_batch_now = cfg.n_threads_batch;

    // Detach + free old pools first. detach must precede free or llama_context
    // ends up with dangling pool pointers.
    if (g_state.ctx) llama_detach_threadpool(g_state.ctx);
    if (g_state.threadpool)       { ggml_threadpool_free(g_state.threadpool);       g_state.threadpool = nullptr; }
    if (g_state.threadpool_batch) { ggml_threadpool_free(g_state.threadpool_batch); g_state.threadpool_batch = nullptr; }

    bool strict = cfg.pin_to_perf_cores || cfg.pin_to_eff_cores;

    g_state.threadpool = build_threadpool(
        cfg.n_threads_generation, cfg.cpumask_generation,
        cfg.priority, cfg.poll, strict);
    g_state.threadpool_batch = build_threadpool(
        cfg.n_threads_batch, cfg.cpumask_batch,
        cfg.priority, cfg.poll, strict);

    if (g_state.ctx) {
        llama_set_n_threads(g_state.ctx,
            cfg.n_threads_generation,
            cfg.n_threads_batch);
        llama_attach_threadpool(g_state.ctx,
            g_state.threadpool ? g_state.threadpool : g_state.threadpool_batch,
            g_state.threadpool_batch ? g_state.threadpool_batch : g_state.threadpool);
        LOGI("Threadpools attached: gen=%d batch=%d (gen_pool=%p batch_pool=%p)",
             cfg.n_threads_generation, cfg.n_threads_batch,
             (void *)g_state.threadpool, (void *)g_state.threadpool_batch);
    }
}

// Прочитать, где идёт обсчёт: см. «ГДЕ ШЁЛ ОБСЧЁТ» у cpu_place.
static cpu_place cpu_place_read() {
    cpu_place p;
    if (FILE * f = fopen("/proc/thread-self/cpuset", "r")) {
        char buf[128] = {0};
        if (fgets(buf, sizeof(buf), f)) {
            // Только имя группы: латиница, цифры, «-» и «_». Строка уходит в
            // JSON для приложения, и чужим знакам там не место.
            const char * s = strrchr(buf, '/');
            s = s ? s + 1 : buf;
            size_t n = 0;
            for (; *s && n + 1 < sizeof(p.group); ++s) {
                const char c = *s;
                if ((c >= 'a' && c <= 'z') || (c >= 'A' && c <= 'Z') || (c >= '0' && c <= '9') || c == '-' || c == '_') {
                    p.group[n++] = c;
                } else {
                    break;
                }
            }
            // Корень иерархии — процесс ни в какую группу не помещён.
            if (n == 0 && buf[0] == '/') std::strncpy(p.group, "root", sizeof(p.group) - 1);
        }
        fclose(f);
    }
    cpu_set_t set;
    CPU_ZERO(&set);
    if (sched_getaffinity(0, sizeof(set), &set) == 0) {
        p.cpus = CPU_COUNT(&set);
        if (!g_state.fast_cores.empty()) {
            int n = 0;
            for (int c : g_state.fast_cores) {
                if (c >= 0 && c < CPU_SETSIZE && CPU_ISSET(c, &set)) ++n;
            }
            p.fast = n;
        }
    }
    return p;
}

/*
 * ПОТОКИ ПО ДАННЫМ ЯДРАМ. Потоки обсчёта и выдачи ждут друг друга на каждом
 * шаге, поэтому поток сверх данных ядер не прибавляет, а отнимает: он стоит
 * в очереди за ядром, а остальные ждут его. В фоне система даёт процессу
 * меньше ядер (см. «ГДЕ ШЁЛ ОБСЧЁТ»), и перед каждым ходом число потоков
 * урезается до числа данных быстрых ядер; быстрых не дано вовсе — до числа
 * данных ядер. Больше, чем велел режим (apply_thread_mode), не ставится
 * никогда, так что на экране, где ядер хватает, всё как было.
 *
 * Почему по быстрым, а не по всем данным: каждый шаг кончается, когда
 * кончит самый медленный поток, а работа делится поровну, так что поток на
 * медленном ядре тянет всех. Это рассуждение, а не замер; замер — строка
 * «Ядра» с числами потоков и скоростью обсчёта.
 *
 * ЧЕГО НЕ УМЕЕТ. Читает ядра один раз, в начале хода: ушёл агент с экрана
 * посреди хода — ход доходит со старым числом. Пулы потоков не
 * пересобираются: лишние потоки пула просто не зовутся на работу. Частоты
 * не видит. Зовётся на каждом входе, который считает моделью
 * (nativeGenerateStream, nativeGenerateStreamMultiTurn,
 * nativeVlmGenerateStream, nativeBuildRecordChunks, nativeReadLayerMean,
 * nativeWarmUp); новый такой вход должен звать и его.
 */
static void fit_threads_to_place(const cpu_place & p) {
    if (!g_state.ctx) return;
    const int want_gen = g_state.threads_gen_cfg.load();
    const int want_batch = g_state.threads_batch_cfg.load();
    if (want_gen <= 0 || want_batch <= 0) return;
    const int cap = p.fast > 0 ? p.fast : p.cpus;   // -1 — не прочиталось, не урезаем
    const int gen = cap > 0 ? std::min(want_gen, cap) : want_gen;
    const int batch = cap > 0 ? std::min(want_batch, cap) : want_batch;
    if (gen != (int)llama_n_threads(g_state.ctx) || batch != (int)llama_n_threads_batch(g_state.ctx)) {
        llama_set_n_threads(g_state.ctx, gen, batch);
    }
    g_state.threads_gen_now = gen;
    g_state.threads_batch_now = batch;
}

// rebuild_sampler(force=false) skips the rebuild if only simple knobs (temp,
// top_p) changed — preserving the sampler's running state (rep-penalty ring,
// mirostat mu). force=true is required when grammar / logit bias / preserved
// tokens change because common_sampler doesn't support in-place edits.
static bool g_sampler_needs_rebuild = true;

// Переключатель жёсткого запрета иероглифов (см. build_script_ban). Выключен:
// вместо запрета иероглифы переводятся в скобках (см. gloss_grammar) — запрет
// ломал слово, которое модель знала, и толкал её к двойникам и выдуманной
// транслитерации. Список и маска собираются при загрузке и при выключенном
// запрете: маска нужна счётчику мест с иероглифами.
static constexpr bool kScriptBanEnabled = false;

static const char * gloss_grammar();

static constexpr int GLOSS_OFF    = 0;  // не просили (судья, цикл) или модели нет
static constexpr int GLOSS_ON     = 1;
static constexpr int GLOSS_BROKEN = 2;  // просили, но правило не собралось

static void rebuild_sampler(bool force = true) {
    if (!force && !g_sampler_needs_rebuild && g_state.sampler) return;
    if (g_state.sampler) {
        common_sampler_free(g_state.sampler);
        g_state.sampler = nullptr;
    }
    g_state.gloss_state = GLOSS_OFF;
    if (g_state.model) {
        // Копия ради того, чтобы запрет и правило перевода не смешались с
        // настройкой, которую присылает вызывающий (см. поле script_ban).
        common_params_sampling params = g_state.sampling_params;
        if (kScriptBanEnabled && !g_state.script_ban.empty()) {
            params.logit_bias.insert(params.logit_bias.end(),
                                     g_state.script_ban.begin(), g_state.script_ban.end());
        }
        if (g_state.gloss_requested) {
            // Проверка отдельно, а не по итогу common_sampler_init: при
            // ошибке в правиле llama.cpp молча собирает сэмплер БЕЗ него.
            if (g_state.gloss_grammar_ok) {
                params.grammar = gloss_grammar();
                g_state.gloss_state = GLOSS_ON;
            } else {
                g_state.gloss_state = GLOSS_BROKEN;
            }
        }
        g_state.sampler = common_sampler_init(g_state.model, params);
    }
    g_sampler_needs_rebuild = false;
}

static void mark_sampler_dirty() {
    g_sampler_needs_rebuild = true;
}

// Kotlin sometimes sends persona names ("Luna", "Nova") as the message role
// for assistant turns. Chat templates only accept the four canonical roles,
// so anything else is remapped to "assistant".
static std::vector<common_chat_msg> parse_messages_json(const std::string & messages_json) {
    std::vector<common_chat_msg> msgs;
    try {
        auto j = json::parse(messages_json);
        if (j.is_array()) {
            for (auto & msg : j) {
                common_chat_msg cm;
                cm.role    = msg.value("role", "user");
                cm.content = msg.value("content", "");
                if (cm.role != "system" && cm.role != "user" &&
                    cm.role != "assistant") {
                    cm.role = "assistant";
                }
                msgs.push_back(cm);
            }
        }
    } catch (const std::exception & e) {
        LOGE("Failed to parse messages JSON: %s", e.what());
    }
    return msgs;
}

// Safety-net stop strings — catch model turn boundaries that aren't part of
// the chat template's additional_stops list.
static const std::vector<std::string> COMMON_STOP_STRINGS = {
    "</s>",
    "<|end|>",
    "<|eot_id|>",
    "<|end_of_text|>",
    "<|im_end|>",
    "<|EOT|>",
    "<|END_OF_TURN_TOKEN|>",
    "<|end_of_turn|>",
    "<|endoftext|>",
    "<end_of_turn>",
    "<eos>",
};

struct chat_template_result {
    std::string              prompt;
    std::vector<std::string> stops;
};

// One-time best-effort init for the model's chat template. Cached state:
//   * chat_templates set     → use the model's Jinja template
//   * chat_templates null + tried → bare-prompt fallback (template was bad)
//   * chat_templates null + !tried → first call, attempt init
//
// Why lazy: see comment in nativeLoadModel where we deliberately skip the
// load-time init. Triggering minja parse here means a bad template fails the
// generate call (recoverable) instead of bricking the load (unrecoverable on
// our pdfium-static-libcxx setup).
static bool g_chat_templates_tried = false;
static void ensure_chat_templates_loaded() {
    if (g_state.chat_templates || g_chat_templates_tried || !g_state.model) return;
    g_chat_templates_tried = true;
    try {
        g_state.chat_templates = common_chat_templates_init(g_state.model, g_state.chat_template_override);
        LOGI("chat templates lazy-initialized successfully");
    } catch (const std::exception & e) {
        LOGE("chat_templates_init threw: %s — falling back to bare-prompt mode", e.what());
        g_state.chat_templates.reset();
    } catch (...) {
        LOGE("chat_templates_init threw unknown exception — falling back to bare-prompt mode");
        g_state.chat_templates.reset();
    }
}

static chat_template_result apply_chat_template(const std::vector<common_chat_msg> & messages,
                                                 bool add_generation_prompt = true) {
    chat_template_result out;

    ensure_chat_templates_loaded();
    if (!g_state.chat_templates) {
        std::string prompt;
        for (auto & msg : messages) {
            if (msg.role == "system")         prompt += "<|im_start|>system\n" + msg.content + "<|im_end|>\n";
            else if (msg.role == "user")      prompt += "<|im_start|>user\n" + msg.content + "<|im_end|>\n";
            else if (msg.role == "assistant") prompt += "<|im_start|>assistant\n" + msg.content + "<|im_end|>\n";
        }
        if (add_generation_prompt) prompt += "<|im_start|>assistant\n";
        out.prompt = prompt;
        out.stops  = {"<|im_end|>", "<|im_start|>"};
        out.stops.insert(out.stops.end(), COMMON_STOP_STRINGS.begin(), COMMON_STOP_STRINGS.end());
        return out;
    }

    common_chat_templates_inputs inputs;
    inputs.messages              = messages;
    inputs.add_generation_prompt = add_generation_prompt;
    inputs.use_jinja             = true;
    inputs.enable_thinking       = g_state.thinking_enabled;

    auto result = common_chat_templates_apply(g_state.chat_templates.get(), inputs);
    out.prompt = result.prompt;
    out.stops  = result.additional_stops;
    out.stops.insert(out.stops.end(), COMMON_STOP_STRINGS.begin(), COMMON_STOP_STRINGS.end());
    return out;
}

// Two-phase antiprompt: STOP_FULL hits when a complete stop string lands in
// the tail; STOP_PARTIAL hits when the tail is a prefix of one — meaning we
// must hold the unsent tokens until the next decode resolves the ambiguity.
enum stop_type { STOP_FULL, STOP_PARTIAL };

struct antiprompt_state {
    std::vector<std::string> stops;
    std::string              stopping_word;
    bool                     stopped = false;

    void set_stops(const std::vector<std::string> & s) {
        stops = s;
        stopping_word.clear();
        stopped = false;
    }

    size_t find_stop(const std::string & text, size_t last_token_size, stop_type type) {
        size_t stop_pos = std::string::npos;
        for (auto & word : stops) {
            if (word.empty()) continue;
            size_t pos;
            if (type == STOP_FULL) {
                size_t window = word.size() + last_token_size;
                size_t from   = text.size() > window ? text.size() - window : 0;
                pos = text.find(word, from);
            } else {
                pos = find_partial(word, text);
            }
            if (pos != std::string::npos && (stop_pos == std::string::npos || pos < stop_pos)) {
                if (type == STOP_FULL) {
                    stopping_word = word;
                    stopped       = true;
                }
                stop_pos = pos;
            }
        }
        return stop_pos;
    }

private:
    static size_t find_partial(const std::string & word, const std::string & text) {
        if (text.empty() || word.empty()) return std::string::npos;
        size_t max_check = std::min(word.size() - 1, text.size());
        for (size_t len = max_check; len >= 1; len--) {
            if (text.compare(text.size() - len, len, word, 0, len) == 0) {
                return text.size() - len;
            }
        }
        return std::string::npos;
    }
};

// UTF-8 incomplete-sequence carry buffer. Tokens can split a multibyte glyph
// across two callbacks; we append the trailing bytes here and prepend on the
// next flush so Kotlin only sees valid UTF-8.
static std::string g_utf8_buffer;

static inline bool is_all_ascii(const char * data, size_t len) {
    for (size_t i = 0; i < len; i++) {
        if ((unsigned char)data[i] >= 0x80 || data[i] == 0x00) return false;
    }
    return true;
}

// Strip invalid bytes and overlong encodings; carry incomplete trailing
// multi-byte sequences to g_utf8_buffer for the next call.
static std::string sanitize_utf8(const std::string & input) {
    if (g_utf8_buffer.empty() && is_all_ascii(input.data(), input.size())) {
        return input;
    }

    std::string out;
    out.reserve(input.size());
    size_t i = 0;
    size_t len = input.size();

    while (i < len) {
        unsigned char c = (unsigned char)input[i];

        if (c == 0x00) { i++; continue; }

        if (c < 0x80) {
            out += (char)c;
            i++;
        } else if ((c & 0xE0) == 0xC0) {
            if (i + 1 >= len) {
                g_utf8_buffer.assign(input, i, len - i);
                return out;
            }
            unsigned char c1 = (unsigned char)input[i + 1];
            if ((c1 & 0xC0) != 0x80 || c < 0xC2) { i++; continue; }
            out.append(input, i, 2);
            i += 2;
        } else if ((c & 0xF0) == 0xE0) {
            if (i + 2 >= len) {
                g_utf8_buffer.assign(input, i, len - i);
                return out;
            }
            unsigned char c1 = (unsigned char)input[i + 1];
            unsigned char c2 = (unsigned char)input[i + 2];
            if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80) { i++; continue; }
            uint32_t cp = ((c & 0x0F) << 12) | ((c1 & 0x3F) << 6) | (c2 & 0x3F);
            if (cp < 0x0800 || (cp >= 0xD800 && cp <= 0xDFFF)) { i++; continue; }
            out.append(input, i, 3);
            i += 3;
        } else if ((c & 0xF8) == 0xF0) {
            if (i + 3 >= len) {
                g_utf8_buffer.assign(input, i, len - i);
                return out;
            }
            unsigned char c1 = (unsigned char)input[i + 1];
            unsigned char c2 = (unsigned char)input[i + 2];
            unsigned char c3 = (unsigned char)input[i + 3];
            if ((c1 & 0xC0) != 0x80 || (c2 & 0xC0) != 0x80 || (c3 & 0xC0) != 0x80) { i++; continue; }
            uint32_t cp = ((c & 0x07) << 18) | ((c1 & 0x3F) << 12) |
                          ((c2 & 0x3F) << 6) | (c3 & 0x3F);
            if (cp < 0x10000 || cp > 0x10FFFF) { i++; continue; }
            out.append(input, i, 4);
            i += 4;
        } else {
            i++;
        }
    }
    return out;
}

// One-shot sanitization for non-streaming JNI strings. Saves & restores the
// streaming UTF-8 carry so a model-info call mid-generate doesn't corrupt it.
static jstring safe_new_string_utf(JNIEnv * env, const char * text) {
    if (!text || !text[0]) return env->NewStringUTF("");
    size_t len = strlen(text);
    if (is_all_ascii(text, len)) {
        jstring result = env->NewStringUTF(text);
        if (!result) { env->ExceptionClear(); return env->NewStringUTF("?"); }
        return result;
    }
    std::string saved = std::move(g_utf8_buffer);
    g_utf8_buffer.clear();
    std::string clean = sanitize_utf8(text);
    g_utf8_buffer.clear();
    if (!saved.empty()) g_utf8_buffer = std::move(saved);
    if (clean.empty()) return env->NewStringUTF("");
    jstring result = env->NewStringUTF(clean.c_str());
    if (!result) { env->ExceptionClear(); return env->NewStringUTF("?"); }
    return result;
}

// Token-batching threshold. Larger → fewer Binder/JNI calls but more latency
// before first visible token. 64 = direct in-process JNI, 256+ = AIDL service.
static size_t g_token_batch_threshold = 256;

// Reused jbyteArray for the zero-copy onTokenBytes path. Avoids allocating
// a fresh array every flush.
static jbyteArray g_token_byte_buf = nullptr;
static int        g_token_byte_cap = 0;

static void ensure_token_byte_buf(JNIEnv * env, int needed) {
    if (g_token_byte_buf && g_token_byte_cap >= needed) return;
    if (g_token_byte_buf) env->DeleteGlobalRef(g_token_byte_buf);
    int cap = std::max(needed, 4096);
    jbyteArray local = env->NewByteArray(cap);
    g_token_byte_buf = (jbyteArray)env->NewGlobalRef(local);
    env->DeleteLocalRef(local);
    g_token_byte_cap = cap;
}

struct token_batcher {
    std::string buf;
    JNIEnv *    env;
    jobject     callback;
    jmethodID   onToken;

    token_batcher(JNIEnv * e, jobject cb, jmethodID m)
        : env(e), callback(cb), onToken(m) { buf.reserve(256); }

    bool add(const char * text, size_t len) {
        buf.append(text, len);
        return buf.size() >= g_token_batch_threshold ? flush() : true;
    }
    bool add(const std::string & text) { return add(text.data(), text.size()); }

    bool flush() {
        if (buf.empty()) return true;

        std::string combined;
        if (!g_utf8_buffer.empty()) {
            combined = std::move(g_utf8_buffer);
            g_utf8_buffer.clear();
            combined += buf;
        } else {
            combined = std::move(buf);
        }
        buf.clear();

        std::string clean = sanitize_utf8(combined);
        if (clean.empty()) return true;

        if (g_onTokenBytes) {
            int len = (int)clean.size();
            ensure_token_byte_buf(env, len);
            env->SetByteArrayRegion(g_token_byte_buf, 0, len, (const jbyte *)clean.data());
            env->CallVoidMethod(callback, g_onTokenBytes, g_token_byte_buf, (jint)len);
            return !env->ExceptionCheck();
        }

        jstring jtoken = env->NewStringUTF(clean.c_str());
        if (!jtoken) {
            env->ExceptionClear();
            g_utf8_buffer.clear();
            return false;
        }
        env->CallVoidMethod(callback, onToken, jtoken);
        env->DeleteLocalRef(jtoken);
        return true;
    }
};

static std::vector<llama_token> tokenize_string(const std::string & text, bool add_special = true) {
    if (!g_state.model) return {};
    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    int n_tokens = text.size() + 256;
    std::vector<llama_token> tokens(n_tokens);
    int n = llama_tokenize(vocab, text.c_str(), text.size(),
                           tokens.data(), tokens.size(), add_special, true);
    if (n < 0) {
        tokens.resize(-n);
        n = llama_tokenize(vocab, text.c_str(), text.size(),
                           tokens.data(), tokens.size(), add_special, true);
    }
    tokens.resize(std::max(0, n));
    return tokens;
}

// ── Запрет восточноазиатских письменностей в выдаче ─────────────────────────
//
// Сейчас выключен переключателем kScriptBanEnabled: вместо запрета работает
// перевод в скобках (см. gloss_grammar). Список и маска собираются всё равно —
// маска нужна счётчику мест с иероглифами, а включение запрета остаётся делом
// одной строки. Описание ниже — о том, что запрет делает, когда включён.
//
// Что делает. Модель не может ВЫВЕСТИ ни одного знака из U+2E80–U+2FFF
// (ключи иероглифов, в том числе ключи Канси, — внешне те же иероглифы),
// U+3000–U+DFFF (иероглифы, кана, бопомофо, китайская пунктуация, хангыль, И),
// U+F900–U+FAFF (совместимые иероглифы), U+FF00–U+FFFF (широкие формы вроде
// «，» и полуширинная кана) и U+20000–U+3FFFF (редкие иероглифы за пределами
// основной плоскости). Модель под запретом ищет обход, и первым она нашла
// ключ Канси ⽣ (U+2F63) — двойник запрещённого 生; поэтому двойники входят в
// запрет наравне с оригиналами. Просьба в стене «отвечай по-русски» — мягкая, и
// модель, обученная на большом объёме китайского, её нарушает; здесь запрет
// жёсткий.
//
// Почему по байтам, а не по символам. У модели с байтовым словарём знак может
// собраться из нескольких токенов-обрывков, и проверка «в токене есть
// иероглиф» такой знак пропустила бы. Правило здесь: запрещён всякий токен, в
// байтах которого есть
//  - ведущий байт 0xE3–0xED — где угодно;
//  - 0xE2, за которым в том же токене идёт 0xBA–0xBF;
//  - 0xEF, за которым в том же токене идёт 0xA4–0xAB или 0xBC–0xBF;
//  - 0xF0, за которым в том же токене идёт 0xA0–0xBF;
//  - 0xE2, 0xEF или 0xF0 последним байтом токена (голый ведущий байт —
//    иначе второй байт пришёл бы из следующего токена мимо проверки).
// Любой запрещённый знак обязан вывести свой ведущий байт в каком-то токене
// вместе со вторым байтом либо голым в конце токена; все такие токены
// запрещены, значит, собрать знак не из чего. Ведущие байты не бывают
// продолжением UTF-8, поэтому правило не задевает чужих знаков по ошибке.
//
// Цена голых 0xE2 и 0xF0. У Qwen2.5 после этого запрета без пути остаются
// только редкие блоки на 0xE2 — шрифт Брайля, коптский, эфиопский, часть
// редкой математики и знаки-надстройки U+20C0–U+20FF — и редкие блоки второй
// плоскости на 0xF0 (не эмодзи: эмодзи собираются из целых токенов). Тире, «№»,
// многоточие, стрелки, галочки, ❤️ и обычные эмодзи проходят.
//
// Чего нельзя делать ради «полноты». Запретить все обрывки вообще: русская «ё»
// после пробела у Qwen2.5 собирается из двух обрывков (" \xd1" + "\x91"), и
// такой запрет её убил бы. По той же причине нельзя запрещать 0xE2 целиком
// (тире, «№», многоточие) и 0xD0/0xD1 (кириллица).
//
// Чего не умеет.
//  - Не делает ответ русским: английский, латиница, прочие письменности
//    проходят. Обещание — «иероглифов не пишет», не больше.
//  - Не трогает вход: китайский текст в запросе модель читает как раньше.
//  - Не убирает мысль, а перенаправляет её: на месте запрещённого слова модель
//    выберет следующий вариант, часто английское слово или корявую фразу.
//  - Привязан к словарю загруженной модели и собирается заново при каждой
//    загрузке; номера токенов от одной модели к другой не переносятся.
//
// Цена. Запрет стоит первым в цепочке сэмплера (common_sampler_init кладёт
// logit_bias перед top_k), и кандидаты приходят туда полным словарём по
// порядку номеров. На этом пути llama.cpp применяет его одним сложением на
// запрещённый токен — порядка десятков микросекунд на токен выдачи при
// сотне миллисекунд на прямой проход. Если кандидаты придут в другом виде
// (сэмплинг на ускорителе, запрет не первым в цепочке), llama.cpp перейдёт на
// перебор «кандидаты × запреты», а это на порядки дороже прямого прохода.
// Проверка — доля «сэмплер» в строке «Разбивка» отчёта хода.
//
// Самопроверка. После сборки русская проба прогоняется через токенизатор;
// если хоть один её токен попал под запрет, запрет не включается вовсе и
// состояние становится SCRIPT_BAN_SELFCHECK_FAILED — лучше иероглиф в ответе,
// чем вырезанная русская буква.
static constexpr int SCRIPT_BAN_NOT_BUILT       = 0;  // модели нет или сборка не шла
static constexpr int SCRIPT_BAN_ON              = 1;
static constexpr int SCRIPT_BAN_NOTHING_TO_BAN  = 2;  // в словаре таких токенов нет
static constexpr int SCRIPT_BAN_SELFCHECK_FAILED = 3;
static constexpr int SCRIPT_BAN_DISABLED        = 4;  // выключен переключателем kScriptBanEnabled

// Итог подключения накладки при последней загрузке модели (nativeGetAdapterState).
static constexpr int ADAPTER_NONE        = 0;  // не просили, или модели нет
static constexpr int ADAPTER_ON          = 1;  // подключена к контексту
static constexpr int ADAPTER_LOAD_FAILED = 2;  // llama.cpp файл не принял: не накладка, другая база, битый

static bool script_ban_bytes(const std::string & piece) {
    const size_t n = piece.size();
    for (size_t k = 0; k < n; ++k) {
        const unsigned char b = (unsigned char)piece[k];
        if (b >= 0xE3 && b <= 0xED) return true;
        if (b == 0xE2 || b == 0xEF || b == 0xF0) {
            if (k + 1 == n) return true;
            const unsigned char c = (unsigned char)piece[k + 1];
            if (b == 0xE2 && c >= 0xBA && c <= 0xBF) return true;
            if (b == 0xEF && ((c >= 0xA4 && c <= 0xAB) || (c >= 0xBC && c <= 0xBF))) return true;
            if (b == 0xF0 && c >= 0xA0 && c <= 0xBF) return true;
        }
    }
    return false;
}

static void clear_script_ban() {
    g_state.script_ban.clear();
    g_state.script_ban_mask.clear();
    g_state.script_ban_state = SCRIPT_BAN_NOT_BUILT;
    g_state.last_ban_hits = 0;
}

static void build_script_ban() {
    clear_script_ban();
    if (!g_state.model) return;
    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    const int n_vocab = llama_vocab_n_tokens(vocab);

    std::vector<uint8_t> mask((size_t)n_vocab, 0);
    std::vector<llama_logit_bias> ban;
    std::vector<char> buf(256);
    for (llama_token id = 0; id < n_vocab; ++id) {
        // special = false: служебные токены (<|im_end|> и т.п.) дают пустой
        // кусок и под запрет не попадают — конец ответа запрещать нельзя.
        int n = llama_token_to_piece(vocab, id, buf.data(), (int32_t)buf.size(), 0, false);
        if (n < 0) {
            buf.resize((size_t)(-n));
            n = llama_token_to_piece(vocab, id, buf.data(), (int32_t)buf.size(), 0, false);
        }
        if (n <= 0) continue;
        if (script_ban_bytes(std::string(buf.data(), (size_t)n))) {
            mask[(size_t)id] = 1;
            ban.push_back(llama_logit_bias{id, -INFINITY});
        }
    }

    if (ban.empty()) {
        g_state.script_ban_state = SCRIPT_BAN_NOTHING_TO_BAN;
        LOGI("Script ban: vocabulary has no East Asian tokens, nothing to ban");
        return;
    }

    // Проба держит то, что в русском ответе встречается и легко задевается:
    // «ё» после пробела (собирается из обрывков), кавычки-ёлочки, тире, «№»,
    // многоточие, стрелка, галочка (всё это — 0xE2), эмодзи с селектором вида
    // и обычные эмодзи (0xF0).
    static const char * kProbe =
        "Съешь же ещё этих мягких французских булок, да выпей чаю. "
        "Ёж, ёлка, «цитата» — №5… → ✓ ❤️ 🙂 👍 OK, 42%.";
    for (llama_token t : tokenize_string(kProbe, false)) {
        if (t >= 0 && t < n_vocab && mask[(size_t)t]) {
            g_state.script_ban_state = SCRIPT_BAN_SELFCHECK_FAILED;
            LOGE("Script ban DISABLED: probe token %d fell under the ban", (int)t);
            return;
        }
    }

    g_state.script_ban      = std::move(ban);
    g_state.script_ban_mask = std::move(mask);
    g_state.script_ban_state = SCRIPT_BAN_ON;
    LOGI("Script ban: %zu tokens", g_state.script_ban.size());
}

// Прибор к запрету: сколько раз за генерацию лучшим кандидатом модели был
// запрещённый токен. Смотрит сырые оценки модели ДО всех сэмплеров, поэтому
// вызывается перед common_sampler_sample.
//
// Чего не умеет. Считает только случаи, когда запрещённый токен стоял первым.
// На разговорной температуре мог бы разыграться и второй-третий кандидат —
// такие попытки сюда не попадают, так что число занижено, а не завышено.
// Ноль при включённом запрете значит «модель к иероглифам не тянулась», а не
// «запрет не работает»; сломанный запрет виден по состоянию, не по нулю.
static void count_script_ban_hit() {
    if (!kScriptBanEnabled) return;
    if (g_state.script_ban_mask.empty() || !g_state.ctx) return;
    const float * logits = llama_get_logits_ith(g_state.ctx, -1);
    if (!logits) return;
    const size_t n = g_state.script_ban_mask.size();
    size_t best = 0;
    for (size_t i = 1; i < n; ++i) {
        if (logits[i] > logits[best]) best = i;
    }
    if (g_state.script_ban_mask[best]) ++g_state.last_ban_hits;
}

// ── Перевод иероглифов в скобках ────────────────────────────────────────────
//
// Что делает. В разговоре модель вольна написать иероглифы, но сразу за
// куском иероглифов обязана дать русский перевод в скобках:
// «生理性别 (биологический пол)». Форму задаёт грамматика llama.cpp; слова
// перевода пишет сама модель — с китайского на русский она переводит хорошо,
// это её сильное направление. Случайная вставка становится читаемой, а
// заказанный китайский («как это по-китайски?») остаётся цел.
//
// Почему грамматика, а не второй вызов модели после ответа. Модель одна на
// разговор, судью и цикл; любой чужой вызов вытесняет из движка состояние
// разговора, и следующий ход обсчитывал бы ленту заново. Здесь перевод пишется
// внутри того же ответа, и в движке лежит ровно тот текст, что на экране.
//
// Как работает правило. Текст — это обычные знаки либо кусок иероглифов, за
// которым идут: до трёх закрывающих знаков (кавычка, точка, запятая и т.п. —
// без них модель, желая закрыть кавычку, вынуждена продолжать иероглифами и
// городит мусор), необязательный пробел, «(», от 1 до 80 знаков перевода и
// «)». Перевод — только кириллица, цифры, пробел и знаки препинания: латиница
// в скобках запрещена, иначе модель кладёт туда пиньинь вместо перевода. Пока
// кусок иероглифов не закрыт переводом, закончить ответ нельзя. llama.cpp сначала выбирает токен обычным
// путём и только если он нарушает правило, выбирает заново с правилом по
// всему словарю — это происходит раз на кусок иероглифов; цена этого выбора
// видна в доле «сэмплер» строки «Разбивка» отчёта хода.
//
// Диапазоны — те же, что у запрета (build_script_ban): ключи иероглифов
// U+2E80–U+2FFF (двойники вроде ⽣), U+3000–U+9FFF (иероглифы, кана,
// бопомофо, китайская пунктуация), хангыль U+AC00–U+D7AF, совместимые
// иероглифы U+F900–U+FAFF, редкие иероглифы U+20000–U+3FFFF. Широкие формы
// U+FF00–U+FFEF («，», «：») сюда не входят: смысла в них нет, и переводить их
// незачем.
//
// Чего не умеет.
//  - Правильность перевода не проверяет: что модель написала в скобках, то и
//    будет.
//  - Латинское слово в переводе («ДНК» пройдёт, «DNA» — нет) невозможно; это
//    цена запрета пиньиня.
//  - Абзац по-китайски в 80 знаков перевода не уложится — скобка закроется на
//    пределе, недосказанной.
//  - Только для разговора: судье и циклу скобка сломала бы ответ (цифры, код),
//    поэтому правило включает вызывающий (nativeSetConversationGloss).
//  - Если правило не разбирается llama.cpp, перевод выключается целиком, и
//    иероглифы идут без перевода; это состояние GLOSS_BROKEN, оно выводится
//    на экран.
#define GLOSS_CJK_RANGES "\\u2E80-\\u2FFF\\u3000-\\u9FFF\\uAC00-\\uD7AF\\uF900-\\uFAFF\\U00020000-\\U0003FFFF"
static const char * gloss_grammar() {
    return
        "root  ::= ( plain | span )*\n"
        "span  ::= cjk+ close? \" \"? \"(\" gloss \")\"\n"
        "close ::= [\"'\u00BB\u201D\u2019.,!?:;]{1,3}\n"
        "plain ::= [^" GLOSS_CJK_RANGES "]\n"
        "cjk   ::= [" GLOSS_CJK_RANGES "]\n"
        "gloss ::= [\u0400-\u04FF0-9 ,.:;!?\u00AB\u00BB\"'\u2013\u2014-]{1,80}\n";
}
#undef GLOSS_CJK_RANGES

// Разбирается ли правило этой версией llama.cpp. Вызывается при загрузке
// модели: разбору нужен словарь.
static void check_gloss_grammar() {
    g_state.gloss_grammar_ok = false;
    if (!g_state.model) return;
    llama_sampler * probe = llama_sampler_init_grammar(
        llama_model_get_vocab(g_state.model), gloss_grammar(), "root");
    if (probe) {
        g_state.gloss_grammar_ok = true;
        llama_sampler_free(probe);
    } else {
        LOGE("Gloss grammar failed to parse; translation in brackets disabled");
    }
}

// Прибор к переводу: сколько мест с иероглифами было в ответе. Место — это
// токен из маски иероглифов (см. build_script_ban), перед которым стоял токен
// не из неё.
//
// Чего не умеет. Знак, собранный из обрывков, может разорвать место на два
// (обрывок-продолжение в маску не входит), так что число может быть завышено
// на единицы. Для прибора важна не точность, а «ноль или не ноль». Если маска
// не собралась (самопроверка запрета), счётчик молчит.
static void count_gloss_span(llama_token id) {
    const auto & mask = g_state.script_ban_mask;
    const bool cjk = id >= 0 && (size_t)id < mask.size() && mask[(size_t)id];
    if (cjk && !g_state.last_token_cjk) ++g_state.last_gloss_spans;
    g_state.last_token_cjk = cjk;
}

// Reusable batches: one sized to n_batch for prompt eval, one of size 1 for
// the autoregressive generation loop. Avoids per-call alloc/free.
static llama_batch g_prompt_batch     = {};
static int         g_prompt_batch_cap = 0;
static llama_batch g_single_batch     = {};
static bool        g_single_batch_init = false;

static llama_batch & get_single_batch() {
    if (!g_single_batch_init) {
        g_single_batch      = llama_batch_init(1, 0, 1);
        g_single_batch_init = true;
    }
    return g_single_batch;
}

typedef void (*eval_progress_fn)(float progress, void * user_data);

static bool eval_tokens(const std::vector<llama_token> & tokens, int & n_past,
                         eval_progress_fn progress = nullptr, void * progress_data = nullptr) {
    if (tokens.empty()) return true;

    const int n_batch = llama_n_batch(g_state.ctx);

    if (g_prompt_batch_cap < n_batch) {
        if (g_prompt_batch_cap > 0) llama_batch_free(g_prompt_batch);
        g_prompt_batch     = llama_batch_init(n_batch, 0, 1);
        g_prompt_batch_cap = n_batch;
    }

    int total = (int)tokens.size();
    for (size_t i = 0; i < tokens.size(); i += n_batch) {
        int n_eval = std::min((int)(tokens.size() - i), n_batch);

        common_batch_clear(g_prompt_batch);
        for (int j = 0; j < n_eval; j++) {
            common_batch_add(g_prompt_batch, tokens[i + j], n_past + j, {0}, false);
        }
        g_prompt_batch.logits[g_prompt_batch.n_tokens - 1] = true;

        if (llama_decode(g_state.ctx, g_prompt_batch) != 0) {
            LOGE("Failed to decode batch at position %d", n_past);
            return false;
        }

        n_past += n_eval;

        if (progress) progress((float)(i + n_eval) / (float)total, progress_data);

        if (g_state.cancel_flag.load()) {
            LOGI("Prompt evaluation cancelled at %d/%d tokens", n_past, total);
            return false;
        }
    }
    return true;
}

struct jni_progress_ctx {
    JNIEnv * env;
    jobject  callback;
};

static void jni_eval_progress(float progress, void * user_data) {
    auto * ctx = (jni_progress_ctx *)user_data;
    if (g_onProgress && ctx->env && ctx->callback) {
        ctx->env->CallVoidMethod(ctx->callback, g_onProgress, progress);
    }
}

static int find_common_prefix(const std::vector<llama_token> & a, const std::vector<llama_token> & b) {
    int n = std::min((int)a.size(), (int)b.size());
    for (int i = 0; i < n; i++) if (a[i] != b[i]) return i;
    return n;
}

// Сколько начала запроса можно взять из уже обсчитанного, не обсчитывая заново.
//
// Не больше длины запроса минус один. Выдача начинается с оценок модели после
// ПОСЛЕДНЕГО токена запроса, а оценки у движка лежат от последнего обсчёта.
// Если запрос целиком лежит внутри обсчитанного (тот же запрос повторён после
// «Убрать ход», поднятая точка знает больше ленты), обсчитывать нечего, и
// оценки остались от конца прошлого ответа — после него модель ставит конец
// ответа, и выдача пустая. Один токен, обсчитанный заново, даёт свежие оценки
// ровно в нужном месте; цена — один токен.
static int reusable_prefix(const std::vector<llama_token> & prev, const std::vector<llama_token> & tokens) {
    int n = find_common_prefix(prev, tokens);
    return std::max(0, std::min(n, (int)tokens.size() - 1));
}

/*
 * СНИМОК ЛЕНТЫ — только у моделей с Mamba-слоями. Обсчитанное к середине им
 * не вернуть (см. «Переиспользование обсчитанного» в
 * nativeGenerateStreamMultiTurn), а лента меняется не только в конце:
 * вспоминание хода уходит из ленты на следующем ходе
 * (ConversationJournal.messagesFor). Без снимка каждый ход досчитывает всю
 * ленту от стены.
 *
 * Поэтому при обсчёте хода состояние снимается на границе — после стены и
 * прошлых ходов, до сообщений этого хода; сколько сообщений до границы,
 * приходит заданием (nativeSetStableMessages). На следующем ходе начало
 * запроса до этой границы то же, снимок поднимается, и досчитываются только
 * прошлый ход и новое.
 *
 * Снимок живёт в памяти процесса. На диск его пишет точка разговора: у такой
 * модели nativeStateSaveToFile пишет снимок вместо полного состояния, а
 * nativeStateLoadFromFile поднимает его. Полное состояние после ответа ей
 * бесполезно: следующий ход расходится с ним раньше конца, а откатить его
 * нельзя.
 *
 * ВЕРНОСТЬ. Снимок поднимается, только если его токены — начало нового
 * запроса токен в токен. Задание с неверным числом сообщений стоит скорости, а
 * не ответа. Подъём снимка даёт те же числа на выходе модели, что и полный
 * пересчёт, — сверено на стенде побайтно.
 *
 * ЦЕНА — ПАМЯТЬ. Размер — постоянная часть (сводка Mamba-слоёв) плюс часть на
 * каждый токен до границы; у Falcon-H1 7B около 140 МБ и 23 КБ на токен
 * (замер стенда, не телефона). Снимок один: новый заменяет прежний, и прежний
 * освобождается раньше, чем выделяется новый.
 *
 * ЧЕГО НЕ УМЕЕТ. Снимок один на процесс: ход без задания (судья) его не
 * трогает, но и своего не получает; ход с заданием — экрана или чата
 * телеграма — заменяет прежний, и чей он сейчас, помнит приложение
 * (LlmEngine, ChatPoint), а не движок. Повтор хода (замена ответа)
 * поднимает снимок и досчитывает весь свой ход, а не только ответ. У модели
 * без Mamba-слоёв не нужен и не снимается: ей хватает отката к совпавшему
 * началу.
 */
static void ribbon_snap_drop() {
    std::vector<uint8_t>().swap(g_state.ribbon_snap);
    g_state.ribbon_snap_tokens.clear();
}

// Снять состояние (последовательность 0) как снимок ленты: контекст обсчитан
// ровно до конца tokens. Под замком генерации.
static bool ribbon_snap_take(const std::vector<llama_token> & tokens, std::string & why) {
    ribbon_snap_drop();
    try {
        const size_t size = llama_state_seq_get_size(g_state.ctx, 0);
        if (size == 0) { why = "движок отдал пустое состояние"; return false; }
        g_state.ribbon_snap.resize(size);
        const size_t got = llama_state_seq_get_data(g_state.ctx, g_state.ribbon_snap.data(), size, 0);
        if (got == 0) { ribbon_snap_drop(); why = "движок не отдал состояние"; return false; }
        g_state.ribbon_snap.resize(got);
    } catch (const std::bad_alloc &) {
        ribbon_snap_drop();
        why = "не хватило памяти";
        return false;
    }
    g_state.ribbon_snap_tokens = tokens;
    return true;
}

// Поднять снимок ленты в контекст. Под замком генерации. При отказе контекст
// пуст, а снимок выброшен: движок его не принял и не примет.
static bool ribbon_snap_put() {
    llama_memory_t mem = llama_get_memory(g_state.ctx);
    llama_memory_clear(mem, true);
    const size_t set = llama_state_seq_set_data(g_state.ctx, g_state.ribbon_snap.data(), g_state.ribbon_snap.size(), 0);
    if (set == 0) {
        llama_memory_clear(mem, true);
        g_state.n_past = 0;
        g_state.prev_prompt_tokens.clear();
        ribbon_snap_drop();
        return false;
    }
    g_state.n_past = (int)g_state.ribbon_snap_tokens.size();
    g_state.prev_prompt_tokens = g_state.ribbon_snap_tokens;
    return true;
}

// Файл снимка ленты: «URS1», число токенов (uint32), токены, число байт
// (uint64), байты состояния. Свой формат, а не llama_state_seq_save_file:
// снимок лежит в памяти, а не в контексте. Модель файл не проверяет — папка
// точки названа отпечатком загрузки (LlmEngine.checkpointFile).
static const char RIBBON_SNAP_MAGIC[4] = {'U', 'R', 'S', '1'};

static bool ribbon_snap_write(const char * path) {
    FILE * f = fopen(path, "wb");
    if (!f) return false;
    const uint32_t n_tok = (uint32_t)g_state.ribbon_snap_tokens.size();
    const uint64_t n_bytes = (uint64_t)g_state.ribbon_snap.size();
    bool ok = fwrite(RIBBON_SNAP_MAGIC, 1, 4, f) == 4
        && fwrite(&n_tok, sizeof(n_tok), 1, f) == 1
        && fwrite(g_state.ribbon_snap_tokens.data(), sizeof(llama_token), n_tok, f) == n_tok
        && fwrite(&n_bytes, sizeof(n_bytes), 1, f) == 1
        && fwrite(g_state.ribbon_snap.data(), 1, n_bytes, f) == n_bytes;
    ok = (fclose(f) == 0) && ok;
    return ok;
}

static bool ribbon_snap_read(const char * path, std::string & why) {
    FILE * f = fopen(path, "rb");
    if (!f) { why = "файла нет"; return false; }
    char magic[4] = {0};
    uint32_t n_tok = 0;
    uint64_t n_bytes = 0;
    bool ok = fread(magic, 1, 4, f) == 4 && std::equal(magic, magic + 4, RIBBON_SNAP_MAGIC);
    if (!ok) why = "файл не снимок ленты (точка от прежней версии)";
    if (ok) {
        ok = fread(&n_tok, sizeof(n_tok), 1, f) == 1 && n_tok > 0 && n_tok < llama_n_ctx(g_state.ctx);
        if (!ok) why = "в файле неверное число токенов";
    }
    std::vector<llama_token> tokens;
    std::vector<uint8_t> data;
    try {
        if (ok) {
            tokens.resize(n_tok);
            ok = fread(tokens.data(), sizeof(llama_token), n_tok, f) == n_tok
                && fread(&n_bytes, sizeof(n_bytes), 1, f) == 1 && n_bytes > 0;
            if (!ok) why = "файл оборван";
        }
        if (ok) {
            data.resize(n_bytes);
            ok = fread(data.data(), 1, n_bytes, f) == n_bytes;
            if (!ok) why = "файл оборван";
        }
    } catch (const std::bad_alloc &) {
        ok = false;
        why = "не хватило памяти";
    }
    fclose(f);
    if (!ok) return false;
    ribbon_snap_drop();
    g_state.ribbon_snap.swap(data);
    g_state.ribbon_snap_tokens.swap(tokens);
    return true;
}

// 0 = fits, -1 = prompt alone overflows the context window (fatal).
static int check_prompt_fits(int n_prompt_tokens, int max_gen_tokens) {
    if (!g_state.ctx) return -1;
    int n_ctx = (int)llama_n_ctx(g_state.ctx);
    if (n_prompt_tokens >= n_ctx) {
        LOGE("Prompt (%d tokens) exceeds context window (%d)", n_prompt_tokens, n_ctx);
        return -1;
    }
    if (n_prompt_tokens + max_gen_tokens > n_ctx) {
        LOGW("Prompt (%d) + max_tokens (%d) exceeds n_ctx (%d), may need context shift",
             n_prompt_tokens, max_gen_tokens, n_ctx);
    }
    return 0;
}

// Drops the older half of non-system tokens, shifting tail positions down.
// When the StreamingLLM policy is active, defers to kv_evict_streaming.
static bool try_context_shift() {
    if (!g_state.ctx) return false;

    if (g_state.kv_n_window > 0) {
        kv_evict_streaming();
        return g_state.n_past < (int)llama_n_ctx(g_state.ctx) - 1;
    }

    llama_memory_t mem = llama_get_memory(g_state.ctx);
    if (!mem || !llama_memory_can_shift(mem)) {
        LOGW("Context shift not supported by memory backend");
        return false;
    }

    int n_keep    = std::max(g_state.n_system_tokens, 4);
    int n_discard = (g_state.n_past - n_keep) / 2;
    if (n_discard <= 0) return false;

    llama_memory_seq_rm(mem, 0, n_keep, n_keep + n_discard);
    llama_memory_seq_add(mem, 0, n_keep + n_discard, g_state.n_past, -n_discard);

    g_state.n_past -= n_discard;
    g_state.prev_prompt_tokens.clear();
    LOGI("Context shift: n_past -> %d (kept %d sys, dropped %d)",
         g_state.n_past, n_keep, n_discard);
    return true;
}

// Keep [0, n_sink) and the tail [n_past-n_window, n_past); evict the middle.
static void kv_evict_streaming() {
    if (!g_state.ctx || g_state.kv_n_window <= 0) return;
    int n_past   = g_state.n_past;
    int n_sink   = g_state.kv_n_sink;
    int n_window = g_state.kv_n_window;
    if (n_past <= n_sink + n_window) return;

    llama_memory_t mem = llama_get_memory(g_state.ctx);
    if (!mem) return;

    int evict_end = n_past - n_window;
    llama_memory_seq_rm(mem, 0, n_sink, evict_end);
    llama_memory_seq_add(mem, 0, evict_end, n_past, -(evict_end - n_sink));
    g_state.n_past = n_sink + n_window;
    g_state.prev_prompt_tokens.clear();
    LOGI("KV evict: n_past %d -> %d (sink=%d window=%d)",
         n_past, g_state.n_past, n_sink, n_window);
}

static float get_context_usage() {
    if (!g_state.ctx) return 0.0f;
    int n_ctx = (int)llama_n_ctx(g_state.ctx);
    if (n_ctx <= 0) return 0.0f;
    return (float)g_state.n_past / (float)n_ctx;
}

// FNV-1a 64-bit — used purely as a stable filename for the disk-backed prompt
// cache; not security-sensitive.
static std::string hash_string(const std::string & s) {
    uint64_t h = 14695981039346656037ULL;
    for (char c : s) {
        h ^= (uint64_t)(unsigned char)c;
        h *= 1099511628211ULL;
    }
    char buf[17];
    snprintf(buf, sizeof(buf), "%016llx", (unsigned long long)h);
    return buf;
}

static bool try_restore_prompt_cache(const std::string & system_prompt,
                                      const std::vector<llama_token> & /*sys_tokens*/) {
    if (g_state.prompt_cache_dir.empty() || system_prompt.empty()) return false;
    std::string cache_path = g_state.prompt_cache_dir + "/prompt_" + hash_string(system_prompt) + ".cache";

    FILE * f = fopen(cache_path.c_str(), "r");
    if (!f) return false;
    fclose(f);

    size_t n_token_count = 0;
    std::vector<llama_token> cache_tokens(llama_n_ctx(g_state.ctx));
    bool ok = llama_state_load_file(g_state.ctx, cache_path.c_str(),
                                     cache_tokens.data(), cache_tokens.size(), &n_token_count);
    if (ok && (int)n_token_count > 0) {
        g_state.n_past = (int)n_token_count;
        g_state.prev_prompt_tokens.assign(cache_tokens.begin(), cache_tokens.begin() + n_token_count);
        LOGI("Prompt cache restored: %zu tokens", n_token_count);
        return true;
    }
    LOGW("Prompt cache file exists but failed to load: %s", cache_path.c_str());
    return false;
}

static bool save_prompt_cache(const std::string & system_prompt,
                               const std::vector<llama_token> & tokens, int n_tokens) {
    if (g_state.prompt_cache_dir.empty() || system_prompt.empty()) return false;
    std::string cache_path = g_state.prompt_cache_dir + "/prompt_" + hash_string(system_prompt) + ".cache";
    if (!llama_state_save_file(g_state.ctx, cache_path.c_str(), tokens.data(), n_tokens)) {
        LOGW("Failed to save prompt cache to %s", cache_path.c_str());
        return false;
    }
    return true;
}

// Прогресс обсчёта, разбитого на части: каждая часть сообщает свою долю 0…1,
// наружу уходит доля всего запроса.
struct scaled_progress_ctx {
    eval_progress_fn fn;
    void *           data;
    float            base;
    float            span;
};

static void scaled_progress(float progress, void * user_data) {
    auto * s = (scaled_progress_ctx *)user_data;
    if (s->fn) s->fn(s->base + progress * s->span, s->data);
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLoadModel(
        JNIEnv * env, jobject,
        jstring jpath, jint nCtx, jint nThreads, jint nBatch,
        jboolean flashAttn, jboolean useMmap, jboolean useMlock,
        jstring jCacheTypeK, jstring jCacheTypeV,
        jboolean opOffload) {

    ensure_backend_init();
    if (cpu_refuses_load("ModelLoad")) return JNI_FALSE;

    {
        const char * peek = env->GetStringUTFChars(jpath, nullptr);
        char detail[512];
        snprintf(detail, sizeof(detail),
            "path=%s ctx=%d threads=%d batch=%d flash=%d mmap=%d mlock=%d",
            peek ? peek : "<null>", (int)nCtx, (int)nThreads, (int)nBatch,
            (int)flashAttn, (int)useMmap, (int)useMlock);
        tn_error_set_op("loadModel", detail);
        if (peek) env->ReleaseStringUTFChars(jpath, peek);
    }

    std::lock_guard<std::mutex> lock(g_state.gen_mutex);

    if (g_state.sampler) { common_sampler_free(g_state.sampler); g_state.sampler = nullptr; }
    if (g_state.ctx)     { llama_detach_threadpool(g_state.ctx); llama_free(g_state.ctx); g_state.ctx = nullptr; }
    if (g_state.threadpool)       { ggml_threadpool_free(g_state.threadpool);       g_state.threadpool = nullptr; }
    if (g_state.threadpool_batch) { ggml_threadpool_free(g_state.threadpool_batch); g_state.threadpool_batch = nullptr; }
    if (g_state.model)   { llama_model_free(g_state.model); g_state.model = nullptr; }
    // Прежняя накладка ушла вместе с моделью. Заказ на новую разовый: забираем
    // его здесь и закрываем при любом выходе, удачном или нет.
    g_state.adapter = nullptr;
    g_state.adapter_state = ADAPTER_NONE;
    struct owned_fd_t {
        int fd;
        ~owned_fd_t() { if (fd >= 0) close(fd); }
    } adapter_fd{g_state.adapter_fd};
    g_state.adapter_fd = -1;
    g_state.chat_templates.reset();
    g_chat_templates_tried = false;
    g_state.n_past = 0;
    g_state.prev_prompt_tokens.clear();
    g_state.n_system_tokens = 0;
    ribbon_snap_drop();

    // Copy JNI strings before any early returns — the error-path snprintf below
    // reads cacheK_s/cacheV_s, which the original code freed too early.
    std::string path_s, cacheK_s, cacheV_s;
    {
        const char * path = env->GetStringUTFChars(jpath,       nullptr);
        const char * ck   = env->GetStringUTFChars(jCacheTypeK, nullptr);
        const char * cv   = env->GetStringUTFChars(jCacheTypeV, nullptr);
        if (path) path_s   = path;
        if (ck)   cacheK_s = ck;
        if (cv)   cacheV_s = cv;
        if (path) env->ReleaseStringUTFChars(jpath,       path);
        if (ck)   env->ReleaseStringUTFChars(jCacheTypeK, ck);
        if (cv)   env->ReleaseStringUTFChars(jCacheTypeV, cv);
    }

    LOGI("Loading model: %s (ctx=%d threads=%d batch=%d flash=%d mmap=%d mlock=%d)",
         path_s.c_str(), nCtx, nThreads, nBatch, flashAttn, useMmap, useMlock);

    auto mparams = llama_model_default_params();
    mparams.use_mmap  = (bool)useMmap;
    mparams.use_mlock = (bool)useMlock;
    g_state.use_mmap  = mparams.use_mmap;
    g_state.use_mlock = mparams.use_mlock;

    // Default n_gpu_layers is -1 (= all layers offloaded). On a UMA SoC like
    // Adreno 810 that's the wrong trade-off: weight-on-GPU forces every op
    // through Vulkan including single-token decode, which destroys tok/s.
    // We keep all layer weights on CPU and rely on op_offload (below) to
    // route only the *large* ops to GPU per-tensor.
    mparams.n_gpu_layers = 0;

    g_state.model = llama_model_load_from_file(path_s.c_str(), mparams);
    if (!g_state.model) {
        tn_error_set_last(TN_ERR_MODEL_LOAD, "ModelLoad",
            "llama_model_load_from_file returned null. Likely causes: corrupt or non-GGUF file, unsupported architecture, or out of memory.");
        return JNI_FALSE;
    }

    // Накладку llama.cpp принимает только ДО создания контекста. Отказ не
    // роняет загрузку: модель работает голой, а отказ виден вызывающему через
    // nativeGetAdapterState — иначе кривой файл накладки оставлял бы агента
    // совсем без модели.
    if (adapter_fd.fd >= 0) {
        char apath[64];
        snprintf(apath, sizeof(apath), "/proc/self/fd/%d", adapter_fd.fd);
        g_state.adapter = llama_adapter_lora_init(g_state.model, apath);
        g_state.adapter_state = g_state.adapter ? ADAPTER_ON : ADAPTER_LOAD_FAILED;
        if (g_state.adapter) LOGI("LoRA adapter loaded");
        else LOGE("LoRA adapter rejected by llama.cpp — model runs without it");
    }

    auto cparams = llama_context_default_params();
    cparams.n_ctx = nCtx > 0 ? nCtx : 4096;

    {
        tn_thread_config cfg = tn_thread_config_for_mode((tn_thread_mode)g_state.thread_mode);
        if (nThreads > 0) {
            cparams.n_threads       = nThreads;
            cparams.n_threads_batch = nThreads;
        } else {
            cparams.n_threads       = cfg.n_threads_generation;
            cparams.n_threads_batch = cfg.n_threads_batch;
        }
        cparams.n_batch = nBatch > 0 ? nBatch : cfg.n_batch;
    }
    // Физическая пачка (ubatch): сколько токенов движок пропускает через
    // модель за один проход. Рабочий буфер обсчёта резервируется под худший
    // случай — оценку каждого слова словаря для каждого токена пачки
    // (токенов × размер словаря × 4 байта), так что его размер растёт с
    // пачкой линейно: у словаря на ~152 тыс. слов это ~0,6 МБ на токен.
    // 256 вместо умолчания библиотеки (512) — объявленное число, не
    // подобранное: вдвое меньше буфер ценой, возможно, более медленного
    // обсчёта запроса. Логическая пачка (n_batch) не меняется — движок сам
    // режет её на физические.
    cparams.n_ubatch = 256;

    if (flashAttn) cparams.flash_attn_type = LLAMA_FLASH_ATTN_TYPE_ENABLED;

    // Auto-promote KV cache type for sub-1B models. The default "q8_0" is a
    // reasonable choice for 3B+ where saving ~50% of KV memory is worth the
    // per-attention-op dequant cost. For <1.2B models the absolute KV size
    // is already small (tens of MB) and the dequant tax becomes the dominant
    // attention cost — F16 KV is measurably faster on the same model and
    // ARM CPU. We only promote when the caller passed q8_0 (the default);
    // an explicit user choice (e.g. q4_0 to fit a 7B on 8 GB) is respected.
    const uint64_t n_params = llama_model_n_params(g_state.model);
    auto auto_kv = [&](const std::string & s) -> std::string {
        if (s == "q8_0" && n_params > 0 && n_params < 1200000000ULL) return "f16";
        return s;
    };
    std::string eff_k = auto_kv(cacheK_s);
    std::string eff_v = auto_kv(cacheV_s);
    if (eff_k != cacheK_s || eff_v != cacheV_s) {
        LOGI("KV cache auto-promote (n_params=%.2fB): %s/%s -> %s/%s",
             (double)n_params / 1e9,
             cacheK_s.c_str(), cacheV_s.c_str(), eff_k.c_str(), eff_v.c_str());
    }
    cparams.type_k = cache_type_from_string(eff_k);
    cparams.type_v = cache_type_from_string(eff_v);

    // Per-op CPU/GPU routing. When true and a non-CPU backend (Vulkan, etc.)
    // is registered with ggml, large ops (batch ≥ 32 by default) get offloaded
    // to GPU while single-token decode stays on CPU. No layer weights are
    // moved — purely a compute-side hint. See VLM.md "Per-op routing" for the
    // trade-off discussion. Override the threshold via GGML_OP_OFFLOAD_MIN_BATCH.
    cparams.op_offload = (bool)opOffload;
    g_state.output_cpu = !cparams.op_offload;
    if (cparams.op_offload) {
        LOGI("op_offload: enabled — large ops will be routed to GPU when available");
    }

    // Три последовательности одного общего кэша — для склейки готовых записей
    // (см. record_splice.h). Общий кэш (kv_unified) окно между ними не делит:
    // одна и та же ячейка стены принадлежит и разговору, и стене, и памяти это
    // не прибавляет. Моделям с Mamba-слоями — одна последовательность, как
    // прежде: склейка им не включается, а их состояние на каждую
    // последовательность своё.
    g_state.tail_cut_ok = !llama_model_is_recurrent(g_state.model) && !llama_model_is_hybrid(g_state.model);
    g_state.splice_ready = g_state.tail_cut_ok;
    if (g_state.splice_ready) {
        cparams.n_seq_max  = record_splice::SEQ_COUNT;
        cparams.kv_unified = true;
    }

    // Обратный вызов чтения состояния (state_read.h). Невзведённый он на каждый
    // узел графа отвечает «не нужен», и обсчёт идёт одним куском, как без него.
    cparams.cb_eval           = state_read::callback;
    cparams.cb_eval_user_data = &g_state.read_hook;

    g_state.ctx = llama_init_from_model(g_state.model, cparams);
    if (!g_state.ctx) {
        char msg[256];
        snprintf(msg, sizeof(msg),
            "llama_init_from_model failed (n_ctx=%d, type_k=%s, type_v=%s). "
            "Likely out of memory — try reducing Context Size or KV cache type.",
            (int)cparams.n_ctx,
            cacheK_s.empty() ? "?" : cacheK_s.c_str(),
            cacheV_s.empty() ? "?" : cacheV_s.c_str());
        tn_error_set_last(TN_ERR_OOM, "ContextAlloc", msg);
        llama_model_free(g_state.model);
        g_state.model = nullptr;
        g_state.adapter = nullptr;
        g_state.adapter_state = ADAPTER_NONE;
        return JNI_FALSE;
    }

    if (g_state.adapter) {
        float scale = 1.0f;
        llama_set_adapters_lora(g_state.ctx, &g_state.adapter, 1, &scale);
    }

    // Each of these can throw — and uncaught C++ exceptions in this .so
    // unwind through libpdfium's static libunwind (mismatched ABI), which is
    // observed to crash with SIGBUS instead of cleanly propagating. Catch
    // here, log which step failed, and either continue with degraded state
    // or fail the load with a usable error message.
    LOGI("post-ctx: applying thread mode...");
    try {
        apply_thread_mode(g_state.thread_mode);
    } catch (const std::exception & e) {
        LOGE("apply_thread_mode threw: %s — continuing with default ggml pool", e.what());
    } catch (...) {
        LOGE("apply_thread_mode threw unknown exception — continuing with default ggml pool");
    }

    // Chat template init is DEFERRED to first generate call (see ensure_chat_templates
    // in apply_chat_template). Reason: this lib statically links pdfium, which ships
    // its own libcxx/libunwind. When minja (the Jinja parser inside common_chat_
    // templates_init) throws on a tricky template — Llama-3.2 with custom_tools is
    // one observed offender — the unwinder finds pdfium's tables instead of ours
    // and corrupts PC mid-stack-walk → SIGBUS instead of clean exception propagation.
    // try/catch can't help when the unwinder itself is broken.
    //
    // Lazy init means: the load completes successfully, and if the template parse
    // does throw later, the calling thread (a worker, not the load thread) crashes
    // there — not during model load, where it bricks the whole UX. The bare-prompt
    // fallback at apply_chat_template:489-501 keeps generation working with a
    // simple "User:/Assistant:" formatter when chat_templates stays null.
    g_state.chat_templates.reset();
    g_chat_templates_tried = false;
    LOGI("post-ctx: chat templates DEFERRED to first generate call");

    // Номера токенов в logit_bias принадлежат словарю ПРЕЖНЕЙ модели; на новой
    // они молча запретили бы или подтолкнули чужие токены. Вызывающий, которому
    // нужен свой logit_bias, присылает его заново после загрузки.
    g_state.sampling_params.logit_bias.clear();
    LOGI("post-ctx: building script ban...");
    try {
        build_script_ban();
    } catch (const std::exception & e) {
        clear_script_ban();
        LOGE("build_script_ban threw: %s", e.what());
    } catch (...) {
        clear_script_ban();
        LOGE("build_script_ban threw unknown exception");
    }

    check_gloss_grammar();

    LOGI("post-ctx: building sampler...");
    try {
        rebuild_sampler();
    } catch (const std::exception & e) {
        LOGE("rebuild_sampler threw: %s", e.what());
    } catch (...) {
        LOGE("rebuild_sampler threw unknown exception");
    }

    // Warm-up: single-token decode to fault-in hot weight pages so the first
    // real query doesn't pay the page-fault tax in TTFT. This is the first
    // exercise of the freshly-attached threadpool, so it's also the most
    // likely place for a threadpool/affinity issue to manifest. Wrap it.
    LOGI("post-ctx: warm-up decode...");
    try {
        const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
        llama_token bos = llama_vocab_bos(vocab);
        if (bos != LLAMA_TOKEN_NULL) {
            llama_batch & sb = get_single_batch();
            common_batch_clear(sb);
            common_batch_add(sb, bos, 0, {0}, true);
            if (llama_decode(g_state.ctx, sb) != 0) {
                LOGW("Warm-up llama_decode returned non-zero — skipping page fault-in");
            }
            llama_memory_clear(llama_get_memory(g_state.ctx), true);
        }
    } catch (const std::exception & e) {
        LOGE("Warm-up decode threw: %s — continuing (warm-up is not load-critical)", e.what());
    } catch (...) {
        LOGE("Warm-up decode threw unknown exception — continuing");
    }

    // Потоки — фактические, после режима (apply_thread_mode), а не заданные
    // при загрузке: режим их перезаписывает, и заданное здесь врало бы.
    LOGI("Model loaded (ctx=%d threads_gen=%d threads_batch=%d batch=%d ubatch=%d mode=%d)",
         (int)llama_n_ctx(g_state.ctx), (int)llama_n_threads(g_state.ctx),
         (int)llama_n_threads_batch(g_state.ctx), cparams.n_batch,
         (int)llama_n_ubatch(g_state.ctx), g_state.thread_mode);
    return JNI_TRUE;
}

// dup() the caller's fd so /proc/self/fd/<n> stays valid for the entire load —
// the Kotlin ParcelFileDescriptor may be GC'd before llama.cpp finishes mmap.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLoadModelFromFd(
        JNIEnv * env, jobject thiz,
        jint fd, jint nCtx, jint nThreads, jint nBatch,
        jboolean flashAttn, jboolean useMmap, jboolean useMlock,
        jstring jCacheTypeK, jstring jCacheTypeV,
        jboolean opOffload) {

    if (fd < 0) {
        LOGE("Invalid file descriptor: %d", fd);
        return JNI_FALSE;
    }

    int owned_fd = dup(fd);
    if (owned_fd < 0) {
        LOGE("dup() failed for fd %d: %s", fd, strerror(errno));
        return JNI_FALSE;
    }

    // SAF pipe-based providers return non-seekable fds — mmap-loading needs seek.
    if (lseek(owned_fd, 0, SEEK_CUR) == (off_t)-1) {
        LOGE("fd %d is not seekable (SAF pipe provider?): %s", fd, strerror(errno));
        close(owned_fd);
        return JNI_FALSE;
    }

    char path[64];
    snprintf(path, sizeof(path), "/proc/self/fd/%d", owned_fd);

    jstring jpath = env->NewStringUTF(path);
    jboolean result = Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLoadModel(
        env, thiz, jpath, nCtx, nThreads, nBatch, flashAttn, useMmap, useMlock,
        jCacheTypeK, jCacheTypeV, opOffload);
    env->DeleteLocalRef(jpath);

    // Close our dup, not the caller's fd — Kotlin owns the original via PFD.
    close(owned_fd);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetSampling(
        JNIEnv *, jobject,
        jfloat temperature, jint topK, jfloat topP, jfloat minP,
        jint mirostat, jfloat mirostatTau, jfloat mirostatEta, jint seed) {

    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    g_state.sampling_params.temp = temperature;
    g_state.sampling_params.top_k = topK;
    g_state.sampling_params.top_p = topP;
    g_state.sampling_params.min_p = minP;
    g_state.sampling_params.mirostat = mirostat;
    g_state.sampling_params.mirostat_tau = mirostatTau;
    g_state.sampling_params.mirostat_eta = mirostatEta;
    // Отрицательное зерно означает "выбирает система, воспроизводимости нет";
    // неотрицательное — "ровно это число", то есть воспроизводимый прогон по
    // явному требованию. Оба случая нужны и не сводятся в один: без второго
    // нельзя поставить повторяемый опыт на модели, без первого генерация
    // молча детерминирована.
    //
    // Раньше здесь стояло LLAMA_DEFAULT_SEED — КОНСТАНТА, а не признак
    // "возьми случайное". Вместе с rebuild_sampler() перед каждой генерацией
    // это давало одинаковое начальное состояние генератора на каждом ходе:
    // близкие запросы отвечались дословно одинаковым текстом, и на экране это
    // выглядело поломкой модели. Разворачивать признак в число надо здесь, а
    // не у вызывающего: обещание "-1 значит случайное" дано этой функцией.
    if (seed < 0) {
        std::random_device rd;
        g_state.sampling_params.seed = (uint32_t)rd();
    } else {
        g_state.sampling_params.seed = (uint32_t)seed;
    }

    // simple param changes require rebuild because common_sampler doesn't support in-place updates
    mark_sampler_dirty();
    rebuild_sampler();

    // Печатается ЗАПИСАННОЕ поле, а не аргумент. Прежняя строка выводила
    // seed=-1 при том, что в поле лежала константа, — то есть подтверждала
    // обещание вместо факта, и единственный прибор в этом месте показывал не
    // ту величину.
    LOGI("Sampling set: temp=%.2f top_k=%d top_p=%.2f min_p=%.2f mirostat=%d seed=%u (arg=%d)",
         temperature, topK, topP, minP, mirostat,
         g_state.sampling_params.seed, seed);
}

// Задание снимка ленты следующей генерации разговора: первые [n] сообщений
// ленты (без стены) на следующем ходе не изменятся. -1 — не снимать. Разовое:
// забирается следующей генерацией разговора при любом исходе. Зачем и чего не
// умеет — «СНИМОК ЛЕНТЫ» у ribbon_snap_take.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetStableMessages(JNIEnv *, jobject, jint n) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    g_state.stable_messages = n;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetSystemPrompt(
        JNIEnv * env, jobject, jstring jprompt) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * prompt = env->GetStringUTFChars(jprompt, nullptr);
    std::string next(prompt);
    env->ReleaseStringUTFChars(jprompt, prompt);
    // Смена стены на лету: защищённая при сдвиге окна длина (n_keep в
    // try_context_shift) описывает прежнюю стену. Сброс заставляет следующий
    // многоходовой запрос пересчитать её — условие перед строкой лога
    // «System prompt: … (protected during shifts)» срабатывает и при частичном
    // совпадении начала. prev_prompt_tokens НЕ трогаются: на них держится
    // переиспользование совпавшего начала, ради которого смена и идёт на лету.
    if (next != g_state.system_prompt) {
        g_state.n_system_tokens = 0;
        // Снимок ленты начинается со стены: с новой стеной он не совпадёт ни с
        // одним запросом, а память держит. Освобождаем.
        ribbon_snap_drop();
    }
    g_state.system_prompt = std::move(next);
    LOGI("System prompt set (%zu chars)", g_state.system_prompt.size());
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetChatTemplate(
        JNIEnv * env, jobject, jstring jtemplate) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * tmpl = env->GetStringUTFChars(jtemplate, nullptr);
    g_state.chat_template_override = tmpl;
    env->ReleaseStringUTFChars(jtemplate, tmpl);

    {
        char detail[256];
        snprintf(detail, sizeof(detail), "len=%zu", g_state.chat_template_override.size());
        tn_error_set_op("setChatTemplate", detail);
    }

    // Шаблон здесь не разбирается: разбор откладывается до первой генерации
    // (ensure_chat_templates_loaded), как и после загрузки модели. Причина —
    // у «Chat template init is DEFERRED» в nativeLoadModel: исключение разбора
    // на этой сборке роняет процесс, а не ловится, и брошенное здесь, на
    // потоке загрузки, роняло бы каждый подъём. Пустая строка — снова шаблон
    // из файла модели. Свой шаблон переживает загрузку другой модели
    // (nativeLoadModel его не сбрасывает, сбрасывает nativeRelease), поэтому
    // вызывающий ставит его или снимает после каждой загрузки.
    g_state.chat_templates.reset();
    g_chat_templates_tried = false;

    LOGI("Chat template override set (%zu chars), parse deferred to first generate", g_state.chat_template_override.size());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGenerateStream(
        JNIEnv * env, jobject, jstring jprompt, jint maxTokens, jobject callback) {

    GenHold hold;

    if (!g_state.model || !g_state.ctx) {
        LOGE("Model not loaded");
        return JNI_FALSE;
    }

    g_state.cancel_flag = false;
    g_utf8_buffer.clear();

    const char * prompt_cstr = env->GetStringUTFChars(jprompt, nullptr);
    std::string user_prompt(prompt_cstr);
    env->ReleaseStringUTFChars(jprompt, prompt_cstr);

    // resolve and cache callback method IDs (fast path if already cached)
    if (!ensure_callback_methods(env, callback)) {
        LOGE("Failed to find callback methods");
        return JNI_FALSE;
    }

    // build prompt using chat template
    std::vector<common_chat_msg> messages;
    if (!g_state.system_prompt.empty()) {
        messages.push_back({"system", g_state.system_prompt});
    }
    messages.push_back({"user", user_prompt});

    chat_template_result tmpl_result;
    try {
        tmpl_result = apply_chat_template(messages, true);
    } catch (const std::exception & e) {
        std::string err = std::string("Chat template error: ") + e.what();
        LOGE("%s", err.c_str());
        jstring jerr = env->NewStringUTF(err.c_str());
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown chat template error");
        jstring jerr = env->NewStringUTF("Unknown chat template error");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }
    auto tokens = tokenize_string(tmpl_result.prompt, true);

    if (tokens.empty()) {
        jstring jerr = env->NewStringUTF("Failed to tokenize prompt");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    // set up antiprompt detector with template stops
    antiprompt_state antiprompt;
    antiprompt.set_stops(tmpl_result.stops);

    // check prompt fits in context window
    if (check_prompt_fits((int)tokens.size(), maxTokens) == -1) {
        jstring jerr = env->NewStringUTF("Prompt exceeds context window");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    // single-turn prefix caching: reuse system prompt KV cache across calls.
    // when the same system prompt is used repeatedly, only the user message changes,
    // so we skip re-evaluating the shared prefix.
    llama_memory_t mem = llama_get_memory(g_state.ctx);
    int n_common = reusable_prefix(g_state.prev_prompt_tokens, tokens);

    if (n_common > 0 && n_common <= g_state.n_past) {
        bool removed = llama_memory_seq_rm(mem, 0, n_common, -1);
        if (!removed) {
            llama_memory_clear(mem, true);
            n_common = 0;
        }
        g_state.n_past = n_common;
        LOGI("Single-turn prefix reuse: %d/%d tokens cached", n_common, (int)tokens.size());
    } else {
        llama_memory_clear(mem, true);
        g_state.n_past = 0;
        n_common = 0;
    }

    rebuild_sampler();

    // Reset per-stage decode timings. Surfaced via nativeGetLastDecodeBreakdown().
    g_state.last_sample_us = 0;
    g_state.last_detok_us  = 0;
    g_state.last_stop_us   = 0;
    g_state.last_decode_us = 0;
    g_state.last_decode_tokens = 0;
    g_state.last_ban_hits = 0;
    g_state.last_gloss_spans = 0;
    g_state.last_token_cjk = false;

    auto t_start = std::chrono::high_resolution_clock::now();

    // evaluate only the new tokens beyond the cached prefix
    std::vector<llama_token> new_tokens(tokens.begin() + g_state.n_past, tokens.end());
    // Reported as "tokensEvaluated" but means full prompt size — what the
    // user sees in their UI as "Prompt tokens". new_tokens.size() under-
    // reports when the KV prefix cache is hot (system prompt cached etc).
    int prompt_tokens = (int)tokens.size();

    // set up progress reporting for long prompt evaluation
    jni_progress_ctx progress_ctx = { env, callback };
    g_state.eval_place_start = cpu_place_read();
    g_state.eval_place_end = cpu_place();
    fit_threads_to_place(g_state.eval_place_start);
    auto t_eval0 = std::chrono::high_resolution_clock::now();
    if (!new_tokens.empty() && !eval_tokens(new_tokens, g_state.n_past,
                                             jni_eval_progress, &progress_ctx)) {
        jstring jerr = env->NewStringUTF("Failed to evaluate prompt");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }
    g_state.last_prompt_eval_tokens = new_tokens.size();
    g_state.last_prompt_eval_us = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::high_resolution_clock::now() - t_eval0).count();
    g_state.eval_place_end = cpu_place_read();

    // save prompt tokens for next call's prefix comparison
    g_state.prev_prompt_tokens = tokens;

    auto t_prompt_done = std::chrono::high_resolution_clock::now();

    // generate tokens with two-phase antiprompt detection + batched JNI callbacks
    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    int n_generated = 0;
    std::string generated_text;
    generated_text.reserve(maxTokens * 4);
    size_t sent_count = 0;

    token_batcher batcher(env, callback, g_onToken);

    while (n_generated < maxTokens && !g_state.cancel_flag.load()) {
        if (!g_state.sampler) break;

        auto ts0 = std::chrono::high_resolution_clock::now();
        count_script_ban_hit();
        llama_token id = common_sampler_sample(g_state.sampler, g_state.ctx, -1);
        common_sampler_accept(g_state.sampler, id, true);
        count_gloss_span(id);
        auto ts1 = std::chrono::high_resolution_clock::now();
        g_state.last_sample_us += std::chrono::duration_cast<std::chrono::microseconds>(ts1 - ts0).count();

        if (llama_vocab_is_eog(vocab, id)) {
            break;
        }

        // Detokenize
        char buf[256];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf) - 1, 0, true);
        auto ts2 = std::chrono::high_resolution_clock::now();
        g_state.last_detok_us += std::chrono::duration_cast<std::chrono::microseconds>(ts2 - ts1).count();
        if (n > 0) {
            buf[n] = '\0';
            generated_text.append(buf, n);

            // Two-phase antiprompt detection — use indices, not substr copies
            // Phase 1: Check for FULL stop string match in unsent region
            size_t unsent_start = std::min(sent_count, generated_text.size());
            size_t unsent_len = generated_text.size() - unsent_start;

            // Build a string_view-like reference (C++17 std::string_view not available in all NDKs)
            // We pass the unsent portion directly to find_stop
            std::string unsent(generated_text.data() + unsent_start, unsent_len);

            size_t stop_pos = antiprompt.find_stop(unsent, (size_t)n, STOP_FULL);
            if (stop_pos != std::string::npos) {
                // Trim at stop and flush remaining unsent text before stop
                generated_text.resize(unsent_start + stop_pos);
                if (sent_count < generated_text.size()) {
                    batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
                }
                batcher.flush();
                LOGI("Antiprompt hit: '%s'", antiprompt.stopping_word.c_str());
                break;
            }

            // Phase 2: Check for PARTIAL stop string match - buffer if partial
            stop_pos = antiprompt.find_stop(unsent, (size_t)n, STOP_PARTIAL);
            if (stop_pos == std::string::npos) {
                // No partial match — safe to send everything unsent
                if (sent_count < generated_text.size()) {
                    batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
                    sent_count = generated_text.size();
                }
            }
            // else: partial match found, hold back unsent text

            if (env->ExceptionCheck()) {
                env->ExceptionClear();
                break;
            }
        }
        auto ts3 = std::chrono::high_resolution_clock::now();
        g_state.last_stop_us += std::chrono::duration_cast<std::chrono::microseconds>(ts3 - ts2).count();

        // shift context if we're about to overflow
        if (g_state.n_past >= (int)llama_n_ctx(g_state.ctx) - 1) {
            if (!try_context_shift()) {
                LOGW("Context full, stopping generation");
                break;
            }
        }

        // evaluate single token using reusable batch
        llama_batch & sb = get_single_batch();
        common_batch_clear(sb);
        common_batch_add(sb, id, g_state.n_past, {0}, true);
        if (llama_decode(g_state.ctx, sb) != 0) break;
        g_state.n_past++;
        n_generated++;
        auto ts4 = std::chrono::high_resolution_clock::now();
        g_state.last_decode_us += std::chrono::duration_cast<std::chrono::microseconds>(ts4 - ts3).count();
    }
    g_state.last_decode_tokens = (uint64_t)n_generated;

    // flush any remaining buffered text
    if (sent_count < generated_text.size()) {
        batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
    }
    batcher.flush();
    if (!g_utf8_buffer.empty()) {
        batcher.buf = std::move(g_utf8_buffer);
        g_utf8_buffer.clear();
        batcher.flush();
    }

    auto t_end = std::chrono::high_resolution_clock::now();

    // metrics
    float prompt_ms = std::chrono::duration<float, std::milli>(t_prompt_done - t_start).count();
    float gen_ms = std::chrono::duration<float, std::milli>(t_end - t_prompt_done).count();
    float total_ms = std::chrono::duration<float, std::milli>(t_end - t_start).count();
    float tps = gen_ms > 0 ? (n_generated / (gen_ms / 1000.0f)) : 0;
    float ttft_ms = prompt_ms;
    float model_mb = 0, ctx_mb = 0, peak_mb = 0, mem_pct = 0;
    compute_memory_metrics(model_mb, ctx_mb, peak_mb, mem_pct);

    if (g_onMetrics) {
        env->CallVoidMethod(callback, g_onMetrics,
            tps, ttft_ms, total_ms,
            prompt_tokens, n_generated,
            model_mb, ctx_mb, peak_mb, mem_pct);
    }

    env->CallVoidMethod(callback, g_onDone);

    LOGI("Generation complete: %d tokens, %.1f t/s, %.1f ms total",
         n_generated, tps, total_ms);
    if (n_generated > 0) {
        LOGI("Stage breakdown (us/tok): sample=%llu detok=%llu stop=%llu decode=%llu",
            (unsigned long long)(g_state.last_sample_us / (uint64_t)n_generated),
            (unsigned long long)(g_state.last_detok_us  / (uint64_t)n_generated),
            (unsigned long long)(g_state.last_stop_us   / (uint64_t)n_generated),
            (unsigned long long)(g_state.last_decode_us / (uint64_t)n_generated));
    }

    return JNI_TRUE;
}

/*
 * Прибор «первый шаг модели»: что модель собиралась сказать первым, по сырым
 * числам её выхода — до сэмплера, то есть без правила перевода, штрафов и
 * отсечек.
 *
 * ЗАЧЕМ. Пустой ответ («модель не выдала ни одного знака») бывает двух
 * разных родов, и по самому нулю их не различить:
 *  - модель уверенно считает, что ответ кончен: «конец ответа» с большой
 *    вероятностью, остальные числа обычные;
 *  - модель посчитала мусор: среди чисел сломанные (не числа, бесконечности),
 *    или вероятность размазана по случайным токенам без всякого смысла.
 * Первое лечится запросом, второе — движком (сборка, ядра процессора,
 * кэш). Строка отчёта показывает, какой из двух случаев на руках.
 *
 * ЧЕГО НЕ УМЕЕТ. Видит только ПЕРВЫЙ шаг: мусор, начавшийся позже, сюда не
 * попадает. Вероятности — по сырым числам, а выбирает сэмплер с правилом и
 * штрафами, поэтому «выбран» может не совпасть с первым из пятёрки. Заполняется
 * только генерацией разговора (nativeGenerateStreamMultiTurn): одноходовая и
 * картиночная ветки его не трогают, и после них в отчёте остаётся прежний.
 */
static bool utf8_whole(const std::string & s) {
    size_t i = 0;
    while (i < s.size()) {
        unsigned char c = (unsigned char)s[i];
        size_t n = c < 0x80 ? 1 : (c & 0xE0) == 0xC0 ? 2 : (c & 0xF0) == 0xE0 ? 3 : (c & 0xF8) == 0xF0 ? 4 : 0;
        if (n == 0 || i + n > s.size()) return false;
        for (size_t k = 1; k < n; k++) {
            if (((unsigned char)s[i + k] & 0xC0) != 0x80) return false;
        }
        i += n;
    }
    return true;
}

// Токен словами для отчёта. Кусок буквы (русская буква бывает разрезана между
// двумя токенами) показывается номером, а не байтами: строка уходит в Java, и
// оборванная буква там превратилась бы в мусор или сбой.
static std::string first_step_piece(const llama_vocab * vocab, llama_token id) {
    char buf[256];
    int n = llama_token_to_piece(vocab, id, buf, sizeof(buf) - 1, 0, true);
    if (n <= 0) return "#" + std::to_string(id);
    std::string p(buf, (size_t)n);
    if (!utf8_whole(p)) return "#" + std::to_string(id) + " (часть буквы)";
    std::string out;
    for (char ch : p) {
        if (ch == '\n') out += "\\n";
        else if (ch == '\t') out += "\\t";
        else out += ch;
    }
    return out;
}

static std::string first_step_report(llama_context * ctx, const llama_vocab * vocab) {
    const float * lg = llama_get_logits_ith(ctx, -1);
    if (!lg) return "чисел выхода нет";
    const int nv = llama_vocab_n_tokens(vocab);
    int broken = 0;
    float mx = -INFINITY;
    for (int i = 0; i < nv; i++) {
        if (!std::isfinite(lg[i])) { broken++; continue; }
        if (lg[i] > mx) mx = lg[i];
    }
    char head[96];
    snprintf(head, sizeof(head), "сломанных чисел %d из %d", broken, nv);
    if (broken == nv) return std::string(head) + " — посчитать вероятности не из чего";

    double sum = 0.0, eog = 0.0;
    for (int i = 0; i < nv; i++) {
        if (!std::isfinite(lg[i])) continue;
        double e = std::exp((double)(lg[i] - mx));
        sum += e;
        if (llama_vocab_is_eog(vocab, i)) eog += e;
    }
    std::vector<int> ids;
    ids.reserve(nv);
    for (int i = 0; i < nv; i++) if (std::isfinite(lg[i])) ids.push_back(i);
    const size_t k = std::min<size_t>(5, ids.size());
    std::partial_sort(ids.begin(), ids.begin() + k, ids.end(),
                      [lg](int a, int b) { return lg[a] > lg[b]; });

    std::string out = head;
    out += " · вероятнее всего:";
    for (size_t j = 0; j < k; j++) {
        char pr[32];
        snprintf(pr, sizeof(pr), " %.3f", std::exp((double)(lg[ids[j]] - mx)) / sum);
        out += (j == 0 ? " «" : ", «") + first_step_piece(vocab, ids[j]) + "»" + pr;
    }
    char tail[64];
    snprintf(tail, sizeof(tail), " · «конец ответа» всего %.3f", eog / sum);
    out += tail;
    return out;
}

// Последние токены запроса номерами и кусками — как их видит модель. Нужны
// там же, где отчёт первого шага: если модель видит иной запрос, чем тот, что
// показан человеку (служебный токен разрезан на буквы, лишний или потерянный
// кусок в конце), разница видна здесь, а в тексте реплики — нет.
static std::string prompt_tail_report(const std::vector<llama_token> & tokens,
                                      const llama_vocab * vocab, size_t count) {
    std::string out;
    const size_t from = tokens.size() > count ? tokens.size() - count : 0;
    for (size_t i = from; i < tokens.size(); i++) {
        if (i > from) out += " ";
        out += std::to_string(tokens[i]) + "«" + first_step_piece(vocab, tokens[i]) + "»";
    }
    return out;
}

// Последний запрос разговора целиком, байтами UTF-8. Нужен, чтобы повторить
// запрос телефона на стенде до буквы: показ реплики на экране не содержит
// стены и разметки шаблона, а расхождение может сидеть именно там.
// Байты, а не строка Java: в запросе бывают знаки вне основной плоскости
// (эмодзи), а NewStringUTF их не принимает. Пустой массив — разговора ещё не
// было или идёт генерация (замок занят).
extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetLastConversationPrompt(JNIEnv * env, jobject) {
    std::string copy;
    {
        std::unique_lock<std::mutex> lock(g_state.gen_mutex, std::try_to_lock);
        if (lock.owns_lock()) copy = g_state.last_conversation_prompt;
    }
    jbyteArray out = env->NewByteArray((jsize)copy.size());
    if (out && !copy.empty()) {
        env->SetByteArrayRegion(out, 0, (jsize)copy.size(), (const jbyte *)copy.data());
    }
    return out;
}

// Записи хода (см. record_splice.h) — разрез запроса, отчёт для прибора и,
// если склейка включена и возможна, токены запроса по участкам.
struct splice_turn {
    bool use = false;                                // ход идёт по кускам
    record_splice::Cut cut;
    std::vector<llama_token> tokens;                 // токены запроса — те же, что без склейки
    record_splice::Layout layout;                    // они же по участкам
    std::vector<llama_token> wall;                   // токены стены
    nlohmann::json report;                           // для прибора; null — плана не было
};

// Токены стены в том виде, в каком она начинает запрос: системное сообщение
// через шаблон, со служебным началом. Пусто — шаблон не собрал одно системное
// сообщение (тогда склейки нет: не с чем сверить начало запроса).
static std::vector<llama_token> wall_tokens(const std::string & system_prompt) {
    try {
        std::vector<common_chat_msg> sys{{"system", system_prompt}};
        return tokenize_string(apply_chat_template(sys, false).prompt, true);
    } catch (...) {
        return {};
    }
}

// Под замком генерации. Обсчёт не трогает: только режет и считает.
static splice_turn plan_splice(const std::string & prompt, bool starts_with_wall) {
    splice_turn t;
    if (g_state.record_plan.empty()) return t;
    auto & out = t.report;
    if (!g_state.splice_ready) {
        out["why"] = "у модели Mamba-слои: готовый кусок в её состояние не вставить";
        return t;
    }
    auto plan = record_splice::parse_plan(g_state.record_plan);
    t.cut = record_splice::cut(prompt, plan);
    if (!t.cut.ok) {
        out["why"] = t.cut.why;
        return t;
    }
    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    auto c = record_splice::count(vocab, plan, t.cut);
    out["lines"] = c.lines;
    out["sig"] = c.sig_tokens;
    out["content"] = c.content_tokens;
    out["line_tokens"] = c.line_tokens;
    out["seams"] = c.seam_tokens;
    out["on"] = plan.on;
    if (!plan.on) return t;

    std::string off;
    if (g_state.chunk_dir.empty()) off = "папка кусков не задана";
    else if (!starts_with_wall) off = "запрос начинается не со стены";
    else {
        t.wall = wall_tokens(g_state.system_prompt);
        t.tokens = tokenize_string(prompt, true);
        if (t.wall.empty() || t.tokens.size() < t.wall.size() ||
                !std::equal(t.wall.begin(), t.wall.end(), t.tokens.begin())) {
            off = "стена в запросе режется на токены иначе, чем отдельно";
        } else {
            t.layout = record_splice::spans(vocab, t.tokens, prompt, t.cut);
            if (!t.layout.ok) off = t.layout.why;
        }
    }
    if (!off.empty()) {
        out["off"] = off;
        t.tokens.clear();
        t.layout = {};
        return t;
    }
    t.use = true;
    return t;
}

// Где в запросе отрезок живого отвода: последнее сообщение — собеседника, его
// текст кончается отрезком, и в тексте запроса этот текст стоит последним (за
// ним — только разметка шаблона). Знаки [c0, c1) или причина отказа.
static bool live_segment_chars(const std::vector<common_chat_msg> & messages, const std::string & prompt,
                               const std::string & segment, size_t & c0, size_t & c1, std::string & why) {
    if (segment.empty()) { why = "реплика пуста"; return false; }
    if (messages.empty() || messages.back().role != "user") { why = "последнее сообщение — не собеседника"; return false; }
    const std::string & content = messages.back().content;
    if (content.size() < segment.size() ||
            content.compare(content.size() - segment.size(), segment.size(), segment) != 0) {
        why = "реплики нет в конце сообщения собеседника";
        return false;
    }
    const size_t at = prompt.rfind(content);
    if (at == std::string::npos) { why = "шаблон изменил текст сообщения — реплика в запросе не нашлась"; return false; }
    c1 = at + content.size();
    c0 = c1 - segment.size();
    return true;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetFirstStepReport(JNIEnv * env, jobject) {
    // Не ждать генерацию: спрашивают после неё, а занятый замок значит, что
    // идёт уже следующая и отчёт сейчас перепишется.
    std::unique_lock<std::mutex> lock(g_state.gen_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return safe_new_string_utf(env, "идёт генерация — отчёт сейчас перепишется");
    std::string copy = g_state.last_first_step;
    lock.unlock();
    return safe_new_string_utf(env, copy.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGenerateStreamMultiTurn(
        JNIEnv * env, jobject, jstring jmessagesJson, jint maxTokens, jobject callback, jint work) {

    GenHold hold(work);
    g_state.last_first_step = "до первого шага не дошло";
    // Задание живого отвода забирается первым делом: генерация может кончиться
    // раньше обсчёта, а оставленное задание взвелось бы на чужой запрос.
    const int live_layer_order = g_state.live_layer;
    const int output_count = g_state.output_prefix;
    g_state.output_prefix = 0;
    g_state.live_layer = -1;
    if (live_layer_order >= 0) g_state.live_why = "генерация не дошла до обсчёта";
    // Задание снимка ленты — так же первым делом (см. «СНИМОК ЛЕНТЫ»).
    const int stable_task = g_state.stable_messages;
    g_state.stable_messages = -1;

    if (!g_state.model || !g_state.ctx) {
        LOGE("Model not loaded");
        return JNI_FALSE;
    }

    g_state.cancel_flag = false;
    g_utf8_buffer.clear();

    const char * msgs_cstr = env->GetStringUTFChars(jmessagesJson, nullptr);
    std::string messages_json(msgs_cstr);
    env->ReleaseStringUTFChars(jmessagesJson, msgs_cstr);

    // resolve and cache callback method IDs
    if (!ensure_callback_methods(env, callback)) {
        LOGE("Failed to find callback methods");
        return JNI_FALSE;
    }

    auto messages = parse_messages_json(messages_json);

    // Стену ставит движок; задание снимка ленты считает сообщения без неё.
    bool wall_inserted = false;
    if (!g_state.system_prompt.empty()) {
        if (messages.empty() || messages[0].role != "system") {
            messages.insert(messages.begin(), {"system", g_state.system_prompt});
            wall_inserted = true;
        }
    }

    // Начинается ли этот запрос со стены. Дисковый кэш стены — это
    // состояние запроса, начавшегося со стены, и файл назван по ней.
    // Поднимать его под чужое начало бесполезно, а записывать под именем
    // стены запрос с другим началом вредно: первым в свежей папке мог
    // оказаться запрос со своим системным сообщением (судья памяти), он
    // лёг бы на диск под именем стены, и кэш стены перестал бы помогать до
    // смены папки. Ответы при этом не портятся — при подъёме сверяются
    // сами токены, — но и снаружи этого не видно, кроме строки «Стена:» в
    // отчёте хода (LlmEngine.promptReuseReport).
    const bool starts_with_wall = !g_state.system_prompt.empty()
        && !messages.empty()
        && messages[0].role == "system"
        && messages[0].content == g_state.system_prompt;

    chat_template_result tmpl_result;
    try {
        tmpl_result = apply_chat_template(messages, true);
    } catch (const std::exception & e) {
        std::string err = std::string("Chat template error: ") + e.what();
        LOGE("%s", err.c_str());
        jstring jerr = env->NewStringUTF(err.c_str());
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    } catch (...) {
        LOGE("Unknown chat template error");
        jstring jerr = env->NewStringUTF("Unknown chat template error");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    g_state.last_conversation_prompt = tmpl_result.prompt;
    // Записи хода: разрез для прибора и, при включённой склейке, токены
    // запроса по участкам — по ним ход пойдёт ниже (eval_turn).
    splice_turn splice = plan_splice(tmpl_result.prompt, starts_with_wall);
    g_state.record_plan.clear();
    g_state.last_record_report = splice.report.is_null() ? "" : splice.report.dump();
    auto tokens = splice.use ? splice.tokens : tokenize_string(tmpl_result.prompt, true);

    if (tokens.empty()) {
        jstring jerr = env->NewStringUTF("Failed to tokenize prompt");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    antiprompt_state antiprompt;
    antiprompt.set_stops(tmpl_result.stops);

    LOGI("Multi-turn prompt length: %d tokens, %zu stop seqs", (int)tokens.size(), tmpl_result.stops.size());

    // check if prompt fits in context window
    if (check_prompt_fits((int)tokens.size(), maxTokens) == -1) {
        jstring jerr = env->NewStringUTF("Prompt exceeds context window");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    /*
     * Переиспользование обсчитанного. Начало запроса, совпавшее с прошлым
     * обсчётом, второй раз не считается: лишнее после совпадения отрезается
     * (`llama_memory_seq_rm`), и обсчёт идёт от места расхождения.
     *
     * У модели с Mamba-слоями отрезать можно только пустой хвост: её
     * состояние — одна сводка всего прочитанного, к середине её не вернуть
     * (`llama_memory_recurrent::seq_rm` отказывает при любом пересечении с
     * последней позицией). Поэтому у неё переиспользование срабатывает, только
     * когда новый запрос дописан к прошлому целиком (обычный следующий ход).
     * Любое расхождение раньше конца — повтор вопроса, «Убрать ход», ответ,
     * обрезанный стоп-строкой, ход после ночи — даёт отказ отката, и тогда
     * ход откатывается к снимку стены на диске: стена берётся готовой,
     * досчитывается всё после неё. Снимок для такой модели пишется ровно по
     * границе стены (ниже, при обсчёте), иначе его тоже было бы не обрезать.
     *
     * Раньше снимка стены пробуется снимок ленты — состояние на границе
     * прошлых ходов, снятое на прошлом ходе (см. «СНИМОК ЛЕНТЫ»): с ним
     * досчитываются только прошлый ход и новое, а не вся лента.
     *
     * Каждая ветка пишет в лог ровно одну итоговую строку о совпадении —
     * их разбирает EngineLines.wallReuse на стороне приложения; отказ
     * отката пишется отдельной строкой перед итоговой.
     */
    llama_memory_t mem = llama_get_memory(g_state.ctx);
    int n_common = reusable_prefix(g_state.prev_prompt_tokens, tokens);
    bool reused = false;

    if (n_common > 0 && n_common <= g_state.n_past) {
        if (llama_memory_seq_rm(mem, 0, n_common, -1)) {
            g_state.n_past = n_common;
            reused = true;
            LOGI("Context reuse: %d/%d tokens cached, %d new tokens to eval",
                 n_common, (int)tokens.size(), (int)tokens.size() - n_common);
        } else {
            LOGI("Rollback refused: %d/%d tokens in common, %d computed",
                 n_common, (int)tokens.size(), g_state.n_past);
        }
    }
    if (!reused) {
        llama_memory_clear(mem, true);
        g_state.n_past = 0;
        n_common = 0;

        const size_t n_snap = g_state.ribbon_snap_tokens.size();
        if (!g_state.tail_cut_ok && n_snap > 0) {
            if (n_snap < tokens.size() && std::equal(g_state.ribbon_snap_tokens.begin(),
                                                     g_state.ribbon_snap_tokens.end(), tokens.begin())) {
                if (ribbon_snap_put()) {
                    n_common = (int)n_snap;
                    LOGI("Ribbon snapshot hit: reusing %d/%d tokens", n_common, (int)tokens.size());
                } else {
                    LOGI("Ribbon snapshot unusable: движок не принял снимок, он выброшен");
                }
            } else {
                LOGI("Ribbon snapshot unusable: начало запроса другое (в снимке %zu ток.)", n_snap);
            }
        }

        if (n_common == 0 && starts_with_wall) {
            auto sys_tokens = tokenize_string(g_state.system_prompt, true);
            if (try_restore_prompt_cache(g_state.system_prompt, sys_tokens)) {
                int restored = g_state.n_past;
                int disk_common = reusable_prefix(g_state.prev_prompt_tokens, tokens);
                if (disk_common > 0 && disk_common <= g_state.n_past
                        && llama_memory_seq_rm(mem, 0, disk_common, -1)) {
                    g_state.n_past = disk_common;
                    n_common = disk_common;
                    LOGI("Disk cache hit: reusing %d/%d tokens", n_common, (int)tokens.size());
                } else {
                    // Снимок не подошёл: начало запроса другое, либо снимок
                    // длиннее совпадения, а отрезать его хвост модель не даёт
                    // (снимок, записанный до разметки по границе стены).
                    LOGI("Disk cache unusable: %d tokens restored, %d in common",
                         restored, disk_common);
                    llama_memory_clear(mem, true);
                    g_state.n_past = 0;
                }
            }
        }
        if (n_common == 0) {
            LOGI("No context reuse, full re-eval of %d tokens", (int)tokens.size());
        }
    }
    // Граница снимка ленты этого хода (см. «СНИМОК ЛЕНТЫ»); 0 — не снимать.
    // Каждая модель с Mamba-слоями при задании пишет одну строку: снят или
    // почему нет (ниже, при обсчёте, или здесь).
    size_t snap_at = 0;
    std::vector<llama_token> snap_tokens;
    if (!g_state.tail_cut_ok && stable_task >= 0 && !splice.use) {
        const size_t k = (size_t)stable_task + (wall_inserted ? 1 : 0);
        std::string why;
        if (stable_task == 0) {
            why = "прошлых ходов нет — граница совпадает со стеной";
        } else if (k >= messages.size()) {
            why = "в задании сообщений больше, чем в запросе";
        } else {
            std::vector<common_chat_msg> head(messages.begin(), messages.begin() + k);
            try {
                snap_tokens = tokenize_string(apply_chat_template(head, false).prompt, true);
            } catch (...) {
                snap_tokens.clear();
            }
            if (snap_tokens.empty() || snap_tokens.size() >= tokens.size()
                    || !std::equal(snap_tokens.begin(), snap_tokens.end(), tokens.begin())) {
                why = "граница в запросе режется на токены иначе, чем отдельно";
            } else if (snap_tokens == g_state.ribbon_snap_tokens) {
                why = "граница та же, снимок уже есть";
            } else if ((int)snap_tokens.size() < g_state.n_past) {
                why = "граница позади обсчитанного";
            } else {
                snap_at = snap_tokens.size();
            }
        }
        if (snap_at == 0) LOGI("Ribbon snapshot not taken: %s", why.c_str());
    }

    // Если ход у модели с Mamba-слоями считается с нуля, стена обсчитывается
    // отдельно и сразу ложится на диск — см. «Переиспользование обсчитанного».
    // Пусто — не нужно или не вышло (причина в логе).
    std::vector<llama_token> wall_to_save;
    if (!g_state.tail_cut_ok && starts_with_wall && g_state.n_past == 0 && !splice.use) {
        auto wall = wall_tokens(g_state.system_prompt);
        if (wall.empty() || wall.size() >= tokens.size()
                || !std::equal(wall.begin(), wall.end(), tokens.begin())) {
            LOGI("Wall snapshot not saved: wall cuts into tokens differently inside the request");
        } else {
            wall_to_save = std::move(wall);
        }
    }

    // track system prompt token count on first full evaluation
    //
    // ЧЕГО НЕ УМЕЕТ. Счётчик берётся от системного сообщения того запроса,
    // на котором он пересчитывается, и дальше не обновляется, пока не
    // придёт полный пересчёт. Если первым целиком обсчитан запрос со своим
    // системным сообщением (судья памяти), а следом пошёл разговор с
    // частичным совпадением, счётчик останется длиной того сообщения, и при
    // сдвиге окна стена разговора будет защищена не целиком. Граница смены
    // стены на лету закрыта сбросом счётчика в nativeSetSystemPrompt; граница
    // судьи остаётся.
    if ((g_state.n_past == 0 || g_state.n_system_tokens == 0)
            && !messages.empty() && messages[0].role == "system") {
        try {
            auto sys_msgs = std::vector<common_chat_msg>{messages[0]};
            auto sys_tmpl = apply_chat_template(sys_msgs, false);
            auto sys_tokens = tokenize_string(sys_tmpl.prompt, true);
            g_state.n_system_tokens = (int)sys_tokens.size();
            LOGI("System prompt: %d tokens (protected during shifts)", g_state.n_system_tokens);
        } catch (const std::exception & e) {
            // Some chat templates (e.g. Qwen 3.5) require user messages —
            // fall back to tokenizing raw system content
            LOGW("Template failed for system-only count (%s), using raw tokenization", e.what());
            auto sys_tokens = tokenize_string(messages[0].content, false);
            g_state.n_system_tokens = (int)sys_tokens.size() + 4; // +4 for template overhead
            LOGI("System prompt: ~%d tokens (estimated, protected during shifts)", g_state.n_system_tokens);
        } catch (...) {
            LOGW("Template failed for system-only count, using raw tokenization");
            auto sys_tokens = tokenize_string(messages[0].content, false);
            g_state.n_system_tokens = (int)sys_tokens.size() + 4;
            LOGI("System prompt: ~%d tokens (estimated, protected during shifts)", g_state.n_system_tokens);
        }
    }

    rebuild_sampler();

    // Память штрафа DRY. Цепочка выборки только что собрана заново и пуста:
    // токены запроса через неё не проводятся, поэтому DRY видит лишь то, что
    // модель пишет сейчас, и копию ответа из ленты не замечает вовсе. Текст,
    // заданный вызывающим (прошлые ответы агента), проводится через цепочку
    // так же, как проводится каждый выбранный токен, — без генерации и без
    // правила перевода (accept_grammar = false). Теперь DRY штрафует
    // продолжение этих последовательностей с первых токенов копии.
    // Задание разовое: очищается здесь при любом исходе.
    g_state.last_dry_fed = 0;
    if (!g_state.dry_history.empty()) {
        if (g_state.sampler) {
            auto fed = tokenize_string(g_state.dry_history, false);
            for (llama_token t : fed) common_sampler_accept(g_state.sampler, t, false);
            g_state.last_dry_fed = (int)fed.size();
            LOGI("DRY history: %d tokens fed", g_state.last_dry_fed);
        }
        g_state.dry_history.clear();
    }

    auto t_start = std::chrono::high_resolution_clock::now();

    // Живой отвод по реплике собеседника (см. nativeSetLiveRead). Задание
    // разовое: забирается здесь при любом исходе. Взводится до обсчёта, с
    // номера первого обсчитываемого токена; снимается сразу после обсчёта, до
    // выдачи — выдача слой не трогает.
    state_read::Window live_window;
    bool live_armed = false;
    if (live_layer_order >= 0 && output_count == 0) {
        const int layer = live_layer_order;
        size_t c0 = 0, c1 = 0;
        std::string why;
        if (splice.use) {
            why = "ход по кускам — отвод не взводится";
        } else if (live_segment_chars(messages, tmpl_result.prompt, g_state.live_segment, c0, c1, why)) {
            live_window = state_read::locate(llama_model_get_vocab(g_state.model), tmpl_result.prompt, tokens, c0, c1);
            if (!live_window.ok) why = live_window.why;
            else if (layer >= llama_model_n_layer(g_state.model) - 1) why = "слоя с таким номером читать нельзя";
            else if (!state_read::arm(g_state.read_hook, llama_model_n_embd(g_state.model), layer, live_window, g_state.n_past))
                why = "реплика уже обсчитана — читать нечем";
            else live_armed = true;
        }
        g_state.live_why = live_armed ? "" : why;
    }

    // only evaluate tokens beyond the cached prefix
    std::vector<llama_token> new_tokens(tokens.begin() + g_state.n_past, tokens.end());
    // Full prompt size, not just newly-evaluated. See generateStream above
    // for the reasoning.
    int prompt_tokens = (int)tokens.size();

    // progress reporting for long prompt evaluation
    jni_progress_ctx mt_progress = { env, callback };
    g_state.eval_place_start = cpu_place_read();
    g_state.eval_place_end = cpu_place();
    fit_threads_to_place(g_state.eval_place_start);
    auto t_eval0 = std::chrono::high_resolution_clock::now();
    bool evaluated;
    size_t evaluated_tokens = new_tokens.size();
    if (splice.use) {
        // Ход по кускам: строки записей — готовыми, где кусок годен.
        record_splice::TurnStats stats;
        evaluated = record_splice::eval_turn(
            g_state.ctx, splice.tokens, splice.layout, g_state.chunk_identity, splice.wall,
            g_state.chunk_dir, g_state.n_past,
            [&](const std::vector<llama_token> & t, int & n_past) {
                return eval_tokens(t, n_past, jni_eval_progress, &mt_progress);
            },
            stats);
        evaluated_tokens = stats.fresh_tokens;
        auto & r = splice.report;
        r["turn_lines"] = stats.lines;
        r["ready"] = stats.ready;
        r["fresh"] = stats.fresh_tokens;
        r["turn_seams"] = stats.seam_tokens;
        r["missing"] = stats.missing;
        r["stale"] = stats.stale;
        r["failed"] = stats.failed;
        r["unsplit"] = stats.unsplit;
        g_state.last_record_report = r.dump();
    } else {
        // Обсчёт частями: стена — и на диск (wall_to_save), до границы ленты —
        // и снимок (snap_at), потом остальное. Без того и другого — одной частью.
        const int n_start = g_state.n_past;
        const size_t total = new_tokens.size();
        size_t done = 0;
        auto part = [&](size_t upto) -> bool {
            if (upto <= done) return true;
            std::vector<llama_token> piece(new_tokens.begin() + done, new_tokens.begin() + upto);
            scaled_progress_ctx sp = { jni_eval_progress, &mt_progress,
                                       (float)done / (float)total, (float)(upto - done) / (float)total };
            const bool ok = eval_tokens(piece, g_state.n_past, scaled_progress, &sp);
            done = upto;
            return ok;
        };
        evaluated = true;
        if (!wall_to_save.empty()) {
            const size_t n_wall = wall_to_save.size();
            evaluated = part(n_wall);
            if (evaluated) {
                if (save_prompt_cache(g_state.system_prompt, wall_to_save, (int)n_wall)) {
                    LOGI("Wall snapshot saved: %d tokens", (int)n_wall);
                } else {
                    LOGI("Wall snapshot not saved: write failed");
                }
            }
        }
        if (evaluated && snap_at > 0) {
            evaluated = part(snap_at - (size_t)n_start);
            if (evaluated) {
                std::string why;
                if (ribbon_snap_take(snap_tokens, why)) {
                    LOGI("Ribbon snapshot taken: %zu tokens, %zu bytes", snap_tokens.size(), g_state.ribbon_snap.size());
                } else {
                    LOGI("Ribbon snapshot not taken: %s", why.c_str());
                }
            }
        }
        if (evaluated) evaluated = part(total);
    }
    if (live_armed) {
        const state_read::Result live = state_read::take(g_state.read_hook, live_window);
        g_state.live_mean = live.mean;
        g_state.live_why = live.mean.empty() ? (evaluated ? live.why : "обсчёт запроса не дошёл до конца") : "";
    }
    if (!evaluated) {
        jstring jerr = env->NewStringUTF("Failed to evaluate prompt");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }
    g_state.last_prompt_eval_tokens = evaluated_tokens;
    g_state.last_prompt_eval_us = std::chrono::duration_cast<std::chrono::microseconds>(
        std::chrono::high_resolution_clock::now() - t_eval0).count();
    g_state.eval_place_end = cpu_place_read();

    // try saving system prompt cache for future warm restarts
    // Только для запроса, начавшегося со стены, — см. starts_with_wall.
    // Модели с Mamba-слоями снимок уже записан по границе стены выше: снимок
    // всего запроса ей не обрезать, он бы не подошёл ни одному другому.
    if (g_state.tail_cut_ok && g_state.n_past > 0 && n_common == 0 && starts_with_wall) {
        save_prompt_cache(g_state.system_prompt, tokens, g_state.n_past);
    }

    /*
     * Список токенов, с которым сверяется начало СЛЕДУЮЩЕГО запроса
     * (`find_common_prefix` выше). Здесь в него кладётся запрос, а ниже, в
     * цикле, дописывается каждый сгенерированный токен.
     *
     * ЗАЧЕМ ДОПИСЫВАТЬ. Без этого список равен одному запросу, а в кэше
     * лежит запрос ПЛЮС ответ. На следующем ходе совпадение обрывается там,
     * где кончился прошлый запрос, `llama_memory_seq_rm` выбрасывает всё
     * дальше — то есть прошлый ответ, — и он считается заново.
     *
     * ЗАМЕРЕНО 28.08.2026 на устройстве, ДО правки: ход с ответом в 406
     * токенов — до первого токена 2.0 с; следующий короткий ход, запрос 783
     * токена — до первого токена 38.1 с. Разница ровно в размер прошлого
     * ответа при ~11 токенах в секунду обсчёта. Это секундомер, а не
     * рассуждение по коду.
     *
     * ЧЕГО ЖДАТЬ ПОСЛЕ. Тот же второй ход должен стоить две-три секунды
     * вместо сорока. Первый прогон после правки не показателен: кэш пуст.
     *
     * ГДЕ ТЕРЯЕТСЯ НЕМНОГО. Если генерацию оборвала стоп-строка, её текст из
     * ответа вырезается, а токены в кэш уже легли. Список и текст разойдутся
     * на длину стоп-строки, и следующий запрос пересчитает этот хвостик. Это
     * единицы токенов и правильное поведение: сверка честно найдёт
     * расхождение и пойдёт от него. Обрезать список под текст нельзя —
     * границы токенов по знакам не восстанавливаются.
     *
     * ДВЕ ДРУГИЕ ВЕТКИ (одноходовая ~1533 и картиночная) НАМЕРЕННО НЕ
     * ТРОНУТЫ: оба наших пути заходят сюда, те не используются, и править
     * их значило бы менять непроверяемое. Асимметрия названа здесь, чтобы
     * следующий читатель не счёл её недосмотром.
     */
    g_state.prev_prompt_tokens = tokens;
    bool track_prev_tokens = true;

    auto t_prompt_done = std::chrono::high_resolution_clock::now();

    // Reset per-stage timings for breakdown reporting.
    g_state.last_sample_us = 0;
    g_state.last_detok_us  = 0;
    g_state.last_stop_us   = 0;
    g_state.last_decode_us = 0;
    g_state.last_decode_tokens = 0;
    g_state.last_ban_hits = 0;
    g_state.last_gloss_spans = 0;
    g_state.last_token_cjk = false;

    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    int n_generated = 0;
    std::string generated_text;
    generated_text.reserve(maxTokens * 4);
    size_t sent_count = 0;

    token_batcher batcher(env, callback, g_onToken);

    state_read::OutputPrefix output(g_state.read_hook);
    bool observing = false;
    if (live_layer_order >= 0 && output_count > 0) {
        observing = g_state.output_cpu && output.start(g_state.model, live_layer_order, output_count);
        g_state.live_why = observing ? "нет полного окна выдачи" : "отвод выдачи недоступен для слоя или устройства";
    }
    auto finish_output = [&]() {
        auto result = output.finish(n_generated);
        g_state.live_mean = std::move(result.mean);
        g_state.live_why = std::move(result.why);
        observing = false;
    };
    while (n_generated < maxTokens && !g_state.cancel_flag.load()) {
        if (!g_state.sampler) break;

        // Первый шаг снимается до выборки: отчёт — по сырым числам (см. first_step_report).
        if (n_generated == 0) {
            g_state.last_first_step = first_step_report(g_state.ctx, vocab) +
                " · хвост запроса: " + prompt_tail_report(tokens, vocab, 16);
        }
        auto ts0 = std::chrono::high_resolution_clock::now();
        count_script_ban_hit();
        llama_token id = common_sampler_sample(g_state.sampler, g_state.ctx, -1);
        common_sampler_accept(g_state.sampler, id, true);
        count_gloss_span(id);
        auto ts1 = std::chrono::high_resolution_clock::now();
        g_state.last_sample_us += std::chrono::duration_cast<std::chrono::microseconds>(ts1 - ts0).count();
        if (n_generated == 0) {
            g_state.last_first_step += " · выбран «" + first_step_piece(vocab, id) + "»" +
                (llama_vocab_is_eog(vocab, id) ? " — это конец ответа" : "");
        }

        if (llama_vocab_is_eog(vocab, id)) break;

        char buf[256];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf) - 1, 0, true);
        auto ts2 = std::chrono::high_resolution_clock::now();
        g_state.last_detok_us += std::chrono::duration_cast<std::chrono::microseconds>(ts2 - ts1).count();
        if (n > 0) {
            buf[n] = '\0';
            generated_text.append(buf, n);

            size_t unsent_start = std::min(sent_count, generated_text.size());
            size_t unsent_len   = generated_text.size() - unsent_start;
            // Hot path: this runs on every token. The std::string ctor copies
            // unsent_len bytes; antiprompt.find_stop only reads within that
            // window. Per-token cost is negligible (typically <128 bytes).
            std::string unsent(generated_text.data() + unsent_start, unsent_len);

            size_t stop_pos = antiprompt.find_stop(unsent, (size_t)n, STOP_FULL);
            if (stop_pos != std::string::npos) {
                generated_text.resize(unsent_start + stop_pos);
                if (sent_count < generated_text.size()) {
                    batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
                }
                batcher.flush();
                break;
            }

            stop_pos = antiprompt.find_stop(unsent, (size_t)n, STOP_PARTIAL);
            if (stop_pos == std::string::npos) {
                if (sent_count < generated_text.size()) {
                    batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
                    sent_count = generated_text.size();
                }
            }

            if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
        }
        auto ts3 = std::chrono::high_resolution_clock::now();
        g_state.last_stop_us += std::chrono::duration_cast<std::chrono::microseconds>(ts3 - ts2).count();

        if (g_state.n_past >= (int)llama_n_ctx(g_state.ctx) - 1) {
            if (!try_context_shift()) break;
            // Сдвиг выбросил середину и очистил prev_prompt_tokens: позиции
            // в кэше больше не отвечают списку, дописывать в него нечего.
            // Следующий запрос честно пересчитается целиком.
            track_prev_tokens = false;
        }

        llama_batch & sb = get_single_batch();
        common_batch_clear(sb);
        common_batch_add(sb, id, g_state.n_past, {0}, true);
        if (llama_decode(g_state.ctx, sb) != 0) break;
        // Сгенерированный токен дописывается в список сразу после того, как
        // лёг в кэш. Пояснение — там же, где список присваивается.
        if (track_prev_tokens) g_state.prev_prompt_tokens.push_back(id);
        g_state.n_past++;
        n_generated++;
        if (observing && n_generated == output_count) finish_output();
        auto ts4 = std::chrono::high_resolution_clock::now();
        g_state.last_decode_us += std::chrono::duration_cast<std::chrono::microseconds>(ts4 - ts3).count();
    }
    if (observing) finish_output();
    g_state.last_decode_tokens = (uint64_t)n_generated;

    if (sent_count < generated_text.size()) {
        batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
    }
    batcher.flush();
    if (!g_utf8_buffer.empty()) {
        batcher.buf = std::move(g_utf8_buffer);
        g_utf8_buffer.clear();
        batcher.flush();
    }

    auto t_end = std::chrono::high_resolution_clock::now();

    float prompt_ms = std::chrono::duration<float, std::milli>(t_prompt_done - t_start).count();
    float gen_ms = std::chrono::duration<float, std::milli>(t_end - t_prompt_done).count();
    float total_ms = std::chrono::duration<float, std::milli>(t_end - t_start).count();
    float tps = gen_ms > 0 ? (n_generated / (gen_ms / 1000.0f)) : 0;
    float ttft_ms = prompt_ms;
    float model_mb = 0, ctx_mb = 0, peak_mb = 0, mem_pct = 0;
    compute_memory_metrics(model_mb, ctx_mb, peak_mb, mem_pct);

    if (g_onMetrics) {
        env->CallVoidMethod(callback, g_onMetrics,
            tps, ttft_ms, total_ms,
            prompt_tokens, n_generated,
            model_mb, ctx_mb, peak_mb, mem_pct);
    }

    env->CallVoidMethod(callback, g_onDone);

    LOGI("Multi-turn generation complete: %d tokens, %.1f t/s", n_generated, tps);
    if (n_generated > 0) {
        LOGI("Stage breakdown (us/tok): sample=%llu detok=%llu stop=%llu decode=%llu",
            (unsigned long long)(g_state.last_sample_us / (uint64_t)n_generated),
            (unsigned long long)(g_state.last_detok_us  / (uint64_t)n_generated),
            (unsigned long long)(g_state.last_stop_us   / (uint64_t)n_generated),
            (unsigned long long)(g_state.last_decode_us / (uint64_t)n_generated));
    }

    return JNI_TRUE;
}

// Заказать накладку (LoRA) к БЛИЖАЙШЕЙ загрузке модели; fd < 0 — снять заказ.
//
// Почему заказ, а не отдельная загрузка: llama.cpp подключает накладку только
// между загрузкой весов и созданием контекста, то есть внутри nativeLoadModel.
// Накладка к уже загруженной модели не подключается — модель надо загрузить
// заново. Заказ разовый: загрузка его забирает, удачно или нет, и следующая
// загрузка без нового заказа идёт голой.
//
// fd дублируется здесь же: Kotlin вправе закрыть свой сразу после вызова.
// Файл читается целиком при загрузке и дальше не нужен.
//
// Чего не умеет: проверять, под ту ли модель учена накладка, сверх того, что
// проверяет сам llama.cpp (архитектура и размеры). Накладка от той же базы, но
// под другую стену или другие правила, подключится молча — это на вызывающем.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetAdapterFd(JNIEnv *, jobject, jint fd) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    if (g_state.adapter_fd >= 0) { close(g_state.adapter_fd); g_state.adapter_fd = -1; }
    if (fd < 0) return;
    int owned = dup(fd);
    if (owned < 0) {
        LOGE("nativeSetAdapterFd: dup(%d) failed: %s", (int)fd, strerror(errno));
        return;
    }
    g_state.adapter_fd = owned;
}

// Итог подключения накладки при последней загрузке: ADAPTER_*.
extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetAdapterState(JNIEnv *, jobject) {
    return (jint)g_state.adapter_state;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeStopGeneration(JNIEnv *, jobject) {
    g_state.cancel_flag = true;
    LOGI("Generation stop requested");
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);

    if (g_state.sampler) {
        common_sampler_free(g_state.sampler);
        g_state.sampler = nullptr;
    }
    if (g_state.ctx) {
        // Detach before free so the threadpool free below doesn't race with
        // any lingering context callbacks. llama_free is what the SDK was
        // doing; detach is harmless if no pool was attached.
        llama_detach_threadpool(g_state.ctx);
        llama_free(g_state.ctx);
        g_state.ctx = nullptr;
    }
    if (g_state.threadpool) {
        ggml_threadpool_free(g_state.threadpool);
        g_state.threadpool = nullptr;
    }
    if (g_state.threadpool_batch) {
        ggml_threadpool_free(g_state.threadpool_batch);
        g_state.threadpool_batch = nullptr;
    }
    if (g_state.model) {
        llama_model_free(g_state.model);
        g_state.model = nullptr;
    }
    g_state.adapter = nullptr;
    g_state.adapter_state = ADAPTER_NONE;
    clear_script_ban();
    g_state.gloss_grammar_ok = false;
    g_state.chat_templates.reset();
    g_chat_templates_tried = false;
    g_state.n_past = 0;
    g_state.prev_prompt_tokens.clear();
    g_state.n_system_tokens = 0;
    ribbon_snap_drop();
    g_state.system_prompt.clear();
    g_state.chat_template_override.clear();

    if (g_prompt_batch_cap > 0) {
        llama_batch_free(g_prompt_batch);
        g_prompt_batch = {};
        g_prompt_batch_cap = 0;
    }
    if (g_single_batch_init) {
        llama_batch_free(g_single_batch);
        g_single_batch = {};
        g_single_batch_init = false;
    }
    LOGI("Model released");
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetModelInfo(JNIEnv * env, jobject) {
    if (!g_state.model) return nullptr;

    try {
        json info;

        // Get model description
        char desc[256] = {0};
        llama_model_desc(g_state.model, desc, sizeof(desc));
        info["description"] = desc;

        // Context size
        if (g_state.ctx) {
            info["n_ctx"] = (int)llama_n_ctx(g_state.ctx);
        }

        // Model size
        info["n_params"] = (int64_t)llama_model_n_params(g_state.model);
        info["model_size"] = (int64_t)llama_model_size(g_state.model);

        // Get metadata via llama_model_meta_val_str
        char buf[256];
        if (llama_model_meta_val_str(g_state.model, "general.name", buf, sizeof(buf)) > 0) {
            info["name"] = buf;
        }
        if (llama_model_meta_val_str(g_state.model, "general.architecture", buf, sizeof(buf)) > 0) {
            info["architecture"] = buf;
        }
        if (llama_model_meta_val_str(g_state.model, "general.file_type", buf, sizeof(buf)) > 0) {
            info["file_type"] = buf;
        }

        // Vocab info
        const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
        if (vocab) {
            info["n_vocab"] = llama_vocab_n_tokens(vocab);
        }

        std::string json_str = info.dump();
        return safe_new_string_utf(env, json_str.c_str());
    } catch (const std::exception & e) {
        LOGE("Failed to get model info: %s", e.what());
        return nullptr;
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeUpdateSamplerParams(
        JNIEnv * env, jobject, jstring jparamsJson) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * json_cstr = env->GetStringUTFChars(jparamsJson, nullptr);
    std::string json_str(json_cstr);
    env->ReleaseStringUTFChars(jparamsJson, json_cstr);

    {
        char detail[512];
        snprintf(detail, sizeof(detail), "json=%.480s", json_str.c_str());
        tn_error_set_op("updateSamplerParams", detail);
    }

    try {
        auto j = json::parse(json_str);

        if (j.contains("temperature"))     g_state.sampling_params.temp = j["temperature"].get<float>();
        if (j.contains("topK"))            g_state.sampling_params.top_k = j["topK"].get<int>();
        if (j.contains("top_k"))           g_state.sampling_params.top_k = j["top_k"].get<int>();
        if (j.contains("topP"))            g_state.sampling_params.top_p = j["topP"].get<float>();
        if (j.contains("top_p"))           g_state.sampling_params.top_p = j["top_p"].get<float>();
        if (j.contains("minP"))            g_state.sampling_params.min_p = j["minP"].get<float>();
        if (j.contains("min_p"))           g_state.sampling_params.min_p = j["min_p"].get<float>();
        if (j.contains("mirostat"))        g_state.sampling_params.mirostat = j["mirostat"].get<int>();
        if (j.contains("mirostatTau"))     g_state.sampling_params.mirostat_tau = j["mirostatTau"].get<float>();
        if (j.contains("mirostat_tau"))    g_state.sampling_params.mirostat_tau = j["mirostat_tau"].get<float>();
        if (j.contains("mirostatEta"))     g_state.sampling_params.mirostat_eta = j["mirostatEta"].get<float>();
        if (j.contains("mirostat_eta"))    g_state.sampling_params.mirostat_eta = j["mirostat_eta"].get<float>();
        if (j.contains("seed"))            g_state.sampling_params.seed = j["seed"].get<uint32_t>();
        if (j.contains("repeatPenalty"))   g_state.sampling_params.penalty_repeat = j["repeatPenalty"].get<float>();
        if (j.contains("repeat_penalty"))  g_state.sampling_params.penalty_repeat = j["repeat_penalty"].get<float>();
        if (j.contains("frequencyPenalty"))g_state.sampling_params.penalty_freq = j["frequencyPenalty"].get<float>();
        if (j.contains("frequency_penalty"))g_state.sampling_params.penalty_freq = j["frequency_penalty"].get<float>();
        if (j.contains("presencePenalty")) g_state.sampling_params.penalty_present = j["presencePenalty"].get<float>();
        if (j.contains("presence_penalty"))g_state.sampling_params.penalty_present = j["presence_penalty"].get<float>();
        if (j.contains("penaltyLastN"))    g_state.sampling_params.penalty_last_n = j["penaltyLastN"].get<int>();
        if (j.contains("penalty_last_n"))  g_state.sampling_params.penalty_last_n = j["penalty_last_n"].get<int>();

        // DRY sampler params
        if (j.contains("dryMultiplier"))   g_state.sampling_params.dry_multiplier = j["dryMultiplier"].get<float>();
        if (j.contains("dry_multiplier"))  g_state.sampling_params.dry_multiplier = j["dry_multiplier"].get<float>();
        if (j.contains("dryBase"))         g_state.sampling_params.dry_base = j["dryBase"].get<float>();
        if (j.contains("dry_base"))        g_state.sampling_params.dry_base = j["dry_base"].get<float>();
        if (j.contains("dryAllowedLength"))g_state.sampling_params.dry_allowed_length = j["dryAllowedLength"].get<int>();
        if (j.contains("dryPenaltyLastN")) g_state.sampling_params.dry_penalty_last_n = j["dryPenaltyLastN"].get<int>();

        // XTC sampler params
        if (j.contains("xtcProbability"))  g_state.sampling_params.xtc_probability = j["xtcProbability"].get<float>();
        if (j.contains("xtc_probability")) g_state.sampling_params.xtc_probability = j["xtc_probability"].get<float>();
        if (j.contains("xtcThreshold"))    g_state.sampling_params.xtc_threshold = j["xtcThreshold"].get<float>();
        if (j.contains("xtc_threshold"))   g_state.sampling_params.xtc_threshold = j["xtc_threshold"].get<float>();

        rebuild_sampler();
        LOGI("Sampler params updated");
        return JNI_TRUE;

    } catch (const std::exception & e) {
        LOGE("Failed to parse sampler params JSON: %s", e.what());
        tn_error_set_last(TN_ERR_INVALID_PARAM, "InvalidParam", e.what());
        return JNI_FALSE;
    }
}

// Включает перевод иероглифов в скобках для следующих генераций (см.
// gloss_grammar). Вызывающий включает его для разговора и выключает для всего
// остального; сэмплер пересобирается перед каждой генерацией, так что
// изменение вступает в силу со следующей.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetConversationGloss(
        JNIEnv *, jobject, jboolean on) {
    g_state.gloss_requested = (on == JNI_TRUE);
    mark_sampler_dirty();
}

// Текст, который штраф DRY должен «помнить» в СЛЕДУЮЩЕЙ генерации разговора
// (см. место подачи после rebuild_sampler в nativeGenerateStreamMultiTurn).
// Разовый: следующая генерация разговора забирает его и очищает. Сам DRY
// включает вызывающий (dry_multiplier в nativeUpdateSamplerParams); без него
// поданный текст ни на что не влияет.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetDryHistory(
        JNIEnv * env, jobject, jstring jtext) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * cstr = env->GetStringUTFChars(jtext, nullptr);
    g_state.dry_history = cstr ? std::string(cstr) : std::string();
    if (cstr) env->ReleaseStringUTFChars(jtext, cstr);
}

// Записи хода, разобранные на подписи и содержание: JSON
// {"recall": "...", "lines": [{"s": подпись, "c": содержание}]} (см.
// record_splice.h). Разовое задание следующей генерации разговора.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetRecordPlan(
        JNIEnv * env, jobject, jstring jjson) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * cstr = env->GetStringUTFChars(jjson, nullptr);
    g_state.record_plan = cstr ? std::string(cstr) : std::string();
    if (cstr) env->ReleaseStringUTFChars(jjson, cstr);
}

// Живой отвод слоя по реплике собеседника (state_read.h, «ЖИВОЙ ОТВОД») —
// разовое задание следующей генерации разговора: сложить выход слоя layer по
// токенам segment, пока обсчитывается запрос. segment — конец текста последнего
// сообщения собеседника в запросе (реплика или её часть после подписи); где он
// в запросе, движок ищет сам. layer < 0 — задания нет: прежний итог остаётся,
// следующая генерация отвод не взводит. Задание с layer >= 0 стирает прежний
// итог сразу: итог всегда относится к последнему заданию.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetLiveRead(
        JNIEnv * env, jobject, jint layer, jstring jsegment, jint outputTokens) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    g_state.output_prefix = (int) outputTokens;
    const char * cstr = env->GetStringUTFChars(jsegment, nullptr);
    g_state.live_segment = cstr ? std::string(cstr) : std::string();
    if (cstr) env->ReleaseStringUTFChars(jsegment, cstr);
    g_state.live_layer = (int) layer;
    if (layer >= 0) {
        g_state.live_mean.clear();
        g_state.live_why = "генерация с заданием не начиналась";
    }
}

// Итог последнего взведённого отвода: среднее слоя по токенам реплики; пусто —
// не прочитано, причина — nativeGetLiveReadWhy.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeTakeLiveRead(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    jfloatArray out = env->NewFloatArray((jsize) g_state.live_mean.size());
    if (out && !g_state.live_mean.empty())
        env->SetFloatArrayRegion(out, 0, (jsize) g_state.live_mean.size(), g_state.live_mean.data());
    return out;
}

// Почему последний отвод не прочитал; пусто — прочитал.
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetLiveReadWhy(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    return safe_new_string_utf(env, g_state.live_why.c_str());
}

// Папка кусков этой загрузки и отпечаток загрузки, с которым куски сверяются
// (см. record_splice.h). Пустой путь — склейки нет.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetRecordChunkDir(
        JNIEnv * env, jobject, jstring jpath, jstring jidentity) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    const char * identity = env->GetStringUTFChars(jidentity, nullptr);
    g_state.chunk_dir = path ? path : "";
    g_state.chunk_identity = identity ? identity : "";
    if (path) env->ReleaseStringUTFChars(jpath, path);
    if (identity) env->ReleaseStringUTFChars(jidentity, identity);
}

// Потолок папки кусков. Объявленное число, не подобранное: кусок строки в
// ~30 токенов весит около 2,4 МБ, то есть это около двухсот строк.
static const uint64_t CHUNK_DIR_CAP_BYTES = 512ull * 1024 * 1024;

// Обсчитать куски для строк записей (JSON-массив строк) и положить в папку
// кусков. Годный кусок не пересчитывается. Стена держится в своей
// последовательности между вызовами; finish — последний вызов, стена
// убирается и папка подрезается до потолка.
//
// Звать порциями по несколько строк: между порциями зовущий сверяется со
// сторожем. Остановка (nativeStopGeneration) прерывает между строками.
//
// ЧЕГО НЕ УМЕЕТ: первый вызов, когда стены в разговоре нет, обсчитывает её
// целиком (больше тысячи токенов), и остановка этого обсчёта не прерывает.
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeBuildRecordChunks(
        JNIEnv * env, jobject, jstring jlines, jboolean finish) {
    GenHold hold;
    nlohmann::json out;
    const char * cstr = env->GetStringUTFChars(jlines, nullptr);
    std::string lines_json = cstr ? cstr : "";
    if (cstr) env->ReleaseStringUTFChars(jlines, cstr);

    auto reply = [&](const char * why) {
        if (why) out["why"] = why;
        return safe_new_string_utf(env, out.dump().c_str());
    };
    if (!g_state.model || !g_state.ctx) return reply("модель не загружена");
    fit_threads_to_place(cpu_place_read());
    if (!g_state.splice_ready) return reply("у модели Mamba-слои: куски не вставить");
    if (g_state.chunk_dir.empty()) return reply("папка кусков не задана");
    if (g_state.system_prompt.empty()) return reply("стены нет");
    const auto wall = wall_tokens(g_state.system_prompt);
    if (wall.empty()) return reply("стена не собирается шаблоном");

    g_state.cancel_flag = false;
    if (!record_splice::ensure_wall(g_state.ctx, wall, g_state.prev_prompt_tokens, g_state.n_past)) {
        return reply("сбой движка на стене");
    }
    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    int built = 0, kept = 0, failed = 0;
    bool stopped = false;
    try {
        for (auto & item : nlohmann::json::parse(lines_json)) {
            if (g_state.cancel_flag.load()) { stopped = true; break; }
            const std::string line = record_splice::chunk_text(item.get<std::string>());
            const record_splice::ChunkKey key{g_state.chunk_identity, wall, record_splice::tokenize(vocab, line, false)};
            const std::string path = g_state.chunk_dir + "/" + record_splice::chunk_file_name(line);
            std::vector<uint8_t> bytes;
            if (record_splice::read_file(path, bytes) && record_splice::chunk_matches(bytes, key)) {
                kept++;
                continue;
            }
            if (record_splice::build_chunk(g_state.ctx, key, bytes) && record_splice::write_file(path, bytes)) built++;
            else failed++;
        }
    } catch (...) {
        out["why"] = "строки не разобраны";
    }
    out["built"] = built;
    out["kept"] = kept;
    out["failed"] = failed;
    out["stopped"] = stopped;
    if (finish || stopped) {
        llama_memory_seq_rm(llama_get_memory(g_state.ctx), record_splice::SEQ_WALL, -1, -1);
        uint64_t total = 0;
        out["removed"] = record_splice::enforce_cap(g_state.chunk_dir, CHUNK_DIR_CAP_BYTES, total);
        out["total_bytes"] = total;
    }
    return safe_new_string_utf(env, out.dump().c_str());
}

// Среднее выхода слоя layer по токенам tail в тексте wall + head + tail (см.
// state_read.h). wall — со служебным началом, head и tail — без. Пустой
// массив — не прочитано, причина — nativeGetLastReadWhy.
//
// ПОСЛЕ ЧТЕНИЯ РАЗГОВОР НЕОБСЧИТАН. Чтение очищает память контекста и
// оставляет в ней свой текст. Поэтому здесь же снимается всё, на чём держится
// переиспользование обсчитанного (prev_prompt_tokens, n_past, длина стены):
// следующий ход разговора пойдёт как первый после загрузки — стена с диска,
// остальное заново. Так же, как ход после ночи у модели с Mamba-слоями.
//
// Сторож проверяется на границе пачки и перед выдачей результата. Время
// читается под GenHold, поэтому ожидание замка не включается в отсчёт.
extern "C" JNIEXPORT jfloatArray JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeReadLayerMean(
        JNIEnv * env, jobject, jstring jwall, jstring jhead, jstring jtail, jint layer, jobject guard) {
    GenHold hold;
    const jmethodID check = env->GetMethodID(env->GetObjectClass(guard), "test", "(J)Z");
    if (!check) return nullptr;
    bool stopped = false;
    const auto stop = [&]() {
        if (stopped) return true;
        const jlong elapsed = boottime_ms() - (g_state.hold_stamp.load() >> 8);
        stopped = env->CallBooleanMethod(guard, check, elapsed) || env->ExceptionCheck();
        return stopped;
    };
    auto str = [&](jstring j) {
        const char * c = env->GetStringUTFChars(j, nullptr);
        std::string v = c ? c : "";
        if (c) env->ReleaseStringUTFChars(j, c);
        return v;
    };
    const std::string wall = str(jwall), head = str(jhead), tail = str(jtail);
    auto fail = [&](const std::string & why) {
        g_state.last_read_why = why;
        return env->NewFloatArray(0);
    };
    if (stop()) return env->ExceptionCheck() ? nullptr : fail("чтение остановлено");
    if (!g_state.model || !g_state.ctx) return fail("модель не загружена");
    fit_threads_to_place(cpu_place_read());

    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    const state_read::Split cut = state_read::split(vocab, wall, head, tail);
    if (!cut.ok) return fail("граница отрезка сдвинута токенизатором");

    const state_read::Result r = state_read::read_mean(
        g_state.ctx, g_state.read_hook, cut.head, cut.seg, (int)layer, (int)llama_n_batch(g_state.ctx), stop);

    llama_memory_clear(llama_get_memory(g_state.ctx), true);
    g_state.prev_prompt_tokens.clear();
    g_state.n_past = 0;
    g_state.n_system_tokens = 0;

    if (stop()) return env->ExceptionCheck() ? nullptr : fail("чтение остановлено");
    if (r.mean.empty()) return fail(r.why);
    g_state.last_read_why.clear();
    jfloatArray out = env->NewFloatArray((jsize)r.mean.size());
    if (out) env->SetFloatArrayRegion(out, 0, (jsize)r.mean.size(), r.mean.data());
    return out;
}

// Почему последнее чтение (nativeReadLayerMean) не удалось; пусто — удалось.
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetLastReadWhy(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    return safe_new_string_utf(env, g_state.last_read_why.c_str());
}

// Отчёт о записях последней генерации разговора (см. plan_splice).
// Как и отчёт первого шага, не ждёт идущую генерацию.
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetRecordReport(JNIEnv * env, jobject) {
    std::unique_lock<std::mutex> lock(g_state.gen_mutex, std::try_to_lock);
    if (!lock.owns_lock()) return safe_new_string_utf(env, "{\"why\":\"идёт генерация — отчёт сейчас перепишется\"}");
    std::string copy = g_state.last_record_report;
    lock.unlock();
    return safe_new_string_utf(env, copy.c_str());
}

// Сколько токенов поданного текста прошло через цепочку в последней генерации
// разговора; 0 — текста не было (или модели не было).
extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetLastDryFed(JNIEnv *, jobject) {
    return (jint)g_state.last_dry_fed;
}

// Заменяет logit_bias вызывающего целиком. Запрет письменностей здесь не
// затрагивается — он хранится отдельно (поле script_ban). После загрузки
// модели список вызывающего пуст, см. nativeLoadModel.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetLogitBias(
        JNIEnv * env, jobject, jstring jbiasJson) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    const char * json_cstr = env->GetStringUTFChars(jbiasJson, nullptr);
    std::string json_str(json_cstr);
    env->ReleaseStringUTFChars(jbiasJson, json_cstr);

    try {
        auto j = json::parse(json_str);

        g_state.sampling_params.logit_bias.clear();

        if (j.is_object()) {
            for (auto & [key, val] : j.items()) {
                llama_logit_bias bias;
                // Key can be token ID or token string
                try {
                    bias.token = std::stoi(key);
                } catch (...) {
                    // Try to tokenize the string to get token ID
                    auto tokens = tokenize_string(key, false);
                    if (!tokens.empty()) {
                        bias.token = tokens[0];
                    } else {
                        continue;
                    }
                }
                bias.bias = val.get<float>();
                g_state.sampling_params.logit_bias.push_back(bias);
            }
        } else if (j.is_array()) {
            for (auto & item : j) {
                if (item.contains("token") && item.contains("bias")) {
                    llama_logit_bias bias;
                    auto token_val = item["token"];
                    if (token_val.is_number()) {
                        bias.token = token_val.get<int>();
                    } else if (token_val.is_string()) {
                        auto tokens = tokenize_string(token_val.get<std::string>(), false);
                        if (!tokens.empty()) {
                            bias.token = tokens[0];
                        } else {
                            continue;
                        }
                    }
                    bias.bias = item["bias"].get<float>();
                    g_state.sampling_params.logit_bias.push_back(bias);
                }
            }
        }

        rebuild_sampler();
        LOGI("Logit bias set: %zu entries", g_state.sampling_params.logit_bias.size());

    } catch (const std::exception & e) {
        LOGE("Failed to parse logit bias JSON: %s", e.what());
    }
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetStateSize(JNIEnv *, jobject) {
    if (!g_state.ctx) return 0;
    return (jlong)llama_state_get_size(g_state.ctx);
}

extern "C" JNIEXPORT jfloat JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetContextUsage(JNIEnv *, jobject) {
    return (jfloat)get_context_usage();
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeStateSaveToFile(
        JNIEnv * env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    if (!g_state.ctx) return JNI_FALSE;

    // У модели с Mamba-слоями точка — снимок ленты, а не полное состояние
    // (почему — «СНИМОК ЛЕНТЫ» у ribbon_snap_take).
    if (!g_state.tail_cut_ok) {
        if (g_state.ribbon_snap_tokens.empty()) {
            LOGW("State save refused: снимка ленты ещё нет (у модели с Mamba-слоями точка — только он)");
            return JNI_FALSE;
        }
        const char * spath = env->GetStringUTFChars(jpath, nullptr);
        const bool sok = ribbon_snap_write(spath);
        LOGI("State save to %s: %s (%zu tokens, снимок ленты)",
             spath, sok ? "success" : "failed", g_state.ribbon_snap_tokens.size());
        env->ReleaseStringUTFChars(jpath, spath);
        return sok ? JNI_TRUE : JNI_FALSE;
    }

    // Сохранять нечего.
    if (g_state.n_past <= 0) {
        LOGW("State save refused: nothing evaluated yet");
        return JNI_FALSE;
    }

    // Список токенов обязан описывать ровно тот кэш, который пишется на диск.
    // try_context_shift чистит prev_prompt_tokens, а n_past оставляет большим —
    // такая точка поднялась бы молча и с неверным n_past. Лучше отказ.
    if ((int)g_state.prev_prompt_tokens.size() != g_state.n_past) {
        LOGE("State save refused: token list %zu != n_past %d",
             g_state.prev_prompt_tokens.size(), g_state.n_past);
        return JNI_FALSE;
    }

    const char * path = env->GetStringUTFChars(jpath, nullptr);
    bool ok = llama_state_save_file(g_state.ctx, path,
                                     g_state.prev_prompt_tokens.data(),
                                     g_state.prev_prompt_tokens.size());
    LOGI("State save to %s: %s (%d tokens)",
         path, ok ? "success" : "failed", g_state.n_past);
    env->ReleaseStringUTFChars(jpath, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeStateLoadFromFile(
        JNIEnv * env, jobject, jstring jpath) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    if (!g_state.ctx) return JNI_FALSE;

    const char * path = env->GetStringUTFChars(jpath, nullptr);

    // У модели с Mamba-слоями точка — снимок ленты: он ложится и в память
    // процесса, и в контекст (см. «СНИМОК ЛЕНТЫ» у ribbon_snap_take).
    if (!g_state.tail_cut_ok) {
        std::string why;
        bool sok = ribbon_snap_read(path, why);
        if (sok && !ribbon_snap_put()) { sok = false; why = "движок не принял снимок"; }
        if (sok) {
            LOGI("State loaded from %s: %d tokens (снимок ленты)", path, g_state.n_past);
        } else {
            llama_memory_t smem = llama_get_memory(g_state.ctx);
            if (smem) llama_memory_clear(smem, true);
            g_state.prev_prompt_tokens.clear();
            g_state.n_past = 0;
            LOGE("Failed to load state from %s: %s", path, why.c_str());
        }
        env->ReleaseStringUTFChars(jpath, path);
        return sok ? JNI_TRUE : JNI_FALSE;
    }

    size_t n_token_count = 0;
    std::vector<llama_token> loaded(llama_n_ctx(g_state.ctx));

    bool ok = llama_state_load_file(g_state.ctx, path,
                                     loaded.data(),
                                     loaded.size(),
                                     &n_token_count);

    if (ok && n_token_count > 0) {
        loaded.resize(n_token_count);
        // Восстанавливаем именно prev_prompt_tokens: по нему на следующем ходе
        // считается совпадение префикса. Без этого совпадение выйдет нулевым,
        // и ветка "нет пригодного префикса" сотрёт только что поднятое.
        g_state.prev_prompt_tokens = loaded;
        g_state.n_past = (int)n_token_count;
        LOGI("State loaded from %s: %d tokens", path, g_state.n_past);
    } else {
        // Неполный подъём оставляет кэш в неизвестном состоянии. Чистим, чтобы
        // следующий ход честно пересчитал заново, а не генерировал поверх мусора.
        llama_memory_t mem = llama_get_memory(g_state.ctx);
        if (mem) llama_memory_clear(mem, true);
        g_state.prev_prompt_tokens.clear();
        g_state.n_past = 0;
        ok = false;
        LOGE("Failed to load state from %s", path);
    }

    env->ReleaseStringUTFChars(jpath, path);
    return ok ? JNI_TRUE : JNI_FALSE;
}

// Embedding engine: independent model + context. Runs in parallel with the
// chat engine — its own mutex, no shared state.
static struct {
    llama_model   * model = nullptr;
    llama_context * ctx   = nullptr;
    std::mutex      mutex;
} g_embed;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLoadEmbeddingModel(
        JNIEnv * env, jobject,
        jstring jpath, jint nThreads, jint nCtx) {

    if (cpu_refuses_load("EmbeddingLoad")) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(g_embed.mutex);

    if (g_embed.ctx) { llama_free(g_embed.ctx); g_embed.ctx = nullptr; }
    if (g_embed.model) { llama_model_free(g_embed.model); g_embed.model = nullptr; }

    const char * path = env->GetStringUTFChars(jpath, nullptr);

    auto mparams = llama_model_default_params();
    mparams.use_mmap = true;

    g_embed.model = llama_model_load_from_file(path, mparams);
    env->ReleaseStringUTFChars(jpath, path);

    if (!g_embed.model) {
        LOGE("Failed to load embedding model");
        return JNI_FALSE;
    }

    auto cparams = llama_context_default_params();
    cparams.n_ctx = nCtx > 0 ? nCtx : 512;
    cparams.n_threads = nThreads > 0 ? nThreads : tn_thread_config_for_mode((tn_thread_mode)g_state.thread_mode).n_threads_batch;
    cparams.n_threads_batch = cparams.n_threads;
    cparams.n_batch = 512;
    cparams.embeddings = true;

    g_embed.ctx = llama_init_from_model(g_embed.model, cparams);
    if (!g_embed.ctx) {
        LOGE("Failed to create embedding context");
        llama_model_free(g_embed.model);
        g_embed.model = nullptr;
        return JNI_FALSE;
    }

    LOGI("Embedding model loaded (ctx=%d)", nCtx);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeEncodeText(
        JNIEnv * env, jobject,
        jstring jtext, jboolean normalize, jobject callback) {

    std::lock_guard<std::mutex> lock(g_embed.mutex);

    ensure_embed_callback_methods(env, callback);

    if (!g_embed.model || !g_embed.ctx) {
        jstring jerr = env->NewStringUTF("Embedding model not loaded");
        env->CallVoidMethod(callback, g_embed_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    const char * text_cstr = env->GetStringUTFChars(jtext, nullptr);
    std::string text(text_cstr);
    env->ReleaseStringUTFChars(jtext, text_cstr);

    const llama_vocab * vocab = llama_model_get_vocab(g_embed.model);
    int n_tokens_max = text.size() + 256;
    std::vector<llama_token> tokens(n_tokens_max);
    int n = llama_tokenize(vocab, text.c_str(), text.size(),
                           tokens.data(), tokens.size(), true, true);
    if (n < 0) {
        tokens.resize(-n);
        n = llama_tokenize(vocab, text.c_str(), text.size(),
                           tokens.data(), tokens.size(), true, true);
    }
    tokens.resize(std::max(0, n));

    if (tokens.empty()) {
        jstring jerr = env->NewStringUTF("Failed to tokenize text");
        env->CallVoidMethod(callback, g_embed_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    llama_memory_clear(llama_get_memory(g_embed.ctx), true);

    llama_batch batch = llama_batch_init(tokens.size(), 0, 1);
    for (size_t i = 0; i < tokens.size(); i++) {
        common_batch_add(batch, tokens[i], i, {0}, i == tokens.size() - 1);
    }

    if (llama_decode(g_embed.ctx, batch) != 0) {
        llama_batch_free(batch);
        jstring jerr = env->NewStringUTF("Failed to decode for embeddings");
        env->CallVoidMethod(callback, g_embed_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    llama_batch_free(batch);

    int n_embd = llama_model_n_embd(g_embed.model);
    const float * embd = llama_get_embeddings_seq(g_embed.ctx, 0);
    if (!embd) {
        embd = llama_get_embeddings_ith(g_embed.ctx, tokens.size() - 1);
    }

    if (!embd) {
        jstring jerr = env->NewStringUTF("Failed to get embeddings");
        env->CallVoidMethod(callback, g_embed_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    std::vector<float> result(embd, embd + n_embd);
    if (normalize) {
        float norm = 0.0f;
        for (float v : result) norm += v * v;
        norm = std::sqrt(norm);
        if (norm > 0.0f) {
            for (float & v : result) v /= norm;
        }
    }

    jclass resultClass = env->FindClass("com/dark/gguf_lib/models/EmbeddingResult");
    if (!resultClass) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        LOGE("EmbeddingResult class not found — likely R8 stripped or wrong classloader");
        tn_error_set_last(TN_ERR_UNKNOWN, "EncodeText",
            "EmbeddingResult class not found at runtime");
        return JNI_FALSE;
    }
    jmethodID resultCtor = env->GetMethodID(resultClass, "<init>", "([F)V");
    if (!resultCtor) {
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteLocalRef(resultClass);
        LOGE("EmbeddingResult constructor signature mismatch");
        return JNI_FALSE;
    }
    jfloatArray jembd = env->NewFloatArray(n_embd);
    env->SetFloatArrayRegion(jembd, 0, n_embd, result.data());
    jobject resultObj = env->NewObject(resultClass, resultCtor, jembd);

    env->CallVoidMethod(callback, g_embed_onComplete, resultObj);

    env->DeleteLocalRef(jembd);
    env->DeleteLocalRef(resultObj);
    env->DeleteLocalRef(resultClass);

    return JNI_TRUE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeReleaseEmbeddingModel(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_embed.mutex);

    if (g_embed.ctx) { llama_free(g_embed.ctx); g_embed.ctx = nullptr; }
    if (g_embed.model) { llama_model_free(g_embed.model); g_embed.model = nullptr; }

    LOGI("Embedding model released");
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSupportsThinking(JNIEnv *, jobject) {
    if (!g_state.chat_templates) return JNI_FALSE;
    return common_chat_templates_support_enable_thinking(g_state.chat_templates.get())
           ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetThinkingEnabled(JNIEnv *, jobject, jboolean enabled) {
    g_state.thinking_enabled = (enabled == JNI_TRUE);
    LOGI("Thinking %s", g_state.thinking_enabled ? "enabled" : "disabled");
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetThreadMode(JNIEnv *, jobject, jint mode) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    if (mode < 0 || mode > 2) mode = 1;
    g_state.requested_mode = mode;
    int effective = mode;
    if (g_state.auto_mode) {
        tn_power_state st = tn_power_get_thermal_state();
        effective = (int)tn_power_recommend_mode((tn_thread_mode)mode, &st);
    }
    apply_thread_mode(effective);
    LOGI("Thread mode set: requested=%d effective=%d auto=%d",
         mode, effective, (int)g_state.auto_mode);
}

// Потоков на выдачу (см. apply_thread_mode, «ПОТОКИ НА ВЫДАЧУ»); 0 — как
// решил движок. Применяется сразу, но не посреди генерации: ждёт её замка.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetGenerationThreads(JNIEnv *, jobject, jint n) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    g_state.gen_threads_override = n > 0 ? (int)n : 0;
    apply_thread_mode(g_state.thread_mode);
}

// Сколько потоков стоит на выдаче на деле; 0 — пулы ещё не собирались.
// БЕЗ gen_mutex: генерация держит его всё время ответа (минуты), а читает
// это экран со своего главного потока. Ожидание замка вешало экран, и
// система закрывала приложение («не отвечал системе»).
extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetGenerationThreads(JNIEnv *, jobject) {
    return (jint)g_state.gen_threads_applied.load();
}

// Время работы GenHold в мс и код из младшего байта. Ноль при простое.
// Без gen_mutex: его держит та самая работа, о которой вопрос.
static int64_t compute_sample() {
    const int64_t stamp = g_state.hold_stamp.load();
    if (stamp == 0) return 0;
    const int64_t held = boottime_ms() - (stamp >> 8);
    return ((held > 0 ? held : 0) << 8) | (stamp & 255);
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeComputeHeldMs(JNIEnv *, jobject) {
    return compute_sample() >> 8;
}

extern "C" JNIEXPORT jlong JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeComputeSample(JNIEnv *, jobject) {
    return compute_sample();
}

// Сколько мс последняя работа модели ждала замка (GenHold); -1 — работы ещё
// не было. Без gen_mutex. Последняя — любая, не обязательно того, кто спрашивает.
extern "C" JNIEXPORT jlong JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLastHoldWaitMs(JNIEnv *, jobject) {
    return (jlong)g_state.hold_wait_ms.load();
}

// Чего сборке не хватает у процессора, словом; пусто — всё есть (cpu_missing_for_build).
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeCpuMissingForBuild(JNIEnv * env, jobject) {
    return env->NewStringUTF(cpu_missing_for_build());
}

// Обсчёт запроса только на быстрых ядрах (см. apply_thread_mode). Применяется
// сразу: пулы потоков пересобираются тем же режимом.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetBatchOnFastCores(JNIEnv *, jobject, jboolean on) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    g_state.batch_on_fast_cores = on;
    apply_thread_mode(g_state.thread_mode);
}

// Power-engine surface. The Kotlin SDK polls nativeGetThermalState() at its
// own cadence (typically per-decode) and uses it to drive the auto-mode loop
// or surface the temperature in the UI.

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetThermalState(JNIEnv * env, jobject) {
    tn_power_state s = tn_power_get_thermal_state();
    char buf[256];
    snprintf(buf, sizeof(buf),
        "{\"maxTempMilliC\":%d,\"batteryTempMilliC\":%d,"
        "\"throttlingLevel\":%d,\"nZonesRead\":%d}",
        (int)s.max_temp_milli_c, (int)s.battery_temp_milli_c,
        (int)s.throttling_level, (int)s.n_zones_read);
    return env->NewStringUTF(buf);
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetAutoMode(JNIEnv *, jobject, jboolean enabled) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    bool now = (enabled == JNI_TRUE);
    bool was = g_state.auto_mode;
    g_state.auto_mode = now;
    LOGI("Auto-mode: %d -> %d", (int)was, (int)now);
    // Re-evaluate immediately so a freshly-toggled auto-mode kicks in without
    // waiting for the next nativeSetThreadMode call.
    if (now && g_state.ctx) {
        tn_power_state st = tn_power_get_thermal_state();
        int eff = (int)tn_power_recommend_mode((tn_thread_mode)g_state.requested_mode, &st);
        if (eff != g_state.thread_mode) apply_thread_mode(eff);
    } else if (!now && g_state.ctx && g_state.thread_mode != g_state.requested_mode) {
        // Auto-mode off — restore whatever the user asked for.
        apply_thread_mode(g_state.requested_mode);
    }
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeIsAutoModeEnabled(JNIEnv *, jobject) {
    return g_state.auto_mode ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetEffectiveThreadMode(JNIEnv *, jobject) {
    return (jint)g_state.thread_mode;
}

// С какими командами процессора собран и работает движок (ggml): строка
// llama_print_system_info, «NEON = 1 | DOTPROD = 1 | KLEIDIAI = 1 | …».
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSystemInfo(JNIEnv * env, jobject) {
    return env->NewStringUTF(llama_print_system_info());
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetThermalThresholds(
        JNIEnv *, jobject, jint warmMilliC, jint hotMilliC, jint critMilliC) {
    tn_power_set_thresholds((int32_t)warmMilliC,
                            (int32_t)hotMilliC,
                            (int32_t)critMilliC);
}

// Called by the Kotlin SDK between generate calls when auto-mode is enabled.
// Returns the effective mode (mirrors g_state.thread_mode) so the caller can
// surface "AUTO -> POWER_SAVING (CRITICAL)" in the UI without a second call.
extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeAutoModeTick(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_state.gen_mutex);
    if (!g_state.auto_mode) return (jint)g_state.thread_mode;
    tn_power_state st = tn_power_get_thermal_state();
    int eff = (int)tn_power_recommend_mode((tn_thread_mode)g_state.requested_mode, &st);
    if (eff != g_state.thread_mode && g_state.ctx) {
        LOGI("Auto-mode tick: %d -> %d (max_temp=%d mC, level=%d)",
             g_state.thread_mode, eff, st.max_temp_milli_c, st.throttling_level);
        apply_thread_mode(eff);
    }
    return (jint)g_state.thread_mode;
}

// Per-stage decode timings from the LAST completed generate. Returns JSON:
//   { "tokens": N, "sample_us": ..., "detok_us": ..., "stop_us": ...,
//     "decode_us": ..., "total_us": ...,
//     "ban_state": SCRIPT_BAN_*, "ban_tokens": ..., "ban_hits": ...,
//     "gloss_state": GLOSS_*, "gloss_spans": ... }
// All us values are AGGREGATE across the run; divide by tokens for per-token.
// ban_state и ban_tokens описывают запрет письменностей загруженной модели,
// ban_hits — последнюю генерацию (см. build_script_ban, count_script_ban_hit).
// gloss_state и gloss_spans — перевод иероглифов в скобках в последней
// генерации (см. gloss_grammar, count_gloss_span).
// Returns "{}" if no generate has run yet.
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetLastDecodeBreakdown(JNIEnv * env, jobject) {
    uint64_t total = g_state.last_sample_us + g_state.last_detok_us
                   + g_state.last_stop_us  + g_state.last_decode_us;
    char buf[1024];
    snprintf(buf, sizeof(buf),
        "{\"tokens\":%llu,\"sample_us\":%llu,\"detok_us\":%llu,"
        "\"stop_us\":%llu,\"decode_us\":%llu,\"total_us\":%llu,"
        "\"ban_state\":%d,\"ban_tokens\":%zu,\"ban_hits\":%llu,"
        "\"gloss_state\":%d,\"gloss_spans\":%llu,"
        "\"prompt_tokens\":%llu,\"prompt_us\":%llu,\"batch_threads\":%d,"
        "\"place_group\":\"%s\",\"place_cpus\":%d,\"place_fast\":%d,"
        "\"place_end_group\":\"%s\",\"place_end_cpus\":%d,\"place_end_fast\":%d,"
        "\"cpus_all\":%ld,\"fast_all\":%d,"
        "\"batch_threads_cfg\":%d,\"gen_threads\":%d,\"gen_threads_cfg\":%d}",
        (unsigned long long)g_state.last_decode_tokens,
        (unsigned long long)g_state.last_sample_us,
        (unsigned long long)g_state.last_detok_us,
        (unsigned long long)g_state.last_stop_us,
        (unsigned long long)g_state.last_decode_us,
        (unsigned long long)total,
        kScriptBanEnabled ? g_state.script_ban_state : SCRIPT_BAN_DISABLED,
        g_state.script_ban.size(),
        (unsigned long long)g_state.last_ban_hits,
        g_state.gloss_state,
        (unsigned long long)g_state.last_gloss_spans,
        (unsigned long long)g_state.last_prompt_eval_tokens,
        (unsigned long long)g_state.last_prompt_eval_us,
        g_state.ctx ? g_state.threads_batch_now.load() : -1,
        g_state.eval_place_start.group, g_state.eval_place_start.cpus, g_state.eval_place_start.fast,
        g_state.eval_place_end.group, g_state.eval_place_end.cpus, g_state.eval_place_end.fast,
        sysconf(_SC_NPROCESSORS_CONF), g_state.fast_cores_n,
        g_state.threads_batch_cfg.load(), g_state.threads_gen_now.load(), g_state.threads_gen_cfg.load());
    return env->NewStringUTF(buf);
}

// Larger threshold = fewer IPC calls, higher latency to first visible token.
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetTokenBatchSize(JNIEnv *, jobject, jint bytes) {
    if (bytes >= 1) g_token_batch_threshold = (size_t)bytes;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetPromptCacheDir(
        JNIEnv * env, jobject, jstring jpath) {
    const char * path = env->GetStringUTFChars(jpath, nullptr);
    g_state.prompt_cache_dir = path;
    env->ReleaseStringUTFChars(jpath, path);
    LOGI("Prompt cache dir set: %s", g_state.prompt_cache_dir.c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeWarmUp(JNIEnv *, jobject) {
    GenHold hold;
    if (!g_state.model || !g_state.ctx) return JNI_FALSE;
    fit_threads_to_place(cpu_place_read());

    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    llama_token bos = llama_vocab_bos(vocab);
    if (bos == LLAMA_TOKEN_NULL) return JNI_FALSE;

    llama_batch & sb = get_single_batch();
    common_batch_clear(sb);
    common_batch_add(sb, bos, 0, {0}, true);
    int rc = llama_decode(g_state.ctx, sb);
    llama_memory_clear(llama_get_memory(g_state.ctx), true);
    g_state.n_past = 0;
    g_state.prev_prompt_tokens.clear();
    LOGI("Manual warm-up pass complete (rc=%d)", rc);
    return rc == 0 ? JNI_TRUE : JNI_FALSE;
}

// RAG engine state — separate from g_state, has its own embedding model.
static struct {
    rag_engine_t * engine = nullptr;
    std::mutex     mutex;
} g_rag;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeCreateRagEngine(
        JNIEnv *, jobject,
        jint nThreads, jint chunkSize, jint chunkOverlap,
        jint nDims, jint topK, jint topN, jboolean lateChunking) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (g_rag.engine) {
        rag_engine_free(g_rag.engine);
        g_rag.engine = nullptr;
    }

    rag_engine_params params = rag_engine_default_params();
    if (nThreads > 0)    params.n_threads     = nThreads;
    if (chunkSize > 0)   params.chunk_size    = chunkSize;
    if (chunkOverlap >= 0) params.chunk_overlap = chunkOverlap;
    if (nDims > 0)       params.n_dims        = nDims;
    if (topK > 0)        params.top_k         = topK;
    if (topN > 0)        params.top_n         = topN;
    params.late_chunking = lateChunking;

    g_rag.engine = rag_engine_create(params);
    if (!g_rag.engine) {
        LOGE("Failed to create RAG engine");
        return JNI_FALSE;
    }

    LOGI("RAG engine created (chunks=%d, overlap=%d, dims=%d, late=%d)",
         params.chunk_size, params.chunk_overlap, params.n_dims, params.late_chunking);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLoadRagModel(
        JNIEnv * env, jobject, jstring jpath) {

    if (cpu_refuses_load("RagLoad")) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine) {
        LOGE("RAG engine not created");
        return JNI_FALSE;
    }

    const char * path = env->GetStringUTFChars(jpath, nullptr);
    int32_t rc = rag_engine_load_model(g_rag.engine, path);
    env->ReleaseStringUTFChars(jpath, path);

    if (rc != 0) {
        LOGE("Failed to load RAG embedding model (rc=%d)", rc);
        return JNI_FALSE;
    }

    LOGI("RAG embedding model loaded");
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeLoadRagModelFromFd(
        JNIEnv *, jobject, jint fd) {

    if (cpu_refuses_load("RagLoad")) return JNI_FALSE;
    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine) {
        LOGE("RAG engine not created");
        return JNI_FALSE;
    }

    int32_t rc = rag_engine_load_model_from_fd(g_rag.engine, fd);
    if (rc != 0) {
        LOGE("Failed to load RAG model from fd=%d (rc=%d)", fd, rc);
        return JNI_FALSE;
    }

    LOGI("RAG embedding model loaded from fd=%d", fd);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagIsLoaded(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);
    return (g_rag.engine && rag_engine_is_loaded(g_rag.engine)) ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagAddDocument(
        JNIEnv * env, jobject, jstring jtext, jstring jdocId) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine || !rag_engine_is_loaded(g_rag.engine)) {
        LOGE("RAG engine not ready for indexing");
        return -1;
    }

    const char * text = env->GetStringUTFChars(jtext, nullptr);
    const char * doc_id = env->GetStringUTFChars(jdocId, nullptr);

    int32_t n_chunks = rag_engine_add_document(g_rag.engine, text, doc_id);

    env->ReleaseStringUTFChars(jdocId, doc_id);
    env->ReleaseStringUTFChars(jtext, text);

    if (n_chunks < 0) {
        LOGE("Failed to add document to RAG index");
    } else {
        LOGI("RAG document added: %d chunks", n_chunks);
    }
    return n_chunks;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagRemoveDocument(
        JNIEnv * env, jobject, jstring jdocId) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine) return -1;

    const char * doc_id = env->GetStringUTFChars(jdocId, nullptr);
    int32_t rc = rag_engine_remove_document(g_rag.engine, doc_id);
    env->ReleaseStringUTFChars(jdocId, doc_id);
    return rc;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagClear(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);
    if (g_rag.engine) rag_engine_clear(g_rag.engine);
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagDocumentCount(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);
    return g_rag.engine ? rag_engine_document_count(g_rag.engine) : 0;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagChunkCount(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);
    return g_rag.engine ? rag_engine_chunk_count(g_rag.engine) : 0;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagQuery(
        JNIEnv * env, jobject, jstring jquery) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine || !rag_engine_is_loaded(g_rag.engine)) {
        return nullptr;
    }

    const char * query_cstr = env->GetStringUTFChars(jquery, nullptr);

    int32_t n_results = 0;
    rag_result * results = rag_engine_query(g_rag.engine, query_cstr, &n_results);
    env->ReleaseStringUTFChars(jquery, query_cstr);

    if (!results || n_results <= 0) {
        if (results) rag_engine_free_results(results, n_results);
        return env->NewStringUTF("[]");
    }

    // Build JSON array of results
    json arr = json::array();
    for (int32_t i = 0; i < n_results; i++) {
        arr.push_back({
            {"text",        results[i].text ? results[i].text : ""},
            {"doc_id",      results[i].doc_id ? results[i].doc_id : ""},
            {"chunk_index", results[i].chunk_index},
            {"score",       results[i].score}
        });
    }
    rag_engine_free_results(results, n_results);

    std::string json_str = arr.dump();
    return env->NewStringUTF(json_str.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagBuildPrompt(
        JNIEnv * env, jobject, jstring jquery, jstring juserPrompt) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine || !rag_engine_is_loaded(g_rag.engine)) {
        return nullptr;
    }

    const char * query = env->GetStringUTFChars(jquery, nullptr);
    const char * user_prompt = env->GetStringUTFChars(juserPrompt, nullptr);

    char * prompt = rag_engine_build_prompt(g_rag.engine, query, user_prompt);

    env->ReleaseStringUTFChars(juserPrompt, user_prompt);
    env->ReleaseStringUTFChars(jquery, query);

    if (!prompt) return nullptr;

    jstring result = env->NewStringUTF(prompt);
    rag_engine_free_string(prompt);
    return result;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagInfo(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine) return nullptr;

    char * info = rag_engine_info_json(g_rag.engine);
    if (!info) return nullptr;

    jstring result = env->NewStringUTF(info);
    rag_engine_free_string(info);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeReleaseRagEngine(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (g_rag.engine) {
        rag_engine_free(g_rag.engine);
        g_rag.engine = nullptr;
    }
    LOGI("RAG engine released");
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagIngestBytes(
        JNIEnv * env, jobject,
        jbyteArray jbytes, jstring jmime, jstring jname, jstring jdocId) {

    if (!jbytes) return -3;

    jsize len = env->GetArrayLength(jbytes);
    if (len <= 0) return -3;

    jbyte * raw = env->GetByteArrayElements(jbytes, nullptr);
    if (!raw) return -4;

    const char * mime = jmime ? env->GetStringUTFChars(jmime, nullptr) : nullptr;
    const char * name = jname ? env->GetStringUTFChars(jname, nullptr) : nullptr;
    const char * doc_id = env->GetStringUTFChars(jdocId, nullptr);

    char * text = nullptr;
    int rc = rag_ingest_extract(
        reinterpret_cast<const uint8_t *>(raw), (size_t) len,
        mime, name, &text);

    env->ReleaseByteArrayElements(jbytes, raw, JNI_ABORT);
    if (mime) env->ReleaseStringUTFChars(jmime, mime);
    if (name) env->ReleaseStringUTFChars(jname, name);

    if (rc != 0 || !text) {
        env->ReleaseStringUTFChars(jdocId, doc_id);
        LOGW("Ingest parse failed rc=%d", rc);
        return rc < 0 ? rc : -2;
    }

    int32_t n_chunks = -1;
    {
        std::lock_guard<std::mutex> lock(g_rag.mutex);
        if (g_rag.engine && rag_engine_is_loaded(g_rag.engine)) {
            n_chunks = rag_engine_add_document(g_rag.engine, text, doc_id);
        } else {
            LOGE("Ingest: RAG engine not ready");
            n_chunks = -6;
        }
    }

    rag_ingest_free_string(text);
    env->ReleaseStringUTFChars(jdocId, doc_id);

    if (n_chunks < 0) LOGE("Ingest indexing failed: %d", n_chunks);
    else              LOGI("Ingest indexed: %d chunks", n_chunks);

    return n_chunks;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagDetectKind(
        JNIEnv * env, jobject,
        jbyteArray jbytes, jstring jmime, jstring jname) {

    const uint8_t * ptr = nullptr;
    jsize len = 0;
    jbyte * raw = nullptr;
    if (jbytes) {
        len = env->GetArrayLength(jbytes);
        if (len > 0) {
            raw = env->GetByteArrayElements(jbytes, nullptr);
            ptr = reinterpret_cast<const uint8_t *>(raw);
        }
    }
    const char * mime = jmime ? env->GetStringUTFChars(jmime, nullptr) : nullptr;
    const char * name = jname ? env->GetStringUTFChars(jname, nullptr) : nullptr;

    int kind = (int) rag_ingest_detect_kind(ptr, (size_t) len, mime, name);

    if (raw) env->ReleaseByteArrayElements(jbytes, raw, JNI_ABORT);
    if (mime) env->ReleaseStringUTFChars(jmime, mime);
    if (name) env->ReleaseStringUTFChars(jname, name);

    return kind;
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagQueryFiltered(
        JNIEnv * env, jobject, jstring jquery, jstring jdocIdPrefix) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine || !rag_engine_is_loaded(g_rag.engine)) {
        return nullptr;
    }

    const char * query_cstr = env->GetStringUTFChars(jquery, nullptr);
    const char * prefix = jdocIdPrefix ? env->GetStringUTFChars(jdocIdPrefix, nullptr) : nullptr;

    int32_t n_results = 0;
    rag_result * results = rag_engine_query_filtered(
        g_rag.engine, query_cstr, prefix, &n_results);

    env->ReleaseStringUTFChars(jquery, query_cstr);
    if (prefix) env->ReleaseStringUTFChars(jdocIdPrefix, prefix);

    if (!results || n_results <= 0) {
        if (results) rag_engine_free_results(results, n_results);
        return env->NewStringUTF("[]");
    }

    json arr = json::array();
    for (int32_t i = 0; i < n_results; i++) {
        arr.push_back({
            {"text",        results[i].text ? results[i].text : ""},
            {"doc_id",      results[i].doc_id ? results[i].doc_id : ""},
            {"chunk_index", results[i].chunk_index},
            {"score",       results[i].score}
        });
    }
    rag_engine_free_results(results, n_results);

    std::string json_str = arr.dump();
    return env->NewStringUTF(json_str.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagExtractText(
        JNIEnv * env, jobject,
        jbyteArray jbytes, jstring jmime, jstring jname) {

    if (!jbytes) return nullptr;

    jsize len = env->GetArrayLength(jbytes);
    if (len <= 0) return nullptr;

    jbyte * raw = env->GetByteArrayElements(jbytes, nullptr);
    if (!raw) return nullptr;

    const char * mime = jmime ? env->GetStringUTFChars(jmime, nullptr) : nullptr;
    const char * name = jname ? env->GetStringUTFChars(jname, nullptr) : nullptr;

    char * text = rag_engine_extract_text(
        reinterpret_cast<const uint8_t *>(raw), (int32_t) len, mime, name);

    env->ReleaseByteArrayElements(jbytes, raw, JNI_ABORT);
    if (mime) env->ReleaseStringUTFChars(jmime, mime);
    if (name) env->ReleaseStringUTFChars(jname, name);

    if (!text) return nullptr;

    jstring out = env->NewStringUTF(text);
    rag_engine_free_string(text);
    return out;
}

extern "C" JNIEXPORT jbyteArray JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagExportIndex(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine) return nullptr;

    int32_t size = 0;
    uint8_t * buf = rag_engine_export_index(g_rag.engine, &size);
    if (!buf || size <= 0) {
        if (buf) rag_engine_free_buffer(buf);
        return nullptr;
    }

    jbyteArray arr = env->NewByteArray(size);
    if (!arr) {
        rag_engine_free_buffer(buf);
        return nullptr;
    }
    env->SetByteArrayRegion(arr, 0, size, reinterpret_cast<const jbyte *>(buf));
    rag_engine_free_buffer(buf);
    LOGI("RAG index exported: %d bytes", size);
    return arr;
}

extern "C" JNIEXPORT jint JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeRagImportIndex(
        JNIEnv * env, jobject, jbyteArray jbuf) {

    std::lock_guard<std::mutex> lock(g_rag.mutex);

    if (!g_rag.engine) return -6;
    if (!jbuf) return -5;

    jsize len = env->GetArrayLength(jbuf);
    if (len <= 0) return -5;

    jbyte * raw = env->GetByteArrayElements(jbuf, nullptr);
    if (!raw) return -5;

    int32_t rc = rag_engine_import_index(
        g_rag.engine, reinterpret_cast<const uint8_t *>(raw), (int32_t) len);

    env->ReleaseByteArrayElements(jbuf, raw, JNI_ABORT);

    if (rc == 0) LOGI("RAG index imported: %d bytes", (int) len);
    else         LOGE("RAG index import failed rc=%d", rc);

    return rc;
}


// VT (Vision Token) cache state. Lazily initialised on first
// nativeVtCacheInit() call. Owned by Kotlin's GGMLEngine lifecycle.
static struct {
    vt_cache_t * cache = nullptr;
    std::mutex   mutex;
} g_vt;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheInit(
        JNIEnv * env, jobject, jstring jdir, jlong budgetBytes) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    if (g_vt.cache) {
        vt_cache_free(g_vt.cache);
        g_vt.cache = nullptr;
    }
    if (!jdir) return JNI_FALSE;
    const char * dir = env->GetStringUTFChars(jdir, nullptr);
    g_vt.cache = vt_cache_create(dir, (int64_t)budgetBytes);
    env->ReleaseStringUTFChars(jdir, dir);
    return g_vt.cache ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    if (g_vt.cache) {
        vt_cache_free(g_vt.cache);
        g_vt.cache = nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheClear(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    if (g_vt.cache) vt_cache_clear(g_vt.cache);
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheSetBudget(
        JNIEnv *, jobject, jlong bytes) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    if (g_vt.cache) vt_cache_set_budget(g_vt.cache, (int64_t)bytes);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheStatsJson(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    json info;
    if (!g_vt.cache) {
        info["initialized"] = false;
        return env->NewStringUTF(info.dump().c_str());
    }
    info["initialized"]  = true;
    info["total_bytes"]  = vt_cache_total_bytes(g_vt.cache);
    info["budget_bytes"] = vt_cache_get_budget(g_vt.cache);
    info["entry_count"]  = vt_cache_count(g_vt.cache);
    info["hits"]         = vt_cache_hits(g_vt.cache);
    info["misses"]       = vt_cache_misses(g_vt.cache);
    return env->NewStringUTF(info.dump().c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheListEntriesJson(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    if (!g_vt.cache) return env->NewStringUTF("[]");
    int32_t count = 0;
    auto * entries = vt_cache_list(g_vt.cache, &count);
    json arr = json::array();
    for (int32_t i = 0; i < count; i++) {
        char hex[VT_CACHE_HASH_BYTES * 2 + 1];
        for (int j = 0; j < VT_CACHE_HASH_BYTES; j++) {
            snprintf(hex + j*2, 3, "%02x", entries[i].hash[j]);
        }
        arr.push_back({
            {"hash",           hex},
            {"n_tokens",       entries[i].n_tokens},
            {"n_embd",         entries[i].n_embd},
            {"size_bytes",     entries[i].size_bytes},
            {"last_access_ms", entries[i].last_access_ms},
        });
    }
    vt_cache_list_free(entries);
    return env->NewStringUTF(arr.dump().c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVtCacheRemove(
        JNIEnv * env, jobject, jbyteArray jhash) {
    std::lock_guard<std::mutex> lock(g_vt.mutex);
    if (!g_vt.cache || !jhash) return JNI_FALSE;
    if (env->GetArrayLength(jhash) != VT_CACHE_HASH_BYTES) return JNI_FALSE;
    uint8_t hash[VT_CACHE_HASH_BYTES];
    env->GetByteArrayRegion(jhash, 0, VT_CACHE_HASH_BYTES, (jbyte *)hash);
    return vt_cache_remove(g_vt.cache, hash) ? JNI_TRUE : JNI_FALSE;
}

// VLM-KV cache state. Stores the LLM context state (KV cache, n_past, etc.)
// captured at the post-image-chunk boundary so subsequent queries with the
// same image + system prompt + chat template skip both the vision encoder AND
// the LLM image-prefill — TTFT drops from ~9s to a few hundred ms.
static struct {
    vlm_kv_cache_t * cache = nullptr;
    std::mutex       mutex;
} g_vkv;

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheInit(
        JNIEnv * env, jobject, jstring jdir, jlong budgetBytes) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    if (g_vkv.cache) {
        vlm_kv_cache_free(g_vkv.cache);
        g_vkv.cache = nullptr;
    }
    if (!jdir) return JNI_FALSE;
    const char * dir = env->GetStringUTFChars(jdir, nullptr);
    g_vkv.cache = vlm_kv_cache_create(dir, (int64_t)budgetBytes);
    env->ReleaseStringUTFChars(jdir, dir);
    return g_vkv.cache ? JNI_TRUE : JNI_FALSE;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    if (g_vkv.cache) {
        vlm_kv_cache_free(g_vkv.cache);
        g_vkv.cache = nullptr;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheClear(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    if (g_vkv.cache) vlm_kv_cache_clear(g_vkv.cache);
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheSetBudget(
        JNIEnv *, jobject, jlong bytes) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    if (g_vkv.cache) vlm_kv_cache_set_budget(g_vkv.cache, (int64_t)bytes);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheStatsJson(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    json info;
    if (!g_vkv.cache) {
        info["initialized"] = false;
        return env->NewStringUTF(info.dump().c_str());
    }
    info["initialized"]  = true;
    info["total_bytes"]  = vlm_kv_cache_total_bytes(g_vkv.cache);
    info["budget_bytes"] = vlm_kv_cache_get_budget(g_vkv.cache);
    info["entry_count"]  = vlm_kv_cache_count(g_vkv.cache);
    info["hits"]         = vlm_kv_cache_hits(g_vkv.cache);
    info["misses"]       = vlm_kv_cache_misses(g_vkv.cache);
    return env->NewStringUTF(info.dump().c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheListEntriesJson(JNIEnv * env, jobject) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    if (!g_vkv.cache) return env->NewStringUTF("[]");
    int32_t count = 0;
    auto * entries = vlm_kv_cache_list(g_vkv.cache, &count);
    json arr = json::array();
    for (int32_t i = 0; i < count; i++) {
        char hex[VLM_KV_CACHE_HASH_BYTES * 2 + 1];
        for (int j = 0; j < VLM_KV_CACHE_HASH_BYTES; j++) {
            snprintf(hex + j*2, 3, "%02x", entries[i].hash[j]);
        }
        arr.push_back({
            {"hash",           hex},
            {"n_tokens",       entries[i].n_tokens},
            {"size_bytes",     entries[i].size_bytes},
            {"last_access_ms", entries[i].last_access_ms},
        });
    }
    vlm_kv_cache_list_free(entries);
    return env->NewStringUTF(arr.dump().c_str());
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmKvCacheRemove(
        JNIEnv * env, jobject, jbyteArray jhash) {
    std::lock_guard<std::mutex> lock(g_vkv.mutex);
    if (!g_vkv.cache || !jhash) return JNI_FALSE;
    if (env->GetArrayLength(jhash) != VLM_KV_CACHE_HASH_BYTES) return JNI_FALSE;
    uint8_t hash[VLM_KV_CACHE_HASH_BYTES];
    env->GetByteArrayRegion(jhash, 0, VLM_KV_CACHE_HASH_BYTES, (jbyte *)hash);
    return vlm_kv_cache_remove(g_vkv.cache, hash) ? JNI_TRUE : JNI_FALSE;
}

// ── Backend diagnostics ─────────────────────────────────────────────────
//
// Lists every ggml backend that auto-registered at startup. Purely
// informational — does NOT route ops to GPU. Per-op routing requires
// upstream llama.cpp changes (ggml_backend_sched configured with the
// right backend set, plus an op-routing callback) and is intentionally
// not exposed here. See VLM.md "What's NOT shipping yet" for the
// trade-off discussion.
extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeListBackendsJson(JNIEnv * env, jobject) {
    ensure_backend_init();

    json regs   = json::array();
    json devs   = json::array();

    const size_t n_reg = ggml_backend_reg_count();
    for (size_t i = 0; i < n_reg; i++) {
        ggml_backend_reg_t r = ggml_backend_reg_get(i);
        if (!r) continue;
        const char * name = ggml_backend_reg_name(r);
        regs.push_back({ {"name", name ? name : "?"} });
    }

    const size_t n_dev = ggml_backend_dev_count();
    for (size_t i = 0; i < n_dev; i++) {
        ggml_backend_dev_t d = ggml_backend_dev_get(i);
        if (!d) continue;

        ggml_backend_dev_props p{};
        ggml_backend_dev_get_props(d, &p);

        const char * type_str = "?";
        switch (p.type) {
            case GGML_BACKEND_DEVICE_TYPE_CPU:   type_str = "cpu";   break;
            case GGML_BACKEND_DEVICE_TYPE_GPU:   type_str = "gpu";   break;
            case GGML_BACKEND_DEVICE_TYPE_IGPU:  type_str = "igpu";  break;
            case GGML_BACKEND_DEVICE_TYPE_ACCEL: type_str = "accel"; break;
        }

        devs.push_back({
            {"name",         p.name        ? p.name        : "?"},
            {"description",  p.description ? p.description : ""},
            {"type",         type_str},
            {"memory_free",  (uint64_t)p.memory_free},
            {"memory_total", (uint64_t)p.memory_total},
            {"async",        p.caps.async},
            {"events",       p.caps.events},
        });
    }

    json out;
    out["backends"] = regs;
    out["devices"]  = devs;
    return env->NewStringUTF(out.dump().c_str());
}

// VLM (Vision Language Model) state. The mtmd projector context binds n_threads
// at init time; if the caller switches thread mode after loading, the projector
// keeps the old count. Reload via releaseVlmProjector() + loadVlmProjector() to
// pick up the new mode.
static struct {
    mtmd_context * ctx = nullptr;
    std::mutex     mutex;
} g_vlm;

// imageMinTokens / imageMaxTokens (-1 = model default) cap the mmproj token
// budget for the *overview* image. For LFM2-VL the per-tile count is a
// compile-time constant in clip.cpp; lowering imageMaxTokens does not cap it.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmLoadProjector(
        JNIEnv * env, jobject, jstring jpath, jint nThreads,
        jint imageMinTokens, jint imageMaxTokens) {

    std::lock_guard<std::mutex> lock(g_vlm.mutex);

    if (!g_state.model) {
        LOGE("VLM: text model must be loaded first");
        return JNI_FALSE;
    }

    if (g_vlm.ctx) {
        mtmd_free(g_vlm.ctx);
        g_vlm.ctx = nullptr;
    }

    const char * path = env->GetStringUTFChars(jpath, nullptr);

    auto params = mtmd_context_params_default();
    // Vulkan ViT is wired through (clip.cpp registers GPU + allocates
    // weights on GPU buft → 1 split, architecturally clean) but Adreno
    // 810 TDRs the queue on sustained compute regardless of memory
    // layout or attention shader. Same vk::DeviceLostError after ~6s in
    // every config we tried. Driver-level limit, not a userspace fix.
    //
    // Hard-disabled here. Ship CPU ViT (~50 s pre-warm, stable). All the
    // SDK infra above (HardwareEngine, VlmEncoder, clip.cpp Vulkan path)
    // stays in place — just doesn't get exercised on this device. When
    // we ship on hardware with usable Vulkan compute (newer Adreno,
    // Mali, desktop), flip to true and it just works.
    params.use_gpu          = false;
    params.flash_attn_type  = LLAMA_FLASH_ATTN_TYPE_AUTO;
    params.n_threads     = nThreads > 0
        ? nThreads
        : tn_thread_config_for_mode((tn_thread_mode)g_state.thread_mode).n_threads_batch;
    params.print_timings = false;
    params.warmup        = true;
    if (imageMinTokens > 0) params.image_min_tokens = imageMinTokens;
    if (imageMaxTokens > 0) params.image_max_tokens = imageMaxTokens;

    g_vlm.ctx = mtmd_init_from_file(path, g_state.model, params);
    env->ReleaseStringUTFChars(jpath, path);

    if (!g_vlm.ctx) {
        LOGE("VLM: failed to load projector");
        return JNI_FALSE;
    }

    LOGI("VLM: projector loaded (vision=%d, audio=%d, img_tokens=[%d..%d], threads=%d)",
         mtmd_support_vision(g_vlm.ctx), mtmd_support_audio(g_vlm.ctx),
         imageMinTokens, imageMaxTokens, params.n_threads);
    return JNI_TRUE;
}

extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmLoadProjectorFromFd(
        JNIEnv * env, jobject thiz, jint fd, jint nThreads,
        jint imageMinTokens, jint imageMaxTokens) {

    if (fd < 0) {
        LOGE("VLM: invalid file descriptor: %d", fd);
        return JNI_FALSE;
    }

    int owned_fd = dup(fd);
    if (owned_fd < 0) {
        LOGE("VLM: dup() failed for fd %d: %s", fd, strerror(errno));
        return JNI_FALSE;
    }

    if (lseek(owned_fd, 0, SEEK_CUR) == (off_t)-1) {
        LOGE("VLM: fd %d is not seekable: %s", fd, strerror(errno));
        close(owned_fd);
        return JNI_FALSE;
    }

    char fd_path[64];
    snprintf(fd_path, sizeof(fd_path), "/proc/self/fd/%d", owned_fd);
    jstring  jpath  = env->NewStringUTF(fd_path);
    jboolean result = Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmLoadProjector(
        env, thiz, jpath, nThreads, imageMinTokens, imageMaxTokens);
    env->DeleteLocalRef(jpath);

    close(owned_fd);
    return result;
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmRelease(JNIEnv *, jobject) {
    std::lock_guard<std::mutex> lock(g_vlm.mutex);
    if (g_vlm.ctx) {
        mtmd_free(g_vlm.ctx);
        g_vlm.ctx = nullptr;
        LOGI("VLM: projector released");
    }
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmGetInfo(JNIEnv * env, jobject) {
    if (!g_vlm.ctx) return env->NewStringUTF("{}");

    json info;
    info["supports_vision"] = mtmd_support_vision(g_vlm.ctx);
    info["supports_audio"]  = mtmd_support_audio(g_vlm.ctx);
    info["default_marker"]  = mtmd_default_marker();

    std::string s = info.dump();
    return env->NewStringUTF(s.c_str());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmGetDefaultMarker(JNIEnv * env, jobject) {
    return env->NewStringUTF(mtmd_default_marker());
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetMemoryStatsJson(JNIEnv * env, jobject) {
    json info;

    info["model_mb"]      = g_state.model ? (double)llama_model_size(g_state.model) / (1024.0 * 1024.0) : 0.0;
    info["kv_cache_mb"]   = g_state.ctx   ? (double)llama_state_get_size(g_state.ctx) / (1024.0 * 1024.0) : 0.0;
    info["current_rss_mb"]   = (double)read_proc_status_mb("VmRSS");
    info["peak_rss_mb"]      = (double)read_proc_status_mb("VmHWM");
    info["mem_total_mb"]     = (double)read_mem_total_mb();
    info["mem_available_mb"] = (double)read_mem_available_mb();

    if (g_state.ctx) {
        const int n_ctx_total = (int)llama_n_ctx(g_state.ctx);
        info["n_ctx"]   = n_ctx_total;
        info["n_used"]  = g_state.n_past;
        info["context_usage_pct"] = n_ctx_total > 0 ? 100.0 * (double)g_state.n_past / (double)n_ctx_total : 0.0;
    } else {
        info["n_ctx"]  = 0;
        info["n_used"] = 0;
        info["context_usage_pct"] = 0.0;
    }

    info["thread_mode"]       = g_state.thread_mode;
    info["vt_cache_init"]     = g_vt.cache != nullptr;
    info["vlm_kv_cache_init"] = g_vkv.cache != nullptr;
    info["vlm_loaded"]        = g_vlm.ctx != nullptr;
    info["model_loaded"]      = g_state.model != nullptr;

    std::string s = info.dump();
    return safe_new_string_utf(env, s.c_str());
}

// Run ONLY the vision encoder for an image and store the embeddings in the
// VT cache. Skips the LLM context entirely — no llama_decode, no token
// generation. Use to pre-warm the VT cache so the first user query against a
// known image hits the cache and skips the ~9s ViT pass.
//
// vtKey must be 32 bytes (typically the same SHA256 the host would later pass
// to nativeVlmGenerateStream). Returns true on successful encode + cache
// store.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmPrecomputeVisionEmbeddings(
        JNIEnv * env, jobject,
        jbyteArray jImageData,
        jbyteArray jVtKey,
        jint imageQuality) {

    GenHold hold;

    if (!g_state.model || !g_state.ctx) {
        LOGE("VlmPrecompute: text model not loaded (need n_embd_inp)");
        return JNI_FALSE;
    }
    if (!g_vlm.ctx) {
        LOGE("VlmPrecompute: projector not loaded");
        return JNI_FALSE;
    }
    if (!g_vt.cache) {
        LOGE("VlmPrecompute: VT cache not initialised");
        return JNI_FALSE;
    }
    if (!jImageData || !jVtKey) return JNI_FALSE;
    if (env->GetArrayLength(jVtKey) != VT_CACHE_HASH_BYTES) {
        LOGE("VlmPrecompute: vtKey must be %d bytes", VT_CACHE_HASH_BYTES);
        return JNI_FALSE;
    }

    uint8_t vt_key[VT_CACHE_HASH_BYTES];
    env->GetByteArrayRegion(jVtKey, 0, VT_CACHE_HASH_BYTES, (jbyte *)vt_key);

    const int img_len = env->GetArrayLength(jImageData);
    std::vector<unsigned char> img_buf((size_t)img_len);
    env->GetByteArrayRegion(jImageData, 0, img_len, (jbyte *)img_buf.data());

    mtmd_bitmap * bmp = mtmd_helper_bitmap_init_from_buf(
        g_vlm.ctx, img_buf.data(), img_buf.size());
    if (!bmp) {
        LOGE("VlmPrecompute: failed to decode image");
        return JNI_FALSE;
    }
    bmp = apply_image_quality(bmp, (int)imageQuality);

    // Use the bare image marker so mtmd_tokenize emits exactly one image
    // chunk (plus possibly an empty text chunk). No chat template, no system
    // prompt — this is purely a vision-encoder warm-up and the cache key is
    // the host's responsibility to keep consistent with later generation.
    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    mtmd_input_text input_text;
    input_text.text          = mtmd_default_marker();
    input_text.add_special   = false;
    input_text.parse_special = true;

    const mtmd_bitmap * bitmap_ptrs[1] = { bmp };
    int32_t tok_result = mtmd_tokenize(g_vlm.ctx, chunks, &input_text, bitmap_ptrs, 1);
    mtmd_bitmap_free(bmp);

    if (tok_result != 0) {
        mtmd_input_chunks_free(chunks);
        LOGE("VlmPrecompute: tokenization failed (%d)", tok_result);
        return JNI_FALSE;
    }

    const int32_t n_embd_inp = llama_model_n_embd_inp(g_state.model);
    bool stored = false;

    const size_t n_chunks_total = mtmd_input_chunks_size(chunks);
    for (size_t ci = 0; ci < n_chunks_total; ci++) {
        const mtmd_input_chunk * chunk = mtmd_input_chunks_get(chunks, ci);
        if (mtmd_input_chunk_get_type(chunk) == MTMD_INPUT_CHUNK_TYPE_TEXT) continue;

        const int32_t n_tok = (int32_t)mtmd_input_chunk_get_n_tokens(chunk);

        const int64_t t0 = llama_time_us();
        int32_t enc_ret = mtmd_encode_chunk(g_vlm.ctx, chunk);
        const int64_t enc_ms = (llama_time_us() - t0) / 1000;

        if (enc_ret != 0) {
            LOGE("VlmPrecompute: encode_chunk failed (%d)", enc_ret);
            break;
        }

        float * embd = mtmd_get_output_embd(g_vlm.ctx);
        if (!embd) {
            LOGE("VlmPrecompute: get_output_embd returned null");
            break;
        }

        stored = vt_cache_store(g_vt.cache, vt_key, embd, n_tok, n_embd_inp);
        LOGI("VlmPrecompute: encoded + cached %d tokens × %d embd in %lldms (stored=%d)",
             n_tok, n_embd_inp, (long long)enc_ms, (int)stored);
        break;  // first image chunk is the whole image; no need to scan further
    }

    mtmd_input_chunks_free(chunks);
    return stored ? JNI_TRUE : JNI_FALSE;
}

// Pre-warm the VLM-KV cache. Runs the vision encoder AND the LLM
// image-prefill, captures the LLM context state at the post-image-chunk
// boundary, and stores it under [vlmKvKey]. The first user query that
// matches the same key (system prompt + chat template prefix + image)
// hits this entry, restores the state via llama_state_seq_set_data, and
// jumps straight to decoding the user's question — TTFT drops from
// ~the cold time to ~hundreds of ms even on the *first* prompt.
//
// messagesJson should describe the canonical pre-warm prompt — the
// system + user-prefix-up-to-image-marker the host plans to use later.
// Anything emitted *after* the last image chunk is decoded but its KV is
// included in the saved blob, so callers should keep that suffix
// minimal/empty (e.g. "<__image__>\n").
//
// Updates BOTH the VT cache (ViT embeddings) and the VLM-KV cache when
// their respective keys are non-null. Pass null to skip a particular
// cache.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmPrecomputeKvState(
        JNIEnv * env, jobject,
        jstring   jmessagesJson,
        jbyteArray jImageData,
        jbyteArray jVtKey,           // optional, may be null
        jbyteArray jVlmKvKey,        // required
        jint       imageQuality,     // 0=LOW, 1=MEDIUM, 2=HIGH
        jobject   jCallback) {       // optional VlmPrewarmCallback, may be null

    GenHold hold;

    const auto t_start_total = std::chrono::high_resolution_clock::now();
    auto fire_error = [&](const char * msg) {
        if (jCallback && g_pw_onError) {
            jstring jmsg = env->NewStringUTF(msg);
            env->CallVoidMethod(jCallback, g_pw_onError, jmsg);
            env->DeleteLocalRef(jmsg);
        }
    };

    if (jCallback && !ensure_prewarm_callback_methods(env, jCallback)) {
        LOGW("VlmPrecomputeKv: callback class missing required methods, ignoring");
        jCallback = nullptr;
    }

    if (!g_state.model || !g_state.ctx) {
        LOGE("VlmPrecomputeKv: text model not loaded");
        fire_error("text model not loaded");
        return JNI_FALSE;
    }
    if (!g_vlm.ctx) {
        LOGE("VlmPrecomputeKv: projector not loaded");
        fire_error("projector not loaded");
        return JNI_FALSE;
    }
    if (!jVlmKvKey || env->GetArrayLength(jVlmKvKey) != VLM_KV_CACHE_HASH_BYTES) {
        LOGE("VlmPrecomputeKv: vlmKvKey must be %d bytes", VLM_KV_CACHE_HASH_BYTES);
        fire_error("vlmKvKey must be 32 bytes");
        return JNI_FALSE;
    }

    vlm_kv_cache_t * vlm_kv = nullptr;
    {
        std::lock_guard<std::mutex> lk(g_vkv.mutex);
        vlm_kv = g_vkv.cache;
    }
    if (!vlm_kv) {
        LOGE("VlmPrecomputeKv: VLM-KV cache not initialised");
        return JNI_FALSE;
    }

    uint8_t vlm_kv_key[VLM_KV_CACHE_HASH_BYTES];
    env->GetByteArrayRegion(jVlmKvKey, 0, VLM_KV_CACHE_HASH_BYTES, (jbyte *)vlm_kv_key);

    uint8_t vt_key[VT_CACHE_HASH_BYTES];
    bool    have_vt_key = false;
    if (jVtKey && env->GetArrayLength(jVtKey) == VT_CACHE_HASH_BYTES) {
        env->GetByteArrayRegion(jVtKey, 0, VT_CACHE_HASH_BYTES, (jbyte *)vt_key);
        have_vt_key = true;
    }

    // Apply chat template — same path nativeVlmGenerateStream uses, so the
    // chunks emitted by mtmd_tokenize match exactly when the host later
    // queries with the same template + system + pre-image text.
    const char * msgs_cstr = env->GetStringUTFChars(jmessagesJson, nullptr);
    std::string messages_json(msgs_cstr);
    env->ReleaseStringUTFChars(jmessagesJson, msgs_cstr);

    auto messages = parse_messages_json(messages_json);
    if (!g_state.system_prompt.empty()) {
        if (messages.empty() || messages[0].role != "system") {
            messages.insert(messages.begin(), {"system", g_state.system_prompt});
        }
    }

    chat_template_result tmpl_result;
    try {
        tmpl_result = apply_chat_template(messages, true);
    } catch (const std::exception & e) {
        LOGE("VlmPrecomputeKv: chat template error: %s", e.what());
        return JNI_FALSE;
    }

    // Decode image bytes into an mtmd_bitmap.
    const int img_len = env->GetArrayLength(jImageData);
    std::vector<unsigned char> img_buf((size_t)img_len);
    env->GetByteArrayRegion(jImageData, 0, img_len, (jbyte *)img_buf.data());

    mtmd_bitmap * bmp = mtmd_helper_bitmap_init_from_buf(
        g_vlm.ctx, img_buf.data(), img_buf.size());
    if (!bmp) {
        LOGE("VlmPrecomputeKv: failed to decode image");
        fire_error("failed to decode image");
        return JNI_FALSE;
    }
    bmp = apply_image_quality(bmp, (int)imageQuality);

    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    mtmd_input_text input_text;
    input_text.text          = tmpl_result.prompt.c_str();
    input_text.add_special   = true;
    input_text.parse_special = true;

    const mtmd_bitmap * bitmap_ptrs[1] = { bmp };
    int32_t tok_result = mtmd_tokenize(g_vlm.ctx, chunks, &input_text, bitmap_ptrs, 1);
    mtmd_bitmap_free(bmp);

    if (tok_result != 0) {
        mtmd_input_chunks_free(chunks);
        LOGE("VlmPrecomputeKv: tokenization failed (%d)", tok_result);
        return JNI_FALSE;
    }

    // Boundary: first chunk *after* the last image chunk. We decode chunks
    // [0, resume_chunk_idx) and save state. Anything after that boundary is
    // not relevant — those are the user's variable post-image text tokens
    // which the actual generate() call will decode fresh.
    const size_t n_chunks_total = mtmd_input_chunks_size(chunks);
    int resume_chunk_idx = 0;
    for (int i = (int)n_chunks_total - 1; i >= 0; i--) {
        if (mtmd_input_chunk_get_type(mtmd_input_chunks_get(chunks, i))
                != MTMD_INPUT_CHUNK_TYPE_TEXT) {
            resume_chunk_idx = i + 1;
            break;
        }
    }
    if (resume_chunk_idx == 0) {
        mtmd_input_chunks_free(chunks);
        LOGE("VlmPrecomputeKv: no image chunks in tokenized input");
        fire_error("no image chunks in tokenized input");
        return JNI_FALSE;
    }

    if (jCallback && g_pw_onStarted) {
        env->CallVoidMethod(jCallback, g_pw_onStarted, (jint)resume_chunk_idx);
    }

    // Reset KV cache before pre-warm so the captured state is clean.
    llama_memory_t mem = llama_get_memory(g_state.ctx);
    if (mem) llama_memory_clear(mem, true);
    g_state.n_past = 0;
    g_state.prev_prompt_tokens.clear();

    const int32_t vlm_n_batch  = 512;
    const int32_t n_embd_inp   = llama_model_n_embd_inp(g_state.model);
    llama_pos     new_n_past   = 0;
    int64_t       t_encode_us  = 0;
    int64_t       t_decode_us  = 0;
    int32_t       eval_result  = 0;

    auto t_start = std::chrono::high_resolution_clock::now();

    for (int ci = 0; ci < resume_chunk_idx && eval_result == 0; ci++) {
        const mtmd_input_chunk * chunk = mtmd_input_chunks_get(chunks, (size_t)ci);
        const enum mtmd_input_chunk_type ctype = mtmd_input_chunk_get_type(chunk);
        const bool is_image = (ctype != MTMD_INPUT_CHUNK_TYPE_TEXT);
        const bool is_last  = (ci + 1 == resume_chunk_idx);

        if (jCallback && g_pw_onChunkStart) {
            env->CallVoidMethod(jCallback, g_pw_onChunkStart,
                                (jint)ci, (jint)resume_chunk_idx, (jboolean)is_image);
        }

        int64_t this_enc_us = 0;
        int64_t this_dec_us = 0;

        if (!is_image) {
            const int64_t t0 = llama_time_us();
            eval_result = mtmd_helper_eval_chunk_single(
                g_vlm.ctx, g_state.ctx, chunk,
                new_n_past, 0, vlm_n_batch, is_last, &new_n_past);
            this_dec_us = llama_time_us() - t0;
            t_decode_us += this_dec_us;
        } else {
            const int32_t n_tok = (int32_t)mtmd_input_chunk_get_n_tokens(chunk);

            const int64_t t_enc0 = llama_time_us();
            eval_result = mtmd_encode_chunk(g_vlm.ctx, chunk);
            this_enc_us = llama_time_us() - t_enc0;
            t_encode_us += this_enc_us;
            if (eval_result != 0) break;

            float * embd = mtmd_get_output_embd(g_vlm.ctx);
            if (have_vt_key && g_vt.cache && embd) {
                vt_cache_store(g_vt.cache, vt_key, embd, n_tok, n_embd_inp);
            }

            const int64_t t_dec0 = llama_time_us();
            eval_result = mtmd_helper_decode_image_chunk(
                g_vlm.ctx, g_state.ctx, chunk, embd,
                new_n_past, 0, vlm_n_batch, &new_n_past);
            this_dec_us = llama_time_us() - t_dec0;
            t_decode_us += this_dec_us;
        }

        if (jCallback && g_pw_onChunkDone) {
            env->CallVoidMethod(jCallback, g_pw_onChunkDone,
                                (jint)ci, (jint)resume_chunk_idx,
                                (jfloat)(this_enc_us / 1000.0f),
                                (jfloat)(this_dec_us / 1000.0f));
        }
    }

    if (eval_result != 0) {
        mtmd_input_chunks_free(chunks);
        char msg[64];
        snprintf(msg, sizeof(msg), "chunk eval failed (%d)", (int)eval_result);
        LOGE("VlmPrecomputeKv: %s", msg);
        fire_error(msg);
        return JNI_FALSE;
    }

    // Capture the post-image state.
    const size_t blob_size = llama_state_seq_get_size(g_state.ctx, /*seq_id=*/0);
    bool stored = false;
    if (blob_size > 0) {
        std::vector<uint8_t> blob(blob_size);
        const size_t written = llama_state_seq_get_data(
            g_state.ctx, blob.data(), blob_size, /*seq_id=*/0);
        if (written > 0) {
            stored = vlm_kv_cache_store(vlm_kv, vlm_kv_key,
                                        blob.data(), written, (int32_t)new_n_past);
            if (jCallback && g_pw_onStateStored) {
                env->CallVoidMethod(jCallback, g_pw_onStateStored,
                                    (jlong)written, (jint)new_n_past);
            }
        }
    }

    mtmd_input_chunks_free(chunks);

    auto t_end = std::chrono::high_resolution_clock::now();
    const float total_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        t_end - t_start).count();
    const auto total_wall_ms = std::chrono::duration_cast<std::chrono::milliseconds>(
        t_end - t_start_total).count();

    LOGI("VlmPrecomputeKv: encoded + decoded %d chunks in %.0fms "
         "(enc=%.0fms, dec=%.0fms, n_past=%d, blob=%zu B, stored=%d)",
         resume_chunk_idx, total_ms,
         t_encode_us / 1000.0f, t_decode_us / 1000.0f,
         (int)new_n_past, blob_size, (int)stored);

    if (jCallback && g_pw_onDone) {
        env->CallVoidMethod(jCallback, g_pw_onDone,
                            (jlong)total_wall_ms, (jboolean)stored);
    }

    return stored ? JNI_TRUE : JNI_FALSE;
}

// Generates a response from text + images. messagesJson must include the
// default media marker where images appear; raw image bytes (JPEG/PNG) are
// passed in imageDataArray. The KV cache is cleared at the start — VLM does
// not support multi-turn context reuse here.
extern "C" JNIEXPORT jboolean JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeVlmGenerateStream(
        JNIEnv * env, jobject,
        jstring jmessagesJson,
        jobjectArray imageDataArray,
        jobjectArray vtKeysArray,    // optional byte[32][] parallel to images; null = no caching
        jbyteArray   vlmKvKeyArray,  // optional byte[32] for VLM-KV cache; null = no caching
        jint imageQuality,           // 0=LOW, 1=MEDIUM, 2=HIGH (passthrough)
        jint maxTokens,
        jobject callback) {

    GenHold hold;

    if (!g_state.model || !g_state.ctx) {
        LOGE("VLM: text model not loaded");
        return JNI_FALSE;
    }
    fit_threads_to_place(cpu_place_read());
    if (!g_vlm.ctx) {
        LOGE("VLM: projector not loaded");
        return JNI_FALSE;
    }

    g_state.cancel_flag = false;
    g_utf8_buffer.clear();

    if (!ensure_callback_methods(env, callback)) {
        LOGE("VLM: failed to find callback methods");
        return JNI_FALSE;
    }

    // Parse messages JSON and apply chat template
    const char * msgs_cstr = env->GetStringUTFChars(jmessagesJson, nullptr);
    std::string messages_json(msgs_cstr);
    env->ReleaseStringUTFChars(jmessagesJson, msgs_cstr);

    auto messages = parse_messages_json(messages_json);
    if (!g_state.system_prompt.empty()) {
        if (messages.empty() || messages[0].role != "system") {
            messages.insert(messages.begin(), {"system", g_state.system_prompt});
        }
    }

    chat_template_result tmpl_result;
    try {
        tmpl_result = apply_chat_template(messages, true);
    } catch (const std::exception & e) {
        std::string err = std::string("VLM chat template error: ") + e.what();
        LOGE("%s", err.c_str());
        jstring jerr = env->NewStringUTF(err.c_str());
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    // Collect image data from Java byte arrays
    int n_images = imageDataArray ? env->GetArrayLength(imageDataArray) : 0;

    struct image_buf {
        std::vector<unsigned char> data;
    };
    std::vector<image_buf> image_bufs(n_images);

    for (int i = 0; i < n_images; i++) {
        auto jbytes = (jbyteArray)env->GetObjectArrayElement(imageDataArray, i);
        int len = env->GetArrayLength(jbytes);
        image_bufs[i].data.resize(len);
        env->GetByteArrayRegion(jbytes, 0, len, (jbyte *)image_bufs[i].data.data());
        env->DeleteLocalRef(jbytes);
    }

    // Create mtmd bitmaps from image data
    std::vector<mtmd_bitmap *> bitmaps;
    for (int i = 0; i < n_images; i++) {
        mtmd_bitmap * bmp = mtmd_helper_bitmap_init_from_buf(
            g_vlm.ctx, image_bufs[i].data.data(), image_bufs[i].data.size());
        if (!bmp) {
            LOGE("VLM: failed to decode image %d", i);
            for (auto * b : bitmaps) mtmd_bitmap_free(b);
        }
        if (bmp) bmp = apply_image_quality(bmp, (int)imageQuality);
        if (!bmp) {
            for (auto * b : bitmaps) mtmd_bitmap_free(b);
            jstring jerr = env->NewStringUTF("Failed to decode image");
            env->CallVoidMethod(callback, g_onError, jerr);
            env->DeleteLocalRef(jerr);
            return JNI_FALSE;
        }
        bitmaps.push_back(bmp);
    }

    // Build const pointer array for mtmd_tokenize
    std::vector<const mtmd_bitmap *> bitmap_ptrs(bitmaps.begin(), bitmaps.end());

    // Tokenize prompt + images into chunks
    mtmd_input_chunks * chunks = mtmd_input_chunks_init();
    mtmd_input_text input_text;
    input_text.text         = tmpl_result.prompt.c_str();
    input_text.add_special  = true;
    input_text.parse_special = true;

    int32_t tok_result = mtmd_tokenize(g_vlm.ctx, chunks,
        &input_text, bitmap_ptrs.data(), bitmap_ptrs.size());

    for (auto * b : bitmaps) mtmd_bitmap_free(b);

    if (tok_result != 0) {
        mtmd_input_chunks_free(chunks);
        LOGE("VLM: tokenization failed");
        jstring jerr = env->NewStringUTF("Failed to tokenize multimodal input");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    // Clear KV cache — VLM always starts fresh
    llama_memory_t mem = llama_get_memory(g_state.ctx);
    if (mem) llama_memory_clear(mem, true);
    g_state.n_past = 0;
    g_state.prev_prompt_tokens.clear();

    rebuild_sampler();

    auto t_start = std::chrono::high_resolution_clock::now();

    // Report progress for image encoding
    if (g_onProgress) {
        env->CallVoidMethod(callback, g_onProgress, 0.1f);
    }

    // Walk chunks manually so we can split vision-encode time from LLM
    // prompt-eval time on image embeddings, and stream progress between
    // chunks instead of a single blocking call.
    const int32_t vlm_n_batch = 512;  // mobile-friendly cap
    int64_t t_encode_us = 0;
    int64_t t_decode_us = 0;
    int32_t n_image_tokens = 0;
    llama_pos new_n_past = 0;
    int32_t eval_result = 0;

    // VT cache integration. Each non-text chunk corresponds (by position) to
    // the next entry in imageDataArray / vtKeysArray. We hash-key per image,
    // not per chunk, because a single image always produces a single chunk
    // through mtmd_tokenize. Multi-image prompts get one cache slot each.
    const int32_t n_embd_inp = llama_model_n_embd_inp(g_state.model);
    int img_idx = 0;
    int32_t n_cache_hits = 0;
    int32_t n_cache_misses = 0;
    std::vector<float> cached_embd_buf;   // reused across image chunks on hit

    const size_t n_chunks_total = mtmd_input_chunks_size(chunks);

    // ── VLM-KV cache integration ──────────────────────────────────────────
    // The big TTFT win: cache the LLM context state *after* the last image
    // chunk has been decoded. On a hit, restore that state and skip everything
    // up through the last image — including the ~9s image-prefill llama_decode.
    //
    // Key derivation is the caller's job; we only require a 32-byte hash. The
    // canonical key derivation is in GGMLEngine.computeVlmKvKey() and includes
    // image bytes, projector path, image_max_tokens, system prompt, and chat
    // template prefix.
    uint8_t  vlm_kv_key[VLM_KV_CACHE_HASH_BYTES];
    bool     have_vlm_kv_key = false;
    if (vlmKvKeyArray && env->GetArrayLength(vlmKvKeyArray) == VLM_KV_CACHE_HASH_BYTES) {
        env->GetByteArrayRegion(vlmKvKeyArray, 0, VLM_KV_CACHE_HASH_BYTES,
                                (jbyte *)vlm_kv_key);
        have_vlm_kv_key = true;
    }

    // Stable snapshot of the cache pointer for the duration of this call.
    // Init/release on the host thread between calls is safe; mid-generation
    // release is undefined (host responsibility).
    vlm_kv_cache_t * vlm_kv = nullptr;
    {
        std::lock_guard<std::mutex> lk(g_vkv.mutex);
        vlm_kv = g_vkv.cache;
    }

    // Boundary index: first chunk *after* the last image chunk. If there are
    // no image chunks, the cache is irrelevant and we leave this at 0.
    int resume_chunk_idx = 0;
    for (int i = (int)n_chunks_total - 1; i >= 0; i--) {
        if (mtmd_input_chunk_get_type(mtmd_input_chunks_get(chunks, i))
                != MTMD_INPUT_CHUNK_TYPE_TEXT) {
            resume_chunk_idx = i + 1;
            break;
        }
    }

    bool    vlm_kv_restored = false;
    int32_t vlm_kv_restored_tokens = 0;
    if (have_vlm_kv_key && vlm_kv && resume_chunk_idx > 0) {
        int32_t peek_n  = 0;
        size_t  peek_sz = 0;
        if (vlm_kv_cache_peek(vlm_kv, vlm_kv_key, &peek_n, &peek_sz) && peek_sz > 0) {
            std::vector<uint8_t> blob(peek_sz);
            size_t  got_sz = 0;
            int32_t got_n  = 0;
            if (vlm_kv_cache_lookup(vlm_kv, vlm_kv_key,
                                    blob.data(), peek_sz, &got_sz, &got_n)) {
                const size_t set_ret = llama_state_seq_set_data(
                    g_state.ctx, blob.data(), got_sz, /*seq_id=*/0);
                if (set_ret > 0) {
                    new_n_past             = (llama_pos)got_n;
                    vlm_kv_restored        = true;
                    vlm_kv_restored_tokens = got_n;
                    LOGI("VLM-KV cache HIT (restored %d tokens, %zu bytes) — "
                         "skipping chunks [0, %d)",
                         got_n, got_sz, resume_chunk_idx);
                } else {
                    LOGW("VLM-KV cache: state_set_data failed (geometry mismatch?), "
                         "falling back to fresh decode");
                }
            }
        }
    }

    if (g_onVlmKvCacheStatus && have_vlm_kv_key) {
        env->CallVoidMethod(callback, g_onVlmKvCacheStatus,
                            (jboolean)vlm_kv_restored, (jint)vlm_kv_restored_tokens);
    }

    // When restored, skip chunks [0, resume_chunk_idx) but still advance
    // img_idx past any image chunks we skipped — vtKeysArray slots align
    // by image-chunk index.
    const size_t start_ci = vlm_kv_restored ? (size_t)resume_chunk_idx : 0;
    if (vlm_kv_restored) {
        for (size_t i = 0; i < (size_t)resume_chunk_idx; i++) {
            const enum mtmd_input_chunk_type t = mtmd_input_chunk_get_type(
                mtmd_input_chunks_get(chunks, i));
            if (t != MTMD_INPUT_CHUNK_TYPE_TEXT) img_idx++;
        }
    }

    for (size_t ci = start_ci; ci < n_chunks_total && eval_result == 0; ci++) {
        const mtmd_input_chunk * chunk = mtmd_input_chunks_get(chunks, ci);
        const bool is_last = (ci == n_chunks_total - 1);
        const enum mtmd_input_chunk_type ctype = mtmd_input_chunk_get_type(chunk);

        if (ctype == MTMD_INPUT_CHUNK_TYPE_TEXT) {
            const int64_t t0 = llama_time_us();
            eval_result = mtmd_helper_eval_chunk_single(
                g_vlm.ctx, g_state.ctx, chunk,
                new_n_past, 0, vlm_n_batch, is_last, &new_n_past);
            t_decode_us += llama_time_us() - t0;
        } else {
            const int32_t n_tok = (int32_t)mtmd_input_chunk_get_n_tokens(chunk);
            n_image_tokens += n_tok;
            const size_t n_floats = (size_t)n_tok * (size_t)n_embd_inp;

            // Pull this image's cache key (if any) before the slow path
            uint8_t  vt_key[VT_CACHE_HASH_BYTES];
            bool     have_key = false;
            if (vtKeysArray && img_idx < env->GetArrayLength(vtKeysArray)) {
                jbyteArray jkey = (jbyteArray)env->GetObjectArrayElement(vtKeysArray, img_idx);
                if (jkey && env->GetArrayLength(jkey) == VT_CACHE_HASH_BYTES) {
                    env->GetByteArrayRegion(jkey, 0, VT_CACHE_HASH_BYTES, (jbyte *)vt_key);
                    have_key = true;
                }
                if (jkey) env->DeleteLocalRef(jkey);
            }

            float * embd = nullptr;
            bool    cache_hit = false;

            if (have_key && g_vt.cache) {
                cached_embd_buf.assign(n_floats, 0.0f);
                int32_t hit_nt = 0, hit_ne = 0;
                if (vt_cache_lookup(g_vt.cache, vt_key,
                                    cached_embd_buf.data(), n_floats,
                                    &hit_nt, &hit_ne)) {
                    if (hit_nt == n_tok && hit_ne == n_embd_inp) {
                        embd = cached_embd_buf.data();
                        cache_hit = true;
                        n_cache_hits++;
                        LOGI("VT cache HIT for image %d (%d tokens × %d embd)",
                             img_idx, hit_nt, hit_ne);
                    } else {
                        // Geometry mismatch (different image_max_tokens, etc.).
                        // Fall through to encode path; treat as miss.
                        LOGW("VT cache geometry mismatch: cached %dx%d vs expected %dx%d",
                             hit_nt, hit_ne, n_tok, n_embd_inp);
                    }
                }
            }

            if (g_onVlmCacheStatus && have_key) {
                env->CallVoidMethod(callback, g_onVlmCacheStatus,
                                    (jboolean)cache_hit, (jint)n_tok, (jint)n_embd_inp);
            }

            if (!cache_hit) {
                // Vision / audio encoder forward
                const int64_t t_enc0 = llama_time_us();
                eval_result = mtmd_encode_chunk(g_vlm.ctx, chunk);
                t_encode_us += llama_time_us() - t_enc0;
                if (eval_result != 0) break;

                embd = mtmd_get_output_embd(g_vlm.ctx);
                n_cache_misses++;

                if (have_key && g_vt.cache && embd) {
                    vt_cache_store(g_vt.cache, vt_key, embd, n_tok, n_embd_inp);
                }
            }

            const int64_t t_dec0 = llama_time_us();
            eval_result = mtmd_helper_decode_image_chunk(
                g_vlm.ctx, g_state.ctx, chunk, embd,
                new_n_past, 0, vlm_n_batch, &new_n_past);
            t_decode_us += llama_time_us() - t_dec0;

            img_idx++;
        }

        if (g_onProgress && n_chunks_total > 1) {
            float p = 0.1f + 0.4f * ((float)(ci + 1) / (float)n_chunks_total);
            env->CallVoidMethod(callback, g_onProgress, p);
        }

        // Boundary save: just decoded the last image chunk on a fresh path.
        // Persist the LLM context state so the next call with the same key
        // can skip everything up through here.
        if (have_vlm_kv_key && !vlm_kv_restored && vlm_kv && eval_result == 0
                && (int)ci + 1 == resume_chunk_idx) {
            const size_t blob_size = llama_state_seq_get_size(g_state.ctx, /*seq_id=*/0);
            if (blob_size > 0) {
                std::vector<uint8_t> blob(blob_size);
                const size_t written = llama_state_seq_get_data(
                    g_state.ctx, blob.data(), blob_size, /*seq_id=*/0);
                if (written > 0) {
                    vlm_kv_cache_store(vlm_kv, vlm_kv_key,
                                       blob.data(), written, (int32_t)new_n_past);
                }
            }
        }
    }

    LOGI("VLM chunks: %d image chunks (%d cache hit, %d miss)",
         img_idx, n_cache_hits, n_cache_misses);

    mtmd_input_chunks_free(chunks);

    if (eval_result != 0) {
        LOGE("VLM: chunk evaluation failed (%d)", eval_result);
        jstring jerr = env->NewStringUTF("Failed to process multimodal input");
        env->CallVoidMethod(callback, g_onError, jerr);
        env->DeleteLocalRef(jerr);
        return JNI_FALSE;
    }

    g_state.n_past = new_n_past;
    int prompt_tokens = g_state.n_past;

    const float vlm_encode_ms = t_encode_us / 1000.0f;
    const float vlm_decode_ms = t_decode_us / 1000.0f;

    if (g_onVlmStageMetrics) {
        env->CallVoidMethod(callback, g_onVlmStageMetrics,
            vlm_encode_ms, vlm_decode_ms, (jint)n_image_tokens);
    }

    if (g_onProgress) {
        env->CallVoidMethod(callback, g_onProgress, 0.5f);
    }

    auto t_prompt_done = std::chrono::high_resolution_clock::now();

    LOGI("VLM: prompt processed %d tokens (image=%d, encode=%.0fms, decode=%.0fms), starting generation",
         prompt_tokens, n_image_tokens, vlm_encode_ms, vlm_decode_ms);

    // ── Autoregressive generation loop (reuses existing sampling infrastructure) ──

    const llama_vocab * vocab = llama_model_get_vocab(g_state.model);
    int n_generated = 0;
    std::string generated_text;
    generated_text.reserve(maxTokens * 4);
    size_t sent_count = 0;

    antiprompt_state antiprompt;
    antiprompt.set_stops(tmpl_result.stops);

    token_batcher batcher(env, callback, g_onToken);

    while (n_generated < maxTokens && !g_state.cancel_flag.load()) {
        if (!g_state.sampler) break;

        llama_token id = common_sampler_sample(g_state.sampler, g_state.ctx, -1);
        common_sampler_accept(g_state.sampler, id, true);
        count_gloss_span(id);

        if (llama_vocab_is_eog(vocab, id)) break;

        char buf[256];
        int n = llama_token_to_piece(vocab, id, buf, sizeof(buf) - 1, 0, true);
        if (n > 0) {
            buf[n] = '\0';
            generated_text.append(buf, n);

            size_t unsent_start = std::min(sent_count, generated_text.size());
            size_t unsent_len   = generated_text.size() - unsent_start;
            // Hot path: this runs on every token. The std::string ctor copies
            // unsent_len bytes; antiprompt.find_stop only reads within that
            // window. Per-token cost is negligible (typically <128 bytes).
            std::string unsent(generated_text.data() + unsent_start, unsent_len);

            size_t stop_pos = antiprompt.find_stop(unsent, (size_t)n, STOP_FULL);
            if (stop_pos != std::string::npos) {
                generated_text.resize(unsent_start + stop_pos);
                if (sent_count < generated_text.size()) {
                    batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
                }
                batcher.flush();
                break;
            }

            stop_pos = antiprompt.find_stop(unsent, (size_t)n, STOP_PARTIAL);
            if (stop_pos == std::string::npos) {
                if (sent_count < generated_text.size()) {
                    batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
                    sent_count = generated_text.size();
                }
            }

            if (env->ExceptionCheck()) { env->ExceptionClear(); break; }
        }

        if (g_state.n_past >= (int)llama_n_ctx(g_state.ctx) - 1) {
            if (!try_context_shift()) break;
        }

        llama_batch & sb = get_single_batch();
        common_batch_clear(sb);
        common_batch_add(sb, id, g_state.n_past, {0}, true);
        if (llama_decode(g_state.ctx, sb) != 0) break;
        g_state.n_past++;
        n_generated++;
    }

    // Flush remaining tokens
    if (sent_count < generated_text.size()) {
        batcher.add(generated_text.data() + sent_count, generated_text.size() - sent_count);
    }
    batcher.flush();
    if (!g_utf8_buffer.empty()) {
        batcher.buf = std::move(g_utf8_buffer);
        g_utf8_buffer.clear();
        batcher.flush();
    }

    auto t_end = std::chrono::high_resolution_clock::now();

    float prompt_ms = std::chrono::duration<float, std::milli>(t_prompt_done - t_start).count();
    float gen_ms = std::chrono::duration<float, std::milli>(t_end - t_prompt_done).count();
    float total_ms = std::chrono::duration<float, std::milli>(t_end - t_start).count();
    float tps = gen_ms > 0 ? (n_generated / (gen_ms / 1000.0f)) : 0;
    float model_mb = 0, ctx_mb = 0, peak_mb = 0, mem_pct = 0;
    compute_memory_metrics(model_mb, ctx_mb, peak_mb, mem_pct);

    if (g_onMetrics) {
        env->CallVoidMethod(callback, g_onMetrics,
            tps, prompt_ms, total_ms,
            prompt_tokens, n_generated,
            model_mb, ctx_mb, peak_mb, mem_pct);
    }

    env->CallVoidMethod(callback, g_onDone);

    LOGI("VLM: generation complete — %d tokens, %.1f t/s, prompt %.0fms", n_generated, tps, prompt_ms);
    return JNI_TRUE;
}

// KV Eviction Policy

// nativeSetKvPolicy(nSink, nWindow, evictAtFull)
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeSetKvPolicy(
        JNIEnv *, jobject, jint nSink, jint nWindow, jboolean evictAtFull) {
    g_state.kv_n_sink        = (int)nSink;
    g_state.kv_n_window      = (int)nWindow;
    g_state.kv_evict_at_full = (bool)evictAtFull;
    LOGI("KV policy: sink=%d window=%d evict_at_full=%d", (int)nSink, (int)nWindow, (int)evictAtFull);
}

// nativeEvictToBudget — apply StreamingLLM eviction immediately
extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeEvictToBudget(JNIEnv *, jobject) {
    kv_evict_streaming();
}

// Error Tracker JNI

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeErrorInit(JNIEnv *, jobject) {
    tn_error_init();
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeErrorSetCrashLogPath(
        JNIEnv * env, jobject, jstring jpath) {
    if (!jpath) return;
    const char * p = env->GetStringUTFChars(jpath, nullptr);
    tn_error_set_crash_log_path(p);
    env->ReleaseStringUTFChars(jpath, p);
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeErrorGetLastJson(JNIEnv * env, jobject) {
    const char * j = tn_error_get_last_json();
    return env->NewStringUTF(j ? j : "{}");
}

extern "C" JNIEXPORT void JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeErrorClear(JNIEnv *, jobject) {
    tn_error_clear_last();
    tn_error_clear_op();
}

extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeTextDigest(
        JNIEnv * env, jobject,
        jstring jtext, jstring jquery,
        jint jtargetTokens,
        jfloat jwQuery, jfloat jwCentrality, jfloat jwLead, jfloat jwEntity,
        jfloat jmmrLambda,
        jint jmaxSentences, jint jminSentenceChars, jint jmaxSentenceChars,
        jint jtextrankIters, jfloat jtextrankDamping) {

    if (!jtext) return nullptr;

    const char * tcs = env->GetStringUTFChars(jtext, nullptr);
    const char * qcs = jquery ? env->GetStringUTFChars(jquery, nullptr) : nullptr;
    std::string text_str = tcs ? tcs : "";
    std::string query_str = qcs ? qcs : "";
    if (tcs) env->ReleaseStringUTFChars(jtext, tcs);
    if (qcs) env->ReleaseStringUTFChars(jquery, qcs);

    text_digest::Options opts;
    if (jtargetTokens > 0) opts.target_tokens = jtargetTokens;
    if (jwQuery >= 0.f) opts.w_query = jwQuery;
    if (jwCentrality >= 0.f) opts.w_centrality = jwCentrality;
    if (jwLead >= 0.f) opts.w_lead = jwLead;
    if (jwEntity >= 0.f) opts.w_entity = jwEntity;
    if (jmmrLambda > 0.f) opts.mmr_lambda = jmmrLambda;
    if (jmaxSentences > 0) opts.max_sentences = jmaxSentences;
    if (jminSentenceChars > 0) opts.min_sentence_chars = jminSentenceChars;
    if (jmaxSentenceChars > 0) opts.max_sentence_chars = jmaxSentenceChars;
    if (jtextrankIters > 0) opts.textrank_iterations = jtextrankIters;
    if (jtextrankDamping > 0.f) opts.textrank_damping = jtextrankDamping;

    std::string out = text_digest::compress(text_str, query_str, opts);
    return env->NewStringUTF(out.c_str());
}


extern "C" JNIEXPORT jstring JNICALL
Java_com_dark_gguf_1lib_GGUFNativeLib_nativeGetDebugLog(
    JNIEnv * env, jobject /*thiz*/) {
    std::lock_guard<std::mutex> lock(g_debug_log_mutex);
    return env->NewStringUTF(g_debug_log.c_str());
}
