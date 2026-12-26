package com.example.data.pdf

import android.content.Context
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockStyle
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.TextDirection
import com.example.domain.model.VerificationStatus
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import com.tom_roush.pdfbox.text.TextPosition
import java.io.File
import java.io.IOException
import kotlin.math.max

/**
 * Extracts a selectable PDF text layer without sending those pages to the backend OCR engine.
 *
 * Coordinates come from PDFBox TextPosition values in page display units. The extraction is
 * intentionally conservative: pages without a meaningful selectable text layer remain pending
 * for image OCR. Complex tables/mixed pages are filtered by ProjectRepository's page classifier.
 */
object PdfDigitalTextExtractor {

    private const val MIN_MEANINGFUL_CHARACTERS = 16
    private const val PDFBOX_MEMORY_LIMIT_BYTES = 32L * 1024L * 1024L

    fun extract(context: Context, pdfFile: File): Map<Int, List<DocumentBlock>> {
        if (!pdfFile.isFile || pdfFile.length() <= 0L) {
            throw IOException("PDF source file is missing or empty.")
        }

        PDFBoxResourceLoader.init(context.applicationContext)
        val tempDirectory = File(context.cacheDir, "pdfbox-buffer").apply {
            if (!exists() && !mkdirs()) {
                throw IOException("Unable to create PDFBox temporary directory.")
            }
        }
        val memory = MemoryUsageSetting.setupMixed(PDFBOX_MEMORY_LIMIT_BYTES)
            .setTempDir(tempDirectory)

        PDDocument.load(pdfFile, memory).use { document ->
            val stripper = PositionedTextStripper(document)
            // Keep PDF content-stream order. For Arabic and multi-column documents, blindly
            // sorting all glyphs from left to right can destroy the source reading order.
            stripper.setSortByPosition(false)
            stripper.setSuppressDuplicateOverlappingText(true)
            stripper.getText(document)
            return stripper.result()
        }
    }

    internal fun hasUsableText(blocks: List<DocumentBlock>): Boolean {
        val count = blocks.sumOf { block -> block.text.count { !it.isWhitespace() } }
        return count >= MIN_MEANINGFUL_CHARACTERS
    }

    /**
     * True when the PDF contains at least one non-whitespace native character.
     * Used in DIGITAL_ONLY and HYBRID modes so short headings, titles, or page values are never dropped.
     */
    internal fun hasAnySelectableText(blocks: List<DocumentBlock>): Boolean =
        blocks.any { block -> block.text.any { !it.isWhitespace() } }

    /**
     * The bitmap classifier samples roughly 32k pixels per page. A zero/near-zero ink ratio is
     * treated as blank only when the selectable PDF text layer also has no meaningful text.
     * Keep this threshold very low so faint scans are sent to image OCR rather than discarded.
     */
    internal fun isEffectivelyBlankPage(inkDensity: Float): Boolean =
        inkDensity.isFinite() && inkDensity <= 0.00005f

    data class DigitalTextQuality(
        val isReliable: Boolean,
        val meaningfulCharCount: Int,
        val replacementCharRatio: Float,
        val isolatedPresentationRatio: Float,
        val reason: String? = null
    )

    internal fun assessQuality(blocks: List<DocumentBlock>, inkDensity: Float = 0f): DigitalTextQuality {
        val fullText = blocks.joinToString("\n") { it.text }
        val nonWs = fullText.filterNot { it.isWhitespace() }
        val count = nonWs.length
        if (count < MIN_MEANINGFUL_CHARACTERS) {
            return DigitalTextQuality(
                isReliable = false,
                meaningfulCharCount = count,
                replacementCharRatio = 0f,
                isolatedPresentationRatio = 0f,
                reason = "نص رقمي قصير جدًا أو غير مكتمل ($count حرف)"
            )
        }
        val badChars = nonWs.count {
            it == '\uFFFD' || it.code in 0x0000..0x0008 || it.code in 0x000E..0x001F || it.code in 0xE000..0xF8FF
        }
        val badRatio = badChars.toFloat() / count
        if (badRatio > 0.03f) {
            return DigitalTextQuality(
                isReliable = false,
                meaningfulCharCount = count,
                replacementCharRatio = badRatio,
                isolatedPresentationRatio = 0f,
                reason = "أحرف تالفة أو ترميز غير صالح في الطبقة الرقمية (${(badRatio * 100).toInt()}%)"
            )
        }
        val presForms = nonWs.count { it.code in 0xFB50..0xFDFF || it.code in 0xFE70..0xFEFF }
        val presRatio = presForms.toFloat() / count
        if (presRatio > 0.50f) {
            return DigitalTextQuality(
                isReliable = false,
                meaningfulCharCount = count,
                replacementCharRatio = badRatio,
                isolatedPresentationRatio = presRatio,
                reason = "أشكال عرض عربية غير مطبّعة (قد يكون النص مفصولًا أو معكوسًا)"
            )
        }
        if (inkDensity >= 0.08f && count < 60) {
            return DigitalTextQuality(
                isReliable = false,
                meaningfulCharCount = count,
                replacementCharRatio = badRatio,
                isolatedPresentationRatio = presRatio,
                reason = "كثافة حبر عالية مقابل نص رقمي ضئيل (صفحة ممسوحة أو مخططة جزئيًا)"
            )
        }
        return DigitalTextQuality(
            isReliable = true,
            meaningfulCharCount = count,
            replacementCharRatio = badRatio,
            isolatedPresentationRatio = presRatio,
            reason = null
        )
    }

