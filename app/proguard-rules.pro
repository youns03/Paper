# Paper ProGuard / R8 rules — keeps JNI bridges for ONNX Runtime, Tesseract4Android, PdfBox, Room, Moshi, and WorkManager.

# Preserve ONNX Runtime Java + JNI bindings
-keep class ai.onnxruntime.** { *; }
-dontwarn ai.onnxruntime.**

# Preserve Tesseract4Android & Leptonica JNI bindings
-keep class com.googlecode.tesseract.** { *; }
-keep class com.googlecode.leptonica.** { *; }
-dontwarn com.googlecode.tesseract.**
-dontwarn com.googlecode.leptonica.**

# Preserve PdfBox-Android resources & font loading
-keep class com.tom_roush.pdfbox.** { *; }
-dontwarn com.tom_roush.pdfbox.**
-dontwarn org.bouncycastle.**

# Preserve Room & WorkManager reflection classes
-keep class * extends androidx.room.RoomDatabase
-keep class * extends androidx.work.ListenableWorker {
    public <init>(android.content.Context, androidx.work.WorkerParameters);
}

# Preserve Moshi generated adapters & Kotlin metadata
-keep class com.squareup.moshi.** { *; }
-keepattributes *Annotation*, Signature
-keepclassmembers class * {
    @com.squareup.moshi.Json <fields>;
}
-keep class com.example.data.remote.** { *; }
-keep class *JsonAdapter {
    public <init>(com.squareup.moshi.Moshi);
}
-keep @com.squareup.moshi.JsonClass class com.example.data.ocr.** { *; }

# OkHttp optional TLS platform classes not bundled on Android
-dontwarn org.conscrypt.**
-dontwarn org.openjsse.**
