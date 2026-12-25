package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Redo
import androidx.compose.material.icons.automirrored.rounded.Undo
import androidx.compose.material.icons.outlined.Add
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.Delete
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.FindReplace
import androidx.compose.material.icons.outlined.History
import androidx.compose.material.icons.outlined.KeyboardArrowDown
import androidx.compose.material.icons.outlined.KeyboardArrowUp
import androidx.compose.material.icons.outlined.Palette
import androidx.compose.material.icons.outlined.Restore
import androidx.compose.material.icons.outlined.TableChart
import androidx.compose.material.icons.outlined.Tune
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.rounded.Add
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.example.core.i18n.AppStrings
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockType
import com.example.domain.model.DesignTemplate
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentVersion
import com.example.domain.model.ProjectDocument
import com.example.domain.model.QualityIssue
import com.example.domain.model.TableData
import com.example.domain.model.TemplateCatalog
import com.example.domain.model.TemplateId
import com.example.domain.model.TextDirection
import com.example.ui.components.AiPlaceholderNoticeBanner
import com.example.ui.components.BlockVerificationReviewPanel
import com.example.ui.components.ConfidenceBadge
import com.example.ui.components.VerificationStatusPill
import com.example.ui.components.formatTimestamp
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun EditorScreen(
    strings: AppStrings,
    document: ProjectDocument,
    activePageIndex: Int,
    selectedBlockId: String?,
    qualityIssues: List<QualityIssue>,
    versions: List<DocumentVersion>,
    canUndo: Boolean,
    canRedo: Boolean,
    isLiveAiConnected: Boolean,
    onSelectPage: (Int) -> Unit,
    onSelectBlock: (String?) -> Unit,
    onUpdateBlock: (String, (DocumentBlock) -> DocumentBlock) -> Unit,
    onAddBlock: (BlockType) -> Unit,
    onMoveBlock: (String, Int) -> Unit,
    onDeleteBlock: (String) -> Unit,
    onAddPage: () -> Unit,
    onDeletePage: (Int) -> Unit,
    onUndo: () -> Unit,
    onRedo: () -> Unit,
    onFindReplace: (String, String) -> Int,
    onApplyTemplate: (TemplateId) -> Unit,
    onSaveSnapshot: (String) -> Unit,
    onRestoreVersion: (DocumentVersion) -> Unit,
    onOpenAiRewrite: (DocumentBlock) -> Unit,
    onOpenCompare: () -> Unit,
    onOpenExport: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val template = remember(document.templateId) { TemplateCatalog.byId(document.templateId) }
    val page = document.pages.getOrNull(activePageIndex) ?: document.pages.firstOrNull()
    val sortedBlocks = remember(page) { page?.blocks?.sortedBy { it.readingOrder }.orEmpty() }
    val selectedBlock = sortedBlocks.firstOrNull { it.id == selectedBlockId }

    var showAddSheet by remember { mutableStateOf(false) }
    var showFindDialog by remember { mutableStateOf(false) }
    var showInspectorSheet by remember { mutableStateOf(false) }
    var showVersionsSheet by remember { mutableStateOf(false) }
    var showTemplateSheet by remember { mutableStateOf(false) }
    var editingTableBlock by remember { mutableStateOf<DocumentBlock?>(null) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = {
                    Column {
                        Text(
                            text = document.metadata.title.ifBlank { strings.editorTitle },
                            style = MaterialTheme.typography.titleMedium,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${template.localizedName(strings.language)} • ${document.pages.size} ${strings.pages}",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = strings.cancel)
                    }
                },
                actions = {
                    IconButton(onClick = onUndo, enabled = canUndo, modifier = Modifier.testTag("editor_undo_button")) {
                        Icon(Icons.AutoMirrored.Rounded.Undo, contentDescription = strings.undo)
                    }
                    IconButton(onClick = onRedo, enabled = canRedo, modifier = Modifier.testTag("editor_redo_button")) {
                        Icon(Icons.AutoMirrored.Rounded.Redo, contentDescription = strings.redo)
                    }
                    IconButton(onClick = onOpenCompare, modifier = Modifier.testTag("editor_compare_button")) {
                        Icon(Icons.Outlined.Compare, contentDescription = strings.compare)
                    }
                    IconButton(onClick = onOpenExport, modifier = Modifier.testTag("editor_export_button")) {
                        Icon(Icons.Outlined.Download, contentDescription = strings.export)
                    }
                }
            )
        }
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            // Compact scrolling action toolbar
            Surface(
                color = MaterialTheme.colorScheme.surface,
                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .horizontalScroll(rememberScrollState())
                        .padding(horizontal = 10.dp, vertical = 6.dp),
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    ToolbarChip(Icons.Outlined.Add, strings.addBlock) { showAddSheet = true }
                    ToolbarChip(Icons.Outlined.Palette, strings.templateLabel) { showTemplateSheet = true }
                    ToolbarChip(Icons.Outlined.FindReplace, strings.searchReplace) { showFindDialog = true }
                    ToolbarChip(Icons.Outlined.History, strings.versions) { showVersionsSheet = true }
                    if (selectedBlock != null) {
                        ToolbarChip(Icons.Outlined.Tune, strings.inspector) { showInspectorSheet = true }
                        if (selectedBlock.type != BlockType.TABLE) {
                            ToolbarChip(Icons.Outlined.AutoAwesome, strings.aiRewrite) {
                                onOpenAiRewrite(selectedBlock)
                            }
                        }
                    }
                }
            }

            // Pages strip
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f))
                    .padding(horizontal = 12.dp, vertical = 6.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                LazyRow(
                    modifier = Modifier.weight(1f),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    itemsIndexed(document.pages) { idx, _ ->
                        val active = idx == activePageIndex
                        Surface(
                            modifier = Modifier.clickable { onSelectPage(idx) },
                            shape = RoundedCornerShape(10.dp),
                            color = if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, if (active) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Text(
                                text = "${idx + 1}",
                                style = MaterialTheme.typography.labelLarge,
                                color = if (active) MaterialTheme.colorScheme.onPrimary else MaterialTheme.colorScheme.onSurface,
                                modifier = Modifier.padding(horizontal = 14.dp, vertical = 7.dp)
                            )
                        }
                    }
                }
                if (qualityIssues.isNotEmpty()) {
                    Surface(
                        shape = RoundedCornerShape(50),
                        color = MaterialTheme.colorScheme.secondaryContainer
                    ) {
                        Row(
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Rounded.WarningAmber, contentDescription = null, tint = StudioWarning, modifier = Modifier.size(14.dp))
                            Text("${qualityIssues.size}", style = MaterialTheme.typography.labelSmall, color = StudioWarning)
                        }
                    }
                }
                IconButton(onClick = onAddPage) {
                    Icon(Icons.Rounded.Add, contentDescription = strings.pages)
                }
            }

            // Adaptive Workspace (single column on Compact, Canvas + Inspector on Expanded)
            BoxWithConstraints(modifier = Modifier.weight(1f).fillMaxWidth()) {
                val isWide = maxWidth >= 760.dp

                Row(modifier = Modifier.fillMaxSize()) {
                    // Main Document Canvas
                    LazyColumn(
                        modifier = Modifier
                            .weight(1f)
                            .fillMaxHeight()
                            .background(MaterialTheme.colorScheme.background),
                        contentPadding = PaddingValues(16.dp),
                        verticalArrangement = Arrangement.spacedBy(12.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        if (!isLiveAiConnected && document.pages.all { it.blocks.isEmpty() }) {
                            item {
                                AiPlaceholderNoticeBanner(
                                    strings = strings,
                                    modifier = Modifier.widthIn(max = 720.dp)
                                )
                            }
                        }

                        // Paper Card
                        item {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .widthIn(max = 720.dp),
                                shape = RoundedCornerShape(14.dp),
                                color = template.pageBgColor,
                                shadowElevation = 3.dp,
                                border = BorderStroke(1.dp, template.tableBorderColor)
                            ) {
                                Column(modifier = Modifier.fillMaxWidth()) {
                                    if (template.headingAccentBar) {
                                        Row(modifier = Modifier.fillMaxWidth().height(6.dp)) {
                                            Box(Modifier.weight(3f).fillMaxHeight().background(template.primaryColor))
                                            Box(Modifier.weight(1f).fillMaxHeight().background(template.accentColor))
                                        }
                                    }

                                    Column(
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .padding(horizontal = 18.dp, vertical = 20.dp),
                                        verticalArrangement = Arrangement.spacedBy(12.dp)
                                    ) {
                                        if (sortedBlocks.isEmpty()) {
                                            Box(
                                                modifier = Modifier.fillMaxWidth().padding(vertical = 40.dp),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                OutlinedButton(onClick = { showAddSheet = true }) {
                                                    Icon(Icons.Outlined.Add, contentDescription = null)
                                                    Spacer(Modifier.width(6.dp))
                                                    Text(strings.addBlock)
                                                }
                                            }
                                        } else {
                                            sortedBlocks.forEachIndexed { idx, block ->
                                                val isSelected = block.id == selectedBlockId
                                                val hasIssue = qualityIssues.any { it.blockId == block.id }
                                                EditableBlockCard(
                                                    block = block,
                                                    template = template,
                                                    strings = strings,
                                                    isSelected = isSelected,
                                                    hasIssue = hasIssue,
                                                    canMoveUp = idx > 0,
                                                    canMoveDown = idx < sortedBlocks.lastIndex,
                                                    onClick = { onSelectBlock(block.id) },
                                                    onEditTable = { editingTableBlock = block },
                                                    onMoveUp = { onMoveBlock(block.id, -1) },
                                                    onMoveDown = { onMoveBlock(block.id, 1) },
                                                    onAiRewrite = { onOpenAiRewrite(block) },
                                                    onAcceptReviewText = { chosen ->
                                                        onUpdateBlock(block.id) {
                                                            it.copy(text = chosen, isVerified = true)
                                                        }
                                                    },
                                                    onMarkVerified = {
                                                        onUpdateBlock(block.id) {
                                                            it.copy(isVerified = true)
                                                        }
                                                    },
                                                    onInspect = {
                                                        onSelectBlock(block.id)
                                                        if (!isWide) showInspectorSheet = true
                                                    },
                                                    onDelete = { onDeleteBlock(block.id) }
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }

                        if (document.pages.size > 1) {
                            item {
                                TextButton(onClick = { onDeletePage(activePageIndex) }) {
                                    Icon(Icons.Outlined.Delete, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text("${strings.delete} (${strings.pages} ${activePageIndex + 1})", color = MaterialTheme.colorScheme.error)
                                }
                            }
                        }

                        item { Spacer(Modifier.height(32.dp)) }
                    }

                    // Persistent Inspector pane on Expanded screens
                    if (isWide) {
                        HorizontalDivider(modifier = Modifier.width(1.dp).fillMaxHeight())
                        Surface(
                            modifier = Modifier
                                .width(310.dp)
                                .fillMaxHeight(),
                            color = MaterialTheme.colorScheme.surface
                        ) {
                            if (selectedBlock != null) {
                                Column(
                                    modifier = Modifier
                                        .fillMaxSize()
                                        .verticalScroll(rememberScrollState())
                                        .padding(16.dp)
                                ) {
                                    InspectorContent(
                                        strings = strings,
                                        block = selectedBlock,
                                        onUpdate = { fn -> onUpdateBlock(selectedBlock.id, fn) },
                                        onOpenAiRewrite = { onOpenAiRewrite(selectedBlock) },
                                        onEditTable = { editingTableBlock = selectedBlock }
                                    )
                                }
                            } else {
                                Box(Modifier.fillMaxSize().padding(20.dp), contentAlignment = Alignment.Center) {
                                    Text(strings.inspector, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    // Add Block Bottom Sheet
    if (showAddSheet) {
        ModalBottomSheet(onDismissRequest = { showAddSheet = false }) {
            Column(
                modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(strings.addBlock, style = MaterialTheme.typography.titleLarge)
                listOf(
                    BlockType.HEADING_1,
                    BlockType.HEADING_2,
                    BlockType.PARAGRAPH,
                    BlockType.BULLET_LIST,
                    BlockType.NUMBERED_LIST,
                    BlockType.TABLE,
                    BlockType.QUOTE,
                    BlockType.FOOTNOTE
                ).forEach { type ->
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onAddBlock(type)
                                showAddSheet = false
                            },
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
                    ) {
                        Text(
                            text = strings.blockTypeName(type),
                            style = MaterialTheme.typography.titleSmall,
                            modifier = Modifier.padding(horizontal = 16.dp, vertical = 14.dp)
                        )
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Inspector Bottom Sheet (compact screens)
    if (showInspectorSheet && selectedBlock != null) {
        ModalBottomSheet(onDismissRequest = { showInspectorSheet = false }) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp)
            ) {
                InspectorContent(
                    strings = strings,
                    block = selectedBlock,
                    onUpdate = { fn -> onUpdateBlock(selectedBlock.id, fn) },
                    onOpenAiRewrite = {
                        showInspectorSheet = false
                        onOpenAiRewrite(selectedBlock)
                    },
                    onEditTable = {
                        showInspectorSheet = false
                        editingTableBlock = selectedBlock
                    }
                )
                Spacer(Modifier.height(28.dp))
            }
        }
    }

    // Template Switcher Sheet
    if (showTemplateSheet) {
        ModalBottomSheet(onDismissRequest = { showTemplateSheet = false }) {
            Column(
                modifier = Modifier
                    .verticalScroll(rememberScrollState())
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Text(strings.templateLabel, style = MaterialTheme.typography.titleLarge)
                TemplateCatalog.all.forEach { tmpl ->
                    val active = tmpl.id == document.templateId
                    Surface(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clickable {
                                onApplyTemplate(tmpl.id)
                                showTemplateSheet = false
                            },
                        shape = RoundedCornerShape(14.dp),
                        color = tmpl.pageBgColor,
                        border = BorderStroke(if (active) 2.dp else 1.dp, if (active) MaterialTheme.colorScheme.secondary else tmpl.tableBorderColor)
                    ) {
                        Row(
                            modifier = Modifier.padding(14.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Box(Modifier.size(26.dp).clip(RoundedCornerShape(6.dp)).background(tmpl.primaryColor))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(tmpl.localizedName(strings.language), color = tmpl.bodyTextColor, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                Text(if (strings.language.code == "ar") tmpl.subtitleAr else tmpl.subtitleEn, color = tmpl.bodyTextColor.copy(alpha = 0.7f), style = MaterialTheme.typography.labelSmall)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Versions Sheet
    if (showVersionsSheet) {
        var snapshotLabel by remember { mutableStateOf("") }
        ModalBottomSheet(onDismissRequest = { showVersionsSheet = false }) {
            Column(
                modifier = Modifier
                    .padding(horizontal = 20.dp, vertical = 8.dp),
                verticalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                Text(strings.versions, style = MaterialTheme.typography.titleLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                    OutlinedTextField(
                        value = snapshotLabel,
                        onValueChange = { snapshotLabel = it },
                        label = { Text(strings.saveSnapshot) },
                        singleLine = true,
                        modifier = Modifier.weight(1f)
                    )
                    Button(onClick = {
                        onSaveSnapshot(snapshotLabel)
                        snapshotLabel = ""
                    }) {
                        Text(strings.saveSnapshot)
                    }
                }
                versions.forEach { ver ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                    ) {
                        Row(
                            modifier = Modifier.padding(12.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(ver.label, style = MaterialTheme.typography.titleSmall)
                                Text(formatTimestamp(ver.createdAt), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            TextButton(onClick = {
                                onRestoreVersion(ver)
                                showVersionsSheet = false
                            }) {
                                Icon(Icons.Outlined.Restore, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.restoreVersion)
                            }
                        }
                    }
                }
                Spacer(Modifier.height(24.dp))
            }
        }
    }

    // Find & Replace Dialog
    if (showFindDialog) {
        var query by remember { mutableStateOf("") }
        var replacement by remember { mutableStateOf("") }
        var resultMsg by remember { mutableStateOf<String?>(null) }
        AlertDialog(
            onDismissRequest = { showFindDialog = false },
            title = { Text(strings.searchReplace) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text(strings.searchHint) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    OutlinedTextField(
                        value = replacement,
                        onValueChange = { replacement = it },
                        label = { Text(strings.replaceHint) },
                        singleLine = true,
                        modifier = Modifier.fillMaxWidth()
                    )
                    resultMsg?.let { Text(it, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary) }
                }
            },
            confirmButton = {
                TextButton(onClick = {
                    val count = onFindReplace(query, replacement)
                    resultMsg = if (count > 0) "تم استبدال $count موضع" else "لا توجد مطابقات"
                }) {
                    Text(strings.replaceAll)
                }
            },
            dismissButton = {
                TextButton(onClick = { showFindDialog = false }) { Text(strings.cancel) }
            }
        )
    }

    // Table Editor Dialog
    editingTableBlock?.let { tblBlock ->
        TableEditorDialog(
            strings = strings,
            block = tblBlock,
            onDismiss = { editingTableBlock = null },
            onSave = { updatedTitle, updatedTable ->
                onUpdateBlock(tblBlock.id) {
                    it.copy(text = updatedTitle, tableData = updatedTable, isVerified = true)
                }
                editingTableBlock = null
            }
        )
    }
}

@Composable
private fun ToolbarChip(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Surface(
        modifier = Modifier.clickable(onClick = onClick),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.65f)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 8.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(5.dp)
        ) {
            Icon(icon, contentDescription = null, modifier = Modifier.size(16.dp), tint = MaterialTheme.colorScheme.primary)
            Text(label, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.onSurface)
        }
    }
}

@Composable
private fun EditableBlockCard(
    block: DocumentBlock,
    template: DesignTemplate,
    strings: AppStrings,
    isSelected: Boolean,
    hasIssue: Boolean,
    canMoveUp: Boolean,
    canMoveDown: Boolean,
    onClick: () -> Unit,
    onEditTable: () -> Unit,
    onMoveUp: () -> Unit,
    onMoveDown: () -> Unit,
    onAiRewrite: () -> Unit,
    onAcceptReviewText: (String) -> Unit,
    onMarkVerified: () -> Unit,
    onInspect: () -> Unit,
    onDelete: () -> Unit
) {
    val blockDir = when (block.style.direction) {
        TextDirection.RTL -> LayoutDirection.Rtl
        TextDirection.LTR -> LayoutDirection.Ltr
        TextDirection.AUTO -> LocalLayoutDirection.current
    }
    val textAlign = when (block.style.alignment) {
        BlockAlignment.CENTER -> TextAlign.Center
        BlockAlignment.END -> TextAlign.End
        BlockAlignment.JUSTIFY -> TextAlign.Justify
        else -> TextAlign.Start
    }

    Column(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(10.dp))
            .border(
                width = if (isSelected) 1.5.dp else if (hasIssue) 1.dp else 0.dp,
                color = when {
                    isSelected -> MaterialTheme.colorScheme.secondary
                    hasIssue -> StudioWarning
                    else -> Color.Transparent
                },
                shape = RoundedCornerShape(10.dp)
            )
            .background(if (isSelected) template.accentColor.copy(alpha = 0.05f) else Color.Transparent)
            .clickable(onClick = onClick)
            .padding(horizontal = 8.dp, vertical = 6.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp)
    ) {
        CompositionLocalProvider(LocalLayoutDirection provides blockDir) {
            when (block.type) {
                BlockType.TABLE -> {
                    val td = block.tableData
                    if (block.text.isNotBlank()) {
                        Text(
                            text = block.text,
                            fontFamily = template.headingFontFamily,
                            fontWeight = FontWeight.Bold,
                            color = template.primaryColor,
                            fontSize = 13.sp
                        )
                    }
                    if (td != null && td.rows.isNotEmpty()) {
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .border(1.dp, template.tableBorderColor, RoundedCornerShape(6.dp))
                                .clip(RoundedCornerShape(6.dp))
                                .clickable(onClick = onEditTable)
                        ) {
                            val headerDark = android.graphics.Color.luminance(android.graphics.Color.parseColor(template.tableHeaderBgHex)) < 0.45f
                            td.rows.forEachIndexed { rIdx, row ->
                                val isHdr = td.hasHeaderRow && rIdx == 0
                                Row(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .background(
                                            when {
                                                isHdr -> template.tableHeaderBgColor
                                                rIdx % 2 == 0 -> template.tableBorderColor.copy(alpha = 0.25f)
                                                else -> Color.Transparent
                                            }
                                        )
                                ) {
                                    row.forEach { cell ->
                                        Box(
                                            modifier = Modifier
                                                .weight(1f)
                                                .border(0.5.dp, template.tableBorderColor)
                                                .padding(horizontal = 6.dp, vertical = 7.dp),
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text(
                                                text = cell,
                                                fontFamily = if (isHdr) template.headingFontFamily else template.bodyFontFamily,
                                                fontWeight = if (isHdr) FontWeight.Bold else FontWeight.Normal,
                                                color = if (isHdr && headerDark) Color.White else template.bodyTextColor,
                                                fontSize = 11.5.sp,
                                                textAlign = TextAlign.Center
                                            )
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                BlockType.QUOTE -> {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(8.dp))
                            .background(template.accentColor.copy(alpha = 0.1f))
                    ) {
                        Box(Modifier.width(4.dp).height(64.dp).background(template.accentColor))
                        Text(
                            text = "«${block.text}»",
                            fontFamily = template.bodyFontFamily,
                            fontStyle = FontStyle.Italic,
                            fontSize = block.style.fontSizeSp.sp,
                            color = template.primaryColor,
                            textAlign = textAlign,
                            modifier = Modifier.padding(12.dp)
                        )
                    }
                }

                BlockType.HEADING_1 -> {
                    Text(
                        text = block.text,
                        fontFamily = template.headingFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = block.style.fontSizeSp.coerceAtLeast(18f).sp,
                        lineHeight = (block.style.fontSizeSp.coerceAtLeast(18f) * 1.38f).sp,
                        color = template.primaryColor,
                        textAlign = textAlign,
                        modifier = Modifier.fillMaxWidth()
                    )
                    if (template.showDecorativeRule) {
                        Box(Modifier.fillMaxWidth().height(1.5.dp).background(template.accentColor.copy(alpha = 0.7f)))
                    }
                }

                BlockType.HEADING_2 -> {
                    Text(
                        text = block.text,
                        fontFamily = template.headingFontFamily,
                        fontWeight = FontWeight.Bold,
                        fontSize = block.style.fontSizeSp.coerceAtLeast(15f).sp,
                        color = template.primaryColor,
                        textAlign = textAlign,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                BlockType.HEADING_3 -> {
                    Text(
                        text = block.text,
                        fontFamily = template.headingFontFamily,
                        fontWeight = FontWeight.SemiBold,
                        fontSize = block.style.fontSizeSp.coerceAtLeast(13.5f).sp,
                        color = template.accentColor,
                        textAlign = textAlign,
                        modifier = Modifier.fillMaxWidth()
                    )
                }

                BlockType.BULLET_LIST -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.text.lines().filter { it.isNotBlank() }.forEach { line ->
                            Text(
                                text = "• $line",
                                fontFamily = template.bodyFontFamily,
                                fontSize = block.style.fontSizeSp.sp,
                                lineHeight = (block.style.fontSizeSp * 1.55f).sp,
                                color = template.bodyTextColor,
                                textAlign = textAlign
                            )
                        }
                    }
                }

                BlockType.NUMBERED_LIST -> {
                    Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        block.text.lines().filter { it.isNotBlank() }.forEachIndexed { idx, line ->
                            Text(
                                text = "${idx + 1}. $line",
                                fontFamily = template.bodyFontFamily,
                                fontSize = block.style.fontSizeSp.sp,
                                lineHeight = (block.style.fontSizeSp * 1.55f).sp,
                                color = template.bodyTextColor,
                                textAlign = textAlign
                            )
                        }
                    }
                }

                else -> {
                    Text(
                        text = block.text,
                        fontFamily = template.bodyFontFamily,
                        fontSize = block.style.fontSizeSp.sp,
                        lineHeight = (block.style.fontSizeSp * 1.58f).sp,
                        color = if (block.type == BlockType.FOOTNOTE || block.type == BlockType.HEADER || block.type == BlockType.FOOTER) {
                            template.bodyTextColor.copy(alpha = 0.65f)
                        } else template.bodyTextColor,
                        textAlign = textAlign,
                        modifier = Modifier.fillMaxWidth()
                    )
                }
            }
        }

        if (isSelected) {
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(top = 4.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Text(
                        text = strings.blockTypeName(block.type),
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.primary
                    )
                    ConfidenceBadge(block.confidence)
                    VerificationStatusPill(block.verificationStatus, block.engineSource)
                    if (block.isVerified) {
                        Icon(Icons.Outlined.Verified, contentDescription = null, tint = StudioSuccess, modifier = Modifier.size(14.dp))
                    }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    IconButton(onClick = onMoveUp, enabled = canMoveUp) {
                        Icon(Icons.Outlined.KeyboardArrowUp, contentDescription = "Move Up", modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onMoveDown, enabled = canMoveDown) {
                        Icon(Icons.Outlined.KeyboardArrowDown, contentDescription = "Move Down", modifier = Modifier.size(18.dp))
                    }
                    if (block.type == BlockType.TABLE) {
                        IconButton(onClick = onEditTable) {
                            Icon(Icons.Outlined.TableChart, contentDescription = strings.inspector, modifier = Modifier.size(18.dp))
                        }
                    } else {
                        IconButton(onClick = onAiRewrite) {
                            Icon(Icons.Outlined.AutoAwesome, contentDescription = strings.aiRewrite, tint = MaterialTheme.colorScheme.secondary, modifier = Modifier.size(18.dp))
                        }
                    }
                    IconButton(onClick = onInspect) {
                        Icon(Icons.Outlined.Tune, contentDescription = strings.inspector, modifier = Modifier.size(18.dp))
                    }
                    IconButton(onClick = onDelete) {
                        Icon(Icons.Outlined.Delete, contentDescription = strings.delete, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(18.dp))
                    }
                }
            }
            BlockVerificationReviewPanel(
                block = block,
                onAcceptText = onAcceptReviewText,
                onMarkVerified = onMarkVerified,
                modifier = Modifier.padding(top = 6.dp)
            )
        }
    }
}

@Composable
private fun InspectorContent(
    strings: AppStrings,
    block: DocumentBlock,
    onUpdate: ((DocumentBlock) -> DocumentBlock) -> Unit,
    onOpenAiRewrite: () -> Unit,
    onEditTable: () -> Unit
) {
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(
            modifier = Modifier.fillMaxWidth(),
            horizontalArrangement = Arrangement.SpaceBetween,
            verticalAlignment = Alignment.CenterVertically
        ) {
            Text(strings.blockTypeName(block.type), style = MaterialTheme.typography.titleMedium)
            ConfidenceBadge(block.confidence)
        }

        if (block.type == BlockType.TABLE) {
            Button(onClick = onEditTable, modifier = Modifier.fillMaxWidth()) {
                Icon(Icons.Outlined.TableChart, contentDescription = null, modifier = Modifier.size(18.dp))
                Spacer(Modifier.width(6.dp))
                Text("${strings.inspector} — ${strings.blockTypeName(BlockType.TABLE)}")
            }
        } else {
            val editorDir = when (block.style.direction) {
                TextDirection.RTL -> LayoutDirection.Rtl
                TextDirection.LTR -> LayoutDirection.Ltr
                TextDirection.AUTO -> LocalLayoutDirection.current
            }
            CompositionLocalProvider(LocalLayoutDirection provides editorDir) {
                OutlinedTextField(
                    value = block.text,
                    onValueChange = { txt -> onUpdate { it.copy(text = txt) } },
                    label = { Text(strings.editorTitle) },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth().testTag("inspector_text_input")
                )
            }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                OutlinedButton(
                    onClick = onOpenAiRewrite,
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.width(4.dp))
                    Text(strings.aiRewrite, maxLines = 1, overflow = TextOverflow.Ellipsis)
                }
                if (block.originalText.isNotBlank() && block.originalText != block.text) {
                    TextButton(onClick = { onUpdate { it.copy(text = it.originalText) } }) {
                        Text(strings.resetOriginal, maxLines = 1)
                    }
                }
            }
        }

        Text(strings.direction, style = MaterialTheme.typography.labelLarge)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            TextDirection.entries.forEach { d ->
                FilterChip(
                    selected = block.style.direction == d,
                    onClick = { onUpdate { it.copy(style = it.style.copy(direction = d)) } },
                    label = { Text(d.name) }
                )
            }
        }

        Text("${strings.fontSize}: ${block.style.fontSizeSp.toInt()}sp", style = MaterialTheme.typography.labelLarge)
        Slider(
            value = block.style.fontSizeSp,
            onValueChange = { s -> onUpdate { it.copy(style = it.style.copy(fontSizeSp = s)) } },
            valueRange = 10f..26f
        )

        Row(
            modifier = Modifier.fillMaxWidth(),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.SpaceBetween
        ) {
            Text(strings.markVerified, style = MaterialTheme.typography.bodyMedium)
            Switch(
                checked = block.isVerified,
                onCheckedChange = { v -> onUpdate { it.copy(isVerified = v) } }
            )
        }
    }
}

@Composable
private fun TableEditorDialog(
    strings: AppStrings,
    block: DocumentBlock,
    onDismiss: () -> Unit,
    onSave: (String, TableData) -> Unit
) {
    var title by remember { mutableStateOf(block.text) }
    var rows by remember {
        mutableStateOf(
            block.tableData?.rows ?: listOf(listOf("عمود 1", "عمود 2"), listOf("", ""))
        )
    }
    var hasHeader by remember { mutableStateOf(block.tableData?.hasHeaderRow ?: true) }
    var isRtl by remember { mutableStateOf(block.tableData?.isRtl ?: true) }

    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(strings.blockTypeName(BlockType.TABLE)) },
        text = {
            Column(
                modifier = Modifier.verticalScroll(rememberScrollState()),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                OutlinedTextField(
                    value = title,
                    onValueChange = { title = it },
                    label = { Text("عنوان الجدول") },
                    singleLine = true,
                    modifier = Modifier.fillMaxWidth()
                )
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = hasHeader, onClick = { hasHeader = !hasHeader }, label = { Text("Header") })
                    FilterChip(selected = isRtl, onClick = { isRtl = !isRtl }, label = { Text(if (isRtl) "RTL" else "LTR") })
                }
                Row(
                    modifier = Modifier.horizontalScroll(rememberScrollState()),
                    horizontalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    OutlinedButton(onClick = {
                        val cols = rows.firstOrNull()?.size ?: 2
                        rows = rows + listOf(List(cols) { "" })
                    }) { Text("+ ${strings.addRow}", maxLines = 1) }
                    OutlinedButton(onClick = {
                        rows = rows.map { it + "" }
                    }) { Text("+ ${strings.addCol}", maxLines = 1) }
                    if (rows.size > 1) {
                        TextButton(onClick = { rows = rows.dropLast(1) }) { Text(strings.removeRow) }
                    }
                    if ((rows.firstOrNull()?.size ?: 0) > 1) {
                        TextButton(onClick = { rows = rows.map { it.dropLast(1) } }) { Text(strings.removeCol) }
                    }
                }
                rows.forEachIndexed { rIdx, row ->
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        row.forEachIndexed { cIdx, value ->
                            OutlinedTextField(
                                value = value,
                                onValueChange = { newVal ->
                                    rows = rows.mapIndexed { ri, r ->
                                        if (ri == rIdx) r.mapIndexed { ci, cell -> if (ci == cIdx) newVal else cell } else r
                                    }
                                },
                                singleLine = true,
                                modifier = Modifier.weight(1f)
                            )
                        }
                    }
                }
            }
        },
        confirmButton = {
            Button(onClick = { onSave(title, TableData(rows = rows, hasHeaderRow = hasHeader, isRtl = isRtl)) }) {
                Text(strings.confirm)
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text(strings.cancel) }
        }
    )
}
