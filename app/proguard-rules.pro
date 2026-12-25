# The parsers use no reflection; nothing extra to keep.
-dontwarn org.jetbrains.annotations.**

# ONNX Runtime: its native code looks up these Java classes by name (JNI), so they must keep their names.
-keep class ai.onnxruntime.** { *; }
-keepclasseswithmembernames class * { native <methods>; }
# LibVLC also calls back into Java from native code.
-keep class org.videolan.libvlc.** { *; }

# PdfBox-Android (books): loads fonts, filters and resources by name.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.gemalto.jp2.**
-dontwarn org.bouncycastle.**
-dontwarn com.tom_roush.pdfbox.**

# The log shows where in the app an error happened: names and line numbers must stay readable.
-keepattributes SourceFile,LineNumberTable
-keepnames class com.storyanalyser.** { *; }
-keepnames class * extends java.lang.Throwable
