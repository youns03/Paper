package com.example.data.export

import com.example.data.ocr.ExtractionCompletenessValidator
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.ProjectDocument
import com.example.domain.model.TextDirection
import kotlin.math.max

/**
 * Pure-Kotlin dynamic pagination engine for [com.example.domain.model.ReconstructionMode.FULL_TEXT_REFLOW].
 *
 * Guarantees:
 * - Zero forced page breaks between source pages: text flows continuously based on real available height.
 * - Long paragraphs split cleanly at exact line boundaries across pages with zero clipped or lost text.
 * - Headings are kept with the following content line/element when space allows (orphan guard).
 * - Tables measure multi-line cell heights per row, never split a single row mid-row, and repeat
 *   the header row at the top of each continuation page.
 * - Only legitimately cropped figures are emitted; full-page fallback images are strictly excluded.
 */
object ReflowPaginationEngine {

    /**
     * Abstraction over shaped text line breaking so Android uses `StaticLayout` while JVM tests
     * can inject a deterministic line-breaker without Android runtime dependencies.
     */
    interface TextMeasurer {
        fun breakIntoLines(
            text: String,
            style: ReflowTextStyle,
            maxWidthPt: Float
        ): List<MeasuredLine>

        fun measureHeight(
            text: String,
            style: ReflowTextStyle,
            maxWidthPt: Float
        ): Float
    }

    data class ReflowTextStyle(
        val blockType: BlockType,
        val fontSizePt: Float,
        val isBold: Boolean,
        val alignment: BlockAlignment,
        val direction: TextDirection,
        val spacingAfterPt: Float,
        val lineSpacingMult: Float = 1.25f,
        val lineSpacingExtraPt: Float = 2f
    )

    data class MeasuredLine(
        val text: String,
        val heightPt: Float
    )

    data class ReflowConfig(
        val contentWidthPt: Float,
        val contentHeightPt: Float,
        val fontScale: Float = 1f,
        val showHeadingRule: Boolean = false,
        val includeImages: Boolean = true,
        val tableRowVerticalPadPt: Float = 10f,
        val tableFontSizePt: Float = 9.5f,
        val quoteHorizontalPadPt: Float = 12f,
        val quoteVerticalPadPt: Float = 9f,
        val imageHeightResolver: (path: String, maxWidthPt: Float) -> Pair<Float, Float>? = { _, _ -> null }
    )

    sealed class ReflowItem {
        abstract val heightPt: Float

        data class TextSlice(
            val blockId: String,
            val blockType: BlockType,
            val text: String,
            val style: ReflowTextStyle,
            val isContinuation: Boolean,
            val isLastSliceOfBlock: Boolean,
            val drawHeadingRule: Boolean,
            override val heightPt: Float
        ) : ReflowItem()

        data class QuoteSlice(
            val blockId: String,
            val text: String,
            val style: ReflowTextStyle,
            val isContinuation: Boolean,
            val isLastSliceOfBlock: Boolean,
            override val heightPt: Float
        ) : ReflowItem()

        data class TableSegment(
            val blockId: String,
            val title: String?,
            val isRtl: Boolean,
            val hasHeaderRow: Boolean,
            val colCount: Int,
            val rows: List<TableRowSlice>,
            val isContinuation: Boolean,
            override val heightPt: Float
        ) : ReflowItem()

        data class FigureItem(
            val blockId: String,
            val imagePath: String,
            val widthPt: Float,
            val heightDrawPt: Float,
            val caption: String?,
            val direction: TextDirection,
            override val heightPt: Float
        ) : ReflowItem()
    }

    data class TableRowSlice(
        val cells: List<String>,
        val heightPt: Float,
        val isHeader: Boolean
    )

    data class ReflowPage(
        val pageNumber: Int,
        val items: List<ReflowItem>
    )

