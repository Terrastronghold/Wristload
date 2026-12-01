package com.elisalas.wristload

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import java.io.File

@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class FaceEditorTest {
    private fun settle() = repeat(20) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() }

    private fun photo(): Bitmap {
        val b = Bitmap.createBitmap(1000, 1500, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        c.drawColor(Color.rgb(40, 30, 90))
        c.drawCircle(500f, 600f, 300f, Paint().apply { color = Color.rgb(240, 80, 140) })
        c.drawRect(0f, 1100f, 1000f, 1500f, Paint().apply { color = Color.rgb(20, 160, 120) })
        return b
    }

    private fun shoot(act: MainActivity, name: String) {
        val root = act.window.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1233, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2900, View.MeasureSpec.EXACTLY))
        root.layout(0, 0, 1233, 2900)
        val bmp = Bitmap.createBitmap(1233, 2900, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("/tmp/shots").mkdirs()
        File("/tmp/shots/$name.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
    }

    @Test
    fun editMakeAndReopenAFace() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        ShadowDialog.getLatestDialog()?.dismiss()
        act.findViewById<View>(R.id.tileFaces).performClick(); settle()
        shoot(act, "faces_slots_empty")

        // Open the editor for My Face 2 with a picture (what picking from the gallery does)
        val open = MainActivity::class.java.getDeclaredMethod("openEditor", Int::class.javaPrimitiveType, Bitmap::class.java, FaceSpec::class.java)
            .apply { isAccessible = true }
        open.invoke(act, 2, photo(), FaceSpec(2)); settle()
        val crop = act.findViewById<CropView>(R.id.cropView)
        crop.crop = CropState(0.5f, 0.4f, 1.8f)    // as if the user pinched and dragged
        act.findViewById<View>(R.id.partHeart).performClick()
        act.findViewById<View>(R.id.layoutTop).performClick(); settle()
        shoot(act, "face_editor")

        act.findViewById<View>(R.id.editorSave).performClick()
        repeat(100) { if (!File(act.cacheDir, "faces/my-face-2.apk").exists()) settle() }
        assertTrue("face built", File(act.cacheDir, "faces/my-face-2.apk").length() > 10_000)
        val saved = FaceMaker.savedSpec(act, 2)!!
        assertEquals(1.8f, saved.crop.zoom, 0.01f)
        assertEquals("top", saved.layout)
        assertTrue(FaceParts.HEART in saved.show)

        // Back on the faces page, My Face 2 shows its picture and reopens with the same settings
        act.onBackPressedDispatcher.onBackPressed(); settle()
        act.findViewById<View>(R.id.tileFaces).performClick(); settle()
        shoot(act, "faces_slots")
        act.findViewById<View>(R.id.faceSlot2).performClick(); settle()
        assertEquals(View.VISIBLE, act.findViewById<View>(R.id.pageEditor).visibility)
        assertEquals(1.8f, crop.crop.zoom, 0.01f)
        c.pause().stop().destroy()
    }

    @Test
    fun designItForMeAndMoreOptions() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        ShadowDialog.getLatestDialog()?.dismiss()
        val open = MainActivity::class.java.getDeclaredMethod("openEditor", Int::class.javaPrimitiveType, Bitmap::class.java, FaceSpec::class.java)
            .apply { isAccessible = true }
        open.invoke(act, 1, photo(), FaceSpec(1, size = "s")); settle()
        act.findViewById<View>(R.id.editorAuto).performClick()
        repeat(60) { if (act.findViewById<android.widget.Button>(R.id.editorAuto).text != "Try another design") settle() }
        assertEquals("Try another design", act.findViewById<android.widget.Button>(R.id.editorAuto).text.toString())
        assertTrue("auto picks big text", act.findViewById<com.google.android.material.button.MaterialButtonToggleGroup>(R.id.sizeToggle).checkedButtonId == R.id.sizeL)
        assertEquals(6, act.findViewById<android.widget.LinearLayout>(R.id.themeRow).childCount)
        shoot(act, "face_editor_auto")
        act.findViewById<View>(R.id.editorMoreBtn).performClick(); settle()
        assertEquals(View.VISIBLE, act.findViewById<View>(R.id.editorMore).visibility)
        shoot(act, "face_editor_more")
        c.pause().stop().destroy()
    }
}
