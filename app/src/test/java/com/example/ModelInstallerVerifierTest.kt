package com.example

import com.example.data.ocr.ActiveModelRegistry
import com.example.data.ocr.ModelCatalog
import com.example.data.ocr.ModelFamily
import com.example.data.ocr.ModelInstallerVerifier
import com.example.data.ocr.OnDeviceModelSpec
import com.example.data.ocr.OnnxModelCheck
import com.example.data.ocr.OnnxRuntimeVerifier
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.security.MessageDigest

class ModelInstallerVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @After
    fun tearDown() {
        ActiveModelRegistry.resetForTest()
    }

    private fun sha256(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private val fakePassingRuntime = object : OnnxRuntimeVerifier {
        override fun verifyModel(modelFile: File, spec: OnDeviceModelSpec, dictLineCount: Int?): Result<OnnxModelCheck> =
            Result.success(OnnxModelCheck(listOf("x"), listOf("y"), 749L, smokeTestRan = true))
    }

    private val fakeFailingRuntime = object : OnnxRuntimeVerifier {
        override fun verifyModel(modelFile: File, spec: OnDeviceModelSpec, dictLineCount: Int?): Result<OnnxModelCheck> =
            Result.failure(IllegalStateException("Corrupt ONNX graph"))
    }

    @Test
    fun `rejects html error page and wrong sha256`() {
        val verifier = ModelInstallerVerifier(fakePassingRuntime)
        val htmlFile = tempFolder.newFile("bad.onnx").apply {
            writeText("<!DOCTYPE html><html><body>404 Not Found</body></html>")
        }
        val spec = ModelCatalog.onnxDet.copy(expectedSizeBytes = 0L, minExpectedBytes = 10L, expectedSha256 = null)
        val htmlRes = verifier.verifyCandidateFile(htmlFile, spec, requireShaMatch = false)
        assertFalse(htmlRes.isValid)
        assertTrue(htmlRes.errorMessage.orEmpty().contains("HTML"))

        val fakeProto = byteArrayOf(0x08, 0x07, 0x12, 0x04, 0x6F, 0x6E, 0x6E, 0x78) + ByteArray(64)
        val modelFile = tempFolder.newFile("mismatch.onnx").apply { writeBytes(fakeProto) }
        val shaSpec = spec.copy(
            expectedSizeBytes = fakeProto.size.toLong(),
            expectedSha256 = "0".repeat(64)
        )
        val shaRes = verifier.verifyCandidateFile(modelFile, shaSpec, requireShaMatch = true)
        assertFalse(shaRes.isValid)
        assertTrue(shaRes.errorMessage.orEmpty().contains("SHA-256"))
    }

    @Test
    fun `accepts valid onnx with matching sha256 and passes runtime smoke test`() {
        val verifier = ModelInstallerVerifier(fakePassingRuntime)
        val payload = byteArrayOf(0x08, 0x08, 0x12, 0x07) + ByteArray(256) { (it % 127).toByte() }
        val f = tempFolder.newFile("valid.onnx").apply { writeBytes(payload) }
        val spec = ModelCatalog.onnxRecArabic.copy(
            expectedSizeBytes = payload.size.toLong(),
            minExpectedBytes = 64L,
            expectedSha256 = sha256(payload)
        )
        val res = verifier.verifyCandidateFile(f, spec, requireShaMatch = true, runRuntimeCheck = true)
        assertTrue("Expected valid verification: ${res.errorMessage}", res.isValid)
        assertTrue(res.runtimeSmokeTested)
        assertEquals(sha256(payload), res.sha256Hex)
    }

    @Test
    fun `rejects onnx when runtime smoke test fails`() {
        val verifier = ModelInstallerVerifier(fakeFailingRuntime)
        val payload = byteArrayOf(0x08, 0x08, 0x12, 0x07) + ByteArray(128)
        val f = tempFolder.newFile("broken_graph.onnx").apply { writeBytes(payload) }
        val spec = ModelCatalog.onnxDet.copy(
            expectedSizeBytes = payload.size.toLong(),
            minExpectedBytes = 64L,
            expectedSha256 = sha256(payload)
        )
        val res = verifier.verifyCandidateFile(f, spec, requireShaMatch = true, runRuntimeCheck = true)
        assertFalse(res.isValid)
        assertTrue(res.errorMessage.orEmpty().contains("ONNX Runtime"))
    }

    @Test
    fun `validates utf8 dictionary line count and rejects empty dicts`() {
        val verifier = ModelInstallerVerifier(fakePassingRuntime)
        val goodDict = (1..30).joinToString("\n") { "c$it" }
        val goodFile = tempFolder.newFile("good_dict.txt").apply { writeText(goodDict, Charsets.UTF_8) }
        val dictSpec = OnDeviceModelSpec(
            id = "test_dict",
            family = ModelFamily.ONNX_DICT,
            titleAr = "dict",
            descriptionAr = "dict",
            languageCode = "ar",
            relativePath = "rec/dict.txt",
            approxSizeMb = 0.01f,
            expectedSizeBytes = goodFile.length(),
            minExpectedBytes = 10L,
            expectedSha256 = sha256(goodDict.toByteArray(Charsets.UTF_8)),
            fileExtension = "txt",
            postprocessing = ModelCatalog.onnxDictArabic.postprocessing.copy(expectedDictLines = 30)
        )
        val ok = verifier.verifyCandidateFile(goodFile, dictSpec, requireShaMatch = true)
        assertTrue(ok.isValid)
        assertEquals(30, ok.dictLineCount)

        val tinyFile = tempFolder.newFile("tiny_dict.txt").apply { writeText("a\nb\nc") }
        val bad = verifier.verifyCandidateFile(tinyFile, dictSpec.copy(expectedSizeBytes = 0L, minExpectedBytes = 1L, expectedSha256 = null), requireShaMatch = false)
        assertFalse(bad.isValid)
    }

    @Test
    fun `atomicInstall replaces target cleanly and removes temp file`() {
        val verifier = ModelInstallerVerifier(fakePassingRuntime)
        val dir = tempFolder.newFolder("perm")
        val target = File(dir, "model.onnx").apply { writeText("old-valid") }
        val temp = tempFolder.newFile("model.part").apply { writeText("new-verified") }

        verifier.atomicInstall(temp, target)
        assertTrue(target.isFile)
        assertEquals("new-verified", target.readText())
        assertFalse(temp.exists())
        assertFalse(File(dir, "model.onnx.bak").exists())
    }

    @Test
    fun `ActiveModelRegistry tracks nested locks accurately`() {
        val id = ModelCatalog.onnxRecArabic.id
        assertFalse(ActiveModelRegistry.isInUse(id))
        ActiveModelRegistry.acquire(listOf(id))
        assertTrue(ActiveModelRegistry.isInUse(id))
        ActiveModelRegistry.acquire(listOf(id))
        ActiveModelRegistry.release(listOf(id))
        assertTrue("Still held by outer lock", ActiveModelRegistry.isInUse(id))
        ActiveModelRegistry.release(listOf(id))
        assertFalse(ActiveModelRegistry.isInUse(id))
    }
}
