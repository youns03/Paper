package com.example

import com.example.data.ai.ClassifiedGeminiError
import com.example.data.ai.GeminiApiErrorClassifier
import com.example.data.ai.GeminiClassifiedException
import com.example.data.ai.GeminiConnectionState
import com.example.data.ai.GeminiNetworkPolicy
import com.example.data.ai.RetryHintException
import com.example.data.worker.DocumentProcessingWorker
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

class GeminiNetworkResilienceTest {

    @Test
    fun normalConnectionSucceedsOnFirstAttempt() = runBlocking {
        var calls = 0
        val result = GeminiNetworkPolicy.executeWithRetry(
            delayFn = { }
        ) {
            calls++
            "OK"
        }
        assertEquals("OK", result)
        assertEquals(1, calls)
    }

    @Test
    fun dnsFailureIsClassifiedDistinctlyEvictsPoolAndRetries() = runBlocking {
        var calls = 0
        var evictions = 0
        val delays = mutableListOf<Long>()

        val result = GeminiNetworkPolicy.executeWithRetry(
            maxAttempts = 3,
            onEvictConnections = { evictions++ },
            delayFn = { delays += it }
        ) {
            calls++
            if (calls < 3) {
                throw UnknownHostException(
                    "Unable to resolve host \"generativelanguage.googleapis.com\": No address associated with hostname"
                )
            }
            "RECOVERED"
        }

        assertEquals("RECOVERED", result)
        assertEquals(3, calls)
        assertEquals(2, evictions)
        assertEquals(2, delays.size)

        val classified = GeminiNetworkPolicy.classifyThrowable(
            UnknownHostException("Unable to resolve host \"generativelanguage.googleapis.com\": No address associated with hostname")
        )
        assertEquals(GeminiConnectionState.DNS_FAILED, classified.state)
        assertTrue(classified.isTemporary)
        assertTrue(classified.retryable)
        assertTrue(classified.userMessageAr.contains("DNS"))
        assertTrue(classified.userMessageAr.contains("محفوظة"))
        assertTrue(DocumentProcessingWorker.isRetryableFailure(classified.userMessageAr))
    }

    @Test
    fun offlineDisconnectStopsNewRequestsImmediatelyWithoutBurningRetries() = runBlocking {
        var calls = 0
        var evictions = 0
        var thrown: GeminiClassifiedException? = null

        try {
            GeminiNetworkPolicy.executeWithRetry(
                maxAttempts = 3,
                isNetworkAvailable = { false },
                onEvictConnections = { evictions++ },
                delayFn = { }
            ) {
                calls++
                "SHOULD_NOT_RUN"
            }
        } catch (ex: GeminiClassifiedException) {
            thrown = ex
        }

        assertEquals(0, calls)
        assertEquals(1, evictions)
        assertEquals(GeminiConnectionState.OFFLINE, thrown?.classified?.state)
        assertTrue(thrown?.classified?.shouldPauseForNetwork == true)
    }

    @Test
    fun midRequestNetworkDropStopsAndAllowsCleanReconnectResume() = runBlocking {
        var online = true
        var calls = 0
        val delays = mutableListOf<Long>()

        var failedOffline: GeminiClassifiedException? = null
        try {
            GeminiNetworkPolicy.executeWithRetry(
                maxAttempts = 3,
                isNetworkAvailable = { online },
                delayFn = { delays += it }
            ) {
                calls++
                online = false
                throw ConnectException("Network is unreachable")
            }
        } catch (ex: GeminiClassifiedException) {
            failedOffline = ex
        }
        assertEquals(1, calls)
        assertEquals(GeminiConnectionState.OFFLINE, failedOffline?.classified?.state)
        assertTrue(delays.isEmpty())

        // Network reconnects -> resumes cleanly.
        online = true
        val resumed = GeminiNetworkPolicy.executeWithRetry(
            maxAttempts = 3,
            isNetworkAvailable = { online },
            delayFn = { }
        ) {
            calls++
            "ONLINE_AGAIN"
        }
        assertEquals("ONLINE_AGAIN", resumed)
        assertEquals(2, calls)
    }

    @Test
    fun timeoutRetriesSafelyWithEvictionAndExponentialBackoff() = runBlocking {
        var calls = 0
        var evictions = 0
        val delays = mutableListOf<Long>()

        val value = GeminiNetworkPolicy.executeWithRetry(
            maxAttempts = 3,
            onEvictConnections = { evictions++ },
            delayFn = { delays += it }
        ) {
            calls++
            if (calls == 1) throw SocketTimeoutException("Read timed out")
            "DONE"
        }

        assertEquals("DONE", value)
        assertEquals(2, calls)
        assertEquals(1, evictions)
        assertEquals(1, delays.size)
        assertTrue(delays.first() in 1_000L..2_000L)
    }

    @Test
    fun http429HonorsServerRetryAfterHint() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val rateLimitError = ClassifiedGeminiError(
            state = GeminiConnectionState.RATE_LIMITED,
            userMessageAr = "طلبات Gemini كثيرة مؤقتًا ضمن حد النسخة المجانية (RPM).",
            isTemporary = true,
            retryable = true
        )

        val result = GeminiNetworkPolicy.executeWithRetry(
            maxAttempts = 3,
            delayFn = { delays += it }
        ) {
            calls++
            if (calls == 1) throw RetryHintException(retryDelayMs = 19_000L, classified = rateLimitError)
            "OK"
        }

