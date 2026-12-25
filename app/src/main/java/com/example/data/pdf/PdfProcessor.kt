package com.example.data.pdf

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.pdf.PdfDocument
import android.graphics.pdf.PdfRenderer
import android.net.Uri
import android.os.ParcelFileDescriptor
import android.provider.OpenableColumns
import com.example.domain.model.PageType
import java.io.File
import java.io.FileOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class PdfInspectionResult(
    val sourceFileName: String,
    val originalFilePath: String,
    val fileSizeBytes: Long,
    val pageCount: Int,
    val firstPageWidth: Int,
    val firstPageHeight: Int,
    val isEncrypted: Boolean,
    val isCorrupted: Boolean,
    val errorMessage: String? = null
)

data class RenderedPageResult(
    val pageIndex: Int,
    val widthPx: Int,
    val heightPx: Int,
    val bitmapPath: String,
    val classifiedType: PageType,
    val inkDensity: Float,
    val tableLikelihood: Float
)

/**
 * Handles safe PDF/image ingestion, validation, rendering via native PdfRenderer,
 * and heuristic page-type classification without mutating original source files.
 */
object PdfProcessor {
    const val MAX_SUPPORTED_PAGE_COUNT = 500
    const val MAX_SOURCE_FILE_BYTES = 250L * 1024L * 1024L
    const val MAX_ENHANCED_UPLOAD_BYTES = 250L * 1024L * 1024L


    fun projectDir(context: Context, projectId: String): File {
        val dir = File(context.filesDir, "projects/$projectId")
        if (!dir.exists()) dir.mkdirs()
        return dir
    }

    fun copyAndInspectPdf(context: Context, uri: Uri, projectId: String): PdfInspectionResult {
        val displayName = resolveDisplayName(context, uri) ?: "document.pdf"
        val dir = projectDir(context, projectId)
        val originalFile = File(dir, "original.pdf")

        return try {
            context.contentResolver.openInputStream(uri)?.use { input ->
                FileOutputStream(originalFile).use { output ->
                    input.copyTo(output)
                }
            } ?: return PdfInspectionResult(
                sourceFileName = displayName,
                originalFilePath = "",
                fileSizeBytes = 0L,
                pageCount = 0,
                firstPageWidth = 595,
                firstPageHeight = 842,
                isEncrypted = false,
                isCorrupted = true,
                errorMessage = "Unable to open selected file stream."
            )
            inspectLocalPdf(originalFile, displayName)
        } catch (e: Exception) {
            PdfInspectionResult(
                sourceFileName = displayName,
                originalFilePath = originalFile.absolutePath,
                fileSizeBytes = originalFile.length(),
                pageCount = 0,
                firstPageWidth = 595,
                firstPageHeight = 842,
                isEncrypted = false,
                isCorrupted = true,
                errorMessage = e.localizedMessage ?: "Failed to import PDF."
            )
        }
    }

