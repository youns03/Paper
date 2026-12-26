package com.example

import com.example.data.ocr.ArabicBenchmarkSuite
import com.example.data.ocr.ModelCatalog
import com.example.data.ocr.OcrEvaluationMetrics
import com.example.data.ocr.OnnxPaddleOcrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrCompatibilityContractTest {

    @Test
    fun ppOcrV5ArabicAndLatinSpecsMatchOfficialCtcDictDimensions() {
        val arRec = ModelCatalog.onnxRecArabic
        val arDict = ModelCatalog.onnxDictArabic
        val latRec = ModelCatalog.onnxRecLatin
        val latDict = ModelCatalog.onnxDictLatin

        // Official PaddleOCR CTC convention: blank (1) + dict lines + space (1).
        assertEquals(747, arDict.postprocessing.expectedDictLines)
        assertEquals(749, arRec.outputShape.last())
        assertEquals(arDict.postprocessing.expectedDictLines!! + 2, arRec.outputShape.last())
        assertEquals("BGR", arRec.preprocessing.imgMode)
        assertTrue(arRec.postprocessing.reverseArabic)

        assertEquals(836, latDict.postprocessing.expectedDictLines)
        assertEquals(838, latRec.outputShape.last())
        assertEquals(latDict.postprocessing.expectedDictLines!! + 2, latRec.outputShape.last())
        assertEquals("BGR", latRec.preprocessing.imgMode)
        assertTrue(!latRec.postprocessing.reverseArabic)

        val shaRegex = Regex("^[0-9a-f]{64}$")
        listOf(ModelCatalog.onnxDet, arRec, arDict, latRec, latDict).forEach { spec ->
            assertEquals("Apache-2.0", spec.license)
            assertTrue("Invalid SHA-256 for ${spec.id}", shaRegex.matches(spec.expectedSha256.orEmpty()))
        }
    }

    @Test
    fun reverseArabicPreservesIndicDigitsWesternNumbersAndFrenchAccents() {
        // Simulated visual RTL CTC output from PaddleOCR Arabic model
        val visual = "résumé ١٢٥٠٠ دج"
        val logical = OnnxPaddleOcrEngine.reverseArabicPreservingLtrRuns(visual)
        assertTrue("Expected Indic digits preserved LTR in '$logical'", logical.contains("١٢٥٠٠"))
        assertTrue("Expected French accented token preserved LTR in '$logical'", logical.contains("résumé"))
    }

    @Test
    fun missingWordRatioMeasuresDroppedWordsAccurately() {
        val ref = "المبلغ المستحق 12500 دج بتاريخ اليوم"
        val hyp = "المبلغ 12500 بتاريخ"
        val ratio = OcrEvaluationMetrics.computeMissingWordRatio(ref, hyp)
        // 3 missing out of 6 words = 0.5f
        assertEquals(0.5f, ratio, 0.001f)
    }

    @Test
    fun benchmarkSuiteCoversAllRequiredArabicDocumentConditions() {
        assertTrue(ArabicBenchmarkSuite.samples.size >= 6)
        val ids = ArabicBenchmarkSuite.samples.map { it.id }.toSet()
        assertTrue(ids.contains("ar_printed_formal"))
        assertTrue(ids.contains("ar_digits_indic_dates"))
        assertTrue(ids.contains("ar_scanned_contrast"))
        assertTrue(ids.contains("ar_phone_skew_shadow"))
        assertTrue(ids.contains("ar_small_noisy"))
        assertTrue(ids.contains("ar_fr_en_mixed"))
    }
}
