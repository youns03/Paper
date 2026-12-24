package com.example

import com.example.core.prefs.isUsableBackendBaseUrl
import com.example.core.prefs.normalizeBackendBaseUrl
import com.example.data.remote.BackendBlock
import com.example.data.remote.BackendMappers
import com.example.data.remote.BackendPage
import com.example.domain.model.BlockType
import com.example.domain.model.TextDirection
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class BackendMappersTest {

    @Test
    fun `bbox is clamped into normalized range`() {
        val box = BackendMappers.toBoundingBox(listOf(-0.5f, 0.1f, 1.7f, 0.4f))
        assertEquals(0f, box.left, 0.0001f)
        assertEquals(0.1f, box.top, 0.0001f)
        assertEquals(1f, box.right, 0.0001f)
        assertEquals(0.4f, box.bottom, 0.0001f)
    }

    @Test
    fun `missing bbox values fall back to safe defaults`() {
        val box = BackendMappers.toBoundingBox(emptyList())
        assertEquals(0f, box.left, 0.0001f)
        assertEquals(0f, box.top, 0.0001f)
        assertEquals(1f, box.right, 0.0001f)
        assertEquals(0.2f, box.bottom, 0.0001f)
    }

    @Test
    fun `rtl arabic block keeps direction language and source`() {
        val block = BackendMappers.toDocumentBlock(
            BackendBlock(
                id = "b1",
                pageIndex = 0,
                type = "paragraph",
                text = "مرحبا بالعالم",
                originalText = "مرحبا بالعالم",
                language = "ar",
                direction = "rtl",
                confidence = 0.87f,
                readingOrder = 2,
                bbox = listOf(0.1f, 0.2f, 0.9f, 0.3f),
                source = "tesseract_ocr"
            )
        )
        assertEquals(BlockType.PARAGRAPH, block.type)
        assertEquals(TextDirection.RTL, block.style.direction)
        assertEquals("ar", block.language)
        assertEquals(0.87f, block.confidence, 0.0001f)
        assertEquals(2, block.readingOrder)
        assertEquals("tesseract_ocr", block.sourceNote)
        assertEquals("مرحبا بالعالم", block.originalText)
    }

    @Test
    fun `digital PDF table maps rows and RTL metadata`() {
        val block = BackendMappers.toDocumentBlock(
            BackendBlock(
                id = "table-1",
                type = "table",
                source = "digital_pdf_table",
                direction = "rtl",
                tableData = com.example.data.remote.BackendTableData(
                    rows = listOf(listOf("المادة", "القيمة"), listOf("أ", "١٢")),
                    hasHeaderRow = true,
                    isRtl = true
                )
            )
        )
        assertEquals(BlockType.TABLE, block.type)
        assertEquals(listOf(listOf("المادة", "القيمة"), listOf("أ", "١٢")), block.tableData?.rows)
        assertEquals(true, block.tableData?.hasHeaderRow)
        assertEquals(true, block.tableData?.isRtl)
        assertEquals("digital_pdf_table", block.sourceNote)
    }

    @Test
    fun `unknown backend block type degrades to paragraph`() {
        assertEquals(BlockType.PARAGRAPH, BackendMappers.toBlockType("mystery_type"))
        assertEquals(BlockType.HEADING_1, BackendMappers.toBlockType("heading"))
        assertEquals(BlockType.TABLE, BackendMappers.toBlockType("table"))
    }

    @Test
    fun `blocks are sorted by reading order`() {
        val page = BackendPage(
            pageIndex = 0,
            blocks = listOf(
                BackendBlock(id = "c", readingOrder = 2, text = "third"),
                BackendBlock(id = "a", readingOrder = 0, text = "first"),
                BackendBlock(id = "b", readingOrder = 1, text = "second")
            )
        )
        assertEquals(listOf("a", "b", "c"), BackendMappers.toDocumentBlocks(page).map { it.id })
    }

    @Test
    fun `backend language codes map to app codes`() {
        assertEquals("ar", BackendMappers.toAppLanguageCode("ara"))
        assertEquals("fr", BackendMappers.toAppLanguageCode("fra"))
        assertEquals("en", BackendMappers.toAppLanguageCode("eng"))
        assertNull(BackendMappers.toAppLanguageCode("und"))
        assertNull(BackendMappers.toAppLanguageCode("deu"))
    }

    @Test
    fun `moshi parses backend structure contract`() {
        val json = """
            {
              "schema_version": "1.0",
              "document_id": "doc-1",
              "source_filename": "sample.pdf",
              "page_count": 1,
              "pages": [{
                "id": "p1",
                "page_index": 0,
                "width": 595,
                "height": 842,
                "source": "digital_pdf_text",
                "blocks": [{
                  "id": "b1",
                  "page_index": 0,
                  "type": "heading",
                  "text": "A real digital paragraph for extraction 2026.",
                  "original_text": "A real digital paragraph for extraction 2026.",
                  "language": "en",
                  "direction": "ltr",
                  "confidence": 1.0,
                  "reading_order": 0,
                  "bbox": [0.1, 0.1, 0.8, 0.2],
                  "source": "digital_pdf_text",
                  "table_data": null
                }],
                "error": null
              }]
            }
        """.trimIndent()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val structure = moshi.adapter(com.example.data.remote.BackendStructure::class.java).fromJson(json)
        assertEquals("doc-1", structure?.documentId)
        assertEquals(1, structure?.pages?.size)
        val mapped = BackendMappers.toDocumentBlocks(structure!!.pages[0])
        assertEquals(1, mapped.size)
        assertEquals(BlockType.HEADING_1, mapped[0].type)
        assertEquals("A real digital paragraph for extraction 2026.", mapped[0].text)
    }
}

class BackendBaseUrlTest {

    @Test
    fun `https public url is accepted and normalized with trailing slash`() {
        assertEquals("https://paper.example.com/", normalizeBackendBaseUrl("https://paper.example.com"))
        assertEquals("https://paper.example.com/api/", normalizeBackendBaseUrl("https://paper.example.com/api"))
    }

    @Test
    fun `http public url is rejected`() {
        assertNull(normalizeBackendBaseUrl("http://paper.example.com"))
        assertFalse(isUsableBackendBaseUrl("http://8.8.8.8:8000"))
    }

    @Test
    fun `http local development hosts are accepted`() {
        assertEquals("http://10.0.2.2:8000/", normalizeBackendBaseUrl("http://10.0.2.2:8000"))
        assertEquals("http://127.0.0.1:8000/", normalizeBackendBaseUrl("http://127.0.0.1:8000/"))
        assertEquals("http://192.168.1.50:8000/", normalizeBackendBaseUrl("http://192.168.1.50:8000"))
    }

    @Test
    fun `blank and malformed urls are rejected`() {
        assertNull(normalizeBackendBaseUrl(""))
        assertNull(normalizeBackendBaseUrl("   "))
        assertNull(normalizeBackendBaseUrl("not-a-url"))
        assertNull(normalizeBackendBaseUrl("ftp://paper.example.com"))
        assertNull(normalizeBackendBaseUrl("https://user:pass@paper.example.com"))
    }
}
