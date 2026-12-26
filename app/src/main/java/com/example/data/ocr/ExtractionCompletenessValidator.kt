package com.example.data.ocr

import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.ExtractionCompletenessReport
import com.example.domain.model.ExtractionSource
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.VerificationStatus

/**
 * Prevents silent content loss and full-page image substitution during extraction and export.
 *
 * Pure Kotlin so it can be unit-tested thoroughly on the JVM.
 */
object ExtractionCompletenessValidator {

    /**
     * Computes exact completeness statistics across all pages in [document] and determines
     * whether [ReconstructionMode.FULL_TEXT_REFLOW] export is safe to execute.
     */
    fun analyze(document: ProjectDocument): ExtractionCompletenessReport {
        val pages = document.pages.sortedBy { it.pageIndex }
        var digitalPages = 0
        var ocrPages = 0
        var hybridPages = 0
        var confirmedBlankPages = 0
        val missingTextPages = mutableListOf<Int>()
        val fullPageFallbackPages = mutableListOf<Int>()
        val unresolvedOverlapPages = mutableListOf<Int>()

        var totalChars = 0
        var totalWords = 0
        var reviewNeeded = 0
        var unreadable = 0
        var tableCount = 0
        var tableCellCount = 0
        var croppedFigureCount = 0

        for (page in pages) {
            when (page.extractionSource) {
                ExtractionSource.DIGITAL_NATIVE -> digitalPages++
                ExtractionSource.OCR_LOCAL -> ocrPages++
                ExtractionSource.HYBRID_MERGED -> hybridPages++
                ExtractionSource.BLANK_CONFIRMED -> confirmedBlankPages++
                else -> Unit
            }

            if (page.hasUnresolvedHybridOverlap) {
                unresolvedOverlapPages += page.pageIndex + 1
            }

            val isFallback = isFullPageFallbackPage(page)
            if (isFallback) {
                fullPageFallbackPages += page.pageIndex + 1
            }

            var pageHasText = false
            for (block in page.blocks) {
                if (block.verificationStatus == VerificationStatus.NEEDS_REVIEW) reviewNeeded++
                if (block.verificationStatus == VerificationStatus.UNREADABLE) unreadable++

                when (block.type) {
                    BlockType.IMAGE -> {
                        if (block.isCroppedFigure && !block.isFullPageFallback &&
                            !isPathMatchingFullPage(block, page)
                        ) {
                            croppedFigureCount++
                        }
                    }
                    BlockType.TABLE -> {
                        val rows = block.tableData?.rows.orEmpty()
                        if (rows.isNotEmpty()) {
                            tableCount++
                            for (row in rows) {
                                for (cell in row) {
                                    if (cell.isNotBlank()) {
                                        pageHasText = true
                                        totalChars += cell.count { !it.isWhitespace() }
                                        totalWords += countWords(cell)
                                    }
                                    tableCellCount++
                                }
                            }
                        } else if (block.text.isNotBlank()) {
                            tableCount++
                            pageHasText = true
                            totalChars += block.text.count { !it.isWhitespace() }
                            totalWords += countWords(block.text)
                        }
                    }
                    else -> {
                        if (!block.isFullPageFallback && block.text.isNotBlank()) {
                            pageHasText = true
                            totalChars += block.text.count { !it.isWhitespace() }
                            totalWords += countWords(block.text)
                        }
                    }
                }
            }

            val isConfirmedBlank = page.extractionSource == ExtractionSource.BLANK_CONFIRMED
            if (!isConfirmedBlank && (!page.ocrCompleted || !pageHasText || isFallback)) {
                missingTextPages += page.pageIndex + 1
            }
        }

        val blockingReasons = mutableListOf<String>()
        if (pages.isEmpty()) {
            blockingReasons += "لا توجد صفحات محللة في هذا المستند."
        }
        if (fullPageFallbackPages.isNotEmpty()) {
            val sample = fullPageFallbackPages.take(8).joinToString("، ")
            blockingReasons += "الصفحات التالية تحتوي على صورة صفحة كاملة بدلاً من نص مستخرج: $sample."
        }
        val missingNotFallback = missingTextPages.filterNot { it in fullPageFallbackPages }
        if (missingNotFallback.isNotEmpty()) {
            val sample = missingNotFallback.take(8).joinToString("، ")
            blockingReasons += "لم يُستخرج نص قابل للاستخدام من الصفحات التالية (وغير مؤكدة كصفحات فارغة): $sample."
        }
        if (totalChars == 0 && pages.any { it.extractionSource != ExtractionSource.BLANK_CONFIRMED }) {
            blockingReasons += "إجمالي النص المستخرج صفر حرف — لا يمكن إنشاء مستند إعادة تدفّق نصي."
        }

        return ExtractionCompletenessReport(
            totalSourcePages = pages.size,
            digitalPages = digitalPages,
            ocrPages = ocrPages,
            hybridPages = hybridPages,
            confirmedBlankPages = confirmedBlankPages,
            missingTextPages = missingTextPages.distinct(),
            fullPageFallbackPages = fullPageFallbackPages.distinct(),
            unresolvedOverlapPages = unresolvedOverlapPages.distinct(),
            totalCharacters = totalChars,
            totalWords = totalWords,
            reviewNeededBlocks = reviewNeeded,
            unreadableBlocks = unreadable,
            tableCount = tableCount,
            tableCellCount = tableCellCount,
            croppedFigureCount = croppedFigureCount,
            isReadyForFullReflow = blockingReasons.isEmpty(),
            blockingReasons = blockingReasons
        )
    }

