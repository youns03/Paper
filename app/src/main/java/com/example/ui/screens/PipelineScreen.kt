package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.ErrorOutline
import androidx.compose.material.icons.rounded.RadioButtonUnchecked
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.domain.model.ProjectDocument
import com.example.domain.model.StageId
import com.example.domain.model.StageStatus
import com.example.ui.components.BeforeAfterImageSlider
import com.example.ui.theme.StudioSuccess

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun PipelineScreen(
    strings: AppStrings,
    document: ProjectDocument,
    isProcessing: Boolean,
    onRetryStage: (StageId) -> Unit,
    onCancel: () -> Unit = {},
    onResume: () -> Unit = {},
    onOpenEditor: () -> Unit,
    onOpenCompare: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val allDone = !isProcessing && document.stages.all {
        it.status == StageStatus.COMPLETED || it.status == StageStatus.SKIPPED
    }
    val hasFailed = document.stages.any { it.status == StageStatus.FAILED }
    val canResume = !isProcessing && !allDone && !hasFailed
    val totalPages = document.pages.size.coerceAtLeast(document.metadata.pageCount)
    val completedPages = document.pages.count { it.ocrCompleted }
    val remainingPages = (totalPages - completedPages).coerceAtLeast(0)
    val firstPage = document.pages.firstOrNull()
    val overallProgress = if (document.stages.isEmpty()) 0f
    else document.stages.map { it.progress }.average().toFloat()

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.pipelineTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
                navigationIcon = {
                    IconButton(onClick = onBack) {
                        Icon(Icons.AutoMirrored.Rounded.ArrowBack, contentDescription = strings.cancel)
                    }
                }
            )
        }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding),
            contentAlignment = Alignment.TopCenter
        ) {
            LazyColumn(
                modifier = Modifier
                    .fillMaxSize()
                    .widthIn(max = 720.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.5f)
                    ) {
                        Column(
                            modifier = Modifier.padding(16.dp),
                            verticalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Row(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Text(
                                    text = document.metadata.title.ifBlank { document.metadata.sourceFileName },
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = "${(overallProgress * 100).toInt()}%",
                                    style = MaterialTheme.typography.titleMedium,
                                    color = MaterialTheme.colorScheme.primary
                                )
                            }
                            LinearProgressIndicator(
                                progress = { overallProgress },
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(8.dp)
                            )
                            if (totalPages > 0) {
                                Text(
                                    text = "الصفحات: $completedPages مكتملة • $remainingPages متبقية من $totalPages",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (isProcessing) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    TextButton(
                                        onClick = onCancel,
                                        modifier = Modifier.testTag("pipeline_cancel_button")
                                    ) {
                                        Text("إيقاف مؤقت", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                            } else if (canResume) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.End
                                ) {
                                    Button(
                                        onClick = onResume,
                                        modifier = Modifier.testTag("pipeline_resume_button"),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text("استئناف من آخر صفحة محفوظة")
                                    }
                                }
                            }
                        }
                    }
                }

                items(document.stages, key = { it.id.name }) { stage ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            when (stage.status) {
                                StageStatus.RUNNING -> MaterialTheme.colorScheme.primary
                                StageStatus.FAILED -> MaterialTheme.colorScheme.error
                                else -> MaterialTheme.colorScheme.outlineVariant
                            }
                        )
                    ) {
                        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(12.dp)
                            ) {
                                when (stage.status) {
                                    StageStatus.COMPLETED -> Icon(Icons.Rounded.CheckCircle, contentDescription = null, tint = StudioSuccess, modifier = Modifier.size(22.dp))
                                    StageStatus.RUNNING -> CircularProgressIndicator(modifier = Modifier.size(20.dp), strokeWidth = 2.5.dp)
                                    StageStatus.FAILED -> Icon(Icons.Rounded.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(22.dp))
                                    else -> Icon(Icons.Rounded.RadioButtonUnchecked, contentDescription = null, tint = MaterialTheme.colorScheme.outline, modifier = Modifier.size(22.dp))
                                }
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(strings.stageName(stage.id), style = MaterialTheme.typography.titleSmall)
                                    if (stage.message.isNotBlank()) {
                                        Text(stage.message, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                    }
                                    if (!stage.errorDetail.isNullOrBlank()) {
                                        Text(stage.errorDetail, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                if (stage.durationMs > 0L) {
                                    Text(
                                        text = "${stage.durationMs}ms",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                            if (stage.status == StageStatus.FAILED) {
                                TextButton(onClick = { onRetryStage(stage.id) }) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(strings.retryStage)
                                }
                            }
                        }
                    }
                }

                if (firstPage?.originalImagePath != null && firstPage.enhancedImagePath != null) {
                    item {
                        Text(
                            text = strings.beforeAfterTitle,
                            style = MaterialTheme.typography.titleMedium,
                            modifier = Modifier.padding(top = 8.dp)
                        )
                        BeforeAfterImageSlider(
                            beforePath = firstPage.originalImagePath,
                            afterPath = firstPage.enhancedImagePath,
                            beforeLabel = strings.beforeLabel,
                            afterLabel = strings.afterLabel
                        )
                    }
                }

                if (allDone) {
                    item {
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .padding(top = 6.dp),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            OutlinedButton(
                                onClick = onOpenCompare,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .testTag("pipeline_compare_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Outlined.Compare, contentDescription = null, modifier = Modifier.size(18.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(strings.compare, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                            Button(
                                onClick = onOpenEditor,
                                modifier = Modifier
                                    .weight(1f)
                                    .height(50.dp)
                                    .testTag("pipeline_open_editor_button"),
                                shape = RoundedCornerShape(14.dp)
                            ) {
                                Icon(Icons.Outlined.EditNote, contentDescription = null, modifier = Modifier.size(20.dp))
                                Spacer(Modifier.width(6.dp))
                                Text(strings.openEditor, maxLines = 1, overflow = TextOverflow.Ellipsis)
                            }
                        }
                        Spacer(Modifier.height(24.dp))
                    }
                }
            }
        }
    }
}
