package com.example.ui.screens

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
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.Security
import androidx.compose.material.icons.outlined.Visibility
import androidx.compose.material.icons.outlined.VisibilityOff
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.foundation.layout.ExperimentalLayoutApi
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.material3.Button
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.PasswordVisualTransformation
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import android.net.Uri
import com.example.core.i18n.AppStrings
import com.example.core.prefs.UserPrefs
import com.example.data.ai.BackendConnectionResult
import androidx.compose.material.icons.outlined.Speed
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.ui.platform.testTag
import com.example.data.ocr.InstalledModelStatus
import com.example.data.ocr.ModelBenchmarkSummary
import com.example.data.ocr.ModelPackSpec
import com.example.data.ocr.OnDeviceModelSpec
import com.example.data.ocr.StorageSpaceInfo
import java.util.Locale
import com.example.domain.model.AppLanguage
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TemplateCatalog
import com.example.domain.model.TemplateId
import com.example.domain.model.ThemePreference
import com.example.ui.components.AiPlaceholderNoticeBanner
import com.example.ui.components.OnDeviceModelsCard
import kotlinx.coroutines.launch

@Composable
fun TemplatesGalleryScreen(
    strings: AppStrings,
    defaultTemplateId: TemplateId,
    onSelectDefaultTemplate: (TemplateId) -> Unit,
    modifier: Modifier = Modifier
) {
    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            item {
                Text(strings.templateLabel, style = MaterialTheme.typography.headlineSmall)
            }
            items(TemplateCatalog.all) { tmpl ->
                val selected = tmpl.id == defaultTemplateId
                Surface(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clickable { onSelectDefaultTemplate(tmpl.id) },
                    shape = RoundedCornerShape(18.dp),
                    color = tmpl.pageBgColor,
                    border = BorderStroke(
                        if (selected) 2.5.dp else 1.dp,
                        if (selected) MaterialTheme.colorScheme.secondary else tmpl.tableBorderColor
                    )
                ) {
                    Column(
                        modifier = Modifier.padding(16.dp),
                        verticalArrangement = Arrangement.spacedBy(8.dp)
                    ) {
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(8.dp)
                                .background(tmpl.primaryColor, RoundedCornerShape(4.dp))
                        )
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = tmpl.localizedName(strings.language),
                                    fontFamily = tmpl.headingFontFamily,
                                    fontWeight = FontWeight.Bold,
                                    color = tmpl.primaryColor,
                                    style = MaterialTheme.typography.titleLarge
                                )
                                Text(
                                    text = if (strings.language.code == "ar") tmpl.subtitleAr else tmpl.subtitleEn,
                                    fontFamily = tmpl.bodyFontFamily,
                                    color = tmpl.bodyTextColor.copy(alpha = 0.78f),
                                    style = MaterialTheme.typography.bodySmall
                                )
                            }
                            if (selected) {
                                Icon(Icons.Outlined.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                            }
                        }
                        // Visual template preview; not extracted document content.
                        Box(
                            modifier = Modifier
                                .fillMaxWidth()
                                .background(tmpl.tableHeaderBgColor.copy(alpha = 0.14f), RoundedCornerShape(8.dp))
                                .padding(10.dp)
                        ) {
                            Text(
                                text = "معاينة تصميم القالب • Aperçu visuel du modèle",
                                fontFamily = tmpl.bodyFontFamily,
                                color = tmpl.bodyTextColor,
                                style = MaterialTheme.typography.bodySmall
                            )
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(80.dp)) }
        }
    }
}

private data class TechAuditRow(
    val name: String,
    val role: String,
    val license: String,
    val cost: String
)

