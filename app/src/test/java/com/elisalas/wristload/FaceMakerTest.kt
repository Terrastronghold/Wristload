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
        val top = FaceMaker.cropSquare(photo, Crop.TOP)
        val bottom = FaceMaker.cropSquare(photo, Crop.BOTTOM)
        assertEquals(450, top.width); assertEquals(450, top.height)
        assertEquals(Color.rgb(20, 120, 140), top.getPixel(10, 10))      // sky at the top
        assertEquals(Color.rgb(230, 120, 30), bottom.getPixel(10, 440))  // field at the bottom
    }

    @Test
    fun themeComesFromThePhotosColors() {
        val t = FaceMaker.themeFrom(FaceMaker.cropSquare(samplePhoto(), Crop.CENTER))
        assertNotEquals(FaceTheme.CLEAN, t)
        val hsv = FloatArray(3); Color.colorToHSV(t.accent, hsv)
        assertTrue("accent is vivid", hsv[1] > 0.3f)
        assertNotEquals(t.accent, t.phone)
        assertTrue("time text is light", Color.luminance(t.time) > 0.8f)
    }

    @Test
    fun buildsASignedPersonalFace() {
        val bg = FaceMaker.cropSquare(samplePhoto(), Crop.CENTER)
        val spec = FaceSpec(slot = 2, crop = Crop.CENTER, themeId = "photo", layout = "top")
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
        }
        val meta = ApkInfo.parse(app, apk, null)!!
        assertEquals(FaceMaker.packageOf(2), meta.pkg)
        // Remaking reuses the same signing key, so it installs over the old one
        val again = FaceMaker.build(app, spec.copy(themeId = "jade"), bg, FaceTheme.JADE)
        assertTrue(again.length() > 0)
    }
}
