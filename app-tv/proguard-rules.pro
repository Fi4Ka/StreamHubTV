# Keep rules for StreamHub TV (Release R8)

# Preserve readable stack traces (deobfuscatable via CI mapping.txt)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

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

# Ktor CIO, WebSockets, EmbeddedServer (targeted keep rules without full kotlin.reflect)
-keep class io.ktor.server.cio.** { *; }
-keep class io.ktor.server.engine.** { *; }
-keep class io.ktor.server.application.** { *; }
-keep class io.ktor.server.routing.** { *; }
-keep class io.ktor.server.websocket.** { *; }
-keep class io.ktor.websocket.** { *; }
-keep class io.ktor.util.reflect.** { *; }
-keep class tv.streamhub.feature.companion.** { *; }
-dontwarn io.ktor.**
-dontwarn com.typesafe.config.**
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

# Media3 / ExoPlayer (consumer rules handle core classes; keep dynamic protocol & session factories)
-keep class androidx.media3.exoplayer.hls.** { *; }
-keep class androidx.media3.exoplayer.dash.** { *; }
-keep class androidx.media3.datasource.okhttp.** { *; }
-keep class androidx.media3.session.** { *; }
-dontwarn androidx.media3.**

# Room
-keep class * extends androidx.room.RoomDatabase
-keep @androidx.room.Entity class * { *; }
-dontwarn androidx.room.paging.**

# ZXing (QR generation only)
-keep class com.google.zxing.qrcode.** { *; }
-dontwarn com.google.zxing.**
