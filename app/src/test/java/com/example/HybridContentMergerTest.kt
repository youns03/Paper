package com.example

import com.example.data.ocr.HybridContentMerger
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.VerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class HybridContentMergerTest {

    @Test
    fun deduplicatesOverlappingIdenticalDigitalAndOcrBlocks() {
        val digital = DocumentBlock(
            type = BlockType.PARAGRAPH,
            text = "فاتورة ضريبية رقم 2026-045 بمبلغ 1500 درهم",
            originalText = "فاتورة ضريبية رقم 2026-045 بمبلغ 1500 درهم",
            boundingBox = BoundingBox(0.1f, 0.1f, 0.9f, 0.2f),
            engineSource = "pdfbox-digital",
            verificationStatus = VerificationStatus.VERIFIED_DIGITAL
        )
        val ocr = DocumentBlock(
            type = BlockType.PARAGRAPH,
            text = "فاتوره ضريبيه رقم 2026-045 بمبلغ ١٥٠٠ درهم",
            originalText = "فاتوره ضريبيه رقم 2026-045 بمبلغ ١٥٠٠ درهم",
            boundingBox = BoundingBox(0.11f, 0.105f, 0.89f, 0.195f),
            engineSource = "tesseract-best"
        )

        val result = HybridContentMerger.merge(listOf(digital), listOf(ocr), pageIndex = 0)
        assertEquals(1, result.blocks.size)
        assertEquals(1, result.dedupedOcrCount)
        assertFalse(result.hasUnresolvedOverlap)
        assertEquals("pdfbox-digital", result.blocks.first().engineSource)
        assertEquals(digital.text, result.blocks.first().text)
    }

    @Test
    fun preservesIdenticalTextInNonOverlappingBoxes() {
        val digital = DocumentBlock(
            type = BlockType.PARAGRAPH,
            text = "المبلغ الإجمالي: 5000",
            originalText = "المبلغ الإجمالي: 5000",
            boundingBox = BoundingBox(0.1f, 0.1f, 0.5f, 0.2f),
            engineSource = "pdfbox-digital"
        )
        val ocr = DocumentBlock(
            type = BlockType.PARAGRAPH,
            text = "المبلغ الإجمالي: 5000",
            originalText = "المبلغ الإجمالي: 5000",
            boundingBox = BoundingBox(0.1f, 0.7f, 0.5f, 0.8f),
            engineSource = "tesseract-best"
        )

        val result = HybridContentMerger.merge(listOf(digital), listOf(ocr), pageIndex = 0)
        assertEquals(2, result.blocks.size)
        assertEquals(0, result.dedupedOcrCount)
        assertEquals(1, result.addedOcrCount)
    }

    @Test
    fun flagsConflictingOverlapWithoutDeletingEitherReading() {
        val digital = DocumentBlock(
            type = BlockType.PARAGRAPH,
            text = "إجمالي الفاتورة: 12000 درهم",
            originalText = "إجمالي الفاتورة: 12000 درهم",
            boundingBox = BoundingBox(0.1f, 0.2f, 0.9f, 0.3f),
            engineSource = "pdfbox-digital",
            verificationStatus = VerificationStatus.VERIFIED_DIGITAL
        )
        val ocr = DocumentBlock(
            type = BlockType.PARAGRAPH,
            text = "خصم خاص على الطلبية 987654",
            originalText = "خصم خاص على الطلبية 987654",
            boundingBox = BoundingBox(0.12f, 0.21f, 0.88f, 0.29f),
            engineSource = "tesseract-best"
        )

        val result = HybridContentMerger.merge(listOf(digital), listOf(ocr), pageIndex = 0)
        assertEquals(1, result.blocks.size)
        assertTrue(result.hasUnresolvedOverlap)
        val merged = result.blocks.first()
        assertEquals(digital.text, merged.text)
        assertNotNull(merged.alternativeText)
        assertTrue(merged.alternativeText!!.contains("987654"))
        assertEquals(VerificationStatus.NEEDS_REVIEW, merged.verificationStatus)
    }

    @Test
    fun sortsRtlColumnsRightToLeftWithinSameRowBand() {
        val leftCol = DocumentBlock(
            text = "العمود الأيسر",
            originalText = "العمود الأيسر",
            boundingBox = BoundingBox(0.05f, 0.1f, 0.45f, 0.2f)
        )
        val rightCol = DocumentBlock(
            text = "العمود الأيمن",
            originalText = "العمود الأيمن",
            boundingBox = BoundingBox(0.55f, 0.11f, 0.95f, 0.21f)
        )

        val sorted = HybridContentMerger.sortReadingOrder(listOf(leftCol, rightCol), isRtlPrimary = true)
        assertEquals("العمود الأيمن", sorted[0].text)
        assertEquals("العمود الأيسر", sorted[1].text)
        assertEquals(0, sorted[0].readingOrder)
        assertEquals(1, sorted[1].readingOrder)
    }
}
