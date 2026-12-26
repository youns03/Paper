package com.example

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.core.content.ContextCompat
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.FolderCopy
import androidx.compose.material.icons.outlined.Home
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.rounded.FolderCopy
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Palette
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.UploadFile
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import com.example.core.i18n.stringsFor
import com.example.domain.model.DocumentBlock
import com.example.domain.model.ExportResult
import com.example.domain.model.ThemePreference
import com.example.ui.screens.AiRewriteSheet
import com.example.ui.screens.ComparisonScreen
import com.example.ui.screens.EditorScreen
import com.example.ui.screens.ExportSheet
import com.example.ui.screens.HomeScreen
import com.example.ui.screens.ImportConfigScreen
import com.example.ui.screens.PipelineScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.TemplatesGalleryScreen
import com.example.ui.state.AppScreen
import com.example.ui.state.WaraqViewModel
import com.example.ui.theme.WaraqTheme
import java.io.File
import java.io.FileInputStream

import com.example.data.worker.DocumentProcessingWorker
import kotlinx.coroutines.flow.MutableStateFlow

class MainActivity : ComponentActivity() {
    private val pendingOpenProjectId = MutableStateFlow<String?>(null)

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        handleNotificationIntent(intent)
        enableEdgeToEdge()
        setContent {
            val openId by pendingOpenProjectId.collectAsStateWithLifecycle()
            WaraqStudioApp(
                pendingOpenProjectId = openId,
                onConsumedOpenProjectId = { pendingOpenProjectId.value = null }
            )
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleNotificationIntent(intent)
    }

    private fun handleNotificationIntent(intent: Intent?) {
        val projectId = intent?.getStringExtra(DocumentProcessingWorker.EXTRA_OPEN_PROJECT_ID)
        if (!projectId.isNullOrBlank()) {
            pendingOpenProjectId.value = projectId
            intent.removeExtra(DocumentProcessingWorker.EXTRA_OPEN_PROJECT_ID)
        }
    }
}

