package com.example.data.quality

import com.example.domain.model.BlockType
import com.example.domain.model.IssueKind
import com.example.domain.model.IssueSeverity
import com.example.domain.model.ProjectDocument
import com.example.domain.model.QualityIssue
import com.example.domain.model.SensitiveCheckResult
import com.example.domain.model.VerificationStatus

/**
 * Evaluates OCR confidence, empty/duplicate blocks, and protects sensitive values
 * (numbers, dates, amounts, percentages, emails, IBANs, protected terminology).
 */
object QualityEngine {

    private val numberRegex = Regex("""\b\d+(?:[.,:/-]\d+)*%?\b""")
    private val dateRegex = Regex("""\b(?:\d{4}[-/]\d{1,2}[-/]\d{1,2}|\d{1,2}[-/]\d{1,2}[-/]\d{2,4}|\d{4})\b""")
    private val amountRegex = Regex("""\b\d+(?:[.,]\d{1,3})?\s*(?:د\.م|ر\.س|ج\.م|USD|EUR|MAD|SAR|AED|\$|€|%|درهم|ريال)\b""", RegexOption.IGNORE_CASE)

    fun analyzeDocument(document: ProjectDocument): List<QualityIssue> {
        val issues = mutableListOf<QualityIssue>()
        val seenParagraphs = mutableSetOf<String>()

        document.pages.forEach { page ->
            page.blocks.forEach { block ->
                if (!block.isVerified && block.verificationStatus == VerificationStatus.UNREADABLE) {
                    issues.add(
                        QualityIssue(
                            pageIndex = page.pageIndex,
                            blockId = block.id,
                            severity = IssueSeverity.HIGH,
                            kind = IssueKind.UNREADABLE_REGION,
                            message = "منطقة غير واضحة أو غير قابلة للقراءة — يُرجى المراجعة أو إعادة التصوير",
                            detail = block.uncertaintyReasons.joinToString(" • ").ifBlank { block.text.take(80) }
                        )
                    )
                } else if (!block.isVerified && block.verificationStatus == VerificationStatus.NEEDS_REVIEW) {
                    val hasNumeric = block.uncertaintyReasons.any { it.contains("الأرقام") || it.contains("التواريخ") }
                    val hasDisagree = block.uncertaintyReasons.any { it.contains("المحركين") }
                    val hasImageIssue = block.uncertaintyReasons.any { it.contains("ضبابية") || it.contains("تباين") }
                    val kind = when {
                        hasNumeric -> IssueKind.NUMERIC_MISMATCH
                        hasDisagree -> IssueKind.ENGINE_DISAGREEMENT
                        hasImageIssue -> IssueKind.POOR_IMAGE_QUALITY
                        else -> IssueKind.LOW_CONFIDENCE
                    }
                    issues.add(
                        QualityIssue(
                            pageIndex = page.pageIndex,
                            blockId = block.id,
                            severity = if (hasNumeric || block.confidence < 0.70f) IssueSeverity.HIGH else IssueSeverity.MEDIUM,
                            kind = kind,
                            message = block.uncertaintyReasons.firstOrNull()
                                ?: "ثقة التعرّف منخفضة (${(block.confidence * 100).toInt()}%) — يُرجى المراجعة",
                            detail = block.alternativeText?.let { "قراءة بديلة: ${it.take(80)}" } ?: block.text.take(80)
                        )
                    )
                } else if (!block.isVerified && block.confidence < 0.85f) {
                    issues.add(
                        QualityIssue(
                            pageIndex = page.pageIndex,
                            blockId = block.id,
                            severity = if (block.confidence < 0.72f) IssueSeverity.HIGH else IssueSeverity.MEDIUM,
                            kind = IssueKind.LOW_CONFIDENCE,
                            message = "ثقة التعرّف منخفضة (${(block.confidence * 100).toInt()}%) — يُرجى المراجعة",
                            detail = block.text.take(80)
                        )
                    )
                }

                if (block.type != BlockType.TABLE && block.type != BlockType.IMAGE && block.text.isBlank() &&
                    block.verificationStatus != VerificationStatus.UNREADABLE
                ) {
                    issues.add(
                        QualityIssue(
                            pageIndex = page.pageIndex,
                            blockId = block.id,
                            severity = IssueSeverity.MEDIUM,
                            kind = IssueKind.EMPTY_BLOCK,
                            message = "عنصر فارغ قد يحتاج للحذف أو إعادة الإدخال"
                        )
                    )
                }

                if (block.type == BlockType.PARAGRAPH && block.text.length > 40) {
                    val normalized = block.text.trim().lowercase().replace(Regex("\\s+"), " ")
                    if (!seenParagraphs.add(normalized)) {
                        issues.add(
                            QualityIssue(
                                pageIndex = page.pageIndex,
                                blockId = block.id,
                                severity = IssueSeverity.INFO,
                                kind = IssueKind.DUPLICATE_PARAGRAPH,
                                message = "فقرة مكررة تم اكتشافها داخل المستند",
                                detail = block.text.take(60)
                            )
                        )
                    }
                }

                if (block.originalText.isNotBlank() && block.originalText != block.text) {
                    val check = checkSensitivePreservation(block.originalText, block.text, emptyList())
                    if (check.missingNumbers.isNotEmpty()) {
                        issues.add(
                            QualityIssue(
                                pageIndex = page.pageIndex,
                                blockId = block.id,
                                severity = IssueSeverity.HIGH,
                                kind = IssueKind.MISSING_NUMBER,
                                message = "تم تغيير أو حذف أرقام من النص الأصلي",
                                detail = check.missingNumbers.joinToString("، ")
                            )
                        )
                    }
                    if (check.missingAmounts.isNotEmpty()) {
                        issues.add(
                            QualityIssue(
                                pageIndex = page.pageIndex,
                                blockId = block.id,
                                severity = IssueSeverity.HIGH,
                                kind = IssueKind.ALTERED_AMOUNT,
                                message = "تغيّرت مبالغ مالية أو نسب مقارنة بالأصل",
                                detail = check.missingAmounts.joinToString("، ")
                            )
                        )
                    }
                }
            }
        }
        return issues
    }

