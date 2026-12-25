package com.example

import com.example.data.ocr.OcrTextIntegrity
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrTextIntegrityTest {

    @Test
    fun flagsLongSequencesOfSingleGlyphTokens() {
        val result = OcrTextIntegrity.inspect("ا ب ت 1 7 x y و 4 ع م")

        assertTrue(result.needsReview)
        assertTrue(result.reasons.any { it.contains("تجزئة غير طبيعية") })
    }

    @Test
    fun flagsSymbolDominatedRecognition() {
        val result = OcrTextIntegrity.inspect("!!! ||| === ### $$$ ***")

        assertTrue(result.needsReview)
        assertTrue(result.unreadable)
    }

    @Test
    fun keepsNormalArabicFrenchAndNumericText() {
        val result = OcrTextIntegrity.inspect("فاتورة رقم 1250 بتاريخ 2026-12-25 Facture")

        assertFalse(result.needsReview)
        assertFalse(result.unreadable)
    }

    @Test
    fun doesNotFlagShortTableCellsAsFragmentedProse() {
        val result = OcrTextIntegrity.inspect("A 7 B 2 C 9", isTableCell = true)

        assertFalse(result.reasons.any { it.contains("تجزئة غير طبيعية") })
    }
}
