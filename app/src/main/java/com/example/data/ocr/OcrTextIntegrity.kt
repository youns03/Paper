package com.example.data.ocr

data class OcrTextIntegrityResult(
    val needsReview: Boolean,
    val unreadable: Boolean,
    val reasons: List<String>
)

/**
 * Conservative, language-agnostic OCR sanity checks.
 *
 * This does not try to correct OCR. It only identifies output dominated by symbols
 * or implausible single-glyph tokens so it can be reviewed or replaced by the source
 * page image instead of being silently presented as a clean digital document.
 */
object OcrTextIntegrity {

    fun inspect(text: String, isTableCell: Boolean = false): OcrTextIntegrityResult {
        val visible = text.filterNot { it.isWhitespace() }
        if (visible.isEmpty()) {
            return OcrTextIntegrityResult(
                needsReview = false,
                unreadable = true,
                reasons = listOf("نتيجة OCR فارغة")
            )
        }

        val letterOrDigitCount = visible.count { Character.isLetterOrDigit(it) }
        if (letterOrDigitCount == 0 && visible.length >= 4) {
            return OcrTextIntegrityResult(
                needsReview = true,
                unreadable = true,
                reasons = listOf("نتيجة OCR لا تحتوي على حروف أو أرقام قابلة للقراءة")
            )
        }

        val symbolCount = visible.count { character ->
            val type = Character.getType(character)
            type == Character.MATH_SYMBOL.toInt() ||
                type == Character.CURRENCY_SYMBOL.toInt() ||
                type == Character.MODIFIER_SYMBOL.toInt() ||
                type == Character.OTHER_SYMBOL.toInt() ||
                character == '\uFFFD'
        }
        val symbolRatio = symbolCount.toFloat() / visible.length.coerceAtLeast(1)
        val reasons = mutableListOf<String>()
        var suspicious = false

        if (visible.length >= 12 && symbolCount >= 4 && symbolRatio >= 0.28f) {
            suspicious = true
            reasons += "نسبة مرتفعة من الرموز غير النصية في نتيجة OCR"
        }

        if (!isTableCell) {
            val tokens = Regex("""[\\p{L}\\p{N}]+""")
                .findAll(text)
                .map { it.value }
                .toList()
            if (tokens.size >= 8) {
                val singleGlyphRatio = tokens.count { token -> token.codePointCount(0, token.length) == 1 }
                    .toFloat() / tokens.size
                if (singleGlyphRatio >= 0.72f) {
                    suspicious = true
                    reasons += "تجزئة غير طبيعية: معظم كلمات OCR حرف أو رقم منفرد"
                }
            }
        }

        return OcrTextIntegrityResult(
            needsReview = suspicious,
            unreadable = false,
            reasons = reasons
        )
    }
}
