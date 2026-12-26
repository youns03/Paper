package com.example.data.export

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import androidx.annotation.FontRes
import com.example.R
import com.example.domain.model.BlockAlignment
import com.example.domain.model.BlockType
import com.example.domain.model.DesignTemplate
import com.example.domain.model.DocumentBlock
import com.example.domain.model.DocumentPage
import com.example.domain.model.ExportQuality
import com.example.domain.model.ExportSettings
import com.example.domain.model.ProjectDocument
import com.example.domain.model.ReconstructionMode
import com.example.domain.model.TextDirection
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.cos.COSDictionary
import com.tom_roush.pdfbox.cos.COSName
import com.tom_roush.pdfbox.cos.COSString
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.pdmodel.PDPage
import com.tom_roush.pdfbox.pdmodel.PDPageContentStream
import com.tom_roush.pdfbox.pdmodel.common.PDRectangle
import com.tom_roush.pdfbox.pdmodel.documentinterchange.markedcontent.PDPropertyList
import com.tom_roush.pdfbox.pdmodel.font.PDFont
import com.tom_roush.pdfbox.pdmodel.font.PDType0Font
import com.tom_roush.pdfbox.pdmodel.graphics.image.JPEGFactory
import com.tom_roush.pdfbox.pdmodel.graphics.image.LosslessFactory
import com.tom_roush.pdfbox.pdmodel.graphics.state.RenderingMode
import java.io.File

/**
 * Hybrid Arabic-first PDF export engine backed by **PdfBox-Android (`2.0.27.0`)** with embedded
 * TTF Arabic fonts (`res/font/`), contextual Arabic glyph shaping ([ArabicPdfShaper]),
 * `java.text.Bidi` visual reordering, and `/Span << /ActualText >> BDC ... EMC` so exported PDFs
 * contain **real selectable, searchable, copyable logical Unicode Arabic text**.
 *
 * Modes:
 * - **Structured Reflow** (`FULL_TEXT_REFLOW`, `HYBRID_MODERN`, `FULL_REDESIGN`):
 *   flows blocks dynamically via [ReflowPaginationEngine] using real font metrics.
 * - **Layout-Preserving Overlay** (`PRESERVE_ORIGINAL`):
 *   draws the source page image behind an invisible searchable text layer (`RenderingMode.NEITHER`).
 */
object PdfBoxArabicExporter {

    private const val MARGIN_X = 44f
    private const val MARGIN_TOP = 50f
    private const val MARGIN_BOTTOM = 48f

    private data class FontBundle(
        val regular: PDFont,
        val bold: PDFont,
        val latinFallback: PDFont
    )

    fun exportPdf(
        context: Context,
        document: ProjectDocument,
        template: DesignTemplate,
        settings: ExportSettings,
        effectiveMode: ReconstructionMode,
        outFile: File
    ): Int {
        PDFBoxResourceLoader.init(context.applicationContext)
        PDDocument().use { pd ->
            val fonts = loadFonts(context, pd, template)
            val pageCount = if (effectiveMode == ReconstructionMode.PRESERVE_ORIGINAL) {
                exportOverlayPages(pd, document, settings, fonts)
            } else {
                exportReflowPages(pd, document, template, settings, fonts)
            }
            if (pageCount <= 0) {
                throw IllegalStateException("فشل إنشاء صفحات PDF — لم تُولَّد أي صفحة صالحة.")
            }
            pd.save(outFile)
            return pageCount
        }
    }

    private fun loadFonts(context: Context, pd: PDDocument, template: DesignTemplate): FontBundle {
        val arabicRes = when (template.bodyFontKey.lowercase()) {
            "amiri" -> R.font.amiri
            "cairo" -> R.font.cairo
            else -> R.font.ibm_plex_sans_arabic
        }
        val regular = loadEmbeddedFont(context, pd, arabicRes)
        val bold = loadEmbeddedFont(
            context,
            pd,
            if (arabicRes == R.font.amiri) R.font.amiri else R.font.cairo
        )
        val latin = loadEmbeddedFont(context, pd, R.font.plus_jakarta_sans)
        return FontBundle(regular = regular, bold = bold, latinFallback = latin)
    }

    private fun loadEmbeddedFont(context: Context, pd: PDDocument, @FontRes resId: Int): PDFont =
        context.resources.openRawResource(resId).use { stream ->
            PDType0Font.load(pd, stream, true)
        }