    /**
     * Checks whether [page] relies on a full-page image fallback rather than real extracted text
     * or legitimately cropped embedded figures.
     */
    fun isFullPageFallbackPage(page: DocumentPage): Boolean {
        if (page.isFullPageImageOnly) return true
        if (page.blocks.any { it.isFullPageFallback }) return true
        val hasTextOrTable = page.blocks.any { block ->
            when (block.type) {
                BlockType.IMAGE -> false
                BlockType.TABLE -> block.tableData?.rows?.any { r -> r.any { it.isNotBlank() } } == true ||
                    block.text.isNotBlank()
                else -> block.text.isNotBlank()
            }
        }
        val hasFullPageImageBlock = page.blocks.any { block ->
            block.type == BlockType.IMAGE && (!block.isCroppedFigure || isPathMatchingFullPage(block, page))
        }
        return !hasTextOrTable && hasFullPageImageBlock
    }

    /**
     * Validates whether exporting [document] in [targetMode] is allowed.
     * Throws [IllegalStateException] with an actionable Arabic message if blocked.
     */
    fun requireCanExport(document: ProjectDocument, targetMode: ReconstructionMode) {
        val report = analyze(document)
        val hasNonBlankPages = document.pages.any { it.extractionSource != ExtractionSource.BLANK_CONFIRMED }
        if (document.pages.isEmpty()) {
            throw IllegalStateException("تم إيقاف التصدير: لا توجد صفحات محفوظة في هذا المستند.")
        }
        if (hasNonBlankPages && report.totalCharacters == 0) {
            throw IllegalStateException(
                "تم إيقاف التصدير لمنع إنشاء ملف فارغ: إجمالي النص المستخرج صفر حرف. " +
                    "تأكد من اكتمال OCR أو استخراج النص الرقمي قبل التصدير (نتائج المشروع لا تزال محفوظة)."
            )
        }
        if (targetMode != ReconstructionMode.FULL_TEXT_REFLOW) {
            val incomplete = document.pages.count { !it.ocrCompleted && it.extractionSource != ExtractionSource.BLANK_CONFIRMED }
            if (incomplete > 0) {
                throw IllegalStateException(
                    "تم إيقاف التصدير: لا تزال هناك $incomplete صفحة لم تكتمل معالجتها بعد. أكمل معالجة الصفحات أولاً."
                )
            }
            return
        }
        if (!report.isReadyForFullReflow) {
            throw IllegalStateException(
                "تم إيقاف التصدير بنمط إعادة التدفّق النصي لمنع فقدان المحتوى أو إخراج صور بدل النص:\n" +
                    report.blockingReasons.joinToString("\n• ", prefix = "• ")
            )
        }
    }

    /**
     * Returns true if [block] is allowed to render as an embedded image in [ReconstructionMode.FULL_TEXT_REFLOW].
     * Full-page fallback images are strictly forbidden in reflow output.
     */
    fun isAllowedFigureInReflow(block: DocumentBlock, page: DocumentPage): Boolean {
        if (block.type != BlockType.IMAGE) return false
        if (block.isFullPageFallback) return false
        if (!block.isCroppedFigure) return false
        if (isPathMatchingFullPage(block, page)) return false
        return !block.imagePath.isNullOrBlank()
    }

    private fun isPathMatchingFullPage(block: DocumentBlock, page: DocumentPage): Boolean {
        val path = block.imagePath ?: return false
        return path == page.originalImagePath || path == page.enhancedImagePath
    }

    private fun countWords(text: String): Int =
        text.trim().split(Regex("\\s+")).count { it.isNotEmpty() }
}
