# Правила R8 для приложения (com.uroboros), release-вариант.
#
# Чего здесь НЕТ — намеренно. Нативные модули (gguf_lib, whisper_lib, tts_lib)
# приносят consumer-rules с собой: JNI-мосты, модели и открытый SDK там уже
# сохранены, дублировать их здесь — разводить копии при обновлении библиотек.
# Room, OkHttp, jsoup и AndroidX тоже вкладывают свои правила в AAR. Здесь —
# только то, что относится к коду самого приложения.

# Читаемые стек-трейсы: имена файлов и номера строк остаются в байткоде,
# реальный путь к исходнику подменяется стандартным "SourceFile".
# Тот же подход, что в gguf_lib/proguard-rules.pro: падение в logcat
# должно читаться глазами без mapping-файла.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Сигнатуры дженериков и вложенные классы: нужны suspend-функциям и Flow —
# без Signature R8 стирает типы продолжений, и колбэки корутин ломаются.
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod

# crawler-commons собран со ссылками на slf4j; его у нас нет и не планируется:
# используется только парсер robots.txt, логирование через slf4j в этом пути
# не вызывается. Гасим предупреждения об отсутствующих классах; сами классы
# R8 удалит как недостижимые. Если R8 пожалуется на другую отсутствующую
# библиотеку — она перечисляется здесь же строкой по образцу, а не
# -ignorewarnings: тишина про настоящую проблему стоит дороже короткого лога.
-dontwarn org.slf4j.**

# Имена JNI у локального синтаксического анализатора.
-keep class com.uroboros.project.KotlinTree { *; }

# Обратный вызов из sherpa находится в приложении, вне пакета tts_lib.
-keep class com.uroboros.audio.android.RuslanCallback {
    public java.lang.Integer invoke(float[]);
}

# JNI вызывает allowed и append по имени во время распознавания TinyASR.
-keep class com.uroboros.audio.android.TinyNative { *; }
