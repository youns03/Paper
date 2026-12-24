package com.example.data.remote

import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockStyle
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.PageType
import com.example.domain.model.TextDirection
import com.example.domain.model.TableData

/**
 * Conversion from backend wire DTOs to the app's domain models.
 *
 * Invariants preserved from the backend contract:
 * - Original extracted text is kept verbatim in both `text` and
 *   `originalText`; nothing is rewritten, reordered or "cleaned" here.
 * - Normalized bbox coordinates are clamped into 0..1 defensively.
 * - `readingOrder`, `confidence`, `language`, `direction` and `source`
 *   are carried through so the editor, quality checks and exports keep
 *   provenance information.
 * - Unknown backend block types degrade to paragraphs instead of crashing.
 */
object BackendMappers {

    fun toBoundingBox(bbox: List<Float>): BoundingBox {
        fun coord(index: Int, fallback: Float): Float =
            bbox.getOrNull(index)?.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: fallback
        val left = coord(0, 0f)
        val top = coord(1, 0f)
        var right = coord(2, 1f)
        var bottom = coord(3, 0.2f)
        if (right < left) right = left
        if (bottom < top) bottom = top
        return BoundingBox(left = left, top = top, right = right, bottom = bottom)
    }

    fun toBlockType(raw: String): BlockType = when (raw.lowercase()) {
        "heading", "heading_1", "h1" -> BlockType.HEADING_1
        "heading_2", "h2" -> BlockType.HEADING_2
        "heading_3", "h3" -> BlockType.HEADING_3
        "table" -> BlockType.TABLE
        "image" -> BlockType.IMAGE
        "quote" -> BlockType.QUOTE
        "list", "bullet_list" -> BlockType.BULLET_LIST
        "numbered_list" -> BlockType.NUMBERED_LIST
        "footnote" -> BlockType.FOOTNOTE
        "header" -> BlockType.HEADER
        "footer" -> BlockType.FOOTER
        else -> BlockType.PARAGRAPH
    }

    fun toPageType(source: String): PageType = when (source.lowercase()) {
        "digital_pdf_text" -> PageType.DIGITAL_TEXT
        "tesseract_ocr" -> PageType.SCANNED_IMAGE
        else -> PageType.MIXED
    }

    fun toDocumentBlock(block: BackendBlock): DocumentBlock {
        val direction = if (block.direction.equals("rtl", ignoreCase = true)) {
            TextDirection.RTL
        } else if (block.direction.equals("ltr", ignoreCase = true)) {
            TextDirection.LTR
        } else {
            TextDirection.AUTO
        }
        val type = toBlockType(block.type)
        val fontSize = when (type) {
            BlockType.HEADING_1 -> 20f
            BlockType.HEADING_2 -> 16f
            BlockType.HEADING_3 -> 14f
            else -> 13.5f
        }
        return DocumentBlock(
            id = block.id.ifBlank { java.util.UUID.randomUUID().toString() },
            type = type,
            text = block.text,
            originalText = block.originalText.ifBlank { block.text },
            language = block.language.ifBlank { "und" },
            confidence = block.confidence.takeIf { it.isFinite() }?.coerceIn(0f, 1f) ?: 0f,
            readingOrder = block.readingOrder,
            boundingBox = toBoundingBox(block.bbox),
            style = BlockStyle(
                fontSizeSp = fontSize,
                isBold = type == BlockType.HEADING_1 || type == BlockType.HEADING_2,
                alignment = BlockAlignment.START,
                direction = direction
            ),
            tableData = block.tableData?.let { table ->
                TableData(
                    rows = table.rows,
                    hasHeaderRow = table.hasHeaderRow,
                    isRtl = table.isRtl
                )
            },
            sourceNote = block.source.ifBlank { "backend" }
        )
    }

    fun toDocumentBlocks(page: BackendPage): List<DocumentBlock> =
        page.blocks
            .sortedBy { it.readingOrder }
            .map { toDocumentBlock(it) }

    fun averageConfidence(blocks: List<DocumentBlock>): Float =
        if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat()

    /**
     * Maps backend OCR language codes (`ara`, `fra`, `eng`) to the app's
     * short codes (`ar`, `fr`, `en`) used by detection/metadata, keeping
     * unknown/und values out of the detected-language set.
     */
    fun toAppLanguageCode(backendLanguage: String): String? = when (backendLanguage.lowercase()) {
        "ara", "ar" -> "ar"
        "fra", "fr" -> "fr"
        "eng", "en" -> "en"
        else -> null
    }

    fun detectedAppLanguages(pages: List<BackendPage>): List<String> =
        pages.flatMap { it.blocks }
            .mapNotNull { toAppLanguageCode(it.language) }
            .distinct()
}
