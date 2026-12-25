package com.example

import com.example.data.ocr.TableGridHeuristics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertNotNull
import org.junit.Test

class TableGridHeuristicsTest {

    @Test
    fun ordinarySeparatedTextStrokesAreNotPromotedToTable() {
        val width = 160
        val height = 160
        val pixels = BooleanArray(width * height)
        for (row in listOf(25, 45, 65, 85, 105, 125)) {
            for (column in 12 until 148 step 9) {
                for (dy in 0..2) {
                    for (dx in 0..3) {
                        pixels[(row + dy) * width + column + dx] = true
                    }
                }
            }
        }

        assertNull(TableGridHeuristics.detect(pixels, width, height))
    }

    @Test
    fun unconnectedHorizontalAndVerticalRulesAreNotPromotedToTable() {
        val width = 160
        val height = 160
        val pixels = BooleanArray(width * height)
        for (y in listOf(20, 60, 100, 140)) {
            for (x in 5 until 155) pixels[y * width + x] = true
        }
        for (x in listOf(20, 60, 100, 140)) {
            for (y in 5 until 15) pixels[y * width + x] = true
        }

        assertNull(TableGridHeuristics.detect(pixels, width, height))
    }

    @Test
    fun connectedRuledGridIsDetectedWithExpectedDimensions() {
        val width = 160
        val height = 160
        val pixels = BooleanArray(width * height)
        val lines = listOf(20, 60, 100, 140)
        for (y in lines) {
            for (x in 10 until 150) pixels[y * width + x] = true
        }
        for (x in lines) {
            for (y in 10 until 150) pixels[y * width + x] = true
        }

        val grid = TableGridHeuristics.detect(pixels, width, height)

        assertNotNull(grid)
        assertEquals(3, grid!!.rowCount)
        assertEquals(3, grid.colCount)
    }
}
