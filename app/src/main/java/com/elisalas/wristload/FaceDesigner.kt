package com.elisalas.wristload

import android.graphics.Bitmap
import android.graphics.Color
import androidx.core.graphics.ColorUtils
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * "Design it for me": looks at the picture and picks the crop, where the time goes, how much shade sits behind it,
 * the colors, the clock font, the text size and the ring thickness. Which parts are shown stays as the user set it.
 *
 * - Crop: finds the most eye-catching part of the picture (strong colors and detail) and centers the circle on it,
 *   zooming in a little when the subject is small.
 * - Time position: goes over the calmer half of the circle, so it doesn't cover the subject.
 * - Shade, colors: chosen so the text stays readable over what's actually behind it.
 */
object FaceDesigner {

    data class Analysis(val crop: CropState, val layout: String, val shade: String, val font: String,
                        val rings: String, val themeRanking: List<String>)

    /** [attempt] 0 = best guess; each further tap tries the next-best colors and font for variety. */
    fun design(src: Bitmap, base: FaceSpec, attempt: Int = 0): FaceSpec {
        val a = analyze(src)
        val fonts = listOf(a.font) + listOf("modern", "classic", "bold").filter { it != a.font }
        return base.copy(
            crop = a.crop, layout = a.layout, shade = a.shade,
            themeId = a.themeRanking[attempt % a.themeRanking.size],
            font = fonts[attempt % fonts.size],
            size = "l", rings = a.rings, accent = null,
        )
    }

    fun analyze(src: Bitmap): Analysis {
        val crop = bestCrop(src)
        val sq = FaceMaker.cropSquare(src, crop, 120)
        val n = sq.width
        val px = IntArray(n * n).also { sq.getPixels(it, 0, n, 0, 0, n, n) }
        val lum = FloatArray(n * n) { lumOf(px[it]) }
        val grad = FloatArray(n * n)
        for (y in 1 until n - 1) for (x in 1 until n - 1) {
            val i = y * n + x
            grad[i] = (abs(lum[i + 1] - lum[i - 1]) + abs(lum[i + n] - lum[i - n])) / 2f
        }
        fun inCircle(x: Int, y: Int) = (x - n / 2f).pow(2) + (y - n / 2f).pow(2) < (n / 2f - 2).pow(2)
        class Band(val mean: Float, val busy: Float, val color: Int)
        fun band(y0: Int, y1: Int): Band {
            var l = 0.0; var g = 0.0; var r = 0.0; var gg = 0.0; var b = 0.0; var c = 0
            for (y in y0 until y1) for (x in 0 until n) if (inCircle(x, y)) {
                val p = px[y * n + x]; l += lum[y * n + x]; g += grad[y * n + x]
                r += Color.red(p); gg += Color.green(p); b += Color.blue(p); c++
            }
            c = max(c, 1)
            return Band((l / c).toFloat(), (g / c).toFloat(), Color.rgb((r / c).toInt(), (gg / c).toInt(), (b / c).toInt()))
        }
        // Where the time + date sit (see the template): bottom ≈ 51–94% of the height, top ≈ 6–49%.
        val top = band((n * 0.06).toInt(), (n * 0.49).toInt())
        val bottom = band((n * 0.51).toInt(), (n * 0.94).toInt())
        val layout = if (top.busy < bottom.busy * 0.8f) "top" else "bottom"
        val behind = if (layout == "top") top else bottom
        val shade = when {
            behind.mean > 0.55f || behind.busy > 0.10f -> "strong"
            behind.mean < 0.22f && behind.busy < 0.04f -> "none"
            else -> "soft"
        }
        val busyAll = grad.average().toFloat()
        val colorful = colorfulness(px)
        val font = when {
            busyAll > 0.11f -> "bold"      // lots of detail: the tall, narrow clock covers less of it
            colorful < 0.14f -> "classic"  // soft, quiet pictures suit the serif clock
            else -> "modern"
        }
        val rings = if (busyAll > 0.09f) "bold" else "thin"

        // Colors: what's behind the text after the shade is applied, then rank themes by readability.
        val shadeA = FaceStyle.shadeAlpha(shade) / 255f
        val bg = Color.rgb(
            (Color.red(behind.color) * (1 - shadeA)).toInt(), (Color.green(behind.color) * (1 - shadeA)).toInt(),
            (Color.blue(behind.color) * (1 - shadeA)).toInt(),
        )
        val themes = FaceMaker.themesFrom(FaceMaker.cropSquare(src, crop))
        val ranking = themes.sortedByDescending { t ->
            val time = ColorUtils.calculateContrast(opaque(t.theme.time), bg)
            val accent = ColorUtils.calculateContrast(opaque(t.theme.accent), bg)
            min(time, 7.0) + 0.6 * min(accent, 4.5) + when (t.id) { "p0" -> 1.2; "clean" -> -0.8; else -> 0.0 }
        }.map { it.id }
        return Analysis(crop, layout, shade, font, rings, ranking)
    }

