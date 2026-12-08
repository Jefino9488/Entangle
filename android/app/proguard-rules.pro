# UniFFI uses JNA to bind the Rust library. JNA looks up these field and callback names at runtime.
-keep class uniffi.entangle_android.** { *; }
-keep class com.sun.jna.** { *; }

# JNA also ships desktop window helpers. Android does not use those helpers.
-dontwarn java.awt.Component
-dontwarn java.awt.GraphicsEnvironment
-dontwarn java.awt.HeadlessException
-dontwarn java.awt.Window
