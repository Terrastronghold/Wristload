package com.elisalas.wristload

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Matrix
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffColorFilter
import android.graphics.RectF
import android.graphics.Shader
import android.net.Uri
import androidx.core.content.res.ResourcesCompat
import androidx.core.graphics.ColorUtils
import androidx.exifinterface.media.ExifInterface
import androidx.palette.graphics.Palette
import com.android.apksig.ApkSigner
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyFactory
import java.security.KeyPairGenerator
import java.security.PrivateKey
import java.security.cert.CertificateFactory
import java.security.cert.X509Certificate
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Calendar
import java.util.Date
import java.util.Locale
import java.util.zip.CRC32
import java.util.zip.ZipEntry
import java.util.zip.ZipFile
import java.util.zip.ZipOutputStream
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/** Colors for a face: time, accent (date + watch ring), phone ring, labels, ring track. */
data class FaceTheme(val time: Int, val accent: Int, val phone: Int, val label: Int, val track: Int) {
    fun toWff() = listOf(time, accent, phone, label, track).joinToString(" ") { "#%08X".format(it) }

    companion object {
        val JADE = FaceTheme(0xFFFFF6E3.toInt(), 0xFFF4C542.toInt(), 0xFFE5484D.toInt(), 0xFFEAF6F0.toInt(), 0x5534A07E)
        val CLEAN = FaceTheme(Color.WHITE, Color.WHITE, 0xFF8AB4F8.toInt(), Color.WHITE, 0x40FFFFFF)
    }
}

/** Where the picture sits in the circle: center (as a fraction of the picture) and zoom (1 = fills the circle). */
data class CropState(val cx: Float = 0.5f, val cy: Float = 0.5f, val zoom: Float = 1f)

/** Things that can be switched on and off on the face. */
object FaceParts {
    const val DATE = "date"; const val WATCH = "watch"; const val PHONE = "phone"
    const val HEART = "heart"; const val STEPS = "steps"
    val ALL = listOf(DATE, WATCH, PHONE, HEART, STEPS)
    val DEFAULT = setOf(DATE, WATCH, PHONE)
}

/** What the user chose in the face maker. */
/** Lookups for the style options (watch-face font resource, sizes, shade strength, ring width). */
object FaceStyle {
    fun fontRes(font: String) = when (font) { "classic" -> "dmserif"; "bold" -> "bebas"; else -> "poppins_semibold" }
    fun appFont(font: String) = when (font) { "classic" -> R.font.dmserif; "bold" -> R.font.bebas; else -> R.font.poppins_semibold }
    /** Clock size; Bebas is a tall, narrow font, so it's drawn larger to match. */
    fun timeSize(size: String, font: String): Int {
        val base = when (size) { "s" -> 82; "l" -> 112; else -> 98 }
        return if (font == "bold") (base * 1.22f).toInt() else base
    }
    fun dateSize(size: String) = when (size) { "s" -> 18; "l" -> 23; else -> 20 }
    fun shadeAlpha(shade: String) = when (shade) { "none" -> 0x00; "strong" -> 0xD9; else -> 0xA6 }
    fun ringWidth(rings: String) = if (rings == "bold") 9 else 5
}

data class FaceSpec(
    val slot: Int,                  // 1..3 → "My Face <slot>"
    val crop: CropState = CropState(),
    val themeId: String = "photo",  // photo | jade | clean
    val layout: String = "bottom",  // bottom | top
    val show: Set<String> = FaceParts.DEFAULT,
    val font: String = "modern",    // modern | classic | bold
    val size: String = "m",         // s | m | l  (clock and text size)
    val shade: String = "soft",     // none | soft | strong  (dark fade behind the text)
    val rings: String = "thin",     // thin | bold
    val accent: Int? = null,        // a color picked from the picture (null = automatic)
) {
    fun toJson(): String = org.json.JSONObject()
        .put("slot", slot).put("cx", crop.cx.toDouble()).put("cy", crop.cy.toDouble()).put("zoom", crop.zoom.toDouble())
        .put("theme", themeId).put("layout", layout).put("show", org.json.JSONArray(show.toList()))
        .put("font", font).put("size", size).put("shade", shade).put("rings", rings)
        .apply { if (accent != null) put("accent", accent) }.toString()

    companion object {
        fun fromJson(j: String): FaceSpec = org.json.JSONObject(j).let { o ->
            val arr = o.optJSONArray("show")
            FaceSpec(
                o.getInt("slot"),
                CropState(o.optDouble("cx", .5).toFloat(), o.optDouble("cy", .5).toFloat(), o.optDouble("zoom", 1.0).toFloat()),
                o.optString("theme", "photo"), o.optString("layout", "bottom"),
                if (arr == null) FaceParts.DEFAULT else (0 until arr.length()).map { arr.getString(it) }.toSet(),
                o.optString("font", "modern"), o.optString("size", "m"), o.optString("shade", "soft"),
                o.optString("rings", "thin"), if (o.has("accent")) o.getInt("accent") else null,
            )
        }
    }
}