@OptIn(ExperimentalLayoutApi::class)
@Composable
fun SettingsScreen(
    strings: AppStrings,
    prefs: UserPrefs,
    isLiveAiConnected: Boolean,
    storageUsageBytes: Long = 0L,
    onLanguageChange: (AppLanguage) -> Unit,
    onThemeChange: (ThemePreference) -> Unit,
    onDefaultModeChange: (ReconstructionMode) -> Unit,
    onBackendBaseUrlChange: suspend (String) -> Boolean = { false },
    onBackendApiTokenChange: suspend (String) -> Boolean = { false },
    onTestBackendConnection: suspend (String, String?) -> BackendConnectionResult = { _, _ ->
        BackendConnectionResult(false, "تعذّر اختبار اتصال خادم Paper.")
    },
    onClearExportCache: () -> Unit = {},
    modelStatuses: List<InstalledModelStatus> = emptyList(),
    modelStorageBytes: Long = 0L,
    modelSpaceInfo: StorageSpaceInfo = StorageSpaceInfo(modelStorageBytes, 0L, 0L),
    onDownloadModel: (OnDeviceModelSpec) -> Unit = {},
    onDownloadPack: (ModelPackSpec) -> Unit = {},
    onPauseModel: (OnDeviceModelSpec) -> Unit = {},
    onResumeModel: (OnDeviceModelSpec) -> Unit = {},
    onRetryModel: (OnDeviceModelSpec) -> Unit = {},
    onImportModel: (OnDeviceModelSpec, Uri) -> Unit = { _, _ -> },
    onDeleteModel: (OnDeviceModelSpec) -> Unit = {},
    benchmarkResults: List<ModelBenchmarkSummary> = emptyList(),
    isBenchmarking: Boolean = false,
    benchmarkProgress: String = "",
    onRunBenchmark: () -> Unit = {},
    modifier: Modifier = Modifier
) {
    val auditRows = listOf(
        TechAuditRow("ONNX Runtime Android 1.32.0", "تشغيل PP-OCRv5 Mobile Det/Rec + SLANet_plus + PP-LCNet محليًا (النماذج تُنزَّل عند الحاجة)", "MIT", "محلي 100%"),
        TechAuditRow("Tesseract4Android 4.9.0", "محرك تحقق مزدوج محلي (ara/fra/eng — ملفات اللغات تُنزَّل عند الحاجة)", "Apache-2.0", "محلي 100%"),
        TechAuditRow("PdfBox-Android 2.0.27.0 + PdfRenderer", "استخراج النص الرقمي المباشر وتصيير الصفحات", "Apache-2.0", "محلي 100%"),
        TechAuditRow("ImageEnhancer + PageLayoutAnalyzer", "تصحيح الميلان والظلال وتحليل التخطيط والجداول", "وحدة داخلية مفتوحة", "محلي 100%"),
        TechAuditRow("OOXML DOCX Builder", "Editable Word RTL export", "ECMA-376 / ZipOutputStream", "مجاني"),
        TechAuditRow("Jetpack Compose & Material 3", "Adaptive UI & RTL layout", "Apache-2.0", "مجاني"),
        TechAuditRow("Room + DataStore + WorkManager", "Local projects, model registry & resumable downloads", "Apache-2.0", "مجاني")
    )

    Box(modifier = modifier.fillMaxSize(), contentAlignment = Alignment.TopCenter) {
        LazyColumn(
            modifier = Modifier
                .fillMaxSize()
                .widthIn(max = 760.dp),
            contentPadding = PaddingValues(16.dp),
            verticalArrangement = Arrangement.spacedBy(14.dp)
        ) {
            item { Text(strings.settingsTitle, style = MaterialTheme.typography.headlineSmall) }

            if (!isLiveAiConnected) {
                item { AiPlaceholderNoticeBanner(strings) }
            }

            if (modelStatuses.isNotEmpty()) {
                item {
                    OnDeviceModelsCard(
                        statuses = modelStatuses,
                        storageBytes = modelStorageBytes,
                        spaceInfo = modelSpaceInfo,
                        onDownload = onDownloadModel,
                        onDownloadPack = onDownloadPack,
                        onPause = onPauseModel,
                        onResume = onResumeModel,
                        onRetry = onRetryModel,
                        onImportLocal = onImportModel,
                        onDelete = onDeleteModel
                    )
                }
            }

            item {
                OnDeviceBenchmarkCard(
                    results = benchmarkResults,
                    isRunning = isBenchmarking,
                    progressMessage = benchmarkProgress,
                    onRun = onRunBenchmark
                )
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f),
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            "إعادة الصياغة والتدقيق التلقائي (مفتوح المصدر)",
                            style = MaterialTheme.typography.titleSmall,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "يعمل التطبيق حاليًا بمنظومة معالجة وOCR مستقلة بالكامل دون أي خدمات سحابية مغلقة. " +
                                "إعادة الصياغة التلقائية معطّلة مؤقتًا لتفادي توليد نصوص غير موثوقة؛ ولا تعتمد الوظائف الأساسية على نموذج لغوي أو خادم خارجي.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(16.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                        Text(strings.appLanguageLabel, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            AppLanguage.entries.forEach { lang ->
                                FilterChip(
                                    selected = prefs.language == lang,
                                    onClick = { onLanguageChange(lang) },
                                    label = { Text(lang.label) }
                                )
                            }
                        }

                        Text(strings.themeLabel, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            FilterChip(selected = prefs.theme == ThemePreference.SYSTEM, onClick = { onThemeChange(ThemePreference.SYSTEM) }, label = { Text(strings.themeSystem) })
                            FilterChip(selected = prefs.theme == ThemePreference.LIGHT, onClick = { onThemeChange(ThemePreference.LIGHT) }, label = { Text(strings.themeLight) })
                            FilterChip(selected = prefs.theme == ThemePreference.DARK, onClick = { onThemeChange(ThemePreference.DARK) }, label = { Text(strings.themeDark) })
                        }

                        Text(strings.reconstructionModeLabel, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                        Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            ReconstructionMode.entries.forEach { mode ->
                                FilterChip(
                                    selected = prefs.defaultMode == mode,
                                    onClick = { onDefaultModeChange(mode) },
                                    label = { Text(strings.reconstructionName(mode)) }
                                )
                            }
                        }
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.fillMaxWidth().padding(16.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                            Text("التخزين المحلي", style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            Text(
                                "المشاريع وملفات التصدير: ${com.example.ui.components.formatFileSize(storageUsageBytes)}",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                        OutlinedButton(onClick = onClearExportCache) {
                            Text("تنظيف المؤقت")
                        }
                    }
                }
            }

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.primaryContainer.copy(alpha = 0.4f)
                ) {
                    Row(
                        modifier = Modifier.padding(16.dp),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.Top
                    ) {
                        Icon(Icons.Outlined.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(strings.privacyTitle, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.primary)
                            Text(strings.privacyBody, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
            }

            item {
                Text(strings.techAuditTitle, style = MaterialTheme.typography.titleLarge)
            }

            items(auditRows) { row ->
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Row(
                        modifier = Modifier.padding(12.dp),
                        horizontalArrangement = Arrangement.SpaceBetween,
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(row.name, style = MaterialTheme.typography.titleSmall)
                            Text(row.role, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                            Text(row.license, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.primary)
                        }
                        Surface(
                            shape = RoundedCornerShape(50),
                            color = MaterialTheme.colorScheme.secondaryContainer
                        ) {
                            Text(
                                text = row.cost,
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSecondaryContainer,
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            )
                        }
                    }
                }
            }

            item { Spacer(Modifier.height(80.dp)) }
        }
    }
}

