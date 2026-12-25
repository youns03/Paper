package com.example.data.ocr

import com.example.data.pdf.ImageQualityMetrics
import com.example.domain.model.VerificationStatus

data class VerificationDecision(
    val chosenText: String,
    val rawOcrText: String,
    val alternativeText: String?,
    val engineSource: String,
    val calibratedConfidence: Float,
    val status: VerificationStatus,
    val uncertaintyReasons: List<String>,
    val shouldRetryWithEnhancedVariant: Boolean,
    val shouldRunSecondaryEngine: Boolean
)

/**
 * Multi-signal OCR error & uncertainty detector.
 *
 * Deliberately refuses blind engine-agreement acceptance: combines calibrated engine
 * confidence, image quality (blur/contrast/skew), cross-engine edit similarity, numeric
 * preservation consistency, and Arabic-specific artifact flags.
 */
object OcrVerificationEngine {

    const val HIGH_CONFIDENCE_THRESHOLD = 0.84f
    const val UNREADABLE_CONFIDENCE_THRESHOLD = 0.35f
    const val AGREEMENT_HIGH_THRESHOLD = 0.90f
    const val AGREEMENT_WARN_THRESHOLD = 0.72f

    /**
     * Evaluates the primary engine reading to decide whether a retry on an alternative
     * enhanced image variant and/or secondary engine cross-check is required.
     */
    fun needsVerification(
        primary: OcrRegionResult,
        imageQuality: ImageQualityMetrics,
        postProcess: ArabicPostProcessResult,
        hasSecondaryEngine: Boolean
    ): Pair<Boolean, Boolean> {
        val lowConf = primary.confidence < HIGH_CONFIDENCE_THRESHOLD
        val poorImage = imageQuality.isBlurry || imageQuality.isLowContrast || imageQuality.qualityScore < 0.55f
        val hasRisks = postProcess.riskFlags.isNotEmpty()
        val hasNumbers = ArabicTextPostProcessor.extractNumbersAndDates(primary.text).isNotEmpty()
        val shortOrEmpty = primary.text.isBlank()

        val retryVariant = (lowConf || poorImage || shortOrEmpty) && !imageQuality.isBlank
        val runSecondary = hasSecondaryEngine && (lowConf || poorImage || hasRisks || hasNumbers || shortOrEmpty)
        return retryVariant to runSecondary
    }

