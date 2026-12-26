package com.example.data.export

import android.icu.text.ArabicShaping
import java.text.Bidi
import java.text.BreakIterator
import java.util.Locale

/**
 * Converts logical Unicode Arabic text into the visual glyph order required by the
 * low-level PDF text operators, while keeping ActualText in logical order for search/copy.
 *
 * This class deliberately performs presentation-form shaping and BiDi run ordering only
 * for visual drawing. Callers must retain the original logical string for PDF ActualText.
 */
internal object ArabicPdfShaper {

    fun containsArabic(text: String): Boolean =
        text.codePoints().anyMatch { cp ->
            Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC
        }

    fun countArabicLetters(text: String): Int =
        text.codePoints().filter { cp ->
            Character.isLetter(cp) &&
                Character.UnicodeScript.of(cp) == Character.UnicodeScript.ARABIC
        }.count().toInt()

    /**
     * Shapes Arabic joining forms, then reorders BiDi runs into visual order.
     * LTR runs (Latin words and numbers) retain their internal order.
     */
    fun shapeForPdfVisual(
        logicalText: String,
        baseRtl: Boolean = containsArabic(logicalText)
    ): String {
        if (logicalText.isEmpty() || !containsArabic(logicalText)) return logicalText

        val shaped = runCatching {
            ArabicShaping(ArabicShaping.LETTERS_SHAPE).shape(logicalText)
        }.getOrDefault(logicalText)

        val bidi = Bidi(
            shaped,
            if (baseRtl) Bidi.DIRECTION_RIGHT_TO_LEFT else Bidi.DIRECTION_LEFT_TO_RIGHT
        )
        val runCount = bidi.runCount
        if (runCount <= 1) {
            return if (baseRtl) reverseGraphemeClusters(shaped) else shaped
        }

        data class VisualRun(val start: Int, val limit: Int, val level: Byte)

        val levels = ByteArray(runCount)
        val runs: Array<Any?> = Array(runCount) { index ->
            val level = bidi.getRunLevel(index)
            levels[index] = level
            VisualRun(bidi.getRunStart(index), bidi.getRunLimit(index), level)
        }
        Bidi.reorderVisually(levels, 0, runs, 0, runCount)

        return buildString(shaped.length) {
            for (item in runs) {
                val run = item as VisualRun
                val segment = shaped.substring(run.start, run.limit)
                append(if ((run.level.toInt() and 1) == 1) {
                    reverseGraphemeClusters(segment)
                } else {
                    segment
                })
            }
        }
    }

    /** Reverse grapheme clusters rather than UTF-16 code units, preserving combining marks. */
    private fun reverseGraphemeClusters(text: String): String {
        val iterator = BreakIterator.getCharacterInstance(Locale.ROOT)
        iterator.setText(text)
        val clusters = ArrayList<String>()
        var start = iterator.first()
        var end = iterator.next()
        while (end != BreakIterator.DONE) {
            clusters += text.substring(start, end)
            start = end
            end = iterator.next()
        }
        return clusters.asReversed().joinToString(separator = "")
    }
}