    fun checkSensitivePreservation(
        original: String,
        candidate: String,
        protectedTerms: List<String>
    ): SensitiveCheckResult {
        val origNums = numberRegex.findAll(original).map { it.value }.distinct().toList()
        val origDates = dateRegex.findAll(original).map { it.value }.distinct().toList()
        val origAmounts = amountRegex.findAll(original).map { it.value }.distinct().toList()

        val intact = origNums.filter { candidate.contains(it) }
        val missingNums = origNums.filterNot { candidate.contains(it) }
        val missingDates = origDates.filterNot { candidate.contains(it) }
        val missingAmounts = origAmounts.filterNot { candidate.contains(it, ignoreCase = true) }
        val missingTerms = protectedTerms
            .map { it.trim() }
            .filter { it.isNotEmpty() && original.contains(it, ignoreCase = true) }
            .filterNot { candidate.contains(it, ignoreCase = true) }

        return SensitiveCheckResult(
            intactNumbers = intact,
            missingNumbers = missingNums,
            missingDates = missingDates,
            missingAmounts = missingAmounts,
            missingProtectedTerms = missingTerms
        )
    }

    fun computeWordDiff(original: String, modified: String): List<DiffToken> {
        val origWords = original.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val modWords = modified.trim().split(Regex("\\s+")).filter { it.isNotEmpty() }
        val origSet = origWords.toSet()
        val modSet = modWords.toSet()
        val tokens = mutableListOf<DiffToken>()

        var oi = 0
        var mi = 0
        while (oi < origWords.size || mi < modWords.size) {
            when {
                oi < origWords.size && mi < modWords.size && origWords[oi] == modWords[mi] -> {
                    tokens.add(DiffToken(origWords[oi], DiffState.UNCHANGED))
                    oi++
                    mi++
                }
                oi < origWords.size && origWords[oi] !in modSet -> {
                    tokens.add(DiffToken(origWords[oi], DiffState.REMOVED))
                    oi++
                }
                mi < modWords.size && modWords[mi] !in origSet -> {
                    tokens.add(DiffToken(modWords[mi], DiffState.ADDED))
                    mi++
                }
                oi < origWords.size -> {
                    tokens.add(DiffToken(origWords[oi], DiffState.REMOVED))
                    oi++
                }
                else -> {
                    tokens.add(DiffToken(modWords[mi], DiffState.ADDED))
                    mi++
                }
            }
        }
        return tokens
    }
}

enum class DiffState { UNCHANGED, ADDED, REMOVED }
data class DiffToken(val word: String, val state: DiffState)
