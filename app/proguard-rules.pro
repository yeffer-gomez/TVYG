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

# Stack traces legibles en los informes de fallos de Play, sin revelar los
# nombres de fichero originales.
-keepattributes SourceFile,LineNumberTable
-renamesourcefileattribute SourceFile

# --- media3 / ExoPlayer -------------------------------------------------
# La librería trae sus propias reglas, pero renderers y extractores se
# instancian por reflexión según el contenedor del stream. Estas dos líneas son
# una red de seguridad conservadora: cuestan ~440 KB de APK y se pueden quitar
# en cuanto se compruebe en un dispositivo real que HLS y VOD siguen abriendo.
-keep class androidx.media3.exoplayer.** { *; }
-keep class androidx.media3.extractor.** { *; }
-dontwarn androidx.media3.**

# --- Glide --------------------------------------------------------------
-keep public class * implements com.bumptech.glide.module.GlideModule
-keep class * extends com.bumptech.glide.module.AppGlideModule { <init>(...); }
-keep public enum com.bumptech.glide.load.resource.bitmap.ImageHeaderParser$** {
    **[] $VALUES;
    public *;
}

# --- Kotlin -------------------------------------------------------------
-dontwarn kotlinx.coroutines.**

# --- Rhino (JavaScript embebido) ---------------------------------------
# Rhino ejecuta en modo interpretado (optimizationLevel = -1) y usa reflexión
# y carga dinámica de clases en tiempo de ejecución: hay que conservar todo el
# paquete para que el descriptor de paquetes pesados no se rompa en release.
-keep class org.mozilla.javascript.** { *; }
-dontwarn org.mozilla.javascript.**