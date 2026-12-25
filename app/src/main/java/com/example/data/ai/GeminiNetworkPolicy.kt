package com.example.data.ai

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.delay
import java.io.EOFException
import java.io.IOException
import java.io.InterruptedIOException
import java.net.ConnectException
import java.net.NoRouteToHostException
import java.net.SocketException
import java.net.SocketTimeoutException
import java.net.UnknownHostException
import javax.net.ssl.SSLException
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * Distinct connection and failure states so UI and retry logic never collapse
 * DNS loss, offline mode, 401/403 auth, 429 limits, and 5xx outages together.
 */
enum class GeminiConnectionState {
    ONLINE,
    OFFLINE,
    DNS_FAILED,
    TIMEOUT,
    RATE_LIMITED,
    QUOTA_EXHAUSTED,
    BILLING_REQUIRED,
    SERVER_ERROR,
    AUTH_OR_CONFIG_ERROR,
    LOCATION_DENIED,
    UNKNOWN_ERROR
}

data class ClassifiedGeminiError(
    val state: GeminiConnectionState,
    val userMessageAr: String,
    val isTemporary: Boolean,
    val retryable: Boolean,
    val shouldEvictPool: Boolean = false,
    val shouldPauseForNetwork: Boolean = false
)

/**
 * Marker exception carrying a pre-classified, secret-redacted Gemini failure
 * through Repository -> Worker -> Room -> UI without losing its exact cause.
 */
class GeminiClassifiedException(
    val classified: ClassifiedGeminiError,
    cause: Throwable? = null
) : IOException(classified.userMessageAr, cause)

/**
 * Centralized classification and Exponential Backoff + Jitter retry policy for
 * every Gemini API request (model catalog, preflight, OCR batches, and rewrites).
 */
internal object GeminiNetworkPolicy {

    const val DEFAULT_MAX_ATTEMPTS = 3
    const val DEFAULT_BASE_BACKOFF_MS = 1_500L
    const val DEFAULT_MAX_BACKOFF_MS = 30_000L

