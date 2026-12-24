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
import androidx.compose.ui.text.input.VisualTransformation
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.core.prefs.UserPrefs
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

@Composable
fun SettingsScreen(
    strings: AppStrings,
    prefs: UserPrefs,
    isLiveAiConnected: Boolean,
    onLanguageChange: (AppLanguage) -> Unit,
    onThemeChange: (ThemePreference) -> Unit,
    onDefaultModeChange: (ReconstructionMode) -> Unit,
    onGeminiApiKeyChange: suspend (String) -> Boolean = { false },
    onTestGeminiConnection: suspend (String) -> GeminiConnectionResult = {
        GeminiConnectionResult(false, "تعذّر اختبار اتصال Gemini.")
    },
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
        TechAuditRow("OkHttp + Gemini Developer API", "Direct multimodal Arabic OCR and AI writing", "Apache-2.0 (client); Google API terms", "حصة مجانية حسب الحساب")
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
                GeminiApiSettingsCard(
                    currentApiKey = prefs.geminiApiKey,
                    onSave = onGeminiApiKeyChange,
                    onTest = onTestGeminiConnection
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
 * Direct Gemini API settings. Test the entered key with a real request, then
 * store it encrypted locally using Android Keystore.
 */
@Composable
private fun GeminiApiSettingsCard(
    currentApiKey: String,
    onSave: suspend (String) -> Boolean,
    onTest: suspend (String) -> GeminiConnectionResult
) {
    val scope = rememberCoroutineScope()
    var keyText by remember(currentApiKey) { mutableStateOf(currentApiKey) }
    var showKey by remember { mutableStateOf(false) }
    var isTesting by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<GeminiConnectionResult?>(null) }

    Surface(
        modifier = Modifier.fillMaxWidth(),
        shape = RoundedCornerShape(16.dp),
        color = MaterialTheme.colorScheme.surface,
        border = BorderStroke(1.dp, MaterialTheme.colorScheme.outlineVariant)
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
            Text("Gemini API — معالجة مباشرة", style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.primary)
            Text(
                "أدخل مفتاحًا من Google AI Studio. يتصل التطبيق مباشرةً بـ Gemini عبر HTTPS؛ لا تحتاج إلى عنوان خادم Paper أو تشغيل FastAPI أو رمز Backend منفصل. تُرسل صور الصفحات والنصوص التي تختار معالجتها إلى Google.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text("إنشاء المفتاح: aistudio.google.com/app/apikey",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.primary)
            OutlinedTextField(
                value = keyText,
                onValueChange = { keyText = it; result = null },
                modifier = Modifier.fillMaxWidth(),
                label = { Text("Gemini API key") },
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
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(
                    onClick = {
                        scope.launch {
                            val saved = onSave(keyText.trim())
                            result = GeminiConnectionResult(
                                saved,
                                if (saved) "تم حفظ مفتاح Gemini مشفرًا على هذا الجهاز." else "تعذّر حفظ المفتاح."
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
                            result = runCatching { onTest(keyText.trim()) }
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
                "النموذج الافتراضي: ${GeminiDocumentAiRepository.DEFAULT_MODEL}. تُعالج الصفحات على دفعات صغيرة وتُحفظ كل صفحة مكتملة محليًا. الحصة المجانية وحدود الطلبات يحددها حساب Google وقد تختلف أو تنفد.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "قيد أهلية مهم: شروط Gemini API الحالية تقصر الاستخدام على أغراض مهنية أو تجارية، لا تطبيقات الاستخدام الاستهلاكي، وتشترط ألا يكون التطبيق موجّهًا أو مرجح الاستخدام من أشخاص دون 18 عامًا. لا تستخدم هذا التكامل إذا كان Paper موجّهًا للجمهور العام للاستخدام الشخصي أو للقاصرين.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
            Text(
                "لإتاحة API Client لمستخدمين في المملكة المتحدة أو المنطقة الاقتصادية الأوروبية أو سويسرا، يجب أن يكون مشروع Google Cloud المرتبط بالمفتاح متصلًا بحساب Cloud Billing نشطًا. قد تبقى بعض الطلبات ضمن الحصة المجانية، لكن وجود الفوترة النشطة مطلوب وقد تنشأ رسوم عند تجاوز الحصة أو استخدام خدمة مدفوعة.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.error
            )
            Text(
                "في الحصة المجانية خارج تلك المناطق، قد تستخدم Google محتوى الطلبات لتحسين خدماتها وقد يراجعه مراجعون بشريون. لا ترسل مستندات سرية أو حساسة عبر الحصة المجانية. راجع شروط بلدك وسياسة Google قبل الاستخدام.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Text(
                "المفتاح مشفر في التخزين المحلي بمفتاح Android Keystore، لكنه يظل سرًا على جهازك وليس مناسبًا لمشاركته مع الآخرين. لا ترسله لأي شخص.",
                style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            result?.let { status ->
                Text(
                    status.message, style = MaterialTheme.typography.bodySmall,
                    color = if (status.success) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.error
                )
            }
        }
    }
}
