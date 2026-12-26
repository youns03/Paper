package com.example

import com.example.data.ocr.OnnxPaddleOcrEngine
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OnnxPaddleOcrPostProcessTest {

    @Test
    fun `arabic pred_reverse converts visual order to logical reading order while keeping numbers and latin LTR`() {
        assertEquals("مرحبا 2026", OnnxPaddleOcrEngine.reverseArabicPreservingLtrRuns("2026 ابحرم"))
        assertEquals("قيبطت Paper", OnnxPaddleOcrEngine.reverseArabicPreservingLtrRuns("Paper تطبيق"))
        assertEquals("Bonjour 2026", OnnxPaddleOcrEngine.reverseArabicPreservingLtrRuns("Bonjour 2026"))
    }

    @Test
    fun `ctcGreedyDecode collapses repeats and drops CTC blank index 0`() {
        val dict = listOf("A", "B", "C")
        val timesteps = arrayOf(
            floatArrayOf(0.05f, 0.90f, 0.03f, 0.02f),
            floatArrayOf(0.05f, 0.88f, 0.04f, 0.03f),
            floatArrayOf(0.95f, 0.02f, 0.02f, 0.01f),
            floatArrayOf(0.04f, 0.03f, 0.91f, 0.02f),
            floatArrayOf(0.02f, 0.03f, 0.05f, 0.90f),
            floatArrayOf(0.02f, 0.02f, 0.06f, 0.90f)
        )
        val (text, conf) = OnnxPaddleOcrEngine.ctcGreedyDecodePure(timesteps, dict, reverseArabicVisual = false)
        assertEquals("ABC", text)
        assertTrue(conf > 0.85f)
    }

    @Test
    fun `ctcGreedyDecode handles arabic visual reversal together with confidence calibration`() {
        val dict = listOf("م", "ر", "ح", "ب", "ا")
        val timesteps = arrayOf(
            floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.0f, 0.95f), // ا
            floatArrayOf(0.0f, 0.0f, 0.0f, 0.0f, 0.95f, 0.0f), // ب
            floatArrayOf(0.0f, 0.0f, 0.0f, 0.95f, 0.0f, 0.0f), // ح
            floatArrayOf(0.0f, 0.0f, 0.95f, 0.0f, 0.0f, 0.0f), // ر
            floatArrayOf(0.0f, 0.95f, 0.0f, 0.0f, 0.0f, 0.0f)  // م
        )
        val (text, conf) = OnnxPaddleOcrEngine.ctcGreedyDecodePure(timesteps, dict, reverseArabicVisual = true)
        assertEquals("مرحبا", text)
        assertTrue(conf >= 0.94f)
    }

    @Test
    fun `dbPostProcess extracts text boxes above threshold and sorts RTL reading order`() {
        val w = 64
        val h = 64
        val prob = FloatArray(w * h)
        for (y in 10..18) {
            for (x in 4..20) prob[y * w + x] = 0.85f
            for (x in 36..56) prob[y * w + x] = 0.90f
        }
        // Weak box below boxThresh (filtered out)
        for (y in 40..48) {
            for (x in 10..30) prob[y * w + x] = 0.35f
        }

        val rawBoxes = OnnxPaddleOcrEngine.dbPostProcess(
            prob, w, h, thresh = 0.30f, boxThresh = 0.60f, maxCandidates = 50, unclipRatio = 1.5f
        )
        assertEquals("Only 2 strong boxes should pass boxThresh", 2, rawBoxes.size)

        val rtl = OnnxPaddleOcrEngine.sortBoxesReadingOrder(rawBoxes, isRtl = true)
        assertTrue("RTL should read right box first", rtl[0].left > rtl[1].left)

        val ltr = OnnxPaddleOcrEngine.sortBoxesReadingOrder(rawBoxes, isRtl = false)
        assertTrue("LTR should read left box first", ltr[0].left < ltr[1].left)
    }
}
