package com.example.data.ocr

import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.VerificationStatus
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Pure-Kotlin spatial deduplication and reading-order merger for combining native PDF text blocks
 * with on-device OCR blocks.
 *
 * Design guarantees:
 * - Never blindly deletes text based on string equality alone when bounding boxes do not overlap.
 * - Never mutates original/raw extracted text.
 * - When digital and OCR blocks overlap spatially with conflicting text, keeps the digital text,
 *   attaches the OCR text as [DocumentBlock.alternativeText], flags [VerificationStatus.NEEDS_REVIEW],
 *   and sets [MergeResult.hasUnresolvedOverlap] so the user can verify rather than losing content.
 */
object HybridContentMerger {

    private const val OVERLAP_CONTAINMENT_THRESHOLD = 0.45f
    private const val OVERLAP_IOU_THRESHOLD = 0.30f
    private const val DUPLICATE_TEXT_SIMILARITY_THRESHOLD = 0.72f
    private const val ROW_BAND_TOLERANCE = 0.025f

    data class MergeResult(
        val blocks: List<DocumentBlock>,
        val hasUnresolvedOverlap: Boolean,
        val dedupedOcrCount: Int,
        val preservedDigitalCount: Int,
        val addedOcrCount: Int
    )

    fun merge(
        digitalBlocks: List<DocumentBlock>,
        ocrBlocks: List<DocumentBlock>,
        pageIndex: Int,
        isRtlPrimary: Boolean = true
    ): MergeResult {
        val taggedDigital = digitalBlocks
            .filter { hasRealContent(it) }
            .map { it.copy(sourcePageIndex = pageIndex) }
            .toMutableList()
        val candidateOcr = ocrBlocks
            .filter { hasRealContent(it) && !it.isFullPageFallback }
            .map { it.copy(sourcePageIndex = pageIndex) }

        if (taggedDigital.isEmpty()) {
            val ordered = sortReadingOrder(candidateOcr, isRtlPrimary)
            return MergeResult(
                blocks = ordered,
                hasUnresolvedOverlap = false,
                dedupedOcrCount = 0,
                preservedDigitalCount = 0,
                addedOcrCount = ordered.size
            )
        }

        val additions = mutableListOf<DocumentBlock>()
        var deduped = 0
        var unresolved = false

        for (ocr in candidateOcr) {
            // Cropped figures from visual layout are kept unless they overlap an identical figure box.
            if (ocr.type == BlockType.IMAGE && ocr.isCroppedFigure) {
                additions += ocr
                continue
            }

            val bestIdx = findBestOverlappingDigitalIndex(ocr.boundingBox, taggedDigital)
            if (bestIdx < 0) {
                // Non-overlapping region (e.g., text embedded in an image, stamp, caption, scan strip).
                additions += ocr
                continue
            }

            val digital = taggedDigital[bestIdx]
            if (ocr.type == BlockType.TABLE && digital.type != BlockType.TABLE) {
                // Only add a conflicting OCR table when backed by real ruled-grid evidence.
                if (!ocr.tableEvidence.isNullOrBlank()) {
                    additions += ocr.copy(
                        verificationStatus = VerificationStatus.NEEDS_REVIEW,
                        uncertaintyReasons = (ocr.uncertaintyReasons + "تداخل محتمل مع نص رقمي في نفس المنطقة").distinct()
                    )
                    unresolved = true
                }
                continue
            }

            val sim = textSimilarity(digital.text, ocr.text)
            if (sim >= DUPLICATE_TEXT_SIMILARITY_THRESHOLD) {
                deduped++
            } else {
                // Ambiguous overlap: preserve digital verbatim, attach OCR as alternative for review.
                unresolved = true
                val existingAlt = digital.alternativeText
                val mergedAlt = when {
                    existingAlt.isNullOrBlank() -> ocr.text
                    existingAlt.contains(ocr.text) -> existingAlt
                    else -> "$existingAlt\n---\n${ocr.text}"
                }
                taggedDigital[bestIdx] = digital.copy(
                    alternativeText = mergedAlt,
                    verificationStatus = VerificationStatus.NEEDS_REVIEW,
                    uncertaintyReasons = (digital.uncertaintyReasons + "اختلاف بين النص الرقمي ونتيجة OCR في نفس الموضع").distinct()
                )
            }
        }

        val combined = sortReadingOrder(taggedDigital + additions, isRtlPrimary)
        return MergeResult(
            blocks = combined,
            hasUnresolvedOverlap = unresolved,
            dedupedOcrCount = deduped,
            preservedDigitalCount = taggedDigital.size,
            addedOcrCount = additions.size
        )
    }

    /**
     * Mode [com.example.domain.model.ExtractionMode.FULL_PAGE_OCR]:
     * Visually reads the whole page and compares against the native digital layer.
     * Never silently replaces native digital text when they disagree.
     */
    fun compareFullPage(
        digitalBlocks: List<DocumentBlock>,
        ocrBlocks: List<DocumentBlock>,
        pageIndex: Int,
        isRtlPrimary: Boolean = true
    ): MergeResult = merge(digitalBlocks, ocrBlocks, pageIndex, isRtlPrimary)

    internal fun iou(a: BoundingBox, b: BoundingBox): Float {
        val inter = intersectionArea(a, b)
        if (inter <= 0f) return 0f
        val union = area(a) + area(b) - inter
        return if (union <= 0f) 0f else inter / union
    }

