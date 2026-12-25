package com.example

import com.example.data.ocr.OcrEvaluationMetrics
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class OcrEvaluationMetricsTest {

    @Test
    fun computesZeroErrorRatesForExactMatch() {
        val text = "بسم الله الرحمن الرحيم"
        assertEquals(0f, OcrEvaluationMetrics.computeCer(text, text), 0.0001f)
        assertEquals(0f, OcrEvaluationMetrics.computeWer(text, text), 0.0001f)
        assertEquals(1f, OcrEvaluationMetrics.computeNumericAccuracy("السنة 2026", "السنة 2026"), 0.0001f)
    }

    @Test
    fun computesNumericAccuracyAcrossIndicAndWesternDigits() {
        val acc = OcrEvaluationMetrics.computeNumericAccuracy("المبلغ 1500 بتاريخ 2026/01/05", "المبلغ ١٥٠٠ بتاريخ ٢٠٢٦/٠١/٠٥")
        assertEquals(1f, acc, 0.0001f)

        val partial = OcrEvaluationMetrics.computeNumericAccuracy("1500 و 2500", "1500 و 2800")
        assertEquals(0.5f, partial, 0.0001f)
    }

    @Test
    fun computesTableAndLayoutAccuracy() {
        val refRows = listOf(listOf("البند", "المبلغ"), listOf("ماء", "120"))
        val hypRows = listOf(listOf("البند", "المبلغ"), listOf("ماء", "180"))
        assertEquals(0.75f, OcrEvaluationMetrics.computeTableCellAccuracy(refRows, hypRows), 0.0001f)

        val orderAcc = OcrEvaluationMetrics.computeLayoutOrderAccuracy(
            listOf("h1", "p1", "p2", "footer"),
            listOf("h1", "p1", "footer", "p2")
        )
        assertTrue(orderAcc in 0.7f..0.9f)
    }
}
