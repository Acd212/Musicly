# Reglas de R8/ProGuard de Musicly.
# Ampliar cuando se integren NewPipe Extractor, jaudiotagger y LAME JNI.

# Conservar nombres de clases de entrada de la app.
-keep class com.alvaro.musicly.MainActivity { *; }

# jaudiotagger: usa reflexión y clases opcionales de imagen/XML.
-keep class org.jaudiotagger.** { *; }
-dontwarn org.jaudiotagger.**
-dontwarn java.awt.**
-dontwarn javax.imageio.**

# NewPipe Extractor: carga clases por reflexión (servicios, protos, Rhino).
-keep class org.schabi.newpipe.extractor.** { *; }
-keep class org.mozilla.javascript.** { *; }
-keep class org.mozilla.classfile.ClassFileWriter
-dontwarn org.mozilla.javascript.tools.**
-dontwarn javax.script.**
-dontwarn jdk.dynalink.**
-dontwarn java.beans.**
-dontwarn org.schabi.newpipe.extractor.**
-dontwarn javax.annotation.**
-dontwarn com.google.protobuf.**
