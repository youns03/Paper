package com.example.data.ocr

import ai.onnxruntime.OnnxTensor
import ai.onnxruntime.OrtEnvironment
import ai.onnxruntime.OrtSession
import ai.onnxruntime.TensorInfo
import java.io.File
import java.io.FileInputStream
import java.nio.FloatBuffer
import java.security.MessageDigest

data class ModelVerificationResult(
    val isValid: Boolean,
    val actualSizeBytes: Long,
    val sha256Hex: String,
    val dictLineCount: Int? = null,
    val outputLastDim: Long? = null,
    val runtimeSmokeTested: Boolean = false,
    val errorMessage: String? = null
)

/**
 * Abstraction for verifying ONNX model loading & smoke inference.
 * Defaults to real ONNX Runtime Android verification; can be faked cleanly in JVM unit tests.
 */
interface OnnxRuntimeVerifier {
    fun verifyModel(
        modelFile: File,
        spec: OnDeviceModelSpec,
        dictLineCount: Int?
    ): Result<OnnxModelCheck>
}

data class OnnxModelCheck(
    val inputNames: List<String>,
    val outputNames: List<String>,
    val outputLastDim: Long?,
    val smokeTestRan: Boolean
)

/**
 * Real on-device ONNX Runtime verifier:
 * 1. Loads the model graph into an [OrtSession].
 * 2. Checks output tensor rank & class count compatibility with the paired dictionary.
 * 3. Runs a real lightweight dummy inference tensor to confirm the model executes cleanly on device.
 */
object RealOnnxRuntimeVerifier : OnnxRuntimeVerifier {
    override fun verifyModel(
        modelFile: File,
        spec: OnDeviceModelSpec,
        dictLineCount: Int?
    ): Result<OnnxModelCheck> = runCatching {
        val env = OrtEnvironment.getEnvironment()
        runCatching { env.setTelemetry(false) }

        val options = OrtSession.SessionOptions().apply {
            setIntraOpNumThreads(1)
            setOptimizationLevel(OrtSession.SessionOptions.OptLevel.BASIC_OPT)
        }
        options.use { opts ->
            env.createSession(modelFile.absolutePath, opts).use { session ->
                val inputName = session.inputNames.firstOrNull()
                    ?: throw IllegalStateException("ملف ONNX لا يحتوي على مدخلات صالحة.")
                val outputName = session.outputNames.firstOrNull()
                    ?: throw IllegalStateException("ملف ONNX لا يحتوي على مخرجات صالحة.")
                val outputInfo = session.outputInfo[outputName]?.info as? TensorInfo
                val outShape = outputInfo?.shape
                val outputLastDim = outShape?.lastOrNull()?.takeIf { it > 0L }

                // Compatibility check against paired CTC dictionary (dict.size + blank [+ optional space]).
                val expectedDict = dictLineCount ?: spec.postprocessing.expectedDictLines
                if (spec.postprocessing.type == "CTCLabelDecode" &&
                    expectedDict != null &&
                    outputLastDim != null
                ) {
                    val diff = outputLastDim - expectedDict
                    if (diff !in 1L..2L) {
                        throw IllegalStateException(
                            "عدم توافق بين مخرجات النموذج ($outputLastDim) وحجم القاموس ($expectedDict)."
                        )
                    }
                }

                // Real lightweight smoke inference test on a valid dummy input tensor.
                val shape = buildSmokeInputShape(spec)
                val totalElements = shape.fold(1L) { acc, d -> acc * d }.toInt()
                val buf = FloatBuffer.allocate(totalElements)
                var smokeRan = false
                OnnxTensor.createTensor(env, buf, shape).use { tensor ->
                    session.run(mapOf(inputName to tensor)).use { results ->
                        if (results.size() <= 0) {
                            throw IllegalStateException("فشل اختبار الاستدلال: المخرجات فارغة.")
                        }
                        smokeRan = true
                    }
                }

                OnnxModelCheck(
                    inputNames = session.inputNames.toList(),
                    outputNames = session.outputNames.toList(),
                    outputLastDim = outputLastDim,
                    smokeTestRan = smokeRan
                )
            }
        }
    }

