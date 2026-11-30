package com.elisalas.wristload

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import androidx.lifecycle.ViewModelProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.io.File

/** Renders each page to PNG so the design can be checked (written to /tmp/shots). */
@RunWith(RobolectricTestRunner::class)
@GraphicsMode(GraphicsMode.Mode.NATIVE)
@Config(sdk = [34], qualifiers = "w411dp-h891dp-xxhdpi")
class ScreenshotTest {
    private fun settle() = repeat(15) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }

    @Suppress("UNCHECKED_CAST")
    private fun shoot(night: Boolean) {
        File("/tmp/shots").mkdirs()
        if (night) org.robolectric.RuntimeEnvironment.setQualifiers("+night")
        val c = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = c.get()
        // dismiss first-run help dialog
        org.robolectric.shadows.ShadowDialog.getLatestDialog()?.dismiss()
        val vm = ViewModelProvider(act)[MainViewModel::class.java]
        fun <T> flow(n: String) = MainViewModel::class.java.getDeclaredField(n).apply { isAccessible = true }.get(vm) as MutableStateFlow<T>
        IconStore(act).apply { save("com.example.timer", "12", "Timer"); save("com.spotify.music", "9", "Spotify") }
        flow<Conn>("_conn").value = Conn.Connected(Endpoint("192.168.1.42", 41235), "Galaxy Watch9")
        flow<List<WatchApp>?>("_apps").value = listOf(
            WatchApp("com.example.timer", "12", "/x", false, "Timer"),
            WatchApp("com.spotify.music", "9", "/y", false, "Spotify"),
        )
        settle()
        val root = act.window.decorView
        val pages = linkedMapOf("home" to null, "install" to R.id.tileInstall, "apps" to R.id.tileApps, "pc" to R.id.tilePc, "faces" to R.id.tileFaces)
        for ((name, tile) in pages) {
            if (tile != null) { act.onBackPressedDispatcher.onBackPressed(); settle(); act.findViewById<View>(tile).performClick(); settle() }
            root.findViewById<View>(R.id.pageHome).animate().cancel()
            listOf(R.id.pageInstall, R.id.pageApps, R.id.pagePc, R.id.pageFaces).forEach { root.findViewById<View>(it).apply { animate().cancel(); alpha = 1f; translationY = 0f } }
            root.measure(View.MeasureSpec.makeMeasureSpec(1233, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(2600, View.MeasureSpec.EXACTLY))
            root.layout(0, 0, 1233, 2600)
            val bmp = Bitmap.createBitmap(1233, 2600, Bitmap.Config.ARGB_8888)
            root.draw(Canvas(bmp))
            File("/tmp/shots/${name}${if (night) "_dark" else ""}.png").outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        c.pause().stop().destroy()
    }

    @Test fun light() = shoot(false)
    @Test fun dark() = shoot(true)
}