@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun SelfHostedBackendSettingsCard(
    currentBaseUrl: String,
    currentApiToken: String,
    onSaveUrl: suspend (String) -> Boolean,
    onSaveToken: suspend (String) -> Boolean,
    onTest: suspend (String, String?) -> BackendConnectionResult
) {
    val scope = rememberCoroutineScope()
    var urlText by remember(currentBaseUrl) { mutableStateOf(currentBaseUrl) }
    var tokenText by remember(currentApiToken) { mutableStateOf(currentApiToken) }
    var showToken by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<BackendConnectionResult?>(null) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(12.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Text(
                    "خادم Paper الذاتي (OCR + تخطيط + إعادة بناء)",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "استضافة ذاتية مستقلة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            Text(
                "تستمر المعالجة الطويلة على الخادم حتى بعد إغلاق التطبيق أو انقطاع الشبكة، مع حفظ تقدّم كل صفحة في قاعدة بيانات SQLite واستئناف المتابعة دون إعادة الرفع.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = urlText,
                onValueChange = { urlText = it; result = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("عنوان الخادم (مثال: https://paper.yourdomain.com)") },
                singleLine = true
            )
            OutlinedTextField(
                value = tokenText,
                onValueChange = { tokenText = it; result = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("رمز الوصول (PAPER_API_TOKEN)") },
                singleLine = true,
                visualTransformation = if (showToken) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showToken = !showToken }) {
                        Icon(
                            imageVector = if (showToken) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showToken) "إخفاء الرمز" else "إظهار الرمز"
                        )
                    }
                }
            )
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val urlOk = onSaveUrl(urlText.trim())
                            val tokenOk = if (urlOk) onSaveToken(tokenText.trim()) else false
                            result = if (urlOk && tokenOk) {
                                BackendConnectionResult(
                                    true,
                                    "تم حفظ عنوان الخادم ورمز الوصول مشفرًا عبر Android Keystore."
                                )
                            } else if (!urlOk) {
                                BackendConnectionResult(
                                    false,
                                    "عنوان الخادم غير صالح. إصدار Release يتطلب HTTPS؛ وضع التطوير Debug يسمح بـ HTTP محلي فقط."
                                )
                            } else {
                                BackendConnectionResult(false, "تعذّر حفظ رمز الوصول.")
                            }
                        }
                    },
                    enabled = urlText.isNotBlank()
                ) { Text("حفظ الإعدادات") }

                OutlinedButton(
                    onClick = {
                        isTesting = true
                        result = null
                        scope.launch {
                            result = onTest(urlText.trim(), tokenText.trim().ifBlank { null })
                            isTesting = false
                        }
                    },
                    enabled = urlText.isNotBlank() && !isTesting
                ) { Text(if (isTesting) "جارٍ الفحص…" else "اختبار الاتصال وفحص المحرك") }
            }
            result?.let { status ->
                Text(
                    status.message,
                    style = MaterialTheme.typography.bodySmall,
                    color = if (status.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
        }
    }
}

