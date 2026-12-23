package com.example.data.pdf

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RectF
import android.graphics.Typeface
import android.graphics.pdf.PdfDocument
import android.text.Layout
import android.text.StaticLayout
import android.text.TextDirectionHeuristics
import android.text.TextPaint
import androidx.core.content.res.ResourcesCompat
import com.example.R
import java.io.File
import java.io.FileOutputStream

/**
 * Generates a real bilingual Arabic/French/English 2-page PDF document on disk
 * so users can test the complete pipeline immediately without external downloads.
 */
object SamplePdfGenerator {

    fun generateArabicSamplePdf(context: Context, projectId: String): PdfInspectionResult {
        val dir = PdfProcessor.projectDir(context, projectId)
        val file = File(dir, "original.pdf")

        val arabicFont = ResourcesCompat.getFont(context, R.font.ibm_plex_sans_arabic) ?: Typeface.DEFAULT
        val displayFont = ResourcesCompat.getFont(context, R.font.cairo) ?: Typeface.DEFAULT_BOLD

        val pdf = PdfDocument()
        val pageW = 595
        val pageH = 842

        // Page 1: Official Bilingual Report with Headings, Paragraph, Table, and Quote
        val page1 = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 1).create())
        val c1 = page1.canvas
        c1.drawColor(Color.parseColor("#FAF8F4"))

        // Header bar
        val barPaint = Paint().apply { color = Color.parseColor("#0F3D3E") }
        c1.drawRect(0f, 0f, pageW.toFloat(), 14f, barPaint)
        val goldPaint = Paint().apply { color = Color.parseColor("#B7791F") }
        c1.drawRect(pageW - 140f, 14f, pageW.toFloat(), 18f, goldPaint)

        drawRtlText(
            c1,
            "تقرير التحول الرقمي والأرشفة الذكية — 2026",
            displayFont,
            21f,
            Color.parseColor("#0F3D3E"),
            40f,
            52f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        drawRtlText(
            c1,
            "Rapport Annuel de Transformation Numérique • مرجع: WRQ-2026-041",
            arabicFont,
            11f,
            Color.parseColor("#5A6968"),
            40f,
            92f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )

        val linePaint = Paint().apply {
            color = Color.parseColor("#D5CEC2")
            strokeWidth = 1.2f
        }
        c1.drawLine(40f, 120f, pageW - 40f, 120f, linePaint)

        drawRtlText(
            c1,
            "1. الملخص التنفيذي",
            displayFont,
            15f,
            Color.parseColor("#0F3D3E"),
            40f,
            138f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        drawRtlText(
            c1,
            "يستعرض هذا التقرير نتائج مشروع رقمنة 14,250 وثيقة إدارية خلال الربع الأول من سنة 2026، بنسبة دقة تعرّف بلغت 94.8% للمستندات العربية والفرنسية المختلطة. ساهمت إعادة البناء الرقمي في تقليص زمن البحث داخل الأرشيف بنسبة 72% مع حفظ كامل الجداول والبيانات المالية والأرقام المرجعية.",
            arabicFont,
            12f,
            Color.parseColor("#212B2B"),
            40f,
            168f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )

        // Draw Table
        drawRtlText(
            c1,
            "2. مؤشرات الأداء المالي والتشغيلي",
            displayFont,
            15f,
            Color.parseColor("#0F3D3E"),
            40f,
            262f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        val tableTop = 294f
        val colWidths = floatArrayOf(115f, 115f, 115f, 170f) // LTR order, RTL header visually right-to-left
        val rows = listOf(
            listOf("التغيير", "2026", "2025", "المؤشر / Indicateur"),
            listOf("+28%", "14,250", "11,130", "الصفحات المعالجة"),
            listOf("+5.4%", "94.8%", "89.4%", "دقة النصوص العربية"),
            listOf("-34%", "18,400 د.م", "27,900 د.م", "تكلفة الأرشفة")
        )
        val rowH = 38f
        val borderPaint = Paint().apply {
            color = Color.parseColor("#B9C9C8")
            style = Paint.Style.STROKE
            strokeWidth = 1f
        }
        val headerBg = Paint().apply { color = Color.parseColor("#0F3D3E") }
        val altBg = Paint().apply { color = Color.parseColor("#EEF4F3") }
        val whiteBg = Paint().apply { color = Color.WHITE }

        rows.forEachIndexed { rIdx, cells ->
            val y = tableTop + rIdx * rowH
            var x = 40f
            cells.forEachIndexed { cIdx, cellText ->
                val rect = RectF(x, y, x + colWidths[cIdx], y + rowH)
                val bg = when {
                    rIdx == 0 -> headerBg
                    rIdx % 2 == 1 -> whiteBg
                    else -> altBg
                }
                c1.drawRect(rect, bg)
                c1.drawRect(rect, borderPaint)
                drawRtlText(
                    c1,
                    cellText,
                    if (rIdx == 0) displayFont else arabicFont,
                    11f,
                    if (rIdx == 0) Color.WHITE else Color.parseColor("#1D2626"),
                    x + 6f,
                    y + 10f,
                    colWidths[cIdx] - 12f,
                    Layout.Alignment.ALIGN_CENTER
                )
                x += colWidths[cIdx]
            }
        }

        // Quote block
        val quoteRect = RectF(40f, 476f, pageW - 40f, 558f)
        c1.drawRoundRect(quoteRect, 10f, 10f, Paint().apply { color = Color.parseColor("#F4ECE0") })
        c1.drawRect(pageW - 46f, 476f, pageW - 40f, 558f, goldPaint)
        drawRtlText(
            c1,
            "«الهدف من إعادة بناء المستندات ليس مجرد تحويل الصور إلى نص خام، بل استعادة البنية المنطقية والجمالية مع صيانة تامة للمعلومة الأصلية.»",
            arabicFont,
            12f,
            Color.parseColor("#422E10"),
            56f,
            494f,
            pageW - 116f,
            Layout.Alignment.ALIGN_NORMAL
        )

        // Chart graphic block
        drawRtlText(
            c1,
            "3. توزيع جودة التحويل حسب نوع الصفحات",
            displayFont,
            14f,
            Color.parseColor("#0F3D3E"),
            40f,
            584f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        val chartBars = listOf(
            Triple("نصوص رقمية", 0.96f, "#0F3D3E"),
            Triple("جداول مالية", 0.89f, "#2F5E6B"),
            Triple("مسح هاتفي", 0.81f, "#B7791F")
        )
        chartBars.forEachIndexed { i, (label, ratio, hex) ->
            val by = 626f + i * 38f
            c1.drawRoundRect(
                RectF(40f, by, 390f, by + 20f),
                6f,
                6f,
                Paint().apply { color = Color.parseColor("#E3DDD2") }
            )
            val fillW = 350f * ratio
            c1.drawRoundRect(
                RectF(390f - fillW, by, 390f, by + 20f),
                6f,
                6f,
                Paint().apply { color = Color.parseColor(hex) }
            )
            drawRtlText(
                c1,
                "$label (${(ratio * 100).toInt()}%)",
                arabicFont,
                10.5f,
                Color.parseColor("#2A3434"),
                402f,
                by + 2f,
                153f,
                Layout.Alignment.ALIGN_NORMAL
            )
        }

        drawRtlText(
            c1,
            "صفحة 1 من 2 • مشروع ورق ستوديو",
            arabicFont,
            9.5f,
            Color.parseColor("#6D7A79"),
            40f,
            795f,
            pageW - 80f,
            Layout.Alignment.ALIGN_CENTER
        )
        pdf.finishPage(page1)

        // Page 2: Mixed Arabic / French Recommendations & Action Items
        val page2 = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 2).create())
        val c2 = page2.canvas
        c2.drawColor(Color.parseColor("#FAF8F4"))
        c2.drawRect(0f, 0f, pageW.toFloat(), 10f, barPaint)

        drawRtlText(
            c2,
            "4. التوصيات وخطة التنفيذ — Plan d'action",
            displayFont,
            18f,
            Color.parseColor("#0F3D3E"),
            40f,
            46f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        drawRtlText(
            c2,
            "• اعتماد التحسين المسبق للصور لإزالة الظلال وتوحيد الإضاءة قبل مرحلة التعرّف الضوئي.\n" +
                "• مراجعة الخلايا ذات درجة الثقة المنخفضة في الجداول المالية والمبالغ المرجعية.\n" +
                "• الحفاظ على النسخة الأصلية من كل ملف PDF دون تعديل، والعمل على نسخة رقمية مستقلة.\n" +
                "• Vérifier la compatibilité des polices arabes et françaises lors de l'export PDF final.",
            arabicFont,
            12.5f,
            Color.parseColor("#212B2B"),
            40f,
            92f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        drawRtlText(
            c2,
            "الجدول الزمني للتسليم — 15 مايو 2026",
            displayFont,
            14f,
            Color.parseColor("#B7791F"),
            40f,
            250f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        drawRtlText(
            c2,
            "Note de bas de page: جميع الأرقام والبيانات الواردة في هذا النموذج التوضيحي قابلة للتعديل وإعادة الصياغة والتصدير إلى PDF وDOCX وHTML وMarkdown.",
            arabicFont,
            10.5f,
            Color.parseColor("#5A6968"),
            40f,
            720f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        drawRtlText(
            c2,
            "صفحة 2 من 2 • مشروع ورق ستوديو",
            arabicFont,
            9.5f,
            Color.parseColor("#6D7A79"),
            40f,
            795f,
            pageW - 80f,
            Layout.Alignment.ALIGN_CENTER
        )
        pdf.finishPage(page2)

        FileOutputStream(file).use { pdf.writeTo(it) }
        pdf.close()
        return PdfProcessor.inspectLocalPdf(file, "تقرير_التحول_الرقمي_2026.pdf")
    }

    private fun drawRtlText(
        canvas: Canvas,
        text: String,
        typeface: Typeface,
        textSize: Float,
        color: Int,
        x: Float,
        y: Float,
        width: Float,
        alignment: Layout.Alignment
    ) {
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            this.typeface = typeface
            this.textSize = textSize
            this.color = color
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.toInt().coerceAtLeast(20))
            .setAlignment(alignment)
            .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_RTL)
            .setLineSpacing(2f, 1.25f)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
    }
}
