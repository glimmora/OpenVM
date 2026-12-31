# ProGuard rules for OpenVM app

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

# Bouncy Castle (post-quantum, NIST FIPS 203/204/205) — lightweight API is used
# through direct references only (no reflection, no JCE provider lookup), so
# R8 keeps exactly the reachable classes and is free to rename them, which also
# prevents any collision with the platform's stripped boot-classpath BC.
-dontwarn org.bouncycastle.**
