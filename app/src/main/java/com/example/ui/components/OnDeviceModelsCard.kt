package com.example.ui.components

import android.net.Uri
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.OfflinePin
import androidx.compose.material.icons.outlined.Pause
import androidx.compose.material.icons.outlined.PlayArrow
import androidx.compose.material.icons.outlined.Refresh
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Storage
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.ocr.InstalledModelState
import com.example.data.ocr.InstalledModelStatus
import com.example.data.ocr.ModelCatalog
import com.example.data.ocr.ModelFamily
import com.example.data.ocr.ModelInstallSource
import com.example.data.ocr.ModelPackSpec
import com.example.data.ocr.OnDeviceModelSpec
import com.example.data.ocr.StorageSpaceInfo
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning

/**
 * Redesigned unified OCR Model Manager card:
 * - Storage usage & available device free space header
 * - One-tap smart packs (Arabic PP-OCRv5, French/English PP-OCRv5, Tesseract verify, Advanced)
 * - Detailed per-model status with live progress, downloaded/remaining MB, speed, SHA-256 badge,
 *   source badge (downloaded / imported / preinstalled), pause/resume/retry/delete/import controls.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
fun OnDeviceModelsCard(
    statuses: List<InstalledModelStatus>,
    storageBytes: Long,
    spaceInfo: StorageSpaceInfo = StorageSpaceInfo(storageBytes, 0L, 0L),
    onDownload: (OnDeviceModelSpec) -> Unit,
    onDownloadPack: (ModelPackSpec) -> Unit = {},
    onPause: (OnDeviceModelSpec) -> Unit = {},
    onResume: (OnDeviceModelSpec) -> Unit = onDownload,
    onRetry: (OnDeviceModelSpec) -> Unit = onDownload,
    onImportLocal: (OnDeviceModelSpec, Uri) -> Unit,
    onDelete: (OnDeviceModelSpec) -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingImportSpec by remember { mutableStateOf<OnDeviceModelSpec?>(null) }
    var showTesseractSection by remember { mutableStateOf(false) }
    var showAdvancedSection by remember { mutableStateOf(false) }

    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val spec = pendingImportSpec
        pendingImportSpec = null
        if (uri != null && spec != null) {
            onImportLocal(spec, uri)
        }
    }

    val statusById = remember(statuses) { statuses.associateBy { it.spec.id } }
    val ppDetReady = statusById[ModelCatalog.onnxDet.id]?.state == InstalledModelState.INSTALLED
    val ppArReady = ppDetReady &&
        statusById[ModelCatalog.onnxRecArabic.id]?.state == InstalledModelState.INSTALLED &&
        statusById[ModelCatalog.onnxDictArabic.id]?.state == InstalledModelState.INSTALLED
    val ppLatinReady = ppDetReady &&
        statusById[ModelCatalog.onnxRecLatin.id]?.state == InstalledModelState.INSTALLED &&
        statusById[ModelCatalog.onnxDictLatin.id]?.state == InstalledModelState.INSTALLED
    val tessReady = statuses.any {
        (it.spec.family == ModelFamily.TESSERACT_BEST || it.spec.family == ModelFamily.TESSERACT_FAST) &&
            it.state == InstalledModelState.INSTALLED
    }

    Surface(
        modifier = modifier.fillMaxWidth().testTag("on_device_models_card"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            // Header & readiness status
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Icon(
                    imageVector = Icons.Outlined.OfflinePin,
                    contentDescription = null,
                    tint = if (ppArReady || ppLatinReady || tessReady) StudioSuccess else MaterialTheme.colorScheme.primary
                )
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "مدير نماذج OCR المحلية (دون إنترنت)",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = when {
                            (ppArReady || ppLatinReady) && tessReady ->
                                "الوضع المزدوج جاهز: PP-OCRv5 رئيسي + Tesseract للتحقق المزدوج"
                            ppArReady && ppLatinReady ->
                                "PP-OCRv5 جاهز للعربية والفرنسية والإنجليزية محليًا"
                            ppArReady ->
                                "PP-OCRv5 العربي جاهز محليًا دون إنترنت"
                            ppLatinReady ->
                                "PP-OCRv5 اللاتيني (فرنسي/إنجليزي) جاهز محليًا"
                            tessReady ->
                                "Tesseract جاهز — نزّل حزمة PP-OCRv5 لأعلى دقة"
                            else ->
                                "لم تُثبّت نماذج بعد. نزّل الحزمة التي تحتاجها مرة واحدة فقط."
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Storage summary strip
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(10.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.5f)
            ) {
                Row(
                    modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 10.dp),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            Icons.Outlined.Storage,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp),
                            tint = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = "حجم النماذج: ${formatFileSize(storageBytes)}",
                            style = MaterialTheme.typography.labelMedium
                        )
                    }
                    if (spaceInfo.availableBytes > 0L) {
                        Text(
                            text = "المتاح: ${formatFileSize(spaceInfo.availableBytes)}",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (spaceInfo.availableBytes < 100L * 1024 * 1024) {
                                MaterialTheme.colorScheme.error
                            } else {
                                MaterialTheme.colorScheme.onSurfaceVariant
                            }
                        )
                    }
                }
            }

            HorizontalDivider()

            // Smart Packs Section
            Text(
                text = "الحزم الذكية (تنزيل بنقرة واحدة)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            ModelCatalog.packs.forEach { pack ->
                val packSpecs = pack.modelIds.mapNotNull { statusById[it] }
                val allInstalled = packSpecs.isNotEmpty() && packSpecs.all { it.state == InstalledModelState.INSTALLED }
                val anyActive = packSpecs.any {
                    it.state == InstalledModelState.DOWNLOADING ||
                        it.state == InstalledModelState.QUEUED ||
                        it.state == InstalledModelState.VERIFYING
                }
                val totalBytes = packSpecs.sumOf { it.spec.expectedSizeBytes.coerceAtLeast(it.spec.minExpectedBytes) }
                val remainingBytes = packSpecs
                    .filter { it.state != InstalledModelState.INSTALLED }
                    .sumOf { (it.spec.expectedSizeBytes - it.downloadedBytes).coerceAtLeast(0L) }

                Surface(
                    modifier = Modifier.fillMaxWidth().testTag("pack_${pack.id}"),
                    shape = RoundedCornerShape(12.dp),
                    color = if (allInstalled) {
                        StudioSuccess.copy(alpha = 0.08f)
                    } else {
                        MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.28f)
                    },
                    border = BorderStroke(
                        1.dp,
                        if (allInstalled) StudioSuccess.copy(alpha = 0.4f) else MaterialTheme.colorScheme.outlineVariant
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(12.dp),
                        verticalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(pack.titleAr, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                                Text(pack.descriptionAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            }
                            if (pack.badgeAr.isNotBlank()) {
                                Surface(
                                    shape = RoundedCornerShape(50),
                                    color = if (allInstalled) StudioSuccess.copy(alpha = 0.16f) else MaterialTheme.colorScheme.secondaryContainer
                                ) {
                                    Text(
                                        text = if (allInstalled) "مكتملة" else pack.badgeAr,
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (allInstalled) StudioSuccess else MaterialTheme.colorScheme.onSecondaryContainer,
                                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 3.dp)
                                    )
                                }
                            }
                        }
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = if (allInstalled) {
                                    "مثبّتة بالكامل (${formatFileSize(totalBytes)})"
                                } else {
                                    "المطلوب تنزيله: ${formatFileSize(remainingBytes.ifZero { totalBytes })}"
                                },
                                style = MaterialTheme.typography.labelSmall,
                                color = if (allInstalled) StudioSuccess else MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            if (!allInstalled) {
                                Button(
                                    onClick = { onDownloadPack(pack) },
                                    enabled = !anyActive,
                                    modifier = Modifier.testTag("download_pack_${pack.id}")
                                ) {
                                    Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                    Spacer(Modifier.width(4.dp))
                                    Text(
                                        text = if (anyActive) "جارٍ التنزيل…" else "تنزيل الحزمة",
                                        style = MaterialTheme.typography.labelMedium
                                    )
                                }
                            }
                        }
                    }
                }
            }

            HorizontalDivider()

            // Core 5 PP-OCRv5 Models
            Text(
                text = "المكونات الأساسية — PP-OCRv5 ONNX (رسمي Apache-2.0)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            val coreIds = remember { ModelCatalog.corePpOcrV5Models.map { it.id }.toSet() }
            statuses.filter { it.spec.id in coreIds }.forEach { item ->
                ModelStatusRow(
                    item = item,
                    onDownload = { onDownload(item.spec) },
                    onPause = { onPause(item.spec) },
                    onResume = { onResume(item.spec) },
                    onRetry = { onRetry(item.spec) },
                    onImport = {
                        pendingImportSpec = item.spec
                        filePicker.launch(arrayOf("*/*"))
                    },
                    onDelete = { onDelete(item.spec) }
                )
            }

            HorizontalDivider()

            // Collapsible Tesseract Secondary Verification Section
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "نماذج Tesseract للتحقق المزدوج",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { showTesseractSection = !showTesseractSection },
                    modifier = Modifier.testTag("toggle_tesseract_models")
                ) {
                    Text(if (showTesseractSection) "إخفاء" else "عرض")
                }
            }
            if (showTesseractSection) {
                statuses.filter {
                    it.spec.family == ModelFamily.TESSERACT_BEST || it.spec.family == ModelFamily.TESSERACT_FAST
                }.forEach { item ->
                    ModelStatusRow(
                        item = item,
                        onDownload = { onDownload(item.spec) },
                        onPause = { onPause(item.spec) },
                        onResume = { onResume(item.spec) },
                        onRetry = { onRetry(item.spec) },
                        onImport = {
                            pendingImportSpec = item.spec
                            filePicker.launch(arrayOf("*/*"))
                        },
                        onDelete = { onDelete(item.spec) }
                    )
                }
            }

            HorizontalDivider()

            // Collapsible Optional Advanced ONNX Models
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    text = "مكوّنات متقدمة اختيارية (الاتجاه / الجداول / التخطيط)",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    modifier = Modifier.weight(1f)
                )
                OutlinedButton(
                    onClick = { showAdvancedSection = !showAdvancedSection },
                    modifier = Modifier.testTag("toggle_advanced_models")
                ) {
                    Text(if (showAdvancedSection) "إخفاء" else "عرض")
                }
            }
            if (showAdvancedSection) {
                statuses.filter {
                    it.spec.family == ModelFamily.ONNX_ORIENTATION ||
                        it.spec.family == ModelFamily.ONNX_TABLE ||
                        it.spec.family == ModelFamily.ONNX_LAYOUT
                }.forEach { item ->
                    ModelStatusRow(
                        item = item,
                        onDownload = { onDownload(item.spec) },
                        onPause = { onPause(item.spec) },
                        onResume = { onResume(item.spec) },
                        onRetry = { onRetry(item.spec) },
                        onImport = {
                            pendingImportSpec = item.spec
                            filePicker.launch(arrayOf("*/*"))
                        },
                        onDelete = { onDelete(item.spec) }
                    )
                }
            }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun ModelStatusRow(
    item: InstalledModelStatus,
    onDownload: () -> Unit,
    onPause: () -> Unit,
    onResume: () -> Unit,
    onRetry: () -> Unit,
    onImport: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("model_row_${item.spec.id}"),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f),
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant.copy(alpha = 0.5f))
    ) {
        Column(
            modifier = Modifier.padding(12.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.Top
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.spec.titleAr, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text(item.spec.descriptionAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Spacer(Modifier.width(8.dp))
                Column(horizontalAlignment = Alignment.End) {
                    Text(
                        text = when {
                            item.state == InstalledModelState.INSTALLED && item.fileSizeBytes > 0L ->
                                formatFileSize(item.fileSizeBytes)
                            item.spec.expectedSizeBytes > 0L ->
                                formatFileSize(item.spec.expectedSizeBytes)
                            else -> "~${item.spec.approxSizeMb} MB"
                        },
                        style = MaterialTheme.typography.labelMedium,
                        color = MaterialTheme.colorScheme.primary
                    )
                    Text(
                        text = "v${item.spec.version}",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            // Metadata badges (source, SHA-256, license, paired dict)
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(6.dp),
                verticalArrangement = Arrangement.spacedBy(4.dp)
            ) {
                SmallBadge(text = item.spec.license)
                SmallBadge(text = item.spec.fileExtension.uppercase())
                if (item.state == InstalledModelState.INSTALLED && item.source != ModelInstallSource.NONE) {
                    SmallBadge(text = item.source.labelAr, isPositive = true)
                }
                if (item.actualSha256 != null) {
                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(2.dp)) {
                        Icon(Icons.Outlined.Security, contentDescription = null, modifier = Modifier.size(12.dp), tint = StudioSuccess)
                        Text("SHA-256", style = MaterialTheme.typography.labelSmall, color = StudioSuccess)
                    }
                }
                if (item.spec.requiredDictId != null) {
                    SmallBadge(text = "يُربط تلقائيًا بالقاموس")
                }
                if (item.hasUpdateAvailable) {
                    SmallBadge(text = "تحديث متاح", isWarning = true)
                }
            }

            // Progress bar & telemetry while downloading / verifying / paused
            if (item.state == InstalledModelState.DOWNLOADING ||
                item.state == InstalledModelState.VERIFYING ||
                item.state == InstalledModelState.QUEUED ||
                item.state == InstalledModelState.PAUSED
            ) {
                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    if (item.state == InstalledModelState.VERIFYING || item.state == InstalledModelState.QUEUED) {
                        LinearProgressIndicator(modifier = Modifier.fillMaxWidth().height(6.dp))
                    } else {
                        LinearProgressIndicator(
                            progress = { item.progress.coerceIn(0f, 1f) },
                            modifier = Modifier.fillMaxWidth().height(6.dp)
                        )
                    }
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.SpaceBetween
                    ) {
                        val pct = (item.progress * 100f).toInt().coerceIn(0, 100)
                        val stageLabel = when (item.state) {
                            InstalledModelState.QUEUED -> "في قائمة الانتظار…"
                            InstalledModelState.VERIFYING -> "جارٍ التحقق من SHA-256 و ONNX…"
                            InstalledModelState.PAUSED -> "متوقف مؤقتًا ($pct%)"
                            else -> "جارٍ التنزيل $pct%"
                        }
                        Text(stageLabel, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        val sizeDetails = buildString {
                            if (item.downloadedBytes > 0L) append(formatFileSize(item.downloadedBytes))
                            if (item.remainingBytes > 0L) {
                                if (isNotEmpty()) append(" • ")
                                append("المتبقي: ${formatFileSize(item.remainingBytes)}")
                            }
                            if (item.speedBytesPerSec > 0L) {
                                if (isNotEmpty()) append(" • ")
                                append("${formatFileSize(item.speedBytesPerSec)}/ث")
                            }
                        }
                        if (sizeDetails.isNotBlank()) {
                            Text(sizeDetails, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }

            item.errorMessage?.let { err ->
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    Icon(Icons.Outlined.ErrorOutline, contentDescription = null, tint = MaterialTheme.colorScheme.error, modifier = Modifier.size(16.dp))
                    Text(err, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.error)
                }
            }

            // Actions row (all buttons meet 48dp min touch targets)
            FlowRow(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                when (item.state) {
                    InstalledModelState.INSTALLED -> {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp),
                            modifier = Modifier.padding(end = 4.dp)
                        ) {
                            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = StudioSuccess, modifier = Modifier.size(16.dp))
                            Text(
                                text = if (item.isInUse) "مثبّت (قيد الاستخدام)" else "مثبّت وجاهز",
                                style = MaterialTheme.typography.labelSmall,
                                color = StudioSuccess
                            )
                        }
                        if (item.hasUpdateAvailable && item.spec.downloadUrl != null) {
                            Button(onClick = onDownload, modifier = Modifier.testTag("update_${item.spec.id}")) {
                                Text("تحديث")
                            }
                        }
                        OutlinedButton(onClick = onImport, modifier = Modifier.testTag("import_${item.spec.id}")) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("استبدال")
                        }
                        IconButton(
                            onClick = onDelete,
                            enabled = !item.isInUse,
                            modifier = Modifier.testTag("delete_${item.spec.id}")
                        ) {
                            Icon(
                                Icons.Outlined.DeleteOutline,
                                contentDescription = if (item.isInUse) "النموذج قيد الاستخدام" else "حذف النموذج",
                                tint = if (item.isInUse) MaterialTheme.colorScheme.outline else MaterialTheme.colorScheme.error
                            )
                        }
                    }
                    InstalledModelState.DOWNLOADING, InstalledModelState.QUEUED -> {
                        OutlinedButton(onClick = onPause, modifier = Modifier.testTag("pause_${item.spec.id}")) {
                            Icon(Icons.Outlined.Pause, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("إيقاف مؤقت")
                        }
                    }
                    InstalledModelState.VERIFYING -> {
                        Text("يرجى الانتظار…", style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                    }
                    InstalledModelState.PAUSED -> {
                        OutlinedButton(onClick = onImport, modifier = Modifier.testTag("import_${item.spec.id}")) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("استيراد")
                        }
                        Button(onClick = onResume, modifier = Modifier.testTag("resume_${item.spec.id}")) {
                            Icon(Icons.Outlined.PlayArrow, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("استئناف")
                        }
                    }
                    InstalledModelState.FAILED, InstalledModelState.CORRUPTED -> {
                        OutlinedButton(onClick = onImport, modifier = Modifier.testTag("import_${item.spec.id}")) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("استيراد")
                        }
                        if (item.spec.downloadUrl != null) {
                            Button(onClick = onRetry, modifier = Modifier.testTag("retry_${item.spec.id}")) {
                                Icon(Icons.Outlined.Refresh, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("إعادة المحاولة")
                            }
                        }
                    }
                    InstalledModelState.NOT_INSTALLED -> {
                        OutlinedButton(onClick = onImport, modifier = Modifier.testTag("import_${item.spec.id}")) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("استيراد")
                        }
                        if (item.spec.downloadUrl != null) {
                            Button(onClick = onDownload, modifier = Modifier.testTag("download_${item.spec.id}")) {
                                Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Spacer(Modifier.width(4.dp))
                                Text("تنزيل")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun SmallBadge(
    text: String,
    isPositive: Boolean = false,
    isWarning: Boolean = false
) {
    val bg = when {
        isPositive -> StudioSuccess.copy(alpha = 0.14f)
        isWarning -> StudioWarning.copy(alpha = 0.16f)
        else -> MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.7f)
    }
    val fg = when {
        isPositive -> StudioSuccess
        isWarning -> StudioWarning
        else -> MaterialTheme.colorScheme.onSecondaryContainer
    }
    Surface(shape = RoundedCornerShape(6.dp), color = bg) {
        Text(
            text = text,
            style = MaterialTheme.typography.labelSmall,
            color = fg,
            modifier = Modifier.padding(horizontal = 6.dp, vertical = 2.dp)
        )
    }
}

private inline fun Long.ifZero(fallback: () -> Long): Long = if (this > 0L) this else fallback()
