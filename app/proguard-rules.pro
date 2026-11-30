# Keep Kotlinx Serialization generated serializers
-keepattributes *Annotation*, InnerClasses
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.eloise.app.**$$serializer { *; }
-keepclassmembers class com.eloise.app.** { *** Companion; }
-keepclasseswithmembers class com.eloise.app.** { kotlinx.serialization.KSerializer serializer(...); }

# Google Tink
-dontwarn com.google.crypto.tink.**
-keep class com.google.crypto.tink.** { *; }

# ONNX Runtime JNI
-keep class ai.onnxruntime.** { *; }
