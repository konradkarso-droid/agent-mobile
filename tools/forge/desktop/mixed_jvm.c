// Входим в JVM из запечатанного процесса. Ни команды, ни параметры JVM из проекта не принимаются.
#include <jni.h>

int run_mixed(void) {
    JavaVMOption options[] = {
        {"-Xmx384m", NULL}, {"-XX:MaxMetaspaceSize=224m", NULL},
        {"-XX:ReservedCodeCacheSize=64m", NULL}, {"-XX:+UseSerialGC", NULL},
        {"-XX:ActiveProcessorCount=2", NULL}, {"-XX:-UsePerfData", NULL},
        {"-Xrs", NULL}, {"-Djava.io.tmpdir=/tmp", NULL}, {"-Duser.home=/tmp", NULL},
        {"-Dfile.encoding=UTF-8", NULL}, {"-Djava.awt.headless=true", NULL},
        {"-Dkotlin.home=/model/kotlin", NULL},
        {"-Djava.class.path=/model/mixed.jar:/model/kotlin/lib/kotlin-compiler.jar:"
         "/model/kotlin/lib/kotlin-stdlib.jar", NULL}
    };
    JavaVMInitArgs args = {JNI_VERSION_1_8, sizeof(options)/sizeof(options[0]), options, JNI_FALSE};
    JavaVM *vm;
    JNIEnv *env;
    if (JNI_CreateJavaVM(&vm, (void **)&env, &args) != JNI_OK) return 4;
    int status = 5;
    jclass cls = (*env)->FindClass(env, "MixedKt");
    if (cls) {
        jmethodID method = (*env)->GetStaticMethodID(env, cls, "runChecks", "()I");
        if (method) status = (*env)->CallStaticIntMethod(env, cls, method);
    }
    if ((*env)->ExceptionCheck(env)) {
        (*env)->ExceptionClear(env);
        status = 6;
    }
    if ((*vm)->DestroyJavaVM(vm) != JNI_OK) return 7;
    return status;
}