    internal fun detectLanguage(text: String): String {
        if (text.any { it.code in 0x0600..0x06FF || it.code in 0x0750..0x077F ||
                it.code in 0x08A0..0x08FF || it.code in 0xFB50..0xFDFF || it.code in 0xFE70..0xFEFF
            }
        ) return "ar"

        val frenchCharacters = "àâæçéèêëîïôœùûüÿÀÂÆÇÉÈÊËÎÏÔŒÙÛÜŸ"
        return if (text.any { it in frenchCharacters }) "fr" else "en"
    }

    private class PositionedTextStripper(
        private val pdfDocument: PDDocument
    ) : PDFTextStripper() {

        private val pages = linkedMapOf<Int, MutableList<DocumentBlock>>()

        override fun writeString(text: String, textPositions: MutableList<TextPosition>) {
            val lineText = text.replace(Regex("\\s+"), " ").trim()
            if (lineText.isBlank() || textPositions.isEmpty()) return

            val pageIndex = (getCurrentPageNo() - 1).coerceAtLeast(0)
            if (pageIndex !in 0 until pdfDocument.numberOfPages) return

            val first = textPositions.first()
            val sourceWidth = first.pageWidth
            val sourceHeight = first.pageHeight
            val rotation = ((pdfDocument.getPage(pageIndex).rotation % 360) + 360) % 360
            val displayWidth = if (rotation == 90 || rotation == 270) sourceHeight else sourceWidth
            val displayHeight = if (rotation == 90 || rotation == 270) sourceWidth else sourceHeight
            if (displayWidth <= 0f || displayHeight <= 0f) return

            val left = textPositions.minOf { it.xDirAdj }
            val right = textPositions.maxOf { it.xDirAdj + max(0f, it.widthDirAdj) }
            val top = textPositions.minOf { it.yDirAdj - max(0f, it.heightDir) }
            val bottom = textPositions.maxOf { it.yDirAdj }
            if (!left.isFinite() || !top.isFinite() || !right.isFinite() || !bottom.isFinite()) return

            val safeLeft = (left / displayWidth).coerceIn(0f, 1f)
            val safeTop = (top / displayHeight).coerceIn(0f, 1f)
            val safeRight = (right / displayWidth).coerceIn(safeLeft, 1f)
            val safeBottom = (bottom / displayHeight).coerceIn(safeTop, 1f)

            val language = detectLanguage(lineText)
            val direction = if (language == "ar") TextDirection.RTL else TextDirection.LTR
            val fontSize = textPositions.map { it.fontSizeInPt }
                .filter { it.isFinite() && it > 0f }
                .average()
                .takeIf { it.isFinite() && it > 0.0 }
                ?.toFloat()
                ?.coerceIn(6f, 30f)
                ?: 12f

            val blocks = pages.getOrPut(pageIndex) { mutableListOf() }
            blocks += DocumentBlock(
                type = BlockType.PARAGRAPH,
                text = lineText,
                originalText = lineText,
                language = language,
                confidence = 0.99f,
                readingOrder = blocks.size,
                boundingBox = BoundingBox(safeLeft, safeTop, safeRight, safeBottom),
                style = BlockStyle(
                    fontSizeSp = fontSize,
                    alignment = BlockAlignment.START,
                    direction = direction
                ),
                sourceNote = "pdfbox-android:2.0.27.0",
                isVerified = false,
                rawOcrText = lineText,
                verificationStatus = VerificationStatus.VERIFIED_DIGITAL,
                engineSource = "pdfbox-digital",
                imageQualityScore = 1f
            )
        }

        fun result(): Map<Int, List<DocumentBlock>> =
            pages.mapValues { (_, blocks) -> blocks.toList() }
    }
}
