package com.example.ui.screens

import androidx.activity.compose.BackHandler
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.data.quality.DiffState
import com.example.data.quality.QualityEngine
import com.example.domain.model.ProjectDocument
import com.example.domain.model.TemplateCatalog
import com.example.ui.components.BeforeAfterImageSlider
import com.example.ui.components.LocalBitmapImage
import com.example.ui.theme.StudioError
import com.example.ui.theme.StudioErrorContainer
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioSuccessContainer

import androidx.compose.material3.OutlinedButton
import com.example.domain.model.ExtractionMode
import com.example.domain.model.VerificationStatus

@OptIn(ExperimentalMaterial3Api::class, ExperimentalLayoutApi::class)
@Composable
fun ComparisonScreen(
    strings: AppStrings,
    document: ProjectDocument,
    activePageIndex: Int,
    onSelectPage: (Int) -> Unit,
    onReprocessPage: (Int, ExtractionMode) -> Unit = { _, _ -> },
    onBack: () -> Unit
) {
    BackHandler { onBack() }
    var viewTab by remember { mutableIntStateOf(0) } // 0 = Visual Side-by-Side, 1 = Extracted Text, 2 = Text Diff
    val page = document.pages.getOrNull(activePageIndex) ?: document.pages.firstOrNull()
    val template = remember(document.templateId) { TemplateCatalog.byId(document.templateId) }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(strings.compareTitle, maxLines = 1, overflow = TextOverflow.Ellipsis) },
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
                    .widthIn(max = 820.dp),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(12.dp)
            ) {
                item {
                    FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        FilterChip(selected = viewTab == 0, onClick = { viewTab = 0 }, label = { Text(strings.modeSideBySide) })
                        FilterChip(
                            selected = viewTab == 1,
                            onClick = { viewTab = 1 },
                            label = {
                                Text(
                                    when (strings.language.code) {
                                        "fr" -> "Texte extrait"
                                        "en" -> "Extracted Text"
                                        else -> "النص المستخرج"
                                    }
                                )
                            }
                        )
                        FilterChip(selected = viewTab == 2, onClick = { viewTab = 2 }, label = { Text(strings.modeDiff) })
                    }
                }

                // Horizontally scrollable page switcher for long PDFs (100-200+ pages)
                if (document.pages.size > 1) {
                    item {
                        androidx.compose.foundation.lazy.LazyRow(
                            horizontalArrangement = Arrangement.spacedBy(6.dp)
                        ) {
                            items(document.pages.size) { idx ->
                                FilterChip(
                                    selected = idx == activePageIndex,
                                    onClick = { onSelectPage(idx) },
                                    label = { Text("${strings.pages} ${idx + 1}") }
                                )
                            }
                        }
                    }
                }

                if (page != null && viewTab == 0) {
                    item {
                        BeforeAfterImageSlider(
                            beforePath = page.originalImagePath,
                            afterPath = page.enhancedImagePath,
                            beforeLabel = strings.originalPage,
                            afterLabel = strings.enhancedPage
                        )
                    }
                    item {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.spacedBy(10.dp)
                        ) {
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                                border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                            ) {
                                Column(Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                    Text(strings.originalPage, style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    LocalBitmapImage(
                                        path = page.originalImagePath,
                                        contentDescription = strings.originalPage,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .height(220.dp)
                                            .clip(RoundedCornerShape(8.dp)),
                                        contentScale = ContentScale.Fit
                                    )
                                }
                            }
                            Surface(
                                modifier = Modifier.weight(1f),
                                shape = RoundedCornerShape(14.dp),
                                color = template.pageBgColor,
                                border = BorderStroke(1.dp, template.tableBorderColor)
                            ) {
                                Column(
                                    Modifier.padding(10.dp),
                                    verticalArrangement = Arrangement.spacedBy(6.dp)
                                ) {
                                    Text(strings.reconstructedPage, style = MaterialTheme.typography.labelLarge, color = template.primaryColor)
                                    page.blocks.sortedBy { it.readingOrder }.take(5).forEach { b ->
                                        Text(
                                            text = b.text,
                                            fontFamily = template.bodyFontFamily,
                                            color = template.bodyTextColor,
                                            style = MaterialTheme.typography.bodySmall,
                                            maxLines = 3,
                                            overflow = TextOverflow.Ellipsis
                                        )
                                    }
                                }
                            }
                        }
                    }
                } else if (page != null && viewTab == 1) {
                    item {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                            border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(12.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                Column(modifier = Modifier.weight(1f)) {
                                    Text(
                                        text = "مصدر الصفحة ${page.pageIndex + 1}: ${page.extractionSource.name}",
                                        style = MaterialTheme.typography.labelLarge,
                                        color = MaterialTheme.colorScheme.primary
                                    )
                                    Text(
                                        text = "عدد العناصر: ${page.blocks.size} • متوسط الثقة: ${(page.averageConfidence * 100).toInt()}%",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                OutlinedButton(onClick = { onReprocessPage(page.pageIndex, ExtractionMode.HYBRID) }) {
                                    Text("إعادة OCR")
                                }
                            }
                        }
                    }
                    items(page.blocks.sortedBy { it.readingOrder }, key = { "raw_${it.id}" }) { block ->
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (block.verificationStatus == VerificationStatus.NEEDS_REVIEW ||
                                    block.verificationStatus == VerificationStatus.UNREADABLE
                                ) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(strings.blockTypeName(block.type), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    Text(
                                        text = "${block.engineSource.ifBlank { "local" }} • ${block.verificationStatus.name}",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                                Text(
                                    text = block.rawOcrText.ifBlank { block.text }.ifBlank { "(عنصر غير نصي أو غير مقروء)" },
                                    style = MaterialTheme.typography.bodyMedium
                                )
                                if (!block.alternativeText.isNullOrBlank()) {
                                    Text(
                                        text = "قراءة بديلة للمراجعة: ${block.alternativeText}",
                                        style = MaterialTheme.typography.bodySmall,
                                        color = MaterialTheme.colorScheme.secondary
                                    )
                                }
                            }
                        }
                    }
                } else if (page != null) {
                    items(page.blocks.sortedBy { it.readingOrder }, key = { it.id }) { block ->
                        val original = block.originalText.ifBlank { block.text }
                        val tokens = remember(original, block.text) {
                            QualityEngine.computeWordDiff(original, block.text)
                        }
                        val changed = original != block.text
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            shape = RoundedCornerShape(14.dp),
                            color = MaterialTheme.colorScheme.surface,
                            border = BorderStroke(
                                1.dp,
                                if (changed) MaterialTheme.colorScheme.secondary else MaterialTheme.colorScheme.outlineVariant
                            )
                        ) {
                            Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.SpaceBetween
                                ) {
                                    Text(strings.blockTypeName(block.type), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.primary)
                                    Text(
                                        text = if (changed) "معدّل" else "مطابق للأصل",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = if (changed) MaterialTheme.colorScheme.secondary else StudioSuccess
                                    )
                                }
                                FlowRow(
                                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                                    verticalArrangement = Arrangement.spacedBy(4.dp)
                                ) {
                                    tokens.forEach { tok ->
                                        val bg = when (tok.state) {
                                            DiffState.ADDED -> StudioSuccessContainer
                                            DiffState.REMOVED -> StudioErrorContainer
                                            DiffState.UNCHANGED -> Color.Transparent
                                        }
                                        val fg = when (tok.state) {
                                            DiffState.ADDED -> StudioSuccess
                                            DiffState.REMOVED -> StudioError
                                            DiffState.UNCHANGED -> MaterialTheme.colorScheme.onSurface
                                        }
                                        Text(
                                            text = tok.word,
                                            style = MaterialTheme.typography.bodySmall,
                                            color = fg,
                                            fontWeight = if (tok.state != DiffState.UNCHANGED) FontWeight.Bold else FontWeight.Normal,
                                            textDecoration = if (tok.state == DiffState.REMOVED) TextDecoration.LineThrough else TextDecoration.None,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(4.dp))
                                                .background(bg)
                                                .padding(horizontal = if (tok.state != DiffState.UNCHANGED) 4.dp else 0.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}
