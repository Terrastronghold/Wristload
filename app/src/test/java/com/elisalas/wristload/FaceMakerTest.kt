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
            assertTrue(Regex("""<ComplicationSlot slotId="1"[^>]*? x="178"""").containsMatchIn(xml))
        }
        val meta = ApkInfo.parse(app, apk, null)!!
        assertEquals(FaceMaker.packageOf(2), meta.pkg)
        // Remaking reuses the same signing key, so it installs over the old one
        val again = FaceMaker.build(app, spec.copy(themeId = "jade"), bg, FaceTheme.JADE)
        assertTrue(again.length() > 0)
    }
}
