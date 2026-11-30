package com.elisalas.wristload

import android.app.Application
import android.content.Intent
import android.os.BatteryManager
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BatteryReporterTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun readsPhoneBatteryForTheWatch() {
        @Suppress("DEPRECATION")
        app.sendStickyBroadcast(Intent(Intent.ACTION_BATTERY_CHANGED)
            .putExtra(BatteryManager.EXTRA_LEVEL, 128).putExtra(BatteryManager.EXTRA_SCALE, 200)
            .putExtra(BatteryManager.EXTRA_STATUS, BatteryManager.BATTERY_STATUS_CHARGING))
        assertEquals(64 to true, BatteryReporter.current(app))
        assertArrayEquals(byteArrayOf(64, 1), BatteryReporter.payload(app))
    }

    @Test
    fun photoFaceIsBundledAndIsAWatchFace() {
        val f = File(app.cacheDir, "face.apk")
        app.assets.open(MainViewModel.FACE_APK_ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }
        val meta = ApkInfo.parse(app, f, null)!!
        assertEquals(MainViewModel.FACE_PACKAGE, meta.pkg)
        assertEquals(true, meta.isWatchApp)
    }
}
