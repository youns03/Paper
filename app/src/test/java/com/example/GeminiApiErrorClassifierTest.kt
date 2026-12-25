package com.example

import com.example.data.ai.GeminiApiErrorClassifier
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
        assertTrue(failure.message.contains("حصة Gemini اليومية"))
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
