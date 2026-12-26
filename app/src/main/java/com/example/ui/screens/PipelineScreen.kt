package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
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
import androidx.compose.material.icons.outlined.CloudDone
import androidx.compose.material.icons.outlined.CloudOff
import androidx.compose.material.icons.outlined.Compare
import androidx.compose.material.icons.outlined.EditNote
import androidx.compose.material.icons.outlined.Settings
import androidx.compose.material.icons.outlined.SyncProblem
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
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.data.ocr.ExtractionCompletenessValidator
import com.example.domain.model.BlockType
import com.example.domain.model.ProjectDocument
import com.example.domain.model.StageId
import com.example.domain.model.StageStatus
import com.example.ui.components.BeforeAfterImageSlider
import com.example.ui.theme.StudioSuccess

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun PipelineScreen(
    strings: AppStrings,
    document: ProjectDocument,
    isProcessing: Boolean,
    isOnline: Boolean = true,
    isLiveAiConnected: Boolean = true,
    onRetryStage: (StageId) -> Unit,
    onCancel: () -> Unit = {},
    onResume: () -> Unit = {},
    onOpenSettings: () -> Unit = {},
    onOpenEditor: () -> Unit,
    onOpenCompare: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }

    val failedStage = document.stages.firstOrNull { it.status == StageStatus.FAILED }
    val activeStage = document.stages.firstOrNull { it.status == StageStatus.RUNNING }
    val allDone = !isProcessing && failedStage == null && document.stages.all {
        it.status == StageStatus.COMPLETED || it.status == StageStatus.SKIPPED
    }
    val waitingForRetry = isProcessing && !activeStage?.errorDetail.isNullOrBlank()
    val hasFailed = failedStage != null
    val canResume = (!isProcessing && !allDone) || (hasFailed && !waitingForRetry)

    val totalPages = document.pages.size.coerceAtLeast(document.metadata.pageCount)
    val completedPages = document.pages.count { it.ocrCompleted }
    val retryNeededPages = document.pages.count { !it.ocrCompleted && !it.ocrError.isNullOrBlank() }
    val remainingPages = (totalPages - completedPages).coerceAtLeast(0)
    val firstPage = document.pages.firstOrNull()
    val overallProgress = if (document.stages.isEmpty()) 0f
    else document.stages.map { it.progress }.average().toFloat().coerceIn(0f, 1f)

    val latestErrorText = failedStage?.errorDetail ?: activeStage?.errorDetail
    val classifiedError = latestErrorText?.takeIf { it.isNotBlank() }?.let(::classifyLocalError)
    val needsSettingsAction = (classifiedError?.requiresSettings == true) || !isLiveAiConnected
    val completeness = remember(document.pages, document.reconstructionMode) {
        if (document.pages.isEmpty()) null else ExtractionCompletenessValidator.analyze(document)
    }

    val (connLabel, connIcon, connTint) = when {
        !isLiveAiConnected -> Triple("نماذج Tesseract المحلية غير مثبّتة", Icons.Outlined.SyncProblem, MaterialTheme.colorScheme.secondary)
        hasFailed && classifiedError?.requiresSettings == true ->
            Triple("يتطلب تثبيت نموذج OCR محلي", Icons.Outlined.SyncProblem, MaterialTheme.colorScheme.error)
        hasFailed ->
            Triple("توقفت المعالجة المحلية — يمكن المراجعة أو الاستئناف", Icons.Outlined.SyncProblem, MaterialTheme.colorScheme.error)
        else -> Triple("معالجة محلية 100% داخل الهاتف (Tesseract)", Icons.Outlined.CloudDone, StudioSuccess)
    }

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
                        shape = RoundedCornerShape(16.dp),
                        color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.45f)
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
                                val retrySegment = if (retryNeededPages > 0) " • تحتاج إعادة محاولة: $retryNeededPages" else ""
                                Text(
                                    text = "المكتملة: $completedPages • المتبقية: $remainingPages$retrySegment (من $totalPages)",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                Icon(connIcon, contentDescription = null, tint = connTint, modifier = Modifier.size(16.dp))
                                Text(
                                    text = connLabel,
                                    style = MaterialTheme.typography.labelMedium,
                                    color = connTint
                                )
                            }
                            if (activeStage != null && !waitingForRetry) {
                                Text(
                                    text = "المرحلة الحالية: ${strings.stageName(activeStage.id)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                            }
                            if (completedPages > 0 && (hasFailed || waitingForRetry || !isProcessing)) {
                                Text(
                                    text = "البيانات المحفوظة آمنة: لن يُعاد إرسال الصفحات المكتملة ($completedPages).",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioSuccess
                                )
                            }
                            FlowRow(
                                modifier = Modifier.fillMaxWidth(),
                                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                                verticalArrangement = Arrangement.spacedBy(6.dp)
                            ) {
                                if (isProcessing && !hasFailed) {
                                    TextButton(
                                        onClick = onCancel,
                                        modifier = Modifier.testTag("pipeline_cancel_button")
                                    ) {
                                        Text("إيقاف مؤقت", color = MaterialTheme.colorScheme.error)
                                    }
                                }
                                if (needsSettingsAction && (hasFailed || !isLiveAiConnected)) {
                                    OutlinedButton(
                                        onClick = onOpenSettings,
                                        modifier = Modifier.testTag("pipeline_open_settings_button"),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Icon(Icons.Outlined.Settings, contentDescription = null, modifier = Modifier.size(16.dp))
                                        Spacer(Modifier.width(6.dp))
                                        Text("فتح الإعدادات")
                                    }
                                }
                                if (canResume) {
                                    Button(
                                        onClick = onResume,
                                        modifier = Modifier.testTag("pipeline_resume_button"),
                                        shape = RoundedCornerShape(10.dp)
                                    ) {
                                        Text(if (completedPages > 0) "استئناف الصفحات المتبقية فقط" else "استئناف المعالجة")
                                    }
                                }
                            }
                        }
                    }
                }

                if (classifiedError != null && (hasFailed || waitingForRetry)) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(12.dp),
                            color = if (waitingForRetry || classifiedError.isTemporary) {
                                MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.65f)
                            } else {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.65f)
                            }
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(4.dp)
                            ) {
                                Text(
                                    text = when {
                                        waitingForRetry -> "مشكلة مؤقتة — سيعيد التطبيق المحاولة تلقائيًا"
                                        classifiedError.isTemporary -> "مشكلة مؤقتة — يمكن الاستئناف بأمان"
                                        else -> "يتطلب تدخلاً قبل الاستئناف"
                                    },
                                    style = MaterialTheme.typography.titleSmall,
                                    color = if (waitingForRetry || classifiedError.isTemporary) {
                                        MaterialTheme.colorScheme.onSecondaryContainer
                                    } else {
                                        MaterialTheme.colorScheme.onErrorContainer
                                    }
                                )
                                Text(
                                    text = classifiedError.userMessageAr,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurface
                                )
                            }
                        }
                    }
                }

                items(document.stages, key = { it.id.name }) { stage ->
                    val stageWaitingRetry = stage.status == StageStatus.RUNNING && !stage.errorDetail.isNullOrBlank()
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(14.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(
                            1.dp,
                            when {
                                stageWaitingRetry -> MaterialTheme.colorScheme.secondary
                                stage.status == StageStatus.RUNNING -> MaterialTheme.colorScheme.primary
                                stage.status == StageStatus.FAILED -> MaterialTheme.colorScheme.error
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
                                TextButton(
                                    onClick = { onRetryStage(stage.id) },
                                    modifier = Modifier.testTag("pipeline_retry_stage_${stage.id.name}")
                                ) {
                                    Icon(Icons.Rounded.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        if (stage.id == StageId.OCR_LAYOUT && completedPages > 0) {
                                            "استكمال الصفحات المتبقية ($remainingPages)"
                                        } else {
                                            strings.retryStage
                                        }
                                    )
                                }
                            }
                        }
                    }
                }

                document.metrics?.let { metrics ->
                    if (metrics.imageRenderMs > 0L || metrics.imageEnhanceMs > 0L ||
                        metrics.apiRequestsUsed > 0 || metrics.localPagesCount > 0
                    ) {
                        item {
                            Surface(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .testTag("pipeline_metrics_card"),
                                shape = RoundedCornerShape(14.dp),
                                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(
                                    modifier = Modifier.padding(14.dp),
                                    verticalArrangement = Arrangement.spacedBy(8.dp)
                                ) {
                                    Text(
                                        text = "مقاييس الأداء الفعلية",
                                        style = MaterialTheme.typography.titleSmall
                                    )
                                    val totalSec = (metrics.totalDurationMs.takeIf { it > 0L }
                                        ?: document.stages.sumOf { it.durationMs }) / 1000.0
                                    Text(
                                        text = "الزمن الكلي: ${"%.1f".format(totalSec)} ث • " +
                                            "المحرك: ${metrics.engineName.ifBlank { metrics.modelId.ifBlank { "محلي" } }}" +
                                            if (metrics.activeBatchSize > 0) " • الدفعة: ${metrics.activeBatchSize}" else "",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                    FlowRow(
                                        modifier = Modifier.fillMaxWidth(),
                                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                                        verticalArrangement = Arrangement.spacedBy(4.dp)
                                    ) {
                                        Text(
                                            text = "عرض الصفحات: ${formatMetricMs(metrics.imageRenderMs)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            text = "تحسين الصور: ${formatMetricMs(metrics.imageEnhanceMs)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            text = "ترميز الصور: ${formatMetricMs(metrics.imageEncodeMs)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                        Text(
                                            text = "انتظار الخادم: ${formatMetricMs(metrics.backendWaitMs)}",
                                            style = MaterialTheme.typography.bodySmall
                                        )
                                    }
                                    Text(
                                        text = "الطلبات: ${metrics.apiRequestsUsed} • " +
                                            "إعادة المحاولة: ${metrics.retryCount} • " +
                                            "محلي: ${metrics.localPagesCount} / الخادم: ${metrics.backendOcrPagesCount}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }

                if (completeness != null && (allDone || hasFailed || !isProcessing)) {
                    item {
                        Surface(
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("pipeline_completeness_card"),
                            shape = RoundedCornerShape(14.dp),
                            color = if (completeness.isReadyForFullReflow) {
                                MaterialTheme.colorScheme.surface
                            } else {
                                MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.35f)
                            },
                            border = BorderStroke(
                                1.dp,
                                if (completeness.isReadyForFullReflow) StudioSuccess else MaterialTheme.colorScheme.error
                            )
                        ) {
                            Column(
                                modifier = Modifier.padding(14.dp),
                                verticalArrangement = Arrangement.spacedBy(8.dp)
                            ) {
                                Text(
                                    text = "ملخص اكتمال الاستخراج",
                                    style = MaterialTheme.typography.titleSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = if (completeness.isReadyForFullReflow) StudioSuccess else MaterialTheme.colorScheme.error
                                )
                                Text(
                                    text = "الصفحات: ${completeness.totalSourcePages} • رقمي: ${completeness.digitalPages} • " +
                                        "OCR: ${completeness.ocrPages} • هجين: ${completeness.hybridPages} • " +
                                        "فارغ مؤكد: ${completeness.confirmedBlankPages}",
                                    style = MaterialTheme.typography.bodySmall
                                )
                                Text(
                                    text = "الكلمات: ${completeness.totalWords} • الأحرف: ${completeness.totalCharacters} • " +
                                        "جداول: ${completeness.tableCount} (${completeness.tableCellCount} خلية) • " +
                                        "أشكال مقصوصة: ${completeness.croppedFigureCount}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (completeness.reviewNeededBlocks > 0 || completeness.unreadableBlocks > 0) {
                                    Text(
                                        text = "مناطق تحتاج مراجعة: ${completeness.reviewNeededBlocks} • غير مقروءة: ${completeness.unreadableBlocks}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                                if (completeness.blockingReasons.isNotEmpty()) {
                                    completeness.blockingReasons.forEach { reason ->
                                        Text(
                                            text = "• $reason",
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.error
                                        )
                                    }
                                }
                                val preview = remember(document.pages) {
                                    document.pages.asSequence()
                                        .flatMap { it.blocks.asSequence() }
                                        .filter { it.type != BlockType.IMAGE && it.text.isNotBlank() }
                                        .map { it.text.trim() }
                                        .take(3)
                                        .joinToString("\n")
                                        .take(260)
                                }
                                if (preview.isNotBlank()) {
                                    Surface(
                                        modifier = Modifier.fillMaxWidth(),
                                        shape = RoundedCornerShape(10.dp),
                                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
                                    ) {
                                        Text(
                                            text = preview,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 4,
                                            overflow = TextOverflow.Ellipsis,
                                            modifier = Modifier.padding(10.dp)
                                        )
                                    }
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

private data class LocalErrorSummary(
    val userMessageAr: String,
    val isTemporary: Boolean,
    val requiresSettings: Boolean
)

private fun classifyLocalError(raw: String): LocalErrorSummary {
    val normalized = raw.lowercase()
    val requiresSettings = listOf(
        "يلزم تثبيت نماذج",
        "محرك ocr غير جاهز",
        "no ocr engine is available",
        "tessdata"
    ).any { normalized.contains(it) }

    return LocalErrorSummary(
        userMessageAr = raw,
        isTemporary = false,
        requiresSettings = requiresSettings
    )
}

private fun formatMetricMs(ms: Long): String = when {
    ms <= 0L -> "0 ث"
    ms < 1_000L -> "${ms}ms"
    else -> "${"%.1f".format(ms / 1000.0)} ث"
}

