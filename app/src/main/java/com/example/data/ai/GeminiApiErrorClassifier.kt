package com.example.data.ai

/**
 * Converts Gemini Developer API error payloads into actionable UI messages.
 *
 * In particular, FAILED_PRECONDITION location denials are access/eligibility
 * failures, not malformed PDF/image payloads and not retryable transport errors.
 */
internal data class GeminiApiFailure(
    val message: String,
    val retryable: Boolean,
    val quotaExhausted: Boolean = false,
    val billingRequired: Boolean = false
)

internal object GeminiApiErrorClassifier {

    private val RETRY_DELAY_JSON_REGEX = Regex("\"retryDelay\"\\s*:\\s*\"([0-9]+(?:\\.[0-9]+)?)s\"", RegexOption.IGNORE_CASE)
    private val GOOGLE_KEY_REGEX = Regex("AIza[0-9A-Za-z_\\-]{20,}")
    private val KEY_QUERY_REGEX = Regex("([?&]key=)[^&\\s\"']+", RegexOption.IGNORE_CASE)
    private val KEY_HEADER_REGEX = Regex("(x-goog-api-key\\s*[:=]\\s*)[^\\s,;\"']+", RegexOption.IGNORE_CASE)
    private const val MAX_RETRY_DELAY_MS = 65_000L

    /**
     * Removes API keys or key-bearing query/header fragments from any message before
     * storing it in Room, showing it in UI, or passing it to logs.
     */
    fun redactSecrets(raw: String, activeKey: String? = null): String {
        var sanitized = raw
        val key = activeKey?.trim().orEmpty()
        if (key.length >= 8) {
            sanitized = sanitized.replace(key, "[REDACTED]")
        }
        sanitized = GOOGLE_KEY_REGEX.replace(sanitized, "[REDACTED_KEY]")
        sanitized = KEY_QUERY_REGEX.replace(sanitized, "$1[REDACTED]")
        sanitized = KEY_HEADER_REGEX.replace(sanitized, "$1[REDACTED]")
        return sanitized
    }

    /**
     * Parses Retry-After HTTP header or Google JSON error.details[].retryDelay (e.g. "42s")
     * into milliseconds, clamped so per-minute Free Tier windows clear before retrying.
     */
    fun parseRetryDelayMs(retryAfterHeader: String?, responseBody: String): Long? {
        val headerSeconds = retryAfterHeader?.trim()?.toDoubleOrNull()
        if (headerSeconds != null && headerSeconds > 0.0) {
            return (headerSeconds * 1000.0).toLong().coerceIn(1_000L, MAX_RETRY_DELAY_MS)
        }
        val jsonSeconds = RETRY_DELAY_JSON_REGEX.find(responseBody)
            ?.groupValues?.getOrNull(1)?.toDoubleOrNull()
        if (jsonSeconds != null && jsonSeconds > 0.0) {
            return (jsonSeconds * 1000.0).toLong().coerceIn(1_000L, MAX_RETRY_DELAY_MS)
        }
        return null
    }

