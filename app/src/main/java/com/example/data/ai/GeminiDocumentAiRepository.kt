package com.example.data.ai

import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.Base64
import com.example.data.quality.QualityEngine
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockStyle
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.PageType
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult
import com.example.domain.model.TableData
import com.example.domain.model.TextDirection
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.io.IOException

data class GeminiConnectionResult(
    val success: Boolean,
    val message: String,
    val state: GeminiConnectionState = if (success) GeminiConnectionState.ONLINE else GeminiConnectionState.UNKNOWN_ERROR
)

/**
 * Direct Android client for Gemini Developer API (official Google AI Studio Free Tier,
 * no billing required).
 *
 * All network requests flow through one centralized transport ([executeJsonRequest]) backed by:
 * - Shared [GeminiHttpClient] (single OkHttp connection pool + resilient DNS/DoH fallback).
 * - [GeminiNetworkPolicy.executeWithRetry] (offline guard, Exponential Backoff + Jitter,
 *   Retry-After / JSON retryDelay compliance, pool eviction on DNS/socket/timeout failures).
 * - Strict error separation (DNS, Offline, Timeout, 429 RPM, Daily RPD, limit:0, 401/403, 5xx).
 * - Secret redaction so API keys never leak into error messages, Room, or logs.
 * - Per-page checkpointing and strict idempotency so completed pages are never re-sent.
 */
