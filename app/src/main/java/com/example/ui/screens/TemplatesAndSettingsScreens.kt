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
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.Button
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
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.core.prefs.UserPrefs
import com.example.core.prefs.normalizeBackendBaseUrl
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

@Composable
fun SettingsScreen(
    strings: AppStrings,
    prefs: UserPrefs,
    isLiveAiConnected: Boolean,
    onLanguageChange: (AppLanguage) -> Unit,
    onThemeChange: (ThemePreference) -> Unit,
    onDefaultModeChange: (ReconstructionMode) -> Unit,
    onBackendBaseUrlChange: suspend (String) -> Boolean = { false },
    onBackendApiTokenChange: suspend (String) -> Boolean = { false },
    onTestBackendConnection: suspend () -> Boolean = { false },
    modifier: Modifier = Modifier
) {
    val auditRows = listOf(
        TechAuditRow("Android PdfRenderer / PdfDocument", "PDF import, render & export", "Apache-2.0 (Android SDK)", "مجاني"),
        TechAuditRow("ImageEnhancer (Kotlin)", "Shadow leveling, contrast, sharpen", "Open internal module", "مجاني"),
        TechAuditRow("OOXML DOCX Builder", "Editable Word RTL export", "ECMA-376 / ZipOutputStream", "مجاني"),
        TechAuditRow("Jetpack Compose & Material 3", "Adaptive UI & RTL layout", "Apache-2.0", "مجاني"),
        TechAuditRow("Room & DataStore", "Local projects, versions & prefs", "Apache-2.0", "مجاني"),
        TechAuditRow("Moshi", "Structured document JSON model", "Apache-2.0", "مجاني"),
        TechAuditRow("IBM Plex / Cairo / Amiri Fonts", "Bundled Arabic & Latin typography", "SIL OFL 1.1", "مجاني"),
        TechAuditRow("Retrofit + OkHttp", "Android client for Paper backend", "Apache-2.0", "مجاني"),
        TechAuditRow("FastAPI document backend", "PDF text extraction + Tesseract OCR (ara/fra/eng)", "MIT (FastAPI); Tesseract Apache-2.0", "Self-hosted")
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
                BackendSettingsCard(
                    currentBaseUrl = prefs.backendBaseUrl,
                    currentApiToken = prefs.backendApiToken,
                    onSave = onBackendBaseUrlChange,
                    onSaveToken = onBackendApiTokenChange,
                    onTest = onTestBackendConnection
                )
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
                    shape = RoundedCornerShape(16.dp),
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
 * Backend base-URL editor with live validation and a real `/health` probe.
 * HTTPS is required for public hosts; plain HTTP is accepted only for
 * local development hosts (emulator / localhost / private LAN).
 */
@Composable
private fun BackendSettingsCard(
    currentBaseUrl: String,
    currentApiToken: String,
    onSave: suspend (String) -> Boolean,
    onSaveToken: suspend (String) -> Boolean,
    onTest: suspend () -> Boolean
) {
    val scope = rememberCoroutineScope()
    var text by remember(currentBaseUrl) { mutableStateOf(currentBaseUrl) }
    var tokenText by remember(currentApiToken) { mutableStateOf(currentApiToken) }
    var statusMessage by remember { mutableStateOf<String?>(null) }
    var isTesting by remember { mutableStateOf(false) }
    val normalized = normalizeBackendBaseUrl(text)
    val isValid = normalized != null
    val isDirty = normalized != null && normalized != normalizeBackendBaseUrl(currentBaseUrl)

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text(
                text = "خادم معالجة المستندات (Backend)",
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary
            )
            Text(
                text = "خدمة OCR تعمل على خادم منفصل وليست مضمّنة داخل التطبيق. يجب تشغيل Backend أولاً ثم إدخال عنوانه ورمز PAPER_API_TOKEN هنا. " +
                    "للمحاكي فقط: http://10.0.2.2:8000 — على الهاتف الحقيقي استخدم IP الحاسوب داخل شبكة Wi‑Fi (نسخة Debug فقط) أو رابط HTTPS منشور.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = text,
                onValueChange = { text = it; statusMessage = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Backend base URL") },
                singleLine = true,
                isError = text.isNotBlank() && !isValid,
                supportingText = {
                    Text(
                        when {
                            text.isBlank() -> "أدخل عنوان الخادم"
                            !isValid -> "عنوان غير صالح: استخدم https للعناوين العامة، أو عنواناً محلياً للتطوير"
                            else -> normalized ?: ""
                        }
                    )
                }
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            val saved = onSave(text)
                            statusMessage = if (saved) {
                                "تم حفظ عنوان الخادم بنجاح."
                            } else {
                                "تعذّر حفظ العنوان: تحقق من الصيغة (https أو عنوان محلي)."
                            }
                        }
                    },
                    enabled = isValid && isDirty
                ) {
                    Text("حفظ الخادم")
                }
                OutlinedButton(
                    onClick = {
                        isTesting = true
                        scope.launch {
                            val ok = runCatching { onTest() }.getOrDefault(false)
                            isTesting = false
                            statusMessage = if (ok) {
                                "الاتصال بالخادم ناجح (GET /health والتحقق من المصادقة)."
                            } else {
                                "تعذّر الاتصال أو فشل التحقق من رمز الوصول. تحقق من العنوان والرمز وإعدادات الخادم."
                            }
                        }
                    },
                    enabled = !isTesting
                ) {
                    Text(if (isTesting) "جارٍ الاختبار…" else "اختبار الاتصال")
                }
            }
            Text(
                text = "رمز الوصول Bearer — يُحفظ مشفرًا بمفتاح Android Keystore ولا يُضمّن داخل APK.",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            OutlinedTextField(
                value = tokenText,
                onValueChange = { tokenText = it; statusMessage = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Backend Bearer token") },
                singleLine = true,
                visualTransformation = PasswordVisualTransformation()
            )
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            val saved = onSaveToken(tokenText)
                            statusMessage = if (saved) {
                                if (tokenText.isBlank()) "تم حذف رمز الوصول المحفوظ."
                                else "تم حفظ رمز الوصول مشفرًا على هذا الجهاز."
                            } else {
                                "تعذّر حفظ رمز الوصول."
                            }
                        }
                    },
                    enabled = tokenText != currentApiToken
                ) {
                    Text("حفظ رمز الوصول")
                }
                if (currentApiToken.isNotBlank()) {
                    OutlinedButton(
                        onClick = { tokenText = ""; statusMessage = null },
                        enabled = tokenText.isNotBlank()
                    ) {
                        Text("مسح الرمز")
                    }
                }
            }
            if (statusMessage != null) {
                Text(
                    text = statusMessage ?: "",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.primary
                )
            }
        }
    }
}
