package com.example.data.export

import android.content.Context
import android.graphics.BitmapFactory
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
import com.example.data.ocr.ExtractionCompletenessValidator
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockType
import com.example.domain.model.DesignTemplate
import com.example.domain.model.DocumentBlock
import com.example.domain.model.ExportFormat
import com.example.domain.model.ExportQuality
import com.example.domain.model.ExportResult
import com.example.domain.model.ExportSettings
import com.example.domain.model.ExportVerificationResult
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TemplateCatalog
import com.example.domain.model.TextDirection
import java.io.File
import java.io.FileOutputStream
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

/**
 * Produces real digital documents in PDF, DOCX (OOXML), HTML, Markdown, and JSON.
 * Supports Arabic RTL shaping, mixed BiDi text, styled tables, headers/footers, and pagination.
 */
object DocumentExporter {

    fun export(
        context: Context,
        document: ProjectDocument,
        settings: ExportSettings,
        documentJson: String
    ): ExportResult {
        val effectiveMode = if (settings.format == ExportFormat.PDF) {
            settings.exportModeOverride ?: document.reconstructionMode
        } else {
            document.reconstructionMode
        }
        // Hard guard: never export an empty, incomplete, or image-substituted document.
        ExtractionCompletenessValidator.requireCanExport(document, effectiveMode)

        val exportsDir = File(context.filesDir, "exports").apply { mkdirs() }
        val safeBase = document.metadata.title
            .replace(Regex("[\\\\/:*?\"<>|\\s]+"), "_")
            .trim('_')
            .ifBlank { "waraq_document" }
            .take(48)
        val fileName = "${safeBase}_rebuilt.${settings.format.extension}"
        val outFile = File(exportsDir, fileName)

        val template = TemplateCatalog.byId(settings.templateId)

        var verification: ExportVerificationResult? = null
        val pageCount = when (settings.format) {
            ExportFormat.PDF -> {
                val tmpFile = File(exportsDir, "${fileName}.tmp")
                if (tmpFile.exists()) tmpFile.delete()
                try {
                    val pages = PdfBoxArabicExporter.exportPdf(
                        context = context,
                        document = document,
                        template = template,
                        settings = settings,
                        effectiveMode = effectiveMode,
                        outFile = tmpFile
                    )
                    val engineLabel = if (effectiveMode == ReconstructionMode.PRESERVE_ORIGINAL) {
                        "pdfbox-android:2.0.27.0 (overlay)"
                    } else {
                        "pdfbox-android:2.0.27.0 (reflow)"
                    }
                    val ver = PdfExportVerifier.verify(
                        context = context,
                        pdfFile = tmpFile,
                        document = document,
                        expectedOutputPages = pages,
                        engineUsed = engineLabel
                    )
                    if (!ver.passed) {
                        tmpFile.delete()
                        throw ExportVerificationException(ver)
                    }
                    if (outFile.exists()) outFile.delete()
                    if (!tmpFile.renameTo(outFile)) {
                        tmpFile.copyTo(outFile, overwrite = true)
                        tmpFile.delete()
                    }
                    verification = ver
                    pages
                } catch (err: Exception) {
                    if (tmpFile.exists()) tmpFile.delete()
                    throw err
                }
            }
            ExportFormat.DOCX -> {
                exportDocx(document, template, settings, outFile)
                document.pages.size.coerceAtLeast(1)
            }
            ExportFormat.HTML -> {
                outFile.writeText(buildHtml(document, template, settings), Charsets.UTF_8)
                document.pages.size.coerceAtLeast(1)
            }
            ExportFormat.MARKDOWN -> {
                outFile.writeText(buildMarkdown(document), Charsets.UTF_8)
                document.pages.size.coerceAtLeast(1)
            }
            ExportFormat.JSON -> {
                outFile.writeText(documentJson, Charsets.UTF_8)
                document.pages.size.coerceAtLeast(1)
            }
        }

        return ExportResult(
            filePath = outFile.absolutePath,
            fileName = fileName,
            format = settings.format,
            sizeBytes = outFile.length(),
            pageCount = pageCount,
            verification = verification
        )
    }

    private fun resolveTypeface(context: Context, fontKey: String): Typeface {
        val resId = when (fontKey) {
            "amiri" -> R.font.amiri
            "cairo" -> R.font.cairo
            "jakarta" -> R.font.plus_jakarta_sans
            else -> R.font.ibm_plex_sans_arabic
        }
        return ResourcesCompat.getFont(context, resId) ?: Typeface.DEFAULT
    }

    /**
     * Rebuilds an editable PDF using OCR geometry. This keeps each source page as one output
     * page and positions text/table/image blocks in their normalized bounding boxes. It is an
     * approximation of the source layout, not a pixel-identical reproduction.
     */
    private fun exportPositionedPdf(
        context: Context,
        document: ProjectDocument,
        template: DesignTemplate,
        settings: ExportSettings,
        outFile: File
    ): Int {
        val pdf = PdfDocument()
        val baseShort = minOf(settings.pageSize.widthPt, settings.pageSize.heightPt)
        val baseLong = maxOf(settings.pageSize.widthPt, settings.pageSize.heightPt)
        val margin = 18f
        val headingTypeface = resolveTypeface(context, template.headingFontKey)
        val bodyTypeface = resolveTypeface(context, template.bodyFontKey)
        val headingColor = Color.parseColor(template.primaryHex)
        val bodyColor = Color.parseColor(template.bodyTextHex)
        val tableHeaderColor = Color.parseColor(template.tableHeaderBgHex)
        val tableBorderColor = Color.parseColor(template.tableBorderHex)
        val headerSpace = if (settings.includeHeadersFooters) 24f else 0f
        val footerSpace = if (settings.includeHeadersFooters || settings.includePageNumbers) 24f else 0f

        document.pages.sortedBy { it.pageIndex }.forEachIndexed { pageNumberIndex, page ->
            val landscape = page.widthPx > page.heightPx
            val pageW = if (landscape) baseLong else baseShort
            val pageH = if (landscape) baseShort else baseLong
            val pageNumber = pageNumberIndex + 1
            val outputPage = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber).create())
            val canvas = outputPage.canvas
            canvas.drawColor(Color.WHITE)

            if (settings.includeHeadersFooters) {
                drawTextBlock(
                    canvas, document.metadata.title, bodyTypeface, 8.5f, Color.GRAY,
                    margin, 7f, (pageW - margin * 2).toInt(),
                    Layout.Alignment.ALIGN_NORMAL, TextDirection.AUTO
                )
                canvas.drawLine(
                    margin, margin, pageW - margin, margin,
                    Paint(Paint.ANTI_ALIAS_FLAG).apply {
                        color = tableBorderColor
                        strokeWidth = 0.5f
                    }
                )
            }

            val contentLeft = margin
            val contentTop = margin + headerSpace
            val contentWidth = (pageW - margin * 2f).coerceAtLeast(40f)
            val contentHeight = (pageH - margin * 2f - headerSpace - footerSpace).coerceAtLeast(40f)