/**
 * Builds a personal watch face on the phone: puts the user's picture and matching colors into the
 * My Face template that ships inside WristLoad, then signs it so the watch will install it.
 * The picture never leaves the phone except to go to the user's own watch.
 */
object FaceMaker {
    const val SIZE = 450
    private const val BG_ENTRY = "res/drawable-nodpi-v4/user_bg.png"
    private const val PREVIEW_ENTRY = "res/drawable-nodpi-v4/preview.png"
    private const val XML_ENTRY = "res/raw/watchface.xml"

    fun templateAsset(slot: Int) = "my-face-$slot.apk"
    const val SLOTS = 3

    private fun facesDir(ctx: Context) = File(ctx.filesDir, "faces").apply { mkdirs() }

    /** Thumbnail of a made face (also marks the slot as used). */
    fun thumbFile(ctx: Context, slot: Int) = File(facesDir(ctx), "slot$slot.png")
    /** The picture a face was made from (so it can be edited later). */
    fun sourceFile(ctx: Context, slot: Int) = File(facesDir(ctx), "slot${slot}_src.jpg")
    fun specFile(ctx: Context, slot: Int) = File(facesDir(ctx), "slot$slot.json")

    fun savedSpec(ctx: Context, slot: Int): FaceSpec? =
        runCatching { FaceSpec.fromJson(specFile(ctx, slot).readText()) }.getOrNull()

    fun savedSource(ctx: Context, slot: Int): Bitmap? =
        sourceFile(ctx, slot).takeIf { it.exists() }?.let { BitmapFactory.decodeFile(it.path) }

