package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.example.domain.model.EnhancementOptions
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Non-destructive on-device page image enhancement pipeline.
 * Preserves Arabic dots and diacritics by avoiding aggressive binarization.
 */
object ImageEnhancer {

    fun enhance(source: Bitmap, options: EnhancementOptions): Bitmap {
        var working = if (options.rotationDeg != 0 || options.deskewDeg != 0f) {
            rotateBitmap(source, options.rotationDeg + options.deskewDeg)
        } else {
            source.copy(Bitmap.Config.ARGB_8888, true)
        }

        val width = working.width
        val height = working.height
        val pixels = IntArray(width * height)
        working.getPixels(pixels, 0, width, 0, 0, width, height)

        if (options.removeShadows) {
            normalizeShadows(pixels, width, height)
        }

        if (options.autoContrast || options.grayscaleMode) {
            applyContrastAndTone(
                pixels = pixels,
                autoContrast = options.autoContrast,
                grayscale = options.grayscaleMode,
                preserveDiacritics = options.preserveDiacritics
            )
        }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, width, 0, 0, width, height)

        if (working !== source && working !== output) {
            working.recycle()
        }

        return if (options.sharpenText) {
            val sharpened = applyGentleSharpen(output)
            if (sharpened !== output) output.recycle()
            sharpened
        } else {
            output
        }
    }

    private fun rotateBitmap(source: Bitmap, degrees: Float): Bitmap {
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(source, 0, 0, source.width, source.height, matrix, true)
        val whiteCanvasBitmap = Bitmap.createBitmap(rotated.width, rotated.height, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(whiteCanvasBitmap)
        canvas.drawColor(Color.WHITE)
        canvas.drawBitmap(rotated, 0f, 0f, Paint(Paint.ANTI_ALIAS_FLAG or Paint.FILTER_BITMAP_FLAG))
        if (rotated !== source) rotated.recycle()
        return whiteCanvasBitmap
    }

    /**
     * Coarse block-wise background illumination leveling to soften phone-camera shadows.
     */
    private fun normalizeShadows(pixels: IntArray, width: Int, height: Int) {
        val cols = 12
        val rows = 16
        val cellW = max(1, width / cols)
        val cellH = max(1, height / rows)
        val bgLum = FloatArray(cols * rows)

        for (r in 0 until rows) {
            val y0 = r * cellH
            val y1 = min(height, if (r == rows - 1) height else y0 + cellH)
            for (c in 0 until cols) {
                val x0 = c * cellW
                val x1 = min(width, if (c == cols - 1) width else x0 + cellW)
                var maxLum = 180f
                val stepY = max(1, (y1 - y0) / 10)
                val stepX = max(1, (x1 - x0) / 10)
                var sumTop = 0f
                var countTop = 0
                for (y in y0 until y1 step stepY) {
                    for (x in x0 until x1 step stepX) {
                        val p = pixels[y * width + x]
                        val lum = 0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)
                        if (lum > 140f) {
                            sumTop += lum
                            countTop++
                        }
                        if (lum > maxLum) maxLum = lum
                    }
                }
                bgLum[r * cols + c] = if (countTop > 0) (sumTop / countTop).coerceIn(170f, 255f) else maxLum
            }
        }

        for (y in 0 until height) {
            val r = min(rows - 1, y / cellH)
            for (x in 0 until width) {
                val c = min(cols - 1, x / cellW)
                val localBg = bgLum[r * cols + c]
                val scale = (252f / localBg).coerceIn(1f, 1.38f)
                val idx = y * width + x
                val p = pixels[idx]
                val red = (Color.red(p) * scale).roundToInt().coerceIn(0, 255)
                val grn = (Color.green(p) * scale).roundToInt().coerceIn(0, 255)
                val blu = (Color.blue(p) * scale).roundToInt().coerceIn(0, 255)
                pixels[idx] = Color.argb(255, red, grn, blu)
            }
        }
    }

    private fun applyContrastAndTone(
        pixels: IntArray,
        autoContrast: Boolean,
        grayscale: Boolean,
        preserveDiacritics: Boolean
    ) {
        val hist = IntArray(256)
        if (autoContrast) {
            val stride = max(1, pixels.size / 40_000)
            for (i in pixels.indices step stride) {
                val p = pixels[i]
                val lum = (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p))
                    .roundToInt().coerceIn(0, 255)
                hist[lum]++
            }
        }
        val total = hist.sum().coerceAtLeast(1)
        var low = 0
        var high = 255
        if (autoContrast) {
            var acc = 0
            val lowTarget = (total * if (preserveDiacritics) 0.01f else 0.025f).toInt()
            val highTarget = (total * 0.985f).toInt()
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= lowTarget) {
                    low = i
                    break
                }
            }
            acc = 0
            for (i in 0..255) {
                acc += hist[i]
                if (acc >= highTarget) {
                    high = i
                    break
                }
            }
            low = low.coerceIn(0, 90)
            high = high.coerceIn(190, 255)
        }
        val range = (high - low).coerceAtLeast(40).toFloat()

        for (i in pixels.indices) {
            val p = pixels[i]
            var r = Color.red(p).toFloat()
            var g = Color.green(p).toFloat()
            var b = Color.blue(p).toFloat()

            if (autoContrast) {
                r = (((r - low) / range) * 255f).coerceIn(0f, 255f)
                g = (((g - low) / range) * 255f).coerceIn(0f, 255f)
                b = (((b - low) / range) * 255f).coerceIn(0f, 255f)
            }

            if (grayscale) {
                val gray = (0.299f * r + 0.587f * g + 0.114f * b).roundToInt().coerceIn(0, 255)
                pixels[i] = Color.argb(255, gray, gray, gray)
            } else {
                pixels[i] = Color.argb(255, r.roundToInt(), g.roundToInt(), b.roundToInt())
            }
        }
    }

    /**
     * Gentle 3x3 unsharp kernel to sharpen small text without halo artifacts.
     */
    private fun applyGentleSharpen(source: Bitmap): Bitmap {
        val w = source.width
        val h = source.height
        val src = IntArray(w * h)
        val dst = IntArray(w * h)
        source.getPixels(src, 0, w, 0, 0, w, h)
        src.copyInto(dst)

        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val idx = rowOff + x
                val c = src[idx]
                val n = src[idx - w]
                val s = src[idx + w]
                val l = src[idx - 1]
                val r = src[idx + 1]

                val red = ((Color.red(c) * 1.45f) - (Color.red(n) + Color.red(s) + Color.red(l) + Color.red(r)) * 0.1125f)
                    .roundToInt().coerceIn(0, 255)
                val grn = ((Color.green(c) * 1.45f) - (Color.green(n) + Color.green(s) + Color.green(l) + Color.green(r)) * 0.1125f)
                    .roundToInt().coerceIn(0, 255)
                val blu = ((Color.blue(c) * 1.45f) - (Color.blue(n) + Color.blue(s) + Color.blue(l) + Color.blue(r)) * 0.1125f)
                    .roundToInt().coerceIn(0, 255)
                dst[idx] = Color.argb(255, red, grn, blu)
            }
        }

        val out = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        out.setPixels(dst, 0, w, 0, 0, w, h)
        return out
    }
}
