package com.example.data.ocr

import android.content.Context
import android.net.Uri
import android.os.StatFs
import com.example.data.local.InstalledModelEntity
import com.example.data.local.ModelDao
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.io.RandomAccessFile
import java.util.concurrent.TimeUnit

data class StorageSpaceInfo(
    val modelsUsedBytes: Long,
    val availableBytes: Long,
    val tempDownloadsBytes: Long
)

/**
 * Unified permanent on-device OCR model storage manager (`filesDir/models/`).
 *
 * Organized directory layout (survives app restarts, device reboots, and APK upgrades):
 * - `detection/ppocrv5_mobile_det.onnx`
 * - `recognition/arabic/arabic_PP-OCRv5_mobile_rec.onnx` + `arabic_dict.txt`
 * - `recognition/latin/latin_PP-OCRv5_mobile_rec.onnx` + `latin_dict.txt`
 * - `orientation/pp_lcnet_doc_ori.onnx`
 * - `table/slanet_plus.onnx`
 * - `layout/pp_doclayout_v4.onnx`
 * - `tesseract/best/<lang>.traineddata` + `tesseract/fast/<lang>.traineddata`
 * - `manifests/`
 * - `temporary_downloads/`
 * - `model_metadata/`
 *
 * Supports three unified sources: direct HTTPS download, local SAF import, and pre-installed/legacy files.
 */
