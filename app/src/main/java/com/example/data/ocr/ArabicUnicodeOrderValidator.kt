package com.example.data.ocr

import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.TextDirection

data class UnicodeValidationReport(
    val isValid: Boolean,
    val expectedDirection: TextDirection,
    val hasReplacementChars: Boolean,
    val hasStrayPresentationForms: Boolean,
    val hasOrphanedDiacritics: Boolean,
    val hasUnbalancedDelimiters: Boolean,
    val hasIntraWordScriptMixing: Boolean,
    val warnings: List<String>
)

/**
 * Independent validator for **Unicode integrity, text direction (RTL/LTR), reading order,
 * and balanced delimiters** — strictly decoupled from OCR character recognition.
 */
object ArabicUnicodeOrderValidator {

    private val frenchAccents = "àâæçéèêëîïôœùûüÿÀÂÆÇÉÈÊËÎÏÔŒÙÛÜŸ"

    fun detectScriptDirection(text: String): TextDirection {
        val ar = text.count { it.code in 0x0621..0x064A || it.code in 0x0671..0x06D3 }
        val lat = text.count { it in 'a'..'z' || it in 'A'..'Z' || it in frenchAccents }
        return when {
            ar == 0 && lat == 0 -> TextDirection.AUTO
            ar >= lat -> TextDirection.RTL
            else -> TextDirection.LTR
        }
    }

    /** Detects per-region dominant language (`ar`, `fr`, `en`) without mutating text. */
    fun detectRegionLanguage(text: String, fallback: String = "ar"): String {
        val ar = text.count { it.code in 0x0621..0x064A || it.code in 0x0671..0x06D3 }
        val lat = text.count { it in 'a'..'z' || it in 'A'..'Z' || it in frenchAccents }
        val hasFr = text.any { it in frenchAccents }
        val total = ar + lat
        if (total == 0) return fallback
        return when {
            ar.toFloat() / total >= 0.35f -> "ar"
            hasFr -> "fr"
            else -> "en"
        }
    }

    fun validateText(text: String, declaredDirection: TextDirection = TextDirection.AUTO): UnicodeValidationReport {
        val warnings = mutableListOf<String>()
        val hasReplacement = text.any { it == '\uFFFD' || it.code in 0x0000..0x0008 || it.code in 0x000E..0x001F }
        if (hasReplacement) {
            warnings += "رموز Unicode تالفة أو غير قابلة لفك التشفير (U+FFFD/تحكم)."
        }

        val presCount = text.count { it.code in 0xFB50..0xFDFF || it.code in 0xFE70..0xFEFF }
        val hasStrayPres = presCount > 0 && presCount.toFloat() / text.length.coerceAtLeast(1) > 0.15f
        if (hasStrayPres) {
            warnings += "أشكال عرض عربية غير مطبّعة (قد يكون النص مفصولًا أو ناتجًا من ترميز PDF خاطئ)."
        }

        val hasOrphanedDiacritics = hasOrphanedCombiningMarks(text)
        if (hasOrphanedDiacritics) {
            warnings += "علامات تشكيل يتيمة في بداية كلمة أو بعد مسافة (مؤشر خطأ ترتيب RTL)."
        }

        val hasUnbalanced = hasUnbalancedDelimiters(text)
        if (hasUnbalanced) {
            warnings += "أقواس أو علامات تنصيص غير متوازنة (قد يعكس اتجاه BiDi)."
        }

        val hasIntraWordMix = text.split(Regex("\\s+")).any { word ->
            val clean = word.filter { it.isLetter() }
            if (clean.length < 3) return@any false
            val hasAr = clean.any { it.code in 0x0621..0x064A }
            val hasLat = clean.any { it in 'a'..'z' || it in 'A'..'Z' || it in frenchAccents }
            hasAr && hasLat
        }
        if (hasIntraWordMix) {
            warnings += "مزج حروف عربية ولاتينية داخل نفس الكلمة — احتمال خطأ تقطيع أو تعرف."
        }

        val expectedDir = detectScriptDirection(text)
        if (declaredDirection != TextDirection.AUTO && expectedDir != TextDirection.AUTO && declaredDirection != expectedDir) {
            warnings += "تعارض اتجاه النص المصرح به (${declaredDirection.name}) مع اتجاه المحتوى الفعلي (${expectedDir.name})."
        }

        val isValid = !hasReplacement && !hasStrayPres && !hasOrphanedDiacritics && !hasUnbalanced && !hasIntraWordMix
        return UnicodeValidationReport(
            isValid = isValid,
            expectedDirection = expectedDir,
            hasReplacementChars = hasReplacement,
            hasStrayPresentationForms = hasStrayPres,
            hasOrphanedDiacritics = hasOrphanedDiacritics,
            hasUnbalancedDelimiters = hasUnbalanced,
            hasIntraWordScriptMixing = hasIntraWordMix,
            warnings = warnings
        )
    }

    /** Checks reading-order monotonicity: headers before body, body before footers. */
    fun validateReadingOrder(blocks: List<DocumentBlock>): List<String> {
        val sorted = blocks.sortedBy { it.readingOrder }
        val warnings = mutableListOf<String>()
        var seenBody = false
        var seenFooter = false
        for (b in sorted) {
            when (b.type) {
                BlockType.HEADER -> if (seenBody || seenFooter) {
                    warnings += "ترتيب قراءة غير منطقي: ترويسة ظهرت بعد المتن أو التذييل."
                }
                BlockType.FOOTER -> seenFooter = true
                else -> {
                    if (seenFooter) warnings += "ترتيب قراءة غير منطقي: عنصر متن ظهر بعد التذييل."
                    seenBody = true
                }
            }
        }
        return warnings.distinct()
    }

    private fun hasOrphanedCombiningMarks(text: String): Boolean {
        for (i in text.indices) {
            val code = text[i].code
            val isMark = code in 0x064B..0x065F || code == 0x0670
            if (isMark) {
                val prev = text.getOrNull(i - 1)
                if (prev == null || prev.isWhitespace() || prev.code !in 0x0621..0x06D3) {
                    return true
                }
            }
        }
        return false
    }

    private fun hasUnbalancedDelimiters(text: String): Boolean {
        var round = 0; var square = 0; var guillemet = 0
        for (ch in text) {
            when (ch) {
                '(' -> round++
                ')' -> round--
                '[' -> square++
                ']' -> square--
                '«' -> guillemet++
                '»' -> guillemet--
            }
            if (round < 0 || square < 0 || guillemet < 0) return true
        }
        return round != 0 || square != 0 || guillemet != 0
    }
}
