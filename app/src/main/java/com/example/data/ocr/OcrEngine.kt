package com.example.data.ocr

import android.graphics.Bitmap

enum class OcrEngineReadiness {
    READY,
    MISSING_MODEL,
    ERROR
}

data class OcrRegionResult(
    val engineId: String,
    val text: String,
    val confidence: Float,
    val wordConfidences: List<Float> = emptyList(),
    val durationMs: Long = 0L,
    val warning: String? = null,
    val languageHint: String = "ar",
    val preprocessingUsed: String = "original",
    val heapDeltaKb: Long = 0L
)

/**
 * Contract for any strictly on-device OCR engine (Tesseract4Android, ONNX PP-OCRv5, etc.).
 * Engines must never fabricate placeholder text when models are missing or unreadable.
 */
interface OnDeviceOcrEngine {
    val engineId: String
    val displayNameAr: String

    fun checkReadiness(requestedLanguages: List<String>): OcrEngineReadiness

    fun missingModelsMessage(requestedLanguages: List<String>): String?

    fun recognizeRegion(
        bitmap: Bitmap,
        requestedLanguages: List<String>,
        singleLine: Boolean = false
    ): OcrRegionResult?

    fun close()
}
