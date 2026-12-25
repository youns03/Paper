package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.example.domain.model.EnhancementOptions
import kotlin.math.max
import kotlin.math.min

/**
 * Non-destructive on-device page image enhancement pipeline.
 *
 * Uses a single working pixel buffer, integer bit-shift RGB extraction, a 256-entry
 * contrast LUT, and a 2-row ring buffer for 3x3 sharpening to cut allocations and
 * per-pixel float math while preserving Arabic dots and diacritics.
 */
object ImageEnhancer {

    fun enhance(source: Bitmap, options: EnhancementOptions): Bitmap {
        val needsRotation = options.rotationDeg != 0 || options.deskewDeg != 0f
        val rotated = if (needsRotation) {
            rotateBitmap(source, options.rotationDeg + options.deskewDeg)
        } else {
            source
        }

        val width = rotated.width
        val height = rotated.height
        val pixels = IntArray(width * height)
        rotated.getPixels(pixels, 0, width, 0, 0, width, height)
        if (rotated !== source) {
            rotated.recycle()
        }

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

        if (options.sharpenText && width > 2 && height > 2) {
            applyGentleSharpenInPlace(pixels, width, height)
        }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, width, 0, 0, width, height)
        return output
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
     * Coarse block-wise background illumination leveling using fixed-point integer scaling
     * to soften phone-camera shadows without washing out faint Arabic diacritics.
     */
    private fun normalizeShadows(pixels: IntArray, width: Int, height: Int) {
        val cols = 12
        val rows = 16
        val cellW = max(1, width / cols)
        val cellH = max(1, height / rows)
        // Fixed-point scale factor multiplied by 256 (range 256..353 == 1.0x..1.38x).
        val bgScaleFp = IntArray(cols * rows)

        for (r in 0 until rows) {
            val y0 = r * cellH
            val y1 = min(height, if (r == rows - 1) height else y0 + cellH)
            for (c in 0 until cols) {
                val x0 = c * cellW
                val x1 = min(width, if (c == cols - 1) width else x0 + cellW)
                var maxLum = 180
                val stepY = max(1, (y1 - y0) / 10)
                val stepX = max(1, (x1 - x0) / 10)
                var sumTop = 0
                var countTop = 0
                var y = y0
                while (y < y1) {
                    val rowOff = y * width
                    var x = x0
                    while (x < x1) {
                        val p = pixels[rowOff + x]
                        val red = (p shr 16) and 0xFF
                        val grn = (p shr 8) and 0xFF
                        val blu = p and 0xFF
                        val lum = (red * 77 + grn * 150 + blu * 29) shr 8
                        if (lum > 140) {
                            sumTop += lum
                            countTop++
                        }
                        if (lum > maxLum) maxLum = lum
                        x += stepX
                    }
                    y += stepY
                }
                val localBg = if (countTop > 0) (sumTop / countTop).coerceIn(170, 255) else maxLum
                bgScaleFp[r * cols + c] = ((252 shl 8) / localBg.coerceAtLeast(1)).coerceIn(256, 353)
            }
        }

        for (y in 0 until height) {
            val rOff = min(rows - 1, y / cellH) * cols
            val rowOff = y * width
            for (x in 0 until width) {
                val scaleFp = bgScaleFp[rOff + min(cols - 1, x / cellW)]
                if (scaleFp <= 256) continue
                val idx = rowOff + x
                val p = pixels[idx]
                val red = ((((p shr 16) and 0xFF) * scaleFp) + 128) shr 8
                val grn = ((((p shr 8) and 0xFF) * scaleFp) + 128) shr 8
                val blu = (((p and 0xFF) * scaleFp) + 128) shr 8
                pixels[idx] = OPAQUE_BLACK or
                    ((if (red > 255) 255 else red) shl 16) or
                    ((if (grn > 255) 255 else grn) shl 8) or
                    (if (blu > 255) 255 else blu)
            }
        }
    }