@Composable
private fun WaraqStudioApp(
    pendingOpenProjectId: String? = null,
    onConsumedOpenProjectId: () -> Unit = {},
    vm: WaraqViewModel = viewModel()
) {
    val context = LocalContext.current
    val prefs by vm.userPrefs.collectAsStateWithLifecycle()
    val projects by vm.projects.collectAsStateWithLifecycle()
    val screen by vm.screen.collectAsStateWithLifecycle()
    val pendingImport by vm.pendingImport.collectAsStateWithLifecycle()
    val activeDoc by vm.activeDocument.collectAsStateWithLifecycle()
    val activePageIndex by vm.activePageIndex.collectAsStateWithLifecycle()
    val selectedBlockId by vm.selectedBlockId.collectAsStateWithLifecycle()
    val qualityIssues by vm.qualityIssues.collectAsStateWithLifecycle()
    val versions by vm.versions.collectAsStateWithLifecycle()
    val isProcessing by vm.isProcessing.collectAsStateWithLifecycle()
    val canUndo by vm.canUndo.collectAsStateWithLifecycle()
    val canRedo by vm.canRedo.collectAsStateWithLifecycle()
    val rewriteResult by vm.rewriteResult.collectAsStateWithLifecycle()
    val isRewriting by vm.isRewriting.collectAsStateWithLifecycle()
    val exportResult by vm.exportResult.collectAsStateWithLifecycle()
    val exportError by vm.exportError.collectAsStateWithLifecycle()
    val isExporting by vm.isExporting.collectAsStateWithLifecycle()
    val benchmarkResults by vm.benchmarkResults.collectAsStateWithLifecycle()
    val isBenchmarking by vm.isBenchmarking.collectAsStateWithLifecycle()
    val benchmarkProgress by vm.benchmarkProgress.collectAsStateWithLifecycle()
    val bannerMessage by vm.bannerMessage.collectAsStateWithLifecycle()
    val storageUsageBytes by vm.storageUsageBytes.collectAsStateWithLifecycle()
    val modelStatuses by vm.modelStatuses.collectAsStateWithLifecycle()
    val modelStorageBytes by vm.modelStorageBytes.collectAsStateWithLifecycle()
    val modelSpaceInfo by vm.modelSpaceInfo.collectAsStateWithLifecycle()
    val isOnline by vm.isOnline.collectAsStateWithLifecycle()

    val strings = remember(prefs.language) { stringsFor(prefs.language) }
    val layoutDir = if (prefs.language.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr
    val isDark = when (prefs.theme) {
        ThemePreference.SYSTEM -> isSystemInDarkTheme()
        ThemePreference.LIGHT -> false
        ThemePreference.DARK -> true
    }

    var rewriteTarget by remember { mutableStateOf<DocumentBlock?>(null) }
    var showExportSheet by remember { mutableStateOf(false) }
    var fileToSave by remember { mutableStateOf<ExportResult?>(null) }
    val snackbarHostState = remember { SnackbarHostState() }

    LaunchedEffect(pendingOpenProjectId) {
        pendingOpenProjectId?.let { id ->
            vm.openProjectFromNotification(id)
            onConsumedOpenProjectId()
        }
    }

    LaunchedEffect(bannerMessage) {
        bannerMessage?.let {
            snackbarHostState.showSnackbar(it)
            vm.clearBanner()
        }
    }

    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.RequestPermission()
    ) {
        // Processing continues safely in the background regardless of whether notifications are allowed.
        vm.startPipeline()
    }

    val startPipelineWithNotificationPermission: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(
                context,
                Manifest.permission.POST_NOTIFICATIONS
            ) != PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            vm.startPipeline()
        }
    }

    val pdfPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        uri?.let { vm.onPdfPicked(it) }
    }

    val imagesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) { uris ->
        if (uris.isNotEmpty()) vm.onImagesPicked(uris)
    }

    val saveDocLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("*/*")
    ) { destUri ->
        val src = fileToSave
        if (destUri != null && src != null) {
            runCatching {
                context.contentResolver.openOutputStream(destUri)?.use { out ->
                    FileInputStream(File(src.filePath)).use { input -> input.copyTo(out) }
                }
            }
            fileToSave = null
        }
    }

    fun shareExport(result: ExportResult) {
        runCatching {
            val file = File(result.filePath)
            val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", file)
            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                type = result.format.mimeType
                putExtra(Intent.EXTRA_STREAM, uri)
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            }
            context.startActivity(Intent.createChooser(sendIntent, strings.shareFile))
        }
    }

    val isTopLevel = screen == AppScreen.Home || screen == AppScreen.Projects ||
        screen == AppScreen.Templates || screen == AppScreen.Settings

    CompositionLocalProvider(LocalLayoutDirection provides layoutDir) {
        WaraqTheme(darkTheme = isDark) {
            BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
                val useRail = maxWidth >= 760.dp

                val navItems = listOf(
                    Triple(AppScreen.Home, strings.navHome, Icons.Rounded.Home to Icons.Outlined.Home),
                    Triple(AppScreen.Projects, strings.navProjects, Icons.Rounded.FolderCopy to Icons.Outlined.FolderCopy),
                    Triple(AppScreen.Templates, strings.navTemplates, Icons.Rounded.Palette to Icons.Outlined.Palette),
                    Triple(AppScreen.Settings, strings.navSettings, Icons.Rounded.Settings to Icons.Outlined.Settings)
                )

                when (screen) {
                    AppScreen.ImportConfig -> {
                        val pending = pendingImport
                        if (pending != null) {
                            ImportConfigScreen(
                                strings = strings,
                                pending = pending,
                                isLiveAiConnected = vm.isLiveAiConnected,
                                onUpdate = vm::updatePendingImport,
                                onStart = startPipelineWithNotificationPermission,
                                onBack = { vm.navigateBack() }
                            )
                        }
                    }

                    AppScreen.Pipeline -> {
                        val doc = activeDoc
                        if (doc != null) {
                            PipelineScreen(
                                strings = strings,
                                document = doc,
                                isProcessing = isProcessing,
                                isOnline = isOnline,
                                isLiveAiConnected = vm.isLiveAiConnected,
                                onRetryStage = vm::retryPipelineFrom,
                                onCancel = vm::cancelProcessing,
                                onResume = vm::resumeProcessing,
                                onOpenSettings = { vm.navigateTo(AppScreen.Settings) },
                                onOpenEditor = { vm.navigateTo(AppScreen.Editor) },
                                onOpenCompare = { vm.navigateTo(AppScreen.Compare) },
                                onBack = { vm.navigateTo(AppScreen.Home, clearStack = true) }
                            )
                        }
                    }

                    AppScreen.Editor -> {
                        val doc = activeDoc
                        if (doc != null) {
                            EditorScreen(
                                strings = strings,
                                document = doc,
                                activePageIndex = activePageIndex,
                                selectedBlockId = selectedBlockId,
                                qualityIssues = qualityIssues,
                                versions = versions,
                                canUndo = canUndo,
                                canRedo = canRedo,
                                isLiveAiConnected = vm.isLiveAiConnected,
                                onSelectPage = vm::setActivePage,
                                onSelectBlock = vm::selectBlock,
                                onUpdateBlock = vm::updateBlock,
                                onAddBlock = vm::addBlock,
                                onMoveBlock = vm::moveBlock,
                                onDeleteBlock = vm::deleteBlock,
                                onAddPage = vm::addBlankPage,
                                onDeletePage = vm::deletePage,
                                onUndo = vm::undo,
                                onRedo = vm::redo,
                                onFindReplace = vm::findAndReplace,
                                onApplyTemplate = vm::applyTemplate,
                                onSaveSnapshot = vm::saveSnapshot,
                                onRestoreVersion = vm::restoreVersion,
                                onOpenAiRewrite = { b ->
                                    vm.clearRewriteResult()
                                    rewriteTarget = b
                                },
                                onOpenCompare = { vm.navigateTo(AppScreen.Compare) },
                                onOpenExport = {
                                    vm.clearExportResult()
                                    showExportSheet = true
                                },
                                onBack = { vm.navigateTo(AppScreen.Home, clearStack = true) }
                            )
                        }
                    }

                    AppScreen.Compare -> {
                        val doc = activeDoc
                        if (doc != null) {
                            ComparisonScreen(
                                strings = strings,
                                document = doc,
                                activePageIndex = activePageIndex,
                                onSelectPage = vm::setActivePage,
                                onReprocessPage = vm::reprocessSinglePage,
                                onBack = { vm.navigateBack() }
                            )
                        }
                    }

                    else -> {
                        Scaffold(
                            snackbarHost = { SnackbarHost(snackbarHostState) },
                            floatingActionButton = {
                                if (isTopLevel && (screen == AppScreen.Home || screen == AppScreen.Projects)) {
                                    FloatingActionButton(
                                        onClick = { pdfPicker.launch(arrayOf("application/pdf")) },
                                        containerColor = MaterialTheme.colorScheme.primary,
                                        contentColor = MaterialTheme.colorScheme.onPrimary,
                                        modifier = Modifier.testTag("fab_import_pdf")
                                    ) {
                                        Icon(Icons.Rounded.UploadFile, contentDescription = strings.importPdf)
                                    }
                                }
                            },
                            bottomBar = {
                                if (!useRail) {
                                    NavigationBar {
                                        navItems.forEach { (dest, label, icons) ->
                                            val selected = screen == dest
                                            NavigationBarItem(
                                                selected = selected,
                                                onClick = { vm.navigateTo(dest, clearStack = true) },
                                                icon = { Icon(if (selected) icons.first else icons.second, contentDescription = label) },
                                                label = { Text(label, maxLines = 1) }
                                            )
                                        }
                                    }
                                }
                            }
                        ) { innerPadding ->
                            Row(
                                modifier = Modifier
                                    .fillMaxSize()
                                    .padding(innerPadding)
                            ) {
                                if (useRail) {
                                    NavigationRail {
                                        navItems.forEach { (dest, label, icons) ->
                                            val selected = screen == dest
                                            NavigationRailItem(
                                                selected = selected,
                                                onClick = { vm.navigateTo(dest, clearStack = true) },
                                                icon = { Icon(if (selected) icons.first else icons.second, contentDescription = label) },
                                                label = { Text(label, maxLines = 1) }
                                            )
                                        }
                                    }
                                }

                                Box(modifier = Modifier.weight(1f).fillMaxSize()) {
                                    when (screen) {
                                        AppScreen.Home -> HomeScreen(
                                            strings = strings,
                                            projects = projects,
                                            isLiveAiConnected = vm.isLiveAiConnected,
                                            showHero = true,
                                            onImportPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                                            onImportImages = { imagesPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp")) },
                                            onTrySample = { vm.launchSampleArabicProject() },
                                            onOpenProject = { vm.openProject(it, AppScreen.Editor) },
                                            onOpenPipeline = { vm.openProject(it, AppScreen.Pipeline) },
                                            onCompareProject = { vm.openProject(it, AppScreen.Compare) },
                                            onRenameProject = vm::renameProject,
                                            onDuplicateProject = vm::duplicateProject,
                                            onDeleteProject = vm::deleteProject
                                        )

                                        AppScreen.Projects -> HomeScreen(
                                            strings = strings,
                                            projects = projects,
                                            isLiveAiConnected = vm.isLiveAiConnected,
                                            showHero = false,
                                            onImportPdf = { pdfPicker.launch(arrayOf("application/pdf")) },
                                            onImportImages = { imagesPicker.launch(arrayOf("image/png", "image/jpeg", "image/webp")) },
                                            onTrySample = { vm.launchSampleArabicProject() },
                                            onOpenProject = { vm.openProject(it, AppScreen.Editor) },
                                            onOpenPipeline = { vm.openProject(it, AppScreen.Pipeline) },
                                            onCompareProject = { vm.openProject(it, AppScreen.Compare) },
                                            onRenameProject = vm::renameProject,
                                            onDuplicateProject = vm::duplicateProject,
                                            onDeleteProject = vm::deleteProject,
                                            onOpenModelManager = vm::openModelManager
                                        )

                                        AppScreen.Templates -> TemplatesGalleryScreen(
                                            strings = strings,
                                            defaultTemplateId = prefs.defaultTemplate,
                                            onSelectDefaultTemplate = { vm.setDefaultTemplate(it) }
                                        )

                                        AppScreen.Settings -> SettingsScreen(
                                            strings = strings,
                                            prefs = prefs,
                                            isLiveAiConnected = vm.isLiveAiConnected,
                                            storageUsageBytes = storageUsageBytes,
                                            onLanguageChange = vm::setLanguage,
                                            onThemeChange = vm::setTheme,
                                            onDefaultModeChange = vm::setDefaultMode,
                                            onClearExportCache = vm::clearExportCache,
                                            modelStatuses = modelStatuses,
                                            modelStorageBytes = modelStorageBytes,
                                            modelSpaceInfo = modelSpaceInfo,
                                            onDownloadModel = vm::downloadOnDeviceModel,
                                            onDownloadPack = vm::downloadModelPack,
                                            onPauseModel = vm::pauseOnDeviceModel,
                                            onResumeModel = vm::resumeOnDeviceModel,
                                            onRetryModel = vm::retryOnDeviceModel,
                                            onImportModel = vm::importOnDeviceModel,
                                            onDeleteModel = vm::deleteOnDeviceModel,
                                            benchmarkResults = benchmarkResults,
                                            isBenchmarking = isBenchmarking,
                                            benchmarkProgress = benchmarkProgress,
                                            onRunBenchmark = vm::runOcrBenchmark
                                        )

                                        else -> Unit
                                    }
                                }
                            }
                        }
                    }
                }

                rewriteTarget?.let { targetBlock ->
                    AiRewriteSheet(
                        strings = strings,
                        block = targetBlock,
                        result = rewriteResult,
                        isLoading = isRewriting,
                        isLiveAiConnected = vm.isLiveAiConnected,
                        onGenerate = { mode, srcLang, tgtLang, audience, formality, terms ->
                            vm.runAiRewrite(targetBlock.text, mode, srcLang, tgtLang, audience, formality, terms)
                        },
                        onAccept = { accepted ->
                            vm.updateBlock(targetBlock.id) { it.copy(text = accepted) }
                            rewriteTarget = null
                            vm.clearRewriteResult()
                        },
                        onDismiss = {
                            rewriteTarget = null
                            vm.clearRewriteResult()
                        }
                    )
                }

                if (showExportSheet) {
                    ExportSheet(
                        strings = strings,
                        defaultTemplateId = activeDoc?.templateId ?: prefs.defaultTemplate,
                        defaultReconstructionMode = activeDoc?.reconstructionMode ?: prefs.defaultMode,
                        exportResult = exportResult,
                        exportError = exportError,
                        isExporting = isExporting,
                        onExport = vm::runExport,
                        onShare = { shareExport(it) },
                        onSaveToDevice = { res ->
                            fileToSave = res
                            saveDocLauncher.launch(res.fileName)
                        },
                        onDismiss = { showExportSheet = false }
                    )
                }
            }
        }
    }
}
