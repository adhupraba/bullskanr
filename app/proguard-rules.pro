# LiteRT-LM: keep native methods and all JNI callback/config/model types referenced by
# liblitertlm_jni.so & liblitert_jni.so (native code calls GetMethodID on config/data parameters
# like SamplerConfig and ThinkingConfig, not only FindClass).
# Unused transitive modules (kotlin-reflect, Play AI/Asset Delivery) are excluded in build.gradle.kts.
-keep class com.google.ai.edge.litertlm.** {
    *;
}
-keepclasseswithmembers class com.google.ai.edge.litert.** {
    native <methods>;
}
-keep class com.google.ai.edge.litert.LiteRtException { *; }
-keep class com.google.ai.edge.litert.TensorBufferRequirements { *; }
-keep class com.google.ai.edge.litert.TensorType { *; }
-keep class com.google.ai.edge.litert.TensorType$* { *; }
-dontwarn com.google.ai.edge.**
-dontwarn kotlin.reflect.**
-dontwarn com.google.android.play.**
-dontwarn com.google.android.gms.**
-keepattributes *Annotation*, Signature, InnerClasses, EnclosingMethod, RuntimeVisibleAnnotations

# kotlinx.serialization (generated serializers for our @Serializable classes)
-keepclassmembers class dev.bullskanr.** {
    *** Companion;
}
-keepclasseswithmembers class dev.bullskanr.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# WorkManager instantiates workers by class name.
-keep class dev.bullskanr.work.AnalysisWorker { <init>(...); }
-keep class dev.bullskanr.ml.models.ModelDownloadWorker { <init>(...); }

# OkHttp optional platforms
-dontwarn okhttp3.internal.platform.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# Scoring config is a Java resource from :core (read via getResourceAsStream).
-keepclassmembers class dev.bullskanr.domain.engine.** { *; }

# Strip verbose, debug, and info logcat calls in release builds so sensitive run details never leak to logcat.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}
