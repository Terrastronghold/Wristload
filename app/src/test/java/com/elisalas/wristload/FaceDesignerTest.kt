package com.elisalas.wristload

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import kotlin.random.Random

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34])
class FaceDesignerTest {
    /** Detailed, colorful half (the "subject") and a plain dark half. */
    private fun picture(busyTop: Boolean, w: Int = 800, h: Int = 800): Bitmap {
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.rgb(18, 22, 30))
        val rnd = Random(3); val p = Paint()
        val (y0, y1) = if (busyTop) 0 to h / 2 else h / 2 to h
        for (y in y0 until y1 step 8) for (x in 0 until w step 8) {
            p.color = Color.rgb(rnd.nextInt(256), rnd.nextInt(120, 256), rnd.nextInt(256))
            c.drawRect(x.toFloat(), y.toFloat(), x + 8f, y + 8f, p)
        }
        return b
    }

    @Test
    fun timeGoesOverTheCalmPart() {
        assertEquals("bottom", FaceDesigner.design(picture(busyTop = true), FaceSpec(1)).layout)
        assertEquals("top", FaceDesigner.design(picture(busyTop = false), FaceSpec(1)).layout)
    }

    @Test
    fun cropFindsTheSubject() {
        // Wide picture with a bright subject on the right
        val b = Bitmap.createBitmap(1600, 800, Bitmap.Config.ARGB_8888)
        val c = Canvas(b); c.drawColor(Color.rgb(120, 120, 120))
        c.drawCircle(1300f, 400f, 220f, Paint().apply { color = Color.rgb(250, 40, 60) })
        val crop = FaceDesigner.bestCrop(b)
        assertTrue("centered toward the subject: ${crop.cx}", crop.cx > 0.65f)
    }

    @Test
    fun designsAreCompleteAndTryAnotherChangesTheLook() {
        val pic = picture(busyTop = true)
        val first = FaceDesigner.design(pic, FaceSpec(2, show = setOf(FaceParts.DATE, FaceParts.HEART)))
        assertEquals("keeps the user's parts", setOf(FaceParts.DATE, FaceParts.HEART), first.show)
        assertEquals("big text", "l", first.size)
        assertTrue(first.themeId in listOf("p0", "p1", "p2", "p3", "p4", "clean"))
        assertEquals("time sits on the plain dark half, so it needs no heavy shade", true, first.shade != "strong")
        // Text placed over a bright, busy area gets a strong shade
        val bright = Bitmap.createBitmap(800, 800, Bitmap.Config.ARGB_8888).apply {
            val cv = Canvas(this); cv.drawColor(Color.rgb(235, 225, 200)); val rnd = Random(5); val p = Paint()
            for (y in 0 until 800 step 6) for (x in 0 until 800 step 6) { p.color = Color.rgb(rnd.nextInt(150, 256), rnd.nextInt(150, 256), rnd.nextInt(120, 256)); cv.drawRect(x.toFloat(), y.toFloat(), x + 6f, y + 6f, p) }
        }
        assertEquals("strong", FaceDesigner.design(bright, FaceSpec(1)).shade)
        val second = FaceDesigner.design(pic, first, attempt = 1)
        assertNotEquals(first.themeId to first.font, second.themeId to second.font)
    }
}
