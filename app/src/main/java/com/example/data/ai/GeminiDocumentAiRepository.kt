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
import kotlinx.coroutines.delay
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
import java.util.concurrent.TimeUnit

data class GeminiConnectionResult(val success: Boolean, val message: String)

/**
 * Direct Android client for Gemini Developer API. Each successful OCR page is
 * checkpointed by ProjectRepository before the next page batch is requested.
 */
class GeminiDocumentAiRepository(
    private val apiKeyProvider: () -> String,
    private val modelProvider: () -> String = { DEFAULT_MODEL },
    private val freeTierModeProvider: () -> Boolean = { true }
) : DocumentAiRepository {
    companion object {
        const val DEFAULT_MODEL = "gemini-3.8-flash"
        val SUPPORTED_MODELS: List<String> = listOf(
            "gemini-3.8-flash",
            "gemini-3.5-flash-lite",
            "gemini-3.1-flash-lite",
            "gemini-3-flash-preview"
        )
        const val FREE_TIER_BATCH_DELAY_MS = 4_500L
        private const val URL = "https://generativelanguage.googleapis.com/v1beta/interactions"
        private const val BATCH_SIZE = 2
        private const val MAX_ATTEMPTS = 3
        private const val MAX_IMAGE_EDGE = 2400
    }

    private fun activeModel(overrideModel: String? = null): String =
        (overrideModel ?: modelProvider()).trim().removePrefix("models/").ifBlank { DEFAULT_MODEL }

    private val http = OkHttpClient.Builder()
        .dns(GeminiApiDns())
        .connectTimeout(25, TimeUnit.SECONDS)
        .writeTimeout(90, TimeUnit.SECONDS)
        .readTimeout(150, TimeUnit.SECONDS)
        .callTimeout(180, TimeUnit.SECONDS)
        .build()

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
        if (key.isBlank()) return GeminiConnectionResult(false, "أدخل مفتاح Gemini أولاً.")
        return try {
            verifyApiReady(key, model)
            GeminiConnectionResult(
                true,
                "نجح الاختبار الكامل: المفتاح مقبول، والنموذج $model متاح، وطلب توليد نص حقيقي يعمل."
            )
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: Exception) {
            GeminiConnectionResult(false, friendlyError(error))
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
            Result.failure(IOException(friendlyError(error), error))
        }
    }

    /** Process only pages not marked complete; blank pages are marked complete too. */
    suspend fun analyzeDocument(
        pages: List<DocumentPage>,
        selectedLanguages: List<String>,
        onPageCompleted: suspend (DocumentPage, Int, Int) -> Unit
    ): List<DocumentPage> {
        val key = apiKeyProvider().trim()
        if (key.isBlank()) throw IOException("مفتاح Gemini المجاني غير محفوظ. افتح الإعدادات وأضف المفتاح من Google AI Studio.")
        val result = pages.toMutableList()
        val pending = pages.filterNot { it.ocrCompleted }
        var completed = pages.count { it.ocrCompleted }
        if (pending.isEmpty()) return result

        val model = activeModel()
        val freeTierMode = freeTierModeProvider()
        // Use the non-generative catalog check here so Free Tier daily quota (RPD)
        // is reserved exclusively for real document pages instead of burning a request on preflight.
        verifyModelAvailable(key, model)

        val batches = pending.chunked(BATCH_SIZE)
        for ((batchIndex, batch) in batches.withIndex()) {
            if (batchIndex > 0 && freeTierMode) {
                delay(FREE_TIER_BATCH_DELAY_MS)
            }
            val parsed: Map<Int, List<DocumentBlock>> = try {
                requestBatch(key, model, batch, selectedLanguages)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (batchError: Exception) {
                // Stop immediately on quota exhaustion / billing / auth / location errors
                // instead of wasting extra requests retrying individual pages.
                if (batch.size == 1 || !isRecoverableBatchParseError(batchError)) throw batchError
                val recovered = linkedMapOf<Int, List<DocumentBlock>>()
                for (single in batch) {
                    if (freeTierMode) delay(FREE_TIER_BATCH_DELAY_MS)
                    val singleParsed = requestBatch(key, model, listOf(single), selectedLanguages)
                    val blocks = singleParsed[single.pageIndex]
                        ?: throw IOException("لم يُرجع Gemini نتيجة صالحة للصفحة ${single.pageIndex + 1}. الصفحات السابقة محفوظة.")
                    recovered[single.pageIndex] = blocks
                }
                recovered
            }
            // Checkpoint every page returned by Gemini immediately before handling missing pages.
            val missing = mutableListOf<DocumentPage>()
            for (source in batch) {
                if (parsed.containsKey(source.pageIndex)) {
                    val blocks = parsed[source.pageIndex].orEmpty()
                    val updated = source.copy(
                        blocks = blocks,
                        averageConfidence = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat(),
                        ocrCompleted = true
                    )
                    val index = result.indexOfFirst { it.pageIndex == updated.pageIndex }
                    if (index >= 0) result[index] = updated
                    completed++
                    onPageCompleted(updated, completed, pages.size)
                } else {
                    missing += source
                }
            }
            for (single in missing) {
                if (freeTierMode) delay(FREE_TIER_BATCH_DELAY_MS)
                val singleParsed = requestBatch(key, model, listOf(single), selectedLanguages)
                val blocks = singleParsed[single.pageIndex]
                    ?: throw IOException("لم يُرجع Gemini نتيجة صالحة للصفحة ${single.pageIndex + 1}. الصفحات السابقة محفوظة.")
                val updated = single.copy(
                    blocks = blocks,
                    averageConfidence = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat(),
                    ocrCompleted = true
                )
                val index = result.indexOfFirst { it.pageIndex == updated.pageIndex }
                if (index >= 0) result[index] = updated
                completed++
                onPageCompleted(updated, completed, pages.size)
            }
        }
        return result
    }

    private fun isRecoverableBatchParseError(error: Exception): Boolean {
        val httpError = error as? GeminiHttpException ?: error.cause as? GeminiHttpException
        if (httpError != null) return false
        val msg = error.message.orEmpty()
        return msg.contains("JSON", ignoreCase = true) ||
            msg.contains("لم يُرجع", ignoreCase = true) ||
            msg.contains("غير مكتملة", ignoreCase = true) ||
            msg.contains("فارغة", ignoreCase = true)
    }

    private suspend fun requestBatch(
        key: String,
        model: String,
        batch: List<DocumentPage>,
        selectedLanguages: List<String>
    ): Map<Int, List<DocumentBlock>> {
        val input = JSONArray().put(
            JSONObject().put("type", "text").put("text", ocrPrompt(batch, selectedLanguages))
        )
        batch.forEach { page ->
            val path = sequenceOf(page.enhancedImagePath, page.originalImagePath)
                .filterNotNull().firstOrNull { it.isNotBlank() && File(it).isFile }
                ?: throw IOException("صورة الصفحة ${page.pageIndex + 1} غير موجودة على الجهاز.")
            input.put(JSONObject().put("type", "text").put("text", "The next image is page_index=${page.pageIndex}."))
            input.put(JSONObject().put("type", "image").put("data", imageBase64(File(path))).put("mime_type", "image/jpeg"))
        }
        return parsePages(post(key, input, responseFormat(), model), model)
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
        if (key.isBlank()) return RewriteResult(
            request.originalText, "", request.mode, true, statusNotice,
            QualityEngine.checkSensitivePreservation(request.originalText, request.originalText, request.protectedTerms)
        )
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
                    "heading_1","heading_2","heading_3","paragraph","bullet_list","numbered_list",
                    "table","quote","footnote","header","footer"
                ))))
                .put("text", JSONObject().put("type", "string"))
                .put("language", JSONObject().put("type", "string"))
                .put("confidence", JSONObject().put("type", "number"))
                .put("reading_order", JSONObject().put("type", "integer"))
                .put("bbox", JSONObject().put("type", "array").put("items", JSONObject().put("type", "number")))
                .put("direction", JSONObject().put("type", "string").put("enum", JSONArray(listOf("rtl","ltr","auto"))))
                .put("table_rows", JSONObject().put("type", "array").put("items", JSONObject()
                    .put("type", "array").put("items", JSONObject().put("type", "string"))))
                .put("table_has_header", JSONObject().put("type", "boolean"))
                .put("table_is_rtl", JSONObject().put("type", "boolean")))
            .put("required", JSONArray(listOf("type","text","language","confidence","reading_order","bbox",
                "direction","table_rows","table_has_header","table_is_rtl")))
        val page = JSONObject().put("type", "object").put("additionalProperties", false)
            .put("properties", JSONObject()
                .put("page_index", JSONObject().put("type", "integer"))
                .put("blocks", JSONObject().put("type", "array").put("items", block)))
            .put("required", JSONArray(listOf("page_index","blocks")))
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
            bbox.optDouble(i, fallback.toDouble()).toFloat().takeIf { it.isFinite() }?.coerceIn(0f,1f) ?: fallback
        val left=coord(0,0f); val top=coord(1,0f)
        val right=coord(2,1f).coerceAtLeast(left); val bottom=coord(3,1f).coerceAtLeast(top)
        val direction = when (j.optString("direction").lowercase()) {
            "rtl" -> TextDirection.RTL
            "ltr" -> TextDirection.LTR
            else -> TextDirection.AUTO
        }
        val language = when (j.optString("language","und").lowercase()) {
            "ara","ar" -> "ar"; "fra","fr" -> "fr"; "eng","en" -> "en"
            else -> j.optString("language","und")
        }
        return DocumentBlock(
            type=type, text=text, originalText=text, language=language,
            confidence=j.optDouble("confidence",0.0).toFloat().coerceIn(0f,1f),
            readingOrder=j.optInt("reading_order",order),
            boundingBox=BoundingBox(left,top,right,bottom),
            style=BlockStyle(
                fontSizeSp=when(type) {
                    BlockType.HEADING_1 -> 20f; BlockType.HEADING_2 -> 17f; BlockType.HEADING_3 -> 15f
                    else -> 13.5f
                },
                isBold=type in setOf(BlockType.HEADING_1,BlockType.HEADING_2,BlockType.HEADING_3),
                alignment=BlockAlignment.START, direction=direction
            ),
            tableData=table, sourceNote="gemini:$model", isVerified=false
        )
    }

    private fun imageBase64(file: File): String {
        val bitmap = BitmapFactory.decodeFile(file.absolutePath)
            ?: throw IOException("تعذّر فتح صورة الصفحة: ${file.name}")
        val resized: Bitmap
        if (maxOf(bitmap.width,bitmap.height) > MAX_IMAGE_EDGE) {
            val scale=MAX_IMAGE_EDGE.toFloat()/maxOf(bitmap.width,bitmap.height)
            resized=Bitmap.createScaledBitmap(bitmap,(bitmap.width*scale).toInt().coerceAtLeast(1),
                (bitmap.height*scale).toInt().coerceAtLeast(1),true)
            bitmap.recycle()
        } else resized=bitmap
        return try {
            val stream=ByteArrayOutputStream()
            if (!resized.compress(Bitmap.CompressFormat.JPEG,91,stream)) throw IOException("تعذّر ضغط صورة الصفحة.")
            Base64.encodeToString(stream.toByteArray(),Base64.NO_WRAP)
        } finally { resized.recycle() }
    }

    /**
     * Non-generative availability check used before OCR batches so we never burn
     * a Free Tier daily request (RPD) before sending real document pages.
     */
    private suspend fun verifyModelAvailable(key: String, model: String) {
        val models = fetchAvailableModels(key)
        if (model !in models) {
            throw IOException(
                "المفتاح وصل إلى Gemini، لكن النموذج $model غير متاح لهذا المشروع. " +
                    "لم تُرسل صور الصفحات. افتح الإعدادات واضغط «جلب النماذج المتاحة لمفتاحي» واختر نموذجًا متاحًا."
            )
        }
    }

    /**
     * Full preflight used by the explicit "اختبار المفتاح" button: checks model catalog
     * and sends one tiny text generation request.
     */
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

    /**
     * Catalog lookup is non-generative and detects location/API access errors.
     * The separate tiny generation above verifies the selected model can run.
     */
    private suspend fun fetchAvailableModels(key: String): Set<String> {
        val request = Request.Builder()
            .url("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1000")
            .header("x-goog-api-key", key)
            .header("Content-Type", "application/json")
            .get()
            .build()

        return try {
            withContext(kotlinx.coroutines.Dispatchers.IO) {
                http.newCall(request).execute().use { response ->
                    val raw = response.body?.string().orEmpty()
                    if (!response.isSuccessful) {
                        throw GeminiHttpException(response.code, response.header("Retry-After"), raw)
                    }
                    val models = JSONObject(raw).optJSONArray("models")
                        ?: throw IOException("لم تُرجع Gemini قائمة النماذج المتاحة.")
                    buildSet {
                        for (index in 0 until models.length()) {
                            val name = models.optJSONObject(index)?.optString("name").orEmpty()
                            if (name.isNotBlank()) add(name.removePrefix("models/"))
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (error: GeminiHttpException) {
            throw IOException(error.userMessage(), error)
        }
    }

    private suspend fun post(
        key: String,
        input: JSONArray,
        format: JSONObject? = null,
        model: String = activeModel()
    ): String {
        val body=JSONObject()
            .put("model", model)
            .put("input", input)
            .put("store", false)
        if (format != null) body.put("response_format",format)
        val request=Request.Builder().url(URL).header("x-goog-api-key",key)
            .header("Api-Revision", "2026-05-20")
            .header("Content-Type","application/json")
            .post(body.toString().toRequestBody("application/json; charset=utf-8".toMediaType())).build()
        var last: Exception?=null
        for (attempt in 0 until MAX_ATTEMPTS) {
            try {
                val raw=withContext(kotlinx.coroutines.Dispatchers.IO) {
                    http.newCall(request).execute().use { response ->
                        val text=response.body?.string().orEmpty()
                        if (response.isSuccessful) text
                        else throw GeminiHttpException(response.code,response.header("Retry-After"),text)
                    }
                }
                val root=JSONObject(raw)
                val answer=root.optString("output_text").takeIf { it.isNotBlank() } ?: extractOutput(root)
                if (answer.isBlank()) throw IOException("أعاد Gemini استجابة فارغة.")
                return answer
            } catch (cancelled: CancellationException) { throw cancelled
            } catch (error: GeminiHttpException) {
                last=error
                if (!error.retryable || attempt==MAX_ATTEMPTS-1 || error.quotaExhausted) throw IOException(error.userMessage(),error)
                delay(error.retryDelayMs ?: 2_000L*(attempt+1))
            } catch (error: IOException) {
                last=error
                if (attempt==MAX_ATTEMPTS-1) throw error
                delay(1_500L*(attempt+1))
            }
        }
        throw last ?: IOException("تعذّر الاتصال بخدمة Gemini.")
    }

    private fun extractOutput(root: JSONObject): String {
        // Interactions API returns model text in steps[].content[].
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

        // Defensive fallback for alternate response wrappers.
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

    private fun friendlyError(error: Exception): String {
        val httpError=error.cause as? GeminiHttpException ?: error as? GeminiHttpException
        return when {
            httpError!=null -> httpError.userMessage()
            error.message?.contains("Unable to resolve host",true)==true -> "تعذّر الوصول إلى Gemini. تحقق من اتصال الإنترنت."
            error.message?.contains("timeout",true)==true -> "انتهت مهلة الاتصال بـ Gemini. أعد المحاولة عند استقرار الشبكة."
            else -> error.message?.take(280) ?: "تعذّر اختبار مفتاح Gemini."
        }
    }

    private class GeminiHttpException(
        val status: Int,
        retryAfter: String?,
        body: String
    ) : Exception() {
        private val errorObject = runCatching {
            JSONObject(body).optJSONObject("error")
        }.getOrNull()
        private val detail = errorObject?.optString("message").orEmpty()
        private val apiStatus = errorObject?.optString("status").orEmpty()
        private val failure = GeminiApiErrorClassifier.classify(status, apiStatus, detail)

        val retryable: Boolean = failure.retryable
        val quotaExhausted: Boolean = failure.quotaExhausted
        val retryDelayMs: Long? = GeminiApiErrorClassifier.parseRetryDelayMs(retryAfter, body)

        fun userMessage(): String = failure.message
    }
}