    fun importImagesAsPdf(context: Context, uris: List<Uri>, projectId: String): PdfInspectionResult {
        val dir = projectDir(context, projectId)
        val pdfFile = File(dir, "original.pdf")
        val firstName = uris.firstOrNull()?.let { resolveDisplayName(context, it) } ?: "scanned_pages.pdf"
        val docName = firstName.substringBeforeLast('.') + "_scan.pdf"

        return try {
            val pdfDoc = PdfDocument()
            var firstW = 595
            var firstH = 842
            var added = 0
            uris.forEachIndexed { idx, uri ->
                val bmp = context.contentResolver.openInputStream(uri)?.use {
                    BitmapFactory.decodeStream(it)
                } ?: return@forEachIndexed
                val targetW = 1240
                val scale = targetW.toFloat() / bmp.width.coerceAtLeast(1)
                val targetH = (bmp.height * scale).toInt().coerceIn(400, 2200)
                if (added == 0) {
                    firstW = targetW
                    firstH = targetH
                }
                val pageInfo = PdfDocument.PageInfo.Builder(targetW, targetH, added + 1).create()
                val page = pdfDoc.startPage(pageInfo)
                page.canvas.drawColor(Color.WHITE)
                val mat = Matrix().apply { postScale(scale, scale) }
                page.canvas.drawBitmap(bmp, mat, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
                pdfDoc.finishPage(page)
                bmp.recycle()
                added++
            }
            if (added == 0) {
                pdfDoc.close()
                return PdfInspectionResult(docName, "", 0L, 0, firstW, firstH, false, true, "No valid images.")
            }
            FileOutputStream(pdfFile).use { pdfDoc.writeTo(it) }
            pdfDoc.close()
            inspectLocalPdf(pdfFile, docName)
        } catch (e: Exception) {
            PdfInspectionResult(docName, "", 0L, 0, 595, 842, false, true, e.localizedMessage)
        }
    }

    fun inspectLocalPdf(file: File, displayName: String): PdfInspectionResult {
        if (!file.exists() || file.length() < 8L) {
            return PdfInspectionResult(displayName, file.absolutePath, 0L, 0, 595, 842, false, true, "Empty or missing file.")
        }
        return try {
            ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
                PdfRenderer(pfd).use { renderer ->
                    val count = renderer.pageCount
                    var w = 595
                    var h = 842
                    if (count > 0) {
                        renderer.openPage(0).use { page ->
                            w = page.width
                            h = page.height
                        }
                    }
                    PdfInspectionResult(
                        sourceFileName = displayName,
                        originalFilePath = file.absolutePath,
                        fileSizeBytes = file.length(),
                        pageCount = count,
                        firstPageWidth = w,
                        firstPageHeight = h,
                        isEncrypted = false,
                        isCorrupted = count == 0
                    )
                }
            }
        } catch (_: SecurityException) {
            PdfInspectionResult(
                sourceFileName = displayName,
                originalFilePath = file.absolutePath,
                fileSizeBytes = file.length(),
                pageCount = 0,
                firstPageWidth = 595,
                firstPageHeight = 842,
                isEncrypted = true,
                isCorrupted = false,
                errorMessage = "PDF is password-protected."
            )
        } catch (e: Exception) {
            PdfInspectionResult(
                sourceFileName = displayName,
                originalFilePath = file.absolutePath,
                fileSizeBytes = file.length(),
                pageCount = 0,
                firstPageWidth = 595,
                firstPageHeight = 842,
                isEncrypted = false,
                isCorrupted = true,
                errorMessage = e.localizedMessage ?: "Invalid PDF format."
            )
        }
    }