    private fun exportReflowPages(
        pd: PDDocument,
        document: ProjectDocument,
        template: DesignTemplate,
        settings: ExportSettings,
        fonts: FontBundle
    ): Int {
        val pageWidth = settings.pageSize.widthPt.toFloat()
        val pageHeight = settings.pageSize.heightPt.toFloat()
        val contentWidth = (pageWidth - MARGIN_X * 2f).coerceAtLeast(120f)
        val contentHeight = (pageHeight - MARGIN_TOP - MARGIN_BOTTOM).coerceAtLeast(180f)

        val measurer = object : ReflowPaginationEngine.TextMeasurer {
            override fun breakIntoLines(
                text: String,
                style: ReflowPaginationEngine.ReflowTextStyle,
                maxWidthPt: Float
            ): List<ReflowPaginationEngine.MeasuredLine> {
                val font = pickFont(text, style.isBold, fonts)
                val lineHeight = style.fontSizePt * style.lineSpacingMult + style.lineSpacingExtraPt
                return wrapLogicalLines(text, font, style.fontSizePt, maxWidthPt)
                    .map { ReflowPaginationEngine.MeasuredLine(it, lineHeight) }
            }

            override fun measureHeight(
                text: String,
                style: ReflowPaginationEngine.ReflowTextStyle,
                maxWidthPt: Float
            ): Float = breakIntoLines(text, style, maxWidthPt).sumOf { it.heightPt.toDouble() }.toFloat()
        }

        val config = ReflowPaginationEngine.ReflowConfig(
            contentWidthPt = contentWidth,
            contentHeightPt = contentHeight,
            fontScale = when (settings.quality) {
                ExportQuality.COMPACT -> 0.92f
                ExportQuality.PRINT_HIGH -> 1.02f
                ExportQuality.STANDARD -> 1.0f
            },
            showHeadingRule = true,
            includeImages = settings.includeImages,
            imageHeightResolver = { path, maxW -> resolveImageDisplaySize(path, maxW, contentHeight * 0.48f) }
        )

        val reflowPages = ReflowPaginationEngine.paginate(document, config, measurer)
        if (reflowPages.isEmpty()) return 0

        val accentRgb = hexToRgb(template.accentHex, default = floatArrayOf(0.11f, 0.36f, 0.65f))
        val bodyRgb = hexToRgb(template.bodyTextHex, default = floatArrayOf(0.12f, 0.14f, 0.16f))
        val mutedRgb = floatArrayOf(0.42f, 0.45f, 0.49f)
        val totalPages = reflowPages.size

        reflowPages.forEachIndexed { idx, rPage ->
            val pageNum = idx + 1
            val pdPage = PDPage(PDRectangle(pageWidth, pageHeight))
            pd.addPage(pdPage)

            PDPageContentStream(pd, pdPage).use { cs ->
                if (settings.includeHeadersFooters && document.metadata.title.isNotBlank()) {
                    val headerText = document.metadata.title.take(64)
                    val hFont = pickFont(headerText, isBold = false, fonts)
                    drawActualTextLine(
                        cs = cs,
                        logicalText = headerText,
                        font = hFont,
                        fontSize = 8.5f,
                        boxLeft = MARGIN_X,
                        boxWidth = contentWidth,
                        baselineY = pageHeight - 28f,
                        alignment = BlockAlignment.START,
                        baseRtl = ArabicPdfShaper.containsArabic(headerText),
                        rgb = mutedRgb,
                        invisibleOverlay = false
                    )
                    cs.setStrokingColor(0.84f, 0.86f, 0.89f)
                    cs.setLineWidth(0.5f)
                    cs.moveTo(MARGIN_X, pageHeight - 34f)
                    cs.lineTo(pageWidth - MARGIN_X, pageHeight - 34f)
                    cs.stroke()
                }

                var cursorTopY = pageHeight - MARGIN_TOP
                for (item in rPage.items) {
                    when (item) {
                        is ReflowPaginationEngine.ReflowItem.TextSlice -> {
                            val font = pickFont(item.text, item.style.isBold, fonts)
                            val color = if (item.blockType == BlockType.HEADING_1 || item.blockType == BlockType.HEADING_2) {
                                accentRgb
                            } else bodyRgb
                            val isRtl = when (item.style.direction) {
                                TextDirection.RTL -> true
                                TextDirection.LTR -> false
                                TextDirection.AUTO -> ArabicPdfShaper.containsArabic(item.text)
                            }
                            val lines = wrapLogicalLines(item.text, font, item.style.fontSizePt, contentWidth)
                            val lineStep = item.style.fontSizePt * item.style.lineSpacingMult + item.style.lineSpacingExtraPt
                            for (line in lines) {
                                val baseline = cursorTopY - item.style.fontSizePt
                                drawActualTextLine(
                                    cs = cs,
                                    logicalText = line,
                                    font = font,
                                    fontSize = item.style.fontSizePt,
                                    boxLeft = MARGIN_X,
                                    boxWidth = contentWidth,
                                    baselineY = baseline,
                                    alignment = item.style.alignment,
                                    baseRtl = isRtl,
                                    rgb = color,
                                    invisibleOverlay = false
                                )
                                cursorTopY -= lineStep
                            }
                            if (item.drawHeadingRule && item.isLastSliceOfBlock) {
                                cs.setStrokingColor(accentRgb[0], accentRgb[1], accentRgb[2])
                                cs.setLineWidth(1.0f)
                                cs.moveTo(MARGIN_X, cursorTopY + 4f)
                                cs.lineTo(MARGIN_X + contentWidth, cursorTopY + 4f)
                                cs.stroke()
                                cursorTopY -= 6f
                            }
                            if (item.isLastSliceOfBlock) cursorTopY -= item.style.spacingAfterPt
                        }

                        is ReflowPaginationEngine.ReflowItem.QuoteSlice -> {
                            val padX = 12f
                            val qWidth = (contentWidth - padX * 2f).coerceAtLeast(60f)
                            val font = pickFont(item.text, isBold = false, fonts)
                            val isRtl = ArabicPdfShaper.containsArabic(item.text)
                            val lines = wrapLogicalLines(item.text, font, item.style.fontSizePt, qWidth)
                            val lineStep = item.style.fontSizePt * item.style.lineSpacingMult + item.style.lineSpacingExtraPt
                            val boxH = (lines.size * lineStep + 14f).coerceAtLeast(24f)
                            cs.setNonStrokingColor(0.95f, 0.96f, 0.98f)
                            cs.addRect(MARGIN_X, cursorTopY - boxH, contentWidth, boxH)
                            cs.fill()
                            cs.setNonStrokingColor(accentRgb[0], accentRgb[1], accentRgb[2])
                            val barX = if (isRtl) MARGIN_X + contentWidth - 3f else MARGIN_X
                            cs.addRect(barX, cursorTopY - boxH, 3f, boxH)
                            cs.fill()
                            var qY = cursorTopY - 7f
                            for (line in lines) {
                                drawActualTextLine(
                                    cs = cs,
                                    logicalText = line,
                                    font = font,
                                    fontSize = item.style.fontSizePt,
                                    boxLeft = MARGIN_X + padX,
                                    boxWidth = qWidth,
                                    baselineY = qY - item.style.fontSizePt,
                                    alignment = BlockAlignment.START,
                                    baseRtl = isRtl,
                                    rgb = bodyRgb,
                                    invisibleOverlay = false
                                )
                                qY -= lineStep
                            }
                            cursorTopY -= (boxH + item.style.spacingAfterPt)
                        }

                        is ReflowPaginationEngine.ReflowItem.TableSegment -> {
                            val cols = item.colCount.coerceAtLeast(1)
                            val colW = contentWidth / cols
                            if (!item.title.isNullOrBlank()) {
                                val tFont = pickFont(item.title, isBold = true, fonts)
                                drawActualTextLine(
                                    cs = cs,
                                    logicalText = item.title,
                                    font = tFont,
                                    fontSize = 10.5f,
                                    boxLeft = MARGIN_X,
                                    boxWidth = contentWidth,
                                    baselineY = cursorTopY - 11f,
                                    alignment = BlockAlignment.START,
                                    baseRtl = item.isRtl,
                                    rgb = accentRgb,
                                    invisibleOverlay = false
                                )
                                cursorTopY -= 16f
                            }
                            for (row in item.rows) {
                                val rowH = row.heightPt.coerceAtLeast(20f)
                                val rowBottom = cursorTopY - rowH
                                if (row.isHeader) {
                                    cs.setNonStrokingColor(0.91f, 0.93f, 0.97f)
                                    cs.addRect(MARGIN_X, rowBottom, contentWidth, rowH)
                                    cs.fill()
                                }
                                cs.setStrokingColor(0.76f, 0.79f, 0.84f)
                                cs.setLineWidth(0.6f)
                                cs.addRect(MARGIN_X, rowBottom, contentWidth, rowH)
                                cs.stroke()
                                for (c in 0 until cols) {
                                    val cellIdx = if (item.isRtl) (cols - 1 - c) else c
                                    val cellX = MARGIN_X + c * colW
                                    if (c > 0) {
                                        cs.moveTo(cellX, rowBottom)
                                        cs.lineTo(cellX, cursorTopY)
                                        cs.stroke()
                                    }
                                    val cellText = row.cells.getOrNull(cellIdx).orEmpty()
                                    if (cellText.isNotBlank()) {
                                        val cFont = pickFont(cellText, isBold = row.isHeader, fonts)
                                        val lines = wrapLogicalLines(cellText, cFont, 9.2f, (colW - 8f).coerceAtLeast(18f))
                                        var cy = cursorTopY - 5f
                                        for (line in lines.take(4)) {
                                            drawActualTextLine(
                                                cs = cs,
                                                logicalText = line,
                                                font = cFont,
                                                fontSize = 9.2f,
                                                boxLeft = cellX + 4f,
                                                boxWidth = (colW - 8f).coerceAtLeast(12f),
                                                baselineY = cy - 9.2f,
                                                alignment = BlockAlignment.START,
                                                baseRtl = item.isRtl || ArabicPdfShaper.containsArabic(line),
                                                rgb = bodyRgb,
                                                invisibleOverlay = false
                                            )
                                            cy -= 11.5f
                                        }
                                    }
                                }
                                cursorTopY = rowBottom
                            }
                            cursorTopY -= 10f
                        }

                        is ReflowPaginationEngine.ReflowItem.FigureItem -> {
                            drawEmbeddedImage(pd, cs, item.imagePath, MARGIN_X, cursorTopY - item.heightDrawPt, item.widthPt, item.heightDrawPt, settings.quality)
                            cursorTopY -= item.heightDrawPt + 4f
                            if (!item.caption.isNullOrBlank()) {
                                val capFont = pickFont(item.caption, isBold = false, fonts)
                                drawActualTextLine(
                                    cs = cs,
                                    logicalText = item.caption,
                                    font = capFont,
                                    fontSize = 9f,
                                    boxLeft = MARGIN_X,
                                    boxWidth = contentWidth,
                                    baselineY = cursorTopY - 9f,
                                    alignment = BlockAlignment.CENTER,
                                    baseRtl = ArabicPdfShaper.containsArabic(item.caption),
                                    rgb = mutedRgb,
                                    invisibleOverlay = false
                                )
                                cursorTopY -= 14f
                            }
                            cursorTopY -= 8f
                        }
                    }
                }

                if (settings.includePageNumbers) {
                    val label = "$pageNum / $totalPages"
                    drawActualTextLine(
                        cs = cs,
                        logicalText = label,
                        font = fonts.latinFallback,
                        fontSize = 8.5f,
                        boxLeft = MARGIN_X,
                        boxWidth = contentWidth,
                        baselineY = 20f,
                        alignment = BlockAlignment.CENTER,
                        baseRtl = false,
                        rgb = mutedRgb,
                        invisibleOverlay = false
                    )
                }
            }
        }
        return totalPages
    }

