package com.example

import com.example.data.export.ReflowPaginationEngine
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.ExtractionSource
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TableData
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ReflowPaginationEngineTest {

    private class FakeTextMeasurer : ReflowPaginationEngine.TextMeasurer {
        override fun breakIntoLines(
            text: String,
            style: ReflowPaginationEngine.ReflowTextStyle,
            maxWidthPt: Float
        ): List<ReflowPaginationEngine.MeasuredLine> {
            if (text.isBlank()) return emptyList()
            val charsPerLine = (maxWidthPt / (style.fontSizePt * 0.5f)).toInt().coerceAtLeast(10)
            val lineHeight = style.fontSizePt * style.lineSpacingMult + style.lineSpacingExtraPt
            val result = mutableListOf<ReflowPaginationEngine.MeasuredLine>()
            for (paragraph in text.split('\n')) {
                if (paragraph.isEmpty()) continue
                var start = 0
                while (start < paragraph.length) {
                    val end = (start + charsPerLine).coerceAtMost(paragraph.length)
                    var split = end
                    if (end < paragraph.length) {
                        val lastSpace = paragraph.lastIndexOf(' ', end - 1)
                        if (lastSpace > start) split = lastSpace + 1
                    }
                    result += ReflowPaginationEngine.MeasuredLine(
                        text = paragraph.substring(start, split),
                        heightPt = lineHeight
                    )
                    start = split
                }
            }
            return result
        }

        override fun measureHeight(
            text: String,
            style: ReflowPaginationEngine.ReflowTextStyle,
            maxWidthPt: Float
        ): Float = breakIntoLines(text, style, maxWidthPt).sumOf { it.heightPt.toDouble() }.toFloat()
    }

    @Test
    fun flowsMultipleSourcePagesContinuouslyWithoutForcedPageBreaks() {
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = (0 until 4).map { idx ->
                DocumentPage(
                    pageIndex = idx,
                    ocrCompleted = true,
                    extractionSource = ExtractionSource.DIGITAL_NATIVE,
                    blocks = listOf(
                        DocumentBlock(
                            type = BlockType.PARAGRAPH,
                            text = "فقرة قصيرة من الصفحة المصدر رقم ${idx + 1}."
                        )
                    )
                )
            }
        )
        val pages = ReflowPaginationEngine.paginate(
            doc,
            ReflowPaginationEngine.ReflowConfig(contentWidthPt = 400f, contentHeightPt = 500f),
            FakeTextMeasurer()
        )
        assertEquals(1, pages.size)
        assertEquals(4, pages.first().items.size)
    }

    @Test
    fun splitsLongArabicParagraphAcrossPagesWithoutLosingWords() {
        val words = (1..120).map { "كلمة$it" }
        val longText = words.joinToString(" ")
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(
                DocumentPage(
                    pageIndex = 0,
                    ocrCompleted = true,
                    extractionSource = ExtractionSource.DIGITAL_NATIVE,
                    blocks = listOf(DocumentBlock(type = BlockType.PARAGRAPH, text = longText))
                )
            )
        )
        val pages = ReflowPaginationEngine.paginate(
            doc,
            ReflowPaginationEngine.ReflowConfig(contentWidthPt = 200f, contentHeightPt = 140f),
            FakeTextMeasurer()
        )
        assertTrue("Expected long paragraph to span multiple pages", pages.size >= 3)
        val reconstructed = pages.flatMap { p ->
            p.items.filterIsInstance<ReflowPaginationEngine.ReflowItem.TextSlice>().map { it.text }
        }.joinToString(" ").replace(Regex("\\s+"), " ").trim()
        assertEquals(longText, reconstructed)
    }

    @Test
    fun splitsTallTableAcrossPagesAndRepeatsHeaderRow() {
        val header = listOf("البند", "القيمة")
        val rows = listOf(header) + (1..25).map { listOf("عنصر $it", "${it * 100}") }
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(
                DocumentPage(
                    pageIndex = 0,
                    ocrCompleted = true,
                    extractionSource = ExtractionSource.DIGITAL_NATIVE,
                    blocks = listOf(
                        DocumentBlock(
                            type = BlockType.TABLE,
                            text = "جدول طويل",
                            tableData = TableData(rows = rows, hasHeaderRow = true, isRtl = true)
                        )
                    )
                )
            )
        )
        val pages = ReflowPaginationEngine.paginate(
            doc,
            ReflowPaginationEngine.ReflowConfig(contentWidthPt = 320f, contentHeightPt = 200f),
            FakeTextMeasurer()
        )
        assertTrue("Expected table to split across multiple pages", pages.size >= 3)
        val segments = pages.flatMap { it.items.filterIsInstance<ReflowPaginationEngine.ReflowItem.TableSegment>() }
        assertTrue(segments.size >= 3)
        // Every continuation segment must repeat the header row as its first row!
        segments.forEach { seg ->
            assertTrue(seg.rows.first().isHeader)
            assertEquals(header, seg.rows.first().cells)
        }
        val bodyRowCount = segments.sumOf { seg -> seg.rows.count { !it.isHeader } }
        assertEquals(25, bodyRowCount)
    }

    @Test
    fun pageCountAdaptsDynamicallyToFontScale() {
        val text = (1..200).joinToString(" ") { "نص عربي تجريبي $it مع رقم 2026" }
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(
                DocumentPage(
                    pageIndex = 0,
                    ocrCompleted = true,
                    extractionSource = ExtractionSource.DIGITAL_NATIVE,
                    blocks = listOf(DocumentBlock(type = BlockType.PARAGRAPH, text = text))
                )
            )
        )
        val measurer = FakeTextMeasurer()
        val smallPages = ReflowPaginationEngine.paginate(
            doc,
            ReflowPaginationEngine.ReflowConfig(contentWidthPt = 300f, contentHeightPt = 260f, fontScale = 0.85f),
            measurer
        )
        val largePages = ReflowPaginationEngine.paginate(
            doc,
            ReflowPaginationEngine.ReflowConfig(contentWidthPt = 300f, contentHeightPt = 260f, fontScale = 1.4f),
            measurer
        )
        assertTrue(
            "Larger fontScale (${largePages.size}) should create more pages than smaller (${smallPages.size})",
            largePages.size > smallPages.size
        )
    }

    @Test
    fun excludesFullPageFallbackImageInReflowOutput() {
        val page = DocumentPage(
            pageIndex = 0,
            originalImagePath = "/tmp/p0.jpg",
            enhancedImagePath = "/tmp/p0_enh.jpg",
            ocrCompleted = true,
            extractionSource = ExtractionSource.OCR_LOCAL,
            blocks = listOf(
                DocumentBlock(type = BlockType.PARAGRAPH, text = "نص فعلي مستخرج من الصفحة."),
                DocumentBlock(type = BlockType.IMAGE, imagePath = "/tmp/p0_enh.jpg", isCroppedFigure = false)
            )
        )
        val doc = ProjectDocument(reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW, pages = listOf(page))
        val pages = ReflowPaginationEngine.paginate(
            doc,
            ReflowPaginationEngine.ReflowConfig(
                contentWidthPt = 320f,
                contentHeightPt = 400f,
                imageHeightResolver = { _, _ -> 100f to 100f }
            ),
            FakeTextMeasurer()
        )
        val figures = pages.flatMap { it.items.filterIsInstance<ReflowPaginationEngine.ReflowItem.FigureItem>() }
        assertTrue("Full-page fallback image must not render in FULL_TEXT_REFLOW", figures.isEmpty())
    }
}
