package com.example

import com.example.data.worker.DocumentProcessingWorker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentProcessingRetryPolicyTest {

    @Test
    fun networkTimeoutIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "انتهت مهلة الاتصال بـ Gemini. أعد المحاولة عند استقرار الشبكة."
            )
        )
    }

    @Test
    fun temporaryServiceOutageIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "خدمة Gemini مشغولة أو غير متاحة مؤقتًا. أعد المحاولة لاحقًا."
            )
        )
    }

    @Test
    fun shortRateLimitIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "طلبات Gemini كثيرة حاليًا. سيحاول التطبيق مجددًا."
            )
        )
    }

    @Test
    fun dailyQuotaExhaustionIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "تم بلوغ حصة Gemini. انتظر تجددها ثم استأنف."
            )
        )
    }

    @Test
    fun invalidApiKeyIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "مفتاح Gemini غير صالح أو لا يملك صلاحية استخدام النموذج."
            )
        )
    }


    @Test
    fun locationEligibilityFailureIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "رفضت Google Gemini API الطلب بسبب قيد أهلية الموقع (FAILED_PRECONDITION)."
            )
        )
    }

    @Test
    fun unsupportedModelIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "النموذج المطلوب غير متاح لهذا المفتاح أو المشروع."
            )
        )
    }
}
