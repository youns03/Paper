package com.example.data.pdf

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import android.graphics.Paint
import com.example.domain.model.EnhancementOptions
import kotlin.math.max
import kotlin.math.min

data class ImageQualityMetrics(
    val qualityScore: Float,
    val sharpnessScore: Float,
    val contrastScore: Float,
    val backgroundUniformity: Float,
    val inkDensity: Float,
    val estimatedSkewDeg: Float,
    val isBlurry: Boolean,
    val isLowContrast: Boolean,
    val isBlank: Boolean
)

/**
 * Non-destructive on-device page image enhancement pipeline.
 *
 * Uses a single working pixel buffer, integer bit-shift RGB extraction, a 256-entry
 * contrast LUT, and a 2-row ring buffer for 3x3 sharpening to cut allocations and
 * per-pixel float math while preserving Arabic dots and diacritics.
 */
object ImageEnhancer {

    fun enhance(source: Bitmap, options: EnhancementOptions): Bitmap =
        enhanceWithMetrics(source, options).first

    /**
     * Enhances [source] and returns both the enhanced bitmap and measured [ImageQualityMetrics]
     * so downstream OCR verification can distinguish poor image quality from engine disagreement.
     */
    fun enhanceWithMetrics(
        source: Bitmap,
        options: EnhancementOptions,
        autoDeskew: Boolean = true
    ): Pair<Bitmap, ImageQualityMetrics> {
        val detectedSkew = if (autoDeskew && options.deskewDeg == 0f) {
            estimateSkewAngleDeg(source)
        } else {
            options.deskewDeg
        }
        val effectiveDeskew = if (kotlin.math.abs(detectedSkew) >= 0.4f) detectedSkew else 0f
        val needsRotation = options.rotationDeg != 0 || effectiveDeskew != 0f
        val rotated = if (needsRotation) {
            rotateBitmap(source, options.rotationDeg + effectiveDeskew)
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

        // Measure source quality FIRST so clean digital/crisp scans are NOT over-processed.
        val sourceMetrics = assessPixelsQuality(pixels, width, height, effectiveDeskew)
        var modified = false

        if (options.removeShadows && sourceMetrics.backgroundUniformity < 0.88f) {
            normalizeShadows(pixels, width, height)
            modified = true
        }

        val needContrast = options.autoContrast && sourceMetrics.contrastScore < 0.72f
        if (needContrast || options.grayscaleMode) {
            applyContrastAndTone(
                pixels = pixels,
                autoContrast = needContrast,
                grayscale = options.grayscaleMode,
                preserveDiacritics = options.preserveDiacritics
            )
            modified = true
        }

        if (options.sharpenText && sourceMetrics.sharpnessScore < 0.65f && width > 2 && height > 2) {
            applyGentleSharpenInPlace(pixels, width, height)
            modified = true
        }

        val finalMetrics = if (modified) {
            assessPixelsQuality(pixels, width, height, effectiveDeskew)
        } else {
            sourceMetrics
        }
        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, width, 0, 0, width, height)
        return output to finalMetrics
    }

