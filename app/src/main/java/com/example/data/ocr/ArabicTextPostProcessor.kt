package com.example.data.ocr

import com.example.domain.model.TextDirection
import java.text.Normalizer

data class ArabicPostProcessResult(
    val rawText: String,
    val normalizedText: String,
    val suggestedCorrection: String?,
    val detectedLanguage: String,
    val direction: TextDirection,
    val hasMixedDirections: Boolean,
    val riskFlags: List<String>
)

/**
 * Arabic-aware OCR post-processor that strictly separates safe normalization from
 * suggested corrections.
 *
 * Hard safety rule: NEVER silently alters numbers, dates, amounts, currencies,
 * proper names, or table cells. Always preserves [rawText] verbatim.
 */
object ArabicTextPostProcessor {

    private val tatweelRegex = Regex("""ـ{2,}""")
    private val multiSpaceRegex = Regex("""[ \t]{2,}""")
    private val spaceBeforePunctRegex = Regex("""\s+([،؛؟:.!])""")
    private val digitOrAmountRegex = Regex("""[0-9\u0660-\u0669\u06F0-\u06F9]+(?:[.,:/-][0-9\u0660-\u0669\u06F0-\u06F9]+)*%?""")
    private val dateLikeRegex = Regex("""\b(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4})\b""")
    private val garbledSymbolsRegex = Regex("""[~`^\\|<>{}\[\]_]{2,}""")
    private val arabicCharRange = { c: Char ->
        c.code in 0x0600..0x06FF ||
            c.code in 0x0750..0x077F ||
            c.code in 0x08A0..0x08FF ||
            c.code in 0xFB50..0xFDFF ||
            c.code in 0xFE70..0xFEFF
    }
    private val frenchAccents = "àâæçéèêëîïôœùûüÿÀÂÆÇÉÈÊËÎÏÔŒÙÛÜŸ"

    /**
     * Normalizes presentation forms (PDF/OCR ligatures) and flags OCR artifacts without
     * mutating semantic values like numbers, dates, amounts, or table cells.
     */
    fun process(rawText: String, isTableCell: Boolean = false): ArabicPostProcessResult {
        val riskFlags = mutableListOf<String>()
        val trimmed = rawText.trim()
        if (trimmed.isEmpty()) {
            return ArabicPostProcessResult(
                rawText = rawText,
                normalizedText = "",
                suggestedCorrection = null,
                detectedLanguage = "ar",
                direction = TextDirection.AUTO,
                hasMixedDirections = false,
                riskFlags = emptyList()
            )
        }

        // NFKC safely converts Arabic Presentation Forms-A/B (e.g. ﻻ -> لا) to standard letters.
        val presentationNormalized = if (trimmed.any { it.code in 0xFB50..0xFEFF }) {
            Normalizer.normalize(trimmed, Normalizer.Form.NFKC)
        } else {
            trimmed
        }

        val normalized = presentationNormalized
            .replace("\u200F", "")
            .replace("\u200E", "")
            .replace(multiSpaceRegex, " ")
            .trim()

        val arabicCount = normalized.count(arabicCharRange)
        val latinCount = normalized.count { it in 'a'..'z' || it in 'A'..'Z' || it in frenchAccents }
        val totalLetters = (arabicCount + latinCount).coerceAtLeast(1)
        val hasMixed = arabicCount >= 2 && latinCount >= 2
        val detectedLang = when {
            arabicCount.toFloat() / totalLetters >= 0.35f -> "ar"
            normalized.any { it in frenchAccents } -> "fr"
            else -> "en"
        }
        val direction = if (arabicCount >= latinCount && arabicCount > 0) {
            TextDirection.RTL
        } else if (latinCount > 0) {
            TextDirection.LTR
        } else {
            TextDirection.AUTO
        }

        // Detect suspicious OCR artifacts for human review.
        if (garbledSymbolsRegex.containsMatchIn(normalized)) {
            riskFlags += "وجود رموز غير مألوفة ناتجة عن OCR"
        }
        if (hasUnbalancedBrackets(normalized)) {
            riskFlags += "أقواس غير متوازنة"
        }
        if (hasMixed && !isTableCell) {
            riskFlags += "نص مختلط عربي/لاتيني — يُرجى التحقق من ترتيب الكلمات"
        }
        if (normalized.count { it == '\uFFFD' } > 0) {
            riskFlags += "أحرف غير قابلة لفك التشفير"
        }
        if (containsMixedDigitScripts(normalized)) {
            riskFlags += "مزج بين الأرقام الهندية والعربية داخل نفس السطر"
        }
        val unicodeCheck = ArabicUnicodeOrderValidator.validateText(normalized, direction)
        if (unicodeCheck.hasIntraWordScriptMixing) {
            riskFlags += "مزج حروف عربية ولاتينية داخل نفس الكلمة — تحقّق من التقطيع"
        }
        if (unicodeCheck.hasOrphanedDiacritics) {
            riskFlags += "علامة تشكيل منفصلة أو يتيمة — مؤشر خطأ ترتيب RTL"
        }

        // Generate a conservative, user-reviewable suggestion ONLY for prose (never tables).
        val suggestion = if (isTableCell) {
            null
        } else {
            buildSafeSuggestion(normalized)
        }

        return ArabicPostProcessResult(
            rawText = rawText,
            normalizedText = normalized,
            suggestedCorrection = suggestion,
            detectedLanguage = detectedLang,
            direction = direction,
            hasMixedDirections = hasMixed,
            riskFlags = riskFlags
        )
    }

    /**
     * Checks numeric/date preservation between two candidate strings.
     * Used by the dual-engine verifier and post-processor safety guard.
     */
    fun extractNumbersAndDates(text: String): Set<String> {
        val normalizedDigits = convertIndicDigitsToWestern(text)
        val nums = digitOrAmountRegex.findAll(normalizedDigits).map { it.value }
        val dates = dateLikeRegex.findAll(normalizedDigits).map { it.value }
        return (nums + dates).filter { it.isNotBlank() }.toSet()
    }

    fun convertIndicDigitsToWestern(input: String): String = buildString(input.length) {
        for (c in input) {
            when (c) {
                in '\u0660'..'\u0669' -> append(('0'.code + (c.code - '\u0660'.code)).toChar())
                in '\u06F0'..'\u06F9' -> append(('0'.code + (c.code - '\u06F0'.code)).toChar())
                else -> append(c)
            }
        }
    }

    private fun buildSafeSuggestion(text: String): String? {
        var candidate = text
            .replace(tatweelRegex, "")
            .replace(spaceBeforePunctRegex, "$1")
            .replace(Regex("""\s+"""), " ")
            .trim()

        // Guard: if any number/date/amount changed, reject the suggestion immediately.
        if (extractNumbersAndDates(text) != extractNumbersAndDates(candidate)) {
            return null
        }
        return candidate.takeIf { it.isNotBlank() && it != text }
    }

    private fun hasUnbalancedBrackets(text: String): Boolean {
        var round = 0
        var square = 0
        for (c in text) {
            when (c) {
                '(' -> round++
                ')' -> round--
                '[' -> square++
                ']' -> square--
            }
            if (round < 0 || square < 0) return true
        }
        return round != 0 || square != 0
    }

    private fun containsMixedDigitScripts(text: String): Boolean {
        val hasWestern = text.any { it in '0'..'9' }
        val hasArabicIndic = text.any { it in '\u0660'..'\u0669' }
        return hasWestern && hasArabicIndic
    }
}
