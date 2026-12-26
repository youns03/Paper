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
    val colBoundaries: List<Float>,
    val evidence: String = ""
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
    val tableGrid: DetectedTableGrid? = null,
    val tableEvidence: String? = null
)

/**
 * Pure-Kotlin structural page layout analyzer that runs BEFORE OCR.
 *
 * Uses **adaptive 80th-percentile background luminance**, **continuous unbroken straight ruling
 * line segments**, and **confirmed dark line intersections (>= 60%)** so dense Arabic paragraphs
 * and multi-column prose NEVER trigger phantom tables.
 */
object PageLayoutAnalyzer {

    private data class LineSegment(
        val pos: Int,
        val start: Int,
        val end: Int
    ) {
        val length: Int get() = end - start + 1
    }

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

        // Adaptive background luminance (80th percentile) survives shadowed phone photos.
        val hist = IntArray(256)
        val lums = IntArray(sampleW * sampleH)
        val colorRich = BooleanArray(sampleW * sampleH)
        for (i in pixels.indices) {
            val p = pixels[i]
            val r = (p shr 16) and 0xFF
            val g = (p shr 8) and 0xFF
            val b = p and 0xFF
            val lum = (r * 77 + g * 150 + b * 29) shr 8
            val chroma = max(abs(r - g), max(abs(g - b), abs(r - b)))
            lums[i] = lum
            hist[lum]++
            colorRich[i] = chroma > 40 && lum < 230
        }
        var bgLum = 230
        var acc = 0
        val p80Target = (pixels.size * 0.80f).toInt()
        for (v in 0..255) {
            acc += hist[v]
            if (acc >= p80Target) {
                bgLum = v.coerceIn(110, 250)
                break
            }
        }
        val inkCutoff = (bgLum - 40).coerceIn(60, 195)
        val dark = BooleanArray(sampleW * sampleH) { i -> lums[i] < inkCutoff }

        // 1. Detect ONLY true ruled tables (continuous segments + confirmed grid intersections).
        val detectedGrids = detectRuledTablesPure(dark, sampleW, sampleH)
        val regions = mutableListOf<LayoutRegion>()
        val tableRegions = detectedGrids.mapIndexed { idx, grid ->
            val tTop = grid.rowBoundaries.first()
            val tBottom = grid.rowBoundaries.last()
            val tLeft = grid.colBoundaries.first()
            val tRight = grid.colBoundaries.last()
            LayoutRegion(
                id = "r_table_$idx",
                type = BlockType.TABLE,
                box = BoundingBox(tLeft, tTop, tRight, tBottom),
                readingOrder = idx,
                columnIndex = 0,
                direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR,
                tableGrid = grid,
                tableEvidence = grid.evidence
            )
        }

        // 2. Detect multi-column gutters across the body (excluding header/footer margins).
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
        val columns = if (tableRegions.isEmpty() && bodyDark > 120) {
            detectColumns(bodyColCounts, sampleW, (bodyBottom - bodyTop).coerceAtLeast(1), primaryIsRtl)
        } else {
            listOf(0f to 1f)
        }

        // 3. Segment each column into vertical text/header/footer/heading/image bands.
        var orderCounter = 0
        val rawTextBands = mutableListOf<LayoutRegion>()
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
            val bandHeights = bands.map { (y0, y1) -> (y1 + 1 - y0).toFloat() / sampleH }
            val medianH = if (bandHeights.isEmpty()) 0.025f else bandHeights.sorted()[bandHeights.size / 2]

