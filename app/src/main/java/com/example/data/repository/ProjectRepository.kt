package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.data.ai.DocumentAiRepository
import com.example.data.ai.BackendDocumentAiRepository
import com.example.data.ai.BackendOcrProgress
import com.example.data.remote.BackendApiException
import com.example.data.export.DocumentExporter
import com.example.data.local.ProjectDao
import com.example.data.local.ProjectEntity
import com.example.data.local.VersionEntity
import com.example.data.pdf.ImageEnhancer
import com.example.data.pdf.PdfInspectionResult
import com.example.data.pdf.PdfProcessor
import com.example.data.pdf.SamplePdfGenerator
import com.example.data.quality.QualityEngine
import com.example.domain.model.DocumentPage
import com.example.domain.model.DocumentVersion
import com.example.domain.model.EnhancementOptions
import com.example.domain.model.ExportResult
import com.example.domain.model.ExportSettings
import com.example.domain.model.ProcessingStageState
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ProjectSummary
import com.example.domain.model.PageType
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult
import com.example.domain.model.StageId
import com.example.domain.model.StageStatus
import com.example.domain.model.TemplateId
import com.example.domain.model.defaultStages
import com.squareup.moshi.Moshi
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class ProjectRepository(
    private val context: Context,
    private val dao: ProjectDao,
    val aiRepository: DocumentAiRepository
) {
    private val moshi: Moshi = Moshi.Builder()
        .addLast(KotlinJsonAdapterFactory())
        .build()
    private val docAdapter = moshi.adapter(ProjectDocument::class.java)

    val projectSummaries: Flow<List<ProjectSummary>> = dao.observeAllProjects().map { list ->
        list.map { e ->
            ProjectSummary(
                id = e.id,
                title = e.title,
                sourceFileName = e.sourceFileName,
                pageCount = e.pageCount,
                blockCount = e.blockCount,
                fileSizeBytes = e.fileSizeBytes,
                languages = e.languagesCsv.split(",").filter { it.isNotBlank() },
                reconstructionMode = runCatching { ReconstructionMode.valueOf(e.reconstructionMode) }
                    .getOrDefault(ReconstructionMode.HYBRID_MODERN),
                templateId = runCatching { TemplateId.valueOf(e.templateId) }
                    .getOrDefault(TemplateId.MODERN_PRO),
                status = e.status,
                averageConfidence = e.averageConfidence,
                thumbnailPath = e.thumbnailPath,
                updatedAt = e.updatedAt,
                hasIssues = e.hasIssues
            )
        }
    }

    fun observeVersions(projectId: String): Flow<List<DocumentVersion>> =
        dao.observeVersions(projectId).map { rows ->
            rows.map { DocumentVersion(it.id, it.projectId, it.label, it.createdAt, it.snapshotJson) }
        }

    suspend fun inspectPdfUri(uri: Uri, projectId: String): PdfInspectionResult =
        withContext(Dispatchers.IO) { PdfProcessor.copyAndInspectPdf(context, uri, projectId) }

    suspend fun inspectImagesUris(uris: List<Uri>, projectId: String): PdfInspectionResult =
        withContext(Dispatchers.IO) { PdfProcessor.importImagesAsPdf(context, uris, projectId) }

    suspend fun createSampleArabicPdf(projectId: String): PdfInspectionResult =
        withContext(Dispatchers.IO) { SamplePdfGenerator.generateArabicSamplePdf(context, projectId) }

    suspend fun loadDocument(projectId: String): ProjectDocument? = withContext(Dispatchers.IO) {
        dao.getProjectById(projectId)?.let { entity ->
            runCatching { docAdapter.fromJson(entity.documentJson) }.getOrNull()
        }
    }

    fun toJson(document: ProjectDocument): String = docAdapter.toJson(document)

    fun fromJson(json: String): ProjectDocument? = runCatching { docAdapter.fromJson(json) }.getOrNull()

    suspend fun saveDocument(document: ProjectDocument, status: String = "READY") =
        withContext(Dispatchers.IO) {
            val updatedDoc = document.copy(
                metadata = document.metadata.copy(updatedAt = System.currentTimeMillis())
            )
            val blocks = updatedDoc.pages.flatMap { it.blocks }
            val avgConf = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat()
            val issues = QualityEngine.analyzeDocument(updatedDoc)
            val entity = ProjectEntity(
                id = updatedDoc.id,
                title = updatedDoc.metadata.title.ifBlank { updatedDoc.metadata.sourceFileName },
                sourceFileName = updatedDoc.metadata.sourceFileName,
                pageCount = updatedDoc.pages.size.coerceAtLeast(updatedDoc.metadata.pageCount),
                blockCount = blocks.size,
                fileSizeBytes = updatedDoc.metadata.fileSizeBytes,
                languagesCsv = updatedDoc.metadata.detectedLanguages.joinToString(","),
                reconstructionMode = updatedDoc.reconstructionMode.name,
                templateId = updatedDoc.templateId.name,
                status = status,
                averageConfidence = avgConf,
                thumbnailPath = updatedDoc.pages.firstOrNull()?.enhancedImagePath
                    ?: updatedDoc.pages.firstOrNull()?.originalImagePath,
                hasIssues = issues.isNotEmpty(),
                updatedAt = updatedDoc.metadata.updatedAt,
                documentJson = docAdapter.toJson(updatedDoc)
            )
            dao.upsertProject(entity)
        }

    suspend fun saveVersionSnapshot(document: ProjectDocument, label: String) =
        withContext(Dispatchers.IO) {
            dao.insertVersion(
                VersionEntity(
                    id = UUID.randomUUID().toString(),
                    projectId = document.id,
                    label = label,
                    createdAt = System.currentTimeMillis(),
                    snapshotJson = docAdapter.toJson(document)
                )
            )
        }

    suspend fun renameProject(projectId: String, newTitle: String) = withContext(Dispatchers.IO) {
        val doc = loadDocument(projectId) ?: return@withContext
        saveDocument(doc.copy(metadata = doc.metadata.copy(title = newTitle.trim())))
    }

    suspend fun duplicateProject(projectId: String): String? = withContext(Dispatchers.IO) {
        val doc = loadDocument(projectId) ?: return@withContext null
        val newId = UUID.randomUUID().toString()
        val copyDoc = doc.copy(
            id = newId,
            metadata = doc.metadata.copy(
                title = "${doc.metadata.title} (نسخة)",
                createdAt = System.currentTimeMillis(),
                updatedAt = System.currentTimeMillis()
            )
        )
        saveDocument(copyDoc)
        saveVersionSnapshot(copyDoc, "نسخة منسوخة")
        newId
    }

    suspend fun deleteProject(projectId: String) = withContext(Dispatchers.IO) {
        dao.deleteVersionsForProject(projectId)
        dao.deleteProjectById(projectId)
        val dir = File(context.filesDir, "projects/$projectId")
        if (dir.exists()) dir.deleteRecursively()
    }

    /**
     * Runs the real 7-stage ingestion -> classification -> image enhancement -> OCR/layout ->
     * reconstruction -> quality check -> Room persistence pipeline with live progress updates.
     */
    suspend fun runPipeline(
        initialDoc: ProjectDocument,
        isBuiltInSample: Boolean,
        startFromStage: StageId = StageId.INGEST,
        onProgress: (ProjectDocument) -> Unit
    ): ProjectDocument = withContext(Dispatchers.IO) {
        var doc = initialDoc
        val dir = PdfProcessor.projectDir(context, doc.id)
        val startIndex = StageId.entries.indexOf(startFromStage).coerceAtLeast(0)

        val stages = doc.stages.ifEmpty { defaultStages() }.toMutableList()
        fun updateStage(id: StageId, status: StageStatus, progress: Float, msg: String, durationMs: Long = 0L, err: String? = null) {
            val idx = stages.indexOfFirst { it.id == id }
            if (idx >= 0) {
                stages[idx] = ProcessingStageState(id, status, progress, msg, err, durationMs)
                doc = doc.copy(stages = stages.toList())
                onProgress(doc)
            }
        }

        // Stage 1: Ingest & Validate
        if (startIndex <= 0) {
            val t0 = System.currentTimeMillis()
            updateStage(StageId.INGEST, StageStatus.RUNNING, 0.3f, "فحص سلامة ملف PDF والأبعاد...")
            val check = PdfProcessor.inspectLocalPdf(File(doc.originalFilePath), doc.metadata.sourceFileName)
            if (check.isEncrypted || check.isCorrupted) {
                updateStage(StageId.INGEST, StageStatus.FAILED, 0f, "تعذّرت قراءة الملف", System.currentTimeMillis() - t0, check.errorMessage)
                saveDocument(doc, status = "ERROR")
                return@withContext doc
            }
            if (
                check.pageCount > PdfProcessor.MAX_SUPPORTED_PAGE_COUNT ||
                check.fileSizeBytes > PdfProcessor.MAX_SOURCE_FILE_BYTES
            ) {
                val reason = when {
                    check.pageCount > PdfProcessor.MAX_SUPPORTED_PAGE_COUNT ->
                        "الحد المدعوم هو ${PdfProcessor.MAX_SUPPORTED_PAGE_COUNT} صفحة لكل مستند."
                    else -> "حجم الملف يتجاوز الحد المدعوم وهو 250 MiB."
                }
                updateStage(
                    StageId.INGEST,
                    StageStatus.FAILED,
                    0f,
                    "الملف أكبر من حدود المعالجة",
                    System.currentTimeMillis() - t0,
                    reason
                )
                saveDocument(doc, status = "ERROR")
                return@withContext doc
            }
            doc = doc.copy(
                metadata = doc.metadata.copy(
                    pageCount = check.pageCount,
                    fileSizeBytes = check.fileSizeBytes
                )
            )
            delay(180)
            updateStage(StageId.INGEST, StageStatus.COMPLETED, 1f, "تم فحص ${check.pageCount} صفحات بأمان", System.currentTimeMillis() - t0)
        }

        // Stage 2: Render & Classify Pages
        if (startIndex <= 1) {
            val t0 = System.currentTimeMillis()
            updateStage(StageId.ANALYZE_PAGES, StageStatus.RUNNING, 0.1f, "تصيير وتحليل نوع كل صفحة...")
            val pages = mutableListOf<DocumentPage>()
            val total = doc.metadata.pageCount.coerceAtLeast(1)
            PdfProcessor.renderPages(
                pdfPath = doc.originalFilePath,
                outputDir = dir,
                pageCount = total
            ) { rendered ->
                pages.add(
                    DocumentPage(
                        pageIndex = rendered.pageIndex,
                        widthPx = rendered.widthPx,
                        heightPx = rendered.heightPx,
                        pageType = rendered.classifiedType,
                        detectedLanguages = doc.metadata.detectedLanguages,
                        originalImagePath = rendered.bitmapPath,
                        enhancedImagePath = rendered.bitmapPath
                    )
                )
                val current = pages.size
                updateStage(
                    StageId.ANALYZE_PAGES,
                    StageStatus.RUNNING,
                    current.toFloat() / total,
                    "تحليل الصفحة $current من $total (${rendered.classifiedType.name})"
                )
            }
            doc = doc.copy(pages = pages)
            updateStage(StageId.ANALYZE_PAGES, StageStatus.COMPLETED, 1f, "اكتمل تصنيف ${pages.size} صفحات", System.currentTimeMillis() - t0)
        }

        // Stage 3: Real Pixel-Level Image Enhancement
        if (startIndex <= 2) {
            val t0 = System.currentTimeMillis()
            updateStage(StageId.ENHANCE_IMAGES, StageStatus.RUNNING, 0.1f, "تحسين التباين وإزالة الظلال وتوضيح الحروف...")
            val enhancedPages = doc.pages.mapIndexed { idx, page ->
                val srcPath = page.originalImagePath
                // Digital-text pages already have searchable PDF text. Avoid
                // decoding/enhancing 200 unnecessary page bitmaps on long PDFs.
                if (page.pageType != PageType.DIGITAL_TEXT &&
                    !srcPath.isNullOrBlank() &&
                    File(srcPath).exists()
                ) {
                    val bmp = BitmapFactory.decodeFile(srcPath)
                    if (bmp != null) {
                        val enhanced = ImageEnhancer.enhance(bmp, doc.enhancementOptions)
                        val outFile = File(dir, "enhanced_page_${page.pageIndex}.png")
                        FileOutputStream(outFile).use { stream ->
                            enhanced.compress(Bitmap.CompressFormat.PNG, 92, stream)
                        }
                        enhanced.recycle()
                        bmp.recycle()
                        updateStage(
                            StageId.ENHANCE_IMAGES,
                            StageStatus.RUNNING,
                            (idx + 1f) / doc.pages.size.coerceAtLeast(1),
                            "تم تحسين الصفحة ${idx + 1}"
                        )
                        page.copy(
                            enhancedImagePath = outFile.absolutePath,
                            rotationAppliedDeg = doc.enhancementOptions.rotationDeg,
                            skewAngleDeg = doc.enhancementOptions.deskewDeg
                        )
                    } else page
                } else page
            }
            doc = doc.copy(pages = enhancedPages)
            updateStage(StageId.ENHANCE_IMAGES, StageStatus.COMPLETED, 1f, "تم حفظ النسخ المحسّنة مع الإبقاء على الأصل", System.currentTimeMillis() - t0)
        }

        // Stage 4: OCR & Layout Extraction (via DocumentAiRepository interface)
        if (startIndex <= 3) {
            val t0 = System.currentTimeMillis()
            val backendRepo = aiRepository as? BackendDocumentAiRepository
            if (backendRepo == null && !aiRepository.isLiveAiConnected) {
                doc = doc.copy(
                    pages = doc.pages.map { it.copy(blocks = emptyList(), averageConfidence = 0f) },
                    isPlaceholderAiUsed = false
                )
                updateStage(
                    StageId.OCR_LAYOUT,
                    StageStatus.FAILED,
                    1f,
                    "تعذّر استخراج النص: لم يُهيّأ خادم Paper بعد. اضبط عنوان الخادم في الإعدادات.",
                    System.currentTimeMillis() - t0,
                    "Backend OCR provider is not configured."
                )
            } else if (backendRepo != null) {
                updateStage(StageId.OCR_LAYOUT, StageStatus.RUNNING, 0.05f, "رفع المستند إلى خادم Paper للتحليل...")
                try {
                    val enhancedPageFiles = doc.pages
                        .asSequence()
                        .filter { page ->
                            page.pageType in setOf(
                                PageType.SCANNED_IMAGE,
                                PageType.MIXED,
                                PageType.TABLE_HEAVY,
                                PageType.DIAGRAM_CHART,
                                PageType.MULTI_COLUMN
                            )
                        }
                        .mapNotNull { page ->
                            page.enhancedImagePath
                                ?.takeIf { it.isNotBlank() && File(it).isFile }
                                ?.let { page.pageIndex to File(it) }
                        }
                        .toMap()
                    val blocksByPage = backendRepo.analyzeDocument(
                        sourceFile = File(doc.originalFilePath),
                        selectedLanguages = doc.metadata.detectedLanguages,
                        enhancedPageFiles = enhancedPageFiles
                    ) { progress: BackendOcrProgress ->
                        updateStage(
                            StageId.OCR_LAYOUT,
                            StageStatus.RUNNING,
                            (0.05f + 0.9f * progress.progress).coerceIn(0f, 1f),
                            "تحليل الخادم: ${progress.stage} (${(progress.progress * 100).toInt()}%)"
                        )
                    }
                    val analyzedPages = doc.pages.map { page ->
                        val blocks = blocksByPage[page.pageIndex].orEmpty()
                        page.copy(
                            blocks = blocks,
                            averageConfidence = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat()
                        )
                    }
                    doc = doc.copy(pages = analyzedPages, isPlaceholderAiUsed = false)
                    val totalBlocks = analyzedPages.sumOf { it.blocks.size }
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.COMPLETED,
                        1f,
                        "اكتمل استخراج $totalBlocks عنصراً عبر خادم Paper.",
                        System.currentTimeMillis() - t0
                    )
                } catch (error: BackendApiException) {
                    doc = doc.copy(
                        pages = doc.pages.map { it.copy(blocks = emptyList(), averageConfidence = 0f) },
                        isPlaceholderAiUsed = false
                    )
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.FAILED,
                        1f,
                        "فشل استخراج النص عبر خادم Paper.",
                        System.currentTimeMillis() - t0,
                        error.message
                    )
                } catch (error: Exception) {
                    doc = doc.copy(
                        pages = doc.pages.map { it.copy(blocks = emptyList(), averageConfidence = 0f) },
                        isPlaceholderAiUsed = false
                    )
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.FAILED,
                        1f,
                        "فشل استخراج النص عبر خادم Paper.",
                        System.currentTimeMillis() - t0,
                        error.message ?: error.javaClass.simpleName
                    )
                }
            } else {
                updateStage(StageId.OCR_LAYOUT, StageStatus.RUNNING, 0.2f, "تشغيل مزود استخراج المستند...")
                val analyzedPages = doc.pages.mapIndexed { idx, page ->
                    val blocks = aiRepository.extractStructuredBlocks(
                        pageIndex = page.pageIndex,
                        pageType = page.pageType,
                        selectedLanguages = doc.metadata.detectedLanguages,
                        isBuiltInSample = isBuiltInSample,
                        sourceFileName = doc.metadata.sourceFileName
                    )
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.RUNNING,
                        (idx + 1f) / doc.pages.size.coerceAtLeast(1),
                        "تحليل عناصر الصفحة ${idx + 1}"
                    )
                    page.copy(
                        blocks = blocks,
                        averageConfidence = if (blocks.isEmpty()) 0f else blocks.map { it.confidence }.average().toFloat()
                    )
                }
                doc = doc.copy(pages = analyzedPages, isPlaceholderAiUsed = false)
                updateStage(
                    StageId.OCR_LAYOUT,
                    StageStatus.COMPLETED,
                    1f,
                    "اكتمل استخراج المحتوى عبر المزود المتصل.",
                    System.currentTimeMillis() - t0
                )
            }
        }

        // Stage 5: Document Reconstruction
        if (startIndex <= 4) {
            val t0 = System.currentTimeMillis()
            val totalBlocks = doc.pages.sumOf { it.blocks.size }
            if (totalBlocks == 0) {
                updateStage(StageId.RECONSTRUCT, StageStatus.SKIPPED, 1f, "لم تتم إعادة البناء لعدم وجود عناصر مستخرجة.", System.currentTimeMillis() - t0)
            } else {
                updateStage(StageId.RECONSTRUCT, StageStatus.RUNNING, 0.5f, "تجهيز $totalBlocks عنصراً رقمياً بالقالب المختار...")
                updateStage(
                    StageId.RECONSTRUCT,
                    StageStatus.COMPLETED,
                    1f,
                    "تم تجهيز $totalBlocks عنصراً رقمياً بنمط ${doc.reconstructionMode.name}",
                    System.currentTimeMillis() - t0
                )
            }
        }

        // Stage 6: Quality & Sensitive Data Check
        if (startIndex <= 5) {
            val t0 = System.currentTimeMillis()
            val issues = QualityEngine.analyzeDocument(doc)
            if (doc.pages.all { it.blocks.isEmpty() }) {
                updateStage(StageId.QUALITY_CHECK, StageStatus.SKIPPED, 1f, "لم تُراجع الجودة لعدم وجود نص مستخرج.", System.currentTimeMillis() - t0)
            } else {
                updateStage(StageId.QUALITY_CHECK, StageStatus.RUNNING, 0.5f, "فحص درجات الثقة وحماية الأرقام والتواريخ...")
                updateStage(
                    StageId.QUALITY_CHECK,
                    StageStatus.COMPLETED,
                    1f,
                    if (issues.isEmpty()) "انتهى فحص الجودة دون تنبيهات." else "تم رصد ${issues.size} ملاحظات تستدعي المراجعة",
                    System.currentTimeMillis() - t0
                )
            }
        }

        // Stage 7: Save & Prepare Editor
        val t0 = System.currentTimeMillis()
        updateStage(StageId.PREPARE_EDITOR, StageStatus.RUNNING, 0.6f, "حفظ المشروع والنسخة الابتدائية في قاعدة البيانات...")
        saveDocument(doc, status = "READY")
        saveVersionSnapshot(doc, "النسخة الأولية بعد إعادة البناء")
        updateStage(StageId.PREPARE_EDITOR, StageStatus.COMPLETED, 1f, "جاهز للتحرير والتصدير", System.currentTimeMillis() - t0)
        saveDocument(doc, status = "READY")

        doc
    }

    suspend fun rewriteText(request: RewriteRequest): RewriteResult =
        withContext(Dispatchers.Default) { aiRepository.rewriteText(request) }

    suspend fun exportDocument(document: ProjectDocument, settings: ExportSettings): ExportResult =
        withContext(Dispatchers.IO) {
            DocumentExporter.export(context, document, settings, toJson(document))
        }
}
