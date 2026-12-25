package com.example

import com.example.data.ocr.ArabicTextPostProcessor
import com.example.domain.model.TextDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicTextPostProcessorTest {

    @Test
    fun normalizesPresentationFormsWithoutAlteringRawText() {
        val raw = "ا\uFEFBختبار"
        val result = ArabicTextPostProcessor.process(raw)
        assertEquals(raw, result.rawText)
        assertEquals("الاختبار", result.normalizedText)
        assertEquals("ar", result.detectedLanguage)
        assertEquals(TextDirection.RTL, result.direction)
    }

    @Test
    fun neverSuggestsModificationsInsideTableCells() {
        val result = ArabicTextPostProcessor.process("المبلغ   1500 ،", isTableCell = true)
        assertNull(result.suggestedCorrection)
    }

    @Test
    fun detectsMixedArabicAndFrenchAndFlagsOrderReview() {
        val result = ArabicTextPostProcessor.process("تقرير مالي Facture N° 2026")
        assertTrue(result.hasMixedDirections)
        assertTrue(result.riskFlags.any { it.contains("مختلط") })
    }

    @Test
    fun suggestsSafeWhitespaceAndTatweelCleanupWhilePreservingNumbers() {
        val input = "المجمـــوع : 1,250.50 درهم بتاريخ 2026-04-15"
        val result = ArabicTextPostProcessor.process(input)
        val suggestion = result.suggestedCorrection
        assertEquals("المجموع: 1,250.50 درهم بتاريخ 2026-04-15", suggestion)
        assertEquals(
            ArabicTextPostProcessor.extractNumbersAndDates(input),
            ArabicTextPostProcessor.extractNumbersAndDates(suggestion.orEmpty())
        )
    }

    @Test
    fun extractsArabicIndicAndWesternDigitsEquivalently() {
        val indic = ArabicTextPostProcessor.extractNumbersAndDates("فاتورة رقم ١٢٣٤ بتاريخ ٢٠٢٦/٠٥/٠١")
        val western = ArabicTextPostProcessor.extractNumbersAndDates("فاتورة رقم 1234 بتاريخ 2026/05/01")
        assertEquals(western, indic)
    }
}
