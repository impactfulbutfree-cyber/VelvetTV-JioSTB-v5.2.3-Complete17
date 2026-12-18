# Keep Android manifest-registered components instantiated by the OS
-keep class com.auratv.launcher.dream.AuraDreamService { *; }
-keep class com.auratv.launcher.service.BootCompletedReceiver { *; }
-keep class com.auratv.launcher.service.AuraHomeAccessibilityService { *; }

# Keep custom View constructors if ever inflated from XML
-keepclassmembers class com.auratv.launcher.** extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}

# Retain line numbers for CrashSafeGuard last_crash.txt diagnostics (deobfuscate with archived mapping.txt)
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# Strip verbose, debug, and info logs in release builds
-assumenosideeffects class android.util.Log {
    public static boolean isLoggable(java.lang.String, int);
    public static int v(...);
    public static int d(...);
    public static int i(...);
}

-dontwarn org.jetbrains.annotations.**
