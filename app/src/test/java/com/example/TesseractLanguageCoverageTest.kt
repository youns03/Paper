package com.example

import com.example.data.ocr.hasCompleteTesseractLanguageCoverage
import com.example.data.ocr.normalizeTesseractLanguageCodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class TesseractLanguageCoverageTest {

    @Test
    fun acceptsWhenEveryRequestedLanguageIsAvailable() {
        assertTrue(
            hasCompleteTesseractLanguageCoverage(
                requestedLanguages = listOf("ara", "fra"),
                resolvedLanguages = setOf("ara", "fra")
            )
        )
    }

    @Test
    fun rejectsPartialCoverageForMixedLanguageDocuments() {
        assertFalse(
            hasCompleteTesseractLanguageCoverage(
                requestedLanguages = listOf("ara", "fra", "eng"),
                resolvedLanguages = setOf("ara", "eng")
            )
        )
    }

    @Test
    fun defaultsToArabicWhenNoLanguageWasSelected() {
        assertTrue(hasCompleteTesseractLanguageCoverage(emptyList(), setOf("ara")))
        assertFalse(hasCompleteTesseractLanguageCoverage(emptyList(), setOf("fra")))
    }
    @Test
    fun normalizesRegionalLanguageTagsAndDefaultsToArabic() {
        assertEquals(listOf("ara"), normalizeTesseractLanguageCodes(emptyList()))
        assertEquals(
            listOf("ara", "fra", "eng"),
            normalizeTesseractLanguageCodes(listOf("ar-SA", "fr-FR", "en_US", "fra"))
        )
    }

}
