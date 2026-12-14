# Library ProGuard rules for com.uroboros.whisper_lib.
# Applied when building the library itself with minification enabled.
# Consumer rules in consumer-rules.pro are automatically merged in.

-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations
-dontwarn kotlin.**
-ignorewarnings