    fun renderPage(
        pdfPath: String,
        outputDir: File,
        pageIndex: Int,
        maxWidthPx: Int = 1080
    ): RenderedPageResult {
        val file = File(pdfPath)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val safeIndex = pageIndex.coerceIn(0, (renderer.pageCount - 1).coerceAtLeast(0))
                renderer.openPage(safeIndex).use { page ->
                    return renderOpenedPage(page, outputDir, safeIndex, maxWidthPx)
                }
            }
        }
    }

    /**
     * Renders a multi-page PDF with one PdfRenderer/PFD lifecycle instead of
     * reopening and reparsing the PDF for every page. Only one Bitmap is live
     * at a time; the returned objects contain file paths and small metadata.
     */
    fun renderPages(
        pdfPath: String,
        outputDir: File,
        pageCount: Int,
        maxWidthPx: Int = 1080,
        onPageRendered: (RenderedPageResult) -> Unit = {}
    ): List<RenderedPageResult> {
        val results = ArrayList<RenderedPageResult>(pageCount.coerceAtLeast(0))
        val file = File(pdfPath)
        ParcelFileDescriptor.open(file, ParcelFileDescriptor.MODE_READ_ONLY).use { pfd ->
            PdfRenderer(pfd).use { renderer ->
                val total = min(pageCount.coerceAtLeast(0), renderer.pageCount)
                for (index in 0 until total) {
                    val result = renderer.openPage(index).use { page ->
                        renderOpenedPage(page, outputDir, index, maxWidthPx)
                    }
                    results += result
                    onPageRendered(result)
                }
            }
        }
        return results
    }

    private fun renderOpenedPage(
        page: PdfRenderer.Page,
        outputDir: File,
        pageIndex: Int,
        maxWidthPx: Int
    ): RenderedPageResult {
        val scale = maxWidthPx.toFloat() / page.width.coerceAtLeast(1)
        val renderW = max(360, min(1400, (page.width * scale).toInt()))
        val renderH = max(480, (page.height * (renderW.toFloat() / page.width.coerceAtLeast(1))).toInt())
        val bitmap = Bitmap.createBitmap(renderW, renderH, Bitmap.Config.ARGB_8888)
        try {
            val canvas = Canvas(bitmap)
            canvas.drawColor(Color.WHITE)
            page.render(bitmap, null, null, PdfRenderer.Page.RENDER_MODE_FOR_DISPLAY)

            val outFile = File(outputDir, "original_page_$pageIndex.jpg")
            FileOutputStream(outFile).use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 92, stream)
            }

            val classification = classifyBitmap(bitmap)
            return RenderedPageResult(
                pageIndex = pageIndex,
                widthPx = renderW,
                heightPx = renderH,
                bitmapPath = outFile.absolutePath,
                classifiedType = classification.first,
                inkDensity = classification.second,
                tableLikelihood = classification.third
            )
        } finally {
            bitmap.recycle()
        }
    }

    /**
     * Heuristic page classification using luminance distribution, saturation,
     * and horizontal/vertical ruling line continuity. Reads one row at a time to
     * avoid thousands of per-pixel JNI getPixel() calls.
     */
    private fun classifyBitmap(bitmap: Bitmap): Triple<PageType, Float, Float> {
        val w = bitmap.width
        val h = bitmap.height
        val stepX = max(1, w / 160)
        val stepY = max(1, h / 200)

        var darkCount = 0
        var coloredCount = 0
        var total = 0
        val rowDark = IntArray(h / stepY + 1)
        val colDark = IntArray(w / stepX + 1)
        val rowPixels = IntArray(w)

        var gy = 0
        var y = 0
        while (y < h && gy < rowDark.size) {
            bitmap.getPixels(rowPixels, 0, w, 0, y, w, 1)
            var gx = 0
            var x = 0
            while (x < w && gx < colDark.size) {
                val p = rowPixels[x]
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF
                val lum = (r * 77 + g * 150 + b * 29) shr 8
                val chroma = max(abs(r - g), max(abs(g - b), abs(r - b)))
                if (lum < 185) {
                    darkCount++
                    rowDark[gy]++
                    colDark[gx]++
                }
                if (chroma > 35 && lum < 235) {
                    coloredCount++
                }
                total++
                x += stepX
                gx++
            }
            y += stepY
            gy++
        }

        val inkDensity = darkCount.toFloat() / total.coerceAtLeast(1)
        val colorRatio = coloredCount.toFloat() / total.coerceAtLeast(1)
        val hLines = rowDark.count { it > (colDark.size * 0.45f) }
        val vLines = colDark.count { it > (rowDark.size * 0.30f) }
        val tableScore = ((hLines * 0.12f) + (vLines * 0.15f)).coerceIn(0f, 1f)

        val type = when {
            tableScore >= 0.48f -> PageType.TABLE_HEAVY
            colorRatio >= 0.16f && inkDensity >= 0.18f -> PageType.DIAGRAM_CHART
            inkDensity > 0.30f -> PageType.SCANNED_IMAGE
            colorRatio >= 0.05f -> PageType.MIXED
            else -> PageType.DIGITAL_TEXT
        }
        return Triple(type, inkDensity, tableScore)
    }

    private fun resolveDisplayName(context: Context, uri: Uri): String? {
        return runCatching {
            context.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)
                ?.use { cursor ->
                    if (cursor.moveToFirst()) cursor.getString(0) else null
                }
        }.getOrNull()
    }
}
