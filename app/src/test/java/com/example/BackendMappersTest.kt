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

    @Test
    fun `schema v2 elements take priority and preserve table_v2 and engine version`() {
        val page = BackendPage(
            pageIndex = 0,
            schemaVersion = "2.0",
            engine = "paddleocr",
            engineVersion = "paddleocr-3.0",
            elements = listOf(
                BackendBlock(
                    id = "el-1",
                    pageIndex = 0,
                    type = "heading_1",
                    text = "تقرير المراجعة",
                    language = "ar",
                    direction = "rtl",
                    confidence = 0.96f,
                    readingOrder = 0,
                    source = "paddleocr_pp_structure_v3",
                    engineVersion = "paddleocr-3.0"
                ),
                BackendBlock(
                    id = "el-2",
                    pageIndex = 0,
                    type = "table",
                    direction = "rtl",
                    confidence = 0.91f,
                    readingOrder = 1,
                    source = "paddleocr_pp_structure_v3_table",
                    engineVersion = "paddleocr-3.0",
                    tableV2 = com.example.data.remote.BackendTableV2(
                        rowCount = 2,
                        columnCount = 2,
                        hasHeaderRow = true,
                        isRtl = true,
                        confidence = 0.91f,
                        rows = listOf(listOf("البند", "القيمة"), listOf("خادم", "500")),
                        cells = listOf(
                            com.example.data.remote.BackendTableCell(0, 0, "البند", 1, 1, true, "rtl", 0.91f)
                        ),
                        warnings = listOf("table_has_merged_cells")
                    )
                ),
                BackendBlock(
                    id = "el-3",
                    pageIndex = 0,
                    type = "unknown_region",
                    text = "بيانات غير واضحة",
                    language = "ar",
                    direction = "rtl",
                    confidence = 0.42f,
                    readingOrder = 2,
                    source = "paddleocr_pp_structure_v3",
                    engineVersion = "paddleocr-3.0",
                    warnings = listOf("low_confidence_table_preserved_as_unknown_region")
                )
            ),
            blocks = listOf(
                BackendBlock(id = "legacy", text = "should be shadowed by v2 elements")
            )
        )
        val mapped = BackendMappers.toDocumentBlocks(page)
        assertEquals(3, mapped.size)
        assertEquals(BlockType.HEADING_1, mapped[0].type)
        assertEquals("paddleocr_pp_structure_v3:paddleocr-3.0", mapped[0].sourceNote)
        assertEquals(BlockType.TABLE, mapped[1].type)
        assertEquals(listOf(listOf("البند", "القيمة"), listOf("خادم", "500")), mapped[1].tableData?.rows)
        assertEquals(BlockType.PARAGRAPH, mapped[2].type)
        assertTrue(mapped[2].text.contains("منطقة غير مؤكدة"))
        assertTrue(mapped[2].text.contains("بيانات غير واضحة"))
        assertTrue(mapped[2].sourceNote.contains("low_confidence_table_preserved_as_unknown_region"))
    }

    @Test
    fun `moshi parses schema v2 engines status response`() {
        val json = """
            {
              "configured_primary": "auto",
              "configured_fallback": "none",
              "active_primary": "paddleocr",
              "active_fallback": null,
              "ready_for_scanned_ocr": true,
              "gpu_available": false,
              "engines": {
                "paddleocr": {
                  "name": "paddleocr",
                  "version": "paddleocr-3.0",
                  "available": true,
                  "supports_layout": true,
                  "supports_tables": true,
                  "hardware": "cpu"
                }
              }
            }
        """.trimIndent()
        val moshi = Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        val status = moshi.adapter(com.example.data.remote.BackendEnginesStatus::class.java).fromJson(json)
        assertEquals("paddleocr", status?.activePrimary)
        assertTrue(status?.readyForScannedOcr == true)
        assertTrue(status?.engines?.get("paddleocr")?.supportsTables == true)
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