@Composable
private fun OnDeviceBenchmarkCard(
    results: List<ModelBenchmarkSummary>,
    isRunning: Boolean,
    progressMessage: String,
    onRun: () -> Unit
) {
    Surface(
        modifier = Modifier.fillMaxWidth().testTag("benchmark_card"),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.Speed,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(22.dp)
                )
                Text(
                    text = "اختبار دقة النماذج على الجهاز (Benchmark)",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
            }
            Text(
                text = "يقيس فعليًا على هاتفك: CER، WER، دقة الأرقام، الكلمات المفقودة، سرعة الصفحة، حجم النموذج، واستهلاك الذاكرة لكل محرك مثبّت بالتسلسل الآمن للذاكرة.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Button(
                onClick = onRun,
                enabled = !isRunning,
                modifier = Modifier.fillMaxWidth().height(48.dp).testTag("run_benchmark_button"),
                shape = RoundedCornerShape(12.dp)
            ) {
                if (isRunning) {
                    CircularProgressIndicator(
                        modifier = Modifier.size(18.dp),
                        strokeWidth = 2.dp,
                        color = MaterialTheme.colorScheme.onPrimary
                    )
                    Spacer(Modifier.size(8.dp))
                    Text(progressMessage.ifBlank { "جارٍ القياس…" }, maxLines = 1)
                } else {
                    Text("تشغيل القياس العربي الفعلي الآن")
                }
            }
            if (results.isNotEmpty()) {
                HorizontalDivider()
                results.forEach { summary ->
                    Surface(
                        modifier = Modifier.fillMaxWidth(),
                        shape = RoundedCornerShape(12.dp),
                        color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                    ) {
                        Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                            Text(summary.engineLabelAr, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold)
                            val cerPct = String.format(Locale.US, "%.1f%%", summary.avgCer * 100f)
                            val werPct = String.format(Locale.US, "%.1f%%", summary.avgWer * 100f)
                            val numPct = String.format(Locale.US, "%.1f%%", summary.avgNumericAccuracy * 100f)
                            val missPct = String.format(Locale.US, "%.1f%%", summary.avgMissingWordRatio * 100f)
                            val sizeMb = String.format(Locale.US, "%.1f MB", summary.modelSizeBytes / (1024f * 1024f))
                            val memMb = String.format(Locale.US, "%.1f MB", summary.peakHeapDeltaKb / 1024f)
                            Text(
                                text = "CER: $cerPct • WER: $werPct • دقة الأرقام: $numPct • كلمات مفقودة: $missPct",
                                style = MaterialTheme.typography.bodySmall,
                                color = MaterialTheme.colorScheme.onSurface
                            )
                            Text(
                                text = "السرعة: ${summary.avgPageMs} ms/عينة • الحجم: $sizeMb • ذروة الذاكرة: +$memMb",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.primary
                            )
                            Text(
                                text = "نقاط القوة: ${summary.strengthsAr}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                            Text(
                                text = "القيود: ${summary.weaknessesAr}",
                                style = MaterialTheme.typography.labelSmall,
                                color = MaterialTheme.colorScheme.onSurfaceVariant
                            )
                        }
                    }
                }
            }
        }
    }
}
