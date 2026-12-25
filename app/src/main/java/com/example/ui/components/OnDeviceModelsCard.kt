package com.example.ui.components

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.CloudDownload
import androidx.compose.material.icons.outlined.DeleteOutline
import androidx.compose.material.icons.outlined.FolderOpen
import androidx.compose.material.icons.outlined.OfflinePin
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
import com.example.data.ocr.ModelFamily
import com.example.data.ocr.OnDeviceModelSpec
import com.example.ui.theme.StudioSuccess
import android.net.Uri

/**
 * Settings card for managing permanent on-device OCR & layout model files
 * (Tesseract tessdata_best/fast + ONNX PaddleOCR PP-OCRv5 / PP-DocLayout-S / SLANet_plus).
 */
@Composable
fun OnDeviceModelsCard(
    statuses: List<InstalledModelStatus>,
    storageBytes: Long,
    onDownload: (OnDeviceModelSpec) -> Unit,
    onImportLocal: (OnDeviceModelSpec, Uri) -> Unit,
    onDelete: (OnDeviceModelSpec) -> Unit,
    modifier: Modifier = Modifier
) {
    var pendingImportSpec by remember { mutableStateOf<OnDeviceModelSpec?>(null) }
    val filePicker = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.OpenDocument()
    ) { uri ->
        val spec = pendingImportSpec
        pendingImportSpec = null
        if (uri != null && spec != null) {
            onImportLocal(spec, uri)
        }
    }

    val tessInstalled = statuses.any {
        (it.spec.family == ModelFamily.TESSERACT_BEST || it.spec.family == ModelFamily.TESSERACT_FAST) &&
            it.state == InstalledModelState.INSTALLED
    }
    val onnxReady = statuses.any {
        it.spec.family == ModelFamily.ONNX_REC_AR && it.state == InstalledModelState.INSTALLED
    }

    Surface(
        modifier = modifier.fillMaxWidth().testTag("on_device_models_card"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(8.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Outlined.OfflinePin,
                        contentDescription = null,
                        tint = if (tessInstalled || onnxReady) StudioSuccess else MaterialTheme.colorScheme.primary
                    )
                    Column {
                        Text(
                            text = "محركات OCR المحلية (دون إنترنت 100%)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            text = when {
                                tessInstalled && onnxReady -> "الوضع المزدوج جاهز: PP-OCRv5 ONNX + Tesseract"
                                onnxReady -> "PP-OCRv5 ONNX جاهز — يُنصح بتنزيل Tesseract للتحقق المزدوج"
                                tessInstalled -> "Tesseract المحلي جاهز — يمكنك استيراد ONNX لرفع الدقة العربية"
                                else -> "لم تُثبّت نماذج بعد. نزّل نماذج Tesseract مرة واحدة للعمل دون إنترنت."
                            },
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
                Text(
                    text = formatFileSize(storageBytes),
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            HorizontalDivider()

            val tesseractModels = statuses.filter {
                it.spec.family == ModelFamily.TESSERACT_BEST || it.spec.family == ModelFamily.TESSERACT_FAST
            }
            val onnxModels = statuses.filter {
                it.spec.family != ModelFamily.TESSERACT_BEST && it.spec.family != ModelFamily.TESSERACT_FAST
            }

            Text(
                text = "Tesseract OCR (تنزيل مرة واحدة عبر HTTPS)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            tesseractModels.forEach { item ->
                ModelStatusRow(
                    item = item,
                    onDownload = { onDownload(item.spec) },
                    onImport = {
                        pendingImportSpec = item.spec
                        filePicker.launch(arrayOf("*/*"))
                    },
                    onDelete = { onDelete(item.spec) }
                )
            }

            HorizontalDivider()

            Text(
                text = "PaddleOCR / PP-Structure عبر ONNX Runtime (استيراد محلي)",
                style = MaterialTheme.typography.titleSmall,
                fontWeight = FontWeight.Bold
            )
            Text(
                text = "يمكنك استيراد ملفات .onnx وقواميس .txt من ذاكرة الهاتف للعمل كمحرك رئيسي وتحقق مزدوج مع Tesseract دون أي خادم.",
                style = MaterialTheme.typography.labelSmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            onnxModels.forEach { item ->
                ModelStatusRow(
                    item = item,
                    onDownload = { onDownload(item.spec) },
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

@Composable
private fun ModelStatusRow(
    item: InstalledModelStatus,
    onDownload: () -> Unit,
    onImport: () -> Unit,
    onDelete: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(10.dp),
        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.35f)
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(item.spec.titleAr, style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.Medium)
                    Text(item.spec.descriptionAr, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(
                    text = if (item.state == InstalledModelState.INSTALLED && item.fileSizeBytes > 0L) {
                        formatFileSize(item.fileSizeBytes)
                    } else {
                        "~${item.spec.approxSizeMb} MB"
                    },
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }

            if (item.state == InstalledModelState.DOWNLOADING) {
                LinearProgressIndicator(
                    progress = { item.progress.coerceIn(0f, 1f) },
                    modifier = Modifier.fillMaxWidth()
                )
            }

            item.errorMessage?.let { err ->
                Text(
                    text = err,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.error
                )
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(8.dp, Alignment.End),
                verticalAlignment = Alignment.CenterVertically
            ) {
                when (item.state) {
                    InstalledModelState.INSTALLED -> {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(4.dp)
                        ) {
                            Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = StudioSuccess, modifier = Modifier.size(16.dp))
                            Text("مثبّت ومحفوظ محليًا", style = MaterialTheme.typography.labelSmall, color = StudioSuccess)
                        }
                        IconButton(onClick = onDelete) {
                            Icon(Icons.Outlined.DeleteOutline, contentDescription = "حذف النموذج", tint = MaterialTheme.colorScheme.error)
                        }
                    }
                    InstalledModelState.DOWNLOADING -> {
                        Text(
                            text = "جارٍ التنزيل ${(item.progress * 100).toInt()}%…",
                            style = MaterialTheme.typography.labelSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                    }
                    else -> {
                        OutlinedButton(onClick = onImport, modifier = Modifier.testTag("import_${item.spec.id}")) {
                            Icon(Icons.Outlined.FolderOpen, contentDescription = null, modifier = Modifier.size(16.dp))
                            Text("استيراد", modifier = Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
                        }
                        if (item.spec.downloadUrl != null) {
                            Button(onClick = onDownload, modifier = Modifier.testTag("download_${item.spec.id}")) {
                                Icon(Icons.Outlined.CloudDownload, contentDescription = null, modifier = Modifier.size(16.dp))
                                Text("تنزيل", modifier = Modifier.padding(start = 4.dp), style = MaterialTheme.typography.labelMedium)
                            }
                        }
                    }
                }
            }
        }
    }
}
