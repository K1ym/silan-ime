# Silan IME R8 / ProGuard rules
# Keep all native JNI bridges, Sherpa-ONNX config classes, and Android manifest components.

-keep class io.silan.ime.rime.Rime {
    *;
}
-keep class io.silan.ime.rime.RimeSnapshot {
    *;
}

# sherpa-onnx JNI looks up Kotlin config classes & fields via FindClass/GetFieldID.
-keep class com.k2fsa.sherpa.onnx.** {
    *;
}

# Keep Android services & activities declared in AndroidManifest.xml.
-keep public class io.silan.ime.SilanImeService
-keep public class io.silan.ime.SetupActivity
-keep public class io.silan.ime.pairing.SilanQrScanActivity
-keep public class io.silan.ime.voice.VoicePermissionActivity
-keep public class io.silan.ime.voice.VoiceCaptureForegroundService

# OkHttp 4 optional platform / TLS integrations.
-dontwarn okhttp3.**
-dontwarn okio.**
-dontwarn org.conscrypt.**
-dontwarn org.bouncycastle.**
-dontwarn org.openjsse.**
-dontwarn javax.annotation.**
-dontwarn java.lang.invoke.**

# Keep useful stack traces while shrinking aggressively.
-keepattributes SourceFile,LineNumberTable