    fun paginate(
        document: ProjectDocument,
        config: ReflowConfig,
        measurer: TextMeasurer
    ): List<ReflowPage> {
        val pageHeight = config.contentHeightPt.coerceAtLeast(80f)
        val contentWidth = config.contentWidthPt.coerceAtLeast(100f)

        val pages = mutableListOf<ReflowPage>()
        var currentItems = mutableListOf<ReflowItem>()
        var cursorY = 0f

        fun flushPage() {
            if (currentItems.isNotEmpty()) {
                pages += ReflowPage(pageNumber = pages.size + 1, items = currentItems.toList())
                currentItems = mutableListOf()
                cursorY = 0f
            }
        }

        // Flatten all source pages into one continuous reading stream — NO forced source page breaks!
        val orderedStream = mutableListOf<Pair<DocumentBlock, Boolean>>()
        val sortedPages = document.pages.sortedBy { it.pageIndex }
        for (page in sortedPages) {
            val blocks = page.blocks.sortedBy { it.readingOrder }
            for (block in blocks) {
                if (block.type == BlockType.IMAGE) {
                    if (config.includeImages && ExtractionCompletenessValidator.isAllowedFigureInReflow(block, page)) {
                        orderedStream += block to true
                    }
                } else {
                    orderedStream += block to false
                }
            }
        }

        val scale = config.fontScale.coerceIn(0.6f, 2.0f)

        for ((index, entry) in orderedStream.withIndex()) {
            val block = entry.first
            when (block.type) {
                BlockType.TABLE -> {
                    val td = block.tableData
                    if (td == null || td.rows.isEmpty()) continue
                    val colCount = td.rows.maxOf { it.size }.coerceAtLeast(1)
                    val colWidth = contentWidth / colCount
                    val cellTextWidth = (colWidth - 8f).coerceAtLeast(16f)
                    val cellFontSize = (config.tableFontSizePt * scale).coerceIn(7f, 16f)

                    val measuredRows = td.rows.mapIndexed { rIdx, row ->
                        val isHeader = td.hasHeaderRow && rIdx == 0
                        val cellStyle = ReflowTextStyle(
                            blockType = BlockType.TABLE,
                            fontSizePt = cellFontSize,
                            isBold = isHeader,
                            alignment = BlockAlignment.CENTER,
                            direction = if (td.isRtl) TextDirection.RTL else TextDirection.LTR,
                            spacingAfterPt = 0f
                        )
                        val maxCellH = (0 until colCount).maxOf { cIdx ->
                            val text = row.getOrNull(cIdx).orEmpty()
                            if (text.isBlank()) cellFontSize * 1.4f
                            else measurer.measureHeight(text, cellStyle, cellTextWidth)
                        }
                        TableRowSlice(
                            cells = (0 until colCount).map { row.getOrNull(it).orEmpty() },
                            heightPt = max(cellFontSize * 1.8f, maxCellH + config.tableRowVerticalPadPt),
                            isHeader = isHeader
                        )
                    }

                    val headerRow = if (td.hasHeaderRow) measuredRows.firstOrNull() else null
                    val titleStyle = ReflowTextStyle(
                        blockType = BlockType.HEADING_3,
                        fontSizePt = (11f * scale).coerceIn(9f, 18f),
                        isBold = true,
                        alignment = block.style.alignment,
                        direction = block.style.direction,
                        spacingAfterPt = 6f
                    )
                    val titleHeight = if (block.text.isNotBlank()) {
                        measurer.measureHeight(block.text, titleStyle, contentWidth) + 6f
                    } else 0f

                    var rowIdx = 0
                    var isFirstSegment = true
                    while (rowIdx < measuredRows.size) {
                        val segmentRows = mutableListOf<TableRowSlice>()
                        var segmentHeight = if (isFirstSegment) titleHeight else 0f

                        // Guard: keep table title + header + at least one body row together when possible.
                        val minFirstRowH = if (isFirstSegment && measuredRows.size > 1 && td.hasHeaderRow) {
                            titleHeight + measuredRows[0].heightPt + measuredRows[1].heightPt
                        } else {
                            segmentHeight + measuredRows[rowIdx].heightPt
                        }
                        if (cursorY > 0f && cursorY + minFirstRowH > pageHeight) {
                            flushPage()
                            segmentHeight = if (isFirstSegment) titleHeight else 0f
                        }

                        // On continuation pages, repeat the table header row automatically.
                        if (!isFirstSegment && headerRow != null) {
                            segmentRows += headerRow
                            segmentHeight += headerRow.heightPt
                        }

                        while (rowIdx < measuredRows.size) {
                            val nextRow = measuredRows[rowIdx]
                            val fits = cursorY + segmentHeight + nextRow.heightPt <= pageHeight
                            if (!fits && segmentRows.any { !it.isHeader || isFirstSegment }) {
                                break
                            }
                            if (!fits && cursorY > 0f && segmentRows.isEmpty()) {
                                flushPage()
                                continue
                            }
                            // Force-place a single row that is taller than an empty page so it is never lost.
                            segmentRows += nextRow
                            segmentHeight += nextRow.heightPt
                            rowIdx++
                            if (cursorY + segmentHeight >= pageHeight) break
                        }

                        val trailingSpace = if (rowIdx >= measuredRows.size) 12f else 0f
                        currentItems += ReflowItem.TableSegment(
                            blockId = block.id,
                            title = if (isFirstSegment && block.text.isNotBlank()) block.text else null,
                            isRtl = td.isRtl,
                            hasHeaderRow = td.hasHeaderRow,
                            colCount = colCount,
                            rows = segmentRows,
                            isContinuation = !isFirstSegment,
                            heightPt = segmentHeight + trailingSpace
                        )
                        cursorY += segmentHeight + trailingSpace
                        isFirstSegment = false
                        if (rowIdx < measuredRows.size) {
                            flushPage()
                        }
                    }
                }

                BlockType.IMAGE -> {
                    val path = block.imagePath ?: continue
                    val resolved = config.imageHeightResolver(path, contentWidth * 0.85f) ?: continue
                    val (drawW, drawH) = resolved
                    val captionStyle = ReflowTextStyle(
                        blockType = BlockType.FOOTNOTE,
                        fontSizePt = (9f * scale).coerceIn(7.5f, 12f),
                        isBold = false,
                        alignment = BlockAlignment.CENTER,
                        direction = block.style.direction,
                        spacingAfterPt = 10f
                    )
                    val capH = if (!block.caption.isNullOrBlank()) {
                        measurer.measureHeight(block.caption, captionStyle, contentWidth) + 6f
                    } else 0f
                    val totalH = drawH + capH + 12f
                    if (cursorY > 0f && cursorY + totalH > pageHeight) {
                        flushPage()
                    }
                    currentItems += ReflowItem.FigureItem(
                        blockId = block.id,
                        imagePath = path,
                        widthPt = drawW,
                        heightDrawPt = drawH,
                        caption = block.caption,
                        direction = block.style.direction,
                        heightPt = totalH
                    )
                    cursorY += totalH
                }

                BlockType.QUOTE -> {
                    if (block.text.isBlank()) continue
                    val style = buildStyle(block, scale)
                    val innerWidth = (contentWidth - config.quoteHorizontalPadPt * 2f).coerceAtLeast(40f)
                    val lines = measurer.breakIntoLines(block.text, style, innerWidth)
                    if (lines.isEmpty()) continue
                    var lineIdx = 0
                    var isCont = false
                    while (lineIdx < lines.size) {
                        val avail = (pageHeight - cursorY) - config.quoteVerticalPadPt * 2f
                        if (cursorY > 0f && avail < lines[lineIdx].heightPt) {
                            flushPage()
                            continue
                        }
                        val chunkLines = mutableListOf<MeasuredLine>()
                        var textH = 0f
                        val usableAvail = (pageHeight - cursorY) - config.quoteVerticalPadPt * 2f
                        while (lineIdx < lines.size) {
                            val ln = lines[lineIdx]
                            if (chunkLines.isNotEmpty() && textH + ln.heightPt > usableAvail) break
                            chunkLines += ln
                            textH += ln.heightPt
                            lineIdx++
                        }
                        val isLast = lineIdx >= lines.size
                        val spacing = if (isLast) style.spacingAfterPt else 0f
                        val boxH = textH + config.quoteVerticalPadPt * 2f
                        val joined = chunkLines.joinToString("\n") { it.text }.trimEnd()
                        currentItems += ReflowItem.QuoteSlice(
                            blockId = block.id,
                            text = joined,
                            style = style,
                            isContinuation = isCont,
                            isLastSliceOfBlock = isLast,
                            heightPt = boxH + spacing
                        )
                        cursorY += boxH + spacing
                        isCont = true
                        if (!isLast) flushPage()
                    }
                }

                else -> {
                    val renderedText = when (block.type) {
                        BlockType.BULLET_LIST -> block.text.lines()
                            .filter { it.isNotBlank() }
                            .joinToString("\n") { if (it.trimStart().startsWith("•")) it else "• $it" }
                        BlockType.NUMBERED_LIST -> block.text.lines()
                            .filter { it.isNotBlank() }
                            .mapIndexed { i, line ->
                                if (Regex("^\\d+[.)]\\s").containsMatchIn(line.trimStart())) line else "${i + 1}. $line"
                            }
                            .joinToString("\n")
                        else -> block.text
                    }
                    if (renderedText.isBlank()) continue
                    val style = buildStyle(block, scale)
                    val lines = measurer.breakIntoLines(renderedText, style, contentWidth)
                    if (lines.isEmpty()) continue
                    val totalBlockH = lines.sumOf { it.heightPt.toDouble() }.toFloat()

                    val isHeading = block.type == BlockType.HEADING_1 ||
                        block.type == BlockType.HEADING_2 ||
                        block.type == BlockType.HEADING_3
                    val ruleExtra = if (block.type == BlockType.HEADING_1 && config.showHeadingRule) 6f else 0f

                    // Orphan heading protection: keep a heading with at least ~2 lines of the next block.
                    if (isHeading && index < orderedStream.lastIndex) {
                        val nextPeekH = (style.fontSizePt * 2.8f).coerceAtMost(pageHeight * 0.25f)
                        if (cursorY > 0f && cursorY + totalBlockH + ruleExtra + nextPeekH > pageHeight) {
                            flushPage()
                        }
                    }

                    // Flow text across pages at exact line boundaries — ZERO lost characters or clipping.
                    var lineIdx = 0
                    var isCont = false
                    while (lineIdx < lines.size) {
                        val avail = pageHeight - cursorY
                        if (cursorY > 0f && avail < lines[lineIdx].heightPt + ruleExtra) {
                            flushPage()
                            continue
                        }
                        val chunkLines = mutableListOf<MeasuredLine>()
                        var chunkH = 0f
                        val usable = pageHeight - cursorY - ruleExtra
                        while (lineIdx < lines.size) {
                            val ln = lines[lineIdx]
                            if (chunkLines.isNotEmpty() && chunkH + ln.heightPt > usable) break
                            chunkLines += ln
                            chunkH += ln.heightPt
                            lineIdx++
                        }
                        val isLast = lineIdx >= lines.size
                        val spacing = if (isLast) style.spacingAfterPt else 0f
                        val sliceText = chunkLines.joinToString("\n") { it.text }.trimEnd()
                        val sliceRule = isLast && block.type == BlockType.HEADING_1 && config.showHeadingRule
                        currentItems += ReflowItem.TextSlice(
                            blockId = block.id,
                            blockType = block.type,
                            text = sliceText,
                            style = style,
                            isContinuation = isCont,
                            isLastSliceOfBlock = isLast,
                            drawHeadingRule = sliceRule,
                            heightPt = chunkH + (if (sliceRule) ruleExtra else 0f) + spacing
                        )
                        cursorY += chunkH + (if (sliceRule) ruleExtra else 0f) + spacing
                        isCont = true
                        if (!isLast) flushPage()
                    }
                }
            }
        }

        flushPage()
        return if (pages.isEmpty()) listOf(ReflowPage(1, emptyList())) else pages
    }

    private fun buildStyle(block: DocumentBlock, scale: Float): ReflowTextStyle {
        val (baseSize, bold, spacing) = when (block.type) {
            BlockType.HEADING_1 -> Triple(block.style.fontSizeSp.coerceIn(17f, 26f), true, 12f)
            BlockType.HEADING_2 -> Triple(block.style.fontSizeSp.coerceIn(14f, 20f), true, 9f)
            BlockType.HEADING_3 -> Triple(block.style.fontSizeSp.coerceIn(12.5f, 17f), true, 7f)
            BlockType.HEADER -> Triple(10f, false, 8f)
            BlockType.FOOTER, BlockType.FOOTNOTE -> Triple(9.5f, false, 8f)
            BlockType.QUOTE -> Triple(11.5f, false, 12f)
            else -> Triple(block.style.fontSizeSp.coerceIn(10f, 18f), block.style.isBold, block.style.spacingAfterDp)
        }
        return ReflowTextStyle(
            blockType = block.type,
            fontSizePt = (baseSize * scale).coerceIn(7f, 30f),
            isBold = bold,
            alignment = block.style.alignment,
            direction = block.style.direction,
            spacingAfterPt = spacing
        )
    }
}
