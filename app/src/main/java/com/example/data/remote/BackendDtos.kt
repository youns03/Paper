package com.example.data.remote

import com.squareup.moshi.Json
import com.squareup.moshi.JsonClass

/**
 * Wire DTOs for the Paper document backend (FastAPI).
 *
 * These mirror the JSON contract produced by `backend/app/main.py` exactly:
 * - `POST /documents`            -> [BackendDocument]
 * - `POST /documents/{id}/analyze` / `GET /jobs/{id}` -> [BackendJob]
 * - `GET /documents/{id}/structure` -> [BackendStructure]
 * - `GET /health`                -> [BackendHealth]
 *
 * The backend is the source of truth for OCR/layout results; the app keeps
 * its own domain models ([com.example.domain.model.ProjectDocument] etc.)
 * and converts through `BackendMappers`, so the wire format can evolve
 * independently of the editor model.
 */

@JsonClass(generateAdapter = true)
data class BackendHealth(
    val status: String = "",
    val service: String = ""
)

@JsonClass(generateAdapter = true)
data class BackendSession(
    val authenticated: Boolean = false
)

@JsonClass(generateAdapter = true)
data class BackendEngineDetail(
    val name: String = "",
    val version: String = "",
    val available: Boolean = false,
    @Json(name = "supports_layout") val supportsLayout: Boolean = false,
    @Json(name = "supports_tables") val supportsTables: Boolean = false,
    val hardware: String = "cpu"
)

@JsonClass(generateAdapter = true)
data class BackendEnginesStatus(
    @Json(name = "configured_primary") val configuredPrimary: String = "auto",
    @Json(name = "configured_fallback") val configuredFallback: String = "none",
    @Json(name = "active_primary") val activePrimary: String? = null,
    @Json(name = "active_fallback") val activeFallback: String? = null,
    @Json(name = "ready_for_scanned_ocr") val readyForScannedOcr: Boolean = false,
    @Json(name = "gpu_available") val gpuAvailable: Boolean = false,
    val engines: Map<String, BackendEngineDetail> = emptyMap()
)

@JsonClass(generateAdapter = true)
data class BackendDocument(
    val id: String = "",
    val filename: String = "",
    @Json(name = "media_type") val mediaType: String = "",
    @Json(name = "size_bytes") val sizeBytes: Long = 0L,
    @Json(name = "page_count") val pageCount: Int = 0,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "has_structure") val hasStructure: Boolean = false
)

@JsonClass(generateAdapter = true)
data class BackendJob(
    val id: String = "",
    @Json(name = "document_id") val documentId: String = "",
    /** queued | running | completed | completed_with_errors | failed | cancelled */
    val status: String = "",
    val progress: Float = 0f,
    val stage: String = "",
    val error: String? = null,
    val result: BackendStructure? = null,
    @Json(name = "created_at") val createdAt: String = "",
    @Json(name = "updated_at") val updatedAt: String = ""
) {
    val isTerminal: Boolean
        get() = status == "completed" || status == "completed_with_errors" ||
            status == "failed" || status == "cancelled"

    val isFailed: Boolean
        get() = status == "failed"
}

@JsonClass(generateAdapter = true)
data class BackendStructure(
    @Json(name = "schema_version") val schemaVersion: String = "",
    @Json(name = "document_id") val documentId: String = "",
    @Json(name = "source_filename") val sourceFilename: String = "",
    @Json(name = "page_count") val pageCount: Int = 0,
    val pages: List<BackendPage> = emptyList(),
    @Json(name = "pages_paged") val pagesPaged: Boolean = false
)

@JsonClass(generateAdapter = true)
data class BackendPage(
    val id: String = "",
    @Json(name = "schema_version") val schemaVersion: String = "1.0",
    @Json(name = "page_index") val pageIndex: Int = 0,
    val width: Float = 0f,
    val height: Float = 0f,
    val rotation: Int = 0,
    val direction: String = "rtl",
    /** digital_pdf_text | tesseract_ocr | paddleocr_pp_structure_v3 | unprocessed */
    val source: String = "",
    val engine: String = "",
    @Json(name = "engine_version") val engineVersion: String = "",
    @Json(name = "confidence_avg") val confidenceAvg: Float = 0f,
    val warnings: List<String> = emptyList(),
    val elements: List<BackendBlock> = emptyList(),
    val blocks: List<BackendBlock> = emptyList(),
    val error: String? = null
)

@JsonClass(generateAdapter = true)
data class BackendTableCell(
    val row: Int = 0,
    val column: Int = 0,
    val text: String = "",
    @Json(name = "row_span") val rowSpan: Int = 1,
    @Json(name = "column_span") val columnSpan: Int = 1,
    @Json(name = "is_header") val isHeader: Boolean = false,
    val direction: String = "ltr",
    val confidence: Float = 0f
)

@JsonClass(generateAdapter = true)
data class BackendTableV2(
    @Json(name = "row_count") val rowCount: Int = 0,
    @Json(name = "column_count") val columnCount: Int = 0,
    @Json(name = "has_header_row") val hasHeaderRow: Boolean = true,
    @Json(name = "is_rtl") val isRtl: Boolean = false,
    val confidence: Float = 0f,
    val cells: List<BackendTableCell> = emptyList(),
    val rows: List<List<String>> = emptyList(),
    val warnings: List<String> = emptyList()
)

@JsonClass(generateAdapter = true)
data class BackendTableData(
    val rows: List<List<String>> = emptyList(),
    @Json(name = "has_header_row") val hasHeaderRow: Boolean = true,
    @Json(name = "is_rtl") val isRtl: Boolean = false
)

@JsonClass(generateAdapter = true)
data class BackendBlock(
    val id: String = "",
    @Json(name = "page_index") val pageIndex: Int = 0,
    /**
     * Backend block/element type ("paragraph", "heading", "heading_1", "table", "unknown_region", etc.).
     * Kept as a raw string so new backend types never crash older apps.
     */
    val type: String = "paragraph",
    val text: String = "",
    @Json(name = "original_text") val originalText: String = "",
    /** ar | fr | en | und */
    val language: String = "und",
    /** rtl | ltr */
    val direction: String = "ltr",
    val confidence: Float = 0f,
    @Json(name = "reading_order") val readingOrder: Int = 0,
    /** Normalized [left, top, right, bottom] in 0..1 relative to the page. */
    val bbox: List<Float> = emptyList(),
    /** digital_pdf_text | digital_pdf_table | tesseract_ocr | paddleocr_pp_structure_v3 */
    val source: String = "",
    @Json(name = "engine_version") val engineVersion: String = "",
    @Json(name = "table_data") val tableData: BackendTableData? = null,
    @Json(name = "table_v2") val tableV2: BackendTableV2? = null,
    val warnings: List<String> = emptyList()
)

/** Error envelope returned by FastAPI (`{"detail": "..."}`), or a local fallback. */
@JsonClass(generateAdapter = true)
data class BackendError(
    val detail: String = ""
)
