package com.example.data.export

import com.example.data.ocr.OcrTextIntegrity
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.ProjectDocument
import com.example.domain.model.TextDirection
import com.example.domain.model.VerificationStatus
import java.io.File

/**
 * Final safety gate before rendering any editable export.
 *
 * A page with corrupted OCR, an invalid geometry box, or an untrustworthy table is
 * represented by its original page image. If that image is unavailable, export fails
 * visibly instead of emitting a misleading or empty page.
 */
object DocumentExportGuard {

    fun prepare(document: ProjectDocument): ProjectDocument {
        val safePages = document.pages.map { page ->
            if (!requiresOriginalPageFallback(page)) {
                page
            } else {
                val sourceImage = sequenceOf(page.originalImagePath, page.enhancedImagePath)
                    .filterNotNull()
                    .firstOrNull { path -> File(path).isFile && File(path).length() > 0L }
                    ?: throw IllegalStateException(
                        "تعذّر تصدير الصفحة ${page.pageIndex + 1} بأمان: نتيجة OCR أو إحداثياتها غير موثوقة، " +
                            "ولا تتوفر صورة الصفحة الأصلية لاستعادتها. أعد تجهيز الصفحة قبل التصدير."
                    )

                page.copy(
                    blocks = listOf(
                        DocumentBlock(
                            type = BlockType.IMAGE,
                            text = "",
                            originalText = "",
                            language = page.detectedLanguages.firstOrNull() ?: "ar",
                            confidence = 0f,
                            readingOrder = 0,
                            boundingBox = BoundingBox(0f, 0f, 1f, 1f),
                            style = com.example.domain.model.BlockStyle(
                                direction = if (page.detectedLanguages.any { it.startsWith("ar") }) {
                                    TextDirection.RTL
                                } else {
                                    TextDirection.LTR
                                }
                            ),
                            imagePath = sourceImage,
                            sourceNote = "on-device:page-fallback",
                            engineSource = "source-image-preservation",
                            verificationStatus = VerificationStatus.NEEDS_REVIEW,
                            uncertaintyReasons = listOf(
                                "تم الاحتفاظ بصورة الصفحة الأصلية لأن بيانات OCR أو التخطيط لم تجتز فحص سلامة التصدير."
                            ),
                            isVerified = false
                        )
                    )
                )
            }
        }
        return document.copy(pages = safePages)
    }

    internal fun requiresOriginalPageFallback(page: DocumentPage): Boolean {
        if (page.blocks.any { !hasValidNormalizedBox(it.boundingBox) }) return true

        val textBlocks = page.blocks.filter { it.type != BlockType.IMAGE }
        val combinedPageText = textBlocks.joinToString(" ") { block ->
            block.tableData?.rows?.flatten()?.joinToString(" ")
                ?: block.rawOcrText.ifBlank { block.originalText.ifBlank { block.text } }
        }
        if (OcrTextIntegrity.inspect(combinedPageText).needsReview) return true

        val reviewRatio = textBlocks.count {
            it.verificationStatus == VerificationStatus.NEEDS_REVIEW ||
                it.verificationStatus == VerificationStatus.UNREADABLE
        }.toFloat() / textBlocks.size.coerceAtLeast(1)
        if (textBlocks.isNotEmpty() && reviewRatio >= 0.65f) return true

        return page.blocks.any { block ->
            if (block.verificationStatus == VerificationStatus.UNREADABLE) {
                true
            } else if (block.type == BlockType.IMAGE) {
                block.imagePath.isNullOrBlank() ||
                    !File(block.imagePath).isFile || File(block.imagePath).length() <= 0L
            } else if (block.type == BlockType.TABLE) {
                val rows = block.tableData?.rows
                if (rows.isNullOrEmpty()) {
                    true
                } else {
                    val tableIntegrity = OcrTextIntegrity.inspect(
                        rows.flatten().joinToString(" "),
                        isTableCell = false
                    )
                    tableIntegrity.needsReview || tableIntegrity.unreadable
                }
            } else {
                val sourceText = block.rawOcrText.ifBlank { block.originalText.ifBlank { block.text } }
                OcrTextIntegrity.inspect(sourceText).needsReview
            }
        }
    }

    internal fun hasValidNormalizedBox(box: BoundingBox): Boolean =
        box.left.isFinite() && box.top.isFinite() &&
            box.right.isFinite() && box.bottom.isFinite() &&
            box.left in 0f..1f && box.top in 0f..1f &&
            box.right in 0f..1f && box.bottom in 0f..1f &&
            box.right > box.left && box.bottom > box.top
}