    /** The square (and zoom) that holds the most of the picture's eye-catching parts inside the circle. */
    fun bestCrop(src: Bitmap): CropState {
        val scale = 96f / max(src.width, src.height)
        val w = max(8, (src.width * scale).toInt()); val h = max(8, (src.height * scale).toInt())
        val small = Bitmap.createScaledBitmap(src, w, h, true)
        val px = IntArray(w * h).also { small.getPixels(it, 0, w, 0, 0, w, h) }
        var mr = 0.0; var mg = 0.0; var mb = 0.0
        for (p in px) { mr += Color.red(p); mg += Color.green(p); mb += Color.blue(p) }
        mr /= px.size; mg /= px.size; mb /= px.size
        val lum = FloatArray(px.size) { lumOf(px[it]) }
        val sal = FloatArray(px.size)
        for (y in 0 until h) for (x in 0 until w) {
            val i = y * w + x; val p = px[i]
            val dc = sqrt((Color.red(p) - mr).pow(2) + (Color.green(p) - mg).pow(2) + (Color.blue(p) - mb).pow(2)) / 441.0
            val gx = if (x in 1 until w - 1) abs(lum[i + 1] - lum[i - 1]) else 0f
            val gy = if (y in 1 until h - 1) abs(lum[i + w] - lum[i - w]) else 0f
            sal[i] = (0.6 * dc + 0.4 * min(1f, (gx + gy) * 2f)).toFloat()
        }
        val total = max(sal.sum().toDouble(), 1e-6)
        var best = CropState(); var bestScore = -1.0
        for (zoom in listOf(1f, 1.25f, 1.5f)) {
            val side = min(w, h) / zoom
            val stepX = max(1f, side / 8f); val stepY = max(1f, side / 8f)
            var left = 0f
            while (left <= w - side + 0.01f) {
                var topY = 0f
                while (topY <= h - side + 0.01f) {
                    val cx = left + side / 2; val cy = topY + side / 2; val r2 = (side / 2).pow(2)
                    var sum = 0.0
                    for (y in topY.toInt() until min(h, (topY + side).toInt())) for (x in left.toInt() until min(w, (left + side).toInt())) {
                        if ((x + 0.5f - cx).pow(2) + (y + 0.5f - cy).pow(2) <= r2) sum += sal[y * w + x]
                    }
                    // Zooming in is fine when it keeps nearly all of the subject.
                    val score = sum / total * zoom.toDouble().pow(0.35)
                    if (score > bestScore + 1e-9) { bestScore = score; best = CropState(cx / w, cy / h, zoom) }
                    topY += stepY
                }
                left += stepX
            }
        }
        return best
    }

    private fun lumOf(p: Int) = (0.299f * Color.red(p) + 0.587f * Color.green(p) + 0.114f * Color.blue(p)) / 255f
    private fun opaque(c: Int) = ColorUtils.setAlphaComponent(c, 255)

    /** Hasler–Süsstrunk colorfulness, roughly 0 (gray) to 0.5+ (very colorful). */
    private fun colorfulness(px: IntArray): Float {
        var sRg = 0.0; var sYb = 0.0; var sRg2 = 0.0; var sYb2 = 0.0
        for (p in px) {
            val r = Color.red(p).toDouble(); val g = Color.green(p).toDouble(); val b = Color.blue(p).toDouble()
            val rg = r - g; val yb = 0.5 * (r + g) - b
            sRg += rg; sYb += yb; sRg2 += rg * rg; sYb2 += yb * yb
        }
        val n = px.size.toDouble()
        val mRg = sRg / n; val mYb = sYb / n
        val sd = sqrt(max(0.0, sRg2 / n - mRg * mRg) + max(0.0, sYb2 / n - mYb * mYb))
        return ((sd + 0.3 * sqrt(mRg * mRg + mYb * mYb)) / 255.0).toFloat()
    }
}