    /**
     * Layout-preserving searchable PDF: renders the original/enhanced page image full-bleed
     * and overlays an **invisible logical-Unicode Arabic text layer** (`RenderingMode.NEITHER`)
     * positioned directly over each extracted block bounding box.
     */
    private fun exportOverlayPages(
        pd: PDDocument,
        document: ProjectDocument,
        settings: ExportSettings,
        fonts: FontBundle
    ): Int {
        val pageW = settings.pageSize.widthPt.toFloat()
        val pageH = settings.pageSize.heightPt.toFloat()
        val sortedPages = document.pages.sortedBy { it.pageIndex }
        if (sortedPages.isEmpty()) return 0

        for (page in sortedPages) {
            val pdPage = PDPage(PDRectangle(pageW, pageH))
            pd.addPage(pdPage)
            PDPageContentStream(pd, pdPage).use { cs ->
                val bgPath = page.originalImagePath?.takeIf { File(it).isFile }
                    ?: page.enhancedImagePath?.takeIf { File(it).isFile }
                if (bgPath != null && settings.includeImages) {
                    drawEmbeddedImage(pd, cs, bgPath, 0f, 0f, pageW, pageH, settings.quality)
                }

                cs.setRenderingMode(RenderingMode.NEITHER)
                for (block in page.blocks.sortedBy { it.readingOrder }) {
                    if (block.type == BlockType.IMAGE || block.isFullPageFallback) continue
                    val rawText = if (block.type == BlockType.TABLE) {
                        buildString {
                            if (block.text.isNotBlank()) append(block.text).append('\n')
                            block.tableData?.rows?.forEach { r ->
                                append(r.joinToString(" ")).append('\n')
                            }
                        }.trim()
                    } else {
                        block.text.trim()
                    }
                    if (rawText.isBlank()) continue

                    val box = block.boundingBox
                    val bx = (box.left * pageW).coerceIn(0f, pageW - 20f)
                    val bw = ((box.right - box.left) * pageW).coerceIn(24f, pageW - bx)
                    val topPdfY = pageH - (box.top * pageH).coerceIn(0f, pageH - 12f)
                    val bh = ((box.bottom - box.top) * pageH).coerceIn(12f, topPdfY)
                    val fontSize = (block.style.fontSizeSp * 0.85f).coerceIn(6f, 22f)
                    val font = pickFont(rawText, isBold = false, fonts)
                    val isRtl = when (block.style.direction) {
                        TextDirection.RTL -> true
                        TextDirection.LTR -> false
                        TextDirection.AUTO -> ArabicPdfShaper.containsArabic(rawText)
                    }
                    val lines = wrapLogicalLines(rawText, font, fontSize, bw)
                    val lineStep = (bh / lines.size.coerceAtLeast(1)).coerceIn(fontSize * 0.8f, fontSize * 1.6f)
                    var y = topPdfY
                    for (line in lines) {
                        drawActualTextLine(
                            cs = cs,
                            logicalText = line,
                            font = font,
                            fontSize = fontSize,
                            boxLeft = bx,
                            boxWidth = bw,
                            baselineY = (y - fontSize).coerceAtLeast(2f),
                            alignment = BlockAlignment.START,
                            baseRtl = isRtl,
                            rgb = floatArrayOf(0f, 0f, 0f),
                            invisibleOverlay = true
                        )
                        y -= lineStep
                    }
                }
                cs.setRenderingMode(RenderingMode.FILL)
            }
        }
        return sortedPages.size
    }