    private fun applyContrastAndTone(
        pixels: IntArray,
        autoContrast: Boolean,
        grayscale: Boolean,
        preserveDiacritics: Boolean
    ) {
        val lut = if (autoContrast) {
            val hist = IntArray(256)
            val stride = max(1, pixels.size / 40_000)
            var total = 0
            var i = 0
            while (i < pixels.size) {
                val p = pixels[i]
                val lum = (((p shr 16) and 0xFF) * 77 +
                    ((p shr 8) and 0xFF) * 150 +
                    (p and 0xFF) * 29) shr 8
                hist[lum]++
                total++
                i += stride
            }
            val safeTotal = total.coerceAtLeast(1)
            val lowTarget = (safeTotal * if (preserveDiacritics) 0.01f else 0.025f).toInt()
            val highTarget = (safeTotal * 0.985f).toInt()
            var low = 0
            var high = 255
            var acc = 0
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= lowTarget) {
                    low = v
                    break
                }
            }
            acc = 0
            for (v in 0..255) {
                acc += hist[v]
                if (acc >= highTarget) {
                    high = v
                    break
                }
            }
            low = low.coerceIn(0, 90)
            high = high.coerceIn(190, 255)
            val range = (high - low).coerceAtLeast(40)
            IntArray(256) { v ->
                (((v - low) * 255) / range).coerceIn(0, 255)
            }
        } else {
            null
        }

        if (lut != null && grayscale) {
            for (i in pixels.indices) {
                val p = pixels[i]
                val red = lut[(p shr 16) and 0xFF]
                val grn = lut[(p shr 8) and 0xFF]
                val blu = lut[p and 0xFF]
                val gray = (red * 77 + grn * 150 + blu * 29) shr 8
                pixels[i] = OPAQUE_BLACK or (gray shl 16) or (gray shl 8) or gray
            }
        } else if (lut != null) {
            for (i in pixels.indices) {
                val p = pixels[i]
                val red = lut[(p shr 16) and 0xFF]
                val grn = lut[(p shr 8) and 0xFF]
                val blu = lut[p and 0xFF]
                pixels[i] = OPAQUE_BLACK or (red shl 16) or (grn shl 8) or blu
            }
        } else if (grayscale) {
            for (i in pixels.indices) {
                val p = pixels[i]
                val gray = (((p shr 16) and 0xFF) * 77 +
                    ((p shr 8) and 0xFF) * 150 +
                    (p and 0xFF) * 29) shr 8
                pixels[i] = OPAQUE_BLACK or (gray shl 16) or (gray shl 8) or gray
            }
        }
    }

    /**
     * Gentle in-place 3x3 unsharp kernel using a 2-row buffer (~10 KB extra RAM instead
     * of a full duplicate page array). Fixed-point weights keep exact DC gain of 1.0:
     * center = 372/256 (~1.453), 4 cardinal neighbors = -29/256 each (~-0.113).
     */
    private fun applyGentleSharpenInPlace(pixels: IntArray, w: Int, h: Int) {
        val prevRow = IntArray(w)
        val curRow = IntArray(w)
        System.arraycopy(pixels, 0, prevRow, 0, w)
        System.arraycopy(pixels, w, curRow, 0, w)

        for (y in 1 until h - 1) {
            val rowOff = y * w
            val nextOff = rowOff + w
            var x = 1
            while (x < w - 1) {
                val c = curRow[x]
                val n = prevRow[x]
                val s = pixels[nextOff + x]
                val l = curRow[x - 1]
                val r = curRow[x + 1]

                var red = (((c shr 16) and 0xFF) * 372 -
                    (((n shr 16) and 0xFF) + ((s shr 16) and 0xFF) +
                        ((l shr 16) and 0xFF) + ((r shr 16) and 0xFF)) * 29 + 128) shr 8
                var grn = (((c shr 8) and 0xFF) * 372 -
                    (((n shr 8) and 0xFF) + ((s shr 8) and 0xFF) +
                        ((l shr 8) and 0xFF) + ((r shr 8) and 0xFF)) * 29 + 128) shr 8
                var blu = ((c and 0xFF) * 372 -
                    ((n and 0xFF) + (s and 0xFF) + (l and 0xFF) + (r and 0xFF)) * 29 + 128) shr 8

                if (red < 0) red = 0 else if (red > 255) red = 255
                if (grn < 0) grn = 0 else if (grn > 255) grn = 255
                if (blu < 0) blu = 0 else if (blu > 255) blu = 255

                pixels[rowOff + x] = OPAQUE_BLACK or (red shl 16) or (grn shl 8) or blu
                x++
            }
            System.arraycopy(curRow, 0, prevRow, 0, w)
            System.arraycopy(pixels, nextOff, curRow, 0, w)
        }
    }

    private const val OPAQUE_BLACK = -0x1000000
}
