package com.example.domain.model

import com.squareup.moshi.JsonClass
import java.util.UUID

enum class AppLanguage(val code: String, val label: String, val isRtl: Boolean) {
    AR("ar", "العربية", true),
    FR("fr", "Français", false),
    EN("en", "English", false)
}

enum class ThemePreference { SYSTEM, LIGHT, DARK }

enum class TextDirection { AUTO, RTL, LTR }

enum class BlockAlignment { START, CENTER, END, JUSTIFY }

enum class BlockType {
    HEADING_1,
    HEADING_2,
    HEADING_3,
    PARAGRAPH,
    BULLET_LIST,
    NUMBERED_LIST,
    TABLE,
    IMAGE,
    QUOTE,
    FOOTNOTE,
    HEADER,
    FOOTER
}

enum class PageType {
    DIGITAL_TEXT,
    SCANNED_IMAGE,
    MIXED,
    TABLE_HEAVY,
    DIAGRAM_CHART,
    MULTI_COLUMN
}

enum class ExtractionMode {
    AUTO_SMART,
    DIGITAL_ONLY,
    OCR_SCANNED,
    HYBRID,
    FULL_PAGE_OCR
}

enum class ReconstructionMode {
    FULL_TEXT_REFLOW,
    FULL_REDESIGN,
    PRESERVE_ORIGINAL,
    HYBRID_MODERN
}

enum class ExtractionSource {
    UNKNOWN,
    DIGITAL_NATIVE,
    OCR_LOCAL,
    HYBRID_MERGED,
    BLANK_CONFIRMED,
    FAILED_NO_TEXT
}

enum class TemplateId {
    MODERN_PRO,
    ACADEMIC,
    OFFICIAL,
    BOOKS,
    REPORTS,
    INVOICES,
    EDITORIAL,
    MINIMAL
}

enum class StageId {
    INGEST,
    ANALYZE_PAGES,
    ENHANCE_IMAGES,
    OCR_LAYOUT,
    RECONSTRUCT,
    QUALITY_CHECK,
    PREPARE_EDITOR
}

enum class StageStatus {
    PENDING,
    RUNNING,
    COMPLETED,
    FAILED,
    SKIPPED
}

enum class RewriteMode {
    SPELL_CHECK,
    GRAMMAR,
    STYLE_POLISH,
    CLARITY,
    PROFESSIONAL,
    ACADEMIC,
    OFFICIAL_ADMIN,
    SIMPLIFY,
    SHORTEN,
    EXPAND,
    REMOVE_REPETITION,
    COHERENCE,
    TONE_SHIFT
}

enum class ExportFormat(val extension: String, val mimeType: String) {
    PDF("pdf", "application/pdf"),
    DOCX("docx", "application/vnd.openxmlformats-officedocument.wordprocessingml.document"),
    HTML("html", "text/html"),
    MARKDOWN("md", "text/markdown"),
    JSON("json", "application/json")
}

enum class ExportPageSize(val widthPt: Int, val heightPt: Int, val label: String) {
    A4(595, 842, "A4"),
    LETTER(612, 792, "Letter")
}

enum class ExportQuality { STANDARD, PRINT_HIGH, COMPACT }

@JsonClass(generateAdapter = true)
data class BoundingBox(
    val left: Float = 0f,
    val top: Float = 0f,
    val right: Float = 1f,
    val bottom: Float = 0.2f
)

@JsonClass(generateAdapter = true)
data class BlockStyle(
    val fontSizeSp: Float = 14f,
    val isBold: Boolean = false,
    val isItalic: Boolean = false,
    val textColorHex: String? = null,
    val backgroundHex: String? = null,
    val alignment: BlockAlignment = BlockAlignment.START,
    val direction: TextDirection = TextDirection.AUTO,
    val spacingAfterDp: Float = 10f
)

@JsonClass(generateAdapter = true)
data class TableData(
    val rows: List<List<String>> = emptyList(),
    val hasHeaderRow: Boolean = true,
    val isRtl: Boolean = true
)

enum class VerificationStatus {
    UNVERIFIED,
    VERIFIED_DIGITAL,
    HIGH_CONFIDENCE,
    NEEDS_REVIEW,
    UNREADABLE
}