    /**
     * Produces a secondary enhanced image variant for retrying uncertain OCR regions:
     * gentle upscaling (for tiny Arabic glyphs/dots) + mild background leveling + local contrast
     * + isolated 1px speckle suppression (never eroding 2x2+ Arabic dots or diacritics).
     */
    fun createRetryVariant(source: Bitmap, preserveDiacritics: Boolean = true): Bitmap {
        val upscaled = upscaleCropIfSmall(source, minHeightPx = 64, maxScale = 2.5f)
        val width = upscaled.width
        val height = upscaled.height
        val pixels = IntArray(width * height)
        upscaled.getPixels(pixels, 0, width, 0, 0, width, height)
        if (upscaled !== source) upscaled.recycle()

        normalizeShadows(pixels, width, height)
        applyAdaptiveLocalContrast(pixels, width, height, preserveDiacritics)
        if (width > 2 && height > 2) {
            removeIsolatedSinglePixelSpeckles(pixels, width, height)
        }

        val output = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888)
        output.setPixels(pixels, 0, width, 0, 0, width, height)
        return output
    }

    /**
     * Upscales small Arabic text crops (e.g., footnotes, table cells, low-DPI PDF lines)
     * using bilinear filtering so dots and diacritics survive recognition resizing.
     */
    fun upscaleCropIfSmall(source: Bitmap, minHeightPx: Int = 52, maxScale: Float = 2.5f): Bitmap {
        if (source.height <= 0 || source.width <= 0 || source.height >= minHeightPx) return source
        val scale = (minHeightPx.toFloat() / source.height.toFloat()).coerceIn(1f, maxScale)
        if (scale <= 1.08f) return source
        val newW = (source.width * scale).toInt().coerceAtMost(2400)
        val newH = (source.height * scale).toInt().coerceAtMost(640)
        if (newW <= source.width && newH <= source.height) return source
        return runCatching { Bitmap.createScaledBitmap(source, newW, newH, true) }.getOrDefault(source)
    }

    /**
     * Adds a clean background-colored border around tight text-line crops so PaddleOCR CTC
     * never clips leading/trailing Alef, Hamza, dots, or diacritics at the crop edges.
     */
    fun padWithBackground(source: Bitmap, padX: Int = 8, padY: Int = 4): Bitmap {
        val w = source.width
        val h = source.height
        if (w < 4 || h < 4) return source
        // Estimate light background color from corner pixels.
        val corners = intArrayOf(
            source.getPixel(0, 0),
            source.getPixel(w - 1, 0),
            source.getPixel(0, h - 1),
            source.getPixel(w - 1, h - 1)
        )
        var rSum = 0; var gSum = 0; var bSum = 0
        for (c in corners) {
            rSum += (c shr 16) and 0xFF
            gSum += (c shr 8) and 0xFF
            bSum += c and 0xFF
        }
        val bg = Color.rgb((rSum / 4).coerceIn(200, 255), (gSum / 4).coerceIn(200, 255), (bSum / 4).coerceIn(200, 255))
        val out = Bitmap.createBitmap(w + padX * 2, h + padY * 2, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(bg)
        canvas.drawBitmap(source, padX.toFloat(), padY.toFloat(), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    fun assessQuality(bitmap: Bitmap, estimatedSkewDeg: Float = 0f): ImageQualityMetrics {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)
        return assessPixelsQuality(pixels, w, h, estimatedSkewDeg)
    }

    /**
     * Estimates mild page skew angle (-8°..+8°) by maximizing variance of horizontal
     * dark-pixel projection profiles on a downsampled grayscale grid.
     */
    fun estimateSkewAngleDeg(source: Bitmap): Float {
        val maxSide = 360
        val scale = min(1f, maxSide.toFloat() / max(source.width, source.height).coerceAtLeast(1))
        val w = max(64, (source.width * scale).toInt())
        val h = max(64, (source.height * scale).toInt())
        val small = if (w == source.width && h == source.height) source else {
            Bitmap.createScaledBitmap(source, w, h, true)
        }
        val pixels = IntArray(w * h)
        small.getPixels(pixels, 0, w, 0, 0, w, h)
        if (small !== source) small.recycle()

        // Precompute sparse dark-pixel coordinates for fast angle projection scoring.
        val darkX = ArrayList<Int>(4096)
        val darkY = ArrayList<Int>(4096)
        val step = if (w * h > 80_000) 2 else 1
        var y = 0
        while (y < h) {
            val rowOff = y * w
            var x = 0
            while (x < w) {
                val p = pixels[rowOff + x]
                val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                if (lum < 155) {
                    darkX.add(x - w / 2)
                    darkY.add(y - h / 2)
                }
                x += step
            }
            y += step
        }
        if (darkX.size < 120) return 0f

        var bestAngle = 0f
        var bestScore = -1.0
        val maxBins = h + w
        val halfBins = maxBins / 2
        val bins = IntArray(maxBins)

        var angle = -8.0
        while (angle <= 8.0) {
            val rad = Math.toRadians(angle)
            val sinA = kotlin.math.sin(rad)
            val cosA = kotlin.math.cos(rad)
            bins.fill(0)
            for (i in darkX.indices) {
                val yRot = (darkX[i] * sinA + darkY[i] * cosA).toInt() + halfBins
                if (yRot in 0 until maxBins) bins[yRot]++
            }
            var sumSq = 0.0
            for (i in 1 until maxBins) {
                val diff = (bins[i] - bins[i - 1]).toDouble()
                sumSq += diff * diff
            }
            if (sumSq > bestScore) {
                bestScore = sumSq
                bestAngle = angle.toFloat()
            }
            angle += 0.5
        }
        // Only apply deskew when the detected skew is clearly distinct from 0°.
        return if (kotlin.math.abs(bestAngle) >= 0.5f) -bestAngle else 0f
    }

    private fun assessPixelsQuality(
        pixels: IntArray,
        w: Int,
        h: Int,
        skewDeg: Float
    ): ImageQualityMetrics {
        if (w < 8 || h < 8 || pixels.isEmpty()) {
            return ImageQualityMetrics(0f, 0f, 0f, 0f, 0f, skewDeg, true, true, true)
        }
        val strideX = max(1, w / 160)
        val strideY = max(1, h / 200)
        var dark = 0
        var total = 0
        var sumLum = 0L
        var sumLumSq = 0L
        var gradSum = 0L
        var gradCount = 0

        var y = 1
        while (y < h - 1) {
            val rowOff = y * w
            var x = 1
            while (x < w - 1) {
                val p = pixels[rowOff + x]
                val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                val pR = pixels[rowOff + x + 1]
                val lumR = (((pR shr 16) and 0xFF) * 77 + ((pR shr 8) and 0xFF) * 150 + (pR and 0xFF) * 29) shr 8
                val pD = pixels[rowOff + w + x]
                val lumD = (((pD shr 16) and 0xFF) * 77 + ((pD shr 8) and 0xFF) * 150 + (pD and 0xFF) * 29) shr 8
                val edge = kotlin.math.abs(lum - lumR) + kotlin.math.abs(lum - lumD)
                gradSum += edge.toLong()
                gradCount++
                sumLum += lum.toLong()
                sumLumSq += (lum * lum).toLong()
                if (lum < 175) dark++
                total++
                x += strideX
            }
            y += strideY
        }

        val safeTotal = total.coerceAtLeast(1)
        val meanLum = sumLum.toFloat() / safeTotal
        val variance = (sumLumSq.toFloat() / safeTotal - meanLum * meanLum).coerceAtLeast(0f)
        val stdDev = kotlin.math.sqrt(variance)
        val inkDensity = dark.toFloat() / safeTotal
        val meanGrad = gradSum.toFloat() / gradCount.coerceAtLeast(1)

        val sharpness = (meanGrad / 24f).coerceIn(0f, 1f)
        val contrast = (stdDev / 64f).coerceIn(0f, 1f)
        val bgUniformity = (1f - kotlin.math.abs(220f - meanLum) / 140f).coerceIn(0f, 1f)
        val isBlank = inkDensity < 0.0005f
        val isBlurry = !isBlank && sharpness < 0.24f
        val isLowContrast = !isBlank && contrast < 0.28f
        val skewPenalty = (kotlin.math.abs(skewDeg) / 15f).coerceIn(0f, 0.2f)
        val composite = if (isBlank) 1f else {
            (sharpness * 0.45f + contrast * 0.35f + bgUniformity * 0.20f - skewPenalty)
                .coerceIn(0f, 1f)
        }
        return ImageQualityMetrics(
            qualityScore = composite,
            sharpnessScore = sharpness,
            contrastScore = contrast,
            backgroundUniformity = bgUniformity,
            inkDensity = inkDensity,
            estimatedSkewDeg = skewDeg,
            isBlurry = isBlurry,
            isLowContrast = isLowContrast,
            isBlank = isBlank
        )
    }

    private fun applyAdaptiveLocalContrast(
        pixels: IntArray,
        width: Int,
        height: Int,
        preserveDiacritics: Boolean
    ) {
        val block = max(16, min(width, height) / 24)
        val cols = (width + block - 1) / block
        val rows = (height + block - 1) / block
        val localMean = IntArray(cols * rows)

        for (r in 0 until rows) {
            val y0 = r * block
            val y1 = min(height, y0 + block)
            for (c in 0 until cols) {
                val x0 = c * block
                val x1 = min(width, x0 + block)
                var sum = 0L
                var count = 0
                var y = y0
                while (y < y1) {
                    val off = y * width
                    var x = x0
                    while (x < x1) {
                        val p = pixels[off + x]
                        val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                        sum += lum.toLong()
                        count++
                        x += 2
                    }
                    y += 2
                }
                localMean[r * cols + c] = (sum / count.coerceAtLeast(1)).toInt()
            }
        }

        // Soft Sauvola-like tone stretch that preserves anti-aliased edges and Arabic diacritics.
        val darkOffset = if (preserveDiacritics) 18 else 26
        for (y in 0 until height) {
            val rOff = (y / block).coerceAtMost(rows - 1) * cols
            val rowOff = y * width
            for (x in 0 until width) {
                val p = pixels[rowOff + x]
                val lum = (((p shr 16) and 0xFF) * 77 + ((p shr 8) and 0xFF) * 150 + (p and 0xFF) * 29) shr 8
                val mean = localMean[rOff + (x / block).coerceAtMost(cols - 1)]
                val out = when {
                    lum >= mean - 8 -> 255
                    lum <= mean - darkOffset - 45 -> 0
                    else -> {
                        val span = (darkOffset + 37).coerceAtLeast(1)
                        (((lum - (mean - darkOffset - 45)) * 255) / span).coerceIn(0, 255)
                    }
                }
                pixels[rowOff + x] = OPAQUE_BLACK or (out shl 16) or (out shl 8) or out
            }
        }
    }

    /**
     * Suppresses strictly isolated 1-pixel dark dust dots surrounded by 8 bright neighbors,
     * leaving real Arabic dots (which span multiple pixels) and diacritics untouched.
     */
    private fun removeIsolatedSinglePixelSpeckles(pixels: IntArray, w: Int, h: Int) {
        for (y in 1 until h - 1) {
            val rowOff = y * w
            for (x in 1 until w - 1) {
                val c = pixels[rowOff + x] and 0xFF
                if (c > 110) continue
                val brightNeighbors =
                    (if ((pixels[rowOff - w + x - 1] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff - w + x] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff - w + x + 1] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff + x - 1] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff + x + 1] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff + w + x - 1] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff + w + x] and 0xFF) > 210) 1 else 0) +
                        (if ((pixels[rowOff + w + x + 1] and 0xFF) > 210) 1 else 0)
                if (brightNeighbors == 8) {
                    pixels[rowOff + x] = OPAQUE_BLACK or 0xFFFFFF
                }
            }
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
