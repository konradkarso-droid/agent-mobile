// Обход курсором, без рекурсии и без длительно живущих нативных указателей в JVM.
// Лимиты объявлены для одного файла, не откалиброваны на телефоне.
#include <jni.h>
#include <tree_sitter/api.h>
#include <stdlib.h>
#include <string.h>
extern const TSLanguage *tree_sitter_kotlin(void);
#define MAX_BYTES 1048576
#define MAX_NODES 300000
#define MAX_DEPTH 512
#define WIDTH 5

JNIEXPORT jobjectArray JNICALL
Java_com_uroboros_project_KotlinTree_symbols(JNIEnv *env, jobject self) {
    const TSLanguage *lang = tree_sitter_kotlin();
    uint32_t count = ts_language_symbol_count(lang);
    jclass string = (*env)->FindClass(env, "java/lang/String");
    if (!string) return NULL;
    jobjectArray result = (*env)->NewObjectArray(env, count, string, NULL);
    if (!result) return NULL;
    for (uint32_t i = 0; i < count; ++i) {
        const char *name = ts_language_symbol_name(lang, i);
        jstring value = (*env)->NewStringUTF(env, name ? name : "");
        if (!value) return NULL;
        (*env)->SetObjectArrayElement(env, result, i, value);
        (*env)->DeleteLocalRef(env, value);
        if ((*env)->ExceptionCheck(env)) return NULL;
    }
    return result;
}

JNIEXPORT jintArray JNICALL
Java_com_uroboros_project_KotlinTree_nodes(JNIEnv *env, jobject self, jbyteArray input) {
    jsize n = (*env)->GetArrayLength(env, input);
    if (n > MAX_BYTES) return NULL;
    TSParser *parser = ts_parser_new();
    if (!parser) return NULL;
    if (!ts_parser_set_language(parser, tree_sitter_kotlin())) { ts_parser_delete(parser); return NULL; }
    jbyte *s = (*env)->GetByteArrayElements(env, input, NULL);
    if (!s) { ts_parser_delete(parser); return NULL; }
    TSTree *tree = ts_parser_parse_string(parser, NULL, (const char *)s, n);
    (*env)->ReleaseByteArrayElements(env, input, s, JNI_ABORT);
    ts_parser_delete(parser);
    if (!tree) return NULL;
    TSNode root = ts_tree_root_node(tree);
    TSTreeCursor cursor = ts_tree_cursor_new(root);
    jintArray result = NULL;
    int stack[MAX_DEPTH], depth = 0, count = 0;
    int cap = 512;
    jint *data = malloc(sizeof(jint)*WIDTH*cap);
    if (!data) goto done;
    for (;;) {
        if (depth >= MAX_DEPTH || count >= MAX_NODES) goto done;
        if (count == cap) {
            cap *= 2;
            if (cap > MAX_NODES) cap = MAX_NODES;
            jint *tmp = realloc(data, sizeof(jint)*WIDTH*cap);
            if (!tmp) goto done;
            data = tmp;
        }
        TSNode node = ts_tree_cursor_current_node(&cursor);
        stack[depth] = count;
        jint *out = data + WIDTH*count++;
        out[0] = ts_node_is_error(node) || ts_node_is_missing(node) ? -1 : (int)ts_node_symbol(node);
        out[1] = ts_node_start_byte(node);
        out[2] = ts_node_end_byte(node);
        out[3] = ts_node_start_point(node).row + 1;
        if (ts_tree_cursor_goto_first_child(&cursor)) { depth++; continue; }
        for (;;) {
            data[WIDTH*stack[depth]+4] = count;
            if (ts_tree_cursor_goto_next_sibling(&cursor)) break;
            if (!ts_tree_cursor_goto_parent(&cursor)) goto complete;
            depth--;
        }
    }
complete:
    result = (*env)->NewIntArray(env, count*WIDTH);
    if (result) (*env)->SetIntArrayRegion(env, result, 0, count*WIDTH, data);
done:
    free(data);
    ts_tree_cursor_delete(&cursor);
    ts_tree_delete(tree);
    return result;
}