    private fun drawActualTextLine(
        cs: PDPageContentStream,
        logicalText: String,
        font: PDFont,
        fontSize: Float,
        boxLeft: Float,
        boxWidth: Float,
        baselineY: Float,
        alignment: BlockAlignment,
        baseRtl: Boolean,
        rgb: FloatArray,
        invisibleOverlay: Boolean
    ) {
        val safeLogical = logicalText.replace("\r", "").replace("\n", " ").trim()
        if (safeLogical.isEmpty()) return

        val visualCandidate = ArabicPdfShaper.shapeForPdfVisual(safeLogical, baseRtl = baseRtl)
        val visualText = sanitizeForFont(font, visualCandidate)
        if (visualText.isEmpty()) return

        val textWidth = measureStringWidth(font, visualText, fontSize)
        val drawX = when (alignment) {
            BlockAlignment.CENTER -> boxLeft + ((boxWidth - textWidth) * 0.5f).coerceAtLeast(0f)
            BlockAlignment.END -> if (baseRtl) boxLeft else boxLeft + (boxWidth - textWidth).coerceAtLeast(0f)
            BlockAlignment.START, BlockAlignment.JUSTIFY ->
                if (baseRtl) boxLeft + (boxWidth - textWidth).coerceAtLeast(0f) else boxLeft
        }

        val propsDict = COSDictionary().apply {
            setItem(COSName.ACTUAL_TEXT, COSString(safeLogical))
        }
        cs.beginMarkedContent(COSName.getPDFName("Span"), PDPropertyList.create(propsDict))
        cs.beginText()
        if (!invisibleOverlay) {
            cs.setNonStrokingColor(rgb[0], rgb[1], rgb[2])
        }
        cs.setFont(font, fontSize)
        cs.newLineAtOffset(drawX, baselineY)
        runCatching {
            cs.showText(visualText)
        }
        cs.endText()
        cs.endMarkedContent()
    }

