package com.example

import com.example.data.export.DocumentExportGuard
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.ProjectDocument
import java.io.File
import com.example.domain.model.VerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentExportGuardTest {

    @Test
    fun acceptsFiniteNormalizedGeometry() {
        assertTrue(DocumentExportGuard.hasValidNormalizedBox(BoundingBox(0.05f, 0.1f, 0.95f, 0.9f)))
    }

    @Test
    fun rejectsInvertedAndOutOfPageGeometry() {
        assertFalse(DocumentExportGuard.hasValidNormalizedBox(BoundingBox(0.8f, 0.1f, 0.2f, 0.9f)))
        assertFalse(DocumentExportGuard.hasValidNormalizedBox(BoundingBox(-0.1f, 0f, 0.8f, 0.9f)))
        assertFalse(DocumentExportGuard.hasValidNormalizedBox(BoundingBox(0f, 0f, Float.NaN, 1f)))
    }

    @Test
    fun routesUnreadableOcrToOriginalPageFallback() {
        val page = DocumentPage(
            blocks = listOf(
                DocumentBlock(
                    text = "نص غير مقروء",
                    verificationStatus = VerificationStatus.UNREADABLE
                )
            )
        )

        assertTrue(DocumentExportGuard.requiresOriginalPageFallback(page))
    }

    @Test
    fun routesFragmentedGlyphTableToOriginalPageFallback() {
        val page = DocumentPage(
            blocks = listOf(
                DocumentBlock(
                    type = com.example.domain.model.BlockType.TABLE,
                    text = "ا | ب | ت | 1 | 7 | x | y | و | 4",
                    tableData = com.example.domain.model.TableData(
                        rows = listOf(listOf("ا", "ب", "ت"), listOf("1", "7", "x"), listOf("y", "و", "4"))
                    ),
                    verificationStatus = VerificationStatus.NEEDS_REVIEW
                )
            )
        )

        assertTrue(DocumentExportGuard.requiresOriginalPageFallback(page))
    }

    @Test
    fun prepareReplacesUnreadableOcrWithOriginalPageImage() {
        val source = File.createTempFile("paper-source-page", ".jpg")
        try {
            source.writeBytes(byteArrayOf(1, 2, 3))
            val document = ProjectDocument(
                pages = listOf(
                    DocumentPage(
                        pageIndex = 2,
                        originalImagePath = source.absolutePath,
                        blocks = listOf(
                            DocumentBlock(
                                text = "رموز غير مقروءة",
                                verificationStatus = VerificationStatus.UNREADABLE
                            )
                        )
                    )
                )
            )

            val prepared = DocumentExportGuard.prepare(document)
            val fallback = prepared.pages.single().blocks.single()

            assertEquals("on-device:page-fallback", fallback.sourceNote)
            assertEquals(source.absolutePath, fallback.imagePath)
            assertEquals(com.example.domain.model.BlockType.IMAGE, fallback.type)
        } finally {
            source.delete()
        }
    }

    @Test
    fun routesPageToFallbackWhenMostRegionsRequireReview() {
        val page = DocumentPage(
            blocks = listOf(
                DocumentBlock(text = "النص الأول", verificationStatus = VerificationStatus.NEEDS_REVIEW),
                DocumentBlock(text = "النص الثاني", verificationStatus = VerificationStatus.NEEDS_REVIEW),
                DocumentBlock(text = "النص الثالث", verificationStatus = VerificationStatus.HIGH_CONFIDENCE)
            )
        )

        assertTrue(DocumentExportGuard.requiresOriginalPageFallback(page))
    }

    @Test
    fun fallsBackWhenImageBlockHasMissingAsset() {
        val page = DocumentPage(
            blocks = listOf(
                DocumentBlock(
                    type = com.example.domain.model.BlockType.IMAGE,
                    imagePath = "/missing/paper-image.png"
                )
            )
        )

        assertTrue(DocumentExportGuard.requiresOriginalPageFallback(page))
    }

    @Test
    fun fallsBackWhenTableHasNoRecognizedCellText() {
        val page = DocumentPage(
            blocks = listOf(
                DocumentBlock(
                    type = com.example.domain.model.BlockType.TABLE,
                    tableData = com.example.domain.model.TableData(
                        rows = listOf(listOf("", ""), listOf("", ""))
                    ),
                    verificationStatus = VerificationStatus.NEEDS_REVIEW
                )
            )
        )

        assertTrue(DocumentExportGuard.requiresOriginalPageFallback(page))
    }

    @Test
    fun detectsPageWideFragmentationAcrossHighConfidenceSingleLetterBlocks() {
        val blocks = listOf("ا", "ب", "ت", "1", "7", "x", "y", "و", "4", "ع").mapIndexed { index, token ->
            DocumentBlock(
                text = token,
                originalText = token,
                readingOrder = index,
                verificationStatus = VerificationStatus.HIGH_CONFIDENCE
            )
        }
        val page = DocumentPage(blocks = blocks)

        assertTrue(DocumentExportGuard.requiresOriginalPageFallback(page))
    }

    @Test
    fun keepsValidArabicTextPageEditable() {
        val page = DocumentPage(
            blocks = listOf(
                DocumentBlock(
                    text = "هذا نص عربي واضح يحتوي على كلمات وجمل مفهومة",
                    originalText = "هذا نص عربي واضح يحتوي على كلمات وجمل مفهومة",
                    verificationStatus = VerificationStatus.HIGH_CONFIDENCE
                )
            )
        )

        assertFalse(DocumentExportGuard.requiresOriginalPageFallback(page))
    }
}