@JsonClass(generateAdapter = true)
data class DocumentBlock(
    val id: String = UUID.randomUUID().toString(),
    val type: BlockType = BlockType.PARAGRAPH,
    val text: String = "",
    val originalText: String = "",
    val language: String = "ar",
    val confidence: Float = 0f,
    val readingOrder: Int = 0,
    val boundingBox: BoundingBox = BoundingBox(),
    val style: BlockStyle = BlockStyle(),
    val tableData: TableData? = null,
    val imagePath: String? = null,
    val caption: String? = null,
    val sourceNote: String = "local_engine",
    val isVerified: Boolean = false,
    val rawOcrText: String = "",
    val verificationStatus: VerificationStatus = VerificationStatus.UNVERIFIED,
    val engineSource: String = "",
    val uncertaintyReasons: List<String> = emptyList(),
    val alternativeText: String? = null,
    val suggestedCorrection: String? = null,
    val imageQualityScore: Float = 1f,
    val isCroppedFigure: Boolean = false,
    val isFullPageFallback: Boolean = false,
    val sourcePageIndex: Int = -1,
    val userEdited: Boolean = false,
    val tableEvidence: String? = null
)

@JsonClass(generateAdapter = true)
data class DocumentPage(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int = 0,
    val widthPx: Int = 595,
    val heightPx: Int = 842,
    val pageType: PageType = PageType.MIXED,
    val detectedLanguages: List<String> = listOf("ar"),
    val originalImagePath: String? = null,
    val enhancedImagePath: String? = null,
    val rotationAppliedDeg: Int = 0,
    val skewAngleDeg: Float = 0f,
    val averageConfidence: Float = 0f,
    val blocks: List<DocumentBlock> = emptyList(),
    /** True after a local text layer or self-hosted backend OCR has completely handled this page, including blank pages. */
    val ocrCompleted: Boolean = false,
    /** Classified error message when the latest OCR attempt for this page failed; cleared on success. */
    val ocrError: String? = null,
    val extractionSource: ExtractionSource = ExtractionSource.UNKNOWN,
    val isFullPageImageOnly: Boolean = false,
    val hasUnresolvedHybridOverlap: Boolean = false
)

@JsonClass(generateAdapter = true)
data class EnhancementOptions(
    val autoContrast: Boolean = true,
    val removeShadows: Boolean = true,
    val sharpenText: Boolean = true,
    val grayscaleMode: Boolean = false,
    val rotationDeg: Int = 0,
    val deskewDeg: Float = 0f,
    val preserveDiacritics: Boolean = true
)

@JsonClass(generateAdapter = true)
data class ProcessingStageState(
    val id: StageId,
    val status: StageStatus = StageStatus.PENDING,
    val progress: Float = 0f,
    val message: String = "",
    val errorDetail: String? = null,
    val durationMs: Long = 0L
)

@JsonClass(generateAdapter = true)
data class DocumentMetadata(
    val title: String = "",
    val sourceFileName: String = "",
    val fileSizeBytes: Long = 0L,
    val pageCount: Int = 0,
    val isEncrypted: Boolean = false,
    val isCorrupted: Boolean = false,
    val detectedLanguages: List<String> = listOf("ar"),
    val author: String = "",
    val createdAt: Long = System.currentTimeMillis(),
    val updatedAt: Long = System.currentTimeMillis()
)

@JsonClass(generateAdapter = true)
data class PipelineMetrics(
    val totalDurationMs: Long = 0L,
    val imageRenderMs: Long = 0L,
    val imageEnhanceMs: Long = 0L,
    val imageEncodeMs: Long = 0L,
    val backendWaitMs: Long = 0L,
    val pacingWaitMs: Long = 0L,
    val apiRequestsUsed: Int = 0,
    val retryCount: Int = 0,
    val rateLimit429Count: Int = 0,
    val fallbackSplitCount: Int = 0,
    val localPagesCount: Int = 0,
    val backendOcrPagesCount: Int = 0,
    val activeBatchSize: Int = 0,
    val modelId: String = "",
    val engineName: String = ""
)

@JsonClass(generateAdapter = true)
data class ProjectDocument(
    val id: String = UUID.randomUUID().toString(),
    val metadata: DocumentMetadata = DocumentMetadata(),
    val originalFilePath: String = "",
    val workingFilePath: String = "",
    val reconstructionMode: ReconstructionMode = ReconstructionMode.HYBRID_MODERN,
    val extractionMode: ExtractionMode = ExtractionMode.AUTO_SMART,
    val templateId: TemplateId = TemplateId.MODERN_PRO,
    val enhancementOptions: EnhancementOptions = EnhancementOptions(),
    val showHeadersFooters: Boolean = true,
    val showPageNumbers: Boolean = true,
    val pages: List<DocumentPage> = emptyList(),
    val stages: List<ProcessingStageState> = defaultStages(),
    val isPlaceholderAiUsed: Boolean = false,
    val metrics: PipelineMetrics? = null,
    val backendDocumentId: String? = null,
    val backendJobId: String? = null
)

