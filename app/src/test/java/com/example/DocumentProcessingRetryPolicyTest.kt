package com.example

import com.example.data.worker.DocumentProcessingWorker
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class DocumentProcessingRetryPolicyTest {

    @Test
    fun localTemporaryUnavailableFailureIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "Local model runtime temporarily unavailable."
            )
        )
    }

    @Test
    fun sqliteBusyFailureIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "SQLite_BUSY: database is locked"
            )
        )
    }

    @Test
    fun localDiskIoFailureIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "disk I/O error while saving the current page checkpoint"
            )
        )
    }

    @Test
    fun interruptedLocalIoIsRetried() {
        assertTrue(
            DocumentProcessingWorker.isRetryableFailure(
                "Interrupted system call while reading a local page"
            )
        )
    }

    @Test
    fun missingOcrEngineIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "No OCR engine is available on this device."
            )
        )
    }

    @Test
    fun missingSourceFileIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "PDF source file is missing or empty."
            )
        )
    }

    @Test
    fun permissionFailureIsNotRetriedAutomatically() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "Permission denied while opening the source document."
            )
        )
    }

    @Test
    fun obsoleteBackendAndHttpFailuresAreNotRetried() {
        listOf(
            "HTTP 503 Service Unavailable",
            "HTTP 401 Authentication required",
            "Connection reset by peer",
            "Socket timeout while contacting server",
            "عنوان خادم Paper الذاتي غير مضاف أو غير صالح."
        ).forEach { message ->
            assertFalse(
                "Obsolete network/backend failure must not be retried: $message",
                DocumentProcessingWorker.isRetryableFailure(message)
            )
        }
    }

    @Test
    fun genericTimeoutIsNotTreatedAsLocalRetryableFailure() {
        assertFalse(
            DocumentProcessingWorker.isRetryableFailure(
                "Request timed out while waiting for remote server."
            )
        )
    }
}
