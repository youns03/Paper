package com.example.data.pdf

import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.VerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDigitalTextExtractorTest {

    private fun block(text: String) = DocumentBlock(
        type = BlockType.PARAGRAPH,
        text = text,
        originalText = text,
        language = "en",
        confidence = 0.99f,
        readingOrder = 0,
        verificationStatus = VerificationStatus.VERIFIED_DIGITAL,
        engineSource = "pdfbox-digital"
    )

    @Test
    fun rejectsEmptyAndWhitespaceOnlyTextLayers() {
        assertFalse(PdfDigitalTextExtractor.hasUsableText(emptyList()))
        assertFalse(PdfDigitalTextExtractor.hasUsableText(listOf(block("   \n\t "))))
    }

    @Test
    fun acceptsShortButMeaningfulDigitalTextLayers() {
        assertFalse(PdfDigitalTextExtractor.hasUsableText(listOf(block("1"))))
        assertFalse(PdfDigitalTextExtractor.hasUsableText(listOf(block("---"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(block("12"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(block("١٢"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(block("نعم"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(block("A1"))))
    }

    @Test
    fun countsMeaningfulCharactersAcrossExtractedLines() {
        assertTrue(
            PdfDigitalTextExtractor.hasUsableText(
                listOf(block("فاتورة رقم 123"), block("Facture 2026"))
            )
        )
    }

    @Test
    fun onlyTreatsNearZeroInkDensityAsBlank() {
        assertTrue(PdfDigitalTextExtractor.isEffectivelyBlankPage(0f))
        assertTrue(PdfDigitalTextExtractor.isEffectivelyBlankPage(0.00005f))
        assertFalse(PdfDigitalTextExtractor.isEffectivelyBlankPage(0.000051f))
        assertFalse(PdfDigitalTextExtractor.isEffectivelyBlankPage(Float.NaN))
        assertFalse(PdfDigitalTextExtractor.isEffectivelyBlankPage(Float.POSITIVE_INFINITY))
    }

    @Test
    fun detectsArabicFrenchAndDefaultLatinLanguage() {
        assertEquals("ar", PdfDigitalTextExtractor.detectLanguage("فاتورة رقم 123"))
        assertEquals("fr", PdfDigitalTextExtractor.detectLanguage("Facture déjà réglée"))
        assertEquals("en", PdfDigitalTextExtractor.detectLanguage("Invoice number 123"))
    }
}
