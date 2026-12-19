# Kino Android TV R8 shrinking rules (shrinking without obfuscation)
-dontobfuscate
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable

# Suppress warnings for optional compile-only or non-Android JVM references in third-party jars
-dontwarn javax.annotation.**
-dontwarn javax.naming.**
-dontwarn javax.lang.model.**
-dontwarn org.codehaus.mojo.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn sun.misc.Unsafe
-dontwarn java.lang.invoke.**
-dontwarn java.lang.instrument.**
-dontwarn java.lang.management.**
-dontwarn java.nio.file.**
-dontwarn android.window.**
-dontwarn kotlin.**
-dontwarn kotlinx.**
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn com.google.errorprone.**
-dontwarn com.google.j2objc.**
-dontwarn com.google.common.**
-dontwarn org.checkerframework.**
-dontwarn org.jspecify.**
-dontwarn com.frostwire.jlibtorrent.**
-dontwarn androidx.**
-dontwarn com.whl.quickjs.**
-dontwarn dev.jdtech.mpv.**
-dontwarn org.jsoup.**
-dontwarn com.google.gson.**

# 1. Android components and standard View / Parcelable / Enum contracts
-keep public class * extends android.app.Activity
-keep public class * extends android.app.Application
-keep public class * extends android.app.Service
-keep public class * extends android.content.BroadcastReceiver
-keep public class * extends android.content.ContentProvider
-keepclassmembers class * extends android.view.View {
    public <init>(android.content.Context);
    public <init>(android.content.Context, android.util.AttributeSet);
    public <init>(android.content.Context, android.util.AttributeSet, int);
}
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
-keepclassmembers class * implements android.os.Parcelable {
    public static final ** CREATOR;
}

# 2. All JNI native methods and native-library bridge packages
-keepclasseswithmembernames,includedescriptorclasses class * {
    native <methods>;
}
-keep class dev.jdtech.mpv.** { *; }
-keep class com.whl.quickjs.** { *; }
-keep class com.frostwire.jlibtorrent.swig.** { *; }
-keep class com.frostwire.jlibtorrent.AlertListener { *; }
-keep class com.frostwire.jlibtorrent.alerts.** { *; }
-keep class androidx.media3.decoder.ffmpeg.** { *; }
-keep class com.pilipala.marcomovie.NativePythonEngine { *; }
-keep class com.pilipala.marcomovie.QuickJsDeadline { *; }

# 3. Reflection targets inside Kino
-keep class com.pilipala.marcomovie.ProxyAddress { *; }
-keepclassmembers class com.pilipala.marcomovie.MoviePlayer {
    *** exo;
    boolean released;
}
-keepclassmembers class com.pilipala.marcomovie.TvV17DetailScreen { *; }
-keep class com.pilipala.marcomovie.TvHistoryPageHost { *; }
-keep class com.pilipala.marcomovie.TvHistoryHeaderView { *; }
-keep class com.pilipala.marcomovie.TvHistoryCardTheme { *; }
-keep class com.pilipala.marcomovie.TvHistoryCardView { *; }
-keep class com.pilipala.marcomovie.TvHistoryCardHolder { *; }
-keep class com.pilipala.marcomovie.TvHistoryGridAdapter { *; }

# 4. External Spider DEX / CatVod / X5 WebView host contracts
-keep class com.github.catvod.** { *; }
-keep class com.fongmi.android.tv.event.** { *; }
-keep class com.tencent.smtt.** { *; }
-keep class com.google.gson.** { *; }
-keep class org.jsoup.** { *; }
-keep class okhttp3.** { *; }
-keep class okio.** { *; }

# 5. Kotlin Coroutines ServiceLoader and AndroidX / Media3 reflection
-keep class kotlinx.coroutines.android.AndroidDispatcherFactory { *; }
-keep class kotlinx.coroutines.android.AndroidExceptionPreHandler { *; }
-keepnames class kotlinx.coroutines.internal.MainDispatcherFactory {}
-keepnames class kotlinx.coroutines.CoroutineExceptionHandler {}
-keepclassmembers class * implements androidx.media3.exoplayer.Renderer {
    public <init>(...);
}
-keepclassmembers class * extends androidx.media3.exoplayer.mediacodec.MediaCodecRenderer {
    public <init>(...);
}
-keep class androidx.media3.exoplayer.hls.HlsMediaSource$Factory { public <init>(...); }
-keep class androidx.media3.exoplayer.dash.DashMediaSource$Factory { public <init>(...); }
-keep class androidx.media3.exoplayer.rtsp.RtspMediaSource$Factory { public <init>(...); }
-keep class androidx.media3.exoplayer.source.DefaultMediaSourceFactory { *; }
-keep class androidx.recyclerview.widget.RecyclerView$LayoutManager { *; }
-keep class androidx.recyclerview.widget.GridLayoutManager { *; }
-keep class androidx.recyclerview.widget.LinearLayoutManager { *; }

# 6. Native Rust streaming engine JNI bridge
-keep class com.poixtig.kino.media.KinoRustStreamEngine { *; }
