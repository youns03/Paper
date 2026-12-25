package com.example.ui.components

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
import androidx.compose.material.icons.outlined.CompareArrows
import androidx.compose.material.icons.outlined.ErrorOutline
import androidx.compose.material.icons.outlined.Verified
import androidx.compose.material.icons.rounded.WarningAmber
import androidx.compose.material3.Button
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.DocumentBlock
import com.example.domain.model.VerificationStatus
import com.example.ui.theme.StudioSuccess
import com.example.ui.theme.StudioWarning

/**
 * Compact badge showing honest OCR verification provenance on every block.
 */
@Composable
fun VerificationStatusPill(
    status: VerificationStatus,
    engineSource: String,
    modifier: Modifier = Modifier
) {
    val (label, tint, icon) = when (status) {
        VerificationStatus.VERIFIED_DIGITAL -> Triple("نص رقمي موثّق", StudioSuccess, Icons.Outlined.Verified)
        VerificationStatus.HIGH_CONFIDENCE -> Triple("ثقة عالية", StudioSuccess, Icons.Outlined.CheckCircle)
        VerificationStatus.NEEDS_REVIEW -> Triple("يحتاج مراجعة", StudioWarning, Icons.Rounded.WarningAmber)
        VerificationStatus.UNREADABLE -> Triple("غير واضح", MaterialTheme.colorScheme.error, Icons.Outlined.ErrorOutline)
        VerificationStatus.UNVERIFIED -> return
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(50),
        color = tint.copy(alpha = 0.14f),
        border = BorderStroke(0.5.dp, tint.copy(alpha = 0.45f))
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 7.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(3.dp)
        ) {
            Icon(icon, contentDescription = null, tint = tint, modifier = Modifier.size(12.dp))
            Text(
                text = if (engineSource.isNotBlank()) "$label • $engineSource" else label,
                style = MaterialTheme.typography.labelSmall,
                color = tint
            )
        }
    }
}

/**
 * Expandable review card shown inside the editor for selected uncertain blocks.
 * Always preserves the raw OCR text and lets the user choose between raw, alternative engine,
 * or safe Arabic suggestion without silently overwriting data.
 */
@Composable
fun BlockVerificationReviewPanel(
    block: DocumentBlock,
    onAcceptText: (String) -> Unit,
    onMarkVerified: () -> Unit,
    modifier: Modifier = Modifier
) {
    val needsAttention = !block.isVerified && (
        block.verificationStatus == VerificationStatus.NEEDS_REVIEW ||
            block.verificationStatus == VerificationStatus.UNREADABLE ||
            block.uncertaintyReasons.isNotEmpty() ||
            block.alternativeText != null ||
            block.suggestedCorrection != null
        )
    if (!needsAttention) return

    val borderColor: Color = if (block.verificationStatus == VerificationStatus.UNREADABLE) {
        MaterialTheme.colorScheme.error
    } else {
        StudioWarning
    }

    Surface(
        modifier = modifier.fillMaxWidth().testTag("block_verification_review_panel"),
        shape = RoundedCornerShape(10.dp),
        color = borderColor.copy(alpha = 0.08f),
        border = BorderStroke(1.dp, borderColor.copy(alpha = 0.45f))
    ) {
        Column(
            modifier = Modifier.padding(10.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp)
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(6.dp)
            ) {
                Icon(
                    imageVector = Icons.Outlined.CompareArrows,
                    contentDescription = null,
                    tint = borderColor,
                    modifier = Modifier.size(16.dp)
                )
                Text(
                    text = "مراجعة دقة التعرّف (جودة الصورة: ${(block.imageQualityScore * 100).toInt()}%)",
                    style = MaterialTheme.typography.labelMedium,
                    fontWeight = FontWeight.Bold,
                    color = borderColor
                )
            }

            block.uncertaintyReasons.forEach { reason ->
                Text(
                    text = "• $reason",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurface
                )
            }

            if (block.rawOcrText.isNotBlank() && block.rawOcrText != block.text) {
                Text(
                    text = "النص الخام من OCR: ${block.rawOcrText}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }

            block.alternativeText?.takeIf { it.isNotBlank() }?.let { alt ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "قراءة المحرك الثاني:",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(alt, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = { onAcceptText(alt) },
                            modifier = Modifier.align(Alignment.End).testTag("accept_alt_engine_button")
                        ) {
                            Text("اعتماد قراءة المحرك الثاني", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            block.suggestedCorrection?.takeIf { it.isNotBlank() }?.let { suggestion ->
                Surface(
                    shape = RoundedCornerShape(8.dp),
                    color = MaterialTheme.colorScheme.surface
                ) {
                    Column(
                        modifier = Modifier.fillMaxWidth().padding(8.dp),
                        verticalArrangement = Arrangement.spacedBy(4.dp)
                    ) {
                        Text(
                            text = "تصحيح عربي آمن مقترح (دون تغيير الأرقام أو التواريخ):",
                            style = MaterialTheme.typography.labelSmall,
                            fontWeight = FontWeight.SemiBold,
                            color = MaterialTheme.colorScheme.primary
                        )
                        Text(suggestion, style = MaterialTheme.typography.bodySmall)
                        OutlinedButton(
                            onClick = { onAcceptText(suggestion) },
                            modifier = Modifier.align(Alignment.End).testTag("accept_safe_suggestion_button")
                        ) {
                            Text("تطبيق الاقتراح", style = MaterialTheme.typography.labelSmall)
                        }
                    }
                }
            }

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.End
            ) {
                Button(
                    onClick = onMarkVerified,
                    modifier = Modifier.testTag("mark_block_verified_button")
                ) {
                    Text("اعتماد النص الحالي", style = MaterialTheme.typography.labelMedium)
                }
            }
        }
    }
}
