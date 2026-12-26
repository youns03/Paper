package com.example.data.ocr

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import com.example.data.ai.DocumentAiRepository
import com.example.data.pdf.ImageEnhancer
import com.example.data.pdf.ImageQualityMetrics
import com.example.data.quality.QualityEngine
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockStyle
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.PageType
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult
import com.example.domain.model.TableData
import com.example.domain.model.TextDirection
import com.example.domain.model.VerificationStatus
import java.io.File
import kotlin.math.roundToInt

/**
 * 100% on-device, offline multi-stage OCR & layout analysis repository.
 *
 * Pipeline per scanned/mixed/table page:
 * 1. Structural layout analysis ([PageLayoutAnalyzer]) -> headers, columns (RTL-ordered),
 *    ruled tables with cell boundaries, headings, paragraphs, figures, footers.
 * 2. Focused region OCR via primary engine (PP-OCRv5 ONNX if installed, else Tesseract4Android).
 * 3. Automatic retry with adaptive local-contrast variant when confidence or image quality is low.
 * 4. Independent secondary engine cross-check when both ONNX and Tesseract are available.
 * 5. Calibrated uncertainty decision ([OcrVerificationEngine]) — never invents text or blindly
 *    trusts engine agreement on degraded scans.
 * 6. Safe Arabic post-processing ([ArabicTextPostProcessor]) preserving raw OCR text verbatim.
 */