    /** Remembers the picture + choices for a slot, and its thumbnail. */
    fun saveSlot(ctx: Context, spec: FaceSpec, source: Bitmap, thumb: Bitmap) {
        sourceFile(ctx, spec.slot).outputStream().use { source.compress(Bitmap.CompressFormat.JPEG, 92, it) }
        specFile(ctx, spec.slot).writeText(spec.toJson())
        thumbFile(ctx, spec.slot).outputStream().use { thumb.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }
    fun packageOf(slot: Int) = "com.elisalas.wristload.face.my$slot"

    // ---------- Picture ----------

    /** Loads the picture upright and scaled down (big enough to crop a sharp 450px square from). */
    fun loadUpright(ctx: Context, uri: Uri): Bitmap {
        val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
        ctx.contentResolver.openInputStream(uri)!!.use { BitmapFactory.decodeStream(it, null, bounds) }
        var sample = 1
        while (min(bounds.outWidth, bounds.outHeight) / (sample * 2) >= SIZE * 2) sample *= 2
        val raw = ctx.contentResolver.openInputStream(uri)!!.use {
            BitmapFactory.decodeStream(it, null, BitmapFactory.Options().apply { inSampleSize = sample })
        } ?: error("That file isn't a picture WristLoad can read")
        val rotation = runCatching {
            ctx.contentResolver.openInputStream(uri)!!.use { ExifInterface(it).rotationDegrees }
        }.getOrDefault(0)
        return if (rotation != 0) {
            Bitmap.createBitmap(raw, 0, 0, raw.width, raw.height, Matrix().apply { postRotate(rotation.toFloat()) }, true)
        } else raw
    }

    /** The square of the picture shown in the circle for [crop], scaled to the watch's 450px. */
    fun cropSquare(src: Bitmap, crop: CropState): Bitmap {
        val r = cropRect(src.width, src.height, crop)
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        Canvas(out).drawBitmap(src, android.graphics.Rect(r.left.toInt(), r.top.toInt(), r.right.toInt(), r.bottom.toInt()),
            RectF(0f, 0f, SIZE.toFloat(), SIZE.toFloat()), Paint(Paint.FILTER_BITMAP_FLAG))
        return out
    }

    /** Square crop rectangle in picture pixels, kept inside the picture. */
    fun cropRect(w: Int, h: Int, crop: CropState): RectF {
        val side = min(w, h) / crop.zoom.coerceIn(1f, 6f)
        val left = (crop.cx * w - side / 2).coerceIn(0f, w - side)
        val top = (crop.cy * h - side / 2).coerceIn(0f, h - side)
        return RectF(left, top, left + side, top + side)
    }

    /** Keeps the picture at a sensible size for storing and editing. */
    fun limit(src: Bitmap, maxSide: Int = 1600): Bitmap {
        val m = max(src.width, src.height)
        if (m <= maxSide) return src
        val f = maxSide.toFloat() / m
        return Bitmap.createScaledBitmap(src, (src.width * f).toInt(), (src.height * f).toInt(), true)
    }

    // ---------- Colors ----------

    /** A theme that matches the picture: its most vivid color as the accent, a contrasting one for the phone ring. */
    fun themeFrom(bmp: Bitmap): FaceTheme {
        val p = Palette.from(bmp).maximumColorCount(24).generate()
        val base = p.vibrantSwatch ?: p.lightVibrantSwatch ?: p.dominantSwatch ?: p.mutedSwatch
            ?: return FaceTheme.CLEAN
        val hsl = base.hsl.copyOf()
        val accent = hsl(hsl[0], hsl[1].coerceIn(0.45f, 0.9f), max(hsl[2], 0.62f).coerceAtMost(0.75f))

        // Second color: another swatch with a clearly different hue, else rotate the accent's hue.
        val others = listOfNotNull(p.lightVibrantSwatch, p.darkVibrantSwatch, p.mutedSwatch, p.lightMutedSwatch, p.dominantSwatch)
        val second = others.firstOrNull { hueGap(it.hsl[0], hsl[0]) > 40f && it.hsl[1] > 0.25f }
        val phoneHue = second?.hsl?.get(0) ?: ((hsl[0] + 150f) % 360f)
        val phone = hsl(phoneHue, (second?.hsl?.get(1) ?: hsl[1]).coerceIn(0.5f, 0.85f), 0.62f)

        val time = hsl(hsl[0], 0.35f, 0.96f)
        val label = hsl(hsl[0], 0.18f, 0.92f)
        val track = ColorUtils.setAlphaComponent(hsl(hsl[0], hsl[1].coerceIn(0.3f, 0.7f), 0.45f), 0x55)
        return FaceTheme(time, accent, phone, label, track)
    }

    fun themeFor(spec: FaceSpec, bmp: Bitmap) = when (spec.themeId) {
        "jade" -> FaceTheme.JADE
        "clean" -> FaceTheme.CLEAN
        else -> spec.accent?.let { themeFromAccent(it, bmp) } ?: themeFrom(bmp)
    }

    /** A theme built around a color the user tapped. */
    fun themeFromAccent(color: Int, bmp: Bitmap? = null): FaceTheme {
        val hsl = FloatArray(3); ColorUtils.colorToHSL(color, hsl)
        val accent = hsl(hsl[0], hsl[1].coerceIn(0.4f, 0.9f), hsl[2].coerceIn(0.58f, 0.78f))
        val others = bmp?.let { swatches(it) }.orEmpty().filter { c ->
            val h = FloatArray(3); ColorUtils.colorToHSL(c, h); hueGap(h[0], hsl[0]) > 40f
        }
        val phoneHue = others.firstOrNull()?.let { val h = FloatArray(3); ColorUtils.colorToHSL(it, h); h[0] } ?: ((hsl[0] + 150f) % 360f)
        return FaceTheme(
            time = hsl(hsl[0], 0.35f, 0.96f), accent = accent, phone = hsl(phoneHue, 0.65f, 0.62f),
            label = hsl(hsl[0], 0.18f, 0.92f),
            track = ColorUtils.setAlphaComponent(hsl(hsl[0], hsl[1].coerceIn(0.3f, 0.7f), 0.45f), 0x55),
        )
    }

    /** Up to 6 distinct, readable colors from the picture for the user to choose from. */
    fun swatches(bmp: Bitmap): List<Int> {
        val p = Palette.from(bmp).maximumColorCount(24).generate()
        val raw = listOfNotNull(p.vibrantSwatch, p.lightVibrantSwatch, p.darkVibrantSwatch, p.mutedSwatch,
            p.lightMutedSwatch, p.darkMutedSwatch, p.dominantSwatch) + p.swatches.sortedByDescending { it.population }
        val out = mutableListOf<Int>()
        for (sw in raw) {
            val h = sw.hsl
            val c = hsl(h[0], h[1].coerceIn(0.35f, 0.9f), h[2].coerceIn(0.58f, 0.78f))
            val hh = FloatArray(3); ColorUtils.colorToHSL(c, hh)
            if (out.none { o -> val oh = FloatArray(3); ColorUtils.colorToHSL(o, oh); hueGap(oh[0], hh[0]) < 18f && abs(oh[1] - hh[1]) < .25f }) out += c
            if (out.size == 6) break
        }
        return out
    }

    private fun hsl(h: Float, s: Float, l: Float) = ColorUtils.HSLToColor(floatArrayOf(h, s, l))
    private fun hueGap(a: Float, b: Float) = abs(a - b).let { min(it, 360f - it) }

    // ---------- Preview (also used as the watch's face-picker thumbnail) ----------

    fun preview(ctx: Context, bg: Bitmap, theme: FaceTheme, spec: FaceSpec, now: Date = Date()): Bitmap {
        val s = SIZE.toFloat()
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.clipPath(Path().apply { addCircle(s / 2, s / 2, s / 2, Path.Direction.CW) })
        c.drawBitmap(bg, null, RectF(0f, 0f, s, s), Paint(Paint.FILTER_BITMAP_FLAG))
        c.drawBitmap(chrome(ctx, theme, spec, now), 0f, 0f, null)
        return out
    }

    /** Everything drawn over the picture (shade, rings, time, labels) on a transparent 450px square. */
    fun chrome(ctx: Context, theme: FaceTheme, spec: FaceSpec, now: Date = Date()): Bitmap {
        val layout = spec.layout; val show = spec.show
        val s = SIZE.toFloat()
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        c.clipPath(Path().apply { addCircle(s / 2, s / 2, s / 2, Path.Direction.CW) })
        val (y0, h) = if (layout == "top") 0f to 250f else 200f to 250f
        c.drawRect(0f, y0, s, y0 + h, Paint().apply {
            val shadeColor = FaceStyle.shadeAlpha(spec.shade) shl 24
            shader = if (layout == "top") LinearGradient(0f, y0 + h, 0f, y0, 0, shadeColor, Shader.TileMode.CLAMP)
            else LinearGradient(0f, y0, 0f, y0 + h, 0, shadeColor, Shader.TileMode.CLAMP)
        })
        fun ring(start: Float, sweep: Float, color: Int) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.STROKE; strokeWidth = FaceStyle.ringWidth(spec.rings).toFloat(); strokeCap = Paint.Cap.ROUND; this.color = color }
            c.drawArc(RectF(12f, 12f, s - 12f, s - 12f), start - 90f, sweep, false, p)
        }
        val semi = ResourcesCompat.getFont(ctx, FaceStyle.appFont(spec.font))
        val med = ResourcesCompat.getFont(ctx, R.font.poppins_medium)
        val cal = Calendar.getInstance().apply { time = now }
        val is24 = android.text.format.DateFormat.is24HourFormat(ctx)
        val hour = cal.get(if (is24) Calendar.HOUR_OF_DAY else Calendar.HOUR).let { if (!is24 && it == 0) 12 else it }
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = semi; textSize = FaceStyle.timeSize(spec.size, spec.font).toFloat(); color = theme.time; textAlign = Paint.Align.CENTER }
        val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = med; textSize = FaceStyle.dateSize(spec.size).toFloat(); color = theme.accent; textAlign = Paint.Align.CENTER }
        val (timeY, dateY) = if (layout == "top") 78f to 48f else 262f to 372f
        c.drawText("%02d:%02d".format(hour, cal.get(Calendar.MINUTE)), s / 2, timeY + 56f - (tp.descent() + tp.ascent()) / 2, tp)
        if (FaceParts.DATE in show) {
            val dateText = String.format(Locale.US, "%ta · %tb %d", cal, cal, cal.get(Calendar.DAY_OF_MONTH)).uppercase(Locale.US)
            c.drawText(dateText, s / 2, dateY + 16f - (dp.descent() + dp.ascent()) / 2, dp)
        }
        val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = med; textSize = 16f; color = theme.label }
        val tint = Paint().apply { colorFilter = PorterDuffColorFilter(theme.label, PorterDuff.Mode.SRC_IN) }
        fun icon(res: Int, l: Float, t: Float, size: Float = 18f) =
            BitmapFactory.decodeResource(ctx.resources, res)?.let { c.drawBitmap(it, null, RectF(l, t, l + size, t + size), tint) }
        if (FaceParts.WATCH in show) {
            ring(200f, 140f, theme.track); ring(200f, 140f * 0.82f, theme.accent)
            icon(R.drawable.face_ic_watch, 32f, 192f); lp.textAlign = Paint.Align.LEFT; c.drawText("82%", 32f, 228f, lp)
        }
        if (FaceParts.PHONE in show) {
            ring(20f, 140f, theme.track); ring(160f, -140f * 0.64f, theme.phone)
            icon(R.drawable.face_ic_phone, 400f, 192f); lp.textAlign = Paint.Align.RIGHT; c.drawText("64%", 418f, 228f, lp)
        }
        // Heart rate / steps chips in the middle band
        val extras = listOf(FaceParts.HEART to (R.drawable.face_ic_heart to "72"), FaceParts.STEPS to (R.drawable.face_ic_steps to "5,280"))
            .filter { it.first in show }
        val xs = extraPositions(extras.map { it.first })
        lp.textAlign = Paint.Align.LEFT; lp.textSize = 17f
        extras.forEachIndexed { i, (_, v) ->
            val x = xs[i].toFloat()
            icon(v.first, x, 212f); c.drawText(v.second, x + 22f, 228f, lp)
        }
        return out
    }

    /** Left edges of the heart/steps chips: centered when only one is shown. */
    fun extraPositions(on: List<String>): List<Int> = when (on.size) {
        0 -> emptyList()
        1 -> listOf(178)
        else -> listOf(128, 228)
    }

    // ---------- Building the watch face ----------

    /** Template + picture + colors → a signed watch face APK, ready to install on the watch. */
    fun build(ctx: Context, spec: FaceSpec, bg: Bitmap, theme: FaceTheme): File {
        val dir = File(ctx.cacheDir, "faces").apply { mkdirs() }
        val template = File(dir, "template-${spec.slot}.apk")
        ctx.assets.open(templateAsset(spec.slot)).use { i -> template.outputStream().use { i.copyTo(it) } }
        val unsigned = File(dir, "unsigned-${spec.slot}.apk")
        val signed = File(dir, "my-face-${spec.slot}.apk")
        val replace = mapOf(
            BG_ENTRY to png(bg),
            PREVIEW_ENTRY to png(preview(ctx, bg, theme, spec)),
            XML_ENTRY to null, // patched below
        )
        ZipFile(template).use { zin ->
            val xml = zin.getInputStream(zin.getEntry(XML_ENTRY)).use { it.readBytes().toString(Charsets.UTF_8) }
            val patchedXml = patchXml(xml, theme, spec).toByteArray(Charsets.UTF_8)
            ZipOutputStream(unsigned.outputStream().buffered()).use { zout ->
                for (e in zin.entries()) {
                    if (e.name.startsWith("META-INF/")) continue // old signature
                    if (e.name.endsWith(".dex")) continue          // watch faces must not contain code
                    val data = when (e.name) {
                        XML_ENTRY -> patchedXml
                        in replace.keys -> replace[e.name]!!
                        else -> zin.getInputStream(e).use { it.readBytes() }
                    }
                    val ne = ZipEntry(e.name)
                    if (e.method == ZipEntry.STORED) {
                        ne.method = ZipEntry.STORED
                        ne.size = data.size.toLong(); ne.compressedSize = data.size.toLong()
                        ne.crc = CRC32().apply { update(data) }.value
                    } else ne.method = ZipEntry.DEFLATED
                    zout.putNextEntry(ne); zout.write(data); zout.closeEntry()
                }
            }
        }
        sign(ctx, unsigned, signed)
        unsigned.delete(); template.delete()
        return signed
    }

    /** Sets the "From your photo" colors and the starting theme / time position. */
    fun patchXml(xml: String, theme: FaceTheme, spec: FaceSpec): String {
        var out = xml.replace(Regex("""(<ColorOption id="photo"[^>]*colors=")[^"]*(")""")) { it.groupValues[1] + theme.toWff() + it.groupValues[2] }
        out = out.replace(Regex("""(<ColorConfiguration id="theme"[^>]*defaultValue=")[^"]*(")""")) { it.groupValues[1] + spec.themeId + it.groupValues[2] }
        out = out.replace(Regex("""(<ListConfiguration id="layout" displayName[^>]*defaultValue=")[^"]*(")""")) { it.groupValues[1] + spec.layout + it.groupValues[2] }
        // Style: clock font + size, date size, shade strength, ring width
        out = out.replace(Regex("""(<TimeText[^>]*>\s*<Font family=")[^"]*(" size=")98(")""")) {
            it.groupValues[1] + FaceStyle.fontRes(spec.font) + it.groupValues[2] + FaceStyle.timeSize(spec.size, spec.font) + it.groupValues[3]
        }
        out = out.replace("""size="20"""", """size="${FaceStyle.dateSize(spec.size)}"""")
        out = out.replace("#A6000000", "#%02X000000".format(FaceStyle.shadeAlpha(spec.shade)))
        out = out.replace("""thickness="5"""", """thickness="${FaceStyle.ringWidth(spec.rings)}"""")
        // Remove the parts that are switched off
        for (part in FaceParts.ALL) if (part !in spec.show) {
            out = out.replace(Regex("\\n<!--OPT:$part-->.*?\\n<!--/OPT:$part-->", RegexOption.DOT_MATCHES_ALL), "")
        }
        // Center heart/steps when only one is on
        val on = listOf(FaceParts.HEART to "1", FaceParts.STEPS to "2").filter { it.first in spec.show }
        extraPositions(on.map { it.first }).forEachIndexed { i, x ->
            out = out.replace(Regex("""(<ComplicationSlot slotId="${on[i].second}"[^>]*? x=")\d+(")""")) { it.groupValues[1] + x + it.groupValues[2] }
        }
        return out
    }

    private fun png(b: Bitmap) = ByteArrayOutputStream().also { b.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()

    // ---------- Signing (a key kept on this phone, so a remade face installs over the old one) ----------

    private fun sign(ctx: Context, input: File, output: File) {
        val (key, cert) = signingKey(ctx)
        val cfg = ApkSigner.SignerConfig.Builder("WristLoad", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(cfg))
            .setInputApk(input).setOutputApk(output)
            .setV1SigningEnabled(false).setV2SigningEnabled(true).setV3SigningEnabled(true)
            .setMinSdkVersion(30)
            .build().sign()
    }

    private fun signingKey(ctx: Context): Pair<PrivateKey, X509Certificate> {
        val kf = File(ctx.filesDir, "face_key.pk8")
        val cf = File(ctx.filesDir, "face_cert.der")
        if (kf.exists() && cf.exists()) {
            val key = KeyFactory.getInstance("RSA").generatePrivate(PKCS8EncodedKeySpec(kf.readBytes()))
            val cert = cf.inputStream().use { CertificateFactory.getInstance("X.509").generateCertificate(it) } as X509Certificate
            return key to cert
        }
        val kp = KeyPairGenerator.getInstance("RSA").apply { initialize(2048) }.generateKeyPair()
        val now = System.currentTimeMillis()
        val name = X500Name("CN=WristLoad Faces")
        val holder = JcaX509v3CertificateBuilder(
            name, BigInteger.valueOf(now), Date(now - 86_400_000L), Date(now + 30L * 365 * 86_400_000L), name, kp.public
        ).build(JcaContentSignerBuilder("SHA256withRSA").build(kp.private))
        val cert = JcaX509CertificateConverter().getCertificate(holder)
        kf.writeBytes(kp.private.encoded); cf.writeBytes(cert.encoded)
        return kp.private to cert
    }
}
