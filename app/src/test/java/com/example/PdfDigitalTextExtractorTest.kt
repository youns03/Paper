package com.example

import com.example.data.pdf.PdfDigitalTextExtractor
import com.example.domain.model.DocumentBlock
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PdfDigitalTextExtractorTest {

    @Test
    fun arabicTextIsDetectedAsArabic() {
        assertEquals("ar", PdfDigitalTextExtractor.detectLanguage("هذا نص عربي قابل للبحث"))
    }

    @Test
    fun frenchDiacriticsAreDetectedAsFrench() {
        assertEquals("fr", PdfDigitalTextExtractor.detectLanguage("Déclaration de revenus"))
    }

    @Test
    fun unmarkedLatinTextDefaultsToEnglish() {
        assertEquals("en", PdfDigitalTextExtractor.detectLanguage("Selectable document text"))
    }

    @Test
    fun shortDigitalTextLayersAreAcceptedWithoutAcceptingSingleGlyphNoise() {
        assertFalse(PdfDigitalTextExtractor.hasUsableText(listOf(DocumentBlock(text = "1", originalText = "1"))))
        assertFalse(PdfDigitalTextExtractor.hasUsableText(listOf(DocumentBlock(text = "---", originalText = "---"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(DocumentBlock(text = "12", originalText = "12"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(DocumentBlock(text = "١٢", originalText = "١٢"))))
        assertTrue(PdfDigitalTextExtractor.hasUsableText(listOf(DocumentBlock(text = "نعم", originalText = "نعم"))))
    }

    @Test
    fun trulyBlankRenderedPageCanBeCompletedLocally() {
        assertTrue(PdfDigitalTextExtractor.isEffectivelyBlankPage(0f))
        assertTrue(PdfDigitalTextExtractor.isEffectivelyBlankPage(0.00004f))
    }

    @Test
    fun faintScannedPageIsNotDiscardedAsBlank() {
        assertFalse(PdfDigitalTextExtractor.isEffectivelyBlankPage(0.001f))
        assertFalse(PdfDigitalTextExtractor.isEffectivelyBlankPage(Float.NaN))
    }

    @Test
    fun meaningfulSelectableTextCanSkipCloudOcr() {
        assertTrue(
            PdfDigitalTextExtractor.hasUsableText(
                listOf(
                    DocumentBlock(
                        text = "هذا مستند رقمي يحتوي على نص عربي قابل للتحديد.",
                        originalText = "هذا مستند رقمي يحتوي على نص عربي قابل للتحديد."
                    )
                )
            )
        )
    }
}
