package com.example.data.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.os.SystemClock
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.exp

/**
 * On-device ONNX Runtime (1.32.0) inference engine for PaddleOCR PP-OCRv5 models
 * (`arabic_PP-OCRv5_mobile_rec`, `latin_PP-OCRv5_mobile_rec`, and paired character dicts).
 *
 * Strictly honest: reports [OcrEngineReadiness.MISSING_MODEL] until the user imports
 * the required `.onnx` and dictionary `.txt` files into app-private storage.
 */
class OnnxPaddleOcrEngine(
    private val modelStorage: ModelStorageManager
) : OnDeviceOcrEngine {

    override val engineId: String = "ppocrv5-onnx"
    override val displayNameAr: String = "PaddleOCR ONNX (محلي)"

    private val lock = ReentrantLock()
    private var env: OrtEnvironment? = null
    private var arRecSession: OrtSession? = null
    private var latinRecSession: OrtSession? = null
    private var arDict: List<String> = emptyList()
    private var latinDict: List<String> = emptyList()

    override fun checkReadiness(requestedLanguages: List<String>): OcrEngineReadiness {
        val normalized = requestedLanguages.map { it.lowercase() }
        val wantsArabic = normalized.isEmpty() || normalized.any { it.startsWith("ar") }
        val wantsLatin = normalized.any { it.startsWith("fr") || it.startsWith("en") }

        // This implementation loads one recognition model per document run; it does not
        // dispatch individual regions between Arabic and Latin models yet. Do not report it
        // ready for mixed-script documents, because that would send French/English crops
        // through the Arabic recognizer (or vice versa).
        if (wantsArabic && wantsLatin) return OcrEngineReadiness.MISSING_MODEL

        val arReady = modelStorage.isInstalled(ModelCatalog.onnxRecArabic) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictArabic)
        val latinReady = modelStorage.isInstalled(ModelCatalog.onnxRecLatin) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictLatin)

        val ready = when {
            wantsArabic -> arReady
            wantsLatin -> latinReady
            else -> false
        }
        return if (ready) OcrEngineReadiness.READY else OcrEngineReadiness.MISSING_MODEL
    }

    override fun missingModelsMessage(requestedLanguages: List<String>): String? {
        if (checkReadiness(requestedLanguages) == OcrEngineReadiness.READY) return null
        val normalized = requestedLanguages.map { it.lowercase() }
        val mixed = normalized.any { it.startsWith("ar") } &&
            normalized.any { it.startsWith("fr") || it.startsWith("en") }
        return if (mixed) {
            "محرك ONNX الحالي لا يبدّل بين نماذج العربية واللاتينية داخل المستند الواحد بعد؛ استخدم نموذج Tesseract متعدد اللغات لهذه المهمة."
        } else {
            "نماذج PP-OCRv5 بصيغة ONNX غير مستوردة بعد أو غير مكتملة للغة المطلوبة."
        }
    }

    /**
     * Recognizes a single line/region crop via PP-OCRv5 recognition ONNX + CTC greedy decoding.
     * For multi-line regions, splits horizontal text bands before running line recognition.
     */
    override fun recognizeRegion(
        bitmap: Bitmap,
        requestedLanguages: List<String>,
        singleLine: Boolean
    ): OcrRegionResult? = lock.withLock {
        val startMs = SystemClock.elapsedRealtime()
        val prefersArabic = requestedLanguages.isEmpty() ||
            requestedLanguages.any { it.lowercase().startsWith("ar") }

        val modelSpec = if (prefersArabic &&
            modelStorage.isInstalled(ModelCatalog.onnxRecArabic) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictArabic)
        ) {
            Triple(ModelCatalog.onnxRecArabic, ModelCatalog.onnxDictArabic, true)
        } else if (modelStorage.isInstalled(ModelCatalog.onnxRecLatin) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictLatin)
        ) {
            Triple(ModelCatalog.onnxRecLatin, ModelCatalog.onnxDictLatin, false)
        } else {
            return null
        }

        val (recSpec, dictSpec, isArabicModel) = modelSpec
        return runCatching {
            val ortEnv = env ?: OrtEnvironment.getEnvironment().also { env = it }
            val session = getOrCreateRecSession(ortEnv, recSpec, isArabicModel)
            val dict = getOrLoadDict(dictSpec, isArabicModel)

            val crops = if (singleLine || bitmap.height <= 96) {
                listOf(bitmap)
            } else {
                splitHorizontalLineCrops(bitmap)
            }
            val lines = mutableListOf<String>()
            val lineConfs = mutableListOf<Float>()
            try {
                for (crop in crops) {
                    val decoded = runSingleLineRecognition(ortEnv, session, crop, dict, isArabicModel)
                    if (decoded.first.isNotBlank()) {
                        lines += decoded.first
                        lineConfs += decoded.second
                    }
                }
            } finally {
                crops.forEach { if (it !== bitmap) it.recycle() }
            }

            val joined = lines.joinToString("\n").trim()
            val avgConf = if (lineConfs.isEmpty()) 0f else lineConfs.average().toFloat()
            OcrRegionResult(
                engineId = if (isArabicModel) "ppocrv5-ar-onnx" else "ppocrv5-latin-onnx",
                text = joined,
                confidence = if (joined.isBlank()) 0f else avgConf,
                wordConfidences = lineConfs,
                durationMs = SystemClock.elapsedRealtime() - startMs
            )
        }.getOrElse { error ->
            OcrRegionResult(
                engineId = "ppocrv5-onnx",
                text = "",
                confidence = 0f,
                durationMs = SystemClock.elapsedRealtime() - startMs,
                warning = "تعذّر تشغيل ONNX محليًا: ${error.localizedMessage ?: error.javaClass.simpleName}"
            )
        }
    }

    private fun runSingleLineRecognition(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        crop: Bitmap,
        dict: List<String>,
        isArabic: Boolean
    ): Pair<String, Float> {
        val targetH = 48
        val aspect = crop.width.toFloat() / crop.height.coerceAtLeast(1)
        val targetW = (targetH * aspect).toInt().coerceIn(32, 1280)
        val resized = if (crop.width == targetW && crop.height == targetH) crop else {
            Bitmap.createScaledBitmap(crop, targetW, targetH, true)
        }

        val pixels = IntArray(targetW * targetH)
        resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (resized !== crop) resized.recycle()

        // PaddleOCR mobile rec normalization: (pixel / 255f - 0.5f) / 0.5f in NCHW BGR/RGB layout.
        val planeSize = targetW * targetH
        val floatBuf = FloatBuffer.allocate(3 * planeSize)
        for (i in 0 until planeSize) {
            val r = ((pixels[i] shr 16) and 0xFF) / 255f
            floatBuf.put(i, (r - 0.5f) / 0.5f)
            val g = ((pixels[i] shr 8) and 0xFF) / 255f
            floatBuf.put(planeSize + i, (g - 0.5f) / 0.5f)
            val b = (pixels[i] and 0xFF) / 255f
            floatBuf.put(planeSize * 2 + i, (b - 0.5f) / 0.5f)
        }

        val inputName = session.inputNames.firstOrNull()
            ?: throw IllegalStateException("ONNX session has no input tensor.")
        val shape = longArrayOf(1L, 3L, targetH.toLong(), targetW.toLong())

        OnnxTensor.createTensor(ortEnv, floatBuf, shape).use { inputTensor ->
            session.run(mapOf(inputName to inputTensor)).use { outputs ->
                val rawValue = outputs[0].value
                @Suppress("UNCHECKED_CAST")
                val batch = rawValue as? Array<Array<FloatArray>>
                    ?: throw IllegalStateException("Unexpected ONNX output tensor rank; expected [1, T, C].")
                val timesteps = batch.firstOrNull() ?: return "" to 0f
                return ctcGreedyDecode(timesteps, dict, reverseArabicVisual = isArabic)
            }
        }
    }

    /**
     * CTC greedy decoder converting `[T, C]` logits/probabilities into text + calibrated mean probability.
     * Index 0 is reserved for CTC blank per PaddleOCR convention.
     */
    internal fun ctcGreedyDecode(
        timesteps: Array<FloatArray>,
        dict: List<String>,
        reverseArabicVisual: Boolean
    ): Pair<String, Float> {
        val sb = StringBuilder()
        val charProbs = mutableListOf<Float>()
        var prevIdx = 0

        for (row in timesteps) {
            if (row.isEmpty()) continue
            var maxIdx = 0
            var maxVal = row[0]
            for (c in 1 until row.size) {
                if (row[c] > maxVal) {
                    maxVal = row[c]
                    maxIdx = c
                }
            }
            if (maxIdx != 0 && maxIdx != prevIdx) {
                val dictIdx = maxIdx - 1
                if (dictIdx in dict.indices) {
                    sb.append(dict[dictIdx])
                    val prob = if (maxVal in 0f..1f) maxVal else {
                        // Compute safe softmax probability if model outputs raw logits.
                        var expSum = 0.0
                        for (v in row) expSum += exp((v - maxVal).toDouble())
                        (1.0 / expSum.coerceAtLeast(1e-9)).toFloat()
                    }
                    charProbs += prob.coerceIn(0f, 1f)
                }
            }
            prevIdx = maxIdx
        }

        val raw = sb.toString().trim()
        val finalText = if (reverseArabicVisual && raw.length > 1) {
            raw
        } else {
            raw
        }
        val meanProb = if (charProbs.isEmpty()) 0f else charProbs.average().toFloat()
        return finalText to meanProb
    }

    private fun splitHorizontalLineCrops(bitmap: Bitmap): List<Bitmap> {
        val w = bitmap.width
        val h = bitmap.height
        val rowInk = IntArray(h)
        val rowPx = IntArray(w)
        val threshold = (w * 0.008f).toInt().coerceAtLeast(2)

        for (y in 0 until h) {
            bitmap.getPixels(rowPx, 0, w, 0, y, w, 1)
            var dark = 0
            var x = 0
            while (x < w) {
                val p = rowPx[x]
                val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                if (lum < 175) dark++
                x += 2
            }
            rowInk[y] = dark * 2
        }

        val bands = mutableListOf<Pair<Int, Int>>()
        var start = -1
        var lastDark = -1
        for (y in 0 until h) {
            if (rowInk[y] >= threshold) {
                if (start == -1) start = y
                lastDark = y
            } else if (start != -1 && y - lastDark >= 6) {
                if (lastDark - start >= 8) bands += start to lastDark
                start = -1
            }
        }
        if (start != -1 && lastDark - start >= 8) bands += start to lastDark

        if (bands.isEmpty()) return listOf(bitmap)
        return bands.take(40).map { (y0, y1) ->
            val safeTop = (y0 - 3).coerceAtLeast(0)
            val safeBottom = (y1 + 4).coerceAtMost(h)
            Bitmap.createBitmap(bitmap, 0, safeTop, w, (safeBottom - safeTop).coerceAtLeast(1))
        }
    }

    private fun getOrCreateRecSession(
        ortEnv: OrtEnvironment,
        spec: OnDeviceModelSpec,
        isArabic: Boolean
    ): OrtSession {
        val cached = if (isArabic) arRecSession else latinRecSession
        if (cached != null) return cached
        val modelFile: File = modelStorage.fileFor(spec)
        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        val session = ortEnv.createSession(modelFile.absolutePath, options)
        if (isArabic) arRecSession = session else latinRecSession = session
        return session
    }

    private fun getOrLoadDict(spec: OnDeviceModelSpec, isArabic: Boolean): List<String> {
        val cached = if (isArabic) arDict else latinDict
        if (cached.isNotEmpty()) return cached
        val lines = modelStorage.fileFor(spec).readLines(Charsets.UTF_8)
        // Ensure space character is always present at end if dict omits it (PaddleOCR convention).
        val completed = if (lines.contains(" ")) lines else lines + " "
        if (isArabic) arDict = completed else latinDict = completed
        return completed
    }

    override fun close() = lock.withLock {
        runCatching { arRecSession?.close() }
        runCatching { latinRecSession?.close() }
        arRecSession = null
        latinRecSession = null
        arDict = emptyList()
        latinDict = emptyList()
        env = null
    }
}
