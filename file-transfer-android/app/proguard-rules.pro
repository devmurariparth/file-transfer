# FILE TRANSFER R8 / ProGuard hardening rules
-keepattributes Signature,InnerClasses,EnclosingMethod,RuntimeVisibleAnnotations,RuntimeVisibleParameterAnnotations,Exceptions

# App Entry Points & ViewModels
-keep class com.filetransfer.app.MainActivity { *; }
-keep class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keepclassmembers class * extends androidx.lifecycle.ViewModel {
    <init>(...);
}
-keep class com.filetransfer.app.** { *; }

# Coroutines & ServiceLoader safety
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembernames class kotlinx.** {
    volatile <fields>;
}

# OkHttp3 & Okio
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# ZXing QR core
-keep class com.google.zxing.** { *; }

# WebRTC SDK (livekit.org.webrtc native JNI hooks)
-keep class livekit.org.webrtc.** { *; }
-dontwarn livekit.org.webrtc.**
