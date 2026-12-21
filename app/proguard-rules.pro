# Release build: R8 only strips logging. No renaming, no removal of code: the app reaches into RootEncoder
# by reflection (Camera2Source.camera) and Bluetooth/GL code must stay as it is.
-dontobfuscate
-dontshrink
-keep class com.pedro.** { *; }
-keep class com.irlstream.** { *; }

# RootEncoder logs RTMP commands at info level, and those carry the stream key. Drop v/d/i logs in release.
-assumenosideeffects class android.util.Log {
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

# Classes referenced by libraries but absent on Android (never called there).
-dontwarn coil3.PlatformContext
-dontwarn java.lang.management.ManagementFactory
-dontwarn java.lang.management.RuntimeMXBean
