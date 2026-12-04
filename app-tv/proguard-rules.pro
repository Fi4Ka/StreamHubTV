# Keep rules for StreamHub TV (Release R8)

# Kotlinx Serialization & Generic Signatures (required by Ktor 3 TypeInfo/AttributeKey)
-keepattributes Signature, InnerClasses, EnclosingMethod, *Annotation*
-keep class kotlin.Metadata { *; }
-dontnote kotlinx.serialization.AnnotationsKt
-keepclassmembers class kotlinx.serialization.json.** {
    *** Companion;
}
-keepclasseswithmembers class kotlinx.serialization.json.** {
    kotlinx.serialization.KSerializer serializer(...);
}
-keep,includedescriptorclasses class tv.streamhub.**$$serializer { *; }
-keepclassmembers class tv.streamhub.** {
    *** Companion;
}
-keepclasseswithmembers class tv.streamhub.** {
    kotlinx.serialization.KSerializer serializer(...);
}

# Ktor CIO, EmbeddedServer reflection (KTOR-7298) & Coroutines
-keep class io.ktor.** { *; }
-keep class tv.streamhub.feature.companion.** { *; }
-keep class kotlin.reflect.** { *; }
-dontwarn io.ktor.**
-dontwarn kotlinx.coroutines.**
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class kotlinx.coroutines.** {
    volatile <fields>;
}

# OkHttp & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-keepnames class okhttp3.internal.publicsuffix.PublicSuffixDatabase

# Media3 / ExoPlayer
-keep class androidx.media3.** { *; }
-dontwarn androidx.media3.**

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class *
-dontwarn androidx.room.paging.**

# ZXing
-keep class com.google.zxing.** { *; }
-dontwarn com.google.zxing.**
