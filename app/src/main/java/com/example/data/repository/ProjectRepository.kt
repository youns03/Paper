package com.example.data.repository

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.net.Uri
import com.example.data.ai.BackendDocumentAiRepository
import com.example.data.ai.DocumentAiRepository
import com.example.data.export.DocumentExporter
import com.example.data.local.DocumentPageEntity
import com.example.data.local.ProjectDao
import com.example.data.local.ProjectEntity
import com.example.data.local.VersionEntity
import com.example.data.ocr.ExtractionCompletenessValidator
import com.example.data.ocr.HybridContentMerger
import com.example.data.ocr.OnDeviceDocumentAiRepository
import com.example.data.pdf.ImageEnhancer
import com.example.data.pdf.ImageQualityMetrics
import com.example.data.pdf.PdfDigitalTextExtractor
import com.example.data.pdf.PdfInspectionResult
import com.example.data.pdf.PdfProcessor
import com.example.data.pdf.SamplePdfGenerator
import com.example.data.quality.QualityEngine
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.DocumentVersion
import com.example.domain.model.EnhancementOptions
import com.example.domain.model.ExportResult
import com.example.domain.model.ExportSettings
import com.example.domain.model.ExtractionMode
import com.example.domain.model.ExtractionSource
import com.example.domain.model.ProcessingStageState
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ProjectSummary
import com.example.domain.model.PageType
import com.example.domain.model.PipelineMetrics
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
    private val pageAdapter = moshi.adapter(DocumentPage::class.java)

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
        val entity = dao.getProjectById(projectId) ?: return@withContext null
        val storedDocument = runCatching { docAdapter.fromJson(entity.documentJson) }.getOrNull()
            ?: return@withContext null
        val pageRows = dao.getPagesForProject(projectId)

        if (pageRows.isEmpty() && storedDocument.pages.isNotEmpty()) {
            // Lazy, non-destructive migration for projects saved by database schema v1.
            val pageEntities = storedDocument.pages.map { page ->
                DocumentPageEntity(projectId, page.pageIndex, pageAdapter.toJson(page))
            }
            dao.replaceProjectAndPages(
                entity.copy(documentJson = docAdapter.toJson(storedDocument.copy(pages = emptyList()))),
                pageEntities
            )
            storedDocument
        } else if (pageRows.isNotEmpty()) {
            val pages = pageRows.map { row ->
                pageAdapter.fromJson(row.pageJson)
                    ?: throw IllegalStateException("تعذّر قراءة بيانات الصفحة ${row.pageIndex + 1}.")
            }
            storedDocument.copy(pages = pages)
        } else {
            storedDocument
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
                // Page payloads live in document_pages so a single OCR checkpoint never rewrites
                // every already-processed page.
                documentJson = docAdapter.toJson(updatedDoc.copy(pages = emptyList()))
            )
            val pageEntities = updatedDoc.pages.map { page ->
                DocumentPageEntity(updatedDoc.id, page.pageIndex, pageAdapter.toJson(page))
            }
            dao.replaceProjectAndPages(entity, pageEntities)
        }

    /**
     * Saves project metadata and one completed OCR page in a single Room transaction.
     * This prevents O(n²) whole-document JSON rewrites for long PDFs.
     */
    suspend fun savePageCheckpoint(
        document: ProjectDocument,
        completedPage: DocumentPage,
        status: String = "PROCESSING"
    ) = withContext(Dispatchers.IO) {
        val updatedDoc = document.copy(
            metadata = document.metadata.copy(updatedAt = System.currentTimeMillis())
        )
        val existing = dao.getProjectById(updatedDoc.id)
        val previousPage = dao.getPageForProject(updatedDoc.id, completedPage.pageIndex)
            ?.let { pageAdapter.fromJson(it.pageJson) }
        val previousBlockCount = existing?.blockCount ?: 0
        val previousPageBlockCount = previousPage?.blocks?.size ?: 0
        val newPageBlockCount = completedPage.blocks.size
        val updatedBlockCount = (previousBlockCount - previousPageBlockCount + newPageBlockCount)
            .coerceAtLeast(0)
        val previousConfidenceSum = (existing?.averageConfidence ?: 0f) * previousBlockCount
        val previousPageConfidenceSum = previousPage?.blocks?.sumOf { it.confidence.toDouble() } ?: 0.0
        val newPageConfidenceSum = completedPage.blocks.sumOf { it.confidence.toDouble() }
        val updatedConfidenceSum = previousConfidenceSum - previousPageConfidenceSum + newPageConfidenceSum
        val updatedAverageConfidence = if (updatedBlockCount == 0) 0f
            else (updatedConfidenceSum / updatedBlockCount).toFloat()
        val pageHasIssues = QualityEngine.analyzeDocument(updatedDoc.copy(pages = listOf(completedPage))).isNotEmpty()

        val entity = ProjectEntity(
            id = updatedDoc.id,
            title = updatedDoc.metadata.title.ifBlank { updatedDoc.metadata.sourceFileName },
            sourceFileName = updatedDoc.metadata.sourceFileName,
            pageCount = updatedDoc.pages.size.coerceAtLeast(updatedDoc.metadata.pageCount),
            blockCount = updatedBlockCount,
            fileSizeBytes = updatedDoc.metadata.fileSizeBytes,
            languagesCsv = updatedDoc.metadata.detectedLanguages.joinToString(","),
            reconstructionMode = updatedDoc.reconstructionMode.name,
            templateId = updatedDoc.templateId.name,
            status = status,
            averageConfidence = updatedAverageConfidence,
            thumbnailPath = if (completedPage.pageIndex == 0) {
                completedPage.enhancedImagePath ?: completedPage.originalImagePath
            } else {
                existing?.thumbnailPath
            },
            hasIssues = (existing?.hasIssues == true) || pageHasIssues,
            updatedAt = updatedDoc.metadata.updatedAt,
            documentJson = docAdapter.toJson(updatedDoc.copy(pages = emptyList()))
        )
        dao.upsertProjectAndPage(
            entity,
            DocumentPageEntity(updatedDoc.id, completedPage.pageIndex, pageAdapter.toJson(completedPage))
        )
    }

    /**
     * Persists a version snapshot as a private JSON file under projects/<id>/versions/
     * so long 100-200+ page documents never hit SQLite's CursorWindow row size limit.
     * Existing inline JSON rows in older databases remain supported via [loadVersionDocument].
     */
    suspend fun saveVersionSnapshot(document: ProjectDocument, label: String) =
        withContext(Dispatchers.IO) {
            val versionId = UUID.randomUUID().toString()
            val versionsDir = File(context.filesDir, "projects/${document.id}/versions").apply { mkdirs() }
            val snapshotFile = File(versionsDir, "$versionId.json")
            snapshotFile.writeText(docAdapter.toJson(document), Charsets.UTF_8)
            dao.insertVersion(
                VersionEntity(
                    id = versionId,
                    projectId = document.id,
                    label = label,
                    createdAt = System.currentTimeMillis(),
                    snapshotJson = "$VERSION_FILE_PREFIX${snapshotFile.absolutePath}"
                )
            )
        }

    suspend fun loadVersionDocument(version: DocumentVersion): ProjectDocument? =
        withContext(Dispatchers.IO) {
            val raw = if (version.snapshotJson.startsWith(VERSION_FILE_PREFIX)) {
                val path = version.snapshotJson.removePrefix(VERSION_FILE_PREFIX)
                val file = File(path)
                if (!file.isFile) return@withContext null
                runCatching { file.readText(Charsets.UTF_8) }.getOrNull() ?: return@withContext null
            } else {
                version.snapshotJson
            }
            fromJson(raw)
        }

    /**
     * Lightweight single-page persistence for editor updates so modifying one block
     * on a long PDF never rewrites every other page row in Room.
     */
    suspend fun savePageEdit(document: ProjectDocument, pageIndex: Int, status: String = "READY") =
        withContext(Dispatchers.IO) {
            val page = document.pages.firstOrNull { it.pageIndex == pageIndex }
                ?: document.pages.getOrNull(pageIndex)
            if (page == null) {
                saveDocument(document, status)
                return@withContext
            }
            savePageCheckpoint(document, page, status)
        }

    suspend fun getStorageUsageBytes(): Long = withContext(Dispatchers.IO) {
        fun dirSize(dir: File): Long {
            if (!dir.exists()) return 0L
            return dir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        }
        dirSize(File(context.filesDir, "projects")) + dirSize(File(context.filesDir, "exports"))
    }

    suspend fun clearExportCache(): Long = withContext(Dispatchers.IO) {
        val exportsDir = File(context.filesDir, "exports")
        if (!exportsDir.exists()) return@withContext 0L
        val freed = exportsDir.walkTopDown().filter { it.isFile }.sumOf { it.length() }
        exportsDir.deleteRecursively()
        freed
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
        dao.deleteProjectData(projectId)
        val dir = File(context.filesDir, "projects/$projectId")
        if (dir.exists()) dir.deleteRecursively()
    }

    companion object {
        const val VERSION_FILE_PREFIX = "file:"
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
            saveDocument(doc, status = "PROCESSING")
        }

        // Stage 2: extract selectable PDF text locally, then render and classify pages.
        if (startIndex <= 1) {
            val t0 = System.currentTimeMillis()
            updateStage(
                StageId.ANALYZE_PAGES,
                StageStatus.RUNNING,
                0.05f,
                "استخراج النص الرقمي المحلي ثم تحليل الصفحات..."
            )

            // PDFBox reads the embedded text layer once for the whole file using bounded
            // heap memory and temporary-file buffering. Unreadable PDFs fall back to backend OCR.
            val localTextByPage = try {
                PdfDigitalTextExtractor.extract(context, File(doc.originalFilePath))
            } catch (_: Exception) {
                // A PDFBox parsing limitation must not block the image-OCR fallback.
                emptyMap()
            }

            val extractionMode = doc.extractionMode
            val pages = mutableListOf<DocumentPage>()
            val total = doc.metadata.pageCount.coerceAtLeast(1)
            PdfProcessor.renderPages(
                pdfPath = doc.originalFilePath,
                outputDir = dir,
                pageCount = total
            ) { rendered ->
                val rawDigitalBlocks = localTextByPage[rendered.pageIndex].orEmpty()
                    .map { it.copy(sourcePageIndex = rendered.pageIndex) }
                val digitalQuality = PdfDigitalTextExtractor.assessQuality(rawDigitalBlocks, rendered.inkDensity)
                val hasAnyDigital = PdfDigitalTextExtractor.hasAnySelectableText(rawDigitalBlocks)
                val hasStrongDigital = digitalQuality.isReliable
                val isBlankPage = !hasAnyDigital &&
                    PdfDigitalTextExtractor.isEffectivelyBlankPage(rendered.inkDensity)

                // Never discard native PDF text just because a page is MIXED, TABLE_HEAVY, or MULTI_COLUMN.
                val preservedBlocks = if (extractionMode == ExtractionMode.OCR_SCANNED) {
                    emptyList()
                } else if (hasAnyDigital) {
                    rawDigitalBlocks
                } else {
                    emptyList()
                }

                val isLocallyComplete: Boolean
                val extractionSource: ExtractionSource
                val pageError: String?

                when (extractionMode) {
                    ExtractionMode.DIGITAL_ONLY -> {
                        when {
                            hasAnyDigital -> {
                                isLocallyComplete = true
                                extractionSource = ExtractionSource.DIGITAL_NATIVE
                                pageError = null
                            }
                            isBlankPage -> {
                                isLocallyComplete = true
                                extractionSource = ExtractionSource.BLANK_CONFIRMED
                                pageError = null
                            }
                            else -> {
                                isLocallyComplete = false
                                extractionSource = ExtractionSource.FAILED_NO_TEXT
                                pageError = "لا تحتوي هذه الصفحة على طبقة نص رقمية. اختر وضع «تلقائي ذكي» أو «OCR للصفحات المصوّرة»."
                            }
                        }
                    }

                    ExtractionMode.AUTO_SMART -> {
                        when {
                            hasStrongDigital && rendered.classifiedType == PageType.DIGITAL_TEXT -> {
                                isLocallyComplete = true
                                extractionSource = ExtractionSource.DIGITAL_NATIVE
                                pageError = null
                            }
                            isBlankPage -> {
                                isLocallyComplete = true
                                extractionSource = ExtractionSource.BLANK_CONFIRMED
                                pageError = null
                            }
                            hasAnyDigital -> {
                                // Keep native digital blocks intact AND send to Stage 4 for hybrid OCR + merge.
                                isLocallyComplete = false
                                extractionSource = ExtractionSource.HYBRID_MERGED
                                pageError = null
                            }
                            else -> {
                                isLocallyComplete = false
                                extractionSource = ExtractionSource.UNKNOWN
                                pageError = null
                            }
                        }
                    }

                    ExtractionMode.HYBRID -> {
                        when {
                            isBlankPage -> {
                                isLocallyComplete = true
                                extractionSource = ExtractionSource.BLANK_CONFIRMED
                                pageError = null
                            }
                            else -> {
                                isLocallyComplete = false
                                extractionSource = if (hasAnyDigital) ExtractionSource.HYBRID_MERGED else ExtractionSource.UNKNOWN
                                pageError = null
                            }
                        }
                    }

                    ExtractionMode.OCR_SCANNED, ExtractionMode.FULL_PAGE_OCR -> {
                        when {
                            isBlankPage -> {
                                isLocallyComplete = true
                                extractionSource = ExtractionSource.BLANK_CONFIRMED
                                pageError = null
                            }
                            else -> {
                                isLocallyComplete = false
                                extractionSource = if (extractionMode == ExtractionMode.FULL_PAGE_OCR && hasAnyDigital) {
                                    ExtractionSource.HYBRID_MERGED
                                } else {
                                    ExtractionSource.UNKNOWN
                                }
                                pageError = null
                            }
                        }
                    }
                }

                val effectivePageType = when {
                    isLocallyComplete && extractionSource == ExtractionSource.DIGITAL_NATIVE -> PageType.DIGITAL_TEXT
                    isLocallyComplete && extractionSource == ExtractionSource.BLANK_CONFIRMED -> PageType.DIGITAL_TEXT
                    rendered.classifiedType == PageType.DIGITAL_TEXT && !isLocallyComplete -> PageType.SCANNED_IMAGE
                    else -> rendered.classifiedType
                }

                pages.add(
                    DocumentPage(
                        pageIndex = rendered.pageIndex,
                        widthPx = rendered.widthPx,
                        heightPx = rendered.heightPx,
                        pageType = effectivePageType,
                        detectedLanguages = doc.metadata.detectedLanguages,
                        originalImagePath = rendered.bitmapPath,
                        enhancedImagePath = rendered.bitmapPath,
                        blocks = preservedBlocks,
                        averageConfidence = if (preservedBlocks.isEmpty()) 0f
                            else preservedBlocks.map { it.confidence }.average().toFloat(),
                        ocrCompleted = isLocallyComplete,
                        ocrError = pageError,
                        extractionSource = extractionSource,
                        isFullPageImageOnly = false
                    )
                )
                val current = pages.size
                val locallyExtracted = pages.count { it.ocrCompleted }
                updateStage(
                    StageId.ANALYZE_PAGES,
                    StageStatus.RUNNING,
                    current.toFloat() / total,
                    "تحليل الصفحة $current من $total — استخراج محلي مكتمل: $locallyExtracted"
                )
            }
            val renderMs = System.currentTimeMillis() - t0
            doc = doc.copy(
                pages = pages,
                metrics = (doc.metrics ?: PipelineMetrics()).copy(
                    imageRenderMs = renderMs,
                    localPagesCount = pages.count { it.ocrCompleted }
                )
            )
            val localPageCount = pages.count { it.ocrCompleted }
            updateStage(
                StageId.ANALYZE_PAGES,
                StageStatus.COMPLETED,
                1f,
                "تم تحليل ${pages.size} صفحة؛ اكتمل الاستخراج الرقمي المحلي والصفحات الفارغة في $localPageCount صفحة",
                renderMs
            )
            saveDocument(doc, status = "PROCESSING")
        }

        val qualityByPage = mutableMapOf<Int, ImageQualityMetrics>()

        // Stage 3: Real Pixel-Level Image Enhancement
        if (startIndex <= 2) {
            val t0 = System.currentTimeMillis()
            updateStage(StageId.ENHANCE_IMAGES, StageStatus.RUNNING, 0.1f, "تحسين التباين وإزالة الظلال وتوضيح الحروف...")
            val enhancedPages = doc.pages.mapIndexed { idx, page ->
                val srcPath = page.originalImagePath
                val existingEnhanced = page.enhancedImagePath
                val alreadyEnhanced = !existingEnhanced.isNullOrBlank() &&
                    existingEnhanced != srcPath &&
                    File(existingEnhanced).isFile &&
                    File(existingEnhanced).length() > 0L

                // Digital-text pages already have searchable PDF text, and resumed runs reuse
                // already-enhanced image files without decoding/enhancing them again.
                if (page.pageType != PageType.DIGITAL_TEXT &&
                    !alreadyEnhanced &&
                    !srcPath.isNullOrBlank() &&
                    File(srcPath).exists()
                ) {
                    val bmp = BitmapFactory.decodeFile(srcPath)
                    if (bmp != null) {
                        val (enhanced, metrics) = ImageEnhancer.enhanceWithMetrics(
                            source = bmp,
                            options = doc.enhancementOptions,
                            autoDeskew = true
                        )
                        qualityByPage[page.pageIndex] = metrics
                        val outFile = File(dir, "enhanced_page_${page.pageIndex}.jpg")
                        FileOutputStream(outFile).use { stream ->
                            enhanced.compress(Bitmap.CompressFormat.JPEG, 90, stream)
                        }
                        enhanced.recycle()
                        bmp.recycle()
                        updateStage(
                            StageId.ENHANCE_IMAGES,
                            StageStatus.RUNNING,
                            (idx + 1f) / doc.pages.size.coerceAtLeast(1),
                            "تم تحسين الصفحة ${idx + 1} (جودة: ${(metrics.qualityScore * 100).toInt()}%)"
                        )
                        page.copy(
                            enhancedImagePath = outFile.absolutePath,
                            rotationAppliedDeg = doc.enhancementOptions.rotationDeg,
                            skewAngleDeg = metrics.estimatedSkewDeg
                        )
                    } else page
                } else page
            }
            val enhanceMs = System.currentTimeMillis() - t0
            doc = doc.copy(
                pages = enhancedPages,
                metrics = (doc.metrics ?: PipelineMetrics()).copy(
                    imageEnhanceMs = enhanceMs
                )
            )
            updateStage(StageId.ENHANCE_IMAGES, StageStatus.COMPLETED, 1f, "تم حفظ النسخ المحسّنة وتصحيح الميلان مع الإبقاء على الأصل", enhanceMs)
            saveDocument(doc, status = "PROCESSING")
        }

        // Stage 4: OCR remaining image/hybrid pages (100% on-device Tesseract primary).
        if (startIndex <= 3) {
            val t0 = System.currentTimeMillis()
            // Re-open any previously saved image-only fallback pages when FULL_TEXT_REFLOW is requested.
            if (doc.reconstructionMode == ReconstructionMode.FULL_TEXT_REFLOW) {
                val reopened = doc.pages.map { page ->
                    if (page.extractionSource != ExtractionSource.BLANK_CONFIRMED &&
                        ExtractionCompletenessValidator.isFullPageFallbackPage(page)
                    ) {
                        page.copy(ocrCompleted = false, isFullPageImageOnly = false, extractionSource = ExtractionSource.UNKNOWN)
                    } else page
                }
                doc = doc.copy(pages = reopened)
            }

            val pendingPageCount = doc.pages.count { !it.ocrCompleted }
            val completedBefore = doc.pages.count { it.ocrCompleted }
            val totalPageCount = doc.pages.size.coerceAtLeast(1)
            val realFraction = (completedBefore.toFloat() / totalPageCount).coerceIn(0f, 0.99f)
            val onDeviceRepo = aiRepository as? OnDeviceDocumentAiRepository
            val backendRepo = aiRepository as? BackendDocumentAiRepository
            val figuresDir = File(dir, "figures")

            when {
                pendingPageCount == 0 -> {
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.COMPLETED,
                        1f,
                        "اكتمل استخراج النص الرقمي المحلي من جميع صفحات PDF دون الحاجة إلى OCR.",
                        System.currentTimeMillis() - t0
                    )
                    saveDocument(doc, status = "PROCESSING")
                }

                doc.extractionMode == ExtractionMode.DIGITAL_ONLY -> {
                    val missingNums = doc.pages.filter { !it.ocrCompleted }.map { it.pageIndex + 1 }
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.FAILED,
                        realFraction,
                        "وضع «النص الرقمي فقط» لا يشغّل OCR. هناك ${missingNums.size} صفحة بدون نص رقمي.",
                        System.currentTimeMillis() - t0,
                        "الصفحات التالية مصوّرة أو بلا نص قابل للتحديد: ${missingNums.take(10).joinToString("، ")}. غيّر وضع الاستخراج إلى «تلقائي ذكي» أو «OCR للصفحات المصوّرة»."
                    )
                    saveDocument(doc, status = "ERROR")
                }

                onDeviceRepo != null && onDeviceRepo.hasReadyEngineFor(doc.metadata.detectedLanguages) -> {
                    val activeEngineLabel = when {
                        onDeviceRepo.modelStorage.hasOnnxAnyRecognition() &&
                            onDeviceRepo.modelStorage.hasAnyTesseractModel() -> "PP-OCRv5 + Tesseract"
                        onDeviceRepo.modelStorage.hasOnnxAnyRecognition() -> "PP-OCRv5 ONNX"
                        else -> "Tesseract"
                    }
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.RUNNING,
                        realFraction.coerceAtLeast(0.02f),
                        "جارٍ تحليل التخطيط والتعرّف محليًا عبر $activeEngineLabel دون إنترنت..."
                    )
                    var processedInRun = 0
                    val updatedPages = doc.pages.toMutableList()
                    var fatalLocalError: String? = null
                    val primaryIsRtl = doc.metadata.detectedLanguages.isEmpty() ||
                        doc.metadata.detectedLanguages.any { it.lowercase().startsWith("ar") }

                    for (i in updatedPages.indices) {
                        val page = updatedPages[i]
                        if (page.ocrCompleted) continue
                        val imgPath = page.enhancedImagePath?.takeIf { File(it).isFile }
                            ?: page.originalImagePath?.takeIf { File(it).isFile }
                        if (imgPath == null) {
                            fatalLocalError = "صورة الصفحة ${page.pageIndex + 1} غير موجودة."
                            updatedPages[i] = page.copy(
                                ocrError = fatalLocalError,
                                ocrCompleted = false,
                                extractionSource = ExtractionSource.FAILED_NO_TEXT
                            )
                            continue
                        }
                        try {
                            val ocrBlocks = onDeviceRepo.analyzePageImage(
                                imagePath = imgPath,
                                selectedLanguages = doc.metadata.detectedLanguages,
                                pageIndex = page.pageIndex,
                                figuresOutputDir = figuresDir,
                                imageQualityHint = qualityByPage[page.pageIndex]
                            ) { curRegion, totalRegions ->
                                val base = (completedBefore + processedInRun).toFloat() / totalPageCount
                                val inner = (curRegion.toFloat() / totalRegions.coerceAtLeast(1)) / totalPageCount
                                updateStage(
                                    StageId.OCR_LAYOUT,
                                    StageStatus.RUNNING,
                                    (base + inner).coerceIn(0.02f, 0.99f),
                                    "معالجة محلية — صفحة ${page.pageIndex + 1} (منطقة $curRegion/$totalRegions)"
                                )
                            }

                            val existingDigital = if (doc.extractionMode == ExtractionMode.OCR_SCANNED) {
                                emptyList()
                            } else {
                                page.blocks.filter { it.engineSource == "pdfbox-digital" }
                            }

                            val finalBlocks: List<DocumentBlock>
                            val source: ExtractionSource
                            val hasUnresolvedOverlap: Boolean

                            when {
                                existingDigital.isNotEmpty() && doc.extractionMode == ExtractionMode.FULL_PAGE_OCR -> {
                                    val merged = HybridContentMerger.compareFullPage(
                                        digitalBlocks = existingDigital,
                                        ocrBlocks = ocrBlocks,
                                        pageIndex = page.pageIndex,
                                        isRtlPrimary = primaryIsRtl
                                    )
                                    finalBlocks = merged.blocks
                                    source = ExtractionSource.HYBRID_MERGED
                                    hasUnresolvedOverlap = merged.hasUnresolvedOverlap
                                }
                                existingDigital.isNotEmpty() -> {
                                    val merged = HybridContentMerger.merge(
                                        digitalBlocks = existingDigital,
                                        ocrBlocks = ocrBlocks,
                                        pageIndex = page.pageIndex,
                                        isRtlPrimary = primaryIsRtl
                                    )
                                    finalBlocks = merged.blocks
                                    source = ExtractionSource.HYBRID_MERGED
                                    hasUnresolvedOverlap = merged.hasUnresolvedOverlap
                                }
                                else -> {
                                    finalBlocks = HybridContentMerger.sortReadingOrder(ocrBlocks, primaryIsRtl)
                                    source = ExtractionSource.OCR_LOCAL
                                    hasUnresolvedOverlap = false
                                }
                            }

                            val hasRealExtractedText = finalBlocks.any { block ->
                                when (block.type) {
                                    BlockType.IMAGE -> false
                                    BlockType.TABLE -> block.tableData?.rows?.any { r -> r.any { it.isNotBlank() } } == true ||
                                        block.text.isNotBlank()
                                    else -> !block.isFullPageFallback && block.text.isNotBlank()
                                }
                            }

                            if (!hasRealExtractedText && page.extractionSource != ExtractionSource.BLANK_CONFIRMED) {
                                val msg = "لم يُستخرج أي نص قابل للاستخدام من الصفحة ${page.pageIndex + 1}."
                                updatedPages[i] = page.copy(
                                    blocks = finalBlocks,
                                    ocrCompleted = false,
                                    ocrError = msg,
                                    extractionSource = ExtractionSource.FAILED_NO_TEXT,
                                    isFullPageImageOnly = false,
                                    hasUnresolvedHybridOverlap = hasUnresolvedOverlap
                                )
                                fatalLocalError = msg
                                doc = doc.copy(pages = updatedPages.toList())
                                savePageCheckpoint(doc, updatedPages[i], status = "PROCESSING")
                                continue
                            }

                            val avgConf = if (finalBlocks.isEmpty()) 0f
                                else finalBlocks.map { it.confidence }.average().toFloat()
                            val completedPage = page.copy(
                                blocks = finalBlocks,
                                averageConfidence = avgConf,
                                ocrCompleted = true,
                                ocrError = null,
                                extractionSource = source,
                                isFullPageImageOnly = false,
                                hasUnresolvedHybridOverlap = hasUnresolvedOverlap
                            )
                            updatedPages[i] = completedPage
                            processedInRun++
                            doc = doc.copy(pages = updatedPages.toList(), isPlaceholderAiUsed = false)
                            savePageCheckpoint(doc, completedPage, status = "PROCESSING")
                        } catch (cancelled: kotlinx.coroutines.CancellationException) {
                            throw cancelled
                        } catch (err: Exception) {
                            val msg = err.message?.ifBlank { null } ?: err.javaClass.simpleName
                            updatedPages[i] = page.copy(
                                ocrError = msg,
                                ocrCompleted = false,
                                extractionSource = ExtractionSource.FAILED_NO_TEXT
                            )
                            fatalLocalError = msg
                        }
                    }

                    onDeviceRepo.releaseIdleSessions()
                    val elapsedMs = System.currentTimeMillis() - t0
                    doc = doc.copy(pages = updatedPages.toList())
                    val incompleteAfter = updatedPages.count { !it.ocrCompleted }
                    if (incompleteAfter > 0) {
                        updateStage(
                            StageId.OCR_LAYOUT,
                            StageStatus.FAILED,
                            ((updatedPages.size - incompleteAfter).toFloat() / totalPageCount).coerceIn(0f, 0.99f),
                            "توقفت المعالجة المحلية ($incompleteAfter صفحة تحتاج استخراج نص أو إعادة محاولة).",
                            elapsedMs,
                            fatalLocalError ?: "يمكن الاستئناف من آخر صفحة محفوظة أو مراجعة الصفحات المتعثرة."
                        )
                        saveDocument(doc, status = "ERROR")
                    } else {
                        val totalBlocks = updatedPages.sumOf { it.blocks.size }
                        val flagged = updatedPages.sumOf { p ->
                            p.blocks.count {
                                it.verificationStatus == com.example.domain.model.VerificationStatus.NEEDS_REVIEW ||
                                    it.verificationStatus == com.example.domain.model.VerificationStatus.UNREADABLE
                            }
                        }
                        val baseMetrics = doc.metrics ?: PipelineMetrics()
                        val engineTag = when {
                            onDeviceRepo.modelStorage.hasOnnxAnyRecognition() &&
                                onDeviceRepo.modelStorage.hasAnyTesseractModel() -> "on-device:ppocrv5+tesseract"
                            onDeviceRepo.modelStorage.hasOnnxAnyRecognition() -> "on-device:ppocrv5-onnx"
                            else -> "on-device:tesseract"
                        }
                        doc = doc.copy(
                            metrics = baseMetrics.copy(
                                backendOcrPagesCount = pendingPageCount,
                                engineName = engineTag
                            )
                        )
                        updateStage(
                            StageId.OCR_LAYOUT,
                            StageStatus.COMPLETED,
                            1f,
                            if (flagged > 0) {
                                "اكتملت المعالجة المحلية ($totalBlocks عنصر؛ $flagged منطقة تحتاج مراجعة)."
                            } else {
                                "اكتملت المعالجة المحلية ($totalBlocks عنصر عبر ${updatedPages.size} صفحة دون إنترنت)."
                            },
                            elapsedMs
                        )
                        saveDocument(doc, status = "PROCESSING")
                    }
                }

                onDeviceRepo != null -> {
                    val missingMsg = onDeviceRepo.missingModelsExplanation(doc.metadata.detectedLanguages)
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.FAILED,
                        realFraction,
                        "يلزم تثبيت نماذج Tesseract المحلية لمعالجة $pendingPageCount صفحة مصوّرة.",
                        System.currentTimeMillis() - t0,
                        "$missingMsg الصفحات الرقمية المستخرجة محفوظة."
                    )
                    saveDocument(doc, status = "ERROR")
                }

                backendRepo != null -> {
                    if (!backendRepo.isLiveAiConnected) {
                        val message = "عنوان خادم Paper الذاتي غير مضاف أو غير صالح. اضبط العنوان ورمز الوصول من الإعدادات ثم استأنف."
                        updateStage(
                            StageId.OCR_LAYOUT,
                            StageStatus.FAILED,
                            realFraction,
                            message,
                            System.currentTimeMillis() - t0,
                            "يرجى إدخال عنوان HTTPS صالح لخادم Paper (أو HTTP في وضع التطوير المحلي)."
                        )
                        saveDocument(doc, status = "ERROR")
                    } else {
                        val resumeExisting = !doc.backendDocumentId.isNullOrBlank() && !doc.backendJobId.isNullOrBlank()
                        updateStage(
                            StageId.OCR_LAYOUT,
                            StageStatus.RUNNING,
                            (0.03f + 0.92f * realFraction).coerceIn(0.03f, 0.99f),
                            if (resumeExisting) {
                                "جارٍ إعادة الاتصال بالمهمة المستمرة على خادم Paper دون إعادة رفع الملف..."
                            } else {
                                "جارٍ رفع المستند وتشغيل التحليل على خادم Paper الذاتي..."
                            }
                        )
                        try {
                            val enhancedFiles = doc.pages
                                .filter { it.pageType != PageType.DIGITAL_TEXT }
                                .mapNotNull { page ->
                                    val path = page.enhancedImagePath?.takeIf { it.isNotBlank() } ?: return@mapNotNull null
                                    val f = File(path)
                                    if (f.isFile && f.length() > 0L) page.pageIndex to f else null
                                }.toMap()

                            val blocksByPage = backendRepo.analyzeDocument(
                                sourceFile = File(doc.originalFilePath),
                                selectedLanguages = doc.metadata.detectedLanguages,
                                enhancedPageFiles = enhancedFiles,
                                existingDocumentId = doc.backendDocumentId,
                                existingJobId = doc.backendJobId,
                                onJobCreated = { documentId, jobId ->
                                    if (doc.backendDocumentId != documentId || doc.backendJobId != jobId) {
                                        doc = doc.copy(
                                            backendDocumentId = documentId,
                                            backendJobId = jobId
                                        )
                                        saveDocument(doc, status = "PROCESSING")
                                    }
                                },
                                onProgress = { progress ->
                                    val scaled = (0.05f + 0.90f * progress.progress.coerceIn(0f, 1f)).coerceIn(0.05f, 0.99f)
                                    updateStage(
                                        StageId.OCR_LAYOUT,
                                        StageStatus.RUNNING,
                                        scaled,
                                        "خادم Paper: ${progress.stage}"
                                    )
                                }
                            )
                            val updatedPages = doc.pages.map { page ->
                                val serverBlocks = blocksByPage[page.pageIndex]
                                if (serverBlocks != null) {
                                    val avgConf = if (serverBlocks.isEmpty()) page.averageConfidence
                                        else serverBlocks.map { it.confidence }.average().toFloat()
                                    page.copy(
                                        blocks = serverBlocks,
                                        averageConfidence = avgConf,
                                        ocrCompleted = true,
                                        ocrError = null
                                    )
                                } else page
                            }
                            val detectedLangs = backendRepo.lastDetectedAppLanguages()
                                .takeIf { it.isNotEmpty() } ?: doc.metadata.detectedLanguages
                            doc = doc.copy(
                                pages = updatedPages,
                                metadata = doc.metadata.copy(detectedLanguages = detectedLangs),
                                isPlaceholderAiUsed = false
                            )
                            val incompleteAfter = updatedPages.count { !it.ocrCompleted }
                            if (incompleteAfter > 0) {
                                val done = updatedPages.size - incompleteAfter
                                updateStage(
                                    StageId.OCR_LAYOUT,
                                    StageStatus.FAILED,
                                    (done.toFloat() / updatedPages.size.coerceAtLeast(1)).coerceIn(0f, 0.99f),
                                    "لم يُرجع الخادم نتائج جميع الصفحات ($incompleteAfter متبقية).",
                                    System.currentTimeMillis() - t0,
                                    "أعد المحاولة لاستكمال الصفحات الناقصة فقط."
                                )
                                saveDocument(doc, status = "ERROR")
                            } else {
                                val totalBlocks = updatedPages.sumOf { it.blocks.size }
                                val waitMs = System.currentTimeMillis() - t0
                                val baseMetrics = doc.metrics ?: PipelineMetrics()
                                doc = doc.copy(
                                    metrics = baseMetrics.copy(
                                        backendWaitMs = baseMetrics.backendWaitMs + waitMs,
                                        backendOcrPagesCount = pendingPageCount,
                                        apiRequestsUsed = baseMetrics.apiRequestsUsed + 1,
                                        engineName = "paper-backend"
                                    )
                                )
                                updateStage(
                                    StageId.OCR_LAYOUT,
                                    StageStatus.COMPLETED,
                                    1f,
                                    "اكتمل استخراج $totalBlocks عنصرًا عبر خادم Paper الذاتي (${updatedPages.size} صفحة).",
                                    waitMs
                                )
                                saveDocument(doc, status = "PROCESSING")
                            }
                        } catch (error: kotlinx.coroutines.CancellationException) {
                            throw error
                        } catch (error: Exception) {
                            val doneNow = doc.pages.count { it.ocrCompleted }
                            val progressNow = (doneNow.toFloat() / doc.pages.size.coerceAtLeast(1)).coerceIn(0f, 0.99f)
                            updateStage(
                                StageId.OCR_LAYOUT,
                                StageStatus.FAILED,
                                progressNow,
                                "توقف الاتصال بخادم Paper. المهمة على الخادم محفوظة ويمكن استئناف المتابعة دون إعادة الرفع.",
                                System.currentTimeMillis() - t0,
                                error.message ?: "تعذّر إكمال التحليل عبر خادم Paper."
                            )
                            saveDocument(doc, status = "ERROR")
                        }
                    }
                }

                else -> {
                    val message = "خادم Paper الذاتي غير مهيأ لمعالجة $pendingPageCount صفحة مصوّرة أو معقدة. أضف عنوان الخادم ورمز الوصول من الإعدادات ثم استأنف."
                    updateStage(
                        StageId.OCR_LAYOUT,
                        StageStatus.FAILED,
                        realFraction,
                        message,
                        System.currentTimeMillis() - t0,
                        "يرجى ضبط عنوان خادم Paper الذاتي في الإعدادات. الصفحات الرقمية المكتملة محفوظة."
                    )
                    saveDocument(doc, status = "ERROR")
                }
            }
        }

        // A failed or incomplete OCR stage must remain an error; never present a document
        // with no/partial extraction as a successful reconstructed project.
        val ocrStatus = doc.stages.firstOrNull { it.id == StageId.OCR_LAYOUT }?.status
        if (ocrStatus == StageStatus.FAILED || doc.pages.any { !it.ocrCompleted }) {
            saveDocument(doc, status = "ERROR")
            return@withContext doc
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
        val totalMs = doc.stages.sumOf { it.durationMs }
        doc = doc.copy(
            metrics = (doc.metrics ?: PipelineMetrics()).copy(
                totalDurationMs = totalMs
            )
        )
        saveDocument(doc, status = "READY")

        doc
    }

    suspend fun rewriteText(request: RewriteRequest): RewriteResult =
        withContext(Dispatchers.Default) { aiRepository.rewriteText(request) }

    suspend fun exportDocument(document: ProjectDocument, settings: ExportSettings): ExportResult =
        withContext(Dispatchers.IO) {
            DocumentExporter.export(context, document, settings, toJson(document))
        }

    /**
     * Re-runs local OCR on a single page without reprocessing the rest of the document.
     * Useful for retrying a weak or mixed page or checking a scanned page after switching modes.
     */
    suspend fun reprocessPageWithLocalOcr(
        document: ProjectDocument,
        pageIndex: Int,
        overrideMode: ExtractionMode = ExtractionMode.HYBRID
    ): ProjectDocument = withContext(Dispatchers.IO) {
        val onDeviceRepo = aiRepository as? OnDeviceDocumentAiRepository
            ?: throw IllegalStateException("محرك OCR المحلي غير متاح.")
        if (!onDeviceRepo.hasReadyEngineFor(document.metadata.detectedLanguages)) {
            throw IllegalStateException(onDeviceRepo.missingModelsExplanation(document.metadata.detectedLanguages))
        }
        val targetIdx = document.pages.indexOfFirst { it.pageIndex == pageIndex }
        if (targetIdx < 0) return@withContext document
        val page = document.pages[targetIdx]
        val imgPath = page.enhancedImagePath?.takeIf { File(it).isFile }
            ?: page.originalImagePath?.takeIf { File(it).isFile }
            ?: throw IllegalStateException("صورة الصفحة ${pageIndex + 1} غير متوفرة لإعادة المعالجة.")
        val figuresDir = File(PdfProcessor.projectDir(context, document.id), "figures")
        val primaryIsRtl = document.metadata.detectedLanguages.isEmpty() ||
            document.metadata.detectedLanguages.any { it.lowercase().startsWith("ar") }
        val ocrBlocks = onDeviceRepo.analyzePageImage(
            imagePath = imgPath,
            selectedLanguages = document.metadata.detectedLanguages,
            pageIndex = page.pageIndex,
            figuresOutputDir = figuresDir
        )
        val existingDigital = if (overrideMode == ExtractionMode.OCR_SCANNED) {
            emptyList()
        } else {
            page.blocks.filter { it.engineSource == "pdfbox-digital" }
        }
        val preservedEdited = page.blocks.filter { it.userEdited }
        val nonEditedMerged = when {
            existingDigital.isNotEmpty() && overrideMode == ExtractionMode.FULL_PAGE_OCR -> {
                val m = HybridContentMerger.compareFullPage(existingDigital, ocrBlocks, page.pageIndex, primaryIsRtl)
                Triple(m.blocks, ExtractionSource.HYBRID_MERGED, m.hasUnresolvedOverlap)
            }
            existingDigital.isNotEmpty() -> {
                val m = HybridContentMerger.merge(existingDigital, ocrBlocks, page.pageIndex, primaryIsRtl)
                Triple(m.blocks, ExtractionSource.HYBRID_MERGED, m.hasUnresolvedOverlap)
            }
            else -> Triple(HybridContentMerger.sortReadingOrder(ocrBlocks, primaryIsRtl), ExtractionSource.OCR_LOCAL, false)
        }
        val (mergedBlocks, source, hasOverlap) = nonEditedMerged
        val finalBlocks = if (preservedEdited.isEmpty()) {
            mergedBlocks
        } else {
            val editedIds = preservedEdited.map { it.id }.toSet()
            val kept = mergedBlocks.filterNot { it.id in editedIds }
            HybridContentMerger.sortReadingOrder(kept + preservedEdited, primaryIsRtl)
        }
        val hasText = finalBlocks.any { block ->
            when (block.type) {
                BlockType.IMAGE -> false
                BlockType.TABLE -> block.tableData?.rows?.any { r -> r.any { it.isNotBlank() } } == true || block.text.isNotBlank()
                else -> !block.isFullPageFallback && block.text.isNotBlank()
            }
        }
        val updatedPage = page.copy(
            blocks = finalBlocks,
            averageConfidence = if (finalBlocks.isEmpty()) 0f else finalBlocks.map { it.confidence }.average().toFloat(),
            ocrCompleted = hasText,
            ocrError = if (hasText) null else "لم يُستخرج نص قابل للاستخدام من الصفحة ${pageIndex + 1}.",
            extractionSource = if (hasText) source else ExtractionSource.FAILED_NO_TEXT,
            isFullPageImageOnly = false,
            hasUnresolvedHybridOverlap = hasOverlap
        )
        val updatedPages = document.pages.toMutableList().also { it[targetIdx] = updatedPage }
        val updatedDoc = document.copy(pages = updatedPages.toList())
        savePageCheckpoint(updatedDoc, updatedPage, status = "READY")
        updatedDoc
    }
}
