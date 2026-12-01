package com.elisalas.wristload

import android.app.Application
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FaceMakerTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    /** A stand-in "photo": teal sky over an orange field. */
    private fun samplePhoto(w: Int = 900, h: Int = 1400): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(20, 120, 140))
        c.drawRect(0f, h * 0.6f, w.toFloat(), h.toFloat(), Paint().apply { color = Color.rgb(230, 120, 30) })
        c.drawCircle(w * 0.7f, h * 0.25f, 120f, Paint().apply { color = Color.rgb(250, 230, 120) })
        return b
    }

    @Test
    fun cropKeepsTheChosenPart() {
        val photo = samplePhoto()
        val top = FaceMaker.cropSquare(photo, CropState(cy = 0f))
        val bottom = FaceMaker.cropSquare(photo, CropState(cy = 1f))
        val zoomed = FaceMaker.cropSquare(photo, CropState(cx = 0.7f, cy = 0.25f * 1400 / 1400, zoom = 4f))
        assertEquals(Color.rgb(250, 230, 120), zoomed.getPixel(225, 225)) // zoomed in on the sun
        assertEquals(450, top.width); assertEquals(450, top.height)
        assertEquals(Color.rgb(20, 120, 140), top.getPixel(10, 10))      // sky at the top
        assertEquals(Color.rgb(230, 120, 30), bottom.getPixel(10, 440))  // field at the bottom
    }

    @Test
    fun themeComesFromThePhotosColors() {
        val t = FaceMaker.themeFrom(FaceMaker.cropSquare(samplePhoto(), CropState()))
        assertNotEquals(FaceTheme.CLEAN, t)
        val hsv = FloatArray(3); Color.colorToHSV(t.accent, hsv)
        assertTrue("accent is vivid", hsv[1] > 0.3f)
        assertNotEquals(t.accent, t.phone)
        assertTrue("time text is light", Color.luminance(t.time) > 0.8f)
    }

    @Test
    fun everyStyleProducesAPatchedFace() {
        val xml = File("../watchface/src/my/res/raw/watchface.xml").readText()
        val bg = FaceMaker.cropSquare(samplePhoto(), CropState())
        val out = File("/tmp/shots/styles").apply { mkdirs() }
        var n = 0
        for (font in listOf("modern", "classic", "bold")) for (size in listOf("s", "m", "l"))
            for (shade in listOf("none", "soft", "strong")) for (rings in listOf("thin", "bold")) {
                val spec = FaceSpec(slot = 1, font = font, size = size, shade = shade, rings = rings, accent = Color.rgb(200, 40, 90))
                val theme = FaceMaker.themeFor(spec, bg)
                val patched = FaceMaker.patchXml(xml, theme, spec)
                assertTrue(patched.contains(FaceStyle.fontRes(font)))
                assertTrue(patched.contains("size=\"${FaceStyle.timeSize(size, font)}\""))
                File(out, "$font-$size-$shade-$rings.xml").writeText(patched); n++
            }
        assertEquals(54, n)
        val custom = FaceSpec(2, CropState(), "photo", "top", setOf(FaceParts.DATE), "bold", "l", "strong", "bold", 0x123456)
        assertEquals(custom, FaceSpec.fromJson(custom.toJson()))
    }

    /** The watch refuses a whole face if a slot's fallback/primary type isn't one the slot supports (Eli's Watch 9). */
    @Test
    fun everyComplicationDefaultIsASupportedType() {
        for (flavor in listOf("my", "photo")) {
            val xml = File("../watchface/src/$flavor/res/raw/watchface.xml").readText()
            val slots = Regex("""<ComplicationSlot[^>]*supportedTypes="([^"]+)"[\s\S]*?<DefaultProviderPolicy([^>]*)/>""").findAll(xml).toList()
            assertTrue("$flavor has slots", slots.isNotEmpty())
            for (m in slots) {
                val supported = m.groupValues[1].split(' ').toSet()
                for (attr in listOf("defaultSystemProviderType", "primaryProviderType", "secondaryProviderType")) {
                    val t = Regex("""$attr="([^"]+)"""").find(m.groupValues[2])?.groupValues?.get(1) ?: continue
                    assertTrue("$flavor: $attr=$t not in $supported", t in supported)
                }
            }
        }
    }

    /** Faces are laid out at the watch's own resolution so nothing is stretched (blurry). */
    @Test
    fun scaledFacesStayValidAtWatchResolutions() {
        val xml = File("../watchface/src/my/res/raw/watchface.xml").readText()
        val bg = FaceMaker.cropSquare(samplePhoto(), CropState())
        val out = File("/tmp/shots/scaled").apply { mkdirs() }
        for (px in listOf(396, 438, 450, 480, 512)) {
            val spec = FaceSpec(slot = 1, show = FaceParts.ALL.toSet(), size = "l", font = "bold")
            val scaled = FaceMaker.scaleXml(FaceMaker.patchXml(xml, FaceMaker.themeFor(spec, bg), spec), px)
            assertTrue(scaled.contains("""<WatchFace width="$px" height="$px""""))
            File(out, "face-$px.xml").writeText(scaled)
        }
        val s480 = File(out, "face-480.xml").readText()
        assertTrue("clock font scaled", s480.contains("size=\"${Math.round(FaceStyle.timeSize("l", "bold") * 480 / 450.0)}\""))
        assertTrue("angles untouched", s480.contains("""startAngle="200""""))
        assertTrue("alpha untouched", s480.contains("""value="140""""))
    }

    @Test
    fun builtFaceUsesTheWatchResolution() {
        val spec = FaceSpec(slot = 1)
        val photo = samplePhoto()
        val apk = FaceMaker.build(app, spec, photo, FaceMaker.themeFor(spec, FaceMaker.cropSquare(photo, spec.crop)), 480)
        ZipFile(apk).use { z ->
            val bg = android.graphics.BitmapFactory.decodeStream(z.getInputStream(z.getEntry("res/drawable-nodpi-v4/user_bg.png")))
            assertEquals(480, bg.width)
            val xml = z.getInputStream(z.getEntry("res/raw/watchface.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(xml.contains("""<WatchFace width="480" height="480""""))
        }
    }

    @Test
    fun everyPictureGetsItsOwnThemes() {
        val themes = FaceMaker.themesFrom(FaceMaker.cropSquare(samplePhoto(), CropState()))
        assertEquals(listOf("p0", "p1", "p2", "p3", "p4", "clean"), themes.map { it.id })
        assertTrue("distinct looks", themes.map { it.theme.accent }.toSet().size >= 5)
        // Every theme keeps the clock readable on a dark shade
        for (t in themes) assertTrue(t.name, androidx.core.graphics.ColorUtils.calculateContrast(t.theme.time or 0xFF000000.toInt(), Color.rgb(30, 30, 30)) > 4.5)
    }

    /** Contact sheet of the biggest text in every font and position, for checking nothing collides. */
    @Test
    fun previewSheet() {
        val bg = FaceMaker.cropSquare(samplePhoto(), CropState())
        val sheet = Bitmap.createBitmap(3 * 460, 2 * 460, Bitmap.Config.ARGB_8888)
        val c = Canvas(sheet); c.drawColor(Color.WHITE)
        listOf("top", "bottom").forEachIndexed { row, layout ->
            listOf("modern", "classic", "bold").forEachIndexed { col, font ->
                val spec = FaceSpec(1, layout = layout, font = font, size = "l", show = FaceParts.ALL.toSet())
                val img = FaceMaker.preview(app, bg, FaceMaker.themeFor(spec, bg), spec, java.util.Date(0, 0, 1, 10, 58))
                c.drawBitmap(img, col * 460f + 5, row * 460f + 5, null)
            }
        }
        File("/tmp/shots/preview_sheet.png").outputStream().use { sheet.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    /** Expressions may only use functions Samsung's watch runtime supports (max()/min() failed on Eli's Watch 9). */
    @Test
    fun expressionsUseOnlySupportedFunctions() {
        for (flavor in listOf("my", "photo")) {
            val xml = File("../watchface/src/$flavor/res/raw/watchface.xml").readText()
            val exprs = Regex("""(?:value|expression)="([^"]*\[[^"]*)"""").findAll(xml).map { it.groupValues[1] }.toList()
            assertTrue(exprs.isNotEmpty())
            for (e in exprs) {
                val fns = Regex("""([a-zA-Z_]+)\(""").findAll(e).map { it.groupValues[1] }.toSet()
                assertTrue("$flavor: unsupported function in $e", (fns - setOf("clamp", "round", "floor", "ceil", "abs")).isEmpty())
            }
        }
    }

    /** The watch keeps the last-picked options when a face updates, so every option must show what was chosen. */
    @Test
    fun watchSettingsCantOverrideTheChosenDesign() {
        val xml = File("../watchface/src/my/res/raw/watchface.xml").readText()
        val bg = FaceMaker.cropSquare(samplePhoto(), CropState())
        val out = File("/tmp/shots/baked").apply { mkdirs() }
        for (layout in listOf("top", "bottom")) for (themeId in listOf("p2", "clean")) {
            val spec = FaceSpec(1, layout = layout, themeId = themeId, show = FaceParts.ALL.toSet())
            val theme = FaceMaker.themeFor(spec, bg)
            val patched = FaceMaker.patchXml(xml, theme, spec)
            val colors = Regex("""<ColorOption id="[^"]+"[^>]*colors="([^"]*)"""").findAll(patched).map { it.groupValues[1] }.toList()
            assertEquals(3, colors.size)
            assertTrue("every theme option = chosen colors", colors.all { it == theme.toWff() })
            val other = if (layout == "top") "bottomLayout" else "topLayout"
            assertTrue("only the chosen time position is in the face", !patched.contains("name=\"$other\""))
            assertEquals(2, Regex("""name="${layout}Layout"""").findAll(patched).count())
            assertTrue("option lists unchanged", patched.contains("""<ListOption id="top"""") && patched.contains("""<ListOption id="bottom"""") && patched.contains("""<ColorOption id="jade""""))
            File(out, "$layout-$themeId.xml").writeText(FaceMaker.scaleXml(patched, 480))
        }
    }

    @Test
    fun specSurvivesSaving() {
        val spec = FaceSpec(3, CropState(0.3f, 0.6f, 2.5f), "jade", "top", setOf(FaceParts.STEPS))
        assertEquals(spec, FaceSpec.fromJson(spec.toJson()))
    }

    @Test
    fun buildsASignedPersonalFace() {
        val bg = FaceMaker.cropSquare(samplePhoto(), CropState())
        val spec = FaceSpec(slot = 2, themeId = "photo", layout = "top",
            show = setOf(FaceParts.DATE, FaceParts.WATCH, FaceParts.HEART))
        val theme = FaceMaker.themeFor(spec, bg)
        val apk = FaceMaker.build(app, spec, bg, theme)
        File("/tmp/shots").mkdirs(); apk.copyTo(File("/tmp/shots/my-face-test.apk"), overwrite = true)
        ZipFile(apk).use { z ->
            val xml = z.getInputStream(z.getEntry("res/raw/watchface.xml")).readBytes().toString(Charsets.UTF_8)
            assertTrue(xml.contains(theme.toWff()))
            assertTrue(xml.contains("""defaultValue="photo""""))
            assertTrue(xml.contains("""defaultValue="top""""))
            assertTrue(z.getEntry("res/drawable-nodpi-v4/user_bg.png").size > 1000)
            File("/tmp/shots/my-face-test.xml").writeText(xml)
            // Phone battery + steps were switched off; heart rate is centered on its own
            assertTrue(!xml.contains("OPT:phone") && !xml.contains("OPT:steps") && xml.contains("OPT:heart"))
            assertTrue(Regex("""<ComplicationSlot slotId="1"[^>]*? x="170"""").containsMatchIn(xml))
        }
        val meta = ApkInfo.parse(app, apk, null)!!
        assertEquals(FaceMaker.packageOf(2), meta.pkg)
        // Remaking reuses the same signing key, so it installs over the old one
        val again = FaceMaker.build(app, spec.copy(themeId = "jade"), bg, FaceTheme.JADE)
        assertTrue(again.length() > 0)
    }
}