class OnDeviceDocumentAiRepository(
    context: Context,
    val modelStorage: ModelStorageManager = ModelStorageManager(context.applicationContext),
    private val enableExperimentalOnnx: Boolean = true
) : DocumentAiRepository {

    private val tesseractEngine = TesseractOcrEngine(modelStorage)
    private val onnxEngineDelegate = lazy { OnnxPaddleOcrEngine(modelStorage) }
    private val onnxEngine: OnnxPaddleOcrEngine get() = onnxEngineDelegate.value

    override val isLiveAiConnected: Boolean
        get() = (enableExperimentalOnnx && modelStorage.hasOnnxAnyRecognition()) ||
            modelStorage.hasAnyTesseractModel()

    override val statusNotice: String
        get() = when {
            enableExperimentalOnnx && modelStorage.hasOnnxAnyRecognition() && modelStorage.hasAnyTesseractModel() ->
                "الوضع المزدوج جاهز دون إنترنت: PP-OCRv5 (رئيسي) + Tesseract (تحقق مزدوج)."
            enableExperimentalOnnx && modelStorage.hasOnnxAnyRecognition() ->
                "محرك PP-OCRv5 ONNX جاهز للعمل محليًا دون إنترنت."
            modelStorage.hasAnyTesseractModel() ->
                "محرك Tesseract المحلي جاهز دون إنترنت (يُنصح بتنزيل حزمة PP-OCRv5 لرفع الدقة العربية)."
            else ->
                "لم تُثبّت نماذج OCR بعد. نزّل حزمة العربية أو الفرنسية/الإنجليزية من مدير النماذج."
        }

    fun hasReadyEngineFor(languages: List<String>): Boolean =
        tesseractEngine.checkReadiness(languages) == OcrEngineReadiness.READY ||
            (enableExperimentalOnnx && onnxEngine.checkReadiness(languages) == OcrEngineReadiness.READY)

    fun missingModelsExplanation(languages: List<String>): String =
        tesseractEngine.missingModelsMessage(languages)
            ?: (if (enableExperimentalOnnx) onnxEngine.missingModelsMessage(languages) else null)
            ?: "يلزم تثبيت نماذج Tesseract المحلية (ara / fra / eng) من الإعدادات."

    /**
     * Full multi-stage analysis of a single rendered page image on device.
     *
     * Cropped figures are saved under [figuresOutputDir] so full-page renders are never stored
     * as [BlockType.IMAGE] content blocks.
     */
    fun analyzePageImage(
        imagePath: String,
        selectedLanguages: List<String>,
        pageIndex: Int = -1,
        figuresOutputDir: File? = null,
        imageQualityHint: ImageQualityMetrics? = null,
        onRegionProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): List<DocumentBlock> {
        val file = File(imagePath)
        if (!file.isFile || file.length() <= 0L) return emptyList()
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return emptyList()

        try {
            val primaryIsRtl = selectedLanguages.isEmpty() ||
                selectedLanguages.any { it.lowercase().startsWith("ar") }
            val pageQuality = imageQualityHint ?: ImageEnhancer.assessQuality(bitmap)
            val regions = PageLayoutAnalyzer.analyze(bitmap, primaryIsRtl = primaryIsRtl)

            val (primaryEngine, secondaryEngine) = selectEngines(selectedLanguages)
            if (primaryEngine == null) return emptyList()

            val blocks = mutableListOf<DocumentBlock>()
            regions.forEachIndexed { idx, region ->
                onRegionProgress(idx + 1, regions.size)
                val block = when (region.type) {
                    BlockType.IMAGE -> {
                        val croppedPath = saveCroppedFigure(
                            source = bitmap,
                            box = region.box,
                            outputDir = figuresOutputDir,
                            pageIndex = pageIndex,
                            regionIndex = idx
                        )
                        // Never substitute the full page image path as a figure block.
                        if (croppedPath == null) null else DocumentBlock(
                            type = BlockType.IMAGE,
                            text = "",
                            originalText = "",
                            language = if (primaryIsRtl) "ar" else "en",
                            confidence = 0.85f,
                            readingOrder = region.readingOrder,
                            boundingBox = region.box,
                            style = BlockStyle(direction = region.direction),
                            imagePath = croppedPath,
                            sourceNote = "on-device-layout-crop",
                            engineSource = "layout-analyzer",
                            verificationStatus = VerificationStatus.HIGH_CONFIDENCE,
                            imageQualityScore = pageQuality.qualityScore,
                            isCroppedFigure = true,
                            isFullPageFallback = false,
                            sourcePageIndex = pageIndex
                        )
                    }
                    BlockType.TABLE -> processTableRegion(
                        bitmap = bitmap,
                        region = region,
                        languages = selectedLanguages,
                        primary = primaryEngine,
                        secondary = secondaryEngine,
                        pageQuality = pageQuality
                    )?.copy(sourcePageIndex = pageIndex)
                    else -> processTextRegion(
                        bitmap = bitmap,
                        region = region,
                        languages = selectedLanguages,
                        primary = primaryEngine,
                        secondary = secondaryEngine,
                        pageQuality = pageQuality
                    )?.copy(sourcePageIndex = pageIndex)
                }
                if (block != null) blocks += block
            }
            val ordered = blocks.mapIndexed { order, b -> b.copy(readingOrder = order) }
            val orderWarnings = ArabicUnicodeOrderValidator.validateReadingOrder(ordered)
            val result = if (orderWarnings.isNotEmpty() && ordered.isNotEmpty()) {
                ordered.mapIndexed { idx, b ->
                    if (idx == 0) b.copy(
                        uncertaintyReasons = (b.uncertaintyReasons + orderWarnings).distinct().take(6)
                    ) else b
                }
            } else ordered
            val rt = Runtime.getRuntime()
            val freeMb = (rt.maxMemory() - (rt.totalMemory() - rt.freeMemory())) / (1024L * 1024L)
            if (freeMb < 64L) {
                releaseIdleSessions()
            }
            return result
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Retries OCR on a single bounding box inside a page without reprocessing the whole document.
     */
    fun reprocessRegion(
        imagePath: String,
        regionBox: BoundingBox,
        blockType: BlockType,
        selectedLanguages: List<String>,
        pageIndex: Int
    ): DocumentBlock? {
        val file = File(imagePath)
        if (!file.isFile || file.length() <= 0L) return null
        val bitmap = BitmapFactory.decodeFile(file.absolutePath) ?: return null
        try {
            val (primaryEngine, secondaryEngine) = selectEngines(selectedLanguages)
            if (primaryEngine == null) return null
            val pageQuality = ImageEnhancer.assessQuality(bitmap)
            val region = LayoutRegion(
                id = "retry_p${pageIndex}_${System.currentTimeMillis()}",
                type = blockType,
                box = regionBox,
                readingOrder = 0,
                columnIndex = 0,
                direction = if (selectedLanguages.any { it.startsWith("ar") }) TextDirection.RTL else TextDirection.LTR
            )
            return processTextRegion(
                bitmap = bitmap,
                region = region,
                languages = selectedLanguages,
                primary = primaryEngine,
                secondary = secondaryEngine,
                pageQuality = pageQuality
            )?.copy(sourcePageIndex = pageIndex)
        } finally {
            bitmap.recycle()
        }
    }

    private fun saveCroppedFigure(
        source: Bitmap,
        box: BoundingBox,
        outputDir: File?,
        pageIndex: Int,
        regionIndex: Int
    ): String? {
        if (outputDir == null) return null
        // Skip degenerate boxes that cover almost the entire page (likely a missed text page).
        val areaFrac = (box.right - box.left).coerceAtLeast(0f) * (box.bottom - box.top).coerceAtLeast(0f)
        if (areaFrac <= 0.005f || areaFrac >= 0.88f) return null
        val crop = cropNormalized(source, box, insetPx = 2) ?: return null
        return try {
            outputDir.mkdirs()
            val outFile = File(outputDir, "fig_p${pageIndex}_r${regionIndex}.jpg")
            java.io.FileOutputStream(outFile).use { stream ->
                crop.compress(Bitmap.CompressFormat.JPEG, 90, stream)
            }
            outFile.takeIf { it.isFile && it.length() > 0L }?.absolutePath
        } catch (_: Exception) {
            null
        } finally {
            if (crop !== source) crop.recycle()
        }
    }

    private fun processTextRegion(
        bitmap: Bitmap,
        region: LayoutRegion,
        languages: List<String>,
        primary: OnDeviceOcrEngine,
        secondary: OnDeviceOcrEngine?,
        pageQuality: ImageQualityMetrics
    ): DocumentBlock? {
        val crop = cropNormalized(bitmap, region.box) ?: return null
        var retryCrop: Bitmap? = null
        try {
            val singleLine = region.type == BlockType.HEADER ||
                region.type == BlockType.FOOTER ||
                region.type == BlockType.HEADING_2
            val initialResult = primary.recognizeRegion(crop, languages, singleLine)
                ?: return null
            val initialPost = ArabicTextPostProcessor.process(initialResult.text, isTableCell = false)
            val (shouldRetry, shouldCrossCheck) = OcrVerificationEngine.needsVerification(
                primary = initialResult,
                imageQuality = pageQuality,
                postProcess = initialPost,
                hasSecondaryEngine = secondary != null
            )

            // Retry once with gentle adaptive local-contrast enhancement preserving Arabic dots.
            val bestPrimary = if (shouldRetry) {
                retryCrop = ImageEnhancer.createRetryVariant(crop, preserveDiacritics = true)
                val retried = primary.recognizeRegion(retryCrop, languages, singleLine)
                if (retried != null && retried.text.isNotBlank() &&
                    (initialResult.text.isBlank() || retried.confidence > initialResult.confidence + 0.04f)
                ) {
                    retried.copy(engineId = "${retried.engineId}(retry)")
                } else {
                    initialResult
                }
            } else {
                initialResult
            }

            // Secondary independent engine cross-check on uncertain, risky, or numeric regions.
            val secondaryResult = if (shouldCrossCheck && secondary != null) {
                val inputForSecond = retryCrop ?: crop
                secondary.recognizeRegion(inputForSecond, languages, singleLine)
            } else {
                null
            }

            val decision = OcrVerificationEngine.verify(
                primary = bestPrimary,
                secondary = secondaryResult,
                imageQuality = pageQuality,
                isTableCell = false
            )
            val finalPost = ArabicTextPostProcessor.process(decision.chosenText, isTableCell = false)

            // Keep unreadable regions so the user is explicitly alerted instead of silently dropping them!
            if (decision.chosenText.isBlank() && decision.status != VerificationStatus.UNREADABLE) {
                return null
            }

            val fontSize = when (region.type) {
                BlockType.HEADING_1 -> 20f
                BlockType.HEADING_2 -> 16f
                BlockType.HEADER, BlockType.FOOTER, BlockType.FOOTNOTE -> 10f
                else -> 13f
            }

            val regionLang = ArabicUnicodeOrderValidator.detectRegionLanguage(
                decision.chosenText,
                fallback = finalPost.detectedLanguage
            )
            val unicodeReport = ArabicUnicodeOrderValidator.validateText(
                text = decision.chosenText,
                declaredDirection = finalPost.direction
            )
            val mergedReasons = (decision.uncertaintyReasons + unicodeReport.warnings).distinct().take(6)
            val finalStatus = if (!unicodeReport.isValid && decision.status == VerificationStatus.HIGH_CONFIDENCE) {
                VerificationStatus.NEEDS_REVIEW
            } else {
                decision.status
            }

            return DocumentBlock(
                type = region.type,
                text = decision.chosenText,
                originalText = decision.rawOcrText,
                rawOcrText = decision.rawOcrText,
                language = regionLang,
                confidence = decision.calibratedConfidence,
                readingOrder = region.readingOrder,
                boundingBox = region.box,
                style = BlockStyle(
                    fontSizeSp = fontSize,
                    isBold = region.type == BlockType.HEADING_1 || region.type == BlockType.HEADING_2,
                    alignment = BlockAlignment.START,
                    direction = finalPost.direction
                ),
                sourceNote = "on-device:${decision.engineSource}",
                engineSource = decision.engineSource,
                verificationStatus = finalStatus,
                uncertaintyReasons = mergedReasons,
                alternativeText = decision.alternativeText,
                suggestedCorrection = finalPost.suggestedCorrection,
                imageQualityScore = pageQuality.qualityScore,
                isVerified = false
            )
        } finally {
            retryCrop?.recycle()
            if (crop !== bitmap) crop.recycle()
        }
    }

    private fun processTableRegion(
        bitmap: Bitmap,
        region: LayoutRegion,
        languages: List<String>,
        primary: OnDeviceOcrEngine,
        secondary: OnDeviceOcrEngine?,
        pageQuality: ImageQualityMetrics
    ): DocumentBlock? {
        val grid = region.tableGrid ?: return processTextRegion(
            bitmap, region, languages, primary, secondary, pageQuality
        )
        val rowsData = mutableListOf<List<String>>()
        val cellConfs = mutableListOf<Float>()
        val reasons = mutableListOf<String>()
        var anyNeedsReview = false

        val isRtl = region.direction == TextDirection.RTL
        val colIndices = if (isRtl) (grid.colCount - 1 downTo 0).toList() else (0 until grid.colCount).toList()

        for (r in 0 until grid.rowCount) {
            val rowCells = mutableListOf<String>()
            val y0 = grid.rowBoundaries[r]
            val y1 = grid.rowBoundaries[r + 1]
            for (c in colIndices) {
                val x0 = grid.colBoundaries[c]
                val x1 = grid.colBoundaries[c + 1]
                val cellBox = BoundingBox(x0, y0, x1, y1)
                val cellCrop = cropNormalized(bitmap, cellBox, insetPx = 3)
                if (cellCrop == null) {
                    rowCells += ""
                    continue
                }
                try {
                    val primaryRes = primary.recognizeRegion(cellCrop, languages, singleLine = true)
                    val secRes = if (secondary != null && primaryRes != null &&
                        (primaryRes.confidence < 0.88f ||
                            ArabicTextPostProcessor.extractNumbersAndDates(primaryRes.text).isNotEmpty())
                    ) {
                        secondary.recognizeRegion(cellCrop, languages, singleLine = true)
                    } else null

                    if (primaryRes != null) {
                        val decision = OcrVerificationEngine.verify(
                            primary = primaryRes,
                            secondary = secRes,
                            imageQuality = pageQuality,
                            isTableCell = true
                        )
                        rowCells += decision.chosenText
                        cellConfs += decision.calibratedConfidence
                        if (decision.status != VerificationStatus.HIGH_CONFIDENCE) {
                            anyNeedsReview = true
                            reasons += decision.uncertaintyReasons.take(2)
                        }
                    } else {
                        rowCells += ""
                    }
                } finally {
                    if (cellCrop !== bitmap) cellCrop.recycle()
                }
            }
            rowsData += rowCells
        }

        val avgConf = if (cellConfs.isEmpty()) 0f else cellConfs.average().toFloat()
        val flatText = rowsData.joinToString("\n") { it.joinToString(" | ") }
        val tableLang = ArabicUnicodeOrderValidator.detectRegionLanguage(
            flatText,
            fallback = if (isRtl) "ar" else "en"
        )
        return DocumentBlock(
            type = BlockType.TABLE,
            text = flatText,
            originalText = flatText,
            rawOcrText = flatText,
            language = tableLang,
            confidence = avgConf,
            readingOrder = region.readingOrder,
            boundingBox = region.box,
            style = BlockStyle(direction = region.direction),
            tableData = TableData(rows = rowsData, hasHeaderRow = rowsData.size > 1, isRtl = isRtl),
            sourceNote = "on-device:table-grid",
            engineSource = if (secondary != null) "${primary.engineId}+${secondary.engineId}" else primary.engineId,
            verificationStatus = if (anyNeedsReview || avgConf < OcrVerificationEngine.HIGH_CONFIDENCE_THRESHOLD) {
                VerificationStatus.NEEDS_REVIEW
            } else {
                VerificationStatus.HIGH_CONFIDENCE
            },
            uncertaintyReasons = reasons.distinct().take(4),
            imageQualityScore = pageQuality.qualityScore,
            isVerified = false,
            tableEvidence = region.tableEvidence
        )
    }

    private fun selectEngines(languages: List<String>): Pair<OnDeviceOcrEngine?, OnDeviceOcrEngine?> {
        val tessReady = tesseractEngine.checkReadiness(languages) == OcrEngineReadiness.READY
        val onnxReady = enableExperimentalOnnx &&
            onnxEngine.checkReadiness(languages) == OcrEngineReadiness.READY
        return when {
            // PP-OCRv5 ONNX is the primary recognition engine when installed; Tesseract cross-checks
            // low-confidence, numeric, and disputed regions without replacing PP-OCRv5.
            onnxReady && tessReady -> onnxEngine to tesseractEngine
            onnxReady -> onnxEngine to null
            tessReady -> tesseractEngine to null
            else -> null to null
        }
    }

    private fun cropNormalized(bitmap: Bitmap, box: BoundingBox, insetPx: Int = 0): Bitmap? {
        val w = bitmap.width
        val h = bitmap.height
        val x0 = ((box.left * w).roundToInt() + insetPx).coerceIn(0, w - 1)
        val y0 = ((box.top * h).roundToInt() + insetPx).coerceIn(0, h - 1)
        val x1 = ((box.right * w).roundToInt() - insetPx).coerceIn(x0 + 1, w)
        val y1 = ((box.bottom * h).roundToInt() - insetPx).coerceIn(y0 + 1, h)
        val cw = x1 - x0
        val ch = y1 - y0
        if (cw < 4 || ch < 4) return null
        return runCatching { Bitmap.createBitmap(bitmap, x0, y0, cw, ch) }.getOrNull()
    }

    override suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock> = emptyList()

    override suspend fun rewriteText(request: RewriteRequest): RewriteResult = RewriteResult(
        originalText = request.originalText,
        suggestedText = "",
        mode = request.mode,
        isPlaceholder = true,
        notice = "إعادة الصياغة الذكية غير متاحة في الوضع المحلي دون اتصال؛ تتوفر فقط أدوات التدقيق الآمن للغة العربية دون المساس بالأرقام أو الأسماء.",
        safetyCheck = QualityEngine.checkSensitivePreservation(
            request.originalText,
            request.originalText,
            request.protectedTerms
        )
    )

    fun releaseIdleSessions() {
        if (onnxEngineDelegate.isInitialized()) {
            onnxEngine.releaseIdleSessions()
        }
    }

    fun close() {
        tesseractEngine.close()
        if (onnxEngineDelegate.isInitialized()) {
            onnxEngine.close()
        }
    }
}
