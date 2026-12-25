package com.example.data.ocr

import android.graphics.Bitmap
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.TextDirection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class DetectedTableGrid(
    val rowBoundaries: List<Float>,
    val colBoundaries: List<Float>
) {
    val rowCount: Int get() = (rowBoundaries.size - 1).coerceAtLeast(0)
    val colCount: Int get() = (colBoundaries.size - 1).coerceAtLeast(0)
}

data class LayoutRegion(
    val id: String,
    val type: BlockType,
    val box: BoundingBox,
    val readingOrder: Int,
    val columnIndex: Int,
    val direction: TextDirection,
    val tableGrid: DetectedTableGrid? = null
)

/**
 * Pure-Kotlin structural page layout analyzer that runs BEFORE OCR.
 *
 * Segments pages into headers, footers, multi-column text regions (ordered RTL for Arabic
 * documents), ruled tables with cell boundaries, headings, paragraphs, and figures so
 * OCR receives focused regions and preserves structural reading order.
 */
object PageLayoutAnalyzer {

    fun analyze(
        bitmap: Bitmap,
        primaryIsRtl: Boolean = true
    ): List<LayoutRegion> {
        val w = bitmap.width
        val h = bitmap.height
        if (w < 40 || h < 40) {
            return listOf(
                LayoutRegion(
                    id = "r_full",
                    type = BlockType.PARAGRAPH,
                    box = BoundingBox(0f, 0f, 1f, 1f),
                    readingOrder = 0,
                    columnIndex = 0,
                    direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR
                )
            )
        }

        val sampleW = min(320, w)
        val sampleH = min(440, h)
        val scaled = if (sampleW == w && sampleH == h) bitmap else {
            Bitmap.createScaledBitmap(bitmap, sampleW, sampleH, true)
        }
        val pixels = IntArray(sampleW * sampleH)
        scaled.getPixels(pixels, 0, sampleW, 0, 0, sampleW, sampleH)
        if (scaled !== bitmap) scaled.recycle()

        val dark = BooleanArray(sampleW * sampleH)
        val colorRich = BooleanArray(sampleW * sampleH)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            val chroma = max(abs(r - g), max(abs(g - b), abs(r - b)))
            dark[i] = lum < 178
            colorRich[i] = chroma > 40 && lum < 230
        }

        val rowCounts = IntArray(sampleH)
        val colCounts = IntArray(sampleW)
        for (y in 0 until sampleH) {
            val off = y * sampleW
            for (x in 0 until sampleW) {
                if (dark[off + x]) {
                    rowCounts[y]++
                    colCounts[x]++
                }
            }
        }

        // 1. Detect ruled tables using long continuous horizontal & vertical lines.
        val hLineYs = findRuledLines(rowCounts, threshold = (sampleW * 0.42f).toInt(), minGap = 8)
        val vLineXs = findRuledLines(colCounts, threshold = (sampleH * 0.20f).toInt(), minGap = 10)
        val regions = mutableListOf<LayoutRegion>()

        val tableRegion: LayoutRegion? = if (hLineYs.size >= 3 && vLineXs.size >= 3) {
            val tTop = (hLineYs.first().toFloat() / sampleH).coerceIn(0f, 1f)
            val tBottom = (hLineYs.last().toFloat() / sampleH).coerceIn(tTop + 0.05f, 1f)
            val tLeft = (vLineXs.first().toFloat() / sampleW).coerceIn(0f, 1f)
            val tRight = (vLineXs.last().toFloat() / sampleW).coerceIn(tLeft + 0.05f, 1f)
            LayoutRegion(
                id = "r_table_0",
                type = BlockType.TABLE,
                box = BoundingBox(tLeft, tTop, tRight, tBottom),
                readingOrder = 0,
                columnIndex = 0,
                direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR,
                tableGrid = DetectedTableGrid(
                    rowBoundaries = hLineYs.map { (it.toFloat() / sampleH).coerceIn(0f, 1f) },
                    colBoundaries = vLineXs.map { (it.toFloat() / sampleW).coerceIn(0f, 1f) }
                )
            )
        } else null