    private fun wrapLogicalLines(
        text: String,
        font: PDFont,
        fontSize: Float,
        maxWidthPt: Float
    ): List<String> {
        val safeMax = maxWidthPt.coerceAtLeast(20f)
        val result = mutableListOf<String>()
        for (paragraph in text.split("\n")) {
            val trimmed = paragraph.trim()
            if (trimmed.isEmpty()) continue
            val words = trimmed.split(Regex("\\s+")).filter { it.isNotEmpty() }
            if (words.isEmpty()) continue
            val current = StringBuilder()
            for (word in words) {
                val candidate = if (current.isEmpty()) word else "$current $word"
                val w = measureStringWidth(
                    font,
                    sanitizeForFont(font, ArabicPdfShaper.shapeForPdfVisual(candidate)),
                    fontSize
                )
                if (current.isNotEmpty() && w > safeMax) {
                    result += current.toString()
                    current.setLength(0)
                    current.append(word)
                } else {
                    if (current.isNotEmpty()) current.append(' ')
                    current.append(word)
                }
            }
            if (current.isNotEmpty()) result += current.toString()
        }
        return result
    }

    private fun pickFont(text: String, isBold: Boolean, fonts: FontBundle): PDFont =
        if (ArabicPdfShaper.containsArabic(text)) {
            if (isBold) fonts.bold else fonts.regular
        } else {
            fonts.latinFallback
        }

