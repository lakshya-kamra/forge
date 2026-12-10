# kotlinx.serialization (bundled JSON assets and API payloads)
-keepattributes *Annotation*, InnerClasses, Signature, Exceptions
-dontnote kotlinx.serialization.**
-keepclassmembers class kotlinx.serialization.json.** { *** Companion; }
-keepclasseswithmembers class kotlinx.serialization.json.** { kotlinx.serialization.KSerializer serializer(...); }
-keep,includedescriptorclasses class com.laksh.forge.**$$serializer { *; }
-keepclassmembers class com.laksh.forge.** { *** Companion; }
-keepclasseswithmembers class com.laksh.forge.** { kotlinx.serialization.KSerializer serializer(...); }

# OkHttp / Okio optional platform integrations
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn javax.annotation.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**

# PDFBox-Android loads fonts, filters and resources reflectively; its JPEG2000 decoder is optional.
-keep class com.tom_roush.pdfbox.** { *; }
-keep class com.tom_roush.fontbox.** { *; }
-keep class com.tom_roush.harmony.** { *; }
-dontwarn com.gemalto.jp2.**
-dontwarn com.tom_roush.pdfbox.**

# ---- MediaPipe Tasks 1.2.3 (Form check pose). The AARs ship no consumer rules.
# libmediapipe_tasks_jni.so exports JNI methods for framework.{Graph,Packet,PacketCreator,
# PacketGetter,AndroidAssetUtil,AndroidPacketCreator} and tasks.core.{BaseOptionsUtils,
# ModelResourcesCache,ModelResourcesCacheService}, and looks up MediaPipeException, Packet,
# PacketCreator, PacketListCallback, TextureReleaseCallback and ProtoUtil$SerializedMessage
# by name. The task graph and calculator options are protobuf-lite messages (no flatbuffers
# Java classes ship in 1.2.3). Keeping the namespace whole is the safe choice.
-keep class com.google.mediapipe.** { *; }
-keep interface com.google.mediapipe.** { *; }
-dontwarn com.google.mediapipe.**
# protobuf-lite reads generated message fields reflectively.
-keep class * extends com.google.protobuf.GeneratedMessageLite { *; }
-dontwarn com.google.protobuf.**
# Flogger (MediaPipe's logger) loads its platform backend by class name.
-keep class com.google.common.flogger.** { *; }
-dontwarn com.google.common.flogger.**
# Guava / AutoValue compile-time annotations that are absent at runtime.
-dontwarn com.google.auto.value.**
-dontwarn org.checkerframework.**
-dontwarn com.google.errorprone.annotations.**
-dontwarn com.google.j2objc.annotations.**
-dontwarn sun.misc.Unsafe
# datatransport instantiates its backend from manifest meta-data by class name.
-keep class com.google.android.datatransport.cct.CctBackendFactory { <init>(); }
