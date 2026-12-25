package com.example.data.ocr

import kotlin.math.max

/**
 * Conservative grid detector for scanned pages.
 *
 * Pixel density alone is not evidence of a table: ordinary text baselines and glyph
 * stems can make both row and column projections look dense. A table is accepted only
 * when long continuous horizontal and vertical rules form a connected grid.
 */
internal object TableGridHeuristics {

    fun detect(dark: BooleanArray, width: Int, height: Int): DetectedTableGrid? {
        if (width <= 0 || height <= 0 || dark.size != width * height) return null

        val horizontal = findRuleCenters(
            dark = dark,
            width = width,
            height = height,
            horizontal = true,
            minimumCoverage = 0.62f
        )
        val vertical = findRuleCenters(
            dark = dark,
            width = width,
            height = height,
            horizontal = false,
            minimumCoverage = 0.55f
        )

        // At least three boundaries on each axis are required to describe a real grid.
        if (horizontal.size < 3 || vertical.size < 3) return null
        if (horizontal.zipWithNext().any { (a, b) -> b - a < 5 }) return null
        if (vertical.zipWithNext().any { (a, b) -> b - a < 5 }) return null

        val intersections = horizontal.size * vertical.size
        var connected = 0
        for (y in horizontal) {
            for (x in vertical) {
                if (hasDarkPixelNear(dark, width, height, x, y)) connected++
            }
        }
        if (intersections == 0 || connected.toFloat() / intersections < 0.55f) return null

        val rows = horizontal.map { (it.toFloat() / height).coerceIn(0f, 1f) }
        val columns = vertical.map { (it.toFloat() / width).coerceIn(0f, 1f) }
        return DetectedTableGrid(rows, columns)
    }

    private fun findRuleCenters(
        dark: BooleanArray,
        width: Int,
        height: Int,
        horizontal: Boolean,
        minimumCoverage: Float
    ): List<Int> {
        val lineCount = if (horizontal) height else width
        val lineLength = if (horizontal) width else height
        val minimumRun = (lineLength * minimumCoverage).toInt().coerceAtLeast(1)
        val candidates = BooleanArray(lineCount)

        for (position in 0 until lineCount) {
            var longest = 0
            var run = 0
            for (offset in 0 until lineLength) {
                val index = if (horizontal) position * width + offset else offset * width + position
                if (dark[index]) {
                    run++
                } else {
                    longest = max(longest, run)
                    run = 0
                }
            }
            longest = max(longest, run)
            candidates[position] = longest >= minimumRun
        }

        // Merge the 1–3 pixel thickness of a scanned line into one center coordinate.
        val centers = mutableListOf<Int>()
        var first = -1
        var last = -1
        var sum = 0
        var count = 0

        fun finishGroup() {
            if (count > 0) centers += (sum.toFloat() / count).toInt()
            first = -1
            last = -1
            sum = 0
            count = 0
        }

        for (position in candidates.indices) {
            if (!candidates[position]) continue
            if (first == -1 || position - last <= 3) {
                if (first == -1) first = position
                last = position
                sum += position
                count++
            } else {
                finishGroup()
                first = position
                last = position
                sum = position
                count = 1
            }
        }
        finishGroup()
        return centers
    }

    private fun hasDarkPixelNear(
        dark: BooleanArray,
        width: Int,
        height: Int,
        x: Int,
        y: Int
    ): Boolean {
        for (dy in -2..2) {
            for (dx in -2..2) {
                val px = x + dx
                val py = y + dy
                if (px in 0 until width && py in 0 until height && dark[py * width + px]) {
                    return true
                }
            }
        }
        return false
    }
}
