# NOTE: release builds currently disable R8 minification (open-source app:
# readable crash traces matter more than the small size win). These rules stay
# here for the day minification is re-enabled.

# Add project specific ProGuard rules here.
# You can control the set of applied configuration files using the
# proguardFiles setting in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}

# Uncomment this to preserve the line number information for
# debugging stack traces.
#-keepattributes SourceFile,LineNumberTable

# If you keep the line number information, uncomment this to
# hide the original source file name.
#-renamesourcefileattribute SourceFile

# ---------------------------------------------------------------------------
# androidx.security:security-crypto -> Google Tink
#
# Tink's annotation classes come from JSR-305 (javax.annotation.*), which is
# compile-time only and never shipped in the APK. R8 therefore reports them as
# missing classes during release minification. Safe to ignore.
# ---------------------------------------------------------------------------
-dontwarn javax.annotation.**

# Tink resolves primitives and key templates reflectively via its registry,
# so the provider/primitive members must survive obfuscation. Without these
# rules EncryptedSharedPreferences fails at runtime with a
# GeneralSecurityException after minification.
-keep class com.google.crypto.tink.** { *; }
-keep interface com.google.crypto.tink.** { *; }
-dontwarn com.google.crypto.tink.**

# Keep the AndroidX security entry points that SessionStore calls directly.
-keep class androidx.security.crypto.** { *; }