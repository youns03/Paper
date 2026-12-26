package com.example

import com.example.data.ocr.ExtractionCompletenessValidator
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.ExtractionSource
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TableData
import com.example.domain.model.VerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ExtractionCompletenessValidatorTest {

    @Test
    fun blocksFullReflowWhenPageContainsOnlyFullPageFallbackImage() {
        val page = DocumentPage(
            pageIndex = 0,
            originalImagePath = "/tmp/page_0.jpg",
            enhancedImagePath = "/tmp/enhanced_0.jpg",
            ocrCompleted = true,
            extractionSource = ExtractionSource.OCR_LOCAL,
            blocks = listOf(
                DocumentBlock(
                    type = BlockType.IMAGE,
                    imagePath = "/tmp/enhanced_0.jpg",
                    isCroppedFigure = false
                )
            )
        )
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(page)
        )

        val report = ExtractionCompletenessValidator.analyze(doc)
        assertFalse(report.isReadyForFullReflow)
        assertEquals(listOf(1), report.fullPageFallbackPages)
        assertFalse(ExtractionCompletenessValidator.isAllowedFigureInReflow(page.blocks.first(), page))

        val threw = runCatching {
            ExtractionCompletenessValidator.requireCanExport(doc, ReconstructionMode.FULL_TEXT_REFLOW)
        }.isFailure
        assertTrue(threw)
    }

    @Test
    fun allowsConfirmedBlankPageWithoutBlockingReflowExport() {
        val textPage = DocumentPage(
            pageIndex = 0,
            ocrCompleted = true,
            extractionSource = ExtractionSource.DIGITAL_NATIVE,
            blocks = listOf(
                DocumentBlock(
                    type = BlockType.PARAGRAPH,
                    text = "هذا نص عربي كامل ومستخرج بشكل صحيح.",
                    verificationStatus = VerificationStatus.VERIFIED_DIGITAL
                )
            )
        )
        val blankPage = DocumentPage(
            pageIndex = 1,
            ocrCompleted = true,
            extractionSource = ExtractionSource.BLANK_CONFIRMED,
            blocks = emptyList()
        )
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(textPage, blankPage)
        )

        val report = ExtractionCompletenessValidator.analyze(doc)
        assertTrue(report.isReadyForFullReflow)
        assertEquals(1, report.digitalPages)
        assertEquals(1, report.confirmedBlankPages)
        assertTrue(report.missingTextPages.isEmpty())
    }

    @Test
    fun blocksFullReflowWhenNonBlankPageHasNoExtractedText() {
        val missingPage = DocumentPage(
            pageIndex = 0,
            ocrCompleted = false,
            extractionSource = ExtractionSource.FAILED_NO_TEXT,
            blocks = emptyList()
        )
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(missingPage)
        )

        val report = ExtractionCompletenessValidator.analyze(doc)
        assertFalse(report.isReadyForFullReflow)
        assertEquals(listOf(1), report.missingTextPages)
    }

    @Test
    fun computesAccurateTableAndFigureCounts() {
        val page = DocumentPage(
            pageIndex = 0,
            originalImagePath = "/tmp/page_0.jpg",
            enhancedImagePath = "/tmp/enhanced_0.jpg",
            ocrCompleted = true,
            extractionSource = ExtractionSource.HYBRID_MERGED,
            blocks = listOf(
                DocumentBlock(
                    type = BlockType.TABLE,
                    text = "ملخص المبيعات",
                    tableData = TableData(
                        rows = listOf(
                            listOf("البند", "المبلغ"),
                            listOf("الربع الأول", "12000")
                        )
                    )
                ),
                DocumentBlock(
                    type = BlockType.IMAGE,
                    imagePath = "/tmp/figures/fig_p0_r1.jpg",
                    isCroppedFigure = true,
                    isFullPageFallback = false
                )
            )
        )
        val doc = ProjectDocument(
            reconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
            pages = listOf(page)
        )

        val report = ExtractionCompletenessValidator.analyze(doc)
        assertTrue(report.isReadyForFullReflow)
        assertEquals(1, report.tableCount)
        assertEquals(4, report.tableCellCount)
        assertEquals(1, report.croppedFigureCount)
        assertTrue(ExtractionCompletenessValidator.isAllowedFigureInReflow(page.blocks[1], page))
    }
}
