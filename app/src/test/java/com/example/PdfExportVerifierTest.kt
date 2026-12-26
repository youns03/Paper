package com.example

import com.example.data.export.PdfExportVerifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfExportVerifierTest {

    @Test
    fun passesWhenPagesAndTextAndNumbersMatch() {
        val expected = "تقرير مالي لسنة 2026 بقيمة 45000 درهم، التاريخ 2026-12-25."
        val extracted = "تقرير مالي لسنة 2026 بقيمة 45000 درهم، التاريخ 2026-12-25."
        val result = PdfExportVerifier.evaluateTextCoverage(
            expectedText = expected,
            extractedText = extracted,
            expectedPages = 3,
            actualPages = 3
        )
        assertTrue(result.passed)
        assertEquals(0, result.missingNumbers.size)
        assertTrue(result.warnings.isEmpty())
    }

    @Test
    fun failsWhenExportedPdfHasNoSelectableText() {
        val result = PdfExportVerifier.evaluateTextCoverage(
            expectedText = "هذا النص يجب أن يكون قابلاً للتحديد والبحث.",
            extractedText = "",
            expectedPages = 2,
            actualPages = 2
        )
        assertFalse(result.passed)
        assertEquals(0, result.extractedCharCount)
        assertTrue(result.warnings.isNotEmpty())
    }

    @Test
    fun detectsMissingNumbersAndLowCoverage() {
        val expected = "الفاتورة رقم 99881 بتاريخ 2026-05-12 والمبلغ 15400."
        val extracted = "الفاتورة رقم بتاريخ والمبلغ."
        val result = PdfExportVerifier.evaluateTextCoverage(
            expectedText = expected,
            extractedText = extracted,
            expectedPages = 1,
            actualPages = 1
        )
        assertFalse(result.passed)
        assertTrue(result.missingNumbers.contains("99881"))
        assertTrue(result.missingNumbers.contains("15400"))
    }
}
