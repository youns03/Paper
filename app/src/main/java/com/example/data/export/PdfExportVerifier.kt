package com.example.data.export

import android.content.Context
import com.example.domain.model.BlockType
import com.example.domain.model.ExportVerificationResult
import com.example.domain.model.ProjectDocument
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import java.io.File

/**
 * Post-export verifier that re-reads the generated PDF using PdfBox-Android to confirm:
 * - The PDF is valid and readable with the expected page count.
 * - Text inside the PDF is real selectable/searchable text (not rasterized as an image).
 * - Character coverage and numeric tokens match the approved pre-export content.
 */
object PdfExportVerifier {

    private const val MIN_COVERAGE_RATIO = 0.80f
    private val NUMBER_REGEX = Regex("[0-9٠-٩]+(?:[.,/\\-][0-9٠-٩]+)*")

    fun verify(
        context: Context,
        pdfFile: File,
        document: ProjectDocument,
        expectedOutputPages: Int
    ): ExportVerificationResult {
        val expectedText = buildExpectedText(document)
        val expectedChars = countNonWhitespace(expectedText)

        if (!pdfFile.isFile || pdfFile.length() <= 0L) {
            return ExportVerificationResult(
                passed = false,
                outputPageCount = 0,
                extractedCharCount = 0,
                expectedCharCount = expectedChars,
                coverageRatio = 0f,
                missingNumbers = emptyList(),
                warnings = listOf("ملف PDF المُصدَّر غير موجود أو فارغ.")
            )
        }

        return try {
            PDFBoxResourceLoader.init(context.applicationContext)
            PDDocument.load(pdfFile).use { pd ->
                val actualPages = pd.numberOfPages
                val stripper = PDFTextStripper()
                val extracted = stripper.getText(pd).orEmpty()
                val result = evaluateTextCoverage(
                    expectedText = expectedText,
                    extractedText = extracted,
                    expectedPages = expectedOutputPages,
                    actualPages = actualPages
                )
                result
            }
        } catch (err: Exception) {
            ExportVerificationResult(
                passed = false,
                outputPageCount = expectedOutputPages,
                extractedCharCount = 0,
                expectedCharCount = expectedChars,
                coverageRatio = 0f,
                missingNumbers = emptyList(),
                warnings = listOf("تعذّرت إعادة قراءة PDF للتحقق بعد التصدير: ${err.localizedMessage ?: err.javaClass.simpleName}")
            )
        }
    }

    /**
     * Pure-Kotlin evaluation core so verification logic can be thoroughly unit-tested on JVM.
     */
    internal fun evaluateTextCoverage(
        expectedText: String,
        extractedText: String,
        expectedPages: Int,
        actualPages: Int
    ): ExportVerificationResult {
        val expectedChars = countNonWhitespace(expectedText)
        val extractedChars = countNonWhitespace(extractedText)
        val warnings = mutableListOf<String>()

        if (actualPages != expectedPages) {
            warnings += "اختلاف في عدد الصفحات: المتوقع $expectedPages والمقروء $actualPages."
        }
        if (expectedChars > 0 && extractedChars == 0) {
            warnings += "الملف الناتج لا يحتوي على نص قابل للتحديد أو البحث (قد يكون مصوّراً)."
        }

        val coverageRatio = if (expectedChars == 0) 1f
        else (extractedChars.toFloat() / expectedChars.toFloat()).coerceIn(0f, 1.5f)

        if (expectedChars > 0 && coverageRatio < MIN_COVERAGE_RATIO) {
            val pct = (coverageRatio * 100).toInt()
            warnings += "نسبة النص المقروء بعد التصدير منخفضة ($pct%) — قد يكون هناك نص مفقود أو غير مضمّن."
        }

        // Verify critical numeric sequences remain present in the exported PDF text layer.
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

        val passed = warnings.isEmpty() || (actualPages == expectedPages && extractedChars > 0 && coverageRatio >= MIN_COVERAGE_RATIO && missingNumbers.isEmpty())
        return ExportVerificationResult(
            passed = passed,
            outputPageCount = actualPages,
            extractedCharCount = extractedChars,
            expectedCharCount = expectedChars,
            coverageRatio = coverageRatio,
            missingNumbers = missingNumbers,
            warnings = warnings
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
                            row.forEach { cell ->
                                if (cell.isNotBlank()) sb.append(cell).append(' ')
                            }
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
                    '٠' -> '0'
                    '١' -> '1'
                    '٢' -> '2'
                    '٣' -> '3'
                    '٤' -> '4'
                    '٥' -> '5'
                    '٦' -> '6'
                    '٧' -> '7'
                    '٨' -> '8'
                    '٩' -> '9'
                    else -> ch
                }
            )
        }
    }
}
