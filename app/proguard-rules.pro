# LiteRT-LM: JNI entry points + reflection (Gson, kotlin-reflect tool calling). Keep intact.
-keep class com.google.ai.edge.litertlm.** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-keep class com.google.gson.** { *; }
-dontwarn com.google.ai.edge.**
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
