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

/** What the user chose in the face maker. */
data class FaceSpec(
    val slot: Int,              // 1..3 → "My Face <slot>"
    val crop: Crop = Crop.CENTER,
    val themeId: String = "photo", // photo | jade | clean
    val layout: String = "bottom", // bottom | top
)

enum class Crop { TOP, CENTER, BOTTOM }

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

    /** Thumbnail of a made face (also marks the slot as used). */
    fun thumbFile(ctx: Context, slot: Int) = File(File(ctx.filesDir, "faces").apply { mkdirs() }, "slot$slot.png")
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

    fun cropSquare(src: Bitmap, crop: Crop): Bitmap {
        val side = min(src.width, src.height)
        val x = (src.width - side) / 2
        val y = when (crop) {
            Crop.TOP -> 0
            Crop.CENTER -> (src.height - side) / 2
            Crop.BOTTOM -> src.height - side
        }
        return Bitmap.createScaledBitmap(Bitmap.createBitmap(src, x, y, side, side), SIZE, SIZE, true)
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
        else -> themeFrom(bmp)
    }

    private fun hsl(h: Float, s: Float, l: Float) = ColorUtils.HSLToColor(floatArrayOf(h, s, l))
    private fun hueGap(a: Float, b: Float) = abs(a - b).let { min(it, 360f - it) }

    // ---------- Preview (also used as the watch's face-picker thumbnail) ----------

    fun preview(ctx: Context, bg: Bitmap, theme: FaceTheme, layout: String, now: Date = Date()): Bitmap {
        val s = SIZE.toFloat()
        val out = Bitmap.createBitmap(SIZE, SIZE, Bitmap.Config.ARGB_8888)
        val c = Canvas(out)
        // Round watch screen
        c.save()
        c.clipPath(Path().apply { addCircle(s / 2, s / 2, s / 2, Path.Direction.CW) })
        c.drawBitmap(bg, null, RectF(0f, 0f, s, s), Paint(Paint.FILTER_BITMAP_FLAG))
        // Shade behind the text
        val (y0, h) = if (layout == "top") 0f to 265f else 185f to 265f
        val shade = Paint().apply {
            shader = if (layout == "top") LinearGradient(0f, y0 + h, 0f, y0, 0, 0xB3000000.toInt(), Shader.TileMode.CLAMP)
            else LinearGradient(0f, y0, 0f, y0 + h, 0, 0xB3000000.toInt(), Shader.TileMode.CLAMP)
        }
        c.drawRect(0f, y0, s, y0 + h, shade)
        // Rings (0° = 12 o'clock, clockwise, like the watch)
        fun ring(start: Float, sweep: Float, color: Int) {
            val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE; strokeWidth = 7f; strokeCap = Paint.Cap.ROUND; this.color = color
            }
            c.drawArc(RectF(13f, 13f, s - 13f, s - 13f), start - 90f, sweep, false, p)
        }
        ring(200f, 140f, theme.track); ring(200f, 140f * 0.82f, theme.accent)
        ring(20f, 140f, theme.track); ring(160f, -140f * 0.64f, theme.phone)
        // Text
        val semi = ResourcesCompat.getFont(ctx, R.font.poppins_semibold)
        val med = ResourcesCompat.getFont(ctx, R.font.poppins_medium)
        val cal = Calendar.getInstance().apply { time = now }
        val is24 = android.text.format.DateFormat.is24HourFormat(ctx)
        val hour = cal.get(if (is24) Calendar.HOUR_OF_DAY else Calendar.HOUR).let { if (!is24 && it == 0) 12 else it }
        val timeText = "%02d:%02d".format(hour, cal.get(Calendar.MINUTE))
        val dateText = String.format(Locale.US, "%ta · %tb %d", cal, cal, cal.get(Calendar.DAY_OF_MONTH)).uppercase(Locale.US)
        val tp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = semi; textSize = 104f; color = theme.time; textAlign = Paint.Align.CENTER }
        val dp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = med; textSize = 22f; color = theme.accent; textAlign = Paint.Align.CENTER }
        val (timeY, dateY) = if (layout == "top") 78f to 44f else 258f to 374f
        c.drawText(timeText, s / 2, timeY + 58f - (tp.descent() + tp.ascent()) / 2, tp)
        c.drawText(dateText, s / 2, dateY + 18f - (dp.descent() + dp.ascent()) / 2, dp)
        // Battery labels
        val lp = Paint(Paint.ANTI_ALIAS_FLAG).apply { typeface = med; textSize = 19f; color = theme.label }
        val tint = Paint().apply { colorFilter = PorterDuffColorFilter(theme.label, PorterDuff.Mode.SRC_IN) }
        BitmapFactory.decodeResource(ctx.resources, R.drawable.face_ic_watch)?.let { c.drawBitmap(it, null, RectF(30f, 188f, 52f, 210f), tint) }
        BitmapFactory.decodeResource(ctx.resources, R.drawable.face_ic_phone)?.let { c.drawBitmap(it, null, RectF(398f, 188f, 420f, 210f), tint) }
        lp.textAlign = Paint.Align.LEFT; c.drawText("82%", 30f, 232f, lp)
        lp.textAlign = Paint.Align.RIGHT; c.drawText("64%", 420f, 232f, lp)
        c.restore()
        return out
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
            PREVIEW_ENTRY to png(preview(ctx, bg, theme, spec.layout)),
            XML_ENTRY to null, // patched below
        )
        ZipFile(template).use { zin ->
            val xml = zin.getInputStream(zin.getEntry(XML_ENTRY)).use { it.readBytes().toString(Charsets.UTF_8) }
            val patchedXml = patchXml(xml, theme, spec).toByteArray(Charsets.UTF_8)
            ZipOutputStream(unsigned.outputStream().buffered()).use { zout ->
                for (e in zin.entries()) {
                    if (e.name.startsWith("META-INF/")) continue // old signature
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
