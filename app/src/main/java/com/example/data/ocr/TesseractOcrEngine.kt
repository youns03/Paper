package com.example.data.ocr

import android.graphics.Bitmap
import android.os.SystemClock
import com.googlecode.tesseract.android.TessBaseAPI
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock

/**
 * On-device Tesseract4Android (4.9.0) OCR engine.
 *
 * Strictly loads data models from app-private `filesDir/models/` via [ModelStorageManager].
 * Automatically prefers `tessdata_best` over `tessdata_fast` for Arabic accuracy.
 */
class TesseractOcrEngine(
    private val modelStorage: ModelStorageManager
) : OnDeviceOcrEngine {

    override val engineId: String = "tesseract"
    override val displayNameAr: String = "Tesseract OCR (محلي)"

    private val lock = ReentrantLock()
    private var api: TessBaseAPI? = null
    private var loadedKey: String? = null
    private var usedBestTier: Boolean = false

    override fun checkReadiness(requestedLanguages: List<String>): OcrEngineReadiness {
        val prepared = modelStorage.prepareMergedTesseractDataPath(requestedLanguages)
        return if (prepared != null) OcrEngineReadiness.READY else OcrEngineReadiness.MISSING_MODEL
    }

    override fun missingModelsMessage(requestedLanguages: List<String>): String? {
        val missing = modelStorage.missingTesseractLangs(requestedLanguages)
        if (missing.isEmpty()) return null
        val labels = missing.joinToString("، ") {
            when (it) {
                "ara" -> "العربية (ara)"
                "fra" -> "الفرنسية (fra)"
                "eng" -> "الإنجليزية (eng)"
                else -> it
            }
        }
        return "نماذج Tesseract غير مثبتة للغات: $labels. يمكنك تنزيلها مرة واحدة من الإعدادات."
    }

    override fun recognizeRegion(
        bitmap: Bitmap,
        requestedLanguages: List<String>,
        singleLine: Boolean
    ): OcrRegionResult? = lock.withLock {
        val prepared = modelStorage.prepareMergedTesseractDataPath(requestedLanguages)
            ?: return null
        val (dataPath, langExpr, isBest) = prepared
        val key = "$dataPath|$langExpr"
        val lockedIds = langExpr.split("+").mapNotNull { lang ->
            when (lang) {
                "ara" -> if (isBest) ModelCatalog.tessAraBest.id else ModelCatalog.tessAraFast.id
                "fra" -> if (isBest) ModelCatalog.tessFraBest.id else ModelCatalog.tessFraFast.id
                "eng" -> if (isBest) ModelCatalog.tessEngBest.id else ModelCatalog.tessEngFast.id
                else -> null
            }
        }

        val startMs = SystemClock.elapsedRealtime()
        return ActiveModelRegistry.withModels(lockedIds) {
            runCatching {
                val tess = ensureInitialized(dataPath, langExpr, key, isBest) ?: return@withModels null
                tess.setPageSegMode(
                    if (singleLine) TessBaseAPI.PageSegMode.PSM_SINGLE_LINE
                    else TessBaseAPI.PageSegMode.PSM_SINGLE_BLOCK
                )
            tess.setImage(bitmap)
            // Force recognition before reading confidences and word iterator.
            val rawText = tess.utF8Text.orEmpty().trim()
            val meanConf = (tess.meanConfidence().coerceIn(0, 100) / 100f)

            val wordConfs = mutableListOf<Float>()
            val iterator = tess.resultIterator
            if (iterator != null) {
                try {
                    iterator.begin()
                    do {
                        val c = iterator.confidence(TessBaseAPI.PageIteratorLevel.RIL_WORD)
                        if (c.isFinite() && c >= 0f) {
                            wordConfs += (c.coerceIn(0f, 100f) / 100f)
                        }
                    } while (iterator.next(TessBaseAPI.PageIteratorLevel.RIL_WORD))
                } finally {
                    iterator.delete()
                }
            }
            tess.clear()

            val effectiveConf = if (wordConfs.isNotEmpty()) {
                val avgWords = wordConfs.average().toFloat()
                // Combine mean confidence with the weakest quartile to surface uncertain words honestly.
                val sorted = wordConfs.sorted()
                val p25 = sorted[(sorted.size * 0.25f).toInt().coerceIn(0, sorted.lastIndex)]
                (avgWords * 0.72f + p25 * 0.28f).coerceIn(0f, 1f)
            } else {
                meanConf
            }

            OcrRegionResult(
                engineId = if (usedBestTier) "tesseract-best" else "tesseract-fast",
                text = rawText,
                confidence = if (rawText.isBlank()) 0f else effectiveConf,
                wordConfidences = wordConfs,
                durationMs = SystemClock.elapsedRealtime() - startMs,
                warning = if (!usedBestTier) "تمت القراءة بنموذج tessdata_fast الخفيف؛ نزّل tessdata_best لأعلى دقة عربية." else null
            )
        }.getOrElse { error ->
            OcrRegionResult(
                engineId = "tesseract",
                text = "",
                confidence = 0f,
                durationMs = SystemClock.elapsedRealtime() - startMs,
                warning = "تعذّر تشغيل Tesseract محليًا: ${error.localizedMessage ?: error.javaClass.simpleName}"
            )
            }
        }
    }

    private fun ensureInitialized(
        dataPath: String,
        langExpr: String,
        key: String,
        isBest: Boolean
    ): TessBaseAPI? {
        if (api != null && loadedKey == key) return api
        api?.recycle()
        api = null
        val fresh = TessBaseAPI()
        val ok = fresh.init(dataPath, langExpr, TessBaseAPI.OEM_LSTM_ONLY)
        if (!ok) {
            fresh.recycle()
            return null
        }
        fresh.setVariable("preserve_interword_spaces", "1")
        fresh.setVariable("user_defined_dpi", "300")
        api = fresh
        loadedKey = key
        usedBestTier = isBest
        return fresh
    }

    override fun close() = lock.withLock {
        runCatching { api?.recycle() }
        api = null
        loadedKey = null
    }
}
