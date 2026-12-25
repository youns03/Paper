package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.horizontalScroll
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
import androidx.compose.material.icons.outlined.AutoAwesome
import androidx.compose.material.icons.outlined.CheckCircle
import androidx.compose.material.icons.outlined.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import com.example.core.i18n.AppStrings
import com.example.domain.model.DocumentBlock
import com.example.domain.model.RewriteMode
import com.example.domain.model.RewriteResult
import com.example.ui.components.AiPlaceholderNoticeBanner
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioSuccessContainer
import com.example.ui.theme.StudioWarning
import com.example.ui.theme.StudioWarningContainer

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun AiRewriteSheet(
    strings: AppStrings,
    block: DocumentBlock,
    result: RewriteResult?,
    isLoading: Boolean,
    isLiveAiConnected: Boolean,
    onGenerate: (RewriteMode, String, String, String, Float, String) -> Unit,
    onAccept: (String) -> Unit,
    onDismiss: () -> Unit
) {
    var mode by remember { mutableStateOf(RewriteMode.STYLE_POLISH) }
    var targetLang by remember { mutableStateOf(block.language) }
    var audience by remember { mutableStateOf("قارئ عام ومهني") }
    var formality by remember { mutableFloatStateOf(0.7f) }
    var protectedTerms by remember { mutableStateOf("") }

    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .verticalScroll(rememberScrollState())
                .padding(horizontal = 20.dp, vertical = 8.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                Icon(Icons.Outlined.AutoAwesome, contentDescription = null, tint = MaterialTheme.colorScheme.secondary)
                Text(strings.aiRewrite, style = MaterialTheme.typography.titleLarge)
            }

            if (!isLiveAiConnected) {
                AiPlaceholderNoticeBanner(strings)
            }

            // 13 Rewriting modes horizontally scrollable
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                RewriteMode.entries.forEach { m ->
                    FilterChip(
                        selected = mode == m,
                        onClick = { mode = m },
                        label = { Text(strings.rewriteModeName(m)) }
                    )
                }
            }

            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                listOf("ar" to "العربية", "fr" to "Français", "en" to "English").forEach { (code, label) ->
                    FilterChip(
                        selected = targetLang == code,
                        onClick = { targetLang = code },
                        label = { Text(label) }
                    )
                }
            }

            OutlinedTextField(
                value = audience,
                onValueChange = { audience = it },
                label = { Text(strings.audienceLabel) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )
            OutlinedTextField(
                value = protectedTerms,
                onValueChange = { protectedTerms = it },
                label = { Text(strings.protectedTermsHint) },
                singleLine = true,
                modifier = Modifier.fillMaxWidth()
            )

            Column {
                Text("${strings.formalityLabel}: ${(formality * 100).toInt()}%", style = MaterialTheme.typography.labelMedium)
                Slider(value = formality, onValueChange = { formality = it })
            }

            Button(
                onClick = { onGenerate(mode, block.language, targetLang, audience, formality, protectedTerms) },
                enabled = !isLoading && isLiveAiConnected,
                modifier = Modifier.fillMaxWidth().height(48.dp),
                shape = RoundedCornerShape(14.dp)
            ) {
                if (isLoading) {
                    CircularProgressIndicator(modifier = Modifier.size(18.dp), strokeWidth = 2.dp, color = MaterialTheme.colorScheme.onPrimary)
                } else {
                    Icon(Icons.Outlined.AutoAwesome, contentDescription = null, modifier = Modifier.size(18.dp))
                    Spacer(Modifier.width(6.dp))
                    Text(strings.generateSuggestion)
                }
            }

            // Side-by-side comparison once generated, with editable proposal
            result?.let { res ->
                var editableSuggestion by remember(res.suggestedText) { mutableStateOf(res.suggestedText) }
                val safety = res.safetyCheck
                val isSafe = safety.isSafe
                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = if (isSafe) StudioSuccessContainer else StudioWarningContainer
                ) {
                    Column(
                        modifier = Modifier.padding(10.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Icon(
                                imageVector = if (isSafe) Icons.Outlined.CheckCircle else Icons.Outlined.WarningAmber,
                                contentDescription = null,
                                tint = if (isSafe) StudioSuccess else StudioWarning,
                                modifier = Modifier.size(18.dp)
                            )
                            Text(
                                text = if (isSafe) strings.sensitiveSafe else strings.sensitiveWarning,
                                style = MaterialTheme.typography.labelMedium,
                                color = if (isSafe) StudioSuccess else StudioWarning
                            )
                        }
                        if (!isSafe) {
                            val details = buildList {
                                if (safety.missingNumbers.isNotEmpty()) add("أرقام: ${safety.missingNumbers.joinToString("، ")}")
                                if (safety.missingDates.isNotEmpty()) add("تواريخ: ${safety.missingDates.joinToString("، ")}")
                                if (safety.missingAmounts.isNotEmpty()) add("مبالغ: ${safety.missingAmounts.joinToString("، ")}")
                                if (safety.missingProtectedTerms.isNotEmpty()) add("مصطلحات: ${safety.missingProtectedTerms.joinToString("، ")}")
                            }.joinToString(" • ")
                            if (details.isNotBlank()) {
                                Text(
                                    text = details,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = StudioWarning
                                )
                            }
                        }
                    }
                }

                Surface(
                    modifier = Modifier.fillMaxWidth(),
                    shape = RoundedCornerShape(10.dp),
                    color = MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f)
                ) {
                    Column(Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(strings.originalTextLabel, style = MaterialTheme.typography.labelMedium, color = MaterialTheme.colorScheme.primary)
                        Text(res.originalText, style = MaterialTheme.typography.bodySmall)
                    }
                }
                OutlinedTextField(
                    value = editableSuggestion,
                    onValueChange = { editableSuggestion = it },
                    label = { Text(strings.suggestedTextLabel) },
                    minLines = 3,
                    maxLines = 8,
                    modifier = Modifier.fillMaxWidth()
                )

                Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    OutlinedButton(onClick = onDismiss, modifier = Modifier.weight(1f).height(48.dp)) {
                        Text(strings.rejectChange)
                    }
                    Button(
                        onClick = { onAccept(editableSuggestion) },
                        enabled = editableSuggestion.isNotBlank(),
                        modifier = Modifier.weight(1f).height(48.dp)
                    ) {
                        Text(strings.acceptChange)
                    }
                }
            }

            Spacer(Modifier.height(24.dp))
        }
    }
}
