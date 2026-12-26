package com.example.data.export

import android.content.Context
import com.example.domain.model.BlockType
import com.example.domain.model.ExportVerificationResult
import com.example.domain.model.ProjectDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

class ExportVerificationException(
    val verification: ExportVerificationResult
) : IllegalStateException(
    buildString {
        append("فشل التحقق من سلامة ملف PDF المُصدَّر:\n")
        verification.warnings.forEach { append("• ").append(it).append('\n') }
        append("تبقى جميع نتائج OCR والتعديلات محفوظة — يمكنك إعادة محاولة التصدير مباشرة.")
    }.trim()
)

object PdfExportVerifier {

    private const val MIN_COVERAGE_RATIO = 0.78f
    private const val MIN_ARABIC_RATIO = 0.55f
    private val NUMBER_REGEX = Regex("[0-9٠-٩]+(?:[.,/\\-][0-9٠-٩]+)*")

    fun verify(
        context: Context,
        pdfFile: File,
        document: ProjectDocument,
        expectedOutputPages: Int,
        engineUsed: String = "pdfbox-android:2.0.27.0"
    ): ExportVerificationResult {
        val expectedText = buildExpectedText(document)
        val expectedChars = countNonWhitespace(expectedText)
        val expectedArabic = ArabicPdfShaper.countArabicLetters(expectedText)

        if (!pdfFile.isFile || pdfFile.length() <= 0L) {
            return ExportVerificationResult(
                passed = false,
                outputPageCount = 0,
                extractedCharCount = 0,
                expectedCharCount = expectedChars,
                coverageRatio = 0f,
                missingNumbers = emptyList(),
                warnings = listOf("ملف PDF المُصدَّر غير موجود أو فارغ (0 بايت)."),
                arabicCharCount = 0,
                expectedArabicCharCount = expectedArabic,
                hasValidArabicText = expectedArabic == 0,
                engineUsed = engineUsed
            )
        }

        return try {
            PDFBoxResourceLoader.init(context.applicationContext)
            PDDocument.load(pdfFile).use { pd ->
                val actualPages = pd.numberOfPages
                val stripper = PDFTextStripper().apply { setSortByPosition(false) }
                val extracted = stripper.getText(pd).orEmpty()
                evaluateTextCoverage(
                    expectedText = expectedText,
                    extractedText = extracted,
                    expectedPages = expectedOutputPages,
                    actualPages = actualPages,
                    engineUsed = engineUsed
                )
            }
        } catch (err: Exception) {
            ExportVerificationResult(
                passed = false,
                outputPageCount = 0,
                extractedCharCount = 0,
                expectedCharCount = expectedChars,
                coverageRatio = 0f,
                missingNumbers = emptyList(),
                warnings = listOf("تعذّرت إعادة قراءة PDF للتحقق بعد التصدير: ${err.localizedMessage ?: err.javaClass.simpleName}"),
                arabicCharCount = 0,
                expectedArabicCharCount = expectedArabic,
                hasValidArabicText = false,
                engineUsed = engineUsed
            )
        }
    }

