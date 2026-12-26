package com.example.data.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import android.graphics.Bitmap
import android.os.SystemClock
import com.example.domain.model.BoundingBox
import java.io.File
import java.nio.FloatBuffer
import java.util.concurrent.locks.ReentrantLock
import kotlin.concurrent.withLock
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Full on-device ONNX Runtime inference engine for PaddleOCR PP-OCRv5:
 * - **Detection**: `PP-OCRv5_mobile_det` (DBNet) with exact official BGR ImageNet normalization.
 * - **Recognition**: `arabic_PP-OCRv5_mobile_rec` (747-char dict) & `latin_PP-OCRv5_mobile_rec` (836-char dict)
 *   with exact official BGR `(x/255 - 0.5) / 0.5` normalization and PaddleOCR `pred_reverse` for Arabic.
 * - **Memory-safe**: lazy per-model sessions, capped intra-op threads, explicit idle session release,
 *   and [ActiveModelRegistry] guards preventing deletion during active inference.
 */
class OnnxPaddleOcrEngine(
    private val modelStorage: ModelStorageManager
) : OnDeviceOcrEngine {

    override val engineId: String = "ppocrv5-onnx"
    override val displayNameAr: String = "PaddleOCR PP-OCRv5 (ONNX محلي)"

    private val lock = ReentrantLock()
    private var env: OrtEnvironment? = null
    private var detSession: OrtSession? = null
    private var arRecSession: OrtSession? = null
    private var latinRecSession: OrtSession? = null
    private var arDict: List<String> = emptyList()
    private var latinDict: List<String> = emptyList()

    override fun checkReadiness(requestedLanguages: List<String>): OcrEngineReadiness {
        val wantsArabic = requestedLanguages.isEmpty() ||
            requestedLanguages.any { it.lowercase().startsWith("ar") }
        val wantsLatin = requestedLanguages.any {
            val l = it.lowercase()
            l.startsWith("fr") || l.startsWith("en")
        }
        val arReady = modelStorage.isInstalled(ModelCatalog.onnxRecArabic) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictArabic)
        val latinReady = modelStorage.isInstalled(ModelCatalog.onnxRecLatin) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictLatin)

        return if ((wantsArabic && arReady) || (wantsLatin && latinReady) || arReady || latinReady) {
            OcrEngineReadiness.READY
        } else {
            OcrEngineReadiness.MISSING_MODEL
        }
    }

    override fun missingModelsMessage(requestedLanguages: List<String>): String? {
        if (checkReadiness(requestedLanguages) == OcrEngineReadiness.READY) return null
        return "يرجى تنزيل حزمة PP-OCRv5 (كشف الأسطر + نموذج التعرّف + القاموس) من مدير النماذج."
    }

    fun hasDetector(): Boolean = modelStorage.isInstalled(ModelCatalog.onnxDet)

    /**
     * Runs real PP-OCRv5 Mobile Det (DBNet) on a page/region bitmap and returns normalized text-line boxes
     * sorted in proper reading order (RTL within rows for Arabic documents, LTR for Latin).
     */
    fun detectTextLines(bitmap: Bitmap, primaryIsRtl: Boolean = true): List<BoundingBox> = lock.withLock {
        if (!hasDetector() || bitmap.width < 16 || bitmap.height < 16) return emptyList()
        return ActiveModelRegistry.withModels(listOf(ModelCatalog.onnxDet.id)) {
            runCatching {
                val ortEnv = getOrCreateEnv()
                val session = getOrCreateDetSession(ortEnv)
                val spec = ModelCatalog.onnxDet
                val maxSide = spec.preprocessing.resizeLong ?: 960
                val srcW = bitmap.width
                val srcH = bitmap.height
                val scale = min(1f, maxSide.toFloat() / max(srcW, srcH).toFloat())
                val targetW = (((srcW * scale) / 32f).roundToInt() * 32).coerceIn(32, maxSide)
                val targetH = (((srcH * scale) / 32f).roundToInt() * 32).coerceIn(32, maxSide)

                val resized = if (srcW == targetW && srcH == targetH) bitmap else {
                    Bitmap.createScaledBitmap(bitmap, targetW, targetH, true)
                }
                val pixels = IntArray(targetW * targetH)
                resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
                if (resized !== bitmap) resized.recycle()

                // Official PP-OCRv5_mobile_det preprocessing: BGR channel order + ImageNet mean/std.
                val mean = spec.preprocessing.mean
                val std = spec.preprocessing.std
                val plane = targetW * targetH
                val floatBuf = FloatBuffer.allocate(3 * plane)
                for (i in 0 until plane) {
                    val p = pixels[i]
                    val b = ((p and 0xFF) / 255f - mean[0]) / std[0]
                    val g = (((p shr 8) and 0xFF) / 255f - mean[1]) / std[1]
                    val r = (((p shr 16) and 0xFF) / 255f - mean[2]) / std[2]
                    floatBuf.put(i, b)
                    floatBuf.put(plane + i, g)
                    floatBuf.put(plane * 2 + i, r)
                }

                val inputName = session.inputNames.firstOrNull() ?: return@runCatching emptyList()
                val shape = longArrayOf(1L, 3L, targetH.toLong(), targetW.toLong())
                OnnxTensor.createTensor(ortEnv, floatBuf, shape).use { inputTensor ->
                    session.run(mapOf(inputName to inputTensor)).use { outputs ->
                        val probMap = extractProbMap(outputs[0].value, targetH, targetW)
                            ?: return@runCatching emptyList()
                        val boxes = dbPostProcess(
                            probMap = probMap,
                            width = targetW,
                            height = targetH,
                            thresh = spec.postprocessing.thresh,
                            boxThresh = spec.postprocessing.boxThresh,
                            maxCandidates = spec.postprocessing.maxCandidates,
                            unclipRatio = spec.postprocessing.unclipRatio
                        )
                        sortBoxesReadingOrder(boxes, isRtl = primaryIsRtl)
                    }
                }
            }.getOrDefault(emptyList())
        }
    }

    /**
     * Recognizes a single line/region crop via PP-OCRv5 recognition ONNX + CTC greedy decoding.
     * Uses real PP-OCRv5 Mobile Det to find multi-line crops when installed, else horizontal projection.
     */
    override fun recognizeRegion(
        bitmap: Bitmap,
        requestedLanguages: List<String>,
        singleLine: Boolean
    ): OcrRegionResult? = lock.withLock {
        val startMs = SystemClock.elapsedRealtime()
        val prefersArabic = requestedLanguages.isEmpty() ||
            requestedLanguages.any { it.lowercase().startsWith("ar") }
        val wantsLatin = requestedLanguages.any {
            val l = it.lowercase()
            l.startsWith("fr") || l.startsWith("en")
        }

        val arInstalled = modelStorage.isInstalled(ModelCatalog.onnxRecArabic) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictArabic)
        val latinInstalled = modelStorage.isInstalled(ModelCatalog.onnxRecLatin) &&
            modelStorage.isInstalled(ModelCatalog.onnxDictLatin)

        val modelSpec = when {
            prefersArabic && arInstalled -> Triple(ModelCatalog.onnxRecArabic, ModelCatalog.onnxDictArabic, true)
            wantsLatin && latinInstalled -> Triple(ModelCatalog.onnxRecLatin, ModelCatalog.onnxDictLatin, false)
            arInstalled -> Triple(ModelCatalog.onnxRecArabic, ModelCatalog.onnxDictArabic, true)
            latinInstalled -> Triple(ModelCatalog.onnxRecLatin, ModelCatalog.onnxDictLatin, false)
            else -> return null
        }

        val (recSpec, dictSpec, isArabicModel) = modelSpec
        val lockedIds = buildList {
            add(recSpec.id)
            add(dictSpec.id)
            if (!singleLine && hasDetector()) add(ModelCatalog.onnxDet.id)
        }

        return ActiveModelRegistry.withModels(lockedIds) {
            runCatching {
                val heapBeforeBytes = currentUsedHeapBytes()
                val ortEnv = getOrCreateEnv()
                val session = getOrCreateRecSession(ortEnv, recSpec, isArabicModel)
                val dict = getOrLoadDict(dictSpec, isArabicModel)

                if (!verifyOutputClassesMatchDict(recSpec, dict.size)) {
                    return@runCatching OcrRegionResult(
                        engineId = if (isArabicModel) "ppocrv5-ar-onnx" else "ppocrv5-latin-onnx",
                        text = "",
                        confidence = 0f,
                        durationMs = SystemClock.elapsedRealtime() - startMs,
                        warning = "عدم توافق أبعاد مخرجات ${recSpec.name} مع قاموس الأحرف (${dict.size}).",
                        languageHint = if (isArabicModel) "ar" else "latin",
                        preprocessingUsed = "validation-failed"
                    )
                }

                // Memory safety: evict the unused recognition session if available heap is tight (< 64 MiB).
                if (availableHeapMb() < 64L) {
                    releaseUnusedRecSession(keepArabic = isArabicModel)
                }

                val crops = if (singleLine || bitmap.height <= 96) {
                    listOf(bitmap)
                } else {
                    val detected = if (hasDetector()) {
                        detectTextLines(bitmap, primaryIsRtl = isArabicModel)
                    } else emptyList()
                    if (detected.isNotEmpty()) {
                        detected.mapNotNull { box -> cropBox(bitmap, box) }
                            .ifEmpty { splitHorizontalLineCrops(bitmap) }
                    } else {
                        splitHorizontalLineCrops(bitmap)
                    }
                }

                val lines = mutableListOf<String>()
                val lineConfs = mutableListOf<Float>()
                var usedLatinFallback = false
                try {
                    for (crop in crops) {
                        var (text, conf) = runSingleLineRecognition(ortEnv, session, crop, dict, isArabicModel)
                        // For mixed Arabic/Latin documents: if Arabic model produces empty/low-confidence
                        // on a line and Latin model is installed, try Latin recognition!
                        if (isArabicModel && latinInstalled && wantsLatin && (text.isBlank() || conf < 0.58f)) {
                            val latinSession = getOrCreateRecSession(ortEnv, ModelCatalog.onnxRecLatin, isArabic = false)
                            val latinDictLoaded = getOrLoadDict(ModelCatalog.onnxDictLatin, isArabic = false)
                            if (verifyOutputClassesMatchDict(ModelCatalog.onnxRecLatin, latinDictLoaded.size)) {
                                val (latText, latConf) = runSingleLineRecognition(
                                    ortEnv, latinSession, crop, latinDictLoaded, isArabic = false
                                )
                                if (latText.isNotBlank() && latConf > conf + 0.08f) {
                                    text = latText
                                    conf = latConf
                                    usedLatinFallback = true
                                }
                            }
                        }
                        if (text.isNotBlank()) {
                            lines += text
                            lineConfs += conf
                        }
                    }
                } finally {
                    crops.forEach { if (it !== bitmap) it.recycle() }
                }

                if (usedLatinFallback && availableHeapMb() < 64L) {
                    releaseUnusedRecSession(keepArabic = true)
                }

                val joined = lines.joinToString("\n").trim()
                val avgConf = if (lineConfs.isEmpty()) 0f else lineConfs.average().toFloat()
                val heapDeltaKb = ((currentUsedHeapBytes() - heapBeforeBytes).coerceAtLeast(0L)) / 1024L
                val detectedHint = ArabicUnicodeOrderValidator.detectRegionLanguage(
                    joined,
                    fallback = if (isArabicModel) "ar" else "en"
                )
                OcrRegionResult(
                    engineId = if (isArabicModel) "ppocrv5-ar-onnx" else "ppocrv5-latin-onnx",
                    text = joined,
                    confidence = if (joined.isBlank()) 0f else avgConf,
                    wordConfidences = lineConfs,
                    durationMs = SystemClock.elapsedRealtime() - startMs,
                    languageHint = detectedHint,
                    preprocessingUsed = if (singleLine) "upscale+pad+bgr-line" else "det+upscale+pad+bgr",
                    heapDeltaKb = heapDeltaKb
                )
            }.getOrElse { error ->
                OcrRegionResult(
                    engineId = "ppocrv5-onnx",
                    text = "",
                    confidence = 0f,
                    durationMs = SystemClock.elapsedRealtime() - startMs,
                    warning = "تعذّر تشغيل ONNX محليًا: ${error.localizedMessage ?: error.javaClass.simpleName}",
                    languageHint = if (isArabicModel) "ar" else "en",
                    preprocessingUsed = "error"
                )
            }
        }
    }

    private fun runSingleLineRecognition(
        ortEnv: OrtEnvironment,
        session: OrtSession,
        crop: Bitmap,
        dict: List<String>,
        isArabic: Boolean
    ): Pair<String, Float> {
        // Upscale tiny lines (table cells, footnotes) and pad margins so Arabic edge letters/dots
        // and CTC blank transitions are never clipped during resize.
        val upscaled = com.example.data.pdf.ImageEnhancer.upscaleCropIfSmall(crop, minHeightPx = 48, maxScale = 2.5f)
        val padded = com.example.data.pdf.ImageEnhancer.padWithBackground(upscaled, padX = 8, padY = 4)
        if (upscaled !== crop) upscaled.recycle()

        val targetH = 48
        val aspect = padded.width.toFloat() / padded.height.coerceAtLeast(1)
        val targetW = (targetH * aspect).toInt().coerceIn(32, 1280)
        val resized = if (padded.width == targetW && padded.height == targetH) padded else {
            Bitmap.createScaledBitmap(padded, targetW, targetH, true)
        }

        val pixels = IntArray(targetW * targetH)
        resized.getPixels(pixels, 0, targetW, 0, 0, targetW, targetH)
        if (resized !== padded) resized.recycle()
        if (padded !== crop) padded.recycle()

        // Official PaddleOCR PP-OCRv5 rec normalization: BGR channel order, (pixel/255 - 0.5) / 0.5.
        val planeSize = targetW * targetH
        val floatBuf = FloatBuffer.allocate(3 * planeSize)
        for (i in 0 until planeSize) {
            val p = pixels[i]
            val b = (p and 0xFF) / 255f
            val g = ((p shr 8) and 0xFF) / 255f
            val r = ((p shr 16) and 0xFF) / 255f
            floatBuf.put(i, (b - 0.5f) / 0.5f)
            floatBuf.put(planeSize + i, (g - 0.5f) / 0.5f)
            floatBuf.put(planeSize * 2 + i, (r - 0.5f) / 0.5f)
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
            reverseArabicPreservingLtrRuns(raw)
        } else {
            raw
        }
        val meanProb = if (charProbs.isEmpty()) 0f else charProbs.average().toFloat()
        return finalText to meanProb
    }

    internal fun reverseArabicPreservingLtrRuns(input: String): String =
        Companion.reverseArabicPreservingLtrRuns(input)

    private fun extractProbMap(rawValue: Any?, height: Int, width: Int): FloatArray? {
        @Suppress("UNCHECKED_CAST")
        val arr4d = rawValue as? Array<Array<Array<FloatArray>>> ?: return null
        val plane = arr4d.firstOrNull()?.firstOrNull() ?: return null
        val out = FloatArray(height * width)
        for (y in 0 until min(height, plane.size)) {
            val row = plane[y]
            val offset = y * width
            for (x in 0 until min(width, row.size)) {
                out[offset + x] = row[x]
            }
        }
        return out
    }

    internal fun dbPostProcess(
        probMap: FloatArray,
        width: Int,
        height: Int,
        thresh: Float,
        boxThresh: Float,
        maxCandidates: Int,
        unclipRatio: Float
    ): List<BoundingBox> = Companion.dbPostProcess(
        probMap, width, height, thresh, boxThresh, maxCandidates, unclipRatio
    )

    internal fun sortBoxesReadingOrder(boxes: List<BoundingBox>, isRtl: Boolean): List<BoundingBox> =
        Companion.sortBoxesReadingOrder(boxes, isRtl)

    companion object {
        /**
         * Matches PaddleOCR's official `pred_reverse` for Arabic models: reverses visual RTL order
         * into logical reading order while keeping embedded ASCII Latin/digit tokens in LTR order.
         */
        internal fun reverseArabicPreservingLtrRuns(input: String): String {
            val hasArabic = input.any { it in '\u0600'..'\u06FF' || it in '\u0750'..'\u077F' || it in '\uFB50'..'\uFEFF' }
            if (!hasArabic) return input
            val frenchAccents = "àâæçéèêëîïôœùûüÿÀÂÆÇÉÈÊËÎÏÔŒÙÛÜŸ"
            val parts = mutableListOf<String>()
            val currentLtr = StringBuilder()
            for (c in input) {
                val isLtrKeep = c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' ||
                    c in '\u0660'..'\u0669' || c in '\u06F0'..'\u06F9' ||
                    c in frenchAccents || c in ":*./%+-"
                if (!isLtrKeep) {
                    if (currentLtr.isNotEmpty()) {
                        parts += currentLtr.toString()
                        currentLtr.setLength(0)
                    }
                    parts += c.toString()
                } else {
                    currentLtr.append(c)
                }
            }
            if (currentLtr.isNotEmpty()) parts += currentLtr.toString()
            return parts.asReversed().joinToString("")
        }

        internal fun ctcGreedyDecodePure(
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
                reverseArabicPreservingLtrRuns(raw)
            } else {
                raw
            }
            val meanProb = if (charProbs.isEmpty()) 0f else charProbs.average().toFloat()
            return finalText to meanProb
        }

        /** Lightweight pure-Kotlin DBNet connected-component box extractor. */
        internal fun dbPostProcess(
            probMap: FloatArray,
            width: Int,
            height: Int,
            thresh: Float,
            boxThresh: Float,
            maxCandidates: Int,
            unclipRatio: Float
        ): List<BoundingBox> {
            val visited = BooleanArray(width * height)
            val queue = IntArray(min(width * height, 65536))
            val results = mutableListOf<BoundingBox>()

            for (y in 0 until height) {
                val rowOff = y * width
                for (x in 0 until width) {
                    val startIdx = rowOff + x
                    if (visited[startIdx] || probMap[startIdx] < thresh) continue

                    var head = 0
                    var tail = 0
                    visited[startIdx] = true
                    queue[tail++] = startIdx

                    var minX = x
                    var maxX = x
                    var minY = y
                    var maxY = y
                    var scoreSum = 0.0
                    var count = 0

                    while (head < tail) {
                        val idx = queue[head++]
                        val cy = idx / width
                        val cx = idx % width
                        scoreSum += probMap[idx].toDouble()
                        count++
                        if (cx < minX) minX = cx
                        if (cx > maxX) maxX = cx
                        if (cy < minY) minY = cy
                        if (cy > maxY) maxY = cy

                        val neighbors = intArrayOf(idx - 1, idx + 1, idx - width, idx + width)
                        for (ni in neighbors) {
                            if (ni < 0 || ni >= visited.size || visited[ni]) continue
                            val ny = ni / width
                            val nx = ni % width
                            if (kotlin.math.abs(nx - cx) + kotlin.math.abs(ny - cy) != 1) continue
                            if (probMap[ni] >= thresh && tail < queue.size) {
                                visited[ni] = true
                                queue[tail++] = ni
                            }
                        }
                    }

                    val bw = maxX - minX + 1
                    val bh = maxY - minY + 1
                    val meanScore = if (count > 0) (scoreSum / count).toFloat() else 0f
                    if (bw >= 6 && bh >= 4 && meanScore >= boxThresh) {
                        val area = bw.toFloat() * bh.toFloat()
                        val perim = 2f * (bw + bh).toFloat()
                        val pad = (area * (unclipRatio - 1f) / perim.coerceAtLeast(1f)).coerceIn(2f, 20f)
                        val l = ((minX - pad) / width).coerceIn(0f, 1f)
                        val t = ((minY - pad * 0.95f) / height).coerceIn(0f, 1f)
                        val r = ((maxX + 1 + pad) / width).coerceIn(l + 0.01f, 1f)
                        val b = ((maxY + 1 + pad * 0.95f) / height).coerceIn(t + 0.01f, 1f)
                        results += BoundingBox(l, t, r, b)
                        if (results.size >= maxCandidates) return results
                    }
                }
            }
            return results
        }

        internal fun sortBoxesReadingOrder(boxes: List<BoundingBox>, isRtl: Boolean): List<BoundingBox> {
            if (boxes.size <= 1) return boxes
            val sortedByY = boxes.sortedBy { it.top }
            val lines = mutableListOf<MutableList<BoundingBox>>()
            for (box in sortedByY) {
                val cy = (box.top + box.bottom) * 0.5f
                val h = (box.bottom - box.top).coerceAtLeast(0.01f)
                val match = lines.lastOrNull { line ->
                    val ref = line.first()
                    val refCy = (ref.top + ref.bottom) * 0.5f
                    kotlin.math.abs(cy - refCy) <= max(h, ref.bottom - ref.top) * 0.55f
                }
                if (match != null) match += box else lines += mutableListOf(box)
            }
            return lines.flatMap { line ->
                if (isRtl) line.sortedByDescending { it.right } else line.sortedBy { it.left }
            }
        }
    }

    private fun cropBox(bitmap: Bitmap, box: BoundingBox): Bitmap? {
        val w = bitmap.width
        val h = bitmap.height
        val x0 = (box.left * w).roundToInt().coerceIn(0, w - 1)
        val y0 = (box.top * h).roundToInt().coerceIn(0, h - 1)
        val x1 = (box.right * w).roundToInt().coerceIn(x0 + 1, w)
        val y1 = (box.bottom * h).roundToInt().coerceIn(y0 + 1, h)
        if (x1 - x0 < 4 || y1 - y0 < 4) return null
        return runCatching { Bitmap.createBitmap(bitmap, x0, y0, x1 - x0, y1 - y0) }.getOrNull()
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
        return bands.take(60).map { (y0, y1) ->
            val safeTop = (y0 - 3).coerceAtLeast(0)
            val safeBottom = (y1 + 4).coerceAtMost(h)
            Bitmap.createBitmap(bitmap, 0, safeTop, w, (safeBottom - safeTop).coerceAtLeast(1))
        }
    }

    private fun getOrCreateEnv(): OrtEnvironment =
        env ?: OrtEnvironment.getEnvironment().also {
            runCatching { it.setTelemetry(false) }
            env = it
        }

    private fun getOrCreateDetSession(ortEnv: OrtEnvironment): OrtSession {
        detSession?.let { return it }
        val modelFile: File = modelStorage.fileFor(ModelCatalog.onnxDet)
        val options = createSessionOptions()
        return options.use { opts ->
            ortEnv.createSession(modelFile.absolutePath, opts).also { detSession = it }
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
        val options = createSessionOptions()
        val session = options.use { opts ->
            ortEnv.createSession(modelFile.absolutePath, opts)
        }
        if (isArabic) arRecSession = session else latinRecSession = session
        return session
    }

    private fun createSessionOptions(): OrtSession.SessionOptions = OrtSession.SessionOptions().apply {
        setIntraOpNumThreads(Runtime.getRuntime().availableProcessors().coerceIn(2, 4))
        setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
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

    /** Checks that the ONNX output class dimension matches CTC blank(1) + dict lines + optional space(1). */
    private fun verifyOutputClassesMatchDict(recSpec: OnDeviceModelSpec, dictSizeWithSpace: Int): Boolean {
        val expectedOut = recSpec.outputShape.lastOrNull() ?: return true
        if (expectedOut <= 0) return true
        return expectedOut == dictSizeWithSpace + 1 || expectedOut == dictSizeWithSpace
    }

    private fun currentUsedHeapBytes(): Long {
        val rt = Runtime.getRuntime()
        return rt.totalMemory() - rt.freeMemory()
    }

    private fun availableHeapMb(): Long {
        val rt = Runtime.getRuntime()
        return (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / (1024L * 1024L)
    }

    /** Evicts the unused recognition session when RAM headroom drops to avoid holding 2 heavy models. */
    fun releaseUnusedRecSession(keepArabic: Boolean) = lock.withLock {
        if (keepArabic) {
            runCatching { latinRecSession?.close() }
            latinRecSession = null
        } else {
            runCatching { arRecSession?.close() }
            arRecSession = null
        }
    }

    /** Frees heavy ONNX sessions from RAM between document batches without losing installed files. */
    fun releaseIdleSessions() = lock.withLock {
        runCatching { detSession?.close() }
        runCatching { arRecSession?.close() }
        runCatching { latinRecSession?.close() }
        detSession = null
        arRecSession = null
        latinRecSession = null
        arDict = emptyList()
        latinDict = emptyList()
    }

    override fun close() {
        releaseIdleSessions()
        lock.withLock { env = null }
    }
}
