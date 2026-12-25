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

    // Short digital pages (e.g. labels, totals, page numbers) are valid text layers too.
    // Reject only empty/one-glyph noise; page classification and export checks provide
    // the additional safeguards instead of an arbitrary paragraph-length threshold.
    private const val MIN_MEANINGFUL_CHARACTERS = 2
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
        // Count letters and digits only: punctuation-only PDF artifacts are not a usable text layer.
        // Unicode-aware Char helpers include Arabic letters and Arabic-Indic digits.
        val count = blocks.sumOf { block -> block.text.count { it.isLetterOrDigit() } }
        return count >= MIN_MEANINGFUL_CHARACTERS
    }

    /**
     * The bitmap classifier samples roughly 32k pixels per page. A zero/near-zero ink ratio is
     * treated as blank only when the selectable PDF text layer also has no meaningful text.
     * Keep this threshold very low so faint scans are sent to image OCR rather than discarded.
     */
    internal fun isEffectivelyBlankPage(inkDensity: Float): Boolean =
        inkDensity.isFinite() && inkDensity <= 0.00005f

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
