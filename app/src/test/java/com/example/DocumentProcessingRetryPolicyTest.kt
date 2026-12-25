package com.example

import com.example.data.worker.DocumentProcessingWorker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentProcessingRetryPolicyTest {

    @Test
    fun backendTimeoutIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "انتهت مهلة انتظار اكتمال التحليل على الخادم."
            )
        )
    }

    @Test
    fun backendTemporaryOutageIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "توقف الاتصال بخادم Paper. المهمة محفوظة ويمكن استئناف المتابعة."
            )
        )
    }

    @Test
    fun server503IsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "HTTP 503 Service Unavailable"
            )
        )
    }

    @Test
    fun connectionResetIsRetriedFromSavedCheckpoint() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "Connection reset by peer"
            )
        )
    }

    @Test
    fun missingBackendUrlIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "عنوان خادم Paper الذاتي غير مضاف أو غير صالح."
            )
        )
    }

    @Test
    fun unauthorizedBackendTokenIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "HTTP 401 Authentication required: تحقق من رمز الوصول PAPER_API_TOKEN."
            )
        )
    }

    @Test
    fun httpsRequiredErrorIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "يرجى إدخال عنوان HTTPS صالح لخادم Paper."
            )
        )
    }

    @Test
    fun missingOcrEngineIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "No OCR engine is available on the self-hosted server."
            )
        )
    }

    @Test
    fun payloadTooLargeIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "HTTP 413 File exceeds the configured upload limit."
            )
        )
    }
}
