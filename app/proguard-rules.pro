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
# PdfBox-Android: the JPEG 2000 codec is an optional dependency we don't ship
-dontwarn com.gemalto.jp2.**
# PdfBox loads fonts and resources by name
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
# ML Kit document scanner: the Play services module calls back into the client classes by name
-keep class com.google.mlkit.vision.documentscanner.** { *; }
-keep class com.google.android.gms.internal.mlkit_vision_doc** { *; }
-keep class com.google.mlkit.common.** { *; }
-keep class com.google.android.gms.common.internal.safeparcel.** { *; }

# Garmin Connect IQ companion SDK (parcelables and AIDL shared with Garmin Connect)
-keep class com.garmin.** { *; }
-dontwarn com.garmin.**
