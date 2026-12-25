package com.example

import com.example.data.ai.GeminiApiErrorClassifier
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiApiErrorClassifierTest {

    @Test
    fun locationEligibilityFailureGetsSpecificActionableMessageAndIsNotRetried() {
        val failure = GeminiApiErrorClassifier.classify(
            400,
            "FAILED_PRECONDITION",
            "User location is not supported for the API use."
        )

        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("أهلية الموقع"))
        assertTrue(failure.message.contains("VPN"))
        assertTrue(failure.message.contains("الصفحات المكتملة"))
    }

    @Test
    fun unrelatedBadRequestIsNotMisreportedAsLocationFailure() {
        val failure = GeminiApiErrorClassifier.classify(
            400,
            "INVALID_ARGUMENT",
            "Invalid request schema."
        )

        assertFalse(failure.retryable)
        assertTrue(failure.message.contains("بيانات أو إعدادات غير مقبولة"))
        assertFalse(failure.message.contains("أهلية الموقع"))
    }

    @Test
    fun dailyQuotaIsNotRetriedAutomatically() {
        val failure = GeminiApiErrorClassifier.classify(
            429,
            "RESOURCE_EXHAUSTED",
            "Daily quota limit exceeded."
        )

        assertFalse(failure.retryable)
        assertTrue(failure.quotaExhausted)
        assertFalse(failure.billingRequired)
        assertTrue(failure.message.contains("حصة Gemini المجانية اليومية"))
    }

    @Test
    fun freeTierBillingRequiredLimitZeroIsDetectedAndNotRetried() {
        val failure = GeminiApiErrorClassifier.classify(
            429,
            "RESOURCE_EXHAUSTED",
            "Quota exceeded for metric: generate_content_free_tier_requests, limit: 0"
        )

        assertFalse(failure.retryable)
        assertTrue(failure.quotaExhausted)
        assertTrue(failure.billingRequired)
        assertTrue(failure.message.contains("غير مشمول في النسخة المجانية"))
        assertTrue(failure.message.contains("بدون فاتورة"))
    }

    @Test
    fun parsesRetryDelayFromHeaderAndJsonErrorDetails() {
        assertEquals(15_000L, GeminiApiErrorClassifier.parseRetryDelayMs("15", "{}"))
        assertEquals(
            42_500L,
            GeminiApiErrorClassifier.parseRetryDelayMs(
                null,
                """{"error":{"details":[{"@type":"RetryInfo","retryDelay":"42.5s"}]}}"""
            )
        )
        assertEquals(65_000L, GeminiApiErrorClassifier.parseRetryDelayMs("120", "{}"))
    }

    @Test
    fun temporaryRateLimitCanBeRetried() {
        val failure = GeminiApiErrorClassifier.classify(
            429,
            "RESOURCE_EXHAUSTED",
            "Too many requests."
        )

        assertTrue(failure.retryable)
        assertFalse(failure.quotaExhausted)
    }

    @Test
    fun temporaryServerFailureCanBeRetried() {
        val failure = GeminiApiErrorClassifier.classify(
            503,
            "UNAVAILABLE",
            "Service unavailable."
        )

        assertTrue(failure.retryable)
    }
}