class GeminiDocumentAiRepository(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String = { DEFAULT_MODEL },
    private val freeTierModeProvider: () -> Boolean = { true },
    private val httpClient: OkHttpClient = GeminiHttpClient.client,
    private val baseUrl: String = DEFAULT_BASE_URL,
    private val isNetworkAvailable: () -> Boolean = { true },
    private val onEvictConnections: () -> Unit = GeminiHttpClient::evictIdleConnections,
    private val retryDelayFn: suspend (Long) -> Unit = { delay(it) },
    private val batchDelayFn: suspend (Long) -> Unit = { delay(it) },
    private val imageEncoder: (DocumentPage) -> String = ::encodePageImageBase64,
    private val clockMs: () -> Long = { System.currentTimeMillis() },
    private val quotaProfileOverride: GeminiQuotaProfile? = null
) : DocumentAiRepository {

    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        val SUPPORTED_MODELS: List<String> = listOf(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3-flash-preview"
        )
        const val DEFAULT_BASE_URL = "https://generativelanguage.googleapis.com"
        const val FREE_TIER_BATCH_DELAY_MS = 4_500L
        private const val API_REVISION = "2026-05-20"
        private const val MAX_ATTEMPTS = 3
        private const val MAX_IMAGE_EDGE = 2200
        private const val DIRECT_JPEG_MAX_BYTES = 2_621_440L // 2.5 MiB

        /**
         * Fast-path Base64 encoder: when the page file is already a JPEG within
         * [MAX_IMAGE_EDGE] and [DIRECT_JPEG_MAX_BYTES], stream bytes directly to Base64
         * with zero Bitmap decode, resize, or re-compression overhead. Legacy `.png`
         * and oversized images fall back cleanly to resize + JPEG Q88 encoding.
         */
        private fun encodePageImageBase64(page: DocumentPage): String {
            val path = sequenceOf(page.enhancedImagePath, page.originalImagePath)
                .filterNotNull()
                .firstOrNull { it.isNotBlank() && File(it).isFile }
                ?: throw IOException("صورة الصفحة ${page.pageIndex + 1} غير موجودة على الجهاز.")
            val file = File(path)
            val ext = file.extension.lowercase()
            if ((ext == "jpg" || ext == "jpeg") && file.length() in 1L..DIRECT_JPEG_MAX_BYTES) {
                val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                BitmapFactory.decodeFile(path, bounds)
                if (bounds.outWidth > 0 && bounds.outHeight > 0 &&
                    maxOf(bounds.outWidth, bounds.outHeight) <= MAX_IMAGE_EDGE
                ) {
                    return Base64.encodeToString(file.readBytes(), Base64.NO_WRAP)
                }
            }

            val bitmap = BitmapFactory.decodeFile(path)
                ?: throw IOException("تعذّر فتح صورة الصفحة: ${file.name}")
            val resized: Bitmap = if (maxOf(bitmap.width, bitmap.height) > MAX_IMAGE_EDGE) {
                val scale = MAX_IMAGE_EDGE.toFloat() / maxOf(bitmap.width, bitmap.height)
                val scaled = Bitmap.createScaledBitmap(
                    bitmap,
                    (bitmap.width * scale).toInt().coerceAtLeast(1),
                    (bitmap.height * scale).toInt().coerceAtLeast(1),
                    true
                )
                bitmap.recycle()
                scaled
            } else {
                bitmap
            }
            return try {
                val stream = ByteArrayOutputStream()
                if (!resized.compress(Bitmap.CompressFormat.JPEG, 88, stream)) {
                    throw IOException("تعذّر ضغط صورة الصفحة.")
                }
                Base64.encodeToString(stream.toByteArray(), Base64.NO_WRAP)
            } finally {
                resized.recycle()
            }
        }
    }

    // Serializes requests on this repository instance to prevent duplicate concurrent
    // preflight/batch calls against Free Tier RPM limits.
    private val requestMutex = Mutex()

    private fun interactionsUrl(): String = "${baseUrl.trimEnd('/')}/v1beta/interactions"
    private fun modelsUrl(): String = "${baseUrl.trimEnd('/')}/v1beta/models?pageSize=1000"

    private fun activeModel(overrideModel: String? = null): String =
        (overrideModel ?: modelProvider()).trim().removePrefix("models/").ifBlank { DEFAULT_MODEL }

    override val isLiveAiConnected: Boolean get() = apiKeyProvider().isNotBlank()
    override val statusNotice: String
        get() = if (isLiveAiConnected) {
            "النسخة المجانية الرسمية من Google AI Studio مفعّلة بمفتاح محفوظ على جهازك (${activeModel()})."
        } else {
            "أضف مفتاح Gemini المجاني من Google AI Studio (بدون فاتورة) في الإعدادات لتفعيل OCR وإعادة الصياغة."
        }

    suspend fun testConnection(candidateKey: String, candidateModel: String? = null): GeminiConnectionResult {
        val key = candidateKey.trim()
        val model = activeModel(candidateModel)
        if (key.isBlank()) {
            return GeminiConnectionResult(false, "أدخل مفتاح Gemini المجاني أولاً.", GeminiConnectionState.AUTH_OR_CONFIG_ERROR)
        }
        return try {
            verifyApiReady(key, model)
            GeminiConnectionResult(
                true,
                "نجح الاختبار الكامل: الاتصال بـ Google مستقر، والمفتاح مقبول، والنموذج $model متاح ويعمل.",
                GeminiConnectionState.ONLINE
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val classified = GeminiNetworkPolicy.classifyThrowable(error, key)
            GeminiConnectionResult(false, classified.userMessageAr, classified.state)
        }
    }

    /**
     * Zero-quota model discovery for the user's Google AI Studio key.
     * Prioritizes Flash-Lite and Flash models suitable for the Free Tier (no billing).
     */
    suspend fun loadAvailableModels(candidateKey: String): Result<List<String>> {
        val key = candidateKey.trim()
        if (key.isBlank()) return Result.failure(IOException("أدخل مفتاح Gemini المجاني أولاً."))
        return try {
            val all = fetchAvailableModels(key)
            val excluded = listOf("embedding", "imagen", "veo", "tts", "aqa", "whisper", "audio", "robotics", "computer-use")
            val filtered = all
                .filter { id -> id.startsWith("gemini", ignoreCase = true) }
                .filterNot { id -> excluded.any { tag -> id.contains(tag, ignoreCase = true) } }
                .sortedWith(
                    compareBy<String>(
                        { id ->
                            when {
                                id.contains("flash-lite", ignoreCase = true) -> 0
                                id.contains("flash", ignoreCase = true) -> 1
                                id.contains("pro", ignoreCase = true) -> 2
                                else -> 3
                            }
                        },
                        { it }
                    )
                )
            if (filtered.isEmpty()) {
                Result.failure(IOException("لم تُرجع قائمة النماذج أي نموذج Gemini متاح لهذا المفتاح."))
            } else {
                Result.success(filtered)
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            val classified = GeminiNetworkPolicy.classifyThrowable(error, key)
            Result.failure(GeminiClassifiedException(classified, error))
        }
    }

    /**
     * Processes ONLY pages where `ocrCompleted == false`.
     * Uses an adaptive start-to-start quota scheduler, overlaps local Base64 encoding of
     * the next batch while the current request runs, checkpoints every completed page
     * immediately, and emits live [GeminiOcrMetrics] telemetry.
     */
    suspend fun analyzeDocument(
        pages: List<DocumentPage>,
        selectedLanguages: List<String>,
        onPageCompleted: suspend (DocumentPage, Int, Int) -> Unit,
        onPageFailed: suspend (Int, String) -> Unit = { _, _ -> },
        onMetricsUpdated: (GeminiOcrMetrics) -> Unit = {}
    ): List<DocumentPage> = coroutineScope {
        val key = apiKeyProvider().trim()
        if (key.isBlank()) {
            throw GeminiClassifiedException(
                ClassifiedGeminiError(
                    state = GeminiConnectionState.AUTH_OR_CONFIG_ERROR,
                    userMessageAr = "مفتاح Gemini المجاني غير محفوظ. افتح الإعدادات وأضف المفتاح من Google AI Studio.",
                    isTemporary = false,
                    retryable = false
                )
            )
        }
        val result = pages.toMutableList()
        val pendingQueue = ArrayDeque(pages.filterNot { it.ocrCompleted })
        var completed = pages.count { it.ocrCompleted }
        if (pendingQueue.isEmpty()) return@coroutineScope result

        val model = activeModel()
        val freeTierMode = freeTierModeProvider()
        val profile = quotaProfileOverride ?: GeminiQuotaProfile.forModel(model, freeTierMode)
        val scheduler = AdaptiveBatchController(
            profile = profile,
            clockMs = clockMs,
            delayFn = batchDelayFn
        )

        var encodeMs = 0L
        var geminiWaitMs = 0L
        var apiRequestsUsed = 0
        var retryCount = 0
        var geminiPagesCompleted = 0

        fun emitMetrics() {
            onMetricsUpdated(
                GeminiOcrMetrics(
                    modelId = model,
                    isFreeTierPacing = freeTierMode,
                    activeBatchSize = scheduler.activeBatchSize,
                    imageEncodeMs = encodeMs,
                    geminiWaitMs = geminiWaitMs,
                    pacingWaitMs = scheduler.totalPacingWaitMs,
                    apiRequestsUsed = apiRequestsUsed,
                    retryCount = retryCount,
                    rateLimit429Count = scheduler.rateLimit429Count,
                    fallbackSplitCount = scheduler.fallbackSplitCount,
                    geminiPagesCompleted = geminiPagesCompleted
                )
            )
        }

        val retryTracker: (ClassifiedGeminiError, Long) -> Unit = { err, waitMs ->
            retryCount++
            if (err.state == GeminiConnectionState.RATE_LIMITED) {
                scheduler.onRateLimit429(waitMs)
            } else {
                scheduler.onTransientError()
            }
            emitMetrics()
        }

        // Non-generative model catalog check (routed through the unified retry/DNS/offline layer)
        // so Free Tier daily quota (RPD) is reserved strictly for real document pages.
        verifyModelAvailable(key, model, retryTracker)
        apiRequestsUsed++
        emitMetrics()

        // Local encoding cache for the prefetched next batch so batch N+1 encodes on IO
        // while batch N waits on Gemini inference or pacing.
        val encodedCache = mutableMapOf<Int, String>()
        var prefetchJob: Deferred<Map<Int, Pair<String, Long>>>? = null

        fun schedulePrefetch(nextBatchSize: Int) {
            if (pendingQueue.isEmpty()) return
            val nextSlice = pendingQueue.take(nextBatchSize)
            if (nextSlice.isEmpty()) return
            prefetchJob = async(Dispatchers.IO) {
                val map = HashMap<Int, Pair<String, Long>>(nextSlice.size)
                for (page in nextSlice) {
                    val t0 = clockMs()
                    val encoded = imageEncoder(page)
                    map[page.pageIndex] = encoded to (clockMs() - t0).coerceAtLeast(0L)
                }
                map
            }
        }

        suspend fun encodeBatchWithCache(batch: List<DocumentPage>): Map<Int, String> {
            val out = LinkedHashMap<Int, String>(batch.size)
            val missing = mutableListOf<DocumentPage>()
            for (page in batch) {
                val cached = encodedCache.remove(page.pageIndex)
                if (cached != null) out[page.pageIndex] = cached else missing += page
            }
            if (missing.isNotEmpty()) {
                for (page in missing) {
                    val t0 = clockMs()
                    out[page.pageIndex] = withContext(Dispatchers.IO) { imageEncoder(page) }
                    encodeMs += (clockMs() - t0).coerceAtLeast(0L)
                }
            }
            return out
        }

        suspend fun executeSingleRequest(
            single: DocumentPage,
            cachedEncoded: String?
        ): Map<Int, List<DocumentBlock>> {
            val encoded = cachedEncoded ?: run {
                val t0 = clockMs()
                val value = withContext(Dispatchers.IO) { imageEncoder(single) }
                encodeMs += (clockMs() - t0).coerceAtLeast(0L)
                value
            }
            scheduler.awaitNextSlot()
            val tReq = clockMs()
            return try {
                apiRequestsUsed++
                val parsed = requestBatchEncoded(
                    key = key,
                    model = model,
                    batch = listOf(single),
                    encodedImages = mapOf(single.pageIndex to encoded),
                    selectedLanguages = selectedLanguages,
                    onRetryAttempt = retryTracker
                )
                geminiWaitMs += (clockMs() - tReq).coerceAtLeast(0L)
                scheduler.onSuccess()
                parsed
            } catch (e: Exception) {
                geminiWaitMs += (clockMs() - tReq).coerceAtLeast(0L)
                throw e
            }
        }

        try {
            while (pendingQueue.isNotEmpty()) {
                val targetSize = scheduler.activeBatchSize.coerceAtLeast(1)
                val batch = List(minOf(targetSize, pendingQueue.size)) { pendingQueue.removeFirst() }

                // Collect any prefetched images that overlap with the current batch.
                prefetchJob?.let { job ->
                    runCatching { job.await() }.getOrNull()?.forEach { (idx, pair) ->
                        encodedCache[idx] = pair.first
                        encodeMs += pair.second
                    }
                    prefetchJob = null
                }

                val batchEncoded = encodeBatchWithCache(batch)
                // Start prefetching the next batch locally while this batch waits on Gemini/pacing.
                schedulePrefetch(scheduler.activeBatchSize)

                val parsed: Map<Int, List<DocumentBlock>> = try {
                    scheduler.awaitNextSlot()
                    val tReq = clockMs()
                    val res = try {
                        apiRequestsUsed++
                        requestBatchEncoded(
                            key = key,
                            model = model,
                            batch = batch,
                            encodedImages = batchEncoded,
                            selectedLanguages = selectedLanguages,
                            onRetryAttempt = retryTracker
                        )
                    } finally {
                        geminiWaitMs += (clockMs() - tReq).coerceAtLeast(0L)
                    }
                    scheduler.onSuccess()
                    res
                } catch (cancelled: CancellationException) {
                    throw cancelled
                } catch (batchError: Exception) {
                    val classified = GeminiNetworkPolicy.classifyThrowable(batchError, key)
                    if (batch.size == 1 || !isRecoverableBatchParseError(batchError)) {
                        batch.forEach { onPageFailed(it.pageIndex, classified.userMessageAr) }
                        emitMetrics()
                        throw GeminiClassifiedException(classified, batchError)
                    }
                    // Recoverable parse/partial failure: lower active batch size so upcoming
                    // batches stop triggering repeated wasted fallback splits.
                    scheduler.onParseFailure(didSplitFallback = true)
                    val recovered = linkedMapOf<Int, List<DocumentBlock>>()
                    for (single in batch) {
                        try {
                            val singleParsed = executeSingleRequest(single, batchEncoded[single.pageIndex])
                            val blocks = singleParsed[single.pageIndex]
                                ?: throw IOException("لم يُرجع Gemini نتيجة صالحة للصفحة ${single.pageIndex + 1}. الصفحات السابقة محفوظة.")
                            recovered[single.pageIndex] = blocks
                        } catch (cancelled: CancellationException) {
                            throw cancelled
                        } catch (singleError: Exception) {
                            val singleClassified = GeminiNetworkPolicy.classifyThrowable(singleError, key)
                            onPageFailed(single.pageIndex, singleClassified.userMessageAr)
                            emitMetrics()
                            throw GeminiClassifiedException(singleClassified, singleError)
                        }
                    }
                    recovered
                }

                // Checkpoint every returned page immediately before handling any missing pages.
                val missing = mutableListOf<DocumentPage>()
                for (source in batch) {
                    if (parsed.containsKey(source.pageIndex)) {
                        val blocks = parsed[source.pageIndex].orEmpty()
                        val updated = source.copy(
                            blocks = blocks,
                            averageConfidence = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat(),
                            ocrCompleted = true,
                            ocrError = null
                        )
                        val index = result.indexOfFirst { it.pageIndex == updated.pageIndex }
                        if (index >= 0) result[index] = updated
                        completed++
                        geminiPagesCompleted++
                        emitMetrics()
                        onPageCompleted(updated, completed, pages.size)
                    } else {
                        missing += source
                    }
                }
                if (missing.isNotEmpty()) {
                    scheduler.onParseFailure(didSplitFallback = true)
                }
                for (single in missing) {
                    try {
                        val singleParsed = executeSingleRequest(single, batchEncoded[single.pageIndex])
                        val blocks = singleParsed[single.pageIndex]
                            ?: throw IOException("لم يُرجع Gemini نتيجة صالحة للصفحة ${single.pageIndex + 1}. الصفحات السابقة محفوظة.")
                        val updated = single.copy(
                            blocks = blocks,
                            averageConfidence = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat(),
                            ocrCompleted = true,
                            ocrError = null
                        )
                        val index = result.indexOfFirst { it.pageIndex == updated.pageIndex }
                        if (index >= 0) result[index] = updated
                        completed++
                        geminiPagesCompleted++
                        emitMetrics()
                        onPageCompleted(updated, completed, pages.size)
                    } catch (cancelled: CancellationException) {
                        throw cancelled
                    } catch (singleError: Exception) {
                        val singleClassified = GeminiNetworkPolicy.classifyThrowable(singleError, key)
                        onPageFailed(single.pageIndex, singleClassified.userMessageAr)
                        emitMetrics()
                        throw GeminiClassifiedException(singleClassified, singleError)
                    }
                }
                emitMetrics()
            }
        } finally {
            prefetchJob?.cancel()
            encodedCache.clear()
        }
        result
    }

    private fun isRecoverableBatchParseError(error: Exception): Boolean {
        if (error is GeminiClassifiedException || error is RetryHintException) return false
        val msg = error.message.orEmpty()
        return msg.contains("JSON", ignoreCase = true) ||
            msg.contains("لم يُرجع", ignoreCase = true) ||
            msg.contains("غير مكتملة", ignoreCase = true) ||
            msg.contains("فارغة", ignoreCase = true)
    }

    private suspend fun requestBatchEncoded(
        key: String,
        model: String,
        batch: List<DocumentPage>,
        encodedImages: Map<Int, String>,
        selectedLanguages: List<String>,
        onRetryAttempt: (ClassifiedGeminiError, Long) -> Unit = { _, _ -> }
    ): Map<Int, List<DocumentBlock>> {
        val input = JSONArray().put(
            JSONObject().put("type", "text").put("text", ocrPrompt(batch, selectedLanguages))
        )
        batch.forEach { page ->
            val encoded = encodedImages[page.pageIndex] ?: imageEncoder(page)
            input.put(JSONObject().put("type", "text").put("text", "The next image is page_index=${page.pageIndex}."))
            input.put(JSONObject().put("type", "image").put("data", encoded).put("mime_type", "image/jpeg"))
        }
        return parsePages(post(key, input, responseFormat(), model, onRetryAttempt), model)
    }

    override suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock> = emptyList()

    override suspend fun rewriteText(request: RewriteRequest): RewriteResult {
        val key = apiKeyProvider().trim()
        if (key.isBlank()) {
            return RewriteResult(
                request.originalText, "", request.mode, true, statusNotice,
                QualityEngine.checkSensitivePreservation(request.originalText, request.originalText, request.protectedTerms)
            )
        }
        val prompt = buildString {
            appendLine("You are a careful professional document editor.")
            appendLine("Perform this operation: ${request.mode.name}.")
            appendLine("Source language: ${request.sourceLanguage}; target language: ${request.targetLanguage}.")
            appendLine("Audience: ${request.audience}. Formality: ${request.formalityLevel}.")
            appendLine("Length preference: ${request.lengthPreference}.")
            appendLine("Protected terms that must remain exactly unchanged: ${request.protectedTerms.joinToString(" | ")}.")
            appendLine("Preserve all names, numbers, amounts, dates, identifiers, references and facts. Add no facts.")
            appendLine("Do not translate unless requested by the operation and target language.")
            appendLine("Return only the proposed text, without commentary.")
            appendLine()
            appendLine("SOURCE TEXT:")
            append(request.originalText)
        }
        val proposed = post(
            key,
            JSONArray().put(JSONObject().put("type", "text").put("text", prompt)),
            model = activeModel()
        ).trim()
        val safety = QualityEngine.checkSensitivePreservation(request.originalText, proposed, request.protectedTerms)
        return RewriteResult(
            request.originalText, proposed, request.mode, false,
            if (safety.isSafe) "اقتراح Gemini جاهز للمراجعة. لم يتغير النص الأصلي."
            else "تنبيه: رُصد اختلاف في أرقام أو تواريخ أو مصطلحات محمية. راجع الاقتراح قبل اعتماده؛ النص الأصلي لم يتغير.",
            safety
        )
    }

    private fun ocrPrompt(pages: List<DocumentPage>, langs: List<String>) = """
        Extract the visible content of each supplied document page image.
        User-selected languages: ${langs.distinct().joinToString(", ").ifBlank { "Arabic, French, English" }}.
        Page indexes supplied: ${pages.joinToString(", ") { it.pageIndex.toString() }}.

        TRANSCRIPTION RULES:
        - Copy exactly what is visible. Never summarize, translate, paraphrase, spell-correct, normalize or invent text.
        - Arabic is first-class: preserve every character, hamza form, taa marbuta, alif maqsura, diacritics/tashkeel and punctuation. Never reverse Arabic character order.
        - Preserve French, English, mixed-language text, numerals, dates, amounts, identifiers, footnotes, headers and footers.
        - Set language to exactly one of ar, fr, en when identifiable. Set direction RTL for Arabic and LTR for French/English. Preserve logical reading order, including multi-column layouts.
        - Detect tables as TABLE blocks. Preserve every row and cell in table_rows, including empty cells; do not flatten tables into prose.
        - Split content into headings, paragraphs, lists, quotes, tables, headers, footers and footnotes.
        - bbox is [left,top,right,bottom], normalized to 0..1. confidence is an estimate, not a calibrated probability.
        - A genuinely blank page must return an empty blocks array. Do not fabricate content.
        - Return one pages entry for every image with the exact zero-based page_index.
        Return only the JSON object matching the response schema.
    """.trimIndent()

    private fun responseFormat(): JSONObject {
        val block = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject()
                .put("type", JSONObject().put("type", "string").put("enum", JSONArray(listOf(
                    "heading_1", "heading_2", "heading_3", "paragraph", "bullet_list", "numbered_list",
                    "table", "quote", "footnote", "header", "footer"
                ))))
                .put("text", JSONObject().put("type", "string"))
                .put("language", JSONObject().put("type", "string"))
                .put("confidence", JSONObject().put("type", "number"))
                .put("reading_order", JSONObject().put("type", "integer"))
                .put("bbox", JSONObject().put("type", "array").put("items", JSONObject().put("type", "number")))
                .put("direction", JSONObject().put("type", "string").put("enum", JSONArray(listOf("rtl", "ltr", "auto"))))
                .put("table_rows", JSONObject().put("type", "array").put("items", JSONObject()
                    .put("type", "array").put("items", JSONObject().put("type", "string"))))
                .put("table_has_header", JSONObject().put("type", "boolean"))
                .put("table_is_rtl", JSONObject().put("type", "boolean")))
            .put("required", JSONArray(listOf(
                "type", "text", "language", "confidence", "reading_order", "bbox",
                "direction", "table_rows", "table_has_header", "table_is_rtl"
            )))
        val page = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject()
                .put("page_index", JSONObject().put("type", "integer"))
                .put("blocks", JSONObject().put("type", "array").put("items", block)))
            .put("required", JSONArray(listOf("page_index", "blocks")))
        val schema = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject().put("pages", JSONObject().put("type", "array").put("items", page)))
            .put("required", JSONArray(listOf("pages")))
        return JSONObject()
            .put("type", "text")
            .put("mime_type", "application/json")
            .put("schema", schema)
    }

    private fun parsePages(raw: String, model: String): Map<Int, List<DocumentBlock>> {
        val first = raw.indexOf('{')
        val last = raw.lastIndexOf('}')
        if (first < 0 || last < first) throw IOException("استجابة Gemini ليست JSON صالحة.")
        val pages = JSONObject(raw.substring(first, last + 1)).optJSONArray("pages")
            ?: throw IOException("Gemini لم يُرجع قائمة صفحات.")
        val output = linkedMapOf<Int, List<DocumentBlock>>()
        for (i in 0 until pages.length()) {
            val page = pages.optJSONObject(i) ?: continue
            val pageIndex = page.optInt("page_index", -1)
            if (pageIndex < 0) continue
            val items = page.optJSONArray("blocks") ?: throw IOException("بنية عناصر الصفحة ${pageIndex + 1} غير مكتملة.")
            output[pageIndex] = buildList {
                for (j in 0 until items.length()) items.optJSONObject(j)?.let { add(mapBlock(it, j, model)) }
            }
        }
        return output
    }

    private fun mapBlock(j: JSONObject, order: Int, model: String): DocumentBlock {
        val type = when (j.optString("type").lowercase()) {
            "heading_1" -> BlockType.HEADING_1
            "heading_2" -> BlockType.HEADING_2
            "heading_3" -> BlockType.HEADING_3
            "bullet_list" -> BlockType.BULLET_LIST
            "numbered_list" -> BlockType.NUMBERED_LIST
            "table" -> BlockType.TABLE
            "quote" -> BlockType.QUOTE
            "footnote" -> BlockType.FOOTNOTE
            "header" -> BlockType.HEADER
            "footer" -> BlockType.FOOTER
            else -> BlockType.PARAGRAPH
        }
        val rowArray = j.optJSONArray("table_rows") ?: JSONArray()
        val rows = buildList {
            for (r in 0 until rowArray.length()) {
                val row = rowArray.optJSONArray(r) ?: JSONArray()
                add(buildList { for (c in 0 until row.length()) add(row.optString(c)) })
            }
        }
        val table = if (type == BlockType.TABLE) TableData(
            rows, j.optBoolean("table_has_header", true), j.optBoolean("table_is_rtl", true)
        ) else null
        val text = j.optString("text").ifBlank { rows.joinToString("\n") { it.joinToString(" | ") } }
        val bbox = j.optJSONArray("bbox") ?: JSONArray()
        fun coord(i: Int, fallback: Float) =
            bbox.optDouble(i, fallback.toDouble()).toFloat().takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: fallback
        val left = coord(0, 0f)
        val top = coord(1, 0f)
        val right = coord(2, 1f).coerceAtLeast(left)
        val bottom = coord(3, 1f).coerceAtLeast(top)
        val direction = when (j.optString("direction").lowercase()) {
            "rtl" -> TextDirection.RTL
            "ltr" -> TextDirection.LTR
            else -> TextDirection.AUTO
        }
        val language = when (j.optString("language", "und").lowercase()) {
            "ara", "ar" -> "ar"
            "fra", "fr" -> "fr"
            "eng", "en" -> "en"
            else -> j.optString("language", "und")
        }
        return DocumentBlock(
            type = type,
            text = text,
            originalText = text,
            language = language,
            confidence = j.optDouble("confidence", 0.0).toFloat().coerceIn(0f, 1f),
            readingOrder = j.optInt("reading_order", order),
            boundingBox = BoundingBox(left, top, right, bottom),
            style = BlockStyle(
                fontSizeSp = when (type) {
                    BlockType.HEADING_1 -> 20f
                    BlockType.HEADING_2 -> 17f
                    BlockType.HEADING_3 -> 15f
                    else -> 13.5f
                },
                isBold = type in setOf(BlockType.HEADING_1, BlockType.HEADING_2, BlockType.HEADING_3),
                alignment = BlockAlignment.START,
                direction = direction
            ),
            tableData = table,
            sourceNote = "gemini:$model",
            isVerified = false
        )
    }

    /**
     * Non-generative availability check routed through the unified retry/DNS/offline layer.
     */
    private suspend fun verifyModelAvailable(
        key: String,
        model: String,
        onRetryAttempt: (ClassifiedGeminiError, Long) -> Unit = { _, _ -> }
    ) {
        val models = fetchAvailableModels(key, onRetryAttempt)
        if (model !in models) {
            throw GeminiClassifiedException(
                ClassifiedGeminiError(
                    state = GeminiConnectionState.AUTH_OR_CONFIG_ERROR,
                    userMessageAr = "المفتاح وصل إلى Gemini، لكن النموذج $model غير متاح لهذا المشروع. " +
                        "لم تُرسل صور الصفحات. افتح الإعدادات واضغط «جلب النماذج المتاحة» واختر نموذجًا متاحًا.",
                    isTemporary = false,
                    retryable = false
                )
            )
        }
    }

    private suspend fun verifyApiReady(key: String, model: String = activeModel()) {
        verifyModelAvailable(key, model)
        val marker = post(
            key,
            JSONArray().put(
                JSONObject().put("type", "text").put("text", "Reply with exactly: PAPER_PREFLIGHT_OK")
            ),
            model = model
        )
        if (!marker.contains("PAPER_PREFLIGHT_OK", ignoreCase = true)) {
            throw IOException("وصل الرد من Gemini، لكن فشل التحقق من طلب التوليد التجريبي.")
        }
    }

    private suspend fun fetchAvailableModels(
        key: String,
        onRetryAttempt: (ClassifiedGeminiError, Long) -> Unit = { _, _ -> }
    ): Set<String> {
        val request = Request.Builder()
            .url(modelsUrl())
            .header("x-goog-api-key", key)
            .header("Content-Type", "application/json")
            .get()
            .build()

        val raw = executeJsonRequest(request, key, onRetryAttempt)
        val models = JSONObject(raw).optJSONArray("models")
            ?: throw IOException("لم تُرجع Gemini قائمة النماذج المتاحة.")
        return buildSet {
            for (index in 0 until models.length()) {
                val name = models.optJSONObject(index)?.optString("name").orEmpty()
                if (name.isNotBlank()) add(name.removePrefix("models/"))
            }
        }
    }

    private suspend fun post(
        key: String,
        input: JSONArray,
        format: JSONObject? = null,
        model: String = activeModel(),
        onRetryAttempt: (ClassifiedGeminiError, Long) -> Unit = { _, _ -> }
    ): String {
        val body = JSONObject()
            .put("model", model)
            .put("input", input)
            .put("store", false)
        if (format != null) body.put("response_format", format)
        val request = Request.Builder()
            .url(interactionsUrl())
            .header("x-goog-api-key", key)
            .header("Api-Revision", API_REVISION)
            .header("Content-Type", "application/json")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType()))
            .build()

        val raw = executeJsonRequest(request, key, onRetryAttempt)
        val root = JSONObject(raw)
        val answer = root.optString("output_text").takeIf { it.isNotBlank() } ?: extractOutput(root)
        if (answer.isBlank()) throw IOException("أعاد Gemini استجابة فارغة.")
        return answer
    }

    /**
     * Single centralized HTTP execution path for every Gemini call.
     * Serializes requests via [requestMutex], checks connectivity before sending,
     * applies DNS/DoH + pool eviction + Exponential Backoff with Jitter, respects
     * Retry-After / JSON retryDelay, and redacts any API keys from errors.
     */
    private suspend fun executeJsonRequest(
        request: Request,
        activeKey: String,
        onRetryAttempt: (ClassifiedGeminiError, Long) -> Unit = { _, _ -> }
    ): String =
        requestMutex.withLock {
            GeminiNetworkPolicy.executeWithRetry(
                maxAttempts = MAX_ATTEMPTS,
                activeKey = activeKey,
                isNetworkAvailable = isNetworkAvailable,
                onEvictConnections = onEvictConnections,
                delayFn = retryDelayFn,
                onRetryAttempt = onRetryAttempt
            ) {
                withContext(Dispatchers.IO) {
                    httpClient.newCall(request).execute().use { response ->
                        val text = response.body?.string().orEmpty()
                        if (response.isSuccessful) {
                            text
                        } else {
                            val parsed = parseHttpFailure(
                                status = response.code,
                                retryAfterHeader = response.header("Retry-After"),
                                body = text,
                                activeKey = activeKey
                            )
                            throw RetryHintException(parsed.retryDelayMs, parsed.classified)
                        }
                    }
                }
            }
        }

    private data class ParsedHttpFailure(
        val classified: ClassifiedGeminiError,
        val retryDelayMs: Long?
    )

    private fun parseHttpFailure(
        status: Int,
        retryAfterHeader: String?,
        body: String,
        activeKey: String
    ): ParsedHttpFailure {
        val errorObject = runCatching { JSONObject(body).optJSONObject("error") }.getOrNull()
        val detail = GeminiApiErrorClassifier.redactSecrets(
            errorObject?.optString("message").orEmpty(),
            activeKey
        )
        val apiStatus = errorObject?.optString("status").orEmpty()
        val failure = GeminiApiErrorClassifier.classify(status, apiStatus, detail)
        val retryDelayMs = GeminiApiErrorClassifier.parseRetryDelayMs(retryAfterHeader, body)

        val state = when {
            failure.message.contains("أهلية الموقع") -> GeminiConnectionState.LOCATION_DENIED
            failure.billingRequired -> GeminiConnectionState.BILLING_REQUIRED
            failure.quotaExhausted -> GeminiConnectionState.QUOTA_EXHAUSTED
            status == 429 -> GeminiConnectionState.RATE_LIMITED
            status in setOf(500, 502, 503, 504) -> GeminiConnectionState.SERVER_ERROR
            status in setOf(400, 401, 403, 404) -> GeminiConnectionState.AUTH_OR_CONFIG_ERROR
            else -> GeminiConnectionState.UNKNOWN_ERROR
        }

        val classified = ClassifiedGeminiError(
            state = state,
            userMessageAr = GeminiApiErrorClassifier.redactSecrets(failure.message, activeKey),
            isTemporary = failure.retryable || state == GeminiConnectionState.QUOTA_EXHAUSTED,
            retryable = failure.retryable,
            shouldEvictPool = state == GeminiConnectionState.SERVER_ERROR
        )
        return ParsedHttpFailure(classified, retryDelayMs)
    }

    private fun extractOutput(root: JSONObject): String {
        val text = StringBuilder()
        val steps = root.optJSONArray("steps")
        if (steps != null) {
            for (i in 0 until steps.length()) {
                val step = steps.optJSONObject(i) ?: continue
                if (!step.optString("type").equals("model_output", ignoreCase = true)) continue
                val content = step.optJSONArray("content") ?: continue
                for (j in 0 until content.length()) {
                    val value = content.optJSONObject(j)?.optString("text").orEmpty()
                    if (value.isNotBlank()) {
                        if (text.isNotEmpty()) text.append('\n')
                        text.append(value)
                    }
                }
            }
        }
        if (text.isNotEmpty()) return text.toString()

        val output = root.optJSONArray("output") ?: return ""
        for (i in 0 until output.length()) {
            val item = output.optJSONObject(i) ?: continue
            val content = item.optJSONArray("content") ?: item.optJSONArray("parts") ?: continue
            for (j in 0 until content.length()) {
                val value = content.optJSONObject(j)?.optString("text").orEmpty()
                if (value.isNotBlank()) {
                    if (text.isNotEmpty()) text.append('\n')
                    text.append(value)
                }
            }
        }
        return text.toString()
    }
}
