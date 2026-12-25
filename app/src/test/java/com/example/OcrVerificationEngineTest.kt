package com.example

import com.example.data.ocr.OcrRegionResult
import com.example.data.ocr.OcrVerificationEngine
import com.example.data.pdf.ImageQualityMetrics
import com.example.domain.model.VerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrVerificationEngineTest {

    private val sharpQuality = ImageQualityMetrics(
        qualityScore = 0.88f,
        sharpnessScore = 0.85f,
        contrastScore = 0.86f,
        backgroundUniformity = 0.90f,
        inkDensity = 0.14f,
        estimatedSkewDeg = 0f,
        isBlurry = false,
        isLowContrast = false,
        isBlank = false
    )

    private val blurryQuality = ImageQualityMetrics(
        qualityScore = 0.32f,
        sharpnessScore = 0.16f,
        contrastScore = 0.35f,
        backgroundUniformity = 0.50f,
        inkDensity = 0.15f,
        estimatedSkewDeg = 0f,
        isBlurry = true,
        isLowContrast = false,
        isBlank = false
    )

    @Test
    fun flagsNumericMismatchBetweenEnginesAsNeedsReview() {
        val primary = OcrRegionResult("ppocrv5-ar-onnx", "المبلغ الإجمالي 1500 درهم", 0.93f)
        val secondary = OcrRegionResult("tesseract-best", "المبلغ الإجمالي 1800 درهم", 0.89f)

        val decision = OcrVerificationEngine.verify(primary, secondary, sharpQuality)
        assertEquals(VerificationStatus.NEEDS_REVIEW, decision.status)
        assertTrue(decision.uncertaintyReasons.any { it.contains("الأرقام") })
        assertNotNull(decision.alternativeText)
    }

    @Test
    fun refusesBlindAgreementWhenImageIsBlurry() {
        val primary = OcrRegionResult("ppocrv5-ar-onnx", "وثيقة رسمية", 0.92f)
        val secondary = OcrRegionResult("tesseract-best", "وثيقة رسمية", 0.91f)

        val decision = OcrVerificationEngine.verify(primary, secondary, blurryQuality)
        assertEquals(VerificationStatus.NEEDS_REVIEW, decision.status)
        assertTrue(decision.uncertaintyReasons.any { it.contains("جودة الصورة منخفضة") })
    }

    @Test
    fun marksHighConfidenceWhenSharpAndBothEnginesAgree() {
        val primary = OcrRegionResult("ppocrv5-ar-onnx", "عقد كراء سكني بتاريخ 2026-01-10", 0.93f)
        val secondary = OcrRegionResult("tesseract-best", "عقد كراء سكني بتاريخ 2026-01-10", 0.90f)

        val decision = OcrVerificationEngine.verify(primary, secondary, sharpQuality)
        assertEquals(VerificationStatus.HIGH_CONFIDENCE, decision.status)
        assertTrue(decision.calibratedConfidence >= 0.88f)
    }

    @Test
    fun flagsFragmentedSingleGlyphOutputEvenWhenEngineConfidenceIsHigh() {
        val primary = OcrRegionResult(
            "tesseract-best",
            "ا ب ت 1 7 x y و 4 ع م",
            0.99f
        )

        val decision = OcrVerificationEngine.verify(primary, null, sharpQuality)

        assertEquals(VerificationStatus.NEEDS_REVIEW, decision.status)
        assertTrue(decision.uncertaintyReasons.any { it.contains("تجزئة غير طبيعية") })
    }

    @Test
    fun marksEmptyNonBlankRegionAsUnreadable() {
        val primary = OcrRegionResult("tesseract-best", "", 0f)
        val decision = OcrVerificationEngine.verify(primary, null, sharpQuality)
        assertEquals(VerificationStatus.UNREADABLE, decision.status)
    }
}
