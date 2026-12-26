package com.example.data.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Shader
import android.graphics.Typeface
import android.os.SystemClock
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import com.example.data.pdf.ImageEnhancer
import com.example.domain.model.EnhancementOptions
import java.util.Random

/**
 * Runs the real [ArabicBenchmarkSuite] on the **target Android device** across installed local
 * engines (`PP-OCRv5 ONNX` vs `Tesseract`) and records **genuine measured** CER, WER, numeric
 * accuracy, missing-word ratio, page latency (ms), installed model size (bytes), and heap delta (KB).
 *
 * Ensures heavy engines are run sequentially and idle sessions are evicted between engines to
 * respect low-RAM devices.
 */
object OnDeviceBenchmarkRunner {

    fun runInstalledEngines(
        context: Context,
        modelStorage: ModelStorageManager,
        onProgress: (String) -> Unit = {}
    ): List<ModelBenchmarkSummary> {
        val results = mutableListOf<ModelBenchmarkSummary>()
        val typeface = ResourcesCompat.getFont(context, R.font.ibm_plex_sans_arabic) ?: Typeface.DEFAULT

        // 1. PP-OCRv5 ONNX (run independently, then release RAM before Tesseract).
        val onnx = OnnxPaddleOcrEngine(modelStorage)
        if (onnx.checkReadiness(listOf("ar")) == OcrEngineReadiness.READY) {
            onProgress("جارٍ قياس دقة وسرعة PP-OCRv5 ONNX…")
            val sizeBytes = listOf(ModelCatalog.onnxDet, ModelCatalog.onnxRecArabic, ModelCatalog.onnxDictArabic, ModelCatalog.onnxRecLatin, ModelCatalog.onnxDictLatin)
                .filter { modelStorage.isInstalled(it) }
                .sumOf { modelStorage.fileFor(it).length() }
            results += benchmarkEngine(
                engine = onnx,
                engineLabelAr = "PP-OCRv5 Arabic/Latin (ONNX محلي)",
                modelSizeBytes = sizeBytes,
                typeface = typeface,
                strengthsAr = "أعلى دقة على العربية الموصولة وصور الهاتف والضوضاء؛ يدعم اللاتينية بنموذج مخصص.",
                weaknessesAr = "يتطلب كشف الأسطر (DBNet) وضبط اتجاه RTL + الأرقام الهندية/اللكنات الفرنسية."
            )
            onnx.close()
            System.gc()
        }

        // 2. Tesseract local (best or fast — whichever is installed).
        val tess = TesseractOcrEngine(modelStorage)
        if (tess.checkReadiness(listOf("ar")) == OcrEngineReadiness.READY) {
            val isBest = modelStorage.isInstalled(ModelCatalog.tessAraBest)
            onProgress("جارٍ قياس دقة وسرعة Tesseract (${if (isBest) "best" else "fast"})…")
            val specs = if (isBest) {
                listOf(ModelCatalog.tessAraBest, ModelCatalog.tessFraBest, ModelCatalog.tessEngBest)
            } else {
                listOf(ModelCatalog.tessAraFast, ModelCatalog.tessFraFast, ModelCatalog.tessEngFast)
            }
            val sizeBytes = specs.filter { modelStorage.isInstalled(it) }.sumOf { modelStorage.fileFor(it).length() }
            results += benchmarkEngine(
                engine = tess,
                engineLabelAr = if (isBest) "Tesseract Arabic (tessdata_best)" else "Tesseract Arabic (tessdata_fast)",
                modelSizeBytes = sizeBytes,
                typeface = typeface,
                strengthsAr = "مستقل تمامًا للتحقق المزدوج؛ جيد على المطبوع النظيف والأرقام الغربية.",
                weaknessesAr = "أضعف على الظلال والميلان والنصوص العربية الصغيرة والمشابكة."
            )
            tess.close()
            System.gc()
        }

        return results
    }

