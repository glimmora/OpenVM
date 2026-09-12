# ProGuard rules for LinuxMobile app

# Keep native methods and classes containing them to prevent JNI UnsatisfiedLinkError
-keepclasseswithmembernames class * {
    native <methods>;
}

# Keep everything in com.openvm.x11 since it is accessed heavily via JNI string lookups (FindClass)
-keep class com.openvm.x11.** { *; }

# Keep TerminalBridge class and its members for native method linking
-keep class com.openvm.TerminalBridge { *; }

# Keep ContainerConfig and ContainerCardStats to prevent R8 serialization/deserialization bugs
-keep class com.openvm.ContainerConfig { *; }
-keep class com.openvm.ui.components.ContainerCardStats { *; }

# Keep enums that are serialized or passed as strings via broadcasts/prefs
-keepclassmembers enum com.openvm.Bootstrap$SetupStep { *; }
-keepclassmembers enum com.openvm.Bootstrap$InstallPhase { *; }
