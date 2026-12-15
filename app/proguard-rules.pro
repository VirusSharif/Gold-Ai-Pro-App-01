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

# Preserve Kotlin metadata and journal models for Moshi reflection & Room
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keep class com.example.domain.model.** { *; }
-keep class com.example.data.local.** { *; }

