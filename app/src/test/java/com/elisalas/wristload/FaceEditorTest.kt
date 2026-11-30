package com.elisalas.wristload

import android.content.DialogInterface
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.os.Looper
import android.view.View
import androidx.appcompat.app.AlertDialog
import com.google.android.material.chip.Chip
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

    @Test
    fun editorPreviewsAndMakesAFace() {
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        ShadowDialog.getLatestDialog()?.dismiss()
        act.findViewById<View>(R.id.tileFaces).performClick(); settle()
        val m = MainActivity::class.java.getDeclaredMethod("showFaceEditor", Bitmap::class.java, Int::class.javaPrimitiveType).apply { isAccessible = true }
        m.invoke(act, photo(), 0); settle()
        val dlg = ShadowDialog.getLatestDialog() as AlertDialog
        // Change options like a user would
        dlg.findViewById<Chip>(R.id.cropTop)!!.performClick()
        dlg.findViewById<Chip>(R.id.layoutTop)!!.performClick(); settle()
        // Screenshot of the editor
        val root = dlg.window!!.decorView
        root.measure(View.MeasureSpec.makeMeasureSpec(1100, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2300, View.MeasureSpec.AT_MOST))
        root.layout(0, 0, root.measuredWidth, root.measuredHeight)
        val bmp = Bitmap.createBitmap(root.measuredWidth, root.measuredHeight, Bitmap.Config.ARGB_8888)
        root.draw(Canvas(bmp))
        File("/tmp/shots").mkdirs()
        File("/tmp/shots/face_editor.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }

        dlg.getButton(DialogInterface.BUTTON_POSITIVE).performClick()
        repeat(80) { if (!FaceMaker.thumbFile(act, 1).exists() || !File(act.cacheDir, "faces/my-face-1.apk").exists()) settle() }
        assertTrue("thumbnail saved", FaceMaker.thumbFile(act, 1).exists())
        assertTrue("face built", File(act.cacheDir, "faces/my-face-1.apk").length() > 10_000)
        settle()
        // The face now appears in "Your faces"
        assertTrue(act.findViewById<View>(R.id.faceListCard).visibility == View.VISIBLE)
        c.pause().stop().destroy()
    }
}