    fun classify(httpStatus: Int, apiStatus: String, detail: String): GeminiApiFailure {
        val normalized = detail.lowercase()
        val isLocationDenied = apiStatus.equals("FAILED_PRECONDITION", ignoreCase = true) &&
            (
                normalized.contains("user location is not supported") ||
                    normalized.contains("location is not supported for the api use") ||
                    normalized.contains("region is not supported for the api use")
                )

        if (isLocationDenied) {
            return GeminiApiFailure(
                message = "رفضت Google Gemini API الطلب بسبب قيد أهلية الموقع (FAILED_PRECONDITION). " +
                    "هذا ليس خطأ في ملف PDF، ولا يعني وحده أن مفتاح API غير صالح. " +
                    "أوقف VPN أو Proxy أو Private Relay، وجرّب اتصالًا مباشرًا من بلد مدعوم. " +
                    "تحقق أيضًا من متطلبات حساب Google والعمر (18+) وقبول شروط الخدمة. " +
                    "إذا كنت في بلد مدعوم واستمر الرفض، فقد يكون عنوان IP مصنفًا جغرافيًا بصورة خاطئة؛ " +
                    "أبلغ Google عن مشكلة الموقع/عنوان IP. لم تُحذف الصفحات المكتملة؛ " +
                    "استأنف مرحلة OCR بعد حل قيد الوصول.",
                retryable = false
            )
        }

        val billingRequired = httpStatus == 429 && (
            normalized.contains("limit: 0") ||
                normalized.contains("limit\": 0") ||
                normalized.contains("limit\":0") ||
                normalized.contains("billing") ||
                (normalized.contains("free tier") && normalized.contains("not available"))
            )

        val dailyQuotaExhausted = httpStatus == 429 && !billingRequired && (
            normalized.contains("per day") ||
                normalized.contains("perday") ||
                normalized.contains("per_day") ||
                normalized.contains("daily") ||
                normalized.contains("rpd") ||
                (normalized.contains("quota") && normalized.contains("limit"))
            )

        val quotaExhausted = billingRequired || dailyQuotaExhausted

        val message = when (httpStatus) {
            400 -> if (apiStatus.equals("FAILED_PRECONDITION", ignoreCase = true)) {
                "رفض Gemini شرطًا مسبقًا للطلب. تحقق من إعدادات المشروع وإمكانية الوصول إلى النموذج. $detail".trim()
            } else {
                "رفض Gemini الطلب بسبب بيانات أو إعدادات غير مقبولة (400). تحقق من إعداد الطلب والنموذج. $detail".trim()
            }
            401 -> "لم يقبل Gemini مفتاح API (401). تحقق من المفتاح المجاني من Google AI Studio والمشروع المرتبط به. $detail".trim()
            403 -> "المفتاح وصل إلى Gemini، لكن المشروع أو الحساب لا يملك صلاحية هذا الاستخدام (403). تحقق من حالة المشروع وشروط الخدمة. $detail".trim()
            404 -> "النموذج المطلوب غير متاح لهذا المفتاح أو المشروع (404). اضغط «جلب النماذج المتاحة لمفتاحي» في الإعدادات واختر نموذجًا متاحًا. $detail".trim()
            429 -> when {
                billingRequired ->
                    "هذا النموذج غير مشمول في النسخة المجانية من Google AI Studio بدون فاتورة (limit: 0). " +
                        "لا حاجة لتفعيل الفوترة: افتح الإعدادات واضغط «جلب النماذج المتاحة لمفتاحي» واختر نموذج Flash أو Flash-Lite مجانيًا. " +
                        "الصفحات المكتملة محفوظة. $detail".trim()
                dailyQuotaExhausted ->
                    "تم بلوغ حصة Gemini المجانية اليومية (RPD). تتجدد الحصة يوميًا (منتصف الليل بتوقيت المحيط الهادئ)، " +
                        "ويمكنك بعدها استئناف المعالجة من آخر صفحة محفوظة أو تجربة نموذج Flash-Lite أخف. $detail".trim()
                else ->
                    "طلبات Gemini كثيرة مؤقتًا ضمن حد النسخة المجانية (RPM)؛ سينتظر التطبيق ثم يعيد المحاولة تلقائيًا دون فقدان الصفحات المكتملة. $detail".trim()
            }
            500, 502, 503, 504 ->
                "خدمة Gemini مشغولة أو غير متاحة مؤقتًا. سيحاول التطبيق مجددًا. $detail".trim()
            else -> "فشل طلب Gemini (HTTP $httpStatus). $detail".trim()
        }

        val retryable = when (httpStatus) {
            429 -> !quotaExhausted
            500, 502, 503, 504 -> true
            else -> false
        }
        return GeminiApiFailure(message, retryable, quotaExhausted, billingRequired)
    }
}
