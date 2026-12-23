package com.example.data.ai

import com.example.data.quality.QualityEngine
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockStyle
import com.example.domain.model.BlockType
import com.example.domain.model.BoundingBox
import com.example.domain.model.DocumentBlock
import com.example.domain.model.PageType
import com.example.domain.model.RewriteMode
import com.example.domain.model.RewriteRequest
import com.example.domain.model.RewriteResult
import com.example.domain.model.TableData
import com.example.domain.model.TextDirection

/**
 * Provider-agnostic AI interface for document OCR/layout understanding and rewriting.
 * When Firebase AI Logic is declined, [LocalPlaceholderAiRepository] supplies clearly
 * labeled sample responses so the full document editing pipeline remains functional.
 */
interface DocumentAiRepository {
    val isLiveAiConnected: Boolean
    val statusNotice: String

    suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock>

    suspend fun rewriteText(request: RewriteRequest): RewriteResult
}

/**
 * Clearly labeled placeholder implementation used while Firebase AI Logic is disabled.
 * Never fabricates live AI claims or contacts external endpoints.
 */
class LocalPlaceholderAiRepository : DocumentAiRepository {
    override val isLiveAiConnected: Boolean = false

    override val statusNotice: String =
        "وضع المعاينة المحلية: تتطلب ميزات OCR الذكي وإعادة الصياغة تفعيل Firebase AI Logic للاتصال بـ Gemini."

