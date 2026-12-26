package com.example.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.BackoffPolicy
import androidx.work.Constraints
import androidx.work.NetworkType
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import androidx.work.workDataOf
import com.example.core.prefs.UserPreferencesRepository
import com.example.core.prefs.UserPrefs
import com.example.data.ai.AndroidNetworkMonitor
import com.example.data.ocr.OnDeviceDocumentAiRepository
import com.example.data.local.AppDatabase
import com.example.data.ocr.InstalledModelState
import com.example.data.ocr.InstalledModelStatus
import com.example.data.ocr.ModelBenchmarkSummary
import com.example.data.ocr.ModelDownloadManager
import com.example.data.ocr.ModelStorageManager
import com.example.data.ocr.OnDeviceBenchmarkRunner
import com.example.data.ocr.OnDeviceModelSpec
import com.example.data.pdf.PdfInspectionResult
import com.example.data.quality.QualityEngine
import com.example.data.repository.ProjectRepository
import com.example.data.worker.DocumentProcessingWorker
import com.example.domain.model.AppLanguage
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.DocumentVersion
import com.example.domain.model.EnhancementOptions
import com.example.domain.model.ExportResult
import com.example.domain.model.ExportSettings
import com.example.domain.model.ExtractionMode
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ProjectSummary
import com.example.domain.model.QualityIssue
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.RewriteMode
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult
import com.example.domain.model.StageId
import com.example.domain.model.TableData
import com.example.domain.model.TemplateId
import com.example.domain.model.TextDirection
import com.example.domain.model.ThemePreference
import com.example.domain.model.defaultStages
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.withContext
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.launch
import java.util.UUID
import java.util.concurrent.TimeUnit

sealed interface AppScreen {
    data object Home : AppScreen
    data object Projects : AppScreen
    data object Templates : AppScreen
    data object Settings : AppScreen
    data object ImportConfig : AppScreen
    data object Pipeline : AppScreen
    data object Editor : AppScreen
    data object Compare : AppScreen
}

data class PendingImport(
    val projectId: String,
    val inspection: PdfInspectionResult,
    val isBuiltInSample: Boolean,
    val selectedLanguages: Set<String> = setOf("ar", "fr", "en"),
    val extractionMode: ExtractionMode = ExtractionMode.AUTO_SMART,
    val reconstructionMode: ReconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
    val templateId: TemplateId = TemplateId.MODERN_PRO,
    val enhancement: EnhancementOptions = EnhancementOptions()
)

class WaraqViewModel(application: Application) : AndroidViewModel(application) {
    private val prefsRepo = UserPreferencesRepository(application)
    private val db = AppDatabase.getInstance(application)
    private val networkMonitor = AndroidNetworkMonitor(application)
    val isOnline: StateFlow<Boolean> = networkMonitor.isOnline

    val modelStorage = ModelStorageManager(application, db.modelDao())
    private val modelDownloadManager = ModelDownloadManager(application, modelStorage, db.modelDao())
    private val onDeviceAiRepo = OnDeviceDocumentAiRepository(application, modelStorage)
    private val repo = ProjectRepository(application, db.projectDao(), onDeviceAiRepo)

    val isLiveAiConnected: Boolean
        get() = onDeviceAiRepo.isLiveAiConnected

    val aiStatusNotice: String
        get() = onDeviceAiRepo.statusNotice

    val modelStatuses: StateFlow<List<InstalledModelStatus>> = modelDownloadManager.statuses
    val modelSpaceInfo: StateFlow<com.example.data.ocr.StorageSpaceInfo> = modelDownloadManager.spaceInfo

    private val _modelStorageBytes = MutableStateFlow(0L)
    val modelStorageBytes: StateFlow<Long> = _modelStorageBytes.asStateFlow()

