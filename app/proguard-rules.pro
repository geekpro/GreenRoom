# Add project specific ProGuard rules here.
# By default, the flags in this file are appended to flags specified
# in /opt/android-sdk/tools/proguard/proguard-android.txt
# You can edit the include path and order by changing the proguardFiles
# directive in build.gradle.
#
# For more details, see
#   http://developer.android.com/guide/developing/tools/proguard.html

# Add any project specific keep options here:

# If your project uses WebView with JS, uncomment the following
# and specify the fully qualified class name to the JavaScript interface
# class:
#-keepclassmembers class fqcn.of.javascript.interface.for.webview {
#   public *;
#}
-dontobfuscate
-keep class org.libtorrent4j.swig.libtorrent_jni {*;}
-keep class org.proninyaroslav.libretorrent.** {*;}
-keep class org.nanohttpd.** {*;}

# SlidingPaneLayout 1.2.0 reports the end of an aborted slide with a null view. The listener in
# androidx.navigation doesn't use that view, but Kotlin's check of the parameter would crash the app
-assumenosideeffects class kotlin.jvm.internal.Intrinsics {
    public static void checkNotNullParameter(java.lang.Object, java.lang.String);
}