    override suspend fun extractStructuredBlocks(
        pageIndex: Int,
        pageType: PageType,
        selectedLanguages: List<String>,
        isBuiltInSample: Boolean,
        sourceFileName: String
    ): List<DocumentBlock> {
        val primaryLang = selectedLanguages.firstOrNull() ?: "ar"
        val isRtl = primaryLang == "ar"
        val dir = if (isRtl) TextDirection.RTL else TextDirection.LTR

        if (isBuiltInSample && pageIndex == 0) {
            return listOf(
                DocumentBlock(
                    type = BlockType.HEADING_1,
                    text = "تقرير التحول الرقمي والأرشفة الذكية — 2026",
                    originalText = "تقرير التحول الرقمي والأرشفة الذكية — 2026",
                    language = "ar",
                    confidence = 0.98f,
                    readingOrder = 0,
                    boundingBox = BoundingBox(0.06f, 0.06f, 0.94f, 0.12f),
                    style = BlockStyle(fontSizeSp = 21f, isBold = true, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.HEADER,
                    text = "Rapport Annuel de Transformation Numérique • مرجع: WRQ-2026-041",
                    originalText = "Rapport Annuel de Transformation Numérique • مرجع: WRQ-2026-041",
                    language = "fr",
                    confidence = 0.95f,
                    readingOrder = 1,
                    boundingBox = BoundingBox(0.06f, 0.12f, 0.94f, 0.15f),
                    style = BlockStyle(fontSizeSp = 11.5f, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.HEADING_2,
                    text = "1. الملخص التنفيذي",
                    originalText = "1. الملخص التنفيذي",
                    language = "ar",
                    confidence = 0.97f,
                    readingOrder = 2,
                    boundingBox = BoundingBox(0.06f, 0.17f, 0.94f, 0.21f),
                    style = BlockStyle(fontSizeSp = 16f, isBold = true, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.PARAGRAPH,
                    text = "يستعرض هذا التقرير نتائج مشروع رقمنة 14,250 وثيقة إدارية خلال الربع الأول من سنة 2026، بنسبة دقة تعرّف بلغت 94.8% للمستندات العربية والفرنسية المختلطة. ساهمت إعادة البناء الرقمي في تقليص زمن البحث داخل الأرشيف بنسبة 72% مع حفظ كامل الجداول والبيانات المالية والأرقام المرجعية.",
                    originalText = "يستعرض هذا التقرير نتائج مشروع رقمنة 14,250 وثيقة إدارية خلال الربع الأول من سنة 2026، بنسبة دقة تعرّف بلغت 94.8% للمستندات العربية والفرنسية المختلطة. ساهمت إعادة البناء الرقمي في تقليص زمن البحث داخل الأرشيف بنسبة 72% مع حفظ كامل الجداول والبيانات المالية والأرقام المرجعية.",
                    language = "ar",
                    confidence = 0.94f,
                    readingOrder = 3,
                    boundingBox = BoundingBox(0.06f, 0.22f, 0.94f, 0.34f),
                    style = BlockStyle(fontSizeSp = 13.5f, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.HEADING_2,
                    text = "2. مؤشرات الأداء المالي والتشغيلي",
                    originalText = "2. مؤشرات الأداء المالي والتشغيلي",
                    language = "ar",
                    confidence = 0.96f,
                    readingOrder = 4,
                    boundingBox = BoundingBox(0.06f, 0.35f, 0.94f, 0.38f),
                    style = BlockStyle(fontSizeSp = 16f, isBold = true, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.TABLE,
                    text = "جدول مؤشرات الأداء 2025 - 2026",
                    originalText = "جدول مؤشرات الأداء 2025 - 2026",
                    language = "ar",
                    confidence = 0.82f, // Intentionally lower to showcase quality-review highlighting
                    readingOrder = 5,
                    boundingBox = BoundingBox(0.06f, 0.39f, 0.94f, 0.56f),
                    style = BlockStyle(fontSizeSp = 12f, alignment = BlockAlignment.CENTER, direction = TextDirection.RTL),
                    tableData = TableData(
                        hasHeaderRow = true,
                        isRtl = true,
                        rows = listOf(
                            listOf("المؤشر / Indicateur", "2025", "2026", "التغيير"),
                            listOf("الصفحات المعالجة", "11,130", "14,250", "+28%"),
                            listOf("دقة النصوص العربية", "89.4%", "94.8%", "+5.4%"),
                            listOf("تكلفة الأرشفة", "27,900 د.م", "18,400 د.م", "-34%")
                        )
                    ),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.QUOTE,
                    text = "الهدف من إعادة بناء المستندات ليس مجرد تحويل الصور إلى نص خام، بل استعادة البنية المنطقية والجمالية مع صيانة تامة للمعلومة الأصلية.",
                    originalText = "الهدف من إعادة بناء المستندات ليس مجرد تحويل الصور إلى نص خام، بل استعادة البنية المنطقية والجمالية مع صيانة تامة للمعلومة الأصلية.",
                    language = "ar",
                    confidence = 0.96f,
                    readingOrder = 6,
                    boundingBox = BoundingBox(0.06f, 0.58f, 0.94f, 0.67f),
                    style = BlockStyle(fontSizeSp = 13f, isItalic = true, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                )
            )
        }

        if (isBuiltInSample && pageIndex == 1) {
            return listOf(
                DocumentBlock(
                    type = BlockType.HEADING_1,
                    text = "4. التوصيات وخطة التنفيذ — Plan d'action",
                    originalText = "4. التوصيات وخطة التنفيذ — Plan d'action",
                    language = "ar",
                    confidence = 0.97f,
                    readingOrder = 0,
                    boundingBox = BoundingBox(0.06f, 0.06f, 0.94f, 0.12f),
                    style = BlockStyle(fontSizeSp = 19f, isBold = true, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.BULLET_LIST,
                    text = "اعتماد التحسين المسبق للصور لإزالة الظلال وتوحيد الإضاءة قبل مرحلة التعرّف الضوئي.\n" +
                        "مراجعة الخلايا ذات درجة الثقة المنخفضة في الجداول المالية والمبالغ المرجعية.\n" +
                        "الحفاظ على النسخة الأصلية من كل ملف PDF دون تعديل، والعمل على نسخة رقمية مستقلة.\n" +
                        "Vérifier la compatibilité des polices arabes et françaises lors de l'export PDF final.",
                    originalText = "اعتماد التحسين المسبق للصور لإزالة الظلال وتوحيد الإضاءة قبل مرحلة التعرّف الضوئي.\n" +
                        "مراجعة الخلايا ذات درجة الثقة المنخفضة في الجداول المالية والمبالغ المرجعية.\n" +
                        "الحفاظ على النسخة الأصلية من كل ملف PDF دون تعديل، والعمل على نسخة رقمية مستقلة.\n" +
                        "Vérifier la compatibilité des polices arabes et françaises lors de l'export PDF final.",
                    language = "ar",
                    confidence = 0.91f,
                    readingOrder = 1,
                    boundingBox = BoundingBox(0.06f, 0.14f, 0.94f, 0.36f),
                    style = BlockStyle(fontSizeSp = 13.5f, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.HEADING_3,
                    text = "الجدول الزمني للتسليم — 15 مايو 2026",
                    originalText = "الجدول الزمني للتسليم — 15 مايو 2026",
                    language = "ar",
                    confidence = 0.95f,
                    readingOrder = 2,
                    boundingBox = BoundingBox(0.06f, 0.38f, 0.94f, 0.43f),
                    style = BlockStyle(fontSizeSp = 14.5f, isBold = true, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                ),
                DocumentBlock(
                    type = BlockType.FOOTNOTE,
                    text = "Note de bas de page: جميع الأرقام والبيانات الواردة في هذا النموذج التوضيحي قابلة للتعديل وإعادة الصياغة والتصدير إلى PDF وDOCX وHTML وMarkdown.",
                    originalText = "Note de bas de page: جميع الأرقام والبيانات الواردة في هذا النموذج التوضيحي قابلة للتعديل وإعادة الصياغة والتصدير إلى PDF وDOCX وHTML وMarkdown.",
                    language = "ar",
                    confidence = 0.93f,
                    readingOrder = 3,
                    boundingBox = BoundingBox(0.06f, 0.84f, 0.94f, 0.92f),
                    style = BlockStyle(fontSizeSp = 11f, direction = TextDirection.RTL),
                    sourceNote = "placeholder_sample"
                )
            )
        }

        // For user-imported PDFs while Firebase AI Logic is disabled:
        // Create an honest, clearly labeled editable placeholder structure so the user can edit & export immediately.
        val pageTitle = if (isRtl) {
            "الصفحة ${pageIndex + 1} — $sourceFileName"
        } else {
            "Page ${pageIndex + 1} — $sourceFileName"
        }
        val noticeBody = if (isRtl) {
            "[محتوى تجريبي — يتطلب Firebase AI Logic]\nتم استيراد الصفحة رقم ${pageIndex + 1} وتحسين صورتها محلياً بنجاح (تصنيف الصفحة: ${pageType.name}). " +
                "لاستخراج النصوص الحقيقية والجداول تلقائياً من الصور عبر Gemini، يمكنك تفعيل Firebase AI Logic أو تعديل هذه الكتلة وإدخال محتواك يدوياً الآن."
        } else {
            "[Placeholder Output — Requires Firebase AI Logic]\nPage ${pageIndex + 1} was imported and enhanced locally (classification: ${pageType.name}). " +
                "To extract live text and tables automatically via Gemini, enable Firebase AI Logic, or edit these blocks manually right now."
        }

        return listOf(
            DocumentBlock(
                type = BlockType.HEADING_1,
                text = pageTitle,
                originalText = pageTitle,
                language = primaryLang,
                confidence = 0.78f,
                readingOrder = 0,
                style = BlockStyle(fontSizeSp = 18f, isBold = true, direction = dir),
                sourceNote = "placeholder_no_firebase"
            ),
            DocumentBlock(
                type = BlockType.PARAGRAPH,
                text = noticeBody,
                originalText = noticeBody,
                language = primaryLang,
                confidence = 0.74f,
                readingOrder = 1,
                style = BlockStyle(fontSizeSp = 13.5f, direction = dir),
                sourceNote = "placeholder_no_firebase"
            )
        )
    }

    override suspend fun rewriteText(request: RewriteRequest): RewriteResult {
        val base = request.originalText.trim()
        val isArabic = request.targetLanguage == "ar" || base.any { it in '\u0600'..'\u06FF' }

        val suggested = when (request.mode) {
            RewriteMode.SHORTEN -> {
                val sentences = base.split(Regex("[.،\n؛]")).map { it.trim() }.filter { it.isNotEmpty() }
                if (sentences.size > 1) sentences.take((sentences.size / 2).coerceAtLeast(1)).joinToString(if (isArabic) "، " else ". ") + "."
                else base
            }
            RewriteMode.SPELL_CHECK, RewriteMode.GRAMMAR -> {
                base.replace(Regex("\\s+"), " ")
                    .replace(" ،", "،")
                    .replace(" .", ".")
                    .replace(" :", ":")
                    .trim()
            }
            RewriteMode.OFFICIAL_ADMIN -> if (isArabic) {
                "في إطار المتابعة الرسمية والمنهجية، يُفيد المحتوى التالي بما يلي: $base"
            } else {
                "Dans un cadre administratif officiel, veuillez noter : $base"
            }
            RewriteMode.ACADEMIC -> if (isArabic) {
                "استناداً إلى المعطيات الواردة في المستند الأصلي، يتضح أن: $base"
            } else {
                "Based on the documented evidence provided, it is established that: $base"
            }
            RewriteMode.SIMPLIFY -> if (isArabic) {
                "بصياغة مبسطة وواضحة: $base"
            } else {
                "In clear, plain terms: $base"
            }
            RewriteMode.EXPAND -> if (isArabic) {
                "$base. وتجدر الإشارة إلى أهمية الحفاظ على دقة جميع الأرقام والمرجعيات الواردة أعلاه أثناء المراجعة والتحرير."
            } else {
                "$base. All numerical figures and references above remain strictly preserved during editorial review."
            }
            else -> base
        }

        val labeled = if (isArabic) {
            "$suggested\n[معاينة محلية — لتوليد صياغة ذكية حية يرجى تفعيل Firebase AI Logic]"
        } else {
            "$suggested\n[Local placeholder — enable Firebase AI Logic for live Gemini rewriting]"
        }

        val safety = QualityEngine.checkSensitivePreservation(base, suggested, request.protectedTerms)
        return RewriteResult(
            originalText = base,
            suggestedText = labeled,
            mode = request.mode,
            isPlaceholder = true,
            notice = statusNotice,
            safetyCheck = safety
        )
    }
}
