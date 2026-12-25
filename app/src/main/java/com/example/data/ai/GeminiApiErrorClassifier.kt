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
    val quotaExhausted: Boolean = false
)

internal object GeminiApiErrorClassifier {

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

        val quotaExhausted = httpStatus == 429 && (
            normalized.contains("per day") ||
                normalized.contains("daily") ||
                (normalized.contains("quota") && normalized.contains("limit"))
            )

        val message = when (httpStatus) {
            400 -> if (apiStatus.equals("FAILED_PRECONDITION", ignoreCase = true)) {
                "رفض Gemini شرطًا مسبقًا للطلب. تحقق من إعدادات المشروع وإمكانية الوصول إلى النموذج. $detail".trim()
            } else {
                "رفض Gemini الطلب بسبب بيانات أو إعدادات غير مقبولة (400). تحقق من إعداد الطلب والنموذج. $detail".trim()
            }
            401 -> "لم يقبل Gemini مفتاح API (401). تحقق من المفتاح والمشروع المرتبط به. $detail".trim()
            403 -> "المفتاح وصل إلى Gemini، لكن المشروع أو الحساب لا يملك صلاحية هذا الاستخدام (403). تحقق من حالة المشروع وشروط الخدمة. $detail".trim()
            404 -> "النموذج المطلوب غير متاح لهذا المفتاح أو المشروع (404). تحقق من معرّف النموذج. $detail".trim()
            429 -> if (quotaExhausted) {
                "تم بلوغ حصة Gemini اليومية. انتظر تجددها ثم استأنف من آخر صفحة محفوظة. $detail".trim()
            } else {
                "طلبات Gemini كثيرة حاليًا؛ سيحاول التطبيق مجددًا وفق سياسة الانتظار. $detail".trim()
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
        return GeminiApiFailure(message, retryable, quotaExhausted)
    }
}