    private fun buildSmokeInputShape(spec: OnDeviceModelSpec): LongArray = when (spec.family) {
        ModelFamily.ONNX_REC_AR, ModelFamily.ONNX_REC_LATIN -> longArrayOf(1L, 3L, 48L, 64L)
        ModelFamily.ONNX_DET -> longArrayOf(1L, 3L, 64L, 64L)
        ModelFamily.ONNX_ORIENTATION -> longArrayOf(1L, 3L, 224L, 224L)
        ModelFamily.ONNX_TABLE -> longArrayOf(1L, 3L, 128L, 128L)
        ModelFamily.ONNX_LAYOUT -> longArrayOf(1L, 3L, 320L, 320L)
        else -> longArrayOf(1L, 3L, 48L, 64L)
    }
}

/**
 * Multi-step secure model installer & verifier:
 * 1. Completeness & size validation.
 * 2. SHA-256 verification against trusted manifest digest (strict when expectedSha256 is present).
 * 3. Format/structure inspection (rejects HTML/JSON error pages, truncated files, malformed dicts).
 * 4. Optional real ONNX Runtime graph load + dictionary compatibility + smoke inference test.
 * 5. Atomic install preserving any existing working model on failure.
 */
class ModelInstallerVerifier(
    private val onnxVerifier: OnnxRuntimeVerifier = RealOnnxRuntimeVerifier
) {

    fun verifyCandidateFile(
        candidate: File,
        spec: OnDeviceModelSpec,
        requireShaMatch: Boolean = true,
        pairedDictFile: File? = null,
        runRuntimeCheck: Boolean = true
    ): ModelVerificationResult {
        if (!candidate.isFile || candidate.length() <= 0L) {
            return failure(0L, "", "الملف غير موجود أو فارغ.")
        }

        val size = candidate.length()
        if (spec.expectedSizeBytes > 0L && requireShaMatch && !spec.expectedSha256.isNullOrBlank()) {
            // Exact byte size check when installing official manifest artifact.
            if (size != spec.expectedSizeBytes) {
                return failure(
                    size,
                    "",
                    "حجم الملف ($size بايت) لا يطابق الحجم الرسمي المتوقع (${spec.expectedSizeBytes} بايت)."
                )
            }
        } else if (size < spec.minExpectedBytes) {
            return failure(
                size,
                "",
                "حجم الملف غير مكتمل أو أصغر من الحد الأدنى المطلوب (${spec.minExpectedBytes} بايت)."
            )
        }

        val sha256 = computeSha256(candidate)
        val expectedSha = spec.expectedSha256?.trim()?.lowercase()
        if (requireShaMatch && !expectedSha.isNullOrBlank() && sha256 != expectedSha) {
            return failure(
                size,
                sha256,
                "فشل التحقق من بصمة SHA-256. قد يكون الملف تالفًا أو من إصدار مختلف."
            )
        }

        // Format and structural checks (reject HTML/XML/JSON error responses).
        if (looksLikeWebErrorPage(candidate)) {
            return failure(size, sha256, "الملف المحمّل عبارة عن صفحة خطأ HTML/JSON وليس نموذجًا صالحًا.")
        }

        var dictLineCount: Int? = null
        when (spec.fileExtension.lowercase()) {
            "txt" -> {
                val lines = runCatching { candidate.readLines(Charsets.UTF_8) }.getOrNull()
                    ?: return failure(size, sha256, "تعذّر قراءة ملف القاموس بترميز UTF-8.")
                val nonEmpty = lines.count { it.isNotEmpty() }
                if (nonEmpty < 20) {
                    return failure(size, sha256, "ملف القاموس يحتوي على عدد غير كافٍ من الأحرف ($nonEmpty).")
                }
                val expectedLines = spec.postprocessing.expectedDictLines
                if (requireShaMatch && expectedLines != null && lines.size != expectedLines) {
                    return failure(
                        size,
                        sha256,
                        "عدد أسطر القاموس (${lines.size}) لا يطابق الإصدار المتوقع ($expectedLines)."
                    )
                }
                dictLineCount = lines.size
            }
            "onnx" -> {
                if (!looksLikeBinaryProtobuf(candidate)) {
                    return failure(size, sha256, "بنية ملف ONNX غير صالحة.")
                }
                if (pairedDictFile != null && pairedDictFile.isFile) {
                    dictLineCount = runCatching { pairedDictFile.readLines(Charsets.UTF_8).size }.getOrNull()
                }
                if (runRuntimeCheck) {
                    val runtimeResult = onnxVerifier.verifyModel(candidate, spec, dictLineCount)
                    val check = runtimeResult.getOrElse { err ->
                        return failure(
                            size,
                            sha256,
                            "فشل تحميل النموذج أو اختبار الاستدلال في ONNX Runtime: ${err.localizedMessage ?: err.javaClass.simpleName}"
                        )
                    }
                    return ModelVerificationResult(
                        isValid = true,
                        actualSizeBytes = size,
                        sha256Hex = sha256,
                        dictLineCount = dictLineCount,
                        outputLastDim = check.outputLastDim,
                        runtimeSmokeTested = check.smokeTestRan
                    )
                }
            }
            "traineddata" -> {
                if (!looksLikeBinaryFile(candidate)) {
                    return failure(size, sha256, "بنية ملف traineddata غير صالحة.")
                }
            }
        }

        return ModelVerificationResult(
            isValid = true,
            actualSizeBytes = size,
            sha256Hex = sha256,
            dictLineCount = dictLineCount,
            runtimeSmokeTested = false
        )
    }

    /**
     * Atomically promotes [verifiedTempFile] to [targetFile] without risking partial writes
     * or corrupting an existing valid model.
     */
    fun atomicInstall(verifiedTempFile: File, targetFile: File) {
        val parent = targetFile.parentFile ?: throw IOExceptionWithContext("مسار التخزين غير صالح.")
        if (!parent.exists()) parent.mkdirs()

        val backupFile = File(parent, "${targetFile.name}.bak")
        if (backupFile.exists()) backupFile.delete()

        val hadExisting = targetFile.exists()
        if (hadExisting) {
            targetFile.renameTo(backupFile)
        }

        val moved = verifiedTempFile.renameTo(targetFile) || run {
            try {
                verifiedTempFile.copyTo(targetFile, overwrite = true)
                verifiedTempFile.delete()
                true
            } catch (_: Exception) {
                false
            }
        }

        if (!moved) {
            if (hadExisting && backupFile.exists()) {
                backupFile.renameTo(targetFile)
            }
            throw IOExceptionWithContext("تعذّر نقل النموذج إلى التخزين الدائم.")
        }

        if (backupFile.exists()) {
            backupFile.delete()
        }
    }

    fun computeSha256(file: File): String {
        val digest = MessageDigest.getInstance("SHA-256")
        FileInputStream(file).use { input ->
            val buffer = ByteArray(32 * 1024)
            while (true) {
                val read = input.read(buffer)
                if (read <= 0) break
                digest.update(buffer, 0, read)
            }
        }
        return digest.digest().joinToString("") { "%02x".format(it) }
    }

    private fun looksLikeWebErrorPage(file: File): Boolean {
        val head = readHeaderBytes(file, 256)
        if (head.isEmpty()) return true
        val prefix = String(head, Charsets.UTF_8).trimStart().lowercase()
        return prefix.startsWith("<!doctype html") ||
            prefix.startsWith("<html") ||
            prefix.startsWith("<?xml") ||
            (prefix.startsWith("{") && (prefix.contains("\"error\"") || prefix.contains("\"message\"")))
    }

    private fun looksLikeBinaryProtobuf(file: File): Boolean {
        val head = readHeaderBytes(file, 64)
        if (head.size < 8) return false
        // Standard ONNX protobuf starts with ir_version (field 1, varint tag 0x08) or another valid protobuf field tag.
        val first = head[0].toInt() and 0xFF
        val wireType = first and 0x07
        val fieldNumber = first shr 3
        return fieldNumber in 1..20 && wireType in setOf(0, 2)
    }

    private fun looksLikeBinaryFile(file: File): Boolean {
        val head = readHeaderBytes(file, 64)
        return head.size >= 16
    }

    private fun readHeaderBytes(file: File, maxBytes: Int): ByteArray {
        val size = minOf(maxBytes.toLong(), file.length()).toInt()
        if (size <= 0) return ByteArray(0)
        val out = ByteArray(size)
        FileInputStream(file).use { input ->
            val read = input.read(out)
            return if (read == size) out else if (read > 0) out.copyOf(read) else ByteArray(0)
        }
    }

    private fun failure(size: Long, sha: String, msg: String) = ModelVerificationResult(
        isValid = false,
        actualSizeBytes = size,
        sha256Hex = sha,
        errorMessage = msg
    )

    private class IOExceptionWithContext(message: String) : java.io.IOException(message)
}
