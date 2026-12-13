# Consumer ProGuard rules for com.uroboros.whisper_lib (whisper_lib AAR).
# Bundled with the AAR; auto-applied when the consuming app enables R8.

# JNI bridge object — native code resolves these methods by name at load
# (Java_com_uroboros_whisper_1lib_WhisperLib_*). Renaming or stripping any
# of them crashes at the first call.
-keep class com.uroboros.whisper_lib.WhisperLib {
    native <methods>;
}

# The engine surface is called from the app's adapter; open methods and
# data classes must survive shrinking.
-keep class com.uroboros.whisper_lib.WhisperEngine { public *; }
-keep class com.uroboros.whisper_lib.WhisperEngine$* { *; }
