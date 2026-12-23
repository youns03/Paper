package com.example.data.ai

import com.example.data.quality.QualityEngine
import com.example.domain.model.DocumentBlock
import com.example.domain.model.PageType
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult

/** Provider boundary for OCR/layout extraction and optional AI writing. */
interface DocumentAiRepository {
    val isLiveAiConnected: Boolean
    val statusNotice: String

    suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock>

    suspend fun rewriteText(request: RewriteRequest): RewriteResult
}

/**
 * Explicitly unconfigured provider used until the Android app is connected to the backend.
 * It never fabricates OCR text or AI suggestions.
 */
class UnconfiguredDocumentAiRepository : DocumentAiRepository {
    override val isLiveAiConnected: Boolean = false

    override val statusNotice: String =
        "لم يتم ربط مزود OCR أو AI بعد. لم تُنشأ نتائج نصية أو صياغات تجريبية."

    @Suppress("UNUSED_PARAMETER")
    override suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock> = emptyList()

    override suspend fun rewriteText(request: RewriteRequest): RewriteResult = RewriteResult(
        originalText = request.originalText,
        suggestedText = "",
        mode = request.mode,
        isPlaceholder = true,
        notice = statusNotice,
        safetyCheck = QualityEngine.checkSensitivePreservation(
            request.originalText,
            request.originalText,
            request.protectedTerms
        )
    )
}