    val userPrefs: StateFlow<UserPrefs> = prefsRepo.prefsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        UserPrefs()
    )

    private val _storageUsageBytes = MutableStateFlow(0L)
    val storageUsageBytes: StateFlow<Long> = _storageUsageBytes.asStateFlow()

    init {
        viewModelScope.launch {
            modelDownloadManager.spaceInfo.collect { info ->
                _modelStorageBytes.value = info.modelsUsedBytes
            }
        }
        refreshModelStatuses()
        refreshStorageUsage()
        attachActiveBackgroundWork()
    }

    fun refreshModelStatuses() {
        modelDownloadManager.refresh()
    }

    fun openModelManager() {
        navigateTo(AppScreen.Settings)
    }

    fun downloadOnDeviceModel(spec: OnDeviceModelSpec) {
        modelDownloadManager.enqueueModel(spec)
            .onSuccess { count ->
                _bannerMessage.value = if (count > 0) {
                    "بدأ تنزيل ${spec.titleAr} في الخلفية ($count مكونات)."
                } else {
                    "النموذج مثبّت بالفعل ومحدّث: ${spec.titleAr}"
                }
            }
            .onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "تعذّر بدء تنزيل النموذج."
            }
    }

    fun downloadModelPack(pack: com.example.data.ocr.ModelPackSpec) {
        modelDownloadManager.enqueuePack(pack)
            .onSuccess { count ->
                _bannerMessage.value = if (count > 0) {
                    "بدأ تنزيل «${pack.titleAr}» في الخلفية ($count ملفات)."
                } else {
                    "جميع ملفات «${pack.titleAr}» مثبّتة وجاهزة بالفعل."
                }
            }
            .onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "تعذّر تنزيل الحزمة."
            }
    }

    fun pauseOnDeviceModel(spec: OnDeviceModelSpec) {
        modelDownloadManager.pauseModel(spec)
        _bannerMessage.value = "تم إيقاف تنزيل ${spec.titleAr} مؤقتًا (يمكن الاستئناف لاحقًا)."
    }

    fun resumeOnDeviceModel(spec: OnDeviceModelSpec) {
        modelDownloadManager.resumeModel(spec)
        _bannerMessage.value = "جارٍ استئناف تنزيل ${spec.titleAr}…"
    }

    fun retryOnDeviceModel(spec: OnDeviceModelSpec) {
        modelDownloadManager.retryModel(spec)
        _bannerMessage.value = "جارٍ إعادة محاولة تنزيل ${spec.titleAr}…"
    }

    fun importOnDeviceModel(spec: OnDeviceModelSpec, uri: Uri) {
        viewModelScope.launch {
            val result = modelStorage.importModelFromUri(spec, uri)
            result.onSuccess {
                modelDownloadManager.refresh()
                _bannerMessage.value = "تم التحقق من النموذج واستيراده بنجاح: ${spec.titleAr}"
            }.onFailure { err ->
                modelDownloadManager.refresh()
                _bannerMessage.value = err.localizedMessage ?: "تعذّر استيراد ملف النموذج."
            }
        }
    }

    fun deleteOnDeviceModel(spec: OnDeviceModelSpec) {
        viewModelScope.launch {
            modelStorage.deleteModel(spec)
                .onSuccess {
                    modelDownloadManager.refresh()
                    _bannerMessage.value = "تم حذف النموذج: ${spec.titleAr}"
                }
                .onFailure { err ->
                    _bannerMessage.value = err.localizedMessage ?: "لا يمكن حذف النموذج حاليًا."
                }
        }
    }

    override fun onCleared() {
        onDeviceAiRepo.close()
        networkMonitor.dispose()
        super.onCleared()
    }

    val projects: StateFlow<List<ProjectSummary>> = repo.projectSummaries.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        emptyList()
    )

    private val _screen = MutableStateFlow<AppScreen>(AppScreen.Home)
    val screen: StateFlow<AppScreen> = _screen.asStateFlow()

    private val backStack = mutableListOf<AppScreen>()

    private val _pendingImport = MutableStateFlow<PendingImport?>(null)
    val pendingImport: StateFlow<PendingImport?> = _pendingImport.asStateFlow()

    private val _activeDocument = MutableStateFlow<ProjectDocument?>(null)
    val activeDocument: StateFlow<ProjectDocument?> = _activeDocument.asStateFlow()

    private val _activePageIndex = MutableStateFlow(0)
    val activePageIndex: StateFlow<Int> = _activePageIndex.asStateFlow()

    private val _selectedBlockId = MutableStateFlow<String?>(null)
    val selectedBlockId: StateFlow<String?> = _selectedBlockId.asStateFlow()

    private val _qualityIssues = MutableStateFlow<List<QualityIssue>>(emptyList())
    val qualityIssues: StateFlow<List<QualityIssue>> = _qualityIssues.asStateFlow()

    private val _versions = MutableStateFlow<List<DocumentVersion>>(emptyList())
    val versions: StateFlow<List<DocumentVersion>> = _versions.asStateFlow()

    private val _isProcessing = MutableStateFlow(false)
    val isProcessing: StateFlow<Boolean> = _isProcessing.asStateFlow()

    private var processingObserverJob: Job? = null
    private var observedCompletedPages: Int = -1
    private var observedStage: String? = null

    private val _lastIsBuiltInSample = MutableStateFlow(false)

    private val undoStack = mutableListOf<ProjectDocument>()
    private val redoStack = mutableListOf<ProjectDocument>()
    private val _canUndo = MutableStateFlow(false)
    val canUndo: StateFlow<Boolean> = _canUndo.asStateFlow()
    private val _canRedo = MutableStateFlow(false)
    val canRedo: StateFlow<Boolean> = _canRedo.asStateFlow()

    private val _rewriteResult = MutableStateFlow<RewriteResult?>(null)
    val rewriteResult: StateFlow<RewriteResult?> = _rewriteResult.asStateFlow()
    private val _isRewriting = MutableStateFlow(false)
    val isRewriting: StateFlow<Boolean> = _isRewriting.asStateFlow()

    private val _exportResult = MutableStateFlow<ExportResult?>(null)
    val exportResult: StateFlow<ExportResult?> = _exportResult.asStateFlow()
    private val _exportError = MutableStateFlow<String?>(null)
    val exportError: StateFlow<String?> = _exportError.asStateFlow()
    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

    private val _benchmarkResults = MutableStateFlow<List<ModelBenchmarkSummary>>(emptyList())
    val benchmarkResults: StateFlow<List<ModelBenchmarkSummary>> = _benchmarkResults.asStateFlow()
    private val _isBenchmarking = MutableStateFlow(false)
    val isBenchmarking: StateFlow<Boolean> = _isBenchmarking.asStateFlow()
    private val _benchmarkProgress = MutableStateFlow("")
    val benchmarkProgress: StateFlow<String> = _benchmarkProgress.asStateFlow()

    private val _bannerMessage = MutableStateFlow<String?>(null)
    val bannerMessage: StateFlow<String?> = _bannerMessage.asStateFlow()

    fun clearBanner() {
        _bannerMessage.value = null
    }

    fun navigateTo(target: AppScreen, clearStack: Boolean = false) {
        if (clearStack) {
            backStack.clear()
        } else if (_screen.value != target) {
            backStack.add(_screen.value)
        }
        _screen.value = target
    }

    fun navigateBack(): Boolean {
        val prev = if (backStack.isNotEmpty()) backStack.removeAt(backStack.lastIndex) else null
        return if (prev != null) {
            _screen.value = prev
            true
        } else if (_screen.value != AppScreen.Home) {
            _screen.value = AppScreen.Home
            true
        } else {
            false
        }
    }

    fun setLanguage(language: AppLanguage) {
        viewModelScope.launch { prefsRepo.setLanguage(language) }
    }

    fun setTheme(theme: ThemePreference) {
        viewModelScope.launch { prefsRepo.setTheme(theme) }
    }

    fun setDefaultMode(mode: ReconstructionMode) {
        viewModelScope.launch { prefsRepo.setDefaultMode(mode) }
    }

    fun setDefaultTemplate(templateId: TemplateId) {
        viewModelScope.launch { prefsRepo.setDefaultTemplate(templateId) }
    }

    fun refreshStorageUsage() {
        viewModelScope.launch {
            _storageUsageBytes.value = runCatching { repo.getStorageUsageBytes() }.getOrDefault(0L)
        }
    }

    fun clearExportCache() {
        viewModelScope.launch {
            val freed = runCatching { repo.clearExportCache() }.getOrDefault(0L)
            refreshStorageUsage()
            _bannerMessage.value = if (freed > 0L) {
                "تم تنظيف ملفات التصدير المؤقتة."
            } else {
                "لا توجد ملفات تصدير مؤقتة للتنظيف."
            }
        }
    }

    fun onPdfPicked(uri: Uri) {
        viewModelScope.launch {
            val id = UUID.randomUUID().toString()
            val inspection = repo.inspectPdfUri(uri, id)
            _pendingImport.value = PendingImport(
                projectId = id,
                inspection = inspection,
                isBuiltInSample = false,
                selectedLanguages = setOf("ar", "fr", "en"),
                reconstructionMode = userPrefs.value.defaultMode,
                templateId = userPrefs.value.defaultTemplate
            )
            navigateTo(AppScreen.ImportConfig)
        }
    }

    fun onImagesPicked(uris: List<Uri>) {
        if (uris.isEmpty()) return
        viewModelScope.launch {
            val id = UUID.randomUUID().toString()
            val inspection = repo.inspectImagesUris(uris, id)
            _pendingImport.value = PendingImport(
                projectId = id,
                inspection = inspection,
                isBuiltInSample = false,
                selectedLanguages = setOf("ar", "fr", "en"),
                reconstructionMode = userPrefs.value.defaultMode,
                templateId = userPrefs.value.defaultTemplate
            )
            navigateTo(AppScreen.ImportConfig)
        }
    }

    fun launchSampleArabicProject() {
        viewModelScope.launch {
            val id = UUID.randomUUID().toString()
            val inspection = repo.createSampleArabicPdf(id)
            _pendingImport.value = PendingImport(
                projectId = id,
                inspection = inspection,
                isBuiltInSample = true,
                selectedLanguages = setOf("ar", "fr", "en"),
                reconstructionMode = userPrefs.value.defaultMode,
                templateId = userPrefs.value.defaultTemplate
            )
            navigateTo(AppScreen.ImportConfig)
        }
    }

    fun updatePendingImport(transform: (PendingImport) -> PendingImport) {
        _pendingImport.value = _pendingImport.value?.let(transform)
    }

    fun startPipeline() {
        if (_isProcessing.value) return
        val pending = _pendingImport.value ?: return
        if (pending.inspection.isCorrupted || pending.inspection.isEncrypted) {
            _bannerMessage.value = pending.inspection.errorMessage ?: "الملف غير صالح للمعالجة"
            return
        }
        viewModelScope.launch {
            _bannerMessage.value = null
            val initialDoc = ProjectDocument(
                id = pending.projectId,
                metadata = com.example.domain.model.DocumentMetadata(
                    title = pending.inspection.sourceFileName.substringBeforeLast('.'),
                    sourceFileName = pending.inspection.sourceFileName,
                    fileSizeBytes = pending.inspection.fileSizeBytes,
                    pageCount = pending.inspection.pageCount,
                    detectedLanguages = pending.selectedLanguages.ifEmpty { setOf("ar") }.toList()
                ),
                originalFilePath = pending.inspection.originalFilePath,
                workingFilePath = pending.inspection.originalFilePath,
                reconstructionMode = pending.reconstructionMode,
                extractionMode = pending.extractionMode,
                templateId = pending.templateId,
                enhancementOptions = pending.enhancement,
                stages = defaultStages()
            )
            _lastIsBuiltInSample.value = pending.isBuiltInSample
            _activeDocument.value = initialDoc
            _activePageIndex.value = 0
            navigateTo(AppScreen.Pipeline)
            executePipeline(initialDoc, pending.isBuiltInSample, StageId.INGEST)
        }
    }

    fun retryPipelineFrom(stageId: StageId) {
        val doc = _activeDocument.value ?: return
        val hasFailedStage = doc.stages.any { it.status == com.example.domain.model.StageStatus.FAILED }
        if (_isProcessing.value && !hasFailedStage) return
        // When resuming OCR_LAYOUT, keep all completed pages untouched (forceStartStage = false
        // if resuming OCR_LAYOUT so completed stages and pages are never re-run needlessly).
        val shouldForce = stageId != StageId.OCR_LAYOUT
        executePipeline(doc, _lastIsBuiltInSample.value, stageId, forceStartStage = shouldForce)
    }

    fun cancelProcessing() {
        val doc = _activeDocument.value ?: return
        val wm = WorkManager.getInstance(getApplication())
        wm.cancelAllWorkByTag(DocumentProcessingWorker.projectTag(doc.id))
        wm.cancelUniqueWork(DocumentProcessingWorker.uniqueWorkName(doc.id))
        _isProcessing.value = false
        viewModelScope.launch {
            val paused = doc.copy(
                stages = doc.stages.map { state ->
                    if (state.status == com.example.domain.model.StageStatus.RUNNING) {
                        state.copy(
                            status = com.example.domain.model.StageStatus.PENDING,
                            message = "تم الإيقاف المؤقت. يمكنك الاستئناف من آخر صفحة محفوظة."
                        )
                    } else state
                }
            )
            _activeDocument.value = paused
            repo.saveDocument(paused, status = "PAUSED")
        }
        _bannerMessage.value = "تم إيقاف المعالجة مؤقتًا مع حفظ الصفحات المكتملة."
    }

    fun resumeProcessing() {
        val doc = _activeDocument.value ?: return
        val hasFailedStage = doc.stages.any { it.status == com.example.domain.model.StageStatus.FAILED }
        if (_isProcessing.value && !hasFailedStage) return
        val nextStage = StageId.entries.firstOrNull { id ->
            val st = doc.stages.firstOrNull { it.id == id }?.status
                ?: com.example.domain.model.StageStatus.PENDING
            st != com.example.domain.model.StageStatus.COMPLETED &&
                st != com.example.domain.model.StageStatus.SKIPPED
        } ?: StageId.OCR_LAYOUT
        executePipeline(doc, _lastIsBuiltInSample.value, nextStage, forceStartStage = false)
    }

    private fun executePipeline(
        doc: ProjectDocument,
        isBuiltInSample: Boolean,
        startFrom: StageId,
        forceStartStage: Boolean = false
    ) {
        processingObserverJob?.cancel()
        observedCompletedPages = -1
        observedStage = null
        viewModelScope.launch {
            _isProcessing.value = true
            try {
                val wm = WorkManager.getInstance(getApplication())
                val projectTag = DocumentProcessingWorker.projectTag(doc.id)
                // Deduplicate: if this exact project already has an active/queued job, re-attach
                // observation instead of scheduling a duplicate worker.
                val existingForProject = withContext(Dispatchers.IO) {
                    runCatching { wm.getWorkInfosByTag(projectTag).get() }
                        .getOrDefault(emptyList())
                }
                val alreadyActive = existingForProject.any {
                    it.state == WorkInfo.State.ENQUEUED ||
                        it.state == WorkInfo.State.RUNNING ||
                        it.state == WorkInfo.State.BLOCKED
                }
                if (alreadyActive) {
                    observeProcessingWork(doc.id)
                    return@launch
                }

                // The project must exist in Room before WorkManager starts. The worker can then
                // recover it after process death and continue from its last durable checkpoint.
                repo.saveDocument(doc, status = "QUEUED")
                val request = OneTimeWorkRequestBuilder<DocumentProcessingWorker>()
                    .setInputData(
                        workDataOf(
                            DocumentProcessingWorker.KEY_PROJECT_ID to doc.id,
                            DocumentProcessingWorker.KEY_IS_BUILT_IN_SAMPLE to isBuiltInSample,
                            DocumentProcessingWorker.KEY_START_STAGE to startFrom.name,
                            DocumentProcessingWorker.KEY_FORCE_START_STAGE to forceStartStage
                        )
                    )
                    .setConstraints(
                        Constraints.Builder()
                            // All core processing runs on-device and must remain runnable
                            // in airplane mode. Missing models fail durably in the worker.
                            .setRequiredNetworkType(NetworkType.NOT_REQUIRED)
                            .build()
                    )
                    .addTag(DocumentProcessingWorker.TAG)
                    .addTag(projectTag)
                    .setBackoffCriteria(BackoffPolicy.EXPONENTIAL, 15, TimeUnit.SECONDS)
                    .build()
                // Global serialized queue ensures multiple projects never overload the backend
                // or spike device memory simultaneously.
                wm.enqueueUniqueWork(
                    DocumentProcessingWorker.GLOBAL_QUEUE_NAME,
                    ExistingWorkPolicy.APPEND_OR_REPLACE,
                    request
                )
                observeProcessingWork(doc.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _isProcessing.value = false
                _bannerMessage.value = error.localizedMessage
                    ?.takeIf { it.isNotBlank() }
                    ?: "تعذّر جدولة معالجة المستند."
            }
        }
    }

    /**
     * Re-attaches live progress observation when the user reopens the app after
     * backgrounding, closing the Activity, or OS process death without creating a new job.
     */
    private fun attachActiveBackgroundWork() {
        viewModelScope.launch {
            val activeWork = withContext(Dispatchers.IO) {
                runCatching {
                    WorkManager.getInstance(getApplication())
                        .getWorkInfosByTag(DocumentProcessingWorker.TAG)
                        .get()
                }.getOrDefault(emptyList())
            }.firstOrNull {
                it.state == WorkInfo.State.RUNNING ||
                    it.state == WorkInfo.State.ENQUEUED ||
                    it.state == WorkInfo.State.BLOCKED
            } ?: return@launch

            val projectId = DocumentProcessingWorker.extractProjectIdFromTags(activeWork.tags)
                ?: return@launch
            if (_activeDocument.value == null) {
                runCatching { repo.loadDocument(projectId) }.getOrNull()?.let { loaded ->
                    _activeDocument.value = loaded
                    _qualityIssues.value = QualityEngine.analyzeDocument(loaded)
                }
            }
            if (_activeDocument.value?.id == projectId) {
                observeProcessingWork(projectId)
            }
        }
    }

    fun openProjectFromNotification(projectId: String) {
        if (projectId.isBlank()) return
        openProject(projectId, AppScreen.Pipeline)
    }

    private fun observeProcessingWork(projectId: String) {
        processingObserverJob?.cancel()
        processingObserverJob = viewModelScope.launch {
            val projectTag = DocumentProcessingWorker.projectTag(projectId)
            WorkManager.getInstance(getApplication())
                .getWorkInfosByTagFlow(projectTag)
                .takeWhile { workInfos ->
                    val work = workInfos.firstOrNull {
                        it.state == WorkInfo.State.ENQUEUED ||
                            it.state == WorkInfo.State.RUNNING ||
                            it.state == WorkInfo.State.BLOCKED
                    } ?: workInfos.lastOrNull() ?: return@takeWhile true
                    val active = work.state == WorkInfo.State.ENQUEUED ||
                        work.state == WorkInfo.State.RUNNING ||
                        work.state == WorkInfo.State.BLOCKED
                    _isProcessing.value = active

                    val completedPages = work.progress.getInt(
                        DocumentProcessingWorker.KEY_PROGRESS_COMPLETED_PAGES, -1
                    )
                    val stage = work.progress.getString(DocumentProcessingWorker.KEY_PROGRESS_STAGE)
                    val fraction = work.progress.getFloat(
                        DocumentProcessingWorker.KEY_PROGRESS_FRACTION, -1f
                    )
                    val progressMessage = work.progress.getString(
                        DocumentProcessingWorker.KEY_PROGRESS_MESSAGE
                    )
                    val activeStageId = stage?.let { name ->
                        runCatching { StageId.valueOf(name) }.getOrNull()
                    }
                    val currentDocument = _activeDocument.value
                    if (currentDocument?.id == projectId && activeStageId != null && fraction >= 0f) {
                        _activeDocument.value = currentDocument.copy(
                            stages = currentDocument.stages.map { state ->
                                if (state.id == activeStageId) state.copy(
                                    status = com.example.domain.model.StageStatus.RUNNING,
                                    progress = fraction.coerceIn(0f, 1f),
                                    message = progressMessage?.takeIf { it.isNotBlank() } ?: state.message
                                ) else state
                            }
                        )
                    }
                    val stageChanged = stage != observedStage
                    val completedPageCountChanged = completedPages != observedCompletedPages
                    observedCompletedPages = completedPages
                    observedStage = stage
                    if (stageChanged || completedPageCountChanged || work.state.isFinished) {
                        runCatching { repo.loadDocument(projectId) }.getOrNull()?.let { latest ->
                            if (_activeDocument.value?.id == projectId) {
                                _activeDocument.value = latest
                            }
                            if (work.state.isFinished) {
                                _qualityIssues.value = QualityEngine.analyzeDocument(latest)
                                _selectedBlockId.value = latest.pages.firstOrNull()?.blocks?.firstOrNull()?.id
                                observeProjectVersions(latest.id)
                            }
                        }
                    }

                    when (work.state) {
                        WorkInfo.State.SUCCEEDED -> {
                            _isProcessing.value = false
                            _bannerMessage.value = "اكتملت معالجة المستند بنجاح."
                        }
                        WorkInfo.State.FAILED -> {
                            _isProcessing.value = false
                            _bannerMessage.value = work.outputData.getString(
                                DocumentProcessingWorker.KEY_ERROR
                            ) ?: "توقفت المعالجة. يمكنك استئنافها من المرحلة غير المكتملة."
                        }
                        WorkInfo.State.CANCELLED -> {
                            _isProcessing.value = false
                            _bannerMessage.value = "تم إيقاف معالجة المستند."
                        }
                        else -> Unit
                    }
                    !work.state.isFinished
                }
                .collect { }
        }
    }

    fun openProject(projectId: String, target: AppScreen = AppScreen.Editor) {
        viewModelScope.launch {
            val doc = repo.loadDocument(projectId) ?: return@launch
            _activeDocument.value = doc
            _activePageIndex.value = 0
            _selectedBlockId.value = doc.pages.firstOrNull()?.blocks?.firstOrNull()?.id
            _qualityIssues.value = QualityEngine.analyzeDocument(doc)
            undoStack.clear()
            redoStack.clear()
            syncUndoFlags()
            observeProjectVersions(doc.id)
            _isProcessing.value = false
            observedCompletedPages = -1
            observedStage = null
            navigateTo(target)
            observeProcessingWork(projectId)
        }
    }

    private fun observeProjectVersions(projectId: String) {
        viewModelScope.launch {
            repo.observeVersions(projectId).collect { list ->
                _versions.value = list
            }
        }
    }

    fun renameProject(projectId: String, newName: String) {
        if (newName.isBlank()) return
        viewModelScope.launch {
            repo.renameProject(projectId, newName)
            if (_activeDocument.value?.id == projectId) {
                _activeDocument.value = _activeDocument.value?.let {
                    it.copy(metadata = it.metadata.copy(title = newName.trim()))
                }
            }
        }
    }

    fun duplicateProject(projectId: String) {
        viewModelScope.launch {
            repo.duplicateProject(projectId)
            _bannerMessage.value = "تم إنشاء نسخة من المشروع بنجاح"
        }
    }

    fun deleteProject(projectId: String) {
        viewModelScope.launch {
            repo.deleteProject(projectId)
            if (_activeDocument.value?.id == projectId) {
                _activeDocument.value = null
                navigateTo(AppScreen.Home, clearStack = true)
            }
        }
    }

    fun setActivePage(index: Int) {
        val doc = _activeDocument.value ?: return
        val safe = index.coerceIn(0, (doc.pages.size - 1).coerceAtLeast(0))
        _activePageIndex.value = safe
        _selectedBlockId.value = doc.pages.getOrNull(safe)?.blocks?.firstOrNull()?.id
    }

    fun selectBlock(blockId: String?) {
        _selectedBlockId.value = blockId
    }

    private fun commitEdit(newDoc: ProjectDocument, editedPageIndex: Int? = null) {
        val current = _activeDocument.value
        if (current != null) {
            undoStack.add(current)
            if (undoStack.size > 30) undoStack.removeAt(0)
            redoStack.clear()
            syncUndoFlags()
        }
        _activeDocument.value = newDoc
        _qualityIssues.value = QualityEngine.analyzeDocument(newDoc)
        viewModelScope.launch {
            if (editedPageIndex != null && newDoc.pages.size > 1) {
                repo.savePageEdit(newDoc, editedPageIndex)
            } else {
                repo.saveDocument(newDoc)
            }
        }
    }

    private fun syncUndoFlags() {
        _canUndo.value = undoStack.isNotEmpty()
        _canRedo.value = redoStack.isNotEmpty()
    }

    fun undo() {
        val current = _activeDocument.value ?: return
        if (undoStack.isEmpty()) return
        val previous = undoStack.removeAt(undoStack.lastIndex)
        redoStack.add(current)
        _activeDocument.value = previous
        _qualityIssues.value = QualityEngine.analyzeDocument(previous)
        syncUndoFlags()
        viewModelScope.launch { repo.saveDocument(previous) }
    }

    fun redo() {
        val current = _activeDocument.value ?: return
        if (redoStack.isEmpty()) return
        val next = redoStack.removeAt(redoStack.lastIndex)
        undoStack.add(current)
        _activeDocument.value = next
        _qualityIssues.value = QualityEngine.analyzeDocument(next)
        syncUndoFlags()
        viewModelScope.launch { repo.saveDocument(next) }
    }

    fun applyTemplate(templateId: TemplateId) {
        val doc = _activeDocument.value ?: return
        commitEdit(doc.copy(templateId = templateId))
    }

    fun applyReconstructionMode(mode: ReconstructionMode) {
        val doc = _activeDocument.value ?: return
        commitEdit(doc.copy(reconstructionMode = mode))
    }

    fun updateBlock(blockId: String, transform: (DocumentBlock) -> DocumentBlock) {
        val doc = _activeDocument.value ?: return
        var editedPageIndex: Int? = null
        val newPages = doc.pages.map { page ->
            val hasBlock = page.blocks.any { it.id == blockId }
            if (hasBlock) {
                editedPageIndex = page.pageIndex
                page.copy(
                    blocks = page.blocks.map { existing ->
                        if (existing.id == blockId) {
                            val updated = transform(existing)
                            if (updated.text != existing.text || updated.tableData != existing.tableData) {
                                updated.copy(userEdited = true)
                            } else {
                                updated
                            }
                        } else existing
                    }
                )
            } else page
        }
        commitEdit(doc.copy(pages = newPages), editedPageIndex = editedPageIndex)
    }

    fun addBlock(type: BlockType) {
        val doc = _activeDocument.value ?: return
        val pageIdx = _activePageIndex.value.coerceIn(0, (doc.pages.size - 1).coerceAtLeast(0))
        val isRtl = userPrefs.value.language == AppLanguage.AR
        val newBlock = when (type) {
            BlockType.TABLE -> DocumentBlock(
                type = BlockType.TABLE,
                text = if (isRtl) "جدول جديد" else "New Table",
                originalText = "",
                language = userPrefs.value.language.code,
                confidence = 1f,
                isVerified = true,
                readingOrder = doc.pages.getOrNull(pageIdx)?.blocks?.size ?: 0,
                tableData = TableData(
                    hasHeaderRow = true,
                    isRtl = isRtl,
                    rows = if (isRtl) listOf(
                        listOf("البند", "القيمة", "ملاحظات"),
                        listOf("عنصر 1", "0", "-")
                    ) else listOf(
                        listOf("Item", "Value", "Notes"),
                        listOf("Entry 1", "0", "-")
                    )
                )
            )
            BlockType.HEADING_1, BlockType.HEADING_2, BlockType.HEADING_3 -> DocumentBlock(
                type = type,
                text = if (isRtl) "عنوان جديد" else "New Heading",
                originalText = "",
                language = userPrefs.value.language.code,
                confidence = 1f,
                isVerified = true,
                readingOrder = doc.pages.getOrNull(pageIdx)?.blocks?.size ?: 0,
                style = com.example.domain.model.BlockStyle(
                    fontSizeSp = if (type == BlockType.HEADING_1) 20f else if (type == BlockType.HEADING_2) 16f else 14f,
                    isBold = true,
                    direction = if (isRtl) TextDirection.RTL else TextDirection.LTR
                )
            )
            else -> DocumentBlock(
                type = type,
                text = if (isRtl) "أضف النص هنا..." else "Enter text here...",
                originalText = "",
                language = userPrefs.value.language.code,
                confidence = 1f,
                isVerified = true,
                readingOrder = doc.pages.getOrNull(pageIdx)?.blocks?.size ?: 0,
                style = com.example.domain.model.BlockStyle(
                    fontSizeSp = 13.5f,
                    direction = if (isRtl) TextDirection.RTL else TextDirection.LTR
                )
            )
        }
        val newPages = doc.pages.mapIndexed { idx, p ->
            if (idx == pageIdx) p.copy(blocks = p.blocks + newBlock) else p
        }
        _selectedBlockId.value = newBlock.id
        commitEdit(doc.copy(pages = newPages))
    }

    fun moveBlock(blockId: String, delta: Int) {
        val doc = _activeDocument.value ?: return
        val pageIdx = _activePageIndex.value
        val page = doc.pages.getOrNull(pageIdx) ?: return
        val list = page.blocks.sortedBy { it.readingOrder }.toMutableList()
        val pos = list.indexOfFirst { it.id == blockId }
        val target = (pos + delta).coerceIn(0, list.lastIndex)
        if (pos < 0 || pos == target) return
        val item = list.removeAt(pos)
        list.add(target, item)
        val reindexed = list.mapIndexed { i, b -> b.copy(readingOrder = i) }
        val newPages = doc.pages.mapIndexed { idx, p -> if (idx == pageIdx) p.copy(blocks = reindexed) else p }
        commitEdit(doc.copy(pages = newPages))
    }

    fun deleteBlock(blockId: String) {
        val doc = _activeDocument.value ?: return
        val newPages = doc.pages.map { p ->
            p.copy(blocks = p.blocks.filterNot { it.id == blockId }.mapIndexed { i, b -> b.copy(readingOrder = i) })
        }
        if (_selectedBlockId.value == blockId) _selectedBlockId.value = null
        commitEdit(doc.copy(pages = newPages))
    }

    fun addBlankPage() {
        val doc = _activeDocument.value ?: return
        val nextIndex = doc.pages.size
        val newPage = DocumentPage(
            pageIndex = nextIndex,
            detectedLanguages = doc.metadata.detectedLanguages,
            blocks = listOf(
                DocumentBlock(
                    type = BlockType.HEADING_2,
                    text = "صفحة جديدة ${nextIndex + 1}",
                    language = doc.metadata.detectedLanguages.firstOrNull() ?: "ar",
                    confidence = 1f,
                    isVerified = true,
                    readingOrder = 0
                )
            )
        )
        commitEdit(doc.copy(pages = doc.pages + newPage, metadata = doc.metadata.copy(pageCount = doc.pages.size + 1)))
        _activePageIndex.value = nextIndex
    }

    fun deletePage(index: Int) {
        val doc = _activeDocument.value ?: return
        if (doc.pages.size <= 1) return
        val remaining = doc.pages.filterIndexed { i, _ -> i != index }
            .mapIndexed { i, p -> p.copy(pageIndex = i) }
        commitEdit(doc.copy(pages = remaining, metadata = doc.metadata.copy(pageCount = remaining.size)))
        _activePageIndex.value = _activePageIndex.value.coerceIn(0, remaining.lastIndex)
    }

    fun findAndReplace(find: String, replace: String): Int {
        val doc = _activeDocument.value ?: return 0
        if (find.isBlank()) return 0
        var count = 0
        val newPages = doc.pages.map { p ->
            p.copy(blocks = p.blocks.map { b ->
                val occurrences = Regex(Regex.escape(find), RegexOption.IGNORE_CASE).findAll(b.text).count()
                if (occurrences > 0) {
                    count += occurrences
                    b.copy(text = b.text.replace(find, replace, ignoreCase = true))
                } else b
            })
        }
        if (count > 0) commitEdit(doc.copy(pages = newPages))
        return count
    }

    fun saveSnapshot(label: String) {
        val doc = _activeDocument.value ?: return
        viewModelScope.launch {
            repo.saveVersionSnapshot(doc, label.ifBlank { "نسخة محفوظة" })
            _bannerMessage.value = "تم حفظ نسخة جديدة في سجل الإصدارات"
        }
    }

    fun restoreVersion(version: DocumentVersion) {
        viewModelScope.launch {
            val restored = repo.loadVersionDocument(version)
            if (restored != null) {
                commitEdit(restored)
                _bannerMessage.value = "تمت استعادة النسخة: ${version.label}"
            } else {
                _bannerMessage.value = "تعذّرت استعادة النسخة المطلوبة."
            }
        }
    }

    fun runAiRewrite(
        text: String,
        mode: RewriteMode,
        sourceLang: String,
        targetLang: String,
        audience: String,
        formality: Float,
        protectedTermsCsv: String
    ) {
        if (!isLiveAiConnected) {
                _bannerMessage.value = onDeviceAiRepo.statusNotice
            return
        }
        viewModelScope.launch {
            _isRewriting.value = true
            _rewriteResult.value = null
            try {
                _rewriteResult.value = repo.rewriteText(
                    RewriteRequest(
                        originalText = text,
                        mode = mode,
                        sourceLanguage = sourceLang,
                        targetLanguage = targetLang,
                        audience = audience,
                        formalityLevel = formality,
                        lengthPreference = "balanced",
                        protectedTerms = protectedTermsCsv.split(",", "،").map { it.trim() }.filter { it.isNotEmpty() }
                    )
                )
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                _bannerMessage.value = error.localizedMessage
                    ?.takeIf { it.isNotBlank() }
                    ?: "إعادة الصياغة التلقائية غير مفعّلة على خادم Paper الذاتي بعد."
            } finally {
                _isRewriting.value = false
            }
        }
    }

    fun clearRewriteResult() {
        _rewriteResult.value = null
    }

    fun runExport(settings: ExportSettings) {
        val doc = _activeDocument.value ?: return
        viewModelScope.launch {
            _isExporting.value = true
            _exportResult.value = null
            _exportError.value = null
            runCatching {
                repo.exportDocument(doc, settings)
            }.onSuccess { result ->
                _exportResult.value = result
            }.onFailure { err ->
                val message = err.localizedMessage?.takeIf { it.isNotBlank() }
                    ?: "تعذّر إنشاء الملف"
                _exportError.value = message
                _bannerMessage.value = message
            }
            _isExporting.value = false
        }
    }

    fun clearExportResult() {
        _exportResult.value = null
        _exportError.value = null
    }

    fun runOcrBenchmark() {
        if (_isBenchmarking.value) return
        viewModelScope.launch {
            _isBenchmarking.value = true
            _benchmarkProgress.value = "تجهيز مجموعة الاختبار العربية المرجعية…"
            try {
                val results = withContext(Dispatchers.IO) {
                    OnDeviceBenchmarkRunner.runInstalledEngines(
                        context = getApplication(),
                        modelStorage = modelStorage,
                        onProgress = { msg -> _benchmarkProgress.value = msg }
                    )
                }
                _benchmarkResults.value = results
                _bannerMessage.value = if (results.isEmpty()) {
                    "لا توجد نماذج OCR مثبّتة لقياس دقتها بعد."
                } else {
                    "اكتمل قياس دقة النماذج على الجهاز (${results.size} محرك)."
                }
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (err: Exception) {
                _bannerMessage.value = err.localizedMessage ?: "تعذّر تشغيل اختبار الدقة."
            } finally {
                _isBenchmarking.value = false
                _benchmarkProgress.value = ""
            }
        }
    }

    fun reprocessSinglePage(pageIndex: Int, overrideMode: ExtractionMode = ExtractionMode.HYBRID) {
        val doc = _activeDocument.value ?: return
        if (_isProcessing.value) return
        viewModelScope.launch {
            _isProcessing.value = true
            runCatching {
                repo.reprocessPageWithLocalOcr(doc, pageIndex, overrideMode)
            }.onSuccess { updated ->
                _activeDocument.value = updated
                _qualityIssues.value = QualityEngine.analyzeDocument(updated)
                _bannerMessage.value = "أُعيدت معالجة الصفحة ${pageIndex + 1} محليًا بنجاح."
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "تعذّرت إعادة معالجة الصفحة."
            }
            _isProcessing.value = false
        }
    }
}
