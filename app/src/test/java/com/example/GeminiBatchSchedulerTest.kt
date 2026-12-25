package com.example

import com.example.data.ai.AdaptiveBatchController
import com.example.data.ai.GeminiQuotaProfile
import com.example.data.worker.DocumentProcessingWorker
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class GeminiBatchSchedulerTest {

    @Test
    fun quotaProfilesMatchModelTiersWithoutExceedingSafeLimits() {
        val flashLiteFree = GeminiQuotaProfile.forModel("gemini-3.5-flash-lite", freeTierMode = true)
        assertEquals("flash-lite", flashLiteFree.modelTier)
        assertEquals(3, flashLiteFree.batchSize)
        assertEquals(4_500L, flashLiteFree.initialMinStartIntervalMs)
        assertTrue(flashLiteFree.minIntervalFloorMs >= 3_500L)

        val flashFree = GeminiQuotaProfile.forModel("gemini-3.8-flash", freeTierMode = true)
        assertEquals("flash", flashFree.modelTier)
        assertEquals(2, flashFree.batchSize)
        assertEquals(5_000L, flashFree.initialMinStartIntervalMs)
        assertTrue(flashFree.minIntervalFloorMs >= 4_000L)

        val proFree = GeminiQuotaProfile.forModel("gemini-3-pro-preview", freeTierMode = true)
        assertEquals("pro", proFree.modelTier)
        assertEquals(1, proFree.batchSize)
        assertEquals(12_000L, proFree.initialMinStartIntervalMs)
        assertTrue(proFree.minIntervalFloorMs >= 8_000L)
    }

    @Test
    fun startToStartPacingWaitsZeroWhenInferenceExceedsIntervalAndExactRemainderWhenFast() = runBlocking {
        var fakeClock = 0L
        val waits = mutableListOf<Long>()
        val controller = AdaptiveBatchController(
            profile = GeminiQuotaProfile.forModel("gemini-3.8-flash", freeTierMode = true),
            clockMs = { fakeClock },
            delayFn = { ms ->
                waits += ms
                fakeClock += ms
            }
        )

        // First call starts immediately with zero wait.
        assertEquals(0L, controller.awaitNextSlot())

        // Slow Gemini inference (8.2s) > 5.0s RPM window -> ZERO wasted post-response sleep!
        fakeClock += 8_200L
        assertEquals(0L, controller.awaitNextSlot())

        // Fast Gemini inference (1.8s) < 5.0s RPM window -> waits exact 3.2s remainder.
        fakeClock += 1_800L
        assertEquals(3_200L, controller.awaitNextSlot())

        assertEquals(listOf(3_200L), waits)
        assertEquals(3_200L, controller.totalPacingWaitMs)
    }

    @Test
    fun aimdBacksOffOn429AndRecoversGraduallyWithoutDroppingBelowFloor() = runBlocking {
        val profile = GeminiQuotaProfile.forModel("gemini-3.8-flash", freeTierMode = true)
        val controller = AdaptiveBatchController(profile = profile, clockMs = { 0L }, delayFn = { })

        controller.onRateLimit429(retryDelayHintMs = null)
        assertEquals(7_500L, controller.currentIntervalMs)
        assertEquals(1, controller.rateLimit429Count)

        // Respects explicit server Retry-After if higher than multiplicative backoff.
        controller.onRateLimit429(retryDelayHintMs = 18_000L)
        assertEquals(18_000L, controller.currentIntervalMs)
        assertEquals(2, controller.rateLimit429Count)

        // Gradual recovery after 4 clean successes.
        repeat(4) { controller.onSuccess() }
        assertTrue(controller.currentIntervalMs < 18_000L)

        // Never drops below floor even after many successes.
        repeat(200) { controller.onSuccess() }
        assertEquals(profile.minIntervalFloorMs, controller.currentIntervalMs)
    }

    @Test
    fun parseFailuresStepDownBatchSizeToStopRepeatedFallbackWaste() {
        val controller = AdaptiveBatchController(
            profile = GeminiQuotaProfile.forModel("gemini-3.5-flash-lite", freeTierMode = true),
            clockMs = { 0L },
            delayFn = { }
        )
        assertEquals(3, controller.activeBatchSize)

        controller.onParseFailure(didSplitFallback = true)
        assertEquals(2, controller.activeBatchSize)
        assertEquals(1, controller.fallbackSplitCount)

        controller.onParseFailure(didSplitFallback = true)
        assertEquals(1, controller.activeBatchSize)
        assertEquals(2, controller.fallbackSplitCount)

        // Floors at 1.
        controller.onParseFailure(didSplitFallback = false)
        assertEquals(1, controller.activeBatchSize)
        assertEquals(2, controller.fallbackSplitCount)
    }

    @Test
    fun projectTagExtractionSupportsBackgroundReattachmentAndDeduplication() {
        val tag = DocumentProcessingWorker.projectTag("abc-123-def")
        val extracted = DocumentProcessingWorker.extractProjectIdFromTags(
            setOf(DocumentProcessingWorker.TAG, tag)
        )
        assertEquals("abc-123-def", extracted)
        assertNull(DocumentProcessingWorker.extractProjectIdFromTags(setOf(DocumentProcessingWorker.TAG)))
    }

    /**
     * Deterministic JVM simulation comparing the OLD fixed-sleep scheduler
     * (batch=2 + unconditional 4.5s post-response sleep) against the NEW
     * adaptive start-to-start scheduler on 50, 100, and 200-page documents.
     *
     * NOTE: These numbers are synthetic scheduler simulations, NOT live Gemini API measurements.
     */
    @Test
    fun simulationComparison50_100_200PagesConfirmsMajorEfficiencyGainWithoutRpmViolations() = runBlocking {
        data class ScenarioResult(
            val pages: Int,
            val oldTotalSec: Double,
            val oldPacingSec: Double,
            val oldRequests: Int,
            val newFlashTotalSec: Double,
            val newFlashPacingSec: Double,
            val newFlashRequests: Int,
            val newLiteTotalSec: Double,
            val newLitePacingSec: Double,
            val newLiteRequests: Int
        )

        val simulatedInferenceMs = 5_800L // typical multi-page structured JSON OCR call latency
        val oldFixedPostSleepMs = 4_500L
        val results = mutableListOf<ScenarioResult>()

        for (pages in listOf(50, 100, 200)) {
            // OLD: batchSize = 2, unconditional 4.5s sleep AFTER every request completes.
            val oldBatches = (pages + 1) / 2
            var oldTime = 0L
            var oldPacing = 0L
            for (i in 0 until oldBatches) {
                if (i > 0) {
                    oldTime += oldFixedPostSleepMs
                    oldPacing += oldFixedPostSleepMs
                }
                oldTime += simulatedInferenceMs
            }

            suspend fun simulateAdaptive(modelId: String): Triple<Long, Long, Int> {
                val profile = GeminiQuotaProfile.forModel(modelId, freeTierMode = true)
                var clock = 0L
                val ctrl = AdaptiveBatchController(
                    profile = profile,
                    clockMs = { clock },
                    delayFn = { wait -> clock += wait }
                )
                var remaining = pages
                var reqs = 0
                while (remaining > 0) {
                    val take = minOf(ctrl.activeBatchSize, remaining)
                    ctrl.awaitNextSlot()
                    clock += simulatedInferenceMs
                    ctrl.onSuccess()
                    reqs++
                    remaining -= take
                }
                return Triple(clock, ctrl.totalPacingWaitMs, reqs)
            }

            val (flashTime, flashPacing, flashReqs) = simulateAdaptive("gemini-3.8-flash")
            val (liteTime, litePacing, liteReqs) = simulateAdaptive("gemini-3.5-flash-lite")

            // Verify adaptive scheduler is strictly faster and uses zero/minimal wasted pacing wait.
            assertTrue(flashTime < oldTime)
            assertTrue(liteTime < flashTime)
            assertEquals(pages / 2 + pages % 2, flashReqs)
            assertTrue(liteReqs < flashReqs)
            assertEquals(0L, flashPacing)
            assertEquals(0L, litePacing)

            results += ScenarioResult(
                pages = pages,
                oldTotalSec = oldTime / 1000.0,
                oldPacingSec = oldPacing / 1000.0,
                oldRequests = oldBatches,
                newFlashTotalSec = flashTime / 1000.0,
                newFlashPacingSec = flashPacing / 1000.0,
                newFlashRequests = flashReqs,
                newLiteTotalSec = liteTime / 1000.0,
                newLitePacingSec = litePacing / 1000.0,
                newLiteRequests = liteReqs
            )
        }

        // Emit machine-readable simulation summary to test stdout for transparent reporting.
        for (r in results) {
            println(
                "BENCHMARK_SIM pages=${r.pages} " +
                    "old_sec=${"%.1f".format(r.oldTotalSec)} old_wait=${"%.1f".format(r.oldPacingSec)} old_req=${r.oldRequests} | " +
                    "flash_sec=${"%.1f".format(r.newFlashTotalSec)} flash_wait=${"%.1f".format(r.newFlashPacingSec)} flash_req=${r.newFlashRequests} | " +
                    "lite_sec=${"%.1f".format(r.newLiteTotalSec)} lite_wait=${"%.1f".format(r.newLitePacingSec)} lite_req=${r.newLiteRequests}"
            )
        }
    }

    @Test
    fun simulationFastInferenceStrictlyEnforcesMinimumStartToStartInterval() = runBlocking {
        val fastInferenceMs = 1_200L // faster than Free Tier RPM window
        val profile = GeminiQuotaProfile.forModel("gemini-3.8-flash", freeTierMode = true)
        var clock = 0L
        val starts = mutableListOf<Long>()
        val controller = AdaptiveBatchController(
            profile = profile,
            clockMs = { clock },
            delayFn = { wait -> clock += wait }
        )
        repeat(25) {
            controller.awaitNextSlot()
            starts += clock
            clock += fastInferenceMs
            controller.onSuccess()
        }
        // Every consecutive request start must be >= minIntervalFloorMs apart (never burst RPM!).
        for (i in 1 until starts.size) {
            val delta = starts[i] - starts[i - 1]
            assertTrue("Expected start-to-start delta >= ${profile.minIntervalFloorMs}ms, got ${delta}ms", delta >= profile.minIntervalFloorMs)
        }
    }
}
