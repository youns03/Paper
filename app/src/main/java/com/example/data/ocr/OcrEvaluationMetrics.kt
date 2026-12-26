package com.example.data.ocr

data class OcrBenchmarkReport(
    val sampleId: String,
    val documentCategory: String,
    val cer: Float,
    val wer: Float,
    val numericAccuracy: Float,
    val missingWordRatio: Float = 0f,
    val tableCellAccuracy: Float?,
    val layoutOrderAccuracy: Float?,
    val flaggedUncertaintyRatio: Float
)

/**
 * Objective evaluation metrics (P2) for benchmarking Paper's on-device OCR pipeline
 * on real Arabic documents (books, administrative forms, tables, phone photos, mixed AR/FR).
 */
object OcrEvaluationMetrics {

    /** Character Error Rate (Levenshtein distance / reference length). Lower is better (0.0 = exact). */
    fun computeCer(reference: String, hypothesis: String): Float {
        val ref = normalizeForEval(reference)
        val hyp = normalizeForEval(hypothesis)
        if (ref.isEmpty()) return if (hyp.isEmpty()) 0f else 1f
        val dist = levenshtein(ref.toList(), hyp.toList())
        return (dist.toFloat() / ref.length).coerceAtLeast(0f)
    }

    /** Word Error Rate (word-level Levenshtein distance / reference word count). */
    fun computeWer(reference: String, hypothesis: String): Float {
        val refWords = normalizeForEval(reference).split(" ").filter { it.isNotEmpty() }
        val hypWords = normalizeForEval(hypothesis).split(" ").filter { it.isNotEmpty() }
        if (refWords.isEmpty()) return if (hypWords.isEmpty()) 0f else 1f
        val dist = levenshtein(refWords, hypWords)
        return (dist.toFloat() / refWords.size).coerceAtLeast(0f)
    }

    /** Fraction of reference words missing from hypothesis (multiset recall complement). Lower is better. */
    fun computeMissingWordRatio(reference: String, hypothesis: String): Float {
        val refWords = normalizeForEval(reference).split(" ").filter { it.isNotEmpty() }
        if (refWords.isEmpty()) return 0f
        val hypCounts = mutableMapOf<String, Int>()
        normalizeForEval(hypothesis).split(" ").filter { it.isNotEmpty() }.forEach { w ->
            hypCounts[w] = (hypCounts[w] ?: 0) + 1
        }
        var missing = 0
        for (rw in refWords) {
            val remaining = hypCounts[rw] ?: 0
            if (remaining > 0) {
                hypCounts[rw] = remaining - 1
            } else {
                missing++
            }
        }
        return (missing.toFloat() / refWords.size).coerceIn(0f, 1f)
    }

    /** Exact recall/preservation rate of numbers, amounts, and dates. Higher is better (1.0 = perfect). */
    fun computeNumericAccuracy(reference: String, hypothesis: String): Float {
        val refNums = ArabicTextPostProcessor.extractNumbersAndDates(reference)
        if (refNums.isEmpty()) return 1f
        val hypNums = ArabicTextPostProcessor.extractNumbersAndDates(hypothesis)
        val matched = refNums.count { it in hypNums }
        return matched.toFloat() / refNums.size
    }

    /** Exact cell-by-cell match ratio for extracted tables. */
    fun computeTableCellAccuracy(
        referenceRows: List<List<String>>,
        hypothesisRows: List<List<String>>
    ): Float {
        val totalCells = referenceRows.sumOf { it.size }
        if (totalCells == 0) return if (hypothesisRows.isEmpty()) 1f else 0f
        var correct = 0
        for (r in referenceRows.indices) {
            val refRow = referenceRows[r]
            val hypRow = hypothesisRows.getOrNull(r) ?: continue
            for (c in refRow.indices) {
                val expected = normalizeForEval(refRow[c])
                val actual = normalizeForEval(hypRow.getOrNull(c).orEmpty())
                if (expected == actual) correct++
            }
        }
        return correct.toFloat() / totalCells
    }

    /** Fraction of consecutive reading-order pairs preserved relative to reference order. */
    fun computeLayoutOrderAccuracy(
        referenceOrderIds: List<String>,
        hypothesisOrderIds: List<String>
    ): Float {
        if (referenceOrderIds.size < 2) return 1f
        val hypPos = hypothesisOrderIds.withIndex().associate { (idx, id) -> id to idx }
        var totalPairs = 0
        var orderedPairs = 0
        for (i in 0 until referenceOrderIds.size) {
            for (j in i + 1 until referenceOrderIds.size) {
                totalPairs++
                val pi = hypPos[referenceOrderIds[i]]
                val pj = hypPos[referenceOrderIds[j]]
                if (pi != null && pj != null && pi < pj) {
                    orderedPairs++
                }
            }
        }
        return if (totalPairs == 0) 1f else orderedPairs.toFloat() / totalPairs
    }

    /** Normalized character similarity in [0f, 1f] used for cross-engine agreement. */
    fun textSimilarity(first: String, second: String): Float {
        val a = normalizeForEval(first)
        val b = normalizeForEval(second)
        if (a.isEmpty() && b.isEmpty()) return 1f
        val maxLen = maxOf(a.length, b.length)
        if (maxLen == 0) return 1f
        val dist = levenshtein(a.toList(), b.toList())
        return (1f - dist.toFloat() / maxLen).coerceIn(0f, 1f)
    }

    fun evaluateSample(
        sampleId: String,
        category: String,
        referenceText: String,
        hypothesisText: String,
        flaggedUncertaintyRatio: Float,
        referenceTable: List<List<String>>? = null,
        hypothesisTable: List<List<String>>? = null,
        referenceOrderIds: List<String>? = null,
        hypothesisOrderIds: List<String>? = null
    ): OcrBenchmarkReport = OcrBenchmarkReport(
        sampleId = sampleId,
        documentCategory = category,
        cer = computeCer(referenceText, hypothesisText),
        wer = computeWer(referenceText, hypothesisText),
        numericAccuracy = computeNumericAccuracy(referenceText, hypothesisText),
        missingWordRatio = computeMissingWordRatio(referenceText, hypothesisText),
        tableCellAccuracy = if (referenceTable != null && hypothesisTable != null) {
            computeTableCellAccuracy(referenceTable, hypothesisTable)
        } else null,
        layoutOrderAccuracy = if (referenceOrderIds != null && hypothesisOrderIds != null) {
            computeLayoutOrderAccuracy(referenceOrderIds, hypothesisOrderIds)
        } else null,
        flaggedUncertaintyRatio = flaggedUncertaintyRatio.coerceIn(0f, 1f)
    )

    private fun normalizeForEval(text: String): String =
        text.trim().replace(Regex("\\s+"), " ")

    private fun <T> levenshtein(a: List<T>, b: List<T>): Int {
        if (a.isEmpty()) return b.size
        if (b.isEmpty()) return a.size
        var prev = IntArray(b.size + 1) { it }
        var curr = IntArray(b.size + 1)
        for (i in 1..a.size) {
            curr[0] = i
            for (j in 1..b.size) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = minOf(
                    curr[j - 1] + 1,
                    prev[j] + 1,
                    prev[j - 1] + cost
                )
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.size]
    }
}
