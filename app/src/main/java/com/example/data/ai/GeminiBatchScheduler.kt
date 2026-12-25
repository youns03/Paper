package com.example.data.ai

import kotlinx.coroutines.delay
import kotlin.math.max
import kotlin.math.roundToLong

/**
 * Quota-aware model pacing profile for Gemini Developer API.
 *
 * Enforces start-to-start spacing (RPM measures request starts per minute, not
 * idle pauses after a slow response finishes) so long documents finish faster
 * while avoiding burst 429 errors and unnecessary RPD exhaustion.
 */
data class GeminiQuotaProfile(
    val modelTier: String,
    val batchSize: Int,
    val initialMinStartIntervalMs: Long,
    val minIntervalFloorMs: Long,
    val maxIntervalCeilingMs: Long,
    val freeTierMode: Boolean
) {
    companion object {
        fun forModel(modelId: String, freeTierMode: Boolean): GeminiQuotaProfile {
            val normalized = modelId.trim().lowercase()
            return when {
                normalized.contains("flash-lite") -> GeminiQuotaProfile(
                    modelTier = "flash-lite",
                    batchSize = 3,
                    initialMinStartIntervalMs = if (freeTierMode) 4_500L else 1_200L,
                    minIntervalFloorMs = if (freeTierMode) 3_500L else 600L,
                    maxIntervalCeilingMs = 30_000L,
                    freeTierMode = freeTierMode
                )
                normalized.contains("flash") -> GeminiQuotaProfile(
                    modelTier = "flash",
                    batchSize = 2,
                    initialMinStartIntervalMs = if (freeTierMode) 5_000L else 1_500L,
                    minIntervalFloorMs = if (freeTierMode) 4_000L else 800L,
                    maxIntervalCeilingMs = 35_000L,
                    freeTierMode = freeTierMode
                )
                else -> GeminiQuotaProfile(
                    modelTier = "pro",
                    batchSize = 1,
                    initialMinStartIntervalMs = if (freeTierMode) 12_000L else 3_000L,
                    minIntervalFloorMs = if (freeTierMode) 8_000L else 1_500L,
                    maxIntervalCeilingMs = 60_000L,
                    freeTierMode = freeTierMode
                )
            }
        }
    }
}

/**
 * Pure Kotlin telemetry snapshot emitted during and after Gemini OCR processing.
 */
data class GeminiOcrMetrics(
    val modelId: String = "",
    val isFreeTierPacing: Boolean = true,
    val activeBatchSize: Int = 0,
    val imageEncodeMs: Long = 0L,
    val geminiWaitMs: Long = 0L,
    val pacingWaitMs: Long = 0L,
    val apiRequestsUsed: Int = 0,
    val retryCount: Int = 0,
    val rateLimit429Count: Int = 0,
    val fallbackSplitCount: Int = 0,
    val geminiPagesCompleted: Int = 0
)

/**
 * Adaptive start-to-start AIMD batch scheduler.
 *
 * - Enforces minimum start-to-start interval between Gemini calls (0ms extra wait when
 *   the previous inference already took longer than the quota window).
 * - Multiplies interval by 1.5x (or respects Retry-After) on temporary 429 RPM signals.
 * - Gradually relaxes interval by 10% after 4 consecutive clean successes (never below floor).
 * - Reduces active batch size by 1 on repeated JSON/partial-page failures to prevent
 *   wasting fallback requests on dense or complex documents.
 */
class AdaptiveBatchController(
    val profile: GeminiQuotaProfile,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val delayFn: suspend (Long) -> Unit = { delay(it) }
) {
    var currentIntervalMs: Long = profile.initialMinStartIntervalMs
        private set
    var activeBatchSize: Int = profile.batchSize.coerceAtLeast(1)
        private set
    var totalPacingWaitMs: Long = 0L
        private set
    var rateLimit429Count: Int = 0
        private set
    var fallbackSplitCount: Int = 0
        private set

    private var lastRequestStartMs: Long? = null
    private var consecutiveCleanSuccesses: Int = 0
    private var consecutiveParseFailures: Int = 0

    /**
     * Waits only the remaining time required to satisfy start-to-start spacing since
     * the previous request began. Returns the actual delay applied in milliseconds.
     */
    suspend fun awaitNextSlot(): Long {
        val now = clockMs()
        val previous = lastRequestStartMs
        val waitMs = if (previous == null) {
            0L
        } else {
            val elapsed = (now - previous).coerceAtLeast(0L)
            (currentIntervalMs - elapsed).coerceAtLeast(0L)
        }
        if (waitMs > 0L) {
            delayFn(waitMs)
            totalPacingWaitMs += waitMs
        }
        lastRequestStartMs = clockMs()
        return waitMs
    }

    fun onSuccess() {
        consecutiveParseFailures = 0
        consecutiveCleanSuccesses++
        if (consecutiveCleanSuccesses >= RECOVERY_SUCCESS_THRESHOLD &&
            currentIntervalMs > profile.minIntervalFloorMs
        ) {
            val reduced = (currentIntervalMs * 0.90).roundToLong()
            currentIntervalMs = max(profile.minIntervalFloorMs, reduced)
            consecutiveCleanSuccesses = 0
        }
    }

    fun onRateLimit429(retryDelayHintMs: Long? = null) {
        rateLimit429Count++
        consecutiveCleanSuccesses = 0
        val backedOff = (currentIntervalMs * 1.5).roundToLong()
        val withHint = max(backedOff, retryDelayHintMs?.coerceAtLeast(0L) ?: 0L)
        currentIntervalMs = withHint.coerceIn(profile.minIntervalFloorMs, profile.maxIntervalCeilingMs)
    }

    fun onTransientError() {
        consecutiveCleanSuccesses = 0
        val nudged = (currentIntervalMs * 1.25).roundToLong()
        currentIntervalMs = nudged.coerceIn(profile.minIntervalFloorMs, profile.maxIntervalCeilingMs)
    }

    fun onParseFailure(didSplitFallback: Boolean = false) {
        consecutiveParseFailures++
        if (didSplitFallback) fallbackSplitCount++
        consecutiveCleanSuccesses = 0
        if (activeBatchSize > 1) {
            activeBatchSize = (activeBatchSize - 1).coerceAtLeast(1)
        }
    }

    fun recordFallbackSplit() {
        fallbackSplitCount++
    }

    companion object {
        const val RECOVERY_SUCCESS_THRESHOLD = 4
    }
}
