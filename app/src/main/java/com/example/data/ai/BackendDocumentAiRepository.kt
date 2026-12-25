package com.example.data.ai

import com.example.core.prefs.normalizeBackendBaseUrl
import com.example.data.quality.QualityEngine
import com.example.data.remote.BackendApiException
import com.example.data.remote.BackendMappers
import com.example.data.remote.PaperApiFactory
import com.example.data.remote.PaperApiService
import com.example.data.pdf.PdfProcessor
import com.example.data.remote.parseBackendErrorBody
import com.example.domain.model.DocumentBlock
import com.example.domain.model.PageType
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import okhttp3.MediaType.Companion.toMediaTypeOrNull
import okhttp3.MultipartBody
import okhttp3.RequestBody.Companion.asRequestBody
import retrofit2.HttpException
import java.io.File
import java.io.IOException
import java.net.ConnectException
import java.net.SocketTimeoutException
import java.net.UnknownHostException

/**
 * Progress callback emitted while a backend analysis job runs.
 *
 * @property stage backend stage string (e.g. `page:2/5`), kept verbatim.
 * @property progress normalized 0..1 job progress from the backend.
 */
data class BackendOcrProgress(
    val stage: String,
    val progress: Float
)

data class BackendConnectionResult(
    val success: Boolean,
    val message: String,
    val activeEngine: String? = null,
    val readyForScannedOcr: Boolean = false
)

/**
 * Real [DocumentAiRepository] backed by the Paper FastAPI service.
 *
 * Flow per document (not per page): upload the local file once, start the
 * analysis job, poll the job until it reaches a terminal state, then fetch
 * the structured result and convert it to domain blocks. The legacy
 * per-page [extractStructuredBlocks] entry point is served from the single
 * fetched structure, so the file is never uploaded repeatedly.
 *
 * Failure policy: every network/backend failure is surfaced as an explicit
 * Arabic, user-readable error. This provider never fabricates OCR text.
 *
 * Rewrite: the backend has no rewrite endpoint yet, so [rewriteText]
 * returns an honest "not available" placeholder result (same contract as
 * the unconfigured provider) instead of inventing suggestions.
 */
