#include <jni.h>
#include <math.h>
#include <stdlib.h>
#include <string.h>
#include "tinyasr.h"

// Запись целиком уже есть в Kotlin. Передаём по секунде, без закрепления
// большого массива на время вычислений. Модель и сессия живут ровно один вызов.
#define CHUNK 16000
typedef struct { jdouble input[CHUNK]; float samples[CHUNK]; } buffer;

static int copy_samples(JNIEnv *env, jdoubleArray audio, jsize offset, jsize count,
                        jdouble *input, float *samples) {
    (*env)->GetDoubleArrayRegion(env, audio, offset, count, input);
    if ((*env)->ExceptionCheck(env)) return 0;
    for (jsize i = 0; i < count; ++i) {
        double x = input[i];
        samples[i] = !isfinite(x) ? 0 : x > 1 ? 1 : x < -1 ? -1 : (float)x;
    }
    return 1;
}

// Детектор читает тот же исходный звук порциями. Он не загружает модель
// распознавания и прекращает чтение при первом уверенном участке речи.
extern int tiny_voice_probe(const char *, void *, int (*)(void *, float *, int));

typedef struct {
    JNIEnv *env;
    jobject self;
    jmethodID allowed;
    jdoubleArray audio;
    jsize offset, length;
    jdouble *input;
} probe_source;

static int next_samples(void *ctx, float *samples, int capacity) {
    probe_source *s = ctx;
    JNIEnv *env = s->env;
    jboolean ok = (*env)->CallBooleanMethod(env, s->self, s->allowed);
    if ((*env)->ExceptionCheck(env) || !ok) return -2;
    jsize count = s->length - s->offset;
    if (count > capacity) count = capacity;
    if (!count) return 0;
    if (count > CHUNK || !copy_samples(env, s->audio, s->offset, count, s->input, samples)) return -1;
    s->offset += count;
    return count;
}

JNIEXPORT jint JNICALL
Java_com_uroboros_audio_android_TinyNative_probe(
        JNIEnv *env, jobject self, jstring vad, jdoubleArray audio) {
    jclass cls = (*env)->GetObjectClass(env, self);
    if (!cls) return -1;
    jmethodID allowed = (*env)->GetMethodID(env, cls, "allowed", "()Z");
    if (!allowed) return -1;
    const char *path = (*env)->GetStringUTFChars(env, vad, NULL);
    if (!path) return -1;
    probe_source source = {env, self, allowed, audio, 0, (*env)->GetArrayLength(env, audio),
                           malloc(CHUNK * sizeof(jdouble))};
    int status = source.input ? tiny_voice_probe(path, &source, next_samples) : -1;
    free(source.input);
    (*env)->ReleaseStringUTFChars(env, vad, path);
    return status;
}

JNIEXPORT jint JNICALL
Java_com_uroboros_audio_android_TinyNative_recognize(
        JNIEnv *env, jobject self, jstring model, jstring vad, jstring lang, jdoubleArray audio) {
    jclass cls = (*env)->GetObjectClass(env, self);
    if (!cls) return -1;
    jmethodID allowed = (*env)->GetMethodID(env, cls, "allowed", "()Z");
    if (!allowed) return -1;
    jmethodID append = (*env)->GetMethodID(env, cls, "append", "([B)V");
    if (!append) return -1;

    jint status = -1;
    tinyasr_models *models = NULL;
    tinyasr_file *file = NULL;
    buffer *buf = NULL;
    const char *path = (*env)->GetStringUTFChars(env, model, NULL);
    const char *vpath = path ? (*env)->GetStringUTFChars(env, vad, NULL) : NULL;
    const char *language = vpath ? (*env)->GetStringUTFChars(env, lang, NULL) : NULL;
    if (!language) goto done;

    char err[256];
    models = tinyasr_load_file(path, vpath, err, sizeof err);
    if (!models) { status = 1; goto done; }
    file = tinyasr_file_new(models, language, 4, err, sizeof err);
    if (!file) { status = 2; goto done; }
    buf = malloc(sizeof *buf);
    if (!buf) goto done;
    jsize n = (*env)->GetArrayLength(env, audio), offset = 0;
    for (;;) {
        jboolean ok = (*env)->CallBooleanMethod(env, self, allowed);
        if ((*env)->ExceptionCheck(env) || !ok) { status = 3; goto done; }
        int last = offset == n;
        if (last) {
            tinyasr_file_finish(file);
        } else {
            jsize count = n - offset < CHUNK ? n - offset : CHUNK;
            if (!copy_samples(env, audio, offset, count, buf->input, buf->samples)) goto done;
            tinyasr_file_push(file, buf->samples, count);
            offset += count;
        }
        // Ответ библиотеки — обычный UTF-8. NewStringUTF ждёт модифицированный.
        const char *json;
        while ((json = tinyasr_file_next(file)) != NULL) {
            jsize len = (jsize)strlen(json);
            jbyteArray bytes = (*env)->NewByteArray(env, len);
            if (!bytes) goto done;
            (*env)->SetByteArrayRegion(env, bytes, 0, len, (const jbyte *)json);
            if (!(*env)->ExceptionCheck(env)) (*env)->CallVoidMethod(env, self, append, bytes);
            (*env)->DeleteLocalRef(env, bytes);
            if ((*env)->ExceptionCheck(env)) goto done;
            ok = (*env)->CallBooleanMethod(env, self, allowed);
            if ((*env)->ExceptionCheck(env) || !ok) { status = 3; goto done; }
        }
        if (last) break;
    }
    status = 0;
done:
    free(buf);
    tinyasr_file_free(file);
    tinyasr_free(models);
    if (language) (*env)->ReleaseStringUTFChars(env, lang, language);
    if (vpath) (*env)->ReleaseStringUTFChars(env, vad, vpath);
    if (path) (*env)->ReleaseStringUTFChars(env, model, path);
    return status;
}