            bands.forEachIndexed { idx, (by0, by1) ->
                val bTop = by0.toFloat() / sampleH
                val bBottom = (by1 + 1).toFloat() / sampleH
                if (tableRegions.any { t -> overlapsVertically(bTop, bBottom, t.box.top, t.box.bottom) && overlapsHorizontally(colStart, colEnd, t.box.left, t.box.right) }) {
                    return@forEachIndexed
                }
                val bandHeightNorm = bandHeights[idx]
                val bandArea = ((by1 - by0 + 1) * colWidth).coerceAtLeast(1)
                val bandColorRatio = colRowColor.sliceArray(by0..min(sampleH - 1, by1)).sum().toFloat() / bandArea
                val bandInkRatio = colRowInk.sliceArray(by0..min(sampleH - 1, by1)).sum().toFloat() / bandArea

                val type = when {
                    bBottom <= 0.085f && bandHeightNorm < 0.06f -> BlockType.HEADER
                    bTop >= 0.915f && bandHeightNorm < 0.06f -> BlockType.FOOTER
                    bandColorRatio >= 0.24f && bandInkRatio >= 0.22f && bandHeightNorm >= 0.10f -> BlockType.IMAGE
                    bandHeightNorm >= max(0.032f, medianH * 1.45f) && bandHeightNorm <= 0.09f && bTop < 0.35f -> BlockType.HEADING_2
                    bTop >= 0.80f && bandHeightNorm < 0.10f -> BlockType.FOOTNOTE
                    else -> BlockType.PARAGRAPH
                }

                rawTextBands += LayoutRegion(
                    id = "r_c${colIdx}_${orderCounter}",
                    type = type,
                    box = BoundingBox(colStart, bTop, colEnd, bBottom),
                    readingOrder = orderCounter++,
                    columnIndex = colIdx,
                    direction = if (primaryIsRtl) TextDirection.RTL else TextDirection.LTR
                )
            }
        }

        if (tableRegions.isNotEmpty()) {
            rowBandsForColumn(0f, 1f, 0)
            regions += rawTextBands
            regions += tableRegions
        } else {
            columns.forEachIndexed { idx, (cStart, cEnd) ->
                rowBandsForColumn(cStart, cEnd, idx)
            }
            regions += rawTextBands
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

        val headers = regions.filter { it.type == BlockType.HEADER }.sortedBy { it.box.top }
        val footers = regions.filter { it.type == BlockType.FOOTER }.sortedBy { it.box.top }
        val body = regions.filter { it.type != BlockType.HEADER && it.type != BlockType.FOOTER }
            .sortedWith(compareBy<LayoutRegion> { it.columnIndex }.thenBy { it.box.top })

        return (headers + body + footers).mapIndexed { index, r -> r.copy(readingOrder = index) }
    }

    /**
     * Pure-Kotlin ruled table detector requiring **continuous straight segments** and
     * **verified dark intersections (>= 60%)** so dense Arabic prose never triggers phantom tables.
     */
    internal fun detectRuledTablesPure(
        dark: BooleanArray,
        sampleW: Int,
        sampleH: Int
    ): List<DetectedTableGrid> {
        if (sampleW < 40 || sampleH < 40 || dark.size < sampleW * sampleH) return emptyList()

        val minHLen = max(24, (sampleW * 0.38f).toInt())
        val minVLen = max(18, (sampleH * 0.12f).toInt())

        val hSegments = mergeAdjacentSegments(
            findContinuousHorizontalSegments(dark, sampleW, sampleH, minHLen, maxGap = 2),
            minPosGap = 6
        )
        val vSegments = mergeAdjacentSegments(
            findContinuousVerticalSegments(dark, sampleW, sampleH, minVLen, maxGap = 2),
            minPosGap = 6
        )

        if (hSegments.size < 3 || vSegments.size < 3) return emptyList()

        val hClusters = clusterBySpanOverlap(hSegments, minOverlapRatio = 0.65f)
            .filter { it.size >= 3 }
            .sortedBy { it.first().pos }

        val tables = mutableListOf<DetectedTableGrid>()
        for (hCluster in hClusters) {
            val topY = hCluster.minOf { it.pos }
            val botY = hCluster.maxOf { it.pos }
            val spanLeft = hCluster.minOf { it.start }
            val spanRight = hCluster.maxOf { it.end }
            if (botY - topY < 16 || spanRight - spanLeft < 24) continue

            val matchingV = vSegments.filter { v ->
                v.pos in (spanLeft - 4)..(spanRight + 4) &&
                    overlapLength(v.start, v.end, topY - 4, botY + 4) >= ((botY - topY) * 0.65f).toInt()
            }.sortedBy { it.pos }

            if (matchingV.size < 3) continue

            val totalCrossings = hCluster.size * matchingV.size
            var confirmedCrossings = 0
            for (hSeg in hCluster) {
                for (vSeg in matchingV) {
                    if (hasDarkNear(dark, sampleW, sampleH, vSeg.pos, hSeg.pos, radius = 2)) {
                        confirmedCrossings++
                    }
                }
            }
            val crossingRatio = confirmedCrossings.toFloat() / totalCrossings.coerceAtLeast(1)
            if (crossingRatio < 0.60f) continue

            val rowBounds = hCluster.map { (it.pos.toFloat() / sampleH).coerceIn(0f, 1f) }.sorted()
            val colBounds = matchingV.map { (it.pos.toFloat() / sampleW).coerceIn(0f, 1f) }.sorted()
            val rows = rowBounds.size - 1
            val cols = colBounds.size - 1
            if (rows < 2 || cols < 2 || rows > 40 || cols > 20) continue

            val evidence = "ruled-grid:${rows}x${cols}:cross=${(crossingRatio * 100).toInt()}%"
            tables += DetectedTableGrid(rowBoundaries = rowBounds, colBoundaries = colBounds, evidence = evidence)
        }
        return tables
    }

    private fun findContinuousHorizontalSegments(
        dark: BooleanArray,
        w: Int,
        h: Int,
        minLen: Int,
        maxGap: Int
    ): List<LineSegment> {
        val segs = mutableListOf<LineSegment>()
        for (y in 0 until h) {
            val rowOff = y * w
            var x = 0
            while (x < w) {
                if (!dark[rowOff + x]) {
                    x++
                    continue
                }
                val start = x
                var lastDark = x
                var darkCount = 1
                var gap = 0
                x++
                while (x < w) {
                    if (dark[rowOff + x]) {
                        lastDark = x
                        darkCount++
                        gap = 0
                    } else {
                        gap++
                        if (gap > maxGap) break
                    }
                    x++
                }
                val len = lastDark - start + 1
                if (len >= minLen && darkCount.toFloat() / len >= 0.85f) {
                    segs += LineSegment(pos = y, start = start, end = lastDark)
                }
            }
        }
        return segs
    }

    private fun findContinuousVerticalSegments(
        dark: BooleanArray,
        w: Int,
        h: Int,
        minLen: Int,
        maxGap: Int
    ): List<LineSegment> {
        val segs = mutableListOf<LineSegment>()
        for (x in 0 until w) {
            var y = 0
            while (y < h) {
                if (!dark[y * w + x]) {
                    y++
                    continue
                }
                val start = y
                var lastDark = y
                var darkCount = 1
                var gap = 0
                y++
                while (y < h) {
                    if (dark[y * w + x]) {
                        lastDark = y
                        darkCount++
                        gap = 0
                    } else {
                        gap++
                        if (gap > maxGap) break
                    }
                    y++
                }
                val len = lastDark - start + 1
                if (len >= minLen && darkCount.toFloat() / len >= 0.85f) {
                    segs += LineSegment(pos = x, start = start, end = lastDark)
                }
            }
        }
        return segs
    }

    private fun mergeAdjacentSegments(segments: List<LineSegment>, minPosGap: Int): List<LineSegment> {
        if (segments.isEmpty()) return emptyList()
        val sorted = segments.sortedBy { it.pos }
        val merged = mutableListOf<LineSegment>()
        var current = sorted.first()
        for (i in 1 until sorted.size) {
            val next = sorted[i]
            val closePos = next.pos - current.pos <= minPosGap
            val spansOverlap = overlapLength(current.start, current.end, next.start, next.end) >=
                (min(current.length, next.length) * 0.5f).toInt()
            if (closePos && spansOverlap) {
                if (next.length > current.length) current = next
            } else {
                merged += current
                current = next
            }
        }
        merged += current
        return merged
    }

    private fun clusterBySpanOverlap(segments: List<LineSegment>, minOverlapRatio: Float): List<List<LineSegment>> {
        val clusters = mutableListOf<MutableList<LineSegment>>()
        for (seg in segments) {
            val target = clusters.firstOrNull { cluster ->
                val ref = cluster.first()
                overlapLength(seg.start, seg.end, ref.start, ref.end).toFloat() /
                    min(seg.length, ref.length).coerceAtLeast(1) >= minOverlapRatio
            }
            if (target != null) target += seg else clusters += mutableListOf(seg)
        }
        return clusters
    }

    private fun hasDarkNear(dark: BooleanArray, w: Int, h: Int, cx: Int, cy: Int, radius: Int): Boolean {
        for (dy in -radius..radius) {
            val y = cy + dy
            if (y !in 0 until h) continue
            val rowOff = y * w
            for (dx in -radius..radius) {
                val x = cx + dx
                if (x in 0 until w && dark[rowOff + x]) return true
            }
        }
        return false
    }

    private fun overlapLength(a0: Int, a1: Int, b0: Int, b1: Int): Int =
        (min(a1, b1) - max(a0, b0) + 1).coerceAtLeast(0)

    private fun detectColumns(
        colCounts: IntArray,
        sampleW: Int,
        bodyHeight: Int,
        primaryIsRtl: Boolean
    ): List<Pair<Float, Float>> {
        val minInkForText = max(2, (bodyHeight * 0.015f).toInt())
        val searchStart = (sampleW * 0.20f).toInt()
        val searchEnd = (sampleW * 0.80f).toInt()
        val minGutterWidth = max(10, (sampleW * 0.032f).toInt())

        val gutters = mutableListOf<Pair<Int, Int>>()
        var runStart = -1
        for (x in searchStart until searchEnd) {
            if (colCounts[x] <= minInkForText) {
                if (runStart == -1) runStart = x
            } else if (runStart != -1) {
                val len = x - runStart
                if (len >= minGutterWidth) gutters += runStart to (x - 1)
                runStart = -1
            }
        }
        if (runStart != -1 && searchEnd - runStart >= minGutterWidth) {
            gutters += runStart to (searchEnd - 1)
        }

        val splits = gutters
            .sortedBy { it.first }
            .take(2) // Support up to 3 columns cleanly.
            .map { (gs, ge) -> ((gs + ge) / 2).toFloat() / sampleW }
            .filter { it in 0.20f..0.80f }

        if (splits.isEmpty()) return listOf(0f to 1f)

        val bounds = listOf(0f) + splits + listOf(1f)
        val cols = mutableListOf<Pair<Float, Float>>()
        for (i in 0 until bounds.lastIndex) {
            val s = bounds[i]
            val e = bounds[i + 1]
            val x0 = (s * sampleW).toInt().coerceIn(0, sampleW - 1)
            val x1 = (e * sampleW).toInt().coerceIn(x0 + 1, sampleW)
            val ink = colCounts.sliceArray(x0 until x1).sum()
            if (ink > 80) {
                val pad = if (i == 0) 0f else 0.008f
                val endPad = if (i == bounds.lastIndex - 1) 0f else 0.008f
                cols += (s + pad).coerceIn(0f, 0.95f) to (e - endPad).coerceIn(0.05f, 1f)
            }
        }
        if (cols.size <= 1) return listOf(0f to 1f)
        return if (primaryIsRtl) cols.asReversed() else cols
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
        if (start != -1 && lastInk - start >= 4) bands.add(start to lastInk)
        return bands
    }

    private fun overlapsVertically(a0: Float, a1: Float, b0: Float, b1: Float): Boolean =
        min(a1, b1) - max(a0, b0) > 0.02f

    private fun overlapsHorizontally(a0: Float, a1: Float, b0: Float, b1: Float): Boolean =
        min(a1, b1) - max(a0, b0) > 0.04f
}