    private fun benchmarkEngine(
        engine: OnDeviceOcrEngine,
        engineLabelAr: String,
        modelSizeBytes: Long,
        typeface: Typeface,
        strengthsAr: String,
        weaknessesAr: String
    ): ModelBenchmarkSummary {
        val reports = mutableListOf<OcrBenchmarkReport>()
        val durations = mutableListOf<Long>()
        var peakDeltaKb = 0L

        for (sample in ArabicBenchmarkSuite.samples) {
            val rawBmp = renderSampleBitmap(sample, typeface)
            val (enhanced, _) = ImageEnhancer.enhanceWithMetrics(
                rawBmp,
                EnhancementOptions(autoContrast = true, removeShadows = true, sharpenText = true),
                autoDeskew = true
            )
            if (enhanced !== rawBmp) rawBmp.recycle()

            try {
                val beforeBytes = usedHeapBytes()
                val t0 = SystemClock.elapsedRealtime()
                val res = engine.recognizeRegion(enhanced, sample.languages, singleLine = false)
                val dt = SystemClock.elapsedRealtime() - t0
                val deltaKb = ((usedHeapBytes() - beforeBytes).coerceAtLeast(0L)) / 1024L
                if (deltaKb > peakDeltaKb) peakDeltaKb = deltaKb
                durations += dt

                val hyp = ArabicTextPostProcessor.process(res?.text.orEmpty(), sample.isTableCell).normalizedText
                val report = OcrEvaluationMetrics.evaluateSample(
                    sampleId = sample.id,
                    category = sample.condition.labelAr,
                    referenceText = sample.groundTruth,
                    hypothesisText = hyp,
                    flaggedUncertaintyRatio = if ((res?.confidence ?: 0f) < OcrVerificationEngine.HIGH_CONFIDENCE_THRESHOLD) 1f else 0f
                )
                reports += report
            } finally {
                enhanced.recycle()
            }
        }

        val count = reports.size.coerceAtLeast(1)
        return ModelBenchmarkSummary(
            engineId = engine.engineId,
            engineLabelAr = engineLabelAr,
            modelSizeBytes = modelSizeBytes,
            avgCer = reports.sumOf { it.cer.toDouble() }.toFloat() / count,
            avgWer = reports.sumOf { it.wer.toDouble() }.toFloat() / count,
            avgNumericAccuracy = reports.sumOf { it.numericAccuracy.toDouble() }.toFloat() / count,
            avgMissingWordRatio = reports.sumOf { it.missingWordRatio.toDouble() }.toFloat() / count,
            avgPageMs = if (durations.isEmpty()) 0L else durations.average().toLong(),
            peakHeapDeltaKb = peakDeltaKb,
            sampleReports = reports,
            strengthsAr = strengthsAr,
            weaknessesAr = weaknessesAr
        )
    }

    private fun renderSampleBitmap(sample: ArabicBenchmarkSample, typeface: Typeface): Bitmap {
        val width = 1100
        val height = 220
        val bmp = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(bmp)
        canvas.drawColor(if (sample.lowContrast) Color.rgb(225, 224, 218) else Color.WHITE)

        if (sample.addShadow) {
            val paint = Paint().apply {
                shader = LinearGradient(
                    0f, 0f, width.toFloat(), height.toFloat(),
                    Color.argb(65, 90, 90, 90),
                    Color.TRANSPARENT,
                    Shader.TileMode.CLAMP
                )
            }
            canvas.drawRect(0f, 0f, width.toFloat(), height.toFloat(), paint)
        }

        if (sample.skewDeg != 0f) {
            canvas.save()
            canvas.rotate(sample.skewDeg, width / 2f, height / 2f)
        }

        val tp = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (sample.lowContrast) Color.rgb(95, 95, 95) else Color.rgb(20, 20, 20)
            textSize = sample.fontSizeSp * 2.1f
            this.typeface = typeface
        }
        val layout = StaticLayout.Builder.obtain(sample.groundTruth, 0, sample.groundTruth.length, tp, width - 80)
            .setAlignment(Layout.Alignment.ALIGN_NORMAL)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setLineSpacing(6f, 1.15f)
            .build()
        canvas.save()
        canvas.translate(40f, 40f)
        layout.draw(canvas)
        canvas.restore()

        if (sample.skewDeg != 0f) {
            canvas.restore()
        }

        if (sample.addNoise) {
            val rng = Random(sample.id.hashCode().toLong())
            val pixels = IntArray(width * height)
            bmp.getPixels(pixels, 0, width, 0, 0, width, height)
            for (i in pixels.indices) {
                if (rng.nextInt(100) < 3) {
                    val delta = rng.nextInt(45) - 22
                    val p = pixels[i]
                    val r = (((p shr 16) and 0xFF) + delta).coerceIn(0, 255)
                    val g = (((p shr 8) and 0xFF) + delta).coerceIn(0, 255)
                    val b = ((p and 0xFF) + delta).coerceIn(0, 255)
                    pixels[i] = Color.rgb(r, g, b)
                }
            }
            bmp.setPixels(pixels, 0, width, 0, 0, width, height)
        }

        return bmp
    }

    private fun usedHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }
}
