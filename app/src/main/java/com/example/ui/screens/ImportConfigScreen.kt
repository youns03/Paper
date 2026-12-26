package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.outlined.Lock
import androidx.compose.material.icons.outlined.PictureAsPdf
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material3.Button
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.domain.model.ExtractionMode
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TemplateCatalog
import com.example.ui.components.AiPlaceholderNoticeBanner
import com.example.ui.components.formatFileSize
import com.example.ui.state.PendingImport
import kotlin.math.roundToInt

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun ImportConfigScreen(
    strings: AppStrings,
    pending: PendingImport,
    isLiveAiConnected: Boolean,
    onUpdate: ((PendingImport) -> PendingImport) -> Unit,
    onStart: () -> Unit,
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    val insp = pending.inspection
    val canStart = !insp.isCorrupted && !insp.isEncrypted && insp.pageCount > 0

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.importConfigTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                verticalArrangement = Arrangement.spacedBy(16.dp)
            ) {
                // File info card
                item {
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(18.dp),
                        color = MaterialTheme.colorScheme.surface,
                        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                    ) {
                        Row(
                            modifier = Modifier.padding(16.dp),
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(14.dp)
                        ) {
                            Surface(
                                shape = RoundedCornerShape(14.dp),
                                color = if (canStart) MaterialTheme.colorScheme.primaryContainer
                                else MaterialTheme.colorScheme.errorContainer,
                                modifier = Modifier.size(54.dp)
                            ) {
                                Box(contentAlignment = Alignment.Center) {
                                    Icon(
                                        imageVector = when {
                                            insp.isEncrypted -> Icons.Outlined.Lock
                                            insp.isCorrupted -> Icons.Outlined.WarningAmber
                                            else -> Icons.Outlined.PictureAsPdf
                                        },
                                        contentDescription = null,
                                        tint = if (canStart) MaterialTheme.colorScheme.onPrimaryContainer
                                        else MaterialTheme.colorScheme.onErrorContainer,
                                        modifier = Modifier.size(28.dp)
                                    )
                                }
                            }
                            Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Text(
                                    text = insp.sourceFileName,
                                    style = MaterialTheme.typography.titleMedium,
                                    maxLines = 2,
                                    overflow = TextOverflow.Ellipsis
                                )
                                Text(
                                    text = "${strings.pageCount}: ${insp.pageCount} • ${strings.fileSize}: ${formatFileSize(insp.fileSizeBytes)}",
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                if (!canStart) {
                                    Text(
                                        text = insp.errorMessage ?: "Invalid or encrypted PDF",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.error
                                    )
                                }
                            }
                        }
                    }
                }

                if (!isLiveAiConnected) {
                    item { AiPlaceholderNoticeBanner(strings) }
                }

                // Languages
                item {
                    SectionBlock(title = strings.languagesLabel) {
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            listOf("ar" to "العربية", "fr" to "Français", "en" to "English").forEach { (code, label) ->
                                val selected = code in pending.selectedLanguages
                                FilterChip(
                                    selected = selected,
                                    onClick = {
                                        onUpdate { p ->
                                            val next = p.selectedLanguages.toMutableSet()
                                            if (selected && next.size > 1) next.remove(code) else next.add(code)
                                            p.copy(selectedLanguages = next)
                                        }
                                    },
                                    label = { Text(label) }
                                )
                            }
                        }
                    }
                }

                // Content Extraction Strategy (independent from Reconstruction Mode)
                item {
                    val extractionHeading = when (strings.language.code) {
                        "fr" -> "Méthode d'extraction du contenu"
                        "en" -> "Content Extraction Method"
                        else -> "طريقة استخراج المحتوى"
                    }
                    SectionBlock(title = extractionHeading) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ExtractionMode.entries.forEach { eMode ->
                                val selected = pending.extractionMode == eMode
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onUpdate { it.copy(extractionMode = eMode) } }
                                        .testTag("extraction_mode_${eMode.name.lowercase()}"),
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) MaterialTheme.colorScheme.secondaryContainer.copy(alpha = 0.6f)
                                    else MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.secondary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = selected,
                                            onClick = { onUpdate { it.copy(extractionMode = eMode) } }
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Column(modifier = Modifier.weight(1f)) {
                                            Text(
                                                strings.extractionModeName(eMode),
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold
                                            )
                                            Text(
                                                strings.extractionModeDesc(eMode),
                                                style = MaterialTheme.typography.bodySmall,
                                                color = MaterialTheme.colorScheme.onSurfaceVariant
                                            )
                                        }
                                    }
                                }
                            }

                            if (pending.extractionMode == ExtractionMode.DIGITAL_ONLY) {
                                Surface(
                                    modifier = Modifier.fillMaxWidth(),
                                    shape = RoundedCornerShape(12.dp),
                                    color = MaterialTheme.colorScheme.errorContainer.copy(alpha = 0.6f)
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        horizontalArrangement = Arrangement.spacedBy(8.dp),
                                        verticalAlignment = Alignment.Top
                                    ) {
                                        Icon(
                                            Icons.Outlined.WarningAmber,
                                            contentDescription = null,
                                            tint = MaterialTheme.colorScheme.error,
                                            modifier = Modifier.size(18.dp)
                                        )
                                        Text(
                                            text = when (strings.language.code) {
                                                "fr" -> "Attention : si le PDF est scanné ou sans couche texte, l'OCR ne sera pas exécuté."
                                                "en" -> "Warning: if the PDF is scanned or image-based, OCR will not run and missing pages will stop export."
                                                else -> "تحذير: إذا كان الملف ممسوحاً ضوئياً أو يحتوي صوراً لنص، فلن يعمل OCR وستتوقف المعالجة عند الصفحات التي لا تحتوي نصاً رقمياً."
                                            },
                                            style = MaterialTheme.typography.bodySmall,
                                            color = MaterialTheme.colorScheme.onErrorContainer
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Reconstruction Modes (Full Text Reflow highlighted as primary)
                item {
                    SectionBlock(title = strings.reconstructionModeLabel) {
                        Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                            ReconstructionMode.entries.forEach { mode ->
                                val selected = pending.reconstructionMode == mode
                                Surface(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { onUpdate { it.copy(reconstructionMode = mode) } }
                                        .testTag("reconstruction_mode_${mode.name.lowercase()}"),
                                    shape = RoundedCornerShape(14.dp),
                                    color = if (selected) MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.55f)
                                    else MaterialTheme.colorScheme.surface,
                                    border = BorderStroke(
                                        width = if (selected) 1.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.primary
                                        else MaterialTheme.colorScheme.outlineVariant
                                    )
                                ) {
                                    Row(
                                        modifier = Modifier.padding(12.dp),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        RadioButton(
                                            selected = selected,
                                            onClick = { onUpdate { it.copy(reconstructionMode = mode) } }
                                        )
                                        Spacer(Modifier.width(6.dp))
                                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                            Text(strings.reconstructionName(mode), style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                                            Text(strings.reconstructionDesc(mode), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                            if (mode == ReconstructionMode.FULL_TEXT_REFLOW && strings.language.code == "ar") {
                                                Text(
                                                    text = "• توزيع مرن دون فواصل صفحات قسرية من الأصل\n• نص رقمي قابل للنسخ والبحث + تكرار رأس الجدول تلقائياً",
                                                    style = MaterialTheme.typography.labelSmall,
                                                    color = MaterialTheme.colorScheme.primary
                                                )
                                            }
                                        }
                                    }
                                }
                            }
                        }
                    }
                }

                // 8 Template Gallery Row
                item {
                    SectionBlock(title = strings.templateLabel) {
                        LazyRow(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                            items(TemplateCatalog.all) { tmpl ->
                                val selected = pending.templateId == tmpl.id
                                Surface(
                                    modifier = Modifier
                                        .width(146.dp)
                                        .clickable { onUpdate { it.copy(templateId = tmpl.id) } },
                                    shape = RoundedCornerShape(14.dp),
                                    color = tmpl.pageBgColor,
                                    border = BorderStroke(
                                        width = if (selected) 2.5.dp else 1.dp,
                                        color = if (selected) MaterialTheme.colorScheme.secondary else tmpl.tableBorderColor
                                    )
                                ) {
                                    Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Box(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(6.dp)
                                                .background(tmpl.primaryColor, RoundedCornerShape(3.dp))
                                        )
                                        Box(
                                            modifier = Modifier
                                                .width(68.dp)
                                                .height(4.dp)
                                                .background(tmpl.accentColor, RoundedCornerShape(2.dp))
                                        )
                                        Text(
                                            text = tmpl.localizedName(strings.language),
                                            style = MaterialTheme.typography.titleSmall,
                                            color = tmpl.bodyTextColor,
                                            maxLines = 1,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                        Text(
                                            text = if (strings.language.code == "ar") tmpl.subtitleAr else tmpl.subtitleEn,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = tmpl.bodyTextColor.copy(alpha = 0.72f),
                                            maxLines = 2,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                }

                // Image enhancement controls
                item {
                    SectionBlock(title = strings.enhancementLabel) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(16.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                EnhSwitch(strings.autoContrast, pending.enhancement.autoContrast) { v ->
                                    onUpdate { it.copy(enhancement = it.enhancement.copy(autoContrast = v)) }
                                }
                                EnhSwitch(strings.removeShadows, pending.enhancement.removeShadows) { v ->
                                    onUpdate { it.copy(enhancement = it.enhancement.copy(removeShadows = v)) }
                                }
                                EnhSwitch(strings.sharpenText, pending.enhancement.sharpenText) { v ->
                                    onUpdate { it.copy(enhancement = it.enhancement.copy(sharpenText = v)) }
                                }
                                EnhSwitch(strings.preserveDiacritics, pending.enhancement.preserveDiacritics) { v ->
                                    onUpdate { it.copy(enhancement = it.enhancement.copy(preserveDiacritics = v)) }
                                }
                                EnhSwitch(strings.grayscaleMode, pending.enhancement.grayscaleMode) { v ->
                                    onUpdate { it.copy(enhancement = it.enhancement.copy(grayscaleMode = v)) }
                                }
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "Deskew: ${pending.enhancement.deskewDeg.roundToInt()}°",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant
                                )
                                Slider(
                                    value = pending.enhancement.deskewDeg,
                                    onValueChange = { deg ->
                                        onUpdate { it.copy(enhancement = it.enhancement.copy(deskewDeg = deg)) }
                                    },
                                    valueRange = -10f..10f,
                                    steps = 19
                                )
                            }
                        }
                    }
                }

                item {
                    Button(
                        onClick = onStart,
                        enabled = canStart,
                        modifier = Modifier
                            .fillMaxWidth()
                            .height(54.dp)
                            .testTag("start_processing_button"),
                        shape = RoundedCornerShape(16.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, contentDescription = null)
                        Spacer(Modifier.width(8.dp))
                        Text(strings.startProcessing, style = MaterialTheme.typography.titleMedium)
                    }
                    Spacer(Modifier.height(24.dp))
                }
            }
        }
    }
}

@Composable
private fun SectionBlock(title: String, content: @Composable () -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(text = title, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
        content()
    }
}

@Composable
private fun EnhSwitch(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        modifier = Modifier.fillMaxWidth(),
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween
    ) {
        Text(text = label, style = MaterialTheme.typography.bodyMedium, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}
