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
import androidx.compose.material3.Switch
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
import com.example.core.i18n.AppStrings
import com.example.core.prefs.OcrProviderMode
import com.example.core.prefs.UserPrefs
import com.example.data.ai.BackendConnectionResult
import com.example.data.ai.GeminiConnectionResult
import com.example.data.ai.GeminiDocumentAiRepository
import com.example.domain.model.AppLanguage
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TemplateCatalog
import com.example.domain.model.TemplateId
import com.example.domain.model.ThemePreference
import com.example.ui.components.AiPlaceholderNoticeBanner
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
    onOcrProviderModeChange: (OcrProviderMode) -> Unit = {},
    onBackendBaseUrlChange: suspend (String) -> Boolean = { false },
    onBackendApiTokenChange: suspend (String) -> Boolean = { false },
    onTestBackendConnection: suspend (String, String?) -> BackendConnectionResult = { _, _ ->
        BackendConnectionResult(false, "تعذّر اختبار اتصال خادم Paper.")
    },
    onGeminiApiKeyChange: suspend (String) -> Boolean = { false },
    onGeminiModelChange: (String) -> Unit = {},
    onGeminiFreeTierModeChange: (Boolean) -> Unit = {},
    onLoadGeminiModels: suspend (String) -> Result<List<String>> = {
        Result.failure(IllegalStateException("تعذّر جلب قائمة النماذج."))
    },
    onClearExportCache: () -> Unit = {},
    onTestGeminiConnection: suspend (String, String?) -> GeminiConnectionResult = { _, _ ->
        GeminiConnectionResult(false, "تعذّر اختبار اتصال Gemini.")
    },
    modifier: Modifier = Modifier
) {
    val auditRows = listOf(
        TechAuditRow("Android PdfRenderer / PdfDocument", "PDF import, render & export", "Apache-2.0 (Android SDK)", "مجاني"),
        TechAuditRow("ImageEnhancer (Kotlin)", "Shadow leveling, contrast, sharpen", "Open internal module", "مجاني"),
        TechAuditRow("OOXML DOCX Builder", "Editable Word RTL export", "ECMA-376 / ZipOutputStream", "مجاني"),
        TechAuditRow("Paper FastAPI Backend (Self-Hosted)", "pdfplumber + pypdfium2 + SQLite checkpoints + Reconstruction", "MIT / BSD / Apache-2.0 (no PyMuPDF)", "استضافة ذاتية"),
        TechAuditRow("PaddleOCR / PP-StructureV3 (اختياري)", "Arabic layout, reading order & merged-cell tables", "Apache-2.0 (code) — راجع تراخيص الأوزان", "استضافة ذاتية"),
        TechAuditRow("Jetpack Compose & Material 3", "Adaptive UI & RTL layout", "Apache-2.0", "مجاني"),
        TechAuditRow("Room & DataStore", "Local projects, versions & prefs", "Apache-2.0", "مجاني"),
        TechAuditRow("OkHttp + Gemini Developer API (انتقالي)", "خيار احتياطي انتقالي عبر Google AI Studio المجاني", "Apache-2.0 (client); Google Free Tier terms", "مجاني بحدود")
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

            item {
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(12.dp),
                    color = MaterialTheme.colorScheme.surface,
                    border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
                ) {
                    Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                        Text(
                            "مزوّد التعرف الضوئي (OCR)",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(
                            "يمكنك تشغيل المعالجة عبر خادم Paper الذاتي المستقل (دون أي اعتماد إلزامي على Gemini)، أو الإبقاء مؤقتًا على مفتاح Gemini المجاني أثناء فترة الانتقال.",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                        FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                            FilterChip(
                                selected = prefs.ocrProviderMode == OcrProviderMode.SELF_HOSTED_BACKEND,
                                onClick = { onOcrProviderModeChange(OcrProviderMode.SELF_HOSTED_BACKEND) },
                                label = { Text("خادم Paper الذاتي") }
                            )
                            FilterChip(
                                selected = prefs.ocrProviderMode == OcrProviderMode.GEMINI_FREE_TIER,
                                onClick = { onOcrProviderModeChange(OcrProviderMode.GEMINI_FREE_TIER) },
                                label = { Text("Gemini المجاني (انتقالي)") }
                            )
                        }
                    }
                }
            }

            if (prefs.ocrProviderMode == OcrProviderMode.SELF_HOSTED_BACKEND) {
                item {
                    SelfHostedBackendSettingsCard(
                        currentBaseUrl = prefs.backendBaseUrl,
                        currentApiToken = prefs.backendApiToken,
                        onSaveUrl = onBackendBaseUrlChange,
                        onSaveToken = onBackendApiTokenChange,
                        onTest = onTestBackendConnection
                    )
                }
            } else {
                item {
                    GeminiApiSettingsCard(
                        currentApiKey = prefs.geminiApiKey,
                        currentModel = prefs.geminiModel,
                        freeTierMode = prefs.geminiFreeTierMode,
                        onSave = onGeminiApiKeyChange,
                        onModelChange = onGeminiModelChange,
                        onFreeTierModeChange = onGeminiFreeTierModeChange,
                        onLoadModels = onLoadGeminiModels,
                        onTest = onTestGeminiConnection
                    )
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

/**
 * Official Google AI Studio Free Tier (no billing) settings.
 * Each user supplies their own free key, stored encrypted locally with Android Keystore.
 */
@OptIn(ExperimentalLayoutApi::class)
@Composable
private fun GeminiApiSettingsCard(
    currentApiKey: String,
    currentModel: String,
    freeTierMode: Boolean,
    onSave: suspend (String) -> Boolean,
    onModelChange: (String) -> Unit,
    onFreeTierModeChange: (Boolean) -> Unit,
    onLoadModels: suspend (String) -> Result<List<String>>,
    onTest: suspend (String, String?) -> GeminiConnectionResult
) {
    val scope = rememberCoroutineScope()
    var keyText by remember(currentApiKey) { mutableStateOf(currentApiKey) }
    var modelText by remember(currentModel) { mutableStateOf(currentModel) }
    var availableModels by remember { mutableStateOf(GeminiDocumentAiRepository.SUPPORTED_MODELS) }
    var showKey by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var isLoadingModels by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<GeminiConnectionResult?>(null) }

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
                    "Gemini — Google AI Studio",
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.primary
                )
                Surface(
                    shape = RoundedCornerShape(50),
                    color = MaterialTheme.colorScheme.secondaryContainer
                ) {
                    Text(
                        text = "النسخة المجانية الرسمية • بدون فاتورة",
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSecondaryContainer,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 4.dp)
                    )
                }
            }
            Text(
                "يعتمد التطبيق رسميًا على مفتاح Gemini المجاني من Google AI Studio دون ربط بطاقة أو تفعيل الفوترة. " +
                    "يتصل التطبيق مباشرةً بـ Google عبر HTTPS، ولا يُضمَّن أي مفتاح داخل التطبيق أو الخادم.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Surface(
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(8.dp),
                color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.55f)
            ) {
                Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        "خطوات الحصول على المفتاح المجاني:",
                        style = MaterialTheme.typography.labelLarge,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "1. افتح aistudio.google.com/app/apikey وسجّل بحساب Google.\n" +
                            "2. أنشئ مفتاح API جديدًا دون ربط حساب فوترة.\n" +
                            "3. الصق المفتاح أدناه ثم اضغط «حفظ المفتاح» و«اختبار المفتاح».",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }
            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it; result = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("مفتاح Gemini المجاني (Google AI Studio)") },
                singleLine = true,
                visualTransformation = if (showKey) VisualTransformation.None else PasswordVisualTransformation(),
                trailingIcon = {
                    IconButton(onClick = { showKey = !showKey }) {
                        Icon(
                            imageVector = if (showKey) Icons.Outlined.VisibilityOff else Icons.Outlined.Visibility,
                            contentDescription = if (showKey) "إخفاء المفتاح" else "إظهار المفتاح"
                        )
                    }
                }
            )
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Text(
                    "نموذج Gemini",
                    style = MaterialTheme.typography.labelLarge,
                    color = MaterialTheme.colorScheme.primary
                )
                OutlinedButton(
                    onClick = {
                        isLoadingModels = true
                        result = null
                        scope.launch {
                            val loaded = onLoadModels(keyText.trim())
                            loaded.onSuccess { list ->
                                availableModels = list
                                if (modelText !in list) {
                                    val recommended = list.first()
                                    modelText = recommended
                                    onModelChange(recommended)
                                }
                                result = GeminiConnectionResult(
                                    true,
                                    "تم جلب ${list.size} نموذجًا متاحًا لمفتاحك دون استهلاك حصة التوليد اليومية."
                                )
                            }.onFailure { err ->
                                result = GeminiConnectionResult(
                                    false,
                                    err.message ?: "تعذّر جلب قائمة النماذج."
                                )
                            }
                            isLoadingModels = false
                        }
                    },
                    enabled = keyText.isNotBlank() && !isLoadingModels
                ) {
                    Text(if (isLoadingModels) "جارٍ الجلب…" else "جلب النماذج المتاحة")
                }
            }
            androidx.compose.foundation.lazy.LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(availableModels) { modelId ->
                    FilterChip(
                        selected = modelText == modelId,
                        onClick = {
                            modelText = modelId
                            onModelChange(modelId)
                            result = null
                        },
                        label = { Text(modelId) }
                    )
                }
            }
            OutlinedTextField(
                value = modelText,
                onValueChange = {
                    modelText = it
                    onModelChange(it)
                    result = null
                },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("معرّف النموذج (يمكن تعديله)") },
                singleLine = true
            )
            HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.SpaceBetween,
                verticalAlignment = Alignment.CenterVertically
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 12.dp)) {
                    Text(
                        "وضع الحصة المجانية (تنظيم الطلبات)",
                        style = MaterialTheme.typography.titleSmall,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Text(
                        "يرسل صفحتين بكل طلب مع فاصل زمني هادئ (4.5 ثانية) لتقليل أخطاء الحد (429 RPM/RPD). تُستخرج النصوص الرقمية محليًا دون استهلاك أي حصة.",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
                Switch(
                    checked = freeTierMode,
                    onCheckedChange = onFreeTierModeChange
                )
            }
            FlowRow(
                horizontalArrangement = Arrangement.spacedBy(8.dp),
                verticalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Button(
                    onClick = {
                        scope.launch {
                            val saved = onSave(keyText.trim())
                            result = GeminiConnectionResult(
                                saved,
                                if (saved) "تم حفظ مفتاح Gemini المجاني مشفرًا على هذا الجهاز." else "تعذّر حفظ المفتاح."
                            )
                        }
                    },
                    enabled = keyText.isNotBlank() && keyText.trim() != currentApiKey
                ) { Text("حفظ المفتاح") }
                OutlinedButton(
                    onClick = {
                        isTesting = true
                        result = null
                        scope.launch {
                            result = runCatching { onTest(keyText.trim(), modelText.trim().ifBlank { null }) }
                                .getOrElse { GeminiConnectionResult(false, it.message ?: "فشل اختبار Gemini.") }
                            isTesting = false
                        }
                    },
                    enabled = keyText.isNotBlank() && !isTesting
                ) { Text(if (isTesting) "جارٍ الاختبار…" else "اختبار المفتاح") }
                if (currentApiKey.isNotBlank()) {
                    OutlinedButton(
                        onClick = {
                            keyText = ""
                            scope.launch {
                                val saved = onSave("")
                                result = GeminiConnectionResult(
                                    saved,
                                    if (saved) "تم حذف المفتاح المحفوظ من هذا الجهاز." else "تعذّر حذف المفتاح."
                                )
                            }
                        }
                    ) { Text("حذف") }
                }
            }
            Text(
                "ملاحظة الخطة المجانية والخصوصية: تتجدد الحصة اليومية (RPD) منتصف الليل بتوقيت المحيط الهادئ. " +
                    "حسب شروط Google للنسخة المجانية، قد تُراجع المدخلات أو تُستخدم لتحسين الخدمات؛ لذا تجنّب رفع مستندات سرية للغاية بمفتاح مجاني.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "المفتاح مشفر محليًا عبر Android Keystore، لكن التشفير المحلي لا يضمن حماية مطلقة على جهاز مخترق أو بصلاحيات روت.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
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
                        text = "بدون اعتماد على Gemini",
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
