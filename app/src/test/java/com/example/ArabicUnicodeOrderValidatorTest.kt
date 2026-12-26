package com.example

import com.example.data.ocr.ArabicUnicodeOrderValidator
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.TextDirection
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ArabicUnicodeOrderValidatorTest {

    @Test
    fun validArabicSentencePassesAllChecks() {
        val text = "يُعد التعرف الضوئي على النصوص العربية أساس بناء المستند الرقمي الموثوق."
        val report = ArabicUnicodeOrderValidator.validateText(text, TextDirection.RTL)
        assertTrue("Expected valid Arabic text, warnings=${report.warnings}", report.isValid)
        assertEquals(TextDirection.RTL, report.expectedDirection)
        assertFalse(report.hasReplacementChars)
        assertFalse(report.hasOrphanedDiacritics)
        assertFalse(report.hasUnbalancedDelimiters)
        assertFalse(report.hasIntraWordScriptMixing)
    }

    @Test
    fun replacementCharAndOrphanedDiacriticAreFlagged() {
        val corrupted = "كلمة\uFFFD \u064Eنص"
        val report = ArabicUnicodeOrderValidator.validateText(corrupted, TextDirection.RTL)
        assertFalse(report.isValid)
        assertTrue(report.hasReplacementChars)
        assertTrue(report.hasOrphanedDiacritics)
    }

    @Test
    fun unbalancedGuillemetsAndIntraWordMixAreFlagged() {
        val bad = "قال «مرحبا بكم في النص"
        val r1 = ArabicUnicodeOrderValidator.validateText(bad, TextDirection.RTL)
        assertFalse(r1.isValid)
        assertTrue(r1.hasUnbalancedDelimiters)

        val mixed = "المستندتقرabcير جاهز"
        val r2 = ArabicUnicodeOrderValidator.validateText(mixed, TextDirection.RTL)
        assertFalse(r2.isValid)
        assertTrue(r2.hasIntraWordScriptMixing)
    }

    @Test
    fun detectRegionLanguageIdentifiesArabicFrenchAndEnglishPerRegion() {
        assertEquals("ar", ArabicUnicodeOrderValidator.detectRegionLanguage("تقرير الجودة السنوي"))
        assertEquals("fr", ArabicUnicodeOrderValidator.detectRegionLanguage("résumé officiel du projet"))
        assertEquals("en", ArabicUnicodeOrderValidator.detectRegionLanguage("Annual quality benchmark report"))
    }

    @Test
    fun validateReadingOrderFlagsHeaderAfterBodyAndBodyAfterFooter() {
        val blocks = listOf(
            DocumentBlock(type = BlockType.PARAGRAPH, text = "متن", readingOrder = 0),
            DocumentBlock(type = BlockType.HEADER, text = "ترويسة", readingOrder = 1),
            DocumentBlock(type = BlockType.FOOTER, text = "تذييل", readingOrder = 2),
            DocumentBlock(type = BlockType.PARAGRAPH, text = "متأخر", readingOrder = 3)
        )
        val warnings = ArabicUnicodeOrderValidator.validateReadingOrder(blocks)
        assertEquals(2, warnings.size)
    }
}
