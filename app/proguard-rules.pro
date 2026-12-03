# BouncyCastle / PGPainless use reflection for providers and algorithms
-keep class org.bouncycastle.** { *; }
-dontwarn org.bouncycastle.**
-keep class org.pgpainless.** { *; }
-dontwarn org.pgpainless.**
-dontwarn org.slf4j.**
# WebRTC / mediasoup JNI
-keep class org.webrtc.** { *; }
-keep class io.github.crow_misia.mediasoup.** { *; }
-keep class io.github.zncmn.** { *; }
# kotlinx.serialization
-keepattributes *Annotation*, InnerClasses
-keepclassmembers class app.gimodi.android.** { *** Companion; }
-keepclasseswithmembers class app.gimodi.android.** { kotlinx.serialization.KSerializer serializer(...); }