            page.blocks.sortedBy { it.readingOrder }.forEach { block ->
                val bounds = block.boundingBox
                val leftFraction = bounds.left.coerceIn(0f, 1f)
                val topFraction = bounds.top.coerceIn(0f, 1f)
                val rightFraction = bounds.right.coerceIn(leftFraction, 1f)
                val bottomFraction = bounds.bottom.coerceIn(topFraction, 1f)
                val left = contentLeft + leftFraction * contentWidth
                val top = contentTop + topFraction * contentHeight
                val right = contentLeft + rightFraction * contentWidth
                val bottom = contentTop + bottomFraction * contentHeight
                val boxWidth = (right - left).coerceAtLeast(18f)
                val boxHeight = (bottom - top).coerceAtLeast(10f)
                val box = RectF(left, top, left + boxWidth, top + boxHeight)

                when (block.type) {
                    BlockType.TABLE -> {
                        val table = block.tableData
                        if (table != null && table.rows.isNotEmpty()) {
                            val columnCount = table.rows.maxOf { it.size }.coerceAtLeast(1)
                            val rowHeight = boxHeight / table.rows.size.coerceAtLeast(1)
                            val columnWidth = boxWidth / columnCount
                            val border = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                color = tableBorderColor
                                style = Paint.Style.STROKE
                                strokeWidth = 0.6f
                            }
                            table.rows.forEachIndexed { rowIndex, row ->
                                val orderedCells = if (table.isRtl) row.reversed() else row
                                for (columnIndex in 0 until columnCount) {
                                    val cell = RectF(
                                        box.left + columnIndex * columnWidth,
                                        box.top + rowIndex * rowHeight,
                                        box.left + (columnIndex + 1) * columnWidth,
                                        box.top + (rowIndex + 1) * rowHeight
                                    )
                                    val isHeader = table.hasHeaderRow && rowIndex == 0
                                    canvas.drawRect(
                                        cell,
                                        Paint(Paint.ANTI_ALIAS_FLAG).apply {
                                            color = if (isHeader) tableHeaderColor else Color.WHITE
                                        }
                                    )
                                    canvas.drawRect(cell, border)
                                    val cellText = orderedCells.getOrNull(columnIndex).orEmpty()
                                    val fontSize = (rowHeight * 0.42f).coerceIn(5.5f, 9.5f)
                                    canvas.save()
                                    canvas.clipRect(cell.left + 2f, cell.top + 1f, cell.right - 2f, cell.bottom - 1f)
                                    drawTextBlock(
                                        canvas,
                                        cellText,
                                        if (isHeader) headingTypeface else bodyTypeface,
                                        fontSize,
                                        if (isHeader) Color.WHITE else bodyColor,
                                        cell.left + 3f,
                                        cell.top + 2f,
                                        (cell.width() - 6f).toInt().coerceAtLeast(12),
                                        Layout.Alignment.ALIGN_CENTER,
                                        if (table.isRtl) TextDirection.RTL else TextDirection.LTR
                                    )
                                    canvas.restore()
                                }
                            }
                        }
                    }

                    BlockType.IMAGE -> {
                        val imagePath = block.imagePath
                        if (settings.includeImages && !imagePath.isNullOrBlank() && File(imagePath).isFile) {
                            val bitmap = BitmapFactory.decodeFile(imagePath)
                            if (bitmap != null) {
                                val scale = minOf(
                                    box.width() / bitmap.width.coerceAtLeast(1),
                                    box.height() / bitmap.height.coerceAtLeast(1)
                                )
                                val drawWidth = bitmap.width * scale
                                val drawHeight = bitmap.height * scale
                                val destination = RectF(
                                    box.centerX() - drawWidth / 2f,
                                    box.centerY() - drawHeight / 2f,
                                    box.centerX() + drawWidth / 2f,
                                    box.centerY() + drawHeight / 2f
                                )
                                canvas.drawBitmap(
                                    bitmap, null, destination,
                                    Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                                )
                                bitmap.recycle()
                            }
                        }
                    }

                    else -> {
                        val text = when (block.type) {
                            BlockType.BULLET_LIST -> block.text.lines()
                                .filter { it.isNotBlank() }.joinToString("\n") { "• $it" }
                            BlockType.NUMBERED_LIST -> block.text.lines()
                                .filter { it.isNotBlank() }
                                .mapIndexed { index, line -> "${index + 1}. $line" }
                                .joinToString("\n")
                            else -> block.text
                        }
                        if (text.isNotBlank()) {
                            val isHeading = block.type in setOf(
                                BlockType.HEADING_1, BlockType.HEADING_2, BlockType.HEADING_3
                            )
                            val typeface = if (isHeading || block.style.isBold) headingTypeface else bodyTypeface
                            val baseFontSize = when (block.type) {
                                BlockType.HEADING_1 -> block.style.fontSizeSp.coerceIn(14f, 24f)
                                BlockType.HEADING_2 -> block.style.fontSizeSp.coerceIn(12f, 20f)
                                BlockType.HEADING_3 -> block.style.fontSizeSp.coerceIn(10f, 17f)
                                BlockType.FOOTER, BlockType.FOOTNOTE -> block.style.fontSizeSp.coerceIn(6f, 10f)
                                else -> block.style.fontSizeSp.coerceIn(6.5f, 16f)
                            }
                            var fontSize = baseFontSize
                            while (
                                fontSize > 5.5f &&
                                measureTextHeight(text, typeface, fontSize, box.width().toInt()) > box.height()
                            ) {
                                fontSize -= 0.5f
                            }

                            if (block.type == BlockType.QUOTE) {
                                canvas.drawRoundRect(
                                    box, 4f, 4f,
                                    Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.parseColor("#F4EFE6") }
                                )
                            }
                            canvas.save()
                            canvas.clipRect(box)
                            drawTextBlock(
                                canvas, text, typeface, fontSize,
                                if (isHeading) headingColor else bodyColor,
                                box.left + 2f, box.top + 1f,
                                (box.width() - 4f).toInt().coerceAtLeast(12),
                                mapAlignment(block.style.alignment), block.style.direction
                            )
                            canvas.restore()
                        }
                    }
                }
            }

            if (settings.includeHeadersFooters || settings.includePageNumbers) {
                val footer = buildString {
                    if (settings.includePageNumbers) append("صفحة $pageNumber")
                    if (settings.includeHeadersFooters) {
                        if (isNotEmpty()) append(" • ")
                        append("ورق ستوديو")
                    }
                }
                drawTextBlock(
                    canvas, footer, bodyTypeface, 7.5f, Color.GRAY,
                    margin, pageH - margin - 7f, (pageW - margin * 2).toInt(),
                    Layout.Alignment.ALIGN_CENTER, TextDirection.RTL
                )
            }

            pdf.finishPage(outputPage)
        }

        FileOutputStream(outFile).use { pdf.writeTo(it) }
        pdf.close()
        return document.pages.size.coerceAtLeast(1)
    }

    private fun exportPdf(
        context: Context,
        document: ProjectDocument,
        template: DesignTemplate,
        settings: ExportSettings,
        outFile: File
    ): Int {
        if (document.reconstructionMode == ReconstructionMode.FULL_TEXT_REFLOW) {
            return exportReflowPdf(context, document, template, settings, outFile)
        }
        if (document.reconstructionMode == ReconstructionMode.PRESERVE_ORIGINAL &&
            document.pages.isNotEmpty()
        ) {
            return exportPositionedPdf(context, document, template, settings, outFile)
        }
        val pdf = PdfDocument()
        val pageW = settings.pageSize.widthPt
        val pageH = settings.pageSize.heightPt
        val margin = template.marginPt
        val contentW = (pageW - margin * 2f).toInt().coerceAtLeast(120)

        val headingTf = resolveTypeface(context, template.headingFontKey)
        val bodyTf = resolveTypeface(context, template.bodyFontKey)
        val primaryColor = Color.parseColor(template.primaryHex)
        val accentColor = Color.parseColor(template.accentHex)
        val pageBg = Color.parseColor(template.pageBgHex)
        val bodyColor = Color.parseColor(template.bodyTextHex)
        val tableHeaderBg = Color.parseColor(template.tableHeaderBgHex)
        val tableBorderColor = Color.parseColor(template.tableBorderHex)

        val headerSpace = if (settings.includeHeadersFooters) 28f else 0f
        val footerSpace = if (settings.includeHeadersFooters || settings.includePageNumbers) 32f else 0f
        val maxY = pageH - margin - footerSpace

        var pageNumber = 1
        var currentPage = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber).create())
        var canvas = currentPage.canvas

        fun paintPageChrome(c: Canvas, pNum: Int) {
            c.drawColor(pageBg)
            if (template.headingAccentBar) {
                c.drawRect(0f, 0f, pageW.toFloat(), 8f, Paint().apply { color = primaryColor })
                c.drawRect(pageW - 120f, 8f, pageW.toFloat(), 11f, Paint().apply { color = accentColor })
            }
            if (settings.includeHeadersFooters) {
                drawTextBlock(
                    c,
                    document.metadata.title,
                    bodyTf,
                    9f,
                    Color.GRAY,
                    margin,
                    margin - 10f,
                    contentW,
                    Layout.Alignment.ALIGN_NORMAL,
                    TextDirection.AUTO
                )
                c.drawLine(
                    margin,
                    margin + 8f,
                    pageW - margin,
                    margin + 8f,
                    Paint().apply {
                        color = tableBorderColor
                        strokeWidth = 0.7f
                    }
                )
            }
        }

        fun paintFooter(c: Canvas, pNum: Int) {
            if (!settings.includePageNumbers && !settings.includeHeadersFooters) return
            val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(document.metadata.updatedAt))
            val label = buildString {
                if (settings.includePageNumbers) append("صفحة $pNum")
                if (settings.includeHeadersFooters) {
                    if (isNotEmpty()) append(" • ")
                    append("ورق ستوديو • $dateStr")
                }
            }
            c.drawLine(
                margin,
                pageH - margin - 16f,
                pageW - margin,
                pageH - margin - 16f,
                Paint().apply {
                    color = tableBorderColor
                    strokeWidth = 0.6f
                }
            )
            drawTextBlock(
                c,
                label,
                bodyTf,
                8.5f,
                Color.GRAY,
                margin,
                pageH - margin - 10f,
                contentW,
                Layout.Alignment.ALIGN_CENTER,
                TextDirection.RTL
            )
        }

        paintPageChrome(canvas, pageNumber)
        var cursorY = margin + headerSpace + 4f

        fun startNewPage() {
            paintFooter(canvas, pageNumber)
            pdf.finishPage(currentPage)
            pageNumber++
            currentPage = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, pageNumber).create())
            canvas = currentPage.canvas
            paintPageChrome(canvas, pageNumber)
            cursorY = margin + headerSpace + 4f
        }

        val allBlocks = document.pages.flatMapIndexed { idx, p ->
            p.blocks.sortedBy { it.readingOrder }.map { idx to it }
        }

        var lastPageIdx = 0
        for ((pIdx, block) in allBlocks) {
            if (pIdx != lastPageIdx && cursorY > margin + headerSpace + 40f) {
                startNewPage()
                lastPageIdx = pIdx
            }

            when (block.type) {
                BlockType.TABLE -> {
                    val td = block.tableData
                    if (td != null && td.rows.isNotEmpty()) {
                        val estHeight = td.rows.size * 30f + 24f
                        if (cursorY + estHeight > maxY && cursorY > margin + headerSpace + 20f) {
                            startNewPage()
                        }
                        if (block.text.isNotBlank()) {
                            cursorY += drawTextBlock(
                                canvas,
                                block.text,
                                headingTf,
                                11f,
                                primaryColor,
                                margin,
                                cursorY,
                                contentW,
                                mapAlignment(block.style.alignment),
                                block.style.direction
                            ) + 6f
                        }
                        val colCount = td.rows.maxOf { it.size }.coerceAtLeast(1)
                        val colW = contentW.toFloat() / colCount
                        val isHeaderDark = Color.red(tableHeaderBg) * 0.299 + Color.green(tableHeaderBg) * 0.587 + Color.blue(tableHeaderBg) * 0.114 < 140
                        val borderPaint = Paint().apply {
                            color = tableBorderColor
                            style = Paint.Style.STROKE
                            strokeWidth = 0.8f
                        }
                        td.rows.forEachIndexed { rIdx, row ->
                            val rowHeight = 28f
                            if (cursorY + rowHeight > maxY) {
                                startNewPage()
                            }
                            val orderedRow = if (td.isRtl) row.reversed() else row
                            for (cIdx in 0 until colCount) {
                                val cellText = orderedRow.getOrNull(cIdx).orEmpty()
                                val x = margin + cIdx * colW
                                val rect = RectF(x, cursorY, x + colW, cursorY + rowHeight)
                                val bgColor = when {
                                    td.hasHeaderRow && rIdx == 0 -> tableHeaderBg
                                    rIdx % 2 == 0 -> Color.parseColor("#F5F8F8")
                                    else -> Color.WHITE
                                }
                                canvas.drawRect(rect, Paint().apply { color = bgColor })
                                canvas.drawRect(rect, borderPaint)
                                val txtColor = if (td.hasHeaderRow && rIdx == 0 && isHeaderDark) Color.WHITE else bodyColor
                                drawTextBlock(
                                    canvas,
                                    cellText,
                                    if (td.hasHeaderRow && rIdx == 0) headingTf else bodyTf,
                                    9.5f,
                                    txtColor,
                                    x + 4f,
                                    cursorY + 6f,
                                    (colW - 8f).toInt().coerceAtLeast(10),
                                    Layout.Alignment.ALIGN_CENTER,
                                    if (td.isRtl) TextDirection.RTL else TextDirection.LTR
                                )
                            }
                            cursorY += rowHeight
                        }
                        cursorY += 12f
                    }
                }

                BlockType.IMAGE -> {
                    val imgPath = block.imagePath
                    if (settings.includeImages && !imgPath.isNullOrBlank() && File(imgPath).exists()) {
                        val bmp = BitmapFactory.decodeFile(imgPath)
                        if (bmp != null) {
                            val maxImgW = contentW.toFloat() * 0.85f
                            val scale = maxImgW / bmp.width.coerceAtLeast(1)
                            val drawW = (bmp.width * scale)
                            val drawH = (bmp.height * scale).coerceAtMost(260f)
                            if (cursorY + drawH + 24f > maxY) startNewPage()
                            val x = margin + (contentW - drawW) / 2f
                            val dst = RectF(x, cursorY, x + drawW, cursorY + drawH)
                            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                            if (settings.quality == ExportQuality.COMPACT) imgPaint.isDither = true
                            canvas.drawBitmap(bmp, null, dst, imgPaint)
                            bmp.recycle()
                            cursorY += drawH + 6f
                            if (!block.caption.isNullOrBlank()) {
                                cursorY += drawTextBlock(
                                    canvas,
                                    block.caption,
                                    bodyTf,
                                    9f,
                                    Color.GRAY,
                                    margin,
                                    cursorY,
                                    contentW,
                                    Layout.Alignment.ALIGN_CENTER,
                                    block.style.direction
                                ) + 10f
                            }
                        }
                    }
                }

                BlockType.QUOTE -> {
                    val qHeight = measureTextHeight(block.text, bodyTf, 11.5f, contentW - 24) + 18f
                    if (cursorY + qHeight > maxY) startNewPage()
                    canvas.drawRoundRect(
                        RectF(margin, cursorY, margin + contentW, cursorY + qHeight),
                        8f,
                        8f,
                        Paint().apply { color = Color.parseColor("#F4EFE6") }
                    )
                    val isRtlBlock = block.style.direction != TextDirection.LTR
                    val barX = if (isRtlBlock) margin + contentW - 5f else margin
                    canvas.drawRect(barX, cursorY, barX + 5f, cursorY + qHeight, Paint().apply { color = accentColor })
                    drawTextBlock(
                        canvas,
                        "«${block.text}»",
                        bodyTf,
                        11.5f,
                        primaryColor,
                        margin + 12f,
                        cursorY + 9f,
                        contentW - 24,
                        mapAlignment(block.style.alignment),
                        block.style.direction
                    )
                    cursorY += qHeight + 12f
                }

                else -> {
                    val (tf, sizePt, color, spacingAfter) = when (block.type) {
                        BlockType.HEADING_1 -> Quad(headingTf, block.style.fontSizeSp.coerceIn(17f, 26f), primaryColor, 12f)
                        BlockType.HEADING_2 -> Quad(headingTf, block.style.fontSizeSp.coerceIn(14f, 20f), primaryColor, 9f)
                        BlockType.HEADING_3 -> Quad(headingTf, block.style.fontSizeSp.coerceIn(12.5f, 17f), accentColor, 7f)
                        BlockType.HEADER -> Quad(bodyTf, 10f, Color.GRAY, 8f)
                        BlockType.FOOTER, BlockType.FOOTNOTE -> Quad(bodyTf, 9.5f, Color.DKGRAY, 8f)
                        else -> Quad(bodyTf, block.style.fontSizeSp.coerceIn(10f, 18f), bodyColor, block.style.spacingAfterDp)
                    }
                    val renderedText = when (block.type) {
                        BlockType.BULLET_LIST -> block.text.lines().filter { it.isNotBlank() }.joinToString("\n") { "• $it" }
                        BlockType.NUMBERED_LIST -> block.text.lines().filter { it.isNotBlank() }.mapIndexed { i, line -> "${i + 1}. $line" }.joinToString("\n")
                        else -> block.text
                    }
                    val h = measureTextHeight(renderedText, tf, sizePt, contentW)
                    if (cursorY + h > maxY && cursorY > margin + headerSpace + 20f) {
                        startNewPage()
                    }
                    if (block.type == BlockType.HEADING_1 && template.showDecorativeRule) {
                        cursorY += drawTextBlock(
                            canvas, renderedText, tf, sizePt, color, margin, cursorY, contentW,
                            mapAlignment(block.style.alignment), block.style.direction
                        ) + 4f
                        canvas.drawLine(margin, cursorY, margin + contentW, cursorY, Paint().apply {
                            this.color = accentColor
                            strokeWidth = 1.4f
                        })
                        cursorY += spacingAfter
                    } else {
                        cursorY += drawTextBlock(
                            canvas, renderedText, tf, sizePt, color, margin, cursorY, contentW,
                            mapAlignment(block.style.alignment), block.style.direction
                        ) + spacingAfter
                    }
                }
            }
        }

        paintFooter(canvas, pageNumber)
        pdf.finishPage(currentPage)
        FileOutputStream(outFile).use { pdf.writeTo(it) }
        pdf.close()
        return pageNumber
    }

    /**
     * True dynamic full-text reflow PDF generator powered by [ReflowPaginationEngine].
     * Flows content continuously without source page breaks, splits long paragraphs cleanly at
     * line boundaries, repeats table headers across page breaks, and emits only real selectable text.
     */
    private fun exportReflowPdf(
        context: Context,
        document: ProjectDocument,
        template: DesignTemplate,
        settings: ExportSettings,
        outFile: File
    ): Int {
        val pageW = settings.pageSize.widthPt
        val pageH = settings.pageSize.heightPt
        val margin = template.marginPt
        val contentW = (pageW - margin * 2f).coerceAtLeast(120f)
        val headerSpace = if (settings.includeHeadersFooters) 28f else 0f
        val footerSpace = if (settings.includeHeadersFooters || settings.includePageNumbers) 32f else 0f
        val contentH = (pageH - margin * 2f - headerSpace - footerSpace - 4f).coerceAtLeast(120f)

        val headingTf = resolveTypeface(context, template.headingFontKey)
        val bodyTf = resolveTypeface(context, template.bodyFontKey)
        val primaryColor = Color.parseColor(template.primaryHex)
        val accentColor = Color.parseColor(template.accentHex)
        val pageBg = Color.parseColor(template.pageBgHex)
        val bodyColor = Color.parseColor(template.bodyTextHex)
        val tableHeaderBg = Color.parseColor(template.tableHeaderBgHex)
        val tableBorderColor = Color.parseColor(template.tableBorderHex)
        val isHeaderDark = Color.red(tableHeaderBg) * 0.299 +
            Color.green(tableHeaderBg) * 0.587 +
            Color.blue(tableHeaderBg) * 0.114 < 140

        val measurer = object : ReflowPaginationEngine.TextMeasurer {
            private fun makeLayout(text: String, style: ReflowPaginationEngine.ReflowTextStyle, maxW: Float): StaticLayout {
                val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
                    typeface = if (style.isBold) headingTf else bodyTf
                    textSize = style.fontSizePt
                }
                val heuristic = when (style.direction) {
                    TextDirection.RTL -> TextDirectionHeuristics.RTL
                    TextDirection.LTR -> TextDirectionHeuristics.LTR
                    TextDirection.AUTO -> TextDirectionHeuristics.FIRSTSTRONG_RTL
                }
                return StaticLayout.Builder.obtain(text, 0, text.length, paint, maxW.toInt().coerceAtLeast(20))
                    .setAlignment(mapAlignment(style.alignment))
                    .setTextDirection(heuristic)
                    .setLineSpacing(style.lineSpacingExtraPt, style.lineSpacingMult)
                    .build()
            }

            override fun breakIntoLines(
                text: String,
                style: ReflowPaginationEngine.ReflowTextStyle,
                maxWidthPt: Float
            ): List<ReflowPaginationEngine.MeasuredLine> {
                if (text.isBlank()) return emptyList()
                val layout = makeLayout(text, style, maxWidthPt)
                return (0 until layout.lineCount).map { i ->
                    val start = layout.getLineStart(i)
                    val end = layout.getLineEnd(i)
                    val h = (layout.getLineBottom(i) - layout.getLineTop(i)).toFloat().coerceAtLeast(style.fontSizePt)
                    ReflowPaginationEngine.MeasuredLine(text = text.substring(start, end), heightPt = h)
                }
            }

            override fun measureHeight(
                text: String,
                style: ReflowPaginationEngine.ReflowTextStyle,
                maxWidthPt: Float
            ): Float {
                if (text.isBlank()) return 0f
                return makeLayout(text, style, maxWidthPt).height.toFloat()
            }
        }

        val config = ReflowPaginationEngine.ReflowConfig(
            contentWidthPt = contentW,
            contentHeightPt = contentH,
            fontScale = 1f,
            showHeadingRule = template.showDecorativeRule,
            includeImages = settings.includeImages,
            imageHeightResolver = { path, maxW ->
                val f = File(path)
                if (!f.isFile) null else {
                    val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
                    BitmapFactory.decodeFile(path, opts)
                    if (opts.outWidth <= 0 || opts.outHeight <= 0) null else {
                        val scale = minOf(maxW / opts.outWidth, 260f / opts.outHeight, 1f)
                        (opts.outWidth * scale) to (opts.outHeight * scale)
                    }
                }
            }
        )

        val reflowPages = ReflowPaginationEngine.paginate(document, config, measurer)
        val totalOutPages = reflowPages.size
        val pdf = PdfDocument()
        val dateStr = SimpleDateFormat("yyyy-MM-dd", Locale.US).format(Date(document.metadata.updatedAt))

        for (rPage in reflowPages) {
            val outPage = pdf.startPage(PdfDocument.PageInfo.Builder(pageW, pageH, rPage.pageNumber).create())
            val canvas = outPage.canvas
            canvas.drawColor(pageBg)

            if (template.headingAccentBar) {
                canvas.drawRect(0f, 0f, pageW.toFloat(), 8f, Paint().apply { color = primaryColor })
                canvas.drawRect(pageW - 120f, 8f, pageW.toFloat(), 11f, Paint().apply { color = accentColor })
            }
            if (settings.includeHeadersFooters) {
                drawTextBlock(
                    canvas, document.metadata.title, bodyTf, 9f, Color.GRAY,
                    margin, margin - 10f, contentW.toInt(),
                    Layout.Alignment.ALIGN_NORMAL, TextDirection.AUTO
                )
                canvas.drawLine(
                    margin, margin + 8f, pageW - margin, margin + 8f,
                    Paint().apply { color = tableBorderColor; strokeWidth = 0.7f }
                )
            }

            var cursorY = margin + headerSpace + 4f
            for (item in rPage.items) {
                when (item) {
                    is ReflowPaginationEngine.ReflowItem.TextSlice -> {
                        val tf = if (item.style.isBold) headingTf else bodyTf
                        val color = when (item.blockType) {
                            BlockType.HEADING_1, BlockType.HEADING_2 -> primaryColor
                            BlockType.HEADING_3 -> accentColor
                            BlockType.HEADER -> Color.GRAY
                            BlockType.FOOTER, BlockType.FOOTNOTE -> Color.DKGRAY
                            else -> bodyColor
                        }
                        val drawnH = drawTextBlock(
                            canvas, item.text, tf, item.style.fontSizePt, color,
                            margin, cursorY, contentW.toInt(),
                            mapAlignment(item.style.alignment), item.style.direction
                        )
                        if (item.drawHeadingRule) {
                            val ruleY = cursorY + drawnH + 4f
                            canvas.drawLine(margin, ruleY, margin + contentW, ruleY, Paint().apply {
                                this.color = accentColor
                                strokeWidth = 1.4f
                            })
                        }
                        cursorY += item.heightPt
                    }

                    is ReflowPaginationEngine.ReflowItem.QuoteSlice -> {
                        val boxH = (item.heightPt - if (item.isLastSliceOfBlock) item.style.spacingAfterPt else 0f)
                            .coerceAtLeast(24f)
                        canvas.drawRoundRect(
                            RectF(margin, cursorY, margin + contentW, cursorY + boxH),
                            8f, 8f,
                            Paint().apply { color = Color.parseColor("#F4EFE6") }
                        )
                        val isRtlBlock = item.style.direction != TextDirection.LTR
                        val barX = if (isRtlBlock) margin + contentW - 5f else margin
                        canvas.drawRect(barX, cursorY, barX + 5f, cursorY + boxH, Paint().apply { color = accentColor })
                        drawTextBlock(
                            canvas, item.text, bodyTf, item.style.fontSizePt, primaryColor,
                            margin + config.quoteHorizontalPadPt,
                            cursorY + config.quoteVerticalPadPt,
                            (contentW - config.quoteHorizontalPadPt * 2f).toInt().coerceAtLeast(20),
                            mapAlignment(item.style.alignment), item.style.direction
                        )
                        cursorY += item.heightPt
                    }

                    is ReflowPaginationEngine.ReflowItem.TableSegment -> {
                        if (!item.title.isNullOrBlank()) {
                            cursorY += drawTextBlock(
                                canvas, item.title, headingTf, 11f, primaryColor,
                                margin, cursorY, contentW.toInt(),
                                Layout.Alignment.ALIGN_NORMAL,
                                if (item.isRtl) TextDirection.RTL else TextDirection.LTR
                            ) + 6f
                        }
                        val colW = contentW / item.colCount.coerceAtLeast(1)
                        val borderPaint = Paint().apply {
                            color = tableBorderColor
                            style = Paint.Style.STROKE
                            strokeWidth = 0.8f
                        }
                        item.rows.forEachIndexed { rIdx, row ->
                            val orderedRow = if (item.isRtl) row.cells.reversed() else row.cells
                            for (cIdx in 0 until item.colCount) {
                                val cellText = orderedRow.getOrNull(cIdx).orEmpty()
                                val x = margin + cIdx * colW
                                val rect = RectF(x, cursorY, x + colW, cursorY + row.heightPt)
                                val bgColor = when {
                                    row.isHeader -> tableHeaderBg
                                    rIdx % 2 == 0 -> Color.parseColor("#F5F8F8")
                                    else -> Color.WHITE
                                }
                                canvas.drawRect(rect, Paint().apply { color = bgColor })
                                canvas.drawRect(rect, borderPaint)
                                val txtColor = if (row.isHeader && isHeaderDark) Color.WHITE else bodyColor
                                drawTextBlock(
                                    canvas, cellText,
                                    if (row.isHeader) headingTf else bodyTf,
                                    config.tableFontSizePt, txtColor,
                                    x + 4f, cursorY + 5f,
                                    (colW - 8f).toInt().coerceAtLeast(12),
                                    Layout.Alignment.ALIGN_CENTER,
                                    if (item.isRtl) TextDirection.RTL else TextDirection.LTR
                                )
                            }
                            cursorY += row.heightPt
                        }
                        cursorY += if (item.isContinuation) 8f else 12f
                    }

                    is ReflowPaginationEngine.ReflowItem.FigureItem -> {
                        val bmp = BitmapFactory.decodeFile(item.imagePath)
                        if (bmp != null) {
                            val x = margin + (contentW - item.widthPt) / 2f
                            val dst = RectF(x, cursorY, x + item.widthPt, cursorY + item.heightDrawPt)
                            val imgPaint = Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG)
                            if (settings.quality == ExportQuality.COMPACT) imgPaint.isDither = true
                            canvas.drawBitmap(bmp, null, dst, imgPaint)
                            bmp.recycle()
                            var figY = cursorY + item.heightDrawPt + 6f
                            if (!item.caption.isNullOrBlank()) {
                                drawTextBlock(
                                    canvas, item.caption, bodyTf, 9f, Color.GRAY,
                                    margin, figY, contentW.toInt(),
                                    Layout.Alignment.ALIGN_CENTER, item.direction
                                )
                            }
                        }
                        cursorY += item.heightPt
                    }
                }
            }

            if (settings.includePageNumbers || settings.includeHeadersFooters) {
                val label = buildString {
                    if (settings.includePageNumbers) append("صفحة ${rPage.pageNumber} من $totalOutPages")
                    if (settings.includeHeadersFooters) {
                        if (isNotEmpty()) append(" • ")
                        append("ورق ستوديو • $dateStr")
                    }
                }
                canvas.drawLine(
                    margin, pageH - margin - 16f, pageW - margin, pageH - margin - 16f,
                    Paint().apply { color = tableBorderColor; strokeWidth = 0.6f }
                )
                drawTextBlock(
                    canvas, label, bodyTf, 8.5f, Color.GRAY,
                    margin, pageH - margin - 10f, contentW.toInt(),
                    Layout.Alignment.ALIGN_CENTER, TextDirection.RTL
                )
            }

            pdf.finishPage(outPage)
        }

        FileOutputStream(outFile).use { pdf.writeTo(it) }
        pdf.close()
        return totalOutPages
    }

    private fun drawTextBlock(
        canvas: Canvas,
        text: String,
        tf: Typeface,
        sizePt: Float,
        color: Int,
        x: Float,
        y: Float,
        width: Int,
        alignment: Layout.Alignment,
        dir: TextDirection
    ): Float {
        if (text.isBlank()) return 0f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = sizePt
            this.color = color
        }
        val heuristic = when (dir) {
            TextDirection.RTL -> TextDirectionHeuristics.RTL
            TextDirection.LTR -> TextDirectionHeuristics.LTR
            TextDirection.AUTO -> TextDirectionHeuristics.FIRSTSTRONG_RTL
        }
        val layout = StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(20))
            .setAlignment(alignment)
            .setTextDirection(heuristic)
            .setLineSpacing(2f, 1.25f)
            .build()
        canvas.save()
        canvas.translate(x, y)
        layout.draw(canvas)
        canvas.restore()
        return layout.height.toFloat()
    }

    private fun measureTextHeight(text: String, tf: Typeface, sizePt: Float, width: Int): Float {
        if (text.isBlank()) return 0f
        val paint = TextPaint(Paint.ANTI_ALIAS_FLAG).apply {
            typeface = tf
            textSize = sizePt
        }
        return StaticLayout.Builder.obtain(text, 0, text.length, paint, width.coerceAtLeast(20))
            .setLineSpacing(2f, 1.25f)
            .build()
            .height
            .toFloat()
    }

    private fun mapAlignment(alignment: BlockAlignment): Layout.Alignment = when (alignment) {
        BlockAlignment.CENTER -> Layout.Alignment.ALIGN_CENTER
        BlockAlignment.END -> Layout.Alignment.ALIGN_OPPOSITE
        else -> Layout.Alignment.ALIGN_NORMAL
    }

    private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

    /**
     * Generates a standards-compliant OOXML .docx archive with RTL Arabic paragraph/table support.
     */
    private fun exportDocx(
        document: ProjectDocument,
        template: DesignTemplate,
        settings: ExportSettings,
        outFile: File
    ) {
        val isReflow = document.reconstructionMode == ReconstructionMode.FULL_TEXT_REFLOW
        val bodyXml = StringBuilder()
        document.pages.sortedBy { it.pageIndex }.forEachIndexed { pIdx, page ->
            page.blocks.sortedBy { it.readingOrder }.forEach { block ->
                val isRtl = block.style.direction != TextDirection.LTR
                if (isReflow && block.type == BlockType.IMAGE &&
                    !ExtractionCompletenessValidator.isAllowedFigureInReflow(block, page)
                ) {
                    return@forEach
                }
                when (block.type) {
                    BlockType.TABLE -> {
                        val td = block.tableData
                        if (td != null && td.rows.isNotEmpty()) {
                            if (block.text.isNotBlank()) {
                                bodyXml.append(docxParagraph(block.text, isRtl, bold = true, sizeHalfPt = 24, colorHex = template.primaryHex.removePrefix("#")))
                            }
                            bodyXml.append("<w:tbl><w:tblPr>")
                            if (td.isRtl) bodyXml.append("<w:bidiVisual/>")
                            bodyXml.append("<w:tblBorders><w:top w:val=\"single\" w:sz=\"6\" w:color=\"${template.tableBorderHex.removePrefix("#")}\"/><w:left w:val=\"single\" w:sz=\"6\" w:color=\"${template.tableBorderHex.removePrefix("#")}\"/><w:bottom w:val=\"single\" w:sz=\"6\" w:color=\"${template.tableBorderHex.removePrefix("#")}\"/><w:right w:val=\"single\" w:sz=\"6\" w:color=\"${template.tableBorderHex.removePrefix("#")}\"/><w:insideH w:val=\"single\" w:sz=\"4\" w:color=\"${template.tableBorderHex.removePrefix("#")}\"/><w:insideV w:val=\"single\" w:sz=\"4\" w:color=\"${template.tableBorderHex.removePrefix("#")}\"/></w:tblBorders></w:tblPr>")
                            td.rows.forEachIndexed { rIdx, row ->
                                val isHeader = td.hasHeaderRow && rIdx == 0
                                val trPr = if (isHeader) "<w:trPr><w:tblHeader/><w:cantSplit/></w:trPr>" else "<w:trPr><w:cantSplit/></w:trPr>"
                                bodyXml.append("<w:tr>$trPr")
                                row.forEach { cell ->
                                    val shd = if (isHeader) "<w:shd w:fill=\"${template.tableHeaderBgHex.removePrefix("#")}\"/>" else ""
                                    bodyXml.append("<w:tc><w:tcPr>$shd</w:tcPr>")
                                    bodyXml.append(
                                        docxParagraph(
                                            cell,
                                            td.isRtl,
                                            bold = isHeader,
                                            sizeHalfPt = 21,
                                            colorHex = if (isHeader) "FFFFFF" else template.bodyTextHex.removePrefix("#")
                                        )
                                    )
                                    bodyXml.append("</w:tc>")
                                }
                                bodyXml.append("</w:tr>")
                            }
                            bodyXml.append("</w:tbl>")
                        }
                    }
                    BlockType.IMAGE -> Unit
                    BlockType.HEADING_1 -> bodyXml.append(docxParagraph(block.text, isRtl, bold = true, sizeHalfPt = 36, colorHex = template.primaryHex.removePrefix("#")))
                    BlockType.HEADING_2 -> bodyXml.append(docxParagraph(block.text, isRtl, bold = true, sizeHalfPt = 30, colorHex = template.primaryHex.removePrefix("#")))
                    BlockType.HEADING_3 -> bodyXml.append(docxParagraph(block.text, isRtl, bold = true, sizeHalfPt = 26, colorHex = template.accentHex.removePrefix("#")))
                    BlockType.QUOTE -> bodyXml.append(docxParagraph("«${block.text}»", isRtl, bold = false, sizeHalfPt = 23, colorHex = template.primaryHex.removePrefix("#")))
                    BlockType.BULLET_LIST -> block.text.lines().filter { it.isNotBlank() }.forEach {
                        bodyXml.append(docxParagraph("• $it", isRtl, bold = false, sizeHalfPt = 22, colorHex = template.bodyTextHex.removePrefix("#")))
                    }
                    BlockType.NUMBERED_LIST -> block.text.lines().filter { it.isNotBlank() }.forEachIndexed { i, line ->
                        bodyXml.append(docxParagraph("${i + 1}. $line", isRtl, bold = false, sizeHalfPt = 22, colorHex = template.bodyTextHex.removePrefix("#")))
                    }
                    else -> bodyXml.append(docxParagraph(block.text, isRtl, bold = block.style.isBold, sizeHalfPt = (block.style.fontSizeSp * 2).toInt().coerceIn(18, 34), colorHex = template.bodyTextHex.removePrefix("#")))
                }
            }
            if (!isReflow && pIdx < document.pages.lastIndex) {
                bodyXml.append("<w:p><w:r><w:br w:type=\"page\"/></w:r></w:p>")
            }
        }

        val sectW = if (settings.pageSize.name == "A4") 11906 else 12240
        val sectH = if (settings.pageSize.name == "A4") 16838 else 15840
        val documentXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<w:document xmlns:w="http://schemas.openxmlformats.org/wordprocessingml/2006/main">
  <w:body>
    $bodyXml
    <w:sectPr><w:pgSz w:w="$sectW" w:h="$sectH"/><w:pgMar w:top="1000" w:right="1000" w:bottom="1000" w:left="1000"/></w:sectPr>
  </w:body>
</w:document>"""

        val contentTypesXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Types xmlns="http://schemas.openxmlformats.org/package/2006/content-types">
  <Default Extension="rels" ContentType="application/vnd.openxmlformats-package.relationships+xml"/>
  <Default Extension="xml" ContentType="application/xml"/>
  <Override PartName="/word/document.xml" ContentType="application/vnd.openxmlformats-officedocument.wordprocessingml.document.main+xml"/>
</Types>"""

        val relsXml = """<?xml version="1.0" encoding="UTF-8" standalone="yes"?>
<Relationships xmlns="http://schemas.openxmlformats.org/package/2006/relationships">
  <Relationship Id="rId1" Type="http://schemas.openxmlformats.org/officeDocument/2006/relationships/officeDocument" Target="word/document.xml"/>
</Relationships>"""

        ZipOutputStream(FileOutputStream(outFile)).use { zip ->
            writeZipEntry(zip, "[Content_Types].xml", contentTypesXml)
            writeZipEntry(zip, "_rels/.rels", relsXml)
            writeZipEntry(zip, "word/document.xml", documentXml)
        }
    }

    private fun docxParagraph(text: String, isRtl: Boolean, bold: Boolean, sizeHalfPt: Int, colorHex: String): String {
        val esc = xmlEscape(text)
        val bidiTag = if (isRtl) "<w:bidi/>" else ""
        val rtlRun = if (isRtl) "<w:rtl/>" else ""
        val boldTag = if (bold) "<w:b/>" else ""
        return "<w:p><w:pPr>$bidiTag<w:spacing w:after=\"120\"/></w:pPr><w:r><w:rPr><w:rFonts w:ascii=\"IBM Plex Sans Arabic\" w:cs=\"IBM Plex Sans Arabic\"/>$boldTag$rtlRun<w:sz w:val=\"$sizeHalfPt\"/><w:szCs w:val=\"$sizeHalfPt\"/><w:color w:val=\"$colorHex\"/></w:rPr><w:t xml:space=\"preserve\">$esc</w:t></w:r></w:p>"
    }

    private fun writeZipEntry(zip: ZipOutputStream, name: String, content: String) {
        zip.putNextEntry(ZipEntry(name))
        zip.write(content.toByteArray(Charsets.UTF_8))
        zip.closeEntry()
    }

    private fun xmlEscape(s: String): String = s
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun buildHtml(document: ProjectDocument, template: DesignTemplate, settings: ExportSettings): String {
        val isReflow = document.reconstructionMode == ReconstructionMode.FULL_TEXT_REFLOW
        val dir = if (document.metadata.detectedLanguages.firstOrNull() == "ar") "rtl" else "ltr"
        val pageRule = if (isReflow) "" else "page-break-after: always;"
        val sb = StringBuilder()
        sb.append(
            """<!DOCTYPE html>
<html lang="${document.metadata.detectedLanguages.firstOrNull() ?: "ar"}" dir="$dir">
<head>
<meta charset="UTF-8" />
<meta name="viewport" content="width=device-width, initial-scale=1.0" />
<title>${xmlEscape(document.metadata.title)}</title>
<style>
  @page { size: ${settings.pageSize.label}; margin: ${template.marginPt.toInt()}pt; }
  body { font-family: "IBM Plex Sans Arabic", "Cairo", sans-serif; background: #f2efe9; color: ${template.bodyTextHex}; margin: 0; padding: 24px; line-height: 1.7; }
  .page { max-width: 794px; margin: 0 auto 24px; background: ${template.pageBgHex}; padding: 42px; border-radius: 10px; box-shadow: 0 4px 24px rgba(0,0,0,0.06); $pageRule }
  h1 { color: ${template.primaryHex}; border-bottom: 2px solid ${template.accentHex}; padding-bottom: 8px; break-after: avoid; }
  h2 { color: ${template.primaryHex}; margin-top: 24px; break-after: avoid; }
  h3 { color: ${template.accentHex}; break-after: avoid; }
  blockquote { background: #f6f0e6; border-inline-start: 4px solid ${template.accentHex}; margin: 16px 0; padding: 12px 18px; border-radius: 6px; }
  table { width: 100%; border-collapse: collapse; margin: 16px 0; }
  thead { display: table-header-group; }
  tr { break-inside: avoid; }
  th { background: ${template.tableHeaderBgHex}; color: #fff; padding: 10px; border: 1px solid ${template.tableBorderHex}; }
  td { padding: 9px; border: 1px solid ${template.tableBorderHex}; text-align: center; }
  .footnote { font-size: 0.85em; color: #5c6665; border-top: 1px solid ${template.tableBorderHex}; padding-top: 8px; margin-top: 24px; }
  @media print { body { background: #fff; padding: 0; } .page { box-shadow: none; margin: 0; } }
</style>
</head>
<body>
"""
        )
        if (isReflow) sb.append("<article class=\"page\">\n")
        document.pages.sortedBy { it.pageIndex }.forEach { page ->
            if (!isReflow) sb.append("<section class=\"page\">\n")
            page.blocks.sortedBy { it.readingOrder }.forEach { block ->
                val bDir = when (block.style.direction) {
                    TextDirection.RTL -> "rtl"
                    TextDirection.LTR -> "ltr"
                    TextDirection.AUTO -> "auto"
                }
                when (block.type) {
                    BlockType.IMAGE -> Unit
                    BlockType.HEADING_1 -> sb.append("<h1 dir=\"$bDir\">${xmlEscape(block.text)}</h1>\n")
                    BlockType.HEADING_2 -> sb.append("<h2 dir=\"$bDir\">${xmlEscape(block.text)}</h2>\n")
                    BlockType.HEADING_3 -> sb.append("<h3 dir=\"$bDir\">${xmlEscape(block.text)}</h3>\n")
                    BlockType.QUOTE -> sb.append("<blockquote dir=\"$bDir\">${xmlEscape(block.text)}</blockquote>\n")
                    BlockType.BULLET_LIST -> {
                        sb.append("<ul dir=\"$bDir\">")
                        block.text.lines().filter { it.isNotBlank() }.forEach { sb.append("<li>${xmlEscape(it)}</li>") }
                        sb.append("</ul>\n")
                    }
                    BlockType.NUMBERED_LIST -> {
                        sb.append("<ol dir=\"$bDir\">")
                        block.text.lines().filter { it.isNotBlank() }.forEach { sb.append("<li>${xmlEscape(it)}</li>") }
                        sb.append("</ol>\n")
                    }
                    BlockType.TABLE -> {
                        val td = block.tableData
                        if (td != null && td.rows.isNotEmpty()) {
                            if (block.text.isNotBlank()) sb.append("<p><strong>${xmlEscape(block.text)}</strong></p>\n")
                            sb.append("<table dir=\"${if (td.isRtl) "rtl" else "ltr"}\">")
                            if (td.hasHeaderRow && td.rows.isNotEmpty()) {
                                sb.append("<thead><tr>")
                                td.rows.first().forEach { cell -> sb.append("<th>${xmlEscape(cell)}</th>") }
                                sb.append("</tr></thead><tbody>")
                                td.rows.drop(1).forEach { row ->
                                    sb.append("<tr>")
                                    row.forEach { cell -> sb.append("<td>${xmlEscape(cell)}</td>") }
                                    sb.append("</tr>")
                                }
                                sb.append("</tbody>")
                            } else {
                                sb.append("<tbody>")
                                td.rows.forEach { row ->
                                    sb.append("<tr>")
                                    row.forEach { cell -> sb.append("<td>${xmlEscape(cell)}</td>") }
                                    sb.append("</tr>")
                                }
                                sb.append("</tbody>")
                            }
                            sb.append("</table>\n")
                        }
                    }
                    BlockType.FOOTNOTE -> sb.append("<p class=\"footnote\" dir=\"$bDir\">${xmlEscape(block.text)}</p>\n")
                    else -> sb.append("<p dir=\"$bDir\">${xmlEscape(block.text)}</p>\n")
                }
            }
            if (!isReflow) sb.append("</section>\n")
        }
        if (isReflow) sb.append("</article>\n")
        sb.append("</body></html>")
        return sb.toString()
    }

    private fun buildMarkdown(document: ProjectDocument): String {
        val sb = StringBuilder()
        sb.append("# ${document.metadata.title}\n\n")
        document.pages.forEachIndexed { idx, page ->
            if (idx > 0) sb.append("\n---\n\n")
            page.blocks.sortedBy { it.readingOrder }.forEach { block ->
                when (block.type) {
                    BlockType.HEADING_1 -> sb.append("# ${block.text}\n\n")
                    BlockType.HEADING_2 -> sb.append("## ${block.text}\n\n")
                    BlockType.HEADING_3 -> sb.append("### ${block.text}\n\n")
                    BlockType.QUOTE -> sb.append("> ${block.text}\n\n")
                    BlockType.BULLET_LIST -> {
                        block.text.lines().filter { it.isNotBlank() }.forEach { sb.append("- $it\n") }
                        sb.append("\n")
                    }
                    BlockType.NUMBERED_LIST -> {
                        block.text.lines().filter { it.isNotBlank() }.forEachIndexed { i, l -> sb.append("${i + 1}. $l\n") }
                        sb.append("\n")
                    }
                    BlockType.TABLE -> {
                        val td = block.tableData
                        if (td != null && td.rows.isNotEmpty()) {
                            if (block.text.isNotBlank()) sb.append("**${block.text}**\n\n")
                            td.rows.forEachIndexed { rIdx, row ->
                                sb.append("| ${row.joinToString(" | ")} |\n")
                                if (rIdx == 0) {
                                    sb.append("| ${row.joinToString(" | ") { "---" }} |\n")
                                }
                            }
                            sb.append("\n")
                        }
                    }
                    BlockType.FOOTNOTE -> sb.append("_${block.text}_\n\n")
                    else -> sb.append("${block.text}\n\n")
                }
            }
        }
        return sb.toString()
    }
}