class BackendDocumentAiRepository(
    private val baseUrlProvider: () -> String,
    private val apiServiceProvider: (String) -> PaperApiService = { url -> PaperApiFactory.create(url) },
    private val apiTokenProvider: () -> String? = { null },
    private val pollIntervalMs: Long = 2_000L,
    private val maxPolls: Int = 1_800,
    private val authenticatedApiServiceProvider: (String, String) -> PaperApiService =
        { url, token -> PaperApiFactory.create(url, token) }
) : DocumentAiRepository {

    // Keep converted domain blocks, not a second full copy of wire DTO page payloads.
    @Volatile
    private var cachedPageBlocks: Map<Int, List<DocumentBlock>>? = null

    @Volatile
    private var cachedDetectedAppLanguages: List<String> = emptyList()

    @Volatile
    private var cachedSourcePath: String? = null

    override val isLiveAiConnected: Boolean
        get() = normalizeBackendBaseUrl(baseUrlProvider()) != null

    override val statusNotice: String =
        "متصل بخادم Paper الذاتي لاستخراج النص والتخطيط والجداول. إعادة الصياغة عبر الخادم غير مفعّلة بعد."

    private fun buildApi(
        candidateBaseUrl: String = baseUrlProvider(),
        candidateToken: String? = apiTokenProvider()
    ): PaperApiService = runCatching {
        if (candidateToken.isNullOrBlank()) apiServiceProvider(candidateBaseUrl)
        else authenticatedApiServiceProvider(candidateBaseUrl, candidateToken)
    }.getOrElse { error ->
        throw BackendApiException(
            httpCode = null,
            message = "تعذّر إنشاء اتصال بالخادم: ${error.message ?: "عنوان غير صالح"}",
            cause = error
        )
    }

    /**
     * Tests `/health`, authenticated `/v1/session`, and `/v1/engines` so Settings
     * reports honestly whether the self-hosted OCR engine is installed and ready.
     */
    suspend fun testConnection(
        candidateBaseUrl: String = baseUrlProvider(),
        candidateToken: String? = apiTokenProvider()
    ): BackendConnectionResult {
        return try {
            val api = buildApi(candidateBaseUrl, candidateToken)
            callApi("فحص جاهزية الخادم") { api.health() }
            callApi("التحقق من رمز الوصول") { api.session() }
            val engines = runCatching { api.getEngines() }.getOrNull()
            if (engines == null) {
                BackendConnectionResult(
                    success = true,
                    message = "تم الاتصال والمصادقة بنجاح (لم تتوفر تفاصيل محرك OCR)."
                )
            } else if (engines.readyForScannedOcr && !engines.activePrimary.isNullOrBlank()) {
                val hw = if (engines.gpuAvailable) "GPU" else "CPU"
                BackendConnectionResult(
                    success = true,
                    message = "متصل ومصادَق عليه • المحرك النشط: ${engines.activePrimary} ($hw)",
                    activeEngine = engines.activePrimary,
                    readyForScannedOcr = true
                )
            } else {
                BackendConnectionResult(
                    success = true,
                    message = "متصل ومصادَق عليه، لكن لا يوجد محرك OCR مُثبّت حاليًا على الخادم للصور الممسوحة (يدعم PDF الرقمي فقط).",
                    activeEngine = null,
                    readyForScannedOcr = false
                )
            }
        } catch (error: CancellationException) {
            throw error
        } catch (error: Exception) {
            BackendConnectionResult(
                success = false,
                message = error.message ?: "تعذّر الاتصال بخادم Paper."
            )
        }
    }

    /** Explicit user-initiated cancellation (never called automatically on disconnect/close). */
    suspend fun cancelServerJob(jobId: String): Boolean {
        if (jobId.isBlank()) return false
        return runCatching { buildApi().cancelJob(jobId); true }.getOrDefault(false)
    }

    /** Explicit user-initiated pause preserving all completed server page checkpoints. */
    suspend fun pauseServerJob(jobId: String): Boolean {
        if (jobId.isBlank()) return false
        return runCatching { buildApi().pauseJob(jobId); true }.getOrDefault(false)
    }

    /** Explicit user-initiated resume from persisted server checkpoints. */
    suspend fun resumeServerJob(jobId: String): Boolean {
        if (jobId.isBlank()) return false
        return runCatching { buildApi().resumeJob(jobId); true }.getOrDefault(false)
    }

    /**
     * Runs (or resumes) the upload -> analyze -> poll -> Schema v2 structure flow for [sourceFile].
     * When [existingDocumentId] and [existingJobId] are supplied, polling resumes directly without
     * re-uploading a large PDF.
     */
    suspend fun analyzeDocument(
        sourceFile: File,
        selectedLanguages: List<String>,
        enhancedPageFiles: Map<Int, File> = emptyMap(),
        existingDocumentId: String? = null,
        existingJobId: String? = null,
        onJobCreated: suspend (documentId: String, jobId: String) -> Unit = { _, _ -> },
        onProgress: (BackendOcrProgress) -> Unit = {}
    ): Map<Int, List<DocumentBlock>> {
        val api = buildApi()
        val languagesParam = selectedLanguages
            .map { toBackendLanguageCode(it) }
            .filterNotNull()
            .distinct()
            .joinToString(",")
            .ifBlank { "ara" }

        val documentId: String
        var job = if (!existingDocumentId.isNullOrBlank() && !existingJobId.isNullOrBlank()) {
            documentId = existingDocumentId
            val current = callApi("استئناف متابعة المهمة على الخادم") { api.getJob(existingJobId) }
            when (current.status) {
                "paused", "cancelled" -> callApi("استئناف التحليل على الخادم") { api.resumeJob(existingJobId) }
                "failed" -> callApi("إعادة تشغيل الصفحات المتبقية على الخادم") {
                    api.retryJob(existingJobId, languagesParam)
                }
                else -> current
            }
        } else {
            if (!sourceFile.exists() || sourceFile.length() == 0L) {
                throw BackendApiException(
                    httpCode = null,
                    message = "الملف المحلي غير موجود أو فارغ، ولا يمكن رفعه إلى الخادم."
                )
            }
            if (sourceFile.length() > PdfProcessor.MAX_SOURCE_FILE_BYTES) {
                throw BackendApiException(
                    httpCode = 413,
                    message = "حجم ملف PDF يتجاوز الحد المدعوم وهو 250 MiB."
                )
            }
            val mediaType = sourceFile.name.substringAfterLast('.', "").lowercase()
                .let { mimeForExtension(it) }
            val part = MultipartBody.Part.createFormData(
                "file",
                sourceFile.name,
                sourceFile.asRequestBody(mediaType.toMediaTypeOrNull())
            )
            val enhancedTotalBytes = enhancedPageFiles.values
                .filter { it.isFile }
                .sumOf { it.length() }
            if (enhancedTotalBytes > PdfProcessor.MAX_ENHANCED_UPLOAD_BYTES) {
                throw BackendApiException(
                    httpCode = 413,
                    message = "إجمالي صور الصفحات المحسّنة يتجاوز الحد المدعوم وهو 250 MiB."
                )
            }
            val enhancedParts = enhancedPageFiles.toSortedMap().mapNotNull { (pageIndex, imageFile) ->
                if (pageIndex < 0 || !imageFile.isFile || imageFile.length() == 0L) {
                    null
                } else {
                    val extension = imageFile.extension.lowercase().takeIf {
                        it in setOf("png", "jpg", "jpeg")
                    } ?: "png"
                    val imgMediaType = if (extension == "png") "image/png" else "image/jpeg"
                    MultipartBody.Part.createFormData(
                        "enhanced_pages",
                        "page_$pageIndex.$extension",
                        imageFile.asRequestBody(imgMediaType.toMediaTypeOrNull())
                    )
                }
            }
            val uploaded = callApi("رفع الملف وصور الصفحات المحسّنة إلى الخادم") {
                api.uploadDocument(part, enhancedParts)
            }
            if (uploaded.id.isBlank()) {
                throw BackendApiException(null, "رفض الخادم الملف: لم يُرجع معرّف مستند صالحاً.")
            }
            documentId = uploaded.id
            callApi("بدء تحليل المستند على الخادم") {
                api.analyzeDocument(documentId, languagesParam)
            }
        }
        cachedSourcePath = sourceFile.absolutePath
        onJobCreated(documentId, job.id)
        onProgress(BackendOcrProgress(job.stage, job.progress.coerceIn(0f, 1f)))

        var polls = 0
        while (!job.isTerminal) {
            // NOTE: When Android closes/backgrounds the app or loses connectivity,
            // CancellationException propagates WITHOUT cancelling the server job.
            // Server-side processing must continue independently and resume on reconnect.
            currentCoroutineContext().ensureActive()
            if (polls >= maxPolls) {
                throw BackendApiException(
                    httpCode = null,
                    message = "انتهت مهلة انتظار اكتمال التحليل على الخادم. سيواصل الخادم العمل ويمكنك الاستئناف لاحقاً."
                )
            }
            delay(pollIntervalMs)
            polls++
            job = callApi("متابعة تقدّم التحليل على الخادم") { api.getJob(job.id) }
            onProgress(BackendOcrProgress(job.stage, job.progress.coerceIn(0f, 1f)))
        }

        if (job.isFailed) {
            throw BackendApiException(
                httpCode = null,
                message = job.error?.takeIf { it.isNotBlank() }
                    ?: "فشل تحليل المستند على الخادم دون تفاصيل إضافية."
            )
        }
        if (job.status == "cancelled") {
            throw BackendApiException(null, "أُلغيت معالجة المستند بناءً على طلب المستخدم.")
        }

        val structure = job.result
            ?: callApi("جلب فهرس المستند من الخادم") { api.getStructureManifest(documentId, schema = "2") }

        // Long PDFs keep page payloads on the backend. Fetch Schema v2 page-by-page
        // so elements, merged table cells, provenance, and unknown_region warnings survive.
        val resultBlocks = linkedMapOf<Int, List<DocumentBlock>>()
        val detectedLanguages = linkedSetOf<String>()
        if (structure.pagesPaged || (structure.pages.isEmpty() && structure.pageCount > 0)) {
            for (pageIndex in 0 until structure.pageCount) {
                currentCoroutineContext().ensureActive()
                val page = callApi("جلب الصفحة ${pageIndex + 1} من ${structure.pageCount}") {
                    api.getStructurePage(documentId, pageIndex, schema = "2")
                }
                resultBlocks[page.pageIndex] = BackendMappers.toDocumentBlocks(page)
                detectedLanguages += BackendMappers.detectedAppLanguages(listOf(page))
                onProgress(
                    BackendOcrProgress(
                        stage = "download_page:${pageIndex + 1}/${structure.pageCount}",
                        progress = (pageIndex + 1).toFloat() / structure.pageCount.coerceAtLeast(1)
                    )
                )
            }
        } else {
            structure.pages.forEach { page ->
                resultBlocks[page.pageIndex] = BackendMappers.toDocumentBlocks(page)
                detectedLanguages += BackendMappers.detectedAppLanguages(listOf(page))
            }
        }
        cachedPageBlocks = resultBlocks
        cachedDetectedAppLanguages = detectedLanguages.toList()
        return resultBlocks
    }

    /** Detected app language codes (`ar`/`fr`/`en`) from the last fetched structure. */
    fun lastDetectedAppLanguages(): List<String> = cachedDetectedAppLanguages

    override suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock> {
        // The pipeline calls analyzeDocument(...) before this legacy entry
        // point, so the structure is already cached. If it is not (direct
        // callers/tests), return an empty list rather than uploading again.
        return cachedPageBlocks?.get(pageIndex) ?: emptyList()
    }

    override suspend fun rewriteText(request: RewriteRequest): RewriteResult = RewriteResult(
        originalText = request.originalText,
        suggestedText = "",
        mode = request.mode,
        isPlaceholder = true,
        notice = "إعادة الصياغة عبر خادم Paper غير مفعّلة بعد. النص الأصلي لم يتغير.",
        safetyCheck = QualityEngine.checkSensitivePreservation(
            request.originalText,
            request.originalText,
            request.protectedTerms
        )
    )

    private fun mimeForExtension(extension: String): String = when (extension) {
        "pdf" -> "application/pdf"
        "png" -> "image/png"
        "jpg", "jpeg" -> "image/jpeg"
        "tif", "tiff" -> "image/tiff"
        else -> "application/octet-stream"
    }

    private fun toBackendLanguageCode(appLanguage: String): String? =
        when (appLanguage.lowercase()) {
            "ar", "ara" -> "ara"
            "fr", "fra" -> "fra"
            "en", "eng" -> "eng"
            else -> null
        }

    private suspend fun <T> callApi(step: String, block: suspend () -> T): T {
        try {
            return block()
        } catch (cancellation: CancellationException) {
            throw cancellation
        } catch (http: HttpException) {
            val detail = runCatching { http.response()?.errorBody()?.string() }
                .getOrNull()
                .let { parseBackendErrorBody(it) }
            throw BackendApiException(
                httpCode = http.code(),
                message = detail ?: "$step: فشل طلب الخادم (HTTP ${http.code()}).",
                cause = http
            )
        } catch (connect: ConnectException) {
            throw BackendApiException(
                httpCode = null,
                message = "تعذّر الاتصال بخادم Paper. تحقق من عنوان الخادم في الإعدادات ومن تشغيل الخدمة.",
                cause = connect
            )
        } catch (timeout: SocketTimeoutException) {
            throw BackendApiException(
                httpCode = null,
                message = "انتهت مهلة الاتصال بخادم Paper أثناء $step. تحقق من الشبكة وحجم الملف.",
                cause = timeout
            )
        } catch (unknownHost: UnknownHostException) {
            throw BackendApiException(
                httpCode = null,
                message = "عنوان خادم Paper غير معروف. تحقق من عنوان الخادم في الإعدادات.",
                cause = unknownHost
            )
        } catch (io: IOException) {
            throw BackendApiException(
                httpCode = null,
                message = "حدث خطأ شبكي أثناء $step. تحقق من الاتصال ثم أعد المحاولة.",
                cause = io
            )
        }
    }
}