        // 2. Detect vertical column gutters across the body (excluding header/footer margins).
        val bodyTop = (sampleH * 0.08f).toInt()
        val bodyBottom = (sampleH * 0.92f).toInt()
        val bodyColCounts = IntArray(sampleW)
        var bodyDark = 0
        for (y in bodyTop until bodyBottom) {
            val off = y * sampleW
            for (x in 0 until sampleW) {
                if (dark[off + x]) {
                    bodyColCounts[x]++
                    bodyDark++
                }
            }
        }
        val columns = if (tableRegion == null && bodyDark > 120) {
            detectColumns(bodyColCounts, sampleW, (bodyBottom - bodyTop).coerceAtLeast(1), primaryIsRtl)
        } else {
            listOf(0f to 1f)
        }

        // 3. Segment each column into vertical text/header/footer/heading/image bands.
        var orderCounter = 0
        val rowBandsForColumn = { colStart: Float, colEnd: Float, colIdx: Int ->
            val x0 = (colStart * sampleW).toInt().coerceIn(0, sampleW - 1)
            val x1 = (colEnd * sampleW).toInt().coerceIn(x0 + 1, sampleW)
            val colWidth = (x1 - x0).coerceAtLeast(1)
            val colRowInk = IntArray(sampleH)
            val colRowColor = IntArray(sampleH)
            for (y in 0 until sampleH) {
                val off = y * sampleW
                for (x in x0 until x1) {
                    if (dark[off + x]) colRowInk[y]++
                    if (colorRich[off + x]) colRowColor[y]++
                }
            }
            val bands = findContentBands(colRowInk, minInk = max(2, (colWidth * 0.008f).toInt()), minGap = 7)
            for ((by0, by1) in bands) {
                val bTop = by0.toFloat() / sampleH
                val bBottom = (by1 + 1).toFloat() / sampleH
                if (tableRegion != null && overlapsVertically(bTop, bBottom, tableRegion.box.top, tableRegion.box.bottom)) {
                    continue
                }
                val bandHeightNorm = bBottom - bTop
                val bandColorRatio = colRowColor.sliceArray(by0..min(sampleH - 1, by1)).sum().toFloat() /
                    ((by1 - by0 + 1) * colWidth).coerceAtLeast(1)
                val bandInkRatio = colRowInk.sliceArray(by0..min(sampleH - 1, by1)).sum().toFloat() /
                    ((by1 - by0 + 1) * colWidth).coerceAtLeast(1)

                val type = when {
                    bBottom <= 0.09f && bandHeightNorm < 0.07f -> BlockType.HEADER
                    bTop >= 0.91f && bandHeightNorm < 0.07f -> BlockType.FOOTER
                    bandColorRatio >= 0.22f && bandInkRatio >= 0.20f && bandHeightNorm >= 0.10f -> BlockType.IMAGE
                    bandHeightNorm in 0.025f..0.065f && bTop < 0.45f -> BlockType.HEADING_2
                    bTop >= 0.78f && bandHeightNorm < 0.12f -> BlockType.FOOTNOTE
                    else -> BlockType.PARAGRAPH
                }

                regions += LayoutRegion(
                    id = "r_c${colIdx}_${orderCounter}",
                    type = type,
                    box = BoundingBox(colStart, bTop, colEnd, bBottom),
                    readingOrder = orderCounter++,
                    columnIndex = colIdx,
                    direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR
                )
            }
        }

        if (tableRegion != null) {
            rowBandsForColumn(0f, 1f, 0)
            regions += tableRegion
        } else {
            columns.forEachIndexed { idx, (cStart, cEnd) ->
                rowBandsForColumn(cStart, cEnd, idx)
            }
        }

