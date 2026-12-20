# UniFFI uses JNA to bind the Rust library. JNA looks up these field and callback names at runtime.
-keep class uniffi.entangle_android.** { *; }
-keep class com.sun.jna.** { *; }

# JNA also ships desktop window helpers. Android does not use those helpers.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window

# MediaPipe Tasks Audio (TextToSpeech) & LiteRT JNI callbacks
-keep class com.google.mediapipe.tasks.audio.texttospeech.** { *; }
-keep class com.google.mediapipe.tasks.core.BaseOptions** { *; }
-keep class com.google.mediapipe.tasks.core.Delegate** { *; }
-keep class com.google.ai.edge.litert.** { *; }
-dontwarn com.google.android.datatransport.**
-dontwarn com.google.auto.value.**
