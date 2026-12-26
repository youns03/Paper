package com.example

import com.example.data.ocr.ModelCatalog
import com.example.data.ocr.ModelManifestLoader
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

class ModelManifestLoaderTest {

    @Test
    fun `asset manifest contains all 5 core PP-OCRv5 models with valid official metadata`() {
        val manifestFile = File("src/main/assets/model_manifest.json")
        assertTrue("Expected model_manifest.json in assets", manifestFile.isFile)
        val parsed = ModelManifestLoader.parseManifestJson(manifestFile.readText(Charsets.UTF_8))

        val requiredIds = listOf(
            "onnx_ppocrv5_det",
            "onnx_ppocrv5_ar_rec",
            "onnx_ppocrv5_ar_dict",
            "onnx_ppocrv5_latin_rec",
            "onnx_ppocrv5_latin_dict"
        )
        val byId = parsed.models.associateBy { it.id }
        for (id in requiredIds) {
            val spec = byId[id]
            assertNotNull("Missing model $id in manifest", spec)
            requireNotNull(spec)
            assertTrue("Non-HTTPS or untrusted URL for $id: ${spec.downloadUrl}", ModelManifestLoader.isUrlTrusted(spec.downloadUrl))
            assertTrue("Expected positive byte size for $id", spec.expectedSizeBytes > 0L)
            assertEquals("Expected 64-char SHA-256 for $id", 64, spec.expectedSha256?.length)
            assertEquals("Apache-2.0", spec.license)
        }
        assertEquals("onnx_ppocrv5_ar_dict", byId["onnx_ppocrv5_ar_rec"]?.requiredDictId)
        assertEquals("onnx_ppocrv5_latin_dict", byId["onnx_ppocrv5_latin_rec"]?.requiredDictId)
    }

    @Test
    fun `manifest rejects untrusted hosts, http urls, path traversal, and incompatible runtime versions`() {
        val maliciousJson = """
            {
              "schemaVersion": 1,
              "manifestVersion": "2099.1.1",
              "trustedHosts": ["huggingface.co"],
              "models": [
                {"id": "bad_http", "family": "ONNX_DET", "format": "onnx", "downloadUrl": "http://huggingface.co/a.onnx", "relativePath": "det/a.onnx", "fileSizeBytes": 1000},
                {"id": "bad_host", "family": "ONNX_DET", "format": "onnx", "downloadUrl": "https://evil.example.com/a.onnx", "relativePath": "det/a.onnx", "fileSizeBytes": 1000},
                {"id": "bad_path", "family": "ONNX_DET", "format": "onnx", "downloadUrl": "https://huggingface.co/a.onnx", "relativePath": "../../escape.onnx", "fileSizeBytes": 1000},
                {"id": "bad_runtime", "family": "ONNX_DET", "format": "onnx", "downloadUrl": "https://huggingface.co/a.onnx", "relativePath": "det/a.onnx", "fileSizeBytes": 1000, "requiredRuntimeVersion": "99.0.0"},
                {"id": "good", "family": "ONNX_DICT", "format": "txt", "downloadUrl": "https://huggingface.co/PaddlePaddle/dict.txt", "relativePath": "rec/dict.txt", "fileSizeBytes": 500, "requiredRuntimeVersion": "1.16.0"}
              ]
            }
        """.trimIndent()
        val parsed = ModelManifestLoader.parseManifestJson(maliciousJson)
        assertEquals(listOf("good"), parsed.models.map { it.id })
    }

    @Test
    fun `dependency expansion auto-includes paired dict and detector without duplicates`() {
        val chain = ModelCatalog.resolveWithDependencies(ModelCatalog.onnxRecArabic)
        val ids = chain.map { it.id }
        assertTrue(ids.contains(ModelCatalog.onnxDet.id))
        assertTrue(ids.contains(ModelCatalog.onnxDictArabic.id))
        assertTrue(ids.contains(ModelCatalog.onnxRecArabic.id))
        assertEquals(ids.size, ids.distinct().size)
    }

    @Test
    fun `url trust check blocks subdomains tricks and non-https schemes`() {
        assertTrue(ModelManifestLoader.isUrlTrusted("https://huggingface.co/PaddlePaddle/x/resolve/main/inference.onnx"))
        assertTrue(ModelManifestLoader.isUrlTrusted("https://raw.githubusercontent.com/PaddlePaddle/PaddleOCR/main/dict.txt"))
        assertFalse(ModelManifestLoader.isUrlTrusted("https://evil-huggingface.co/x.onnx"))
        assertFalse(ModelManifestLoader.isUrlTrusted("http://huggingface.co/x.onnx"))
        assertFalse(ModelManifestLoader.isUrlTrusted("file:///etc/passwd"))
    }
}
