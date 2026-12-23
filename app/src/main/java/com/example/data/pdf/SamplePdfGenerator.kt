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
 * Generates a clearly labeled synthetic layout fixture; it contains no OCR results or real metrics.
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

        // Page 1: Synthetic bilingual layout fixture with headings, paragraph, table, and quote.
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
            "نموذج اختبار تخطيط المستندات — Sample Layout Fixture",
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
            "Document synthétique de test • لا يمثل تقريراً أو نتائج فعلية",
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
            "هذا ملف اصطناعي لاختبار عرض العربية والفرنسية واتجاه النص والجداول. لا يحتوي على نتائج OCR أو قياسات أداء حقيقية، ولا يمثل معلومات إدارية أو مالية.",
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
            "2. عناصر اختبار الجدول — Table Layout Fixture",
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
            listOf("الحالة", "غير متاح", "غير متاح", "العنصر / Élément"),
            listOf("اختبار", "نص عربي", "Texte", "نص مختلط"),
            listOf("اختبار", "جدول", "Tableau", "بنية جدول"),
            listOf("اختبار", "OCR غير مهيأ", "Non configuré", "حالة الخدمة")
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
            "3. عناصر تخطيط توضيحية — لا تمثل نتائج معالجة",
            displayFont,
            14f,
            Color.parseColor("#0F3D3E"),
            40f,
            584f,
            pageW - 80f,
            Layout.Alignment.ALIGN_NORMAL
        )
        listOf("فقرة نصية", "جدول ثنائي اللغة", "صفحة توضيحية").forEachIndexed { i, label ->
            val by = 626f + i * 34f
            c1.drawRoundRect(
                RectF(40f, by, pageW - 40f, by + 24f),
                6f,
                6f,
                Paint().apply { color = Color.parseColor(if (i % 2 == 0) "#E3DDD2" else "#EEF4F3") }
            )
            drawRtlText(
                c1,
                label,
                arabicFont,
                10.5f,
                Color.parseColor("#2A3434"),
                48f,
                by + 2f,
                pageW - 96f,
                Layout.Alignment.ALIGN_CENTER
            )
        }

        drawRtlText(
            c1,
            "صفحة 1 من 2 • ملف اختبار اصطناعي",
            arabicFont,
            9.5f,
            Color.parseColor("#6D7A79"),
            40f,
            795f,
            pageW - 80f,
            Layout.Alignment.ALIGN_CENTER
        )
        pdf.finishPage(page1)

        // Page 2: Mixed Arabic / French sample instructions.
        val page2 = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, 2).create())
        val c2 = page2.canvas
        c2.drawColor(Color.parseColor("#FAF8F4"))
        c2.drawRect(0f, 0f, pageW.toFloat(), 10f, barPaint)

        drawRtlText(
            c2,
            "4. ملاحظات استخدام النموذج — Notes de test",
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
            "• هذا المحتوى اصطناعي لاختبار اتصال الحروف العربية واتجاه RTL.\n" +
                "• لا توجد أرقام ثقة أو نتائج OCR حقيقية في هذا الملف.\n" +
                "• يمكن استخدامه لمراجعة شكل الفقرات والجداول فقط.\n" +
                "• Ce document sert uniquement à vérifier la mise en page bilingue.",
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
            "تاريخ المعالجة — غير متاح / Date non spécifiée",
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
            "تنبيه: هذا الملف الاصطناعي لا يعرض مخرجات OCR ولا يمثل تقريراً واقعياً. / Fichier synthétique, sans résultats OCR.",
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
            "صفحة 2 من 2 • ملف اختبار اصطناعي",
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
        return PdfProcessor.inspectLocalPdf(file, "نموذج_اختبار_تخطيط_اصطناعي.pdf")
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
