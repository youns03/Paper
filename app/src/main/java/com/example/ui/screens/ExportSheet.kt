package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Download
import androidx.compose.material.icons.outlined.SaveAlt
import androidx.compose.material.icons.outlined.Share
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportPageSize
import com.example.domain.model.ExportQuality
import com.example.domain.model.ExportResult
import com.example.domain.model.ExportSettings
import com.example.domain.model.TemplateId
import com.example.ui.components.formatFileSize
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioSuccessContainer

import androidx.compose.material.icons.outlined.ErrorOutline
import com.example.domain.model.ReconstructionMode

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ExportSheet(
    strings: AppStrings,
    defaultTemplateId: TemplateId,
    defaultReconstructionMode: ReconstructionMode = ReconstructionMode.FULL_TEXT_REFLOW,
    exportResult: ExportResult?,
    exportError: String? = null,
    isExporting: Boolean,
    onExport: (ExportSettings) -> Unit,
    onShare: (ExportResult) -> Unit,
    onSaveToDevice: (ExportResult) -> Unit,
    onDismiss: () -> Unit
) {
    var format by remember { mutableStateOf(ExportFormat.PDF) }
    var pageSize by remember { mutableStateOf(ExportPageSize.A4) }
    var quality by remember { mutableStateOf(ExportQuality.STANDARD) }
    var headersFooters by remember { mutableStateOf(true) }
    var pageNumbers by remember { mutableStateOf(true) }
    var includeImages by remember { mutableStateOf(true) }
    var pdfMode by remember(defaultReconstructionMode) {
        mutableStateOf(
            if (defaultReconstructionMode == ReconstructionMode.PRESERVE_ORIGINAL) {
                ReconstructionMode.PRESERVE_ORIGINAL
            } else {
                ReconstructionMode.FULL_TEXT_REFLOW
            }
        )
    }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Text(strings.exportTitle, style = MaterialTheme.typography.titleLarge)

            Text(strings.exportFormatLabel, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
            ExportFormat.entries.forEach { f ->
                val selected = f == format
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { format = f },
                    shape = RoundedCornerShape(12.dp),
                    color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                    else MaterialTheme.colorScheme.surface,
                    border = BorderStroke(if (selected) 1.5.dp else 1.dp, if (selected) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        RadioButton(selected = selected, onClick = { format = f })
                        Column {
                            Text(f.name, style = MaterialTheme.typography.titleSmall)
                            Text(strings.exportFormatDesc(f), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            if (format == ExportFormat.PDF || format == ExportFormat.DOCX) {
                Text(strings.pageSizeLabel, style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportPageSize.entries.forEach { ps ->
                        FilterChip(selected = pageSize == ps, onClick = { pageSize = ps }, label = { Text(ps.label) })
                    }
                }
            }

            if (format == ExportFormat.PDF) {
                Text("وضع بناء PDF العربي", style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(
                        selected = pdfMode == ReconstructionMode.FULL_TEXT_REFLOW,
                        onClick = { pdfMode = ReconstructionMode.FULL_TEXT_REFLOW },
                        label = { Text("إعادة بناء نصية منظّمة") },
                        modifier = Modifier.testTag("export_mode_reflow")
                    )
                    FilterChip(
                        selected = pdfMode == ReconstructionMode.PRESERVE_ORIGINAL,
                        onClick = { pdfMode = ReconstructionMode.PRESERVE_ORIGINAL },
                        label = { Text("الحفاظ على الصورة + نص مخفي") },
                        modifier = Modifier.testTag("export_mode_overlay")
                    )
                }
                Text(strings.qualityLabel, style = MaterialTheme.typography.labelLarge)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    ExportQuality.entries.forEach { q ->
                        FilterChip(selected = quality == q, onClick = { quality = q }, label = { Text(q.name) })
                    }
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.headersFooters, style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = headersFooters, onCheckedChange = { headersFooters = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.pageNumbers, style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = pageNumbers, onCheckedChange = { pageNumbers = it })
                }
                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalAlignment = Alignment.CenterVertically) {
                    Text(strings.includeImages, style = MaterialTheme.typography.bodyMedium)
                    Switch(checked = includeImages, onCheckedChange = { includeImages = it })
                }
            }

            Button(
                onClick = {
                    onExport(
                        ExportSettings(
                            format = format,
                            pageSize = pageSize,
                            quality = quality,
                            templateId = defaultTemplateId,
                            includeHeadersFooters = headersFooters,
                            includePageNumbers = pageNumbers,
                            includeImages = includeImages,
                            exportModeOverride = if (format == ExportFormat.PDF) pdfMode else null
                        )
                    )
                },
                enabled = !isExporting,
                modifier = Modifier
                    .fillMaxWidth()
                    .height(50.dp)
                    .testTag("export_generate_button"),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (isExporting) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Icon(Icons.Outlined.Download, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.exportNow)
                }
            }

            if (!exportError.isNullOrBlank()) {
                Surface(
                    modifier = Modifier.fillMaxWidth().testTag("export_error_card"),
                    shape = RoundedCornerShape(14.dp),
                    color = MaterialTheme.colorScheme.errorContainer
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error)
                            Text("توقّف التصدير لحماية سلامة الملف", style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.onErrorContainer)
                        }
                        Text(
                            text = exportError,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onErrorContainer
                        )
                        OutlinedButton(
                            onClick = {
                                onExport(
                                    ExportSettings(
                                        format = format,
                                        pageSize = pageSize,
                                        quality = quality,
                                        templateId = defaultTemplateId,
                                        includeHeadersFooters = headersFooters,
                                        includePageNumbers = pageNumbers,
                                        includeImages = includeImages,
                                        exportModeOverride = if (format == ExportFormat.PDF) pdfMode else null
                                    )
                                )
                            },
                            enabled = !isExporting,
                            modifier = Modifier.fillMaxWidth().testTag("export_retry_button")
                        ) {
                            Text("إعادة المحاولة دون إعادة OCR")
                        }
                    }
                }
            }

            exportResult?.let { res ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(14.dp),
                    color = StudioSuccessContainer
                ) {
                    Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = StudioSuccess)
                            Text(strings.exportReady, style = MaterialTheme.typography.titleSmall, color = StudioSuccess)
                        }
                        Text(
                            text = "${res.fileName} • ${formatFileSize(res.sizeBytes)} • ${res.pageCount} ${strings.pages}",
                            style = MaterialTheme.typography.bodySmall,
                            color = StudioSuccess
                        )
                        res.verification?.let { ver ->
                            val covPct = (ver.coverageRatio * 100).toInt().coerceIn(0, 150)
                            val verColor = if (ver.passed) StudioSuccess else MaterialTheme.colorScheme.error
                            val arNote = if (ver.expectedArabicCharCount > 0) {
                                " • حروف عربية ${ver.arabicCharCount}/${ver.expectedArabicCharCount}"
                            } else ""
                            Text(
                                text = if (ver.passed) {
                                    "تم التحقق بعد التصدير: ${ver.outputPageCount} صفحة • تغطية $covPct%$arNote"
                                } else {
                                    "تحذير تحقق بعد التصدير: تغطية النص $covPct%$arNote"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = verColor
                            )
                            if (ver.engineUsed.isNotBlank()) {
                                Text(
                                    text = "محرك التصدير: ${ver.engineUsed}",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = verColor.copy(alpha = 0.85f)
                                )
                            }
                            ver.warnings.forEach { warn ->
                                Text(
                                    text = "• $warn",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = MaterialTheme.colorScheme.error
                                )
                            }
                        }
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            OutlinedButton(
                                onClick = { onSaveToDevice(res) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.SaveAlt, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.saveToDevice, maxLines = 1)
                            }
                            Button(
                                onClick = { onShare(res) },
                                modifier = Modifier.weight(1f)
                            ) {
                                Icon(Icons.Outlined.Share, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text(strings.shareFile, maxLines = 1)
                            }
                        }
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