        assertEquals("OK", result)
        assertEquals(listOf(19_000L), delays)
    }

    @Test
    fun http401And403FailImmediatelyWithoutRetrying() = runBlocking {
        listOf(
            "لم يقبل Gemini مفتاح API (401).",
            "المفتاح وصل إلى Gemini، لكن المشروع أو الحساب لا يملك صلاحية هذا الاستخدام (403)."
        ).forEach { msg ->
            var calls = 0
            var caught: GeminiClassifiedException? = null
            try {
                GeminiNetworkPolicy.executeWithRetry(
                    maxAttempts = 5,
                    delayFn = { }
                ) {
                    calls++
                    throw IOException(msg)
                }
            } catch (ex: GeminiClassifiedException) {
                caught = ex
            }
            assertEquals(1, calls)
            assertEquals(GeminiConnectionState.AUTH_OR_CONFIG_ERROR, caught?.classified?.state)
            assertFalse(caught?.classified?.retryable ?: true)
        }
    }

    @Test
    fun http503RetriesUpToMaxAttemptsAndRecovers() = runBlocking {
        var calls = 0
        val delays = mutableListOf<Long>()
        val serverErr = ClassifiedGeminiError(
            state = GeminiConnectionState.SERVER_ERROR,
            userMessageAr = "خدمة Gemini مشغولة أو غير متاحة مؤقتًا.",
            isTemporary = true,
            retryable = true,
            shouldEvictPool = true
        )

        val ok = GeminiNetworkPolicy.executeWithRetry(
            maxAttempts = 3,
            delayFn = { delays += it }
        ) {
            calls++
            if (calls <= 2) throw RetryHintException(null, serverErr)
            "RECOVERED_503"
        }

        assertEquals("RECOVERED_503", ok)
        assertEquals(3, calls)
        assertEquals(2, delays.size)
        assertTrue(delays[1] >= delays[0])
    }

    @Test
    fun exponentialBackoffWithJitterStaysWithinExpectedBounds() {
        val low = GeminiNetworkPolicy.computeBackoffMs(attempt = 1, baseDelayMs = 1_000L, jitterFraction = 0.25, randomValue = 0.0)
        val mid = GeminiNetworkPolicy.computeBackoffMs(attempt = 1, baseDelayMs = 1_000L, jitterFraction = 0.25, randomValue = 0.5)
        val high = GeminiNetworkPolicy.computeBackoffMs(attempt = 1, baseDelayMs = 1_000L, jitterFraction = 0.25, randomValue = 1.0)
        assertEquals(1_500L, low)
        assertEquals(2_000L, mid)
        assertEquals(2_500L, high)
    }

    @Test
    fun secretApiKeysAreRedactedFromAllErrorMessages() {
        val fakeKey = "AIzaSyFAKEKEY1234567890abcdefghij"
        val raw = "GET https://generativelanguage.googleapis.com/v1beta/models?key=$fakeKey failed with x-goog-api-key: $fakeKey"
        val safe = GeminiApiErrorClassifier.redactSecrets(raw, fakeKey)

        assertFalse(safe.contains(fakeKey))
        assertFalse(safe.contains("AIzaSy"))
        assertTrue(safe.contains("[REDACTED]"))
    }

    @Test
    fun long100PageJobResumesAfterDnsFailureWithZeroDuplicateProcessing() {
        verifyResumableLongDocument(
            totalPages = 100,
            failurePoints = setOf(46) // drop on page 47
        )
    }

    @Test
    fun long200PageJobSurvivesMultipleOutagesAndRepeatedResumesWithoutDataLoss() {
        verifyResumableLongDocument(
            totalPages = 200,
            failurePoints = setOf(23, 89, 151)
        )
    }

    /**
     * Simulates durable per-page checkpointing, simulated app restarts (reloading from store),
     * DNS/network outages, repeated resume invocations, and strict idempotency.
     */
    private fun verifyResumableLongDocument(totalPages: Int, failurePoints: Set<Int>) {
        // Persistent "Room" store simulated as an immutable map of pageIndex -> DocumentPage.
        var persistedStore: Map<Int, DocumentPage> = (0 until totalPages).associateWith { idx ->
            DocumentPage(pageIndex = idx, ocrCompleted = false)
        }
        val processedCallCounts = IntArray(totalPages)
        val triggeredFailures = mutableSetOf<Int>()

        fun runWorkerPass() {
            // Simulate app restart: reload latest checkpointed pages from DB.
            val reloaded = (0 until totalPages).map { persistedStore.getValue(it) }
            val pending = reloaded.filterNot { it.ocrCompleted }
            for (page in pending) {
                if (page.pageIndex in failurePoints && triggeredFailures.add(page.pageIndex)) {
                    // Simulate DNS/network drop: save ocrError on this page ONLY, leave completed untouched.
                    persistedStore = persistedStore + (
                        page.pageIndex to page.copy(
                            ocrError = GeminiNetworkPolicy.classifyThrowable(
                                UnknownHostException("Unable to resolve host \"generativelanguage.googleapis.com\"")
                            ).userMessageAr
                        )
                        )
                    return
                }
                processedCallCounts[page.pageIndex]++
                val completed = page.copy(
                    blocks = listOf(DocumentBlock(text = "صفحة ${page.pageIndex + 1}", originalText = "صفحة ${page.pageIndex + 1}")),
                    ocrCompleted = true,
                    ocrError = null
                )
                persistedStore = persistedStore + (page.pageIndex to completed)
            }
        }

        // Initial run + retries after each simulated outage + 2 extra redundant resumes.
        repeat(failurePoints.size + 3) { runWorkerPass() }

        assertEquals(totalPages, persistedStore.values.count { it.ocrCompleted })
        assertEquals(0, persistedStore.values.count { it.ocrError != null })
        assertTrue(
            "Every single page must be processed EXACTLY ONCE (no lost or duplicate work).",
            processedCallCounts.all { it == 1 }
        )
    }
}