    internal fun containment(a: BoundingBox, b: BoundingBox): Float {
        val inter = intersectionArea(a, b)
        if (inter <= 0f) return 0f
        val minArea = min(area(a), area(b))
        return if (minArea <= 0f) 0f else inter / minArea
    }

    internal fun sortReadingOrder(blocks: List<DocumentBlock>, isRtlPrimary: Boolean): List<DocumentBlock> {
        if (blocks.size <= 1) {
            return blocks.mapIndexed { idx, block -> block.copy(readingOrder = idx) }
        }
        val sorted = blocks.sortedWith { a, b ->
            val ay = a.boundingBox.top
            val by = b.boundingBox.top
            if (abs(ay - by) > ROW_BAND_TOLERANCE) {
                ay.compareTo(by)
            } else {
                if (isRtlPrimary) {
                    b.boundingBox.right.compareTo(a.boundingBox.right)
                } else {
                    a.boundingBox.left.compareTo(b.boundingBox.left)
                }
            }
        }
        return sorted.mapIndexed { idx, block -> block.copy(readingOrder = idx) }
    }

    internal fun textSimilarity(a: String, b: String): Float {
        val na = normalizeForComparison(a)
        val nb = normalizeForComparison(b)
        if (na.isEmpty() && nb.isEmpty()) return 1f
        if (na.isEmpty() || nb.isEmpty()) return 0f
        if (na == nb) return 1f
        if (na.contains(nb) || nb.contains(na)) {
            return min(na.length, nb.length).toFloat() / max(na.length, nb.length).toFloat()
        }
        val tokensA = na.split(' ').filter { it.isNotEmpty() }.toSet()
        val tokensB = nb.split(' ').filter { it.isNotEmpty() }.toSet()
        if (tokensA.isEmpty() && tokensB.isEmpty()) return 1f
        val inter = tokensA.intersect(tokensB).size.toFloat()
        val union = tokensA.union(tokensB).size.toFloat()
        val jaccard = if (union == 0f) 0f else inter / union

        val charSim = 1f - (levenshtein(na.take(120), nb.take(120)).toFloat() / max(na.take(120).length, nb.take(120).length).coerceAtLeast(1))
        return max(jaccard, charSim).coerceIn(0f, 1f)
    }

    private fun findBestOverlappingDigitalIndex(
        ocrBox: BoundingBox,
        digitalBlocks: List<DocumentBlock>
    ): Int {
        var bestIdx = -1
        var bestScore = 0f
        digitalBlocks.forEachIndexed { idx, digital ->
            if (digital.type == BlockType.IMAGE) return@forEachIndexed
            val ovIou = iou(ocrBox, digital.boundingBox)
            val ovCont = containment(ocrBox, digital.boundingBox)
            if (ovIou >= OVERLAP_IOU_THRESHOLD || ovCont >= OVERLAP_CONTAINMENT_THRESHOLD) {
                val score = max(ovIou, ovCont)
                if (score > bestScore) {
                    bestScore = score
                    bestIdx = idx
                }
            }
        }
        return bestIdx
    }

    private fun hasRealContent(block: DocumentBlock): Boolean {
        if (block.type == BlockType.IMAGE) return !block.imagePath.isNullOrBlank()
        if (block.type == BlockType.TABLE) {
            return block.tableData?.rows?.any { row -> row.any { it.isNotBlank() } } == true ||
                block.text.isNotBlank()
        }
        return block.text.isNotBlank()
    }

    private fun area(box: BoundingBox): Float =
        max(0f, box.right - box.left) * max(0f, box.bottom - box.top)

    private fun intersectionArea(a: BoundingBox, b: BoundingBox): Float {
        val x0 = max(a.left, b.left)
        val y0 = max(a.top, b.top)
        val x1 = min(a.right, b.right)
        val y1 = min(a.bottom, b.bottom)
        if (x1 <= x0 || y1 <= y0) return 0f
        return (x1 - x0) * (y1 - y0)
    }

    private fun normalizeForComparison(input: String): String {
        val stripped = buildString(input.length) {
            for (ch in input.lowercase()) {
                val code = ch.code
                // Skip Arabic diacritics and tatweel strictly for similarity scoring.
                if (code in 0x064B..0x065F || code == 0x0640 || code == 0x0670) continue
                when (ch) {
                    'أ', 'إ', 'آ' -> append('ا')
                    'ة' -> append('ه')
                    'ى' -> append('ي')
                    '٠' -> append('0')
                    '١' -> append('1')
                    '٢' -> append('2')
                    '٣' -> append('3')
                    '٤' -> append('4')
                    '٥' -> append('5')
                    '٦' -> append('6')
                    '٧' -> append('7')
                    '٨' -> append('8')
                    '٩' -> append('9')
                    else -> if (ch.isLetterOrDigit()) append(ch) else append(' ')
                }
            }
        }
        return stripped.replace(Regex("\\s+"), " ").trim()
    }

    private fun levenshtein(a: String, b: String): Int {
        if (a == b) return 0
        if (a.isEmpty()) return b.length
        if (b.isEmpty()) return a.length
        var prev = IntArray(b.length + 1) { it }
        var curr = IntArray(b.length + 1)
        for (i in 1..a.length) {
            curr[0] = i
            for (j in 1..b.length) {
                val cost = if (a[i - 1] == b[j - 1]) 0 else 1
                curr[j] = min(min(curr[j - 1] + 1, prev[j] + 1), prev[j - 1] + cost)
            }
            val tmp = prev
            prev = curr
            curr = tmp
        }
        return prev[b.length]
    }
}
