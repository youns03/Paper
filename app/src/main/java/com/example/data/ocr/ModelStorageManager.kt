package com.example.data.ocr

import android.content.Context
import android.net.Uri
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileInputStream
import java.io.FileOutputStream
import java.io.IOException
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Manages optional one-time downloaded or locally imported OCR/layout model files
 * stored permanently inside app-private storage (`filesDir/models/`).
 *
 * Strictly handles data files only (.traineddata, .onnx, .txt) — never executable code.
 */
/**
 * Tesseract must not be reported ready when only a subset of a requested multilingual
 * document can be recognized. Empty language selection preserves the Arabic default.
 */
internal fun hasCompleteTesseractLanguageCoverage(
    requestedLanguages: List<String>,
    resolvedLanguages: Set<String>
): Boolean {
    val required = requestedLanguages.distinct().ifEmpty { listOf("ara") }
    return required.all { it in resolvedLanguages }
}

class ModelStorageManager(
    private val context: Context,
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()
) {
    val modelsRootDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    /** Directory containing `tessdata/` subfolder for Tesseract `init(dataPath, lang)`. */
    fun tesseractDataParent(preferBest: Boolean): File {
        val folderName = if (preferBest) "tessdata_best" else "tessdata_fast"
        val sourceDir = File(modelsRootDir, folderName)
        // Tesseract expects <dataPath>/tessdata/<lang>.traineddata.
        val tessRoot = File(modelsRootDir, "tesseract_runtime_${if (preferBest) "best" else "fast"}")
        val tessData = File(tessRoot, "tessdata")
        if (sourceDir.isDirectory && sourceDir.listFiles()?.any { it.extension == "traineddata" } == true) {
            return sourceDir.parentFile ?: modelsRootDir
        }
        return tessData.parentFile ?: modelsRootDir
    }

    /** Returns the folder containing the requested traineddata files and whether it is `best`. */
    fun resolveTesseractDirForLang(langCode: String): Pair<File, Boolean>? {
        val bestFile = fileFor(
            when (langCode) {
                "ara" -> ModelCatalog.tessAraBest
                "fra" -> ModelCatalog.tessFraBest
                "eng" -> ModelCatalog.tessEngBest
                else -> return null
            }
        )
        if (isFileHealthy(bestFile, 400_000L)) {
            return ensureTesseractTessdataDir("best") to true
        }
        val fastFile = fileFor(
            when (langCode) {
                "ara" -> ModelCatalog.tessAraFast
                "fra" -> ModelCatalog.tessFraFast
                "eng" -> ModelCatalog.tessEngFast
                else -> return null
            }
        )
        if (isFileHealthy(fastFile, 300_000L)) {
            return ensureTesseractTessdataDir("fast") to false
        }
        return null
    }

    /**
     * Tesseract requires `<parent>/tessdata/<lang>.traineddata`. We mirror/link installed files
     * cleanly into a unified `runtime/tessdata/` directory, preferring `best` over `fast` per language.
     */
    fun prepareMergedTesseractDataPath(requestedLangs: List<String>): Triple<String, String, Boolean>? {
        val runtimeRoot = File(modelsRootDir, "runtime")
        val tessDataDir = File(runtimeRoot, "tessdata").apply { mkdirs() }
        val resolvedLangs = mutableListOf<String>()
        // "best" is true only when every requested language uses tessdata_best.
        var usedBest = true

        val normalizedLangs = requestedLangs.map { ModelCatalog.tesseractLangCode(it) }.distinct()
        val candidates = if (normalizedLangs.isEmpty()) listOf("ara") else normalizedLangs

        for (lang in candidates) {
            val bestSpec = when (lang) {
                "ara" -> ModelCatalog.tessAraBest
                "fra" -> ModelCatalog.tessFraBest
                "eng" -> ModelCatalog.tessEngBest
                else -> null
            }
            val fastSpec = when (lang) {
                "ara" -> ModelCatalog.tessAraFast
                "fra" -> ModelCatalog.tessFraFast
                "eng" -> ModelCatalog.tessEngFast
                else -> null
            }
            val bestFile = bestSpec?.let { fileFor(it) }?.takeIf { isFileHealthy(it, bestSpec.minExpectedBytes) }
            val fastFile = fastSpec?.let { fileFor(it) }?.takeIf { isFileHealthy(it, fastSpec.minExpectedBytes) }
            val chosen = bestFile ?: fastFile ?: continue
            if (bestFile == null) usedBest = false

            val target = File(tessDataDir, "$lang.traineddata")
            if (!target.isFile || target.length() != chosen.length()) {
                chosen.copyTo(target, overwrite = true)
            }
            resolvedLangs += lang
        }

        // A multilingual request is an all-or-nothing contract: returning a partial
        // language expression silently drops words from every missing language.
        if (!hasCompleteTesseractLanguageCoverage(candidates, resolvedLangs.toSet())) return null
        return Triple(runtimeRoot.absolutePath, resolvedLangs.joinToString("+"), usedBest)
    }

    private fun ensureTesseractTessdataDir(tier: String): File {
        return File(modelsRootDir, "tessdata_$tier").apply { mkdirs() }
    }

    fun fileFor(spec: OnDeviceModelSpec): File = File(modelsRootDir, spec.relativePath)

    fun isInstalled(spec: OnDeviceModelSpec): Boolean =
        isFileHealthy(fileFor(spec), spec.minExpectedBytes)

    fun hasAnyTesseractModel(): Boolean =
        listOf(
            ModelCatalog.tessAraBest, ModelCatalog.tessAraFast,
            ModelCatalog.tessFraBest, ModelCatalog.tessFraFast,
            ModelCatalog.tessEngBest, ModelCatalog.tessEngFast
        ).any { isInstalled(it) }

    fun hasOnnxArabicRecognition(): Boolean =
        isInstalled(ModelCatalog.onnxDet) &&
            isInstalled(ModelCatalog.onnxRecArabic) &&
            isInstalled(ModelCatalog.onnxDictArabic)

    fun hasOnnxLatinRecognition(): Boolean =
        isInstalled(ModelCatalog.onnxDet) &&
            isInstalled(ModelCatalog.onnxRecLatin) &&
            isInstalled(ModelCatalog.onnxDictLatin)

    fun hasOnnxLayout(): Boolean = isInstalled(ModelCatalog.onnxDocLayout)

    fun hasOnnxTable(): Boolean = isInstalled(ModelCatalog.onnxTableSla)

    fun missingTesseractLangs(requestedLangs: List<String>): List<String> =
        requestedLangs
            .map { ModelCatalog.tesseractLangCode(it) }
            .distinct()
            .filter { lang -> resolveTesseractDirForLang(lang) == null }

    fun getAllStatuses(): List<InstalledModelStatus> = ModelCatalog.allModels.map { spec ->
        val file = fileFor(spec)
        when {
            !file.exists() -> InstalledModelStatus(spec, InstalledModelState.NOT_INSTALLED)
            !isFileHealthy(file, spec.minExpectedBytes) -> InstalledModelStatus(
                spec = spec,
                state = InstalledModelState.CORRUPTED,
                fileSizeBytes = file.length(),
                errorMessage = "حجم الملف أقل من المتوقع أو غير مكتمل."
            )
            else -> InstalledModelStatus(
                spec = spec,
                state = InstalledModelState.INSTALLED,
                fileSizeBytes = file.length()
            )
        }
    }

    fun getTotalStorageBytes(): Long {
        if (!modelsRootDir.exists()) return 0L
        return modelsRootDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    suspend fun downloadModel(
        spec: OnDeviceModelSpec,
        onProgress: (Float) -> Unit
    ): Result<InstalledModelStatus> = withContext(Dispatchers.IO) {
        val url = spec.downloadUrl
            ?: return@withContext Result.failure(
                IllegalStateException("لا يوجد رابط تنزيل مباشر مُثبّت لهذا النموذج. استخدم «استيراد ملف محلي» لاختياره من الجهاز.")
            )
        if (!url.startsWith("https://")) {
            return@withContext Result.failure(
                SecurityException("يُسمح بالتنزيل عبر HTTPS فقط لحماية سلامة النماذج.")
            )
        }

        val target = fileFor(spec)
        target.parentFile?.mkdirs()
        val tempFile = File(target.parentFile, "${target.name}.part")
        if (tempFile.exists()) tempFile.delete()

        return@withContext runCatching {
            val request = Request.Builder().url(url).get().build()
            httpClient.newCall(request).execute().use { response ->
                if (!response.isSuccessful) {
                    throw IOException("فشل التنزيل (HTTP ${response.code}).")
                }
                val body = response.body ?: throw IOException("الاستجابة فارغة.")
                val totalBytes = body.contentLength()
                val digest = MessageDigest.getInstance("SHA-256")
                var downloaded = 0L

                body.byteStream().use { input ->
                    FileOutputStream(tempFile).use { output ->
                        val buffer = ByteArray(16 * 1024)
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            digest.update(buffer, 0, read)
                            downloaded += read
                            if (totalBytes > 0L) {
                                onProgress((downloaded.toFloat() / totalBytes).coerceIn(0f, 0.99f))
                            }
                        }
                        output.flush()
                    }
                }

                if (downloaded < spec.minExpectedBytes) {
                    tempFile.delete()
                    throw IOException("الملف المحمّل غير مكتمل ($downloaded بايت).")
                }

                val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
                val expectedSha = spec.expectedSha256?.lowercase()?.trim()
                if (!expectedSha.isNullOrBlank() && shaHex != expectedSha) {
                    tempFile.delete()
                    throw SecurityException("فشل التحقق من بصمة SHA-256 للنموذج.")
                }

                if (target.exists()) target.delete()
                if (!tempFile.renameTo(target)) {
                    tempFile.copyTo(target, overwrite = true)
                    tempFile.delete()
                }
                onProgress(1f)
                InstalledModelStatus(
                    spec = spec,
                    state = InstalledModelState.INSTALLED,
                    fileSizeBytes = target.length(),
                    actualSha256 = shaHex,
                    progress = 1f
                )
            }
        }.onFailure {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    /**
     * Imports a user-selected model file offline using the zero-permission Android SAF picker.
     */
    suspend fun importModelFromUri(
        spec: OnDeviceModelSpec,
        uri: Uri
    ): Result<InstalledModelStatus> = withContext(Dispatchers.IO) {
        val target = fileFor(spec)
        target.parentFile?.mkdirs()
        val tempFile = File(target.parentFile, "${target.name}.import")
        if (tempFile.exists()) tempFile.delete()

        return@withContext runCatching {
            val digest = MessageDigest.getInstance("SHA-256")
            var copied = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(16 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        digest.update(buffer, 0, read)
                        copied += read
                    }
                    output.flush()
                }
            } ?: throw IOException("تعذّر فتح الملف المختار.")

            if (copied < spec.minExpectedBytes) {
                tempFile.delete()
                throw IOException("حجم الملف المختار صغير جدًا أو لا يطابق نوع النموذج المطلوب.")
            }

            val shaHex = digest.digest().joinToString("") { "%02x".format(it) }
            val expectedSha = spec.expectedSha256?.lowercase()?.trim()
            if (!expectedSha.isNullOrBlank() && shaHex != expectedSha) {
                tempFile.delete()
                throw SecurityException("فشل التحقق من بصمة SHA-256 للملف المستورد.")
            }

            if (target.exists()) target.delete()
            if (!tempFile.renameTo(target)) {
                tempFile.copyTo(target, overwrite = true)
                tempFile.delete()
            }
            // Refresh merged Tesseract runtime copy if a traineddata file changed.
            if (spec.fileExtension == "traineddata") {
                File(modelsRootDir, "runtime/tessdata").deleteRecursively()
            }

            InstalledModelStatus(
                spec = spec,
                state = InstalledModelState.INSTALLED,
                fileSizeBytes = target.length(),
                actualSha256 = shaHex,
                progress = 1f
            )
        }.onFailure {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    suspend fun deleteModel(spec: OnDeviceModelSpec): Boolean = withContext(Dispatchers.IO) {
        val file = fileFor(spec)
        val removed = if (file.exists()) file.delete() else false
        if (spec.fileExtension == "traineddata") {
            File(modelsRootDir, "runtime/tessdata").deleteRecursively()
        }
        removed
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(16 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun isFileHealthy(file: File, minBytes: Long): Boolean =
        file.isFile && file.length() >= minBytes
}
