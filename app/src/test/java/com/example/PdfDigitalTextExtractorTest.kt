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
    fun shortPageNumberAloneIsNotAUsableTextLayer() {
        assertFalse(
            PdfDigitalTextExtractor.hasUsableText(
                listOf(DocumentBlock(text = "12", originalText = "12"))
            )
        )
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