class ModelStorageManager(
    private val context: Context,
    private val modelDao: ModelDao? = null,
    private val verifier: ModelInstallerVerifier = ModelInstallerVerifier(),
    private val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(25, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .followRedirects(true)
        .followSslRedirects(true)
        .build()
) {
    val modelsRootDir: File
        get() = File(context.filesDir, "models").apply { if (!exists()) mkdirs() }

    val manifestsDir: File
        get() = File(modelsRootDir, "manifests").apply { if (!exists()) mkdirs() }

    val tempDownloadsDir: File
        get() = File(modelsRootDir, "temporary_downloads").apply { if (!exists()) mkdirs() }

    val metadataDir: File
        get() = File(modelsRootDir, "model_metadata").apply { if (!exists()) mkdirs() }

    init {
        runCatching { ModelManifestLoader.loadFromAssetsAndCache(context, manifestsDir) }
        runCatching { migrateLegacyFilesIfNeeded() }
    }

    /**
     * Migrates any previously installed models from legacy paths (`onnx/...`, `tessdata_best/...`)
     * into the new organized structure so users never lose downloaded models on app upgrade.
     */
    fun migrateLegacyFilesIfNeeded() {
        for (spec in ModelCatalog.defaultModels) {
            val legacyRel = ModelCatalog.legacyRelativePathFor(spec.id) ?: continue
            val legacyFile = resolveConfined(legacyRel) ?: continue
            val targetFile = fileFor(spec)
            if (legacyFile.isFile && legacyFile.length() >= spec.minExpectedBytes && !targetFile.exists()) {
                targetFile.parentFile?.mkdirs()
                val moved = legacyFile.renameTo(targetFile) || runCatching {
                    legacyFile.copyTo(targetFile, overwrite = false)
                    legacyFile.delete()
                    true
                }.getOrDefault(false)
                if (moved) {
                    writeMetadataSidecar(
                        spec,
                        ModelInstallSource.PREINSTALLED,
                        targetFile.length(),
                        runCatching { verifier.computeSha256(targetFile) }.getOrNull()
                    )
                }
            }
        }
    }

    /** Strictly confines every resolved model file inside [modelsRootDir]. */
    fun resolveConfined(relativePath: String): File? {
        val base = modelsRootDir.canonicalFile
        val resolved = File(base, relativePath).canonicalFile
        val basePrefix = if (base.path.endsWith(File.separator)) base.path else base.path + File.separator
        return if (resolved.path.startsWith(basePrefix)) resolved else null
    }

    fun fileFor(spec: OnDeviceModelSpec): File {
        return resolveConfined(spec.relativePath)
            ?: throw SecurityException("مسار النموذج غير آمن: ${spec.relativePath}")
    }

    fun tempFileFor(spec: OnDeviceModelSpec): File {
        val safeName = spec.id.replace(Regex("[^a-zA-Z0-9._-]"), "_") + ".part"
        return File(tempDownloadsDir, safeName)
    }

    fun partialDownloadedBytes(spec: OnDeviceModelSpec): Long {
        val part = tempFileFor(spec)
        return if (part.isFile) part.length() else 0L
    }

    fun getStorageSpaceInfo(): StorageSpaceInfo {
        val used = getTotalStorageBytes()
        val tempBytes = if (tempDownloadsDir.exists()) {
            tempDownloadsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        } else 0L
        val available = runCatching {
            val stat = StatFs(modelsRootDir.absolutePath)
            stat.availableBytes
        }.getOrDefault(0L)
        return StorageSpaceInfo(used, available, tempBytes)
    }

    fun hasEnoughSpaceFor(requiredBytes: Long, safetyBufferBytes: Long = 20L * 1024 * 1024): Boolean {
        val available = getStorageSpaceInfo().availableBytes
        if (available <= 0L) return true // Unknown StatFs; let download proceed safely.
        return available >= (requiredBytes + safetyBufferBytes)
    }

    /**
     * Tesseract requires `<parent>/tessdata/<lang>.traineddata`. Mirrors installed files
     * cleanly into `runtime/tessdata/`, preferring `best` over `fast` per language.
     */
    fun prepareMergedTesseractDataPath(requestedLangs: List<String>): Triple<String, String, Boolean>? {
        val runtimeRoot = File(modelsRootDir, "runtime")
        val tessDataDir = File(runtimeRoot, "tessdata").apply { mkdirs() }
        val resolvedLangs = mutableListOf<String>()
        var usedBest = false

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
            if (bestFile != null) usedBest = true

            val target = File(tessDataDir, "$lang.traineddata")
            if (!target.isFile || target.length() != chosen.length()) {
                chosen.copyTo(target, overwrite = true)
            }
            resolvedLangs += lang
        }

        if (resolvedLangs.isEmpty()) return null
        return Triple(runtimeRoot.absolutePath, resolvedLangs.joinToString("+"), usedBest)
    }

    fun resolveTesseractDirForLang(langCode: String): Pair<File, Boolean>? {
        val bestSpec = when (langCode) {
            "ara" -> ModelCatalog.tessAraBest
            "fra" -> ModelCatalog.tessFraBest
            "eng" -> ModelCatalog.tessEngBest
            else -> return null
        }
        if (isInstalled(bestSpec)) {
            return File(modelsRootDir, "tesseract/best").apply { mkdirs() } to true
        }
        val fastSpec = when (langCode) {
            "ara" -> ModelCatalog.tessAraFast
            "fra" -> ModelCatalog.tessFraFast
            "eng" -> ModelCatalog.tessEngFast
            else -> return null
        }
        if (isInstalled(fastSpec)) {
            return File(modelsRootDir, "tesseract/fast").apply { mkdirs() } to false
        }
        return null
    }

    fun isInstalled(spec: OnDeviceModelSpec): Boolean =
        isFileHealthy(fileFor(spec), spec.minExpectedBytes)

    fun hasAnyTesseractModel(): Boolean =
        listOf(
            ModelCatalog.tessAraBest, ModelCatalog.tessAraFast,
            ModelCatalog.tessFraBest, ModelCatalog.tessFraFast,
            ModelCatalog.tessEngBest, ModelCatalog.tessEngFast
        ).any { isInstalled(it) }

    fun hasOnnxDetection(): Boolean = isInstalled(ModelCatalog.onnxDet)

    fun hasOnnxArabicRecognition(): Boolean =
        isInstalled(ModelCatalog.onnxDet) &&
            isInstalled(ModelCatalog.onnxRecArabic) &&
            isInstalled(ModelCatalog.onnxDictArabic)

    fun hasOnnxLatinRecognition(): Boolean =
        isInstalled(ModelCatalog.onnxDet) &&
            isInstalled(ModelCatalog.onnxRecLatin) &&
            isInstalled(ModelCatalog.onnxDictLatin)

    fun hasOnnxAnyRecognition(): Boolean =
        (isInstalled(ModelCatalog.onnxRecArabic) && isInstalled(ModelCatalog.onnxDictArabic)) ||
            (isInstalled(ModelCatalog.onnxRecLatin) && isInstalled(ModelCatalog.onnxDictLatin))

    fun hasOnnxLayout(): Boolean = isInstalled(ModelCatalog.onnxDocLayout)

    fun hasOnnxTable(): Boolean = isInstalled(ModelCatalog.onnxTableSla)

    fun hasOnnxOrientation(): Boolean = isInstalled(ModelCatalog.onnxDocOrientation)

    fun missingTesseractLangs(requestedLangs: List<String>): List<String> =
        requestedLangs
            .map { ModelCatalog.tesseractLangCode(it) }
            .distinct()
            .filter { lang -> resolveTesseractDirForLang(lang) == null }

    fun getAllStatuses(dbRecords: Map<String, InstalledModelEntity> = emptyMap()): List<InstalledModelStatus> {
        val activeIds = ActiveModelRegistry.activeModelIds()
        return ModelCatalog.allModels.map { spec ->
            val file = fileFor(spec)
            val partBytes = partialDownloadedBytes(spec)
            val dbRow = dbRecords[spec.id]
            val sidecar = readMetadataSidecar(spec)
            val inUse = spec.id in activeIds

            when {
                isFileHealthy(file, spec.minExpectedBytes) -> {
                    val installedVer = dbRow?.version ?: sidecar?.first ?: spec.version
                    val src = dbRow?.source?.let { runCatching { ModelInstallSource.valueOf(it) }.getOrNull() }
                        ?: sidecar?.second
                        ?: ModelInstallSource.PREINSTALLED
                    val sha = dbRow?.sha256 ?: sidecar?.third
                    InstalledModelStatus(
                        spec = spec,
                        state = InstalledModelState.INSTALLED,
                        source = src,
                        installedVersion = installedVer,
                        fileSizeBytes = file.length(),
                        downloadedBytes = file.length(),
                        actualSha256 = sha,
                        progress = 1f,
                        isInUse = inUse,
                        hasUpdateAvailable = installedVer != spec.version,
                        verifiedAtMillis = dbRow?.verifiedAt ?: file.lastModified()
                    )
                }
                file.exists() -> InstalledModelStatus(
                    spec = spec,
                    state = InstalledModelState.CORRUPTED,
                    fileSizeBytes = file.length(),
                    errorMessage = "حجم الملف أقل من المتوقع أو غير مكتمل. يُرجى إعادة التنزيل.",
                    isInUse = inUse
                )
                dbRow?.installState == InstalledModelState.PAUSED.name || partBytes > 0L -> {
                    val prog = if (spec.expectedSizeBytes > 0L) {
                        (partBytes.toFloat() / spec.expectedSizeBytes).coerceIn(0f, 0.99f)
                    } else 0f
                    InstalledModelStatus(
                        spec = spec,
                        state = InstalledModelState.PAUSED,
                        downloadedBytes = partBytes,
                        progress = prog,
                        errorMessage = dbRow?.errorMessage
                    )
                }
                dbRow?.installState == InstalledModelState.FAILED.name -> InstalledModelStatus(
                    spec = spec,
                    state = InstalledModelState.FAILED,
                    downloadedBytes = partBytes,
                    errorMessage = dbRow.errorMessage
                )
                else -> InstalledModelStatus(spec = spec, state = InstalledModelState.NOT_INSTALLED)
            }
        }
    }

    fun getTotalStorageBytes(): Long {
        if (!modelsRootDir.exists()) return 0L
        return modelsRootDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
    }

    /**
     * Resumable HTTPS model downloader supporting HTTP Range (`bytes=<offset>-`),
     * live speed calculation, full verification pipeline, and atomic install.
     */
    suspend fun downloadModelResumable(
        spec: OnDeviceModelSpec,
        isCancelled: () -> Boolean = { false },
        onProgress: (progress: Float, downloadedBytes: Long, speedBytesPerSec: Long) -> Unit = { _, _, _ -> },
        onVerifying: () -> Unit = {}
    ): Result<InstalledModelStatus> = withContext(Dispatchers.IO) {
        val url = spec.downloadUrl
            ?: return@withContext Result.failure(
                IllegalStateException("لا يوجد رابط تنزيل رسمي لهذا النموذج. استخدم «استيراد محلي».")
            )
        if (!ModelManifestLoader.isUrlTrusted(url)) {
            return@withContext Result.failure(
                SecurityException("رابط التنزيل غير موثوق أو لا يستخدم HTTPS.")
            )
        }

        val tempFile = tempFileFor(spec)
        tempFile.parentFile?.mkdirs()
        var existingBytes = if (tempFile.isFile) tempFile.length() else 0L
        val expectedBytes = spec.expectedSizeBytes
        val bytesStillNeeded = if (expectedBytes > 0L) (expectedBytes - existingBytes).coerceAtLeast(0L) else spec.minExpectedBytes
        if (!hasEnoughSpaceFor(bytesStillNeeded)) {
            return@withContext Result.failure(
                IOException("لا توجد مساحة تخزين كافية على الجهاز لتنزيل هذا النموذج.")
            )
        }

        if (expectedBytes > 0L && existingBytes > expectedBytes) {
            tempFile.delete()
            existingBytes = 0L
        }

        return@withContext runCatching {
            val skipNetwork = expectedBytes > 0L && existingBytes == expectedBytes
            if (!skipNetwork) {
                val requestBuilder = Request.Builder().url(url).get()
                if (existingBytes > 0L) {
                    requestBuilder.addHeader("Range", "bytes=$existingBytes-")
                }
                httpClient.newCall(requestBuilder.build()).execute().use { response ->
                    val code = response.code
                    val isResume = code == 206 && existingBytes > 0L
                    if (code == 416) {
                        // Server says range exceeds file size — restart cleanly.
                        tempFile.delete()
                        throw IOException("إعادة بدء التنزيل من الصفر لأن الملف الجزئي غير مطابق.")
                    }
                    if (!response.isSuccessful && !isResume) {
                        throw IOException("فشل التنزيل (HTTP $code).")
                    }
                    val body = response.body ?: throw IOException("الاستجابة فارغة من الخادم.")
                    val contentLength = body.contentLength()
                    val totalBytes = when {
                        isResume && contentLength > 0L -> existingBytes + contentLength
                        contentLength > 0L -> contentLength
                        expectedBytes > 0L -> expectedBytes
                        else -> -1L
                    }

                    if (!isResume && existingBytes > 0L) {
                        // Server returned 200 OK instead of 206 — restart from byte 0 cleanly.
                        tempFile.delete()
                        existingBytes = 0L
                    }

                    var downloaded = existingBytes
                    var windowBytes = 0L
                    var windowStart = System.currentTimeMillis()
                    var lastEmit = 0L
                    var currentSpeed = 0L

                    body.byteStream().use { input ->
                        RandomAccessFile(tempFile, "rw").use { raf ->
                            raf.seek(existingBytes)
                            val buffer = ByteArray(32 * 1024)
                            while (true) {
                                if (isCancelled()) {
                                    // Preserve tempFile so HTTP Range can resume later!
                                    throw InterruptedIOExceptionPause()
                                }
                                val read = input.read(buffer)
                                if (read <= 0) break
                                raf.write(buffer, 0, read)
                                downloaded += read
                                windowBytes += read

                                val now = System.currentTimeMillis()
                                val elapsed = now - windowStart
                                if (elapsed >= 500L) {
                                    currentSpeed = (windowBytes * 1000L) / elapsed
                                    windowBytes = 0L
                                    windowStart = now
                                }
                                if (now - lastEmit >= 200L) {
                                    val prog = if (totalBytes > 0L) {
                                        (downloaded.toFloat() / totalBytes).coerceIn(0f, 0.99f)
                                    } else 0f
                                    onProgress(prog, downloaded, currentSpeed)
                                    lastEmit = now
                                }
                            }
                            raf.fd.sync()
                        }
                    }
                    val finalProg = if (totalBytes > 0L) (downloaded.toFloat() / totalBytes).coerceIn(0f, 0.99f) else 0.99f
                    onProgress(finalProg, downloaded, currentSpeed)
                }
            }

            // Verification & atomic installation stage.
            onVerifying()
            val pairedDict = spec.requiredDictId?.let { dictId ->
                ModelCatalog.byId(dictId)?.let { fileFor(it) }
            }
            val verify = verifier.verifyCandidateFile(
                candidate = tempFile,
                spec = spec,
                requireShaMatch = true,
                pairedDictFile = pairedDict,
                runRuntimeCheck = spec.fileExtension == "onnx"
            )
            if (!verify.isValid) {
                tempFile.delete()
                throw SecurityException(verify.errorMessage ?: "فشل التحقق من سلامة النموذج.")
            }

            val target = fileFor(spec)
            verifier.atomicInstall(tempFile, target)
            if (spec.fileExtension == "traineddata") {
                File(modelsRootDir, "runtime/tessdata").deleteRecursively()
            }

            val now = System.currentTimeMillis()
            writeMetadataSidecar(spec, ModelInstallSource.DOWNLOADED, target.length(), verify.sha256Hex)
            modelDao?.upsert(
                InstalledModelEntity(
                    modelId = spec.id,
                    version = spec.version,
                    source = ModelInstallSource.DOWNLOADED.name,
                    installState = InstalledModelState.INSTALLED.name,
                    localPath = target.absolutePath,
                    fileSizeBytes = target.length(),
                    expectedBytes = spec.expectedSizeBytes,
                    downloadedBytes = target.length(),
                    sha256 = verify.sha256Hex,
                    runtimeVersion = ModelCatalog.ONNX_RUNTIME_VERSION,
                    verifiedAt = now,
                    errorMessage = null,
                    updatedAt = now
                )
            )

            onProgress(1f, target.length(), 0L)
            InstalledModelStatus(
                spec = spec,
                state = InstalledModelState.INSTALLED,
                source = ModelInstallSource.DOWNLOADED,
                installedVersion = spec.version,
                fileSizeBytes = target.length(),
                downloadedBytes = target.length(),
                actualSha256 = verify.sha256Hex,
                progress = 1f,
                verifiedAtMillis = now
            )
        }
    }

    /**
     * Imports a user-selected model file offline using the zero-permission Android SAF picker.
     * Runs the exact same verification & atomic install pipeline as online downloads.
     */
    suspend fun importModelFromUri(
        spec: OnDeviceModelSpec,
        uri: Uri
    ): Result<InstalledModelStatus> = withContext(Dispatchers.IO) {
        val tempFile = File(tempDownloadsDir, "${spec.id}.import.part")
        if (tempFile.exists()) tempFile.delete()

        return@withContext runCatching {
            var copied = 0L
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(tempFile).use { output ->
                    val buffer = ByteArray(32 * 1024)
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        copied += read
                    }
                    output.flush()
                }
            } ?: throw IOException("تعذّر فتح الملف المختار.")

            val pairedDict = spec.requiredDictId?.let { dictId ->
                ModelCatalog.byId(dictId)?.let { fileFor(it) }
            }
            // For manual imports: allow compatible alternate exports if SHA doesn't match official
            // ONLY when structural checks & real ONNX Runtime smoke test pass!
            val strictVerify = verifier.verifyCandidateFile(
                candidate = tempFile,
                spec = spec,
                requireShaMatch = true,
                pairedDictFile = pairedDict,
                runRuntimeCheck = spec.fileExtension == "onnx"
            )
            val verify = if (strictVerify.isValid) {
                strictVerify
            } else {
                val structural = verifier.verifyCandidateFile(
                    candidate = tempFile,
                    spec = spec,
                    requireShaMatch = false,
                    pairedDictFile = pairedDict,
                    runRuntimeCheck = spec.fileExtension == "onnx"
                )
                if (structural.isValid) structural else strictVerify
            }
            if (!verify.isValid) {
                tempFile.delete()
                throw SecurityException(verify.errorMessage ?: "الملف المختار غير صالح أو لا يطابق النموذج.")
            }

            val target = fileFor(spec)
            verifier.atomicInstall(tempFile, target)
            if (spec.fileExtension == "traineddata") {
                File(modelsRootDir, "runtime/tessdata").deleteRecursively()
            }

            val now = System.currentTimeMillis()
            writeMetadataSidecar(spec, ModelInstallSource.IMPORTED, target.length(), verify.sha256Hex)
            modelDao?.upsert(
                InstalledModelEntity(
                    modelId = spec.id,
                    version = spec.version,
                    source = ModelInstallSource.IMPORTED.name,
                    installState = InstalledModelState.INSTALLED.name,
                    localPath = target.absolutePath,
                    fileSizeBytes = target.length(),
                    expectedBytes = spec.expectedSizeBytes,
                    downloadedBytes = target.length(),
                    sha256 = verify.sha256Hex,
                    runtimeVersion = ModelCatalog.ONNX_RUNTIME_VERSION,
                    verifiedAt = now,
                    errorMessage = null,
                    updatedAt = now
                )
            )

            InstalledModelStatus(
                spec = spec,
                state = InstalledModelState.INSTALLED,
                source = ModelInstallSource.IMPORTED,
                installedVersion = spec.version,
                fileSizeBytes = target.length(),
                downloadedBytes = target.length(),
                actualSha256 = verify.sha256Hex,
                progress = 1f,
                verifiedAtMillis = now
            )
        }.onFailure {
            if (tempFile.exists()) tempFile.delete()
        }
    }

    suspend fun deleteModel(spec: OnDeviceModelSpec): Result<Boolean> = withContext(Dispatchers.IO) {
        if (ActiveModelRegistry.isInUse(spec.id)) {
            return@withContext Result.failure(
                IllegalStateException("لا يمكن حذف النموذج لأنه مستخدم حاليًا في عملية معالجة مستند.")
            )
        }
        val file = fileFor(spec)
        val removed = if (file.exists()) file.delete() else false
        tempFileFor(spec).takeIf { it.exists() }?.delete()
        metadataSidecarFile(spec).takeIf { it.exists() }?.delete()
        if (spec.fileExtension == "traineddata") {
            File(modelsRootDir, "runtime/tessdata").deleteRecursively()
        }
        modelDao?.deleteById(spec.id)
        Result.success(removed)
    }

    fun computeSha256(file: File): String = verifier.computeSha256(file)

    private fun metadataSidecarFile(spec: OnDeviceModelSpec): File =
        File(metadataDir, "${spec.id}.meta")

    private fun writeMetadataSidecar(
        spec: OnDeviceModelSpec,
        source: ModelInstallSource,
        size: Long,
        sha256: String?
    ) {
        runCatching {
            val content = "${spec.version}|${source.name}|${sha256.orEmpty()}|$size"
            metadataSidecarFile(spec).writeText(content, Charsets.UTF_8)
        }
    }

    private fun readMetadataSidecar(spec: OnDeviceModelSpec): Triple<String, ModelInstallSource, String?>? {
        val f = metadataSidecarFile(spec)
        if (!f.isFile) return null
        return runCatching {
            val parts = f.readText(Charsets.UTF_8).split("|")
            val ver = parts.getOrNull(0).orEmpty().ifBlank { spec.version }
            val src = runCatching { ModelInstallSource.valueOf(parts.getOrNull(1).orEmpty()) }
                .getOrDefault(ModelInstallSource.PREINSTALLED)
            val sha = parts.getOrNull(2)?.takeIf { it.length == 64 }
            Triple(ver, src, sha)
        }.getOrNull()
    }

    private fun isFileHealthy(file: File, minBytes: Long): Boolean =
        file.isFile && file.length() >= minBytes

    class InterruptedIOExceptionPause : IOException("تم إيقاف التنزيل مؤقتًا.")
}