        if (regions.isEmpty()) {
            return listOf(
                LayoutRegion(
                    id = "r_fallback",
                    type = BlockType.PARAGRAPH,
                    box = BoundingBox(0f, 0f, 1f, 1f),
                    readingOrder = 0,
                    columnIndex = 0,
                    direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR
                )
            )
        }

        // Re-order: headers first, then columns (already RTL-ordered for Arabic), then footers.
        val headers = regions.filter { it.type == BlockType.HEADER }.sortedBy { it.box.top }
        val footers = regions.filter { it.type == BlockType.FOOTER }.sortedBy { it.box.top }
        val body = regions.filter { it.type != BlockType.HEADER && it.type != BlockType.FOOTER }
            .sortedWith(compareBy<LayoutRegion> { it.columnIndex }.thenBy { it.box.top })

        return (headers + body + footers).mapIndexed { index, r -> r.copy(readingOrder = index) }
    }

    private fun findRuledLines(counts: IntArray, threshold: Int, minGap: Int): List<Int> {
        val raw = mutableListOf<Int>()
        for (i in counts.indices) {
            if (counts[i] >= threshold) {
                if (raw.isEmpty() || i - raw.last() >= minGap) {
                    raw.add(i)
                } else {
                    val lastIdx = raw.last()
                    if (counts[i] > counts[lastIdx]) raw[raw.lastIndex] = i
                }
            }
        }
        return raw
    }

    private fun detectColumns(
        colCounts: IntArray,
        sampleW: Int,
        bodyHeight: Int,
        primaryIsRtl: Boolean
    ): List<Pair<Float, Float>> {
        val minInkForText = max(2, (bodyHeight * 0.015f).toInt())
        val searchStart = (sampleW * 0.25f).toInt()
        val searchEnd = (sampleW * 0.75f).toInt()
        val minGutterWidth = max(10, (sampleW * 0.035f).toInt())

        var bestStart = -1
        var bestLen = 0
        var runStart = -1
        for (x in searchStart until searchEnd) {
            if (colCounts[x] <= minInkForText) {
                if (runStart == -1) runStart = x
                val len = x - runStart + 1
                if (len > bestLen) {
                    bestLen = len
                    bestStart = runStart
                }
            } else {
                runStart = -1
            }
        }

        if (bestLen >= minGutterWidth && bestStart >= 0) {
            val mid = (bestStart + bestLen / 2).toFloat() / sampleW
            val leftInk = colCounts.sliceArray(0 until (bestStart + bestLen / 2)).sum()
            val rightInk = colCounts.sliceArray((bestStart + bestLen / 2) until sampleW).sum()
            if (leftInk > 80 && rightInk > 80) {
                val leftCol = 0f to (mid - 0.01f).coerceIn(0.2f, 0.8f)
                val rightCol = (mid + 0.01f).coerceIn(0.2f, 0.8f) to 1f
                return if (primaryIsRtl) listOf(rightCol, leftCol) else listOf(leftCol, rightCol)
            }
        }
        return listOf(0f to 1f)
    }

    private fun findContentBands(rowInk: IntArray, minInk: Int, minGap: Int): List<Pair<Int, Int>> {
        val bands = mutableListOf<Pair<Int, Int>>()
        var start = -1
        var lastInk = -1
        for (y in rowInk.indices) {
            if (rowInk[y] >= minInk) {
                if (start == -1) start = y
                lastInk = y
            } else if (start != -1 && y - lastInk >= minGap) {
                if (lastInk - start >= 4) bands.add(start to lastInk)
                start = -1
            }
        }
        if (start != -1 && lastInk - start >= 4) {
            bands.add(start to lastInk)
        }
        return bands
    }

    private fun overlapsVertically(a0: Float, a1: Float, b0: Float, b1: Float): Boolean =
        min(a1, b1) - max(a0, b0) > 0.02f
}
