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
import java.io.FileOutputStream
import kotlin.math.roundToInt

/**
 * On-device, offline OCR and heuristic page-layout repository.
 *
 * Current production path:
 * 1. [PageLayoutAnalyzer] estimates text bands, columns and ruled-table boundaries using
 *    image geometry; it is not a trained document-layout detector.
 * 2. Tesseract4Android performs OCR for the requested installed languages.
 * 3. A local-contrast retry is attempted when confidence or image quality is low.
 * 4. [OcrVerificationEngine] records uncertainty; it does not claim independent cross-engine
 *    verification while the incomplete PP-OCRv5 ONNX pipeline remains disabled.
 * 5. [ArabicTextPostProcessor] applies conservative post-processing while retaining raw OCR.
 *
 * Local rewriting and model-based layout/table understanding are not implemented here.
 */
class OnDeviceDocumentAiRepository(
    context: Context,
    val modelStorage: ModelStorageManager = ModelStorageManager(context.applicationContext)
) : DocumentAiRepository {

    private val tesseractEngine = TesseractOcrEngine(modelStorage)
    private val onnxEngine = OnnxPaddleOcrEngine(modelStorage)

    override val isLiveAiConnected: Boolean
        get() = modelStorage.hasAnyTesseractModel()

    override val statusNotice: String
        get() = if (modelStorage.hasAnyTesseractModel()) {
            "محرك Tesseract المحلي جاهز دون إنترنت. دعم ONNX التجريبي غير مفعّل حتى يكتمل كشف النصوص واختبار المسار الكامل."
        } else {
            "لا توجد نماذج OCR محلية مكتملة مثبتة بعد. نزّل نماذج Tesseract المطلوبة من الإعدادات للعمل دون إنترنت."
        }

    fun hasReadyEngineFor(languages: List<String>): Boolean =
        onnxEngine.checkReadiness(languages) == OcrEngineReadiness.READY ||
            tesseractEngine.checkReadiness(languages) == OcrEngineReadiness.READY

    fun missingModelsExplanation(languages: List<String>): String =
        tesseractEngine.missingModelsMessage(languages)
            ?: onnxEngine.missingModelsMessage(languages)
            ?: "لا توجد نماذج OCR محلية متاحة."

    /**
     * Full multi-stage analysis of a single rendered page image on device.
     */
    fun analyzePageImage(
        imagePath: String,
        selectedLanguages: List<String>,
        imageQualityHint: ImageQualityMetrics? = null,
        sourceImagePath: String? = null,
        onRegionProgress: (current: Int, total: Int) -> Unit = { _, _ -> }
    ): List<DocumentBlock> {
        val file = File(imagePath)
        require(file.isFile && file.length() > 0L) {
            "ملف صورة الصفحة غير موجود أو فارغ: $imagePath"
        }
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: throw IllegalStateException("تعذّر فك صورة الصفحة؛ قد يكون الملف تالفًا أو بصيغة غير مدعومة.")

        try {
            val primaryIsRtl = selectedLanguages.isEmpty() ||
                selectedLanguages.any { it.lowercase().startsWith("ar") }
            val pageQuality = imageQualityHint ?: ImageEnhancer.assessQuality(bitmap)
            val regions = PageLayoutAnalyzer.analyze(bitmap, primaryIsRtl = primaryIsRtl)

            val (primaryEngine, secondaryEngine) = selectEngines(selectedLanguages)
            check(primaryEngine != null) {
                missingModelsExplanation(selectedLanguages)
            }

            val blocks = mutableListOf<DocumentBlock>()
            regions.forEachIndexed { idx, region ->
                onRegionProgress(idx + 1, regions.size)
                val block = when (region.type) {
                    BlockType.IMAGE -> {
                        val regionImagePath = saveRegionImage(bitmap, region, imagePath)
                        if (regionImagePath == null) {
                            unreadableRegionBlock(
                                region = region,
                                languages = selectedLanguages,
                                pageQuality = pageQuality,
                                engineId = "layout-analyzer",
                                reason = "تعذّر حفظ قصاصة الصورة الأصلية للمنطقة؛ يلزم مراجعة الصفحة."
                            )
                        } else {
                            DocumentBlock(
                                type = BlockType.IMAGE,
                                text = "",
                                originalText = "",
                                language = if (primaryIsRtl) "ar" else "en",
                                confidence = 1f,
                                readingOrder = region.readingOrder,
                                boundingBox = region.box,
                                style = BlockStyle(direction = region.direction),
                                imagePath = regionImagePath,
                                sourceNote = "on-device:region-image",
                                engineSource = "layout-analyzer",
                                verificationStatus = VerificationStatus.HIGH_CONFIDENCE,
                                imageQualityScore = pageQuality.qualityScore
                            )
                        }
                    }
                    BlockType.TABLE -> processTableRegion(
                        bitmap = bitmap,
                        region = region,
                        languages = selectedLanguages,
                        primary = primaryEngine,
                        secondary = secondaryEngine,
                        pageQuality = pageQuality
                    )
                    else -> processTextRegion(
                        bitmap = bitmap,
                        region = region,
                        languages = selectedLanguages,
                        primary = primaryEngine,
                        secondary = secondaryEngine,
                        pageQuality = pageQuality
                    )
                }
                if (block != null) blocks += block
            }
            check(blocks.isNotEmpty()) {
                "لم يتم استخراج أي منطقة نصية من الصفحة. لم تُعلَن الصفحة مكتملة حتى لا يُفقد محتواها بصمت؛ تحقق من جودة الصورة ونموذج OCR ثم أعد المحاولة."
            }
            // Evaluate the combined page text as well as individual blocks. Many tiny,
            // individually plausible fragments can still form a completely corrupted page.
            val combinedPageText = blocks
                .filter { it.type != BlockType.IMAGE }
                .joinToString(" ") { it.rawOcrText.ifBlank { it.text } }
            val combinedTextIntegrity = OcrTextIntegrity.inspect(combinedPageText)
            val textBlocks = blocks.filter { it.type != BlockType.IMAGE }
            val needsReviewRatio = textBlocks.count {
                it.verificationStatus == VerificationStatus.NEEDS_REVIEW ||
                    it.verificationStatus == VerificationStatus.UNREADABLE
            }.toFloat() / textBlocks.size.coerceAtLeast(1)
            val needsPageReviewFallback = textBlocks.isNotEmpty() && needsReviewRatio >= 0.65f
            val requiresSourceFallback = combinedTextIntegrity.needsReview ||
                needsPageReviewFallback || blocks.any { block ->
                val suspiciousTable = block.type == BlockType.TABLE &&
                    OcrTextIntegrity.inspect(
                        block.tableData?.rows?.flatten()?.joinToString(" ").orEmpty(),
                        isTableCell = false
                    ).needsReview
                block.verificationStatus == VerificationStatus.UNREADABLE ||
                    suspiciousTable ||
                    block.uncertaintyReasons.any { reason ->
                        reason.contains("تجزئة غير طبيعية") ||
                            reason.contains("نسبة مرتفعة من الرموز غير النصية")
                    }
            }
            if (requiresSourceFallback) {
                val reasons = (blocks.flatMap { it.uncertaintyReasons } +
                    combinedTextIntegrity.reasons).distinct().take(6)
                return listOf(
                    DocumentBlock(
                        type = BlockType.IMAGE,
                        text = "",
                        originalText = "",
                        language = if (primaryIsRtl) "ar" else "en",
                        confidence = 0f,
                        readingOrder = 0,
                        boundingBox = BoundingBox(0f, 0f, 1f, 1f),
                        style = BlockStyle(direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR),
                        imagePath = sourceImagePath?.takeIf { File(it).isFile } ?: imagePath,
                        sourceNote = "on-device:page-fallback",
                        engineSource = "source-image-preservation",
                        verificationStatus = VerificationStatus.NEEDS_REVIEW,
                        uncertaintyReasons = reasons.ifEmpty {
                            listOf("تعذّر التحقق من جودة النص؛ حُفظت صورة الصفحة الأصلية لتجنب تصدير نص مشوّه.")
                        },
                        imageQualityScore = pageQuality.qualityScore,
                        isVerified = false
                    )
                )
            }
            return blocks.mapIndexed { order, b -> b.copy(readingOrder = order) }
        } finally {
            bitmap.recycle()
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
        val crop = cropNormalized(bitmap, region.box) ?: return unreadableRegionBlock(
            region = region,
            languages = languages,
            pageQuality = pageQuality,
            engineId = primary.engineId,
            reason = "تعذّر قصّ منطقة الصفحة بأبعاد صالحة للتعرّف؛ حُفظ موضعها للمراجعة بدل إسقاطها."
        )
        var retryCrop: Bitmap? = null
        try {
            val singleLine = region.type == BlockType.HEADER ||
                region.type == BlockType.FOOTER ||
                region.type == BlockType.HEADING_2
            val initialResult = primary.recognizeRegion(crop, languages, singleLine)
                ?: return unreadableRegionBlock(
                    region = region,
                    languages = languages,
                    pageQuality = pageQuality,
                    engineId = primary.engineId,
                    reason = "لم يُرجع محرك OCR نتيجة لهذه المنطقة؛ حُفظ موضعها كمنطقة غير مقروءة للمراجعة بدل إسقاطها."
                )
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

            // A blank OCR decision is still a retained, reviewable region; never drop it.
            if (decision.chosenText.isBlank() || decision.status == VerificationStatus.UNREADABLE) {
                return unreadableRegionBlock(
                    region = region,
                    languages = languages,
                    pageQuality = pageQuality,
                    engineId = decision.engineSource,
                    reason = (decision.uncertaintyReasons + "لم ينتج OCR نصًا قابلًا للاستخدام لهذه المنطقة؛ يلزم التحقق اليدوي.").distinct().joinToString(" ")
                )
            }

            val fontSize = when (region.type) {
                BlockType.HEADING_1 -> 20f
                BlockType.HEADING_2 -> 16f
                BlockType.HEADER, BlockType.FOOTER, BlockType.FOOTNOTE -> 10f
                else -> 13f
            }

            return DocumentBlock(
                type = region.type,
                text = decision.chosenText,
                originalText = decision.rawOcrText,
                rawOcrText = decision.rawOcrText,
                language = finalPost.detectedLanguage,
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
                verificationStatus = decision.status,
                uncertaintyReasons = decision.uncertaintyReasons,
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

    private fun unreadableRegionBlock(
        region: LayoutRegion,
        languages: List<String>,
        pageQuality: ImageQualityMetrics,
        engineId: String,
        reason: String
    ): DocumentBlock {
        val language = when {
            languages.any { it.lowercase().startsWith("ar") } -> "ar"
            languages.any { it.lowercase().startsWith("fr") } -> "fr"
            languages.any { it.lowercase().startsWith("en") } -> "en"
            else -> "ar"
        }
        return DocumentBlock(
            type = region.type,
            text = "",
            originalText = "",
            rawOcrText = "",
            language = language,
            confidence = 0f,
            readingOrder = region.readingOrder,
            boundingBox = region.box,
            style = BlockStyle(direction = region.direction),
            sourceNote = "on-device:unreadable-region",
            engineSource = engineId,
            verificationStatus = VerificationStatus.UNREADABLE,
            uncertaintyReasons = listOf(reason),
            imageQualityScore = pageQuality.qualityScore,
            isVerified = false
        )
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
        if (!hasUsableTableGrid(grid)) return processTextRegion(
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
                    anyNeedsReview = true
                    reasons += "تعذّر قصّ إحدى خلايا الجدول بأبعاد صالحة؛ تُرك موضعها فارغًا مع طلب المراجعة بدل تجاهله."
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
                        anyNeedsReview = true
                        reasons += "تعذّر استخراج نص من إحدى خلايا الجدول؛ تُركت الخلية ظاهرة للمراجعة بدل اعتبارها مقروءة."
                    }
                } finally {
                    if (cellCrop !== bitmap) cellCrop.recycle()
                }
            }
            rowsData += rowCells
        }

        val avgConf = if (cellConfs.isEmpty()) 0f else cellConfs.average().toFloat()
        val hasAnyCellText = rowsData.flatten().any { it.isNotBlank() }
        if (!hasAnyCellText || (cellConfs.isNotEmpty() && avgConf < 0.35f)) {
            // A failed cell-by-cell pass must not be exported as an empty or fabricated table.
            // Retry the complete region as ordinary text before falling back to the source page.
            return processTextRegion(bitmap, region, languages, primary, secondary, pageQuality)
        }
        val flatText = rowsData.joinToString("\n") { it.joinToString(" | ") }
        return DocumentBlock(
            type = BlockType.TABLE,
            text = flatText,
            originalText = flatText,
            rawOcrText = flatText,
            language = if (isRtl) "ar" else "en",
            confidence = avgConf,
            readingOrder = region.readingOrder,
            boundingBox = region.box,
            style = BlockStyle(direction = region.direction),
            tableData = TableData(rows = rowsData, hasHeaderRow = rowsData.size > 1, isRtl = isRtl),
            sourceNote = "on-device:table-grid",
            engineSource = if (secondary != null) "${primary.engineId}+${secondary.engineId}" else primary.engineId,
            verificationStatus = when {
                cellConfs.isEmpty() -> VerificationStatus.UNREADABLE
                anyNeedsReview || avgConf < OcrVerificationEngine.HIGH_CONFIDENCE_THRESHOLD ->
                    VerificationStatus.NEEDS_REVIEW
                else -> VerificationStatus.HIGH_CONFIDENCE
            },
            uncertaintyReasons = reasons.distinct().take(4),
            imageQualityScore = pageQuality.qualityScore,
            isVerified = false
        )
    }

    private fun saveRegionImage(bitmap: Bitmap, region: LayoutRegion, sourcePath: String): String? {
        val crop = cropNormalized(bitmap, region.box) ?: return null
        return try {
            val source = File(sourcePath)
            val safeRegionId = region.id.replace(Regex("[^A-Za-z0-9_-]"), "_")
            val output = File(
                source.parentFile ?: source.absoluteFile.parentFile,
                "${source.nameWithoutExtension}_${safeRegionId}.png"
            )
            FileOutputStream(output).use { stream ->
                if (!crop.compress(Bitmap.CompressFormat.PNG, 100, stream)) return null
            }
            output.absolutePath
        } catch (_: Exception) {
            null
        } finally {
            crop.recycle()
        }
    }

    private fun hasUsableTableGrid(grid: DetectedTableGrid): Boolean {
        fun validBoundaries(values: List<Float>): Boolean =
            values.size >= 2 && values.all { it.isFinite() && it in 0f..1f } &&
                values.zipWithNext().all { (a, b) -> b > a }
        return grid.rowCount > 0 && grid.colCount > 0 &&
            validBoundaries(grid.rowBoundaries) && validBoundaries(grid.colBoundaries)
    }

    private fun selectEngines(languages: List<String>): Pair<OnDeviceOcrEngine?, OnDeviceOcrEngine?> {
        val onnxReady = onnxEngine.checkReadiness(languages) == OcrEngineReadiness.READY
        val tessReady = tesseractEngine.checkReadiness(languages) == OcrEngineReadiness.READY
        return when {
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

    fun close() {
        tesseractEngine.close()
        onnxEngine.close()
    }
}