    private fun measureStringWidth(font: PDFont, text: String, fontSize: Float): Float =
        if (text.isEmpty()) 0f
        else runCatching { (font.getStringWidth(text) / 1000f) * fontSize }.getOrDefault(text.length * fontSize * 0.45f)

    private fun sanitizeForFont(font: PDFont, text: String): String {
        val out = StringBuilder(text.length)
        for (ch in text) {
            if (ch == '\u200E' || ch == '\u200F' || ch == '\uFEFF') continue
            val ok = runCatching {
                font.encode(ch.toString())
                true
            }.getOrDefault(false)
            if (ok) {
                out.append(ch)
            } else if (ch.isWhitespace()) {
                out.append(' ')
            }
        }
        return out.toString()
    }

    private fun drawEmbeddedImage(
        pd: PDDocument,
        cs: PDPageContentStream,
        path: String,
        x: Float,
        y: Float,
        w: Float,
        h: Float,
        quality: ExportQuality
    ) {
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return
        val bmp = BitmapFactory.decodeFile(file.absolutePath) ?: return
        try {
            val pdImage = when (quality) {
                ExportQuality.PRINT_HIGH -> LosslessFactory.createFromImage(pd, bmp)
                ExportQuality.STANDARD -> JPEGFactory.createFromImage(pd, bmp, 0.85f)
                ExportQuality.COMPACT -> JPEGFactory.createFromImage(pd, bmp, 0.65f)
            }
            cs.drawImage(pdImage, x, y, w, h)
        } finally {
            bmp.recycle()
        }
    }

    private fun resolveImageDisplaySize(path: String, maxW: Float, maxH: Float): Pair<Float, Float>? {
        val file = File(path)
        if (!file.isFile || file.length() <= 0L) return null
        val opts = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        BitmapFactory.decodeFile(file.absolutePath, opts)
        val iw = opts.outWidth
        val ih = opts.outHeight
        if (iw <= 0 || ih <= 0) return null
        val scale = minOf(maxW / iw.toFloat(), maxH / ih.toFloat(), 1f)
        return (iw * scale).coerceAtLeast(24f) to (ih * scale).coerceAtLeast(24f)
    }

    private fun hexToRgb(hex: String?, default: FloatArray): FloatArray {
        val clean = hex?.trim()?.removePrefix("#") ?: return default
        if (clean.length != 6) return default
        return runCatching {
            floatArrayOf(
                clean.substring(0, 2).toInt(16) / 255f,
                clean.substring(2, 4).toInt(16) / 255f,
                clean.substring(4, 6).toInt(16) / 255f
            )
        }.getOrDefault(default)
    }
}
