# Reglas ProGuard / R8 para NAS Music Drop

# SMBJ (SMB2/3 + criptografía BouncyCastle)
-keep class com.hierynomus.** { *; }
-keep class org.bouncycastle.** { *; }
-keep class net.engio.mbassy.** { *; }
-dontwarn com.hierynomus.**
-dontwarn org.bouncycastle.**
-dontwarn net.engio.mbassy.**
-dontwarn javax.security.**
-dontwarn java.lang.management.**

# NewPipeExtractor (+ Rhino JS engine, protobuf, jackson/grimoire/jsoup)
-keep class org.schabi.newpipe.** { *; }
-keep class org.mozilla.** { *; }
-keep class org.jsoup.** { *; }
-dontwarn org.schabi.newpipe.**
-dontwarn org.mozilla.**
-dontwarn org.jsoup.**
-dontwarn com.grack.**

# LAME (JNI nativo)
-keep class com.lame.** { *; }
-keep class io.github.lijieqing.** { *; }
-keepclasseswithmembernames class * {
    native <methods>;
}

# JAudioTagger (FLAC Vorbis comments + portada)
-keep class org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**
-dontwarn javax.xml.**

# Modelos y enums usados por serialización / reflexión
-keep class com.nasmusicdrop.app.data.model.** { *; }
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod
-keepclassmembers enum * {
    public static **[] values();
    public static ** valueOf(java.lang.String);
}