fun defaultStages(): List<ProcessingStageState> = StageId.entries.map {
    ProcessingStageState(id = it, status = StageStatus.PENDING, progress = 0f)
}

@JsonClass(generateAdapter = true)
data class QualityIssue(
    val id: String = UUID.randomUUID().toString(),
    val pageIndex: Int,
    val blockId: String,
    val severity: IssueSeverity,
    val kind: IssueKind,
    val message: String,
    val detail: String = ""
)

enum class IssueSeverity { HIGH, MEDIUM, INFO }

enum class IssueKind {
    LOW_CONFIDENCE,
    MISSING_NUMBER,
    ALTERED_DATE,
    ALTERED_AMOUNT,
    EMPTY_BLOCK,
    DUPLICATE_PARAGRAPH,
    PROTECTED_TERM_CHANGED,
    ENGINE_DISAGREEMENT,
    NUMERIC_MISMATCH,
    POOR_IMAGE_QUALITY,
    UNREADABLE_REGION
}

data class SensitiveCheckResult(
    val intactNumbers: List<String>,
    val missingNumbers: List<String>,
    val missingDates: List<String>,
    val missingAmounts: List<String>,
    val missingProtectedTerms: List<String>
) {
    val isSafe: Boolean
        get() = missingNumbers.isEmpty() &&
            missingDates.isEmpty() &&
            missingAmounts.isEmpty() &&
            missingProtectedTerms.isEmpty()
}

data class RewriteRequest(
    val originalText: String,
    val mode: RewriteMode,
    val sourceLanguage: String,
    val targetLanguage: String,
    val audience: String,
    val formalityLevel: Float,
    val lengthPreference: String,
    val protectedTerms: List<String>
)

data class RewriteResult(
    val originalText: String,
    val suggestedText: String,
    val mode: RewriteMode,
    val isPlaceholder: Boolean,
    val notice: String,
    val safetyCheck: SensitiveCheckResult
)

data class ExportSettings(
    val format: ExportFormat = ExportFormat.PDF,
    val pageSize: ExportPageSize = ExportPageSize.A4,
    val quality: ExportQuality = ExportQuality.STANDARD,
    val templateId: TemplateId = TemplateId.MODERN_PRO,
    val includeHeadersFooters: Boolean = true,
    val includePageNumbers: Boolean = true,
    val includeImages: Boolean = true,
    val exportModeOverride: ReconstructionMode? = null
)

data class ExtractionCompletenessReport(
    val totalSourcePages: Int,
    val digitalPages: Int,
    val ocrPages: Int,
    val hybridPages: Int,
    val confirmedBlankPages: Int,
    val missingTextPages: List<Int>,
    val fullPageFallbackPages: List<Int>,
    val unresolvedOverlapPages: List<Int>,
    val totalCharacters: Int,
    val totalWords: Int,
    val reviewNeededBlocks: Int,
    val unreadableBlocks: Int,
    val tableCount: Int,
    val tableCellCount: Int,
    val croppedFigureCount: Int,
    val isReadyForFullReflow: Boolean,
    val blockingReasons: List<String>
)

data class ExportVerificationResult(
    val passed: Boolean,
    val outputPageCount: Int,
    val extractedCharCount: Int,
    val expectedCharCount: Int,
    val coverageRatio: Float,
    val missingNumbers: List<String>,
    val warnings: List<String>,
    val arabicCharCount: Int = 0,
    val expectedArabicCharCount: Int = 0,
    val hasValidArabicText: Boolean = true,
    val engineUsed: String = ""
)

data class ExportResult(
    val filePath: String,
    val fileName: String,
    val format: ExportFormat,
    val sizeBytes: Long,
    val pageCount: Int,
    val verification: ExportVerificationResult? = null
)

data class DocumentVersion(
    val id: String,
    val projectId: String,
    val label: String,
    val createdAt: Long,
    val snapshotJson: String
)

data class ProjectSummary(
    val id: String,
    val title: String,
    val sourceFileName: String,
    val pageCount: Int,
    val blockCount: Int,
    val fileSizeBytes: Long,
    val languages: List<String>,
    val reconstructionMode: ReconstructionMode,
    val templateId: TemplateId,
    val status: String,
    val averageConfidence: Float,
    val thumbnailPath: String?,
    val updatedAt: Long,
    val hasIssues: Boolean
)