    internal fun evaluateTextCoverage(
        expectedText: String,
        extractedText: String,
        expectedPages: Int,
        actualPages: Int,
        engineUsed: String = "pdfbox-android:2.0.27.0"
    ): ExportVerificationResult {
        val expectedChars = countNonWhitespace(expectedText)
        val extractedChars = countNonWhitespace(extractedText)
        val expectedArabic = ArabicPdfShaper.countArabicLetters(expectedText)
        val extractedArabic = ArabicPdfShaper.countArabicLetters(extractedText)
        val warnings = mutableListOf<String>()

        if (actualPages <= 0 || actualPages != expectedPages) {
            warnings += "اختلاف في عدد الصفحات: المتوقع $expectedPages والمقروء $actualPages."
        }
        if (expectedChars > 0 && extractedChars == 0) {
            warnings += "الملف الناتج فارغ من النص القابل للتحديد والبحث (0 حرف مستخرج)."
        }

        val coverageRatio = if (expectedChars == 0) 1f
        else (extractedChars.toFloat() / expectedChars.toFloat()).coerceIn(0f, 1.5f)

        if (expectedChars > 0 && coverageRatio < MIN_COVERAGE_RATIO) {
            val pct = (coverageRatio * 100).toInt()
            warnings += "نسبة النص المقروء بعد التصدير منخفضة ($pct%) — قد توجد فقرات أو صفحات مفقودة."
        }

        val hasValidArabic = if (expectedArabic >= 8) {
            val arabicRatio = extractedArabic.toFloat() / expectedArabic.toFloat()
            if (extractedArabic == 0) {
                warnings += "لم يُكتشف أي نص عربي داخل طبقة النص المستخرجة من PDF رغم وجود $expectedArabic حرف عربي في المستند."
                false
            } else if (arabicRatio < MIN_ARABIC_RATIO) {
                warnings += "نسبة الحروف العربية المستخرجة من PDF منخفضة (${(arabicRatio * 100).toInt()}%) — قد توجد أحرف مفقودة أو غير مشكّلة."
                false
            } else {
                true
            }
        } else {
            true
        }

        val normalizedExtracted = normalizeDigits(extractedText)
        val expectedNumbers = NUMBER_REGEX.findAll(expectedText)
            .map { normalizeDigits(it.value) }
            .filter { it.length >= 2 }
            .distinct()
            .toList()
        val missingNumbers = expectedNumbers.filterNot { num ->
            normalizedExtracted.contains(num)
        }.take(20)

        if (missingNumbers.isNotEmpty()) {
            warnings += "أرقام/تواريخ لم تظهر بوضوح في طبقة النص الناتجة: ${missingNumbers.take(6).joinToString("، ")}."
        }

        val passed = actualPages > 0 &&
            actualPages == expectedPages &&
            (expectedChars == 0 || (extractedChars > 0 && coverageRatio >= MIN_COVERAGE_RATIO)) &&
            hasValidArabic &&
            missingNumbers.isEmpty()

        return ExportVerificationResult(
            passed = passed,
            outputPageCount = actualPages,
            extractedCharCount = extractedChars,
            expectedCharCount = expectedChars,
            coverageRatio = coverageRatio,
            missingNumbers = missingNumbers,
            warnings = warnings,
            arabicCharCount = extractedArabic,
            expectedArabicCharCount = expectedArabic,
            hasValidArabicText = hasValidArabic,
            engineUsed = engineUsed
        )
    }

    internal fun buildExpectedText(document: ProjectDocument): String {
        val sb = StringBuilder()
        document.pages.sortedBy { it.pageIndex }.forEach { page ->
            page.blocks.sortedBy { it.readingOrder }.forEach { block ->
                when (block.type) {
                    BlockType.IMAGE -> Unit
                    BlockType.TABLE -> {
                        if (block.text.isNotBlank()) sb.append(block.text).append('\n')
                        block.tableData?.rows?.forEach { row ->
                            row.forEach { cell -> if (cell.isNotBlank()) sb.append(cell).append(' ') }
                            sb.append('\n')
                        }
                    }
                    else -> if (!block.isFullPageFallback && block.text.isNotBlank()) {
                        sb.append(block.text).append('\n')
                    }
                }
            }
        }
        return sb.toString()
    }

    private fun countNonWhitespace(text: String): Int = text.count { !it.isWhitespace() }

    private fun normalizeDigits(input: String): String = buildString(input.length) {
        for (ch in input) {
            append(
                when (ch) {
                    '٠', '۰' -> '0'
                    '١', '۱' -> '1'
                    '٢', '۲' -> '2'
                    '٣', '۳' -> '3'
                    '٤', '۴' -> '4'
                    '٥', '۵' -> '5'
                    '٦', '۶' -> '6'
                    '٧', '۷' -> '7'
                    '٨', '۸' -> '8'
                    '٩', '۹' -> '9'
                    else -> ch
                }
            )
        }
    }
}