    fun classifyThrowable(error: Throwable, activeKey: String? = null): ClassifiedGeminiError {
        if (error is GeminiClassifiedException) return error.classified

        val root = generateSequence(error) { it.cause }
            .take(6)
            .toList()
        val combinedRaw = root.mapNotNull { it.message }.joinToString(" | ")
        val combined = GeminiApiErrorClassifier.redactSecrets(combinedRaw, activeKey)
        val lower = combined.lowercase()

        // 1. Check structured HTTP / domain messages carried inside IOException.
        if (lower.contains("أهلية الموقع") ||
            lower.contains("failed_precondition") ||
            lower.contains("user location is not supported")
        ) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.LOCATION_DENIED,
                userMessageAr = combined.ifBlank {
                    "رفضت Google الطلب بسبب قيد أهلية الموقع. أوقف VPN أو Proxy ثم استأنف المعالجة؛ الصفحات المكتملة محفوظة."
                },
                isTemporary = false,
                retryable = false
            )
        }
        if (lower.contains("غير مشمول في النسخة المجانية") || lower.contains("limit: 0")) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.BILLING_REQUIRED,
                userMessageAr = combined,
                isTemporary = false,
                retryable = false
            )
        }
        if (lower.contains("حصة gemini المجانية اليومية") ||
            lower.contains("تم بلوغ حصة gemini") ||
            lower.contains("daily quota")
        ) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.QUOTA_EXHAUSTED,
                userMessageAr = combined,
                isTemporary = true,
                retryable = false
            )
        }
        if (lower.contains("(401)") || lower.contains("(403)") || lower.contains("(404)") ||
            lower.contains("مفتاح gemini المجاني غير محفوظ") ||
            lower.contains("غير متاح لهذا المشروع") ||
            lower.contains("غير متاح لهذا المفتاح") ||
            lower.contains("invalid api key")
        ) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.AUTH_OR_CONFIG_ERROR,
                userMessageAr = combined.ifBlank {
                    "تحقق من صحة مفتاح Gemini المجاني والنموذج المختار داخل الإعدادات. الصفحات المكتملة محفوظة."
                },
                isTemporary = false,
                retryable = false
            )
        }
        if (lower.contains("طلبات gemini كثيرة") || lower.contains("http 429")) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.RATE_LIMITED,
                userMessageAr = combined.ifBlank {
                    "طلبات Gemini كثيرة مؤقتًا ضمن حد النسخة المجانية (RPM). سينتظر التطبيق ثم يستأنف دون فقدان الصفحات المكتملة."
                },
                isTemporary = true,
                retryable = true
            )
        }
        if (lower.contains("مشغولة أو غير متاحة مؤقتًا") ||
            lower.contains("http 500") || lower.contains("http 502") ||
            lower.contains("http 503") || lower.contains("http 504")
        ) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.SERVER_ERROR,
                userMessageAr = combined.ifBlank {
                    "خادم Gemini مشغول أو غير متاح مؤقتًا. الصفحات المكتملة محفوظة وسيُعاد الاتصال تلقائيًا."
                },
                isTemporary = true,
                retryable = true,
                shouldEvictPool = true
            )
        }

        // 2. DNS resolution failure (UnknownHostException / EAI_NODATA / No address associated).
        val isDnsFailure = root.any { it is UnknownHostException } ||
            lower.contains("unable to resolve host") ||
            lower.contains("no address associated with hostname") ||
            lower.contains("eai_nodata") ||
            lower.contains("تعذّر تحليل عنوان خادم google")
        if (isDnsFailure) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.DNS_FAILED,
                userMessageAr = "تعذّر الوصول إلى خادم Google بسبب فشل تحليل اسم النطاق (DNS). " +
                    "قد يكون السبب انقطاع الإنترنت أو إعداد Private DNS أو VPN أو مزوّد الشبكة. " +
                    "جميع الصفحات المكتملة محفوظة بأمان ويمكنك استئناف المتبقي عند استقرار الاتصال.",
                isTemporary = true,
                retryable = true,
                shouldEvictPool = true,
                shouldPauseForNetwork = true
            )
        }

        // 3. Offline / unreachable network.
        val isOffline = root.any { it is ConnectException || it is NoRouteToHostException } ||
            lower.contains("network is unreachable") ||
            lower.contains("no route to host") ||
            lower.contains("enetunreach") ||
            lower.contains("failed to connect") ||
            lower.contains("لا يوجد اتصال بالإنترنت")
        if (isOffline) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.OFFLINE,
                userMessageAr = "لا يوجد اتصال فعّال بالإنترنت حاليًا. توقفت الطلبات الجديدة مؤقتًا " +
                    "وجميع الصفحات المكتملة محفوظة بأمان على الجهاز. ستُستأنف المعالجة عند عودة الإنترنت.",
                isTemporary = true,
                retryable = true,
                shouldEvictPool = true,
                shouldPauseForNetwork = true
            )
        }

        // 4. Request / socket timeout.
        val isTimeout = root.any { it is SocketTimeoutException } ||
            (root.any { it is InterruptedIOException } && lower.contains("timeout")) ||
            lower.contains("timed out") ||
            lower.contains("انتهت مهلة")
        if (isTimeout) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.TIMEOUT,
                userMessageAr = "انتهت مهلة استجابة خادم Gemini. الشبكة بطيئة أو الخادم مزدحم حاليًا. " +
                    "الصفحات المكتملة محفوظة ولن يُعاد إرسالها.",
                isTemporary = true,
                retryable = true,
                shouldEvictPool = true
            )
        }

        // 5. Socket reset / TLS interruption / unexpected EOF mid-response.
        val isTransportReset = root.any {
            it is SocketException || it is EOFException || it is SSLException
        } || lower.contains("connection reset") ||
            lower.contains("connection shutdown") ||
            lower.contains("stream was reset")
        if (isTransportReset) {
            return ClassifiedGeminiError(
                state = GeminiConnectionState.SERVER_ERROR,
                userMessageAr = "انقطع الاتصال أثناء استقبال الرد من Gemini. " +
                    "الصفحات المكتملة محفوظة وسيُعاد الاتصال تلقائيًا بالصفحات المتبقية.",
                isTemporary = true,
                retryable = true,
                shouldEvictPool = true
            )
        }

        // 6. Fallback with secret redaction.
        val safeDetail = combined.take(260).ifBlank { "حدث خطأ غير متوقع أثناء الاتصال بـ Gemini." }
        return ClassifiedGeminiError(
            state = GeminiConnectionState.UNKNOWN_ERROR,
            userMessageAr = safeDetail,
            isTemporary = false,
            retryable = false
        )
    }

    /**
     * Exponential backoff with symmetric jitter so concurrent retries never
     * stampede Gemini after a brief network recovery.
     */
    fun computeBackoffMs(
        attempt: Int,
        baseDelayMs: Long = DEFAULT_BASE_BACKOFF_MS,
        maxDelayMs: Long = DEFAULT_MAX_BACKOFF_MS,
        jitterFraction: Double = 0.25,
        randomValue: Double = Math.random()
    ): Long {
        val exp = baseDelayMs * 2.0.pow(attempt.coerceAtLeast(0).toDouble())
        val capped = min(exp, maxDelayMs.toDouble())
        val clampedRand = randomValue.coerceIn(0.0, 1.0)
        val jitterOffset = (clampedRand * 2.0 - 1.0) * jitterFraction.coerceIn(0.0, 0.5)
        return (capped * (1.0 + jitterOffset)).roundToLong().coerceIn(250L, maxDelayMs)
    }

    /**
     * Unified retry runner: checks connectivity before each call, evicts dead pooled
     * sockets on DNS/socket/timeout failures, honors server Retry-After delays, and
     * never loops on 400/401/403/404/billing/daily-quota/location errors.
     */
    suspend fun <T> executeWithRetry(
        maxAttempts: Int = DEFAULT_MAX_ATTEMPTS,
        baseDelayMs: Long = DEFAULT_BASE_BACKOFF_MS,
        maxDelayMs: Long = DEFAULT_MAX_BACKOFF_MS,
        activeKey: String? = null,
        isNetworkAvailable: () -> Boolean = { true },
        onEvictConnections: () -> Unit = {},
        delayFn: suspend (Long) -> Unit = { delay(it) },
        onRetryAttempt: (ClassifiedGeminiError, Long) -> Unit = { _, _ -> },
        block: suspend (attempt: Int) -> T
    ): T {
        var lastError: GeminiClassifiedException? = null
        val attempts = maxAttempts.coerceAtLeast(1)

        for (attempt in 0 until attempts) {
            if (!isNetworkAvailable()) {
                val offline = ClassifiedGeminiError(
                    state = GeminiConnectionState.OFFLINE,
                    userMessageAr = "لا يوجد اتصال فعّال بالإنترنت حاليًا. توقفت الطلبات الجديدة مؤقتًا " +
                        "وجميع الصفحات المكتملة محفوظة بأمان على الجهاز. ستُستأنف المعالجة عند عودة الإنترنت.",
                    isTemporary = true,
                    retryable = true,
                    shouldEvictPool = true,
                    shouldPauseForNetwork = true
                )
                onEvictConnections()
                throw GeminiClassifiedException(offline)
            }

            try {
                return block(attempt)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                val serverRetryDelayMs = (error as? RetryHintException)?.retryDelayMs
                val classified = classifyThrowable(error, activeKey)
                val wrapped = GeminiClassifiedException(classified, error)
                lastError = wrapped

                if (classified.shouldEvictPool) {
                    onEvictConnections()
                }
                if (!classified.retryable || attempt == attempts - 1) {
                    throw wrapped
                }
                // If network dropped completely mid-attempt, stop immediately instead
                // of burning retry attempts while offline.
                if (classified.state == GeminiConnectionState.OFFLINE && !isNetworkAvailable()) {
                    throw wrapped
                }
                val waitMs = serverRetryDelayMs?.coerceIn(500L, 65_000L)
                    ?: computeBackoffMs(attempt, baseDelayMs, maxDelayMs)
                onRetryAttempt(classified, waitMs)
                delayFn(waitMs)
            }
        }
        throw lastError ?: GeminiClassifiedException(
            ClassifiedGeminiError(
                state = GeminiConnectionState.UNKNOWN_ERROR,
                userMessageAr = "تعذّر الاتصال بخدمة Gemini. الصفحات المكتملة محفوظة.",
                isTemporary = true,
                retryable = false
            )
        )
    }
}

/** Optional carrier for server-provided Retry-After / JSON retryDelay hints. */
internal class RetryHintException(
    val retryDelayMs: Long?,
    classified: ClassifiedGeminiError,
    cause: Throwable? = null
) : IOException(classified.userMessageAr, cause) {
    val classifiedError: ClassifiedGeminiError = classified
}
