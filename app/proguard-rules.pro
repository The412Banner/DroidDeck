# Only unused library code is dropped. Names stay, so crash logs read as before.
-dontobfuscate
-keepattributes SourceFile,LineNumberTable,*Annotation*,Signature,InnerClasses,EnclosingMethod

# Native code, the Lab and SteamGridDb look classes of the app up by name.
-keep class com.droiddeck.launcher.** { *; }

# These libraries call back into Java from native code.
-keep class org.webrtc.** { *; }
-keep class org.opencv.** { *; }
-keep class com.google.mediapipe.** { *; }
-keep class com.google.protobuf.** { *; }
-keep class org.khronos.openxr.** { *; }
-keep class com.github.luben.zstd.** { *; }
-keep class com.termux.** { *; }
-keep class com.flyfishxu.kadb.** { *; }

# Security providers are found by name.
-keep class org.bouncycastle.jce.provider.** { *; }
-keep class org.bouncycastle.jcajce.provider.** { *; }
-keep class org.conscrypt.** { *; }

-dontwarn com.google.errorprone.**
-dontwarn javax.annotation.**
-dontwarn com.google.mediapipe.**
-dontwarn javax.lang.model.**
-dontwarn org.apache.commons.compress.**
-dontwarn org.bouncycastle.**
-dontwarn org.tukaani.xz.**
