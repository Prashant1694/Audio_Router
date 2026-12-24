# Only leaves out library code the app never uses, which keeps the app small. Nothing is renamed or
# rewritten, and line numbers stay in, so crash reports are readable.
-dontobfuscate
-dontoptimize
-keepattributes SourceFile,LineNumberTable

# The app itself, and libraries that look up their own classes by name or from native code, stay whole.
# (Something missing here only shows up when the feature is used: after adding a library, try the
# built app itself. The computer's unit tests run without these rules.)
-keep class com.audiorouter.** { *; }
# WebRTC: its native code asks for classes of both packages when the first call starts.
-keep class org.webrtc.** { *; }
-keep class org.jni_zero.** { *; }
# (Mentioned in there but left out of the library; nothing calls it.)
-dontwarn org.jni_zero.JniZeroJni
-keep class androidx.core.telecom.** { *; }
-keep class com.google.firebase.** { *; }
-keep class com.google.android.** { *; }
-keep class com.google.mlkit.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }
-keep class dev.chrisbanes.haze.** { *; }
