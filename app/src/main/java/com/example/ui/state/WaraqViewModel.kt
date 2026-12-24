package com.example.ui.state

import android.app.Application
import android.net.Uri
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.core.prefs.UserPreferencesRepository
import com.example.core.prefs.UserPrefs
import com.example.data.ai.BackendDocumentAiRepository
import com.example.data.local.AppDatabase
import com.example.data.pdf.PdfInspectionResult
import com.example.data.quality.QualityEngine
import com.example.data.repository.ProjectRepository
import com.example.domain.model.AppLanguage
import com.example.domain.model.BlockType
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.DocumentVersion
import com.example.domain.model.EnhancementOptions
import com.example.domain.model.ExportResult
import com.example.domain.model.ExportSettings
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
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import java.util.UUID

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
    val reconstructionMode: ReconstructionMode = ReconstructionMode.HYBRID_MODERN,
    val templateId: TemplateId = TemplateId.MODERN_PRO,
    val enhancement: EnhancementOptions = EnhancementOptions()
)

class WaraqViewModel(application: Application) : AndroidViewModel(application) {
    private val prefsRepo = UserPreferencesRepository(application)
    private val db = AppDatabase.getInstance(application)
    @Volatile
    private var currentBackendBaseUrl: String = com.example.core.prefs.DEFAULT_BACKEND_BASE_URL
    @Volatile
    private var currentBackendApiToken: String? = null
    private val aiRepo = BackendDocumentAiRepository(
        baseUrlProvider = { currentBackendBaseUrl },
        apiTokenProvider = { currentBackendApiToken }
    )
    private val repo = ProjectRepository(application, db.projectDao(), aiRepo)

    val isLiveAiConnected: Boolean get() = aiRepo.isLiveAiConnected
    val aiStatusNotice: String get() = aiRepo.statusNotice

    val userPrefs: StateFlow<UserPrefs> = prefsRepo.prefsFlow.stateIn(
        viewModelScope,
        SharingStarted.WhileSubscribed(5000),
        UserPrefs()
    )

    init {
        viewModelScope.launch {
            prefsRepo.prefsFlow.collect { prefs ->
                currentBackendBaseUrl = prefs.backendBaseUrl
                currentBackendApiToken = prefs.backendApiToken.takeIf { it.isNotBlank() }
            }
        }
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
    private val _isExporting = MutableStateFlow(false)
    val isExporting: StateFlow<Boolean> = _isExporting.asStateFlow()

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

    /**
     * Saves a validated backend base URL.
     * @return true when the URL passed validation and was stored.
     */
    suspend fun setBackendBaseUrl(rawUrl: String): Boolean =
        prefsRepo.setBackendBaseUrl(rawUrl)

    /** Stores or clears the backend Bearer token using Android Keystore encryption. */
    suspend fun setBackendApiToken(rawToken: String): Boolean =
        prefsRepo.setBackendApiToken(rawToken)

    /**
     * Probes `GET /health` on the currently configured backend.
     * @return true when the backend answered with status "ok".
     */
    suspend fun testBackendConnection(): Boolean {
        val prefs = prefsRepo.prefsFlow.first()
        if (prefs.backendBaseUrl.isBlank() || prefs.backendApiToken.isBlank()) return false
        return kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
            kotlinx.coroutines.withTimeoutOrNull(8_000L) {
                runCatching {
                    val api = com.example.data.remote.PaperApiFactory.create(
                        prefs.backendBaseUrl,
                        prefs.backendApiToken
                    )
                    api.health().status == "ok" && api.session().authenticated
                }.getOrDefault(false)
            } ?: false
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
        val pending = _pendingImport.value ?: return
        if (pending.inspection.isCorrupted || pending.inspection.isEncrypted) {
            _bannerMessage.value = pending.inspection.errorMessage ?: "الملف غير صالح للمعالجة"
            return
        }
        viewModelScope.launch {
            _bannerMessage.value = "جارٍ التحقق من خادم OCR قبل بدء المعالجة..."
            if (!testBackendConnection()) {
                _bannerMessage.value =
                    "لم يبدأ التحليل لأن خادم Paper غير متصل أو لم تتم تهيئته. افتح الإعدادات وأدخل عنوان خادم FastAPI القابل للوصول ورمز PAPER_API_TOKEN. على الهاتف الحقيقي لا تستخدم 10.0.2.2؛ هذا العنوان للمحاكي فقط."
                navigateTo(AppScreen.Settings)
                return@launch
            }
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
        executePipeline(doc, _lastIsBuiltInSample.value, stageId)
    }

    private fun executePipeline(doc: ProjectDocument, isBuiltInSample: Boolean, startFrom: StageId) {
        viewModelScope.launch {
            _isProcessing.value = true
            val result = repo.runPipeline(doc, isBuiltInSample, startFrom) { progressDoc ->
                _activeDocument.value = progressDoc
            }
            _activeDocument.value = result
            _qualityIssues.value = QualityEngine.analyzeDocument(result)
            _selectedBlockId.value = result.pages.firstOrNull()?.blocks?.firstOrNull()?.id
            undoStack.clear()
            redoStack.clear()
            syncUndoFlags()
            observeProjectVersions(result.id)
            _isProcessing.value = false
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
            navigateTo(target)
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

    private fun commitEdit(newDoc: ProjectDocument) {
        val current = _activeDocument.value
        if (current != null) {
            undoStack.add(current)
            if (undoStack.size > 30) undoStack.removeAt(0)
            redoStack.clear()
            syncUndoFlags()
        }
        _activeDocument.value = newDoc
        _qualityIssues.value = QualityEngine.analyzeDocument(newDoc)
        viewModelScope.launch { repo.saveDocument(newDoc) }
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
        val newPages = doc.pages.map { page ->
            page.copy(blocks = page.blocks.map { if (it.id == blockId) transform(it) else it })
        }
        commitEdit(doc.copy(pages = newPages))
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
        val restored = repo.fromJson(version.snapshotJson) ?: return
        commitEdit(restored)
        _bannerMessage.value = "تمت استعادة النسخة: ${version.label}"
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
            _bannerMessage.value = aiRepo.statusNotice
            return
        }
        viewModelScope.launch {
            _isRewriting.value = true
            _rewriteResult.value = null
            val result = repo.rewriteText(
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
            _rewriteResult.value = result
            _isRewriting.value = false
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
            runCatching {
                repo.exportDocument(doc, settings)
            }.onSuccess { result ->
                _exportResult.value = result
            }.onFailure { err ->
                _bannerMessage.value = err.localizedMessage ?: "تعذّر إنشاء الملف"
            }
            _isExporting.value = false
        }
    }

    fun clearExportResult() {
        _exportResult.value = null
    }
}
