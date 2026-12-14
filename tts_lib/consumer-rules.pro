# Consumer ProGuard rules for com.uroboros.tts_lib (tts_lib AAR).
# Bundled with the AAR; auto-applied when the consuming app enables R8.

# Поля конфигов читает нативный JNI по именам (FindClass/GetFieldID в
# sherpa-onnx/jni): переименование или стирание любого из них — падение на
# первом создании OfflineTts. Поэтому держим весь пакет данных целиком.
-keep class com.k2fsa.sherpa.onnx.** { *; }
