# Aura Gellery R8 / ProGuard Configuration

# Preserve stack trace source file & line numbers for release diagnostics
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Required attributes for Kotlin Serialization, Hilt, Room, and Annotations
-keepattributes *Annotation*,InnerClasses,Signature,EnclosingMethod

# Keep @Serializable navigation route keys used by Navigation Compose
-keepclassmembers class com.example.navigation.AuraRoute** {
    *;
}
-keep @kotlinx.serialization.Serializable class com.example.navigation.** { *; }
-keepclassmembers class * {
    kotlinx.serialization.KSerializer serializer(...);
}

# Preserve Room database & entities across migrations
-keep class com.example.database.AuraDatabase { *; }
-keep class com.example.database.AuraDatabase_Impl { *; }
-keep @androidx.room.Entity class com.example.database.entity.** { *; }

# Keep AndroidX Media3 playback components referenced via reflection if any
-keepclassmembers class * extends androidx.media3.session.MediaSessionService {
    public <init>(...);
}

# Preserve NextLib FFmpeg software decoder & JNI bridge
-keep class io.github.anilbeesetti.nextlib.media3ext.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# Strip debug/verbose android.util.Log calls in release bytecode
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
}