    /**
     * Produces the final honest verification decision from primary (and optional retry/secondary) results.
     */
    fun verify(
        primary: OcrRegionResult,
        secondary: OcrRegionResult?,
        imageQuality: ImageQualityMetrics,
        isTableCell: Boolean = false
    ): VerificationDecision {
        val reasons = mutableListOf<String>()

        if (imageQuality.isBlurry) {
            reasons += "الصورة غير واضحة (ضبابية) — يُرجى مراجعة المنطقة أو إعادة التصوير"
        }
        if (imageQuality.isLowContrast) {
            reasons += "تباين الصفحة منخفض — قد تتأثر النقاط والتشكيل"
        }
        if (kotlin.math.abs(imageQuality.estimatedSkewDeg) >= 2.5f) {
            reasons += "ميلان ملحوظ في الصفحة (${"%.1f".format(imageQuality.estimatedSkewDeg)}°)"
        }

        val bestSingle = if (secondary == null) {
            primary
        } else {
            val primaryPost = ArabicTextPostProcessor.process(primary.text, isTableCell)
            val secondaryPost = ArabicTextPostProcessor.process(secondary.text, isTableCell)
            val primaryScore = scoreCandidate(primary, imageQuality, primaryPost)
            val secondaryScore = scoreCandidate(secondary, imageQuality, secondaryPost)
            if (secondaryScore > primaryScore) secondary else primary
        }

        val otherEngine = if (secondary == null) null else {
            if (bestSingle === primary) secondary else primary
        }

        var calibrated = (bestSingle.confidence * 0.78f + imageQuality.qualityScore * 0.22f)
            .coerceIn(0f, 1f)

        val chosenPost = ArabicTextPostProcessor.process(bestSingle.text, isTableCell)
        reasons += chosenPost.riskFlags

        val textIntegrity = OcrTextIntegrity.inspect(bestSingle.text, isTableCell)
        reasons += textIntegrity.reasons
        if (textIntegrity.needsReview) {
            // A high engine confidence cannot override structurally implausible OCR text.
            calibrated = minOf(calibrated, 0.58f)
        }

        if (otherEngine != null && otherEngine.text.isNotBlank() && bestSingle.text.isNotBlank()) {
            val similarity = OcrEvaluationMetrics.textSimilarity(bestSingle.text, otherEngine.text)
            val primaryNums = ArabicTextPostProcessor.extractNumbersAndDates(bestSingle.text)
            val otherNums = ArabicTextPostProcessor.extractNumbersAndDates(otherEngine.text)

            if (primaryNums != otherNums) {
                reasons += "اختلاف في الأرقام أو التواريخ بين المحركين (${bestSingle.engineId} مقابل ${otherEngine.engineId})"
                calibrated = minOf(calibrated, 0.62f)
            }

            when {
                similarity >= AGREEMENT_HIGH_THRESHOLD && !imageQuality.isBlurry && imageQuality.qualityScore >= 0.55f -> {
                    // Agreement boosts confidence modestly ONLY when image quality is genuinely good.
                    calibrated = (calibrated + 0.06f).coerceAtMost(0.96f)
                }
                similarity >= AGREEMENT_HIGH_THRESHOLD && imageQuality.isBlurry -> {
                    // Explicitly guard against blind agreement on degraded/blurry scans!
                    reasons += "تطابق بين المحركين لكن جودة الصورة منخفضة — لا يُعتمد تلقائيًا"
                    calibrated = minOf(calibrated, 0.74f)
                }
                similarity < AGREEMENT_WARN_THRESHOLD -> {
                    reasons += "اختلاف كبير بين المحركين (${(similarity * 100).toInt()}% توافق)"
                    calibrated = minOf(calibrated, 0.66f)
                }
                else -> {
                    reasons += "اختلاف جزئي بين المحركين (${(similarity * 100).toInt()}% توافق)"
                    calibrated = minOf(calibrated, 0.79f)
                }
            }
        }

        if (bestSingle.confidence < HIGH_CONFIDENCE_THRESHOLD) {
            reasons += "ثقة المحرك منخفضة (${(bestSingle.confidence * 100).toInt()}%)"
        }

        if (bestSingle.warning != null) {
            reasons += bestSingle.warning
        }

        val status = when {
            bestSingle.text.isBlank() && !imageQuality.isBlank -> VerificationStatus.UNREADABLE
            textIntegrity.unreadable -> VerificationStatus.UNREADABLE
            calibrated < UNREADABLE_CONFIDENCE_THRESHOLD || (imageQuality.isBlurry && bestSingle.confidence < 0.50f) ->
                VerificationStatus.UNREADABLE
            textIntegrity.needsReview -> VerificationStatus.NEEDS_REVIEW
            reasons.any { it.contains("اختلاف") || it.contains("ضبابية") || it.contains("أحرف غير قابلة") } ->
                VerificationStatus.NEEDS_REVIEW
            calibrated < HIGH_CONFIDENCE_THRESHOLD -> VerificationStatus.NEEDS_REVIEW
            else -> VerificationStatus.HIGH_CONFIDENCE
        }

        val engineLabel = if (otherEngine != null) {
            "${bestSingle.engineId}+${otherEngine.engineId}"
        } else {
            bestSingle.engineId
        }

        val altText = otherEngine?.text?.takeIf {
            it.isNotBlank() && it.trim() != bestSingle.text.trim()
        }

        return VerificationDecision(
            chosenText = chosenPost.normalizedText,
            rawOcrText = bestSingle.text,
            alternativeText = altText,
            engineSource = engineLabel,
            calibratedConfidence = calibrated,
            status = status,
            uncertaintyReasons = reasons.distinct(),
            shouldRetryWithEnhancedVariant = false,
            shouldRunSecondaryEngine = false
        )
    }

    private fun scoreCandidate(
        result: OcrRegionResult,
        imageQuality: ImageQualityMetrics,
        post: ArabicPostProcessResult
    ): Float {
        if (result.text.isBlank()) return 0f
        val penalty = (post.riskFlags.size * 0.08f).coerceAtMost(0.32f)
        val bonus = if (result.engineId.contains("ppocr", ignoreCase = true) && post.detectedLanguage == "ar") 0.05f else 0f
        return (result.confidence * 0.85f + imageQuality.qualityScore * 0.15f + bonus - penalty)
            .coerceIn(0f, 1f)
    }
}
