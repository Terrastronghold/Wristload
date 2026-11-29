package com.elisalas.wristload

import android.app.Application
import android.content.ComponentName
import android.content.Intent
import android.content.IntentFilter
import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.wearable.MessageEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowSettings
import java.io.File
import java.util.zip.ZipFile

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PcStreamTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val artemis = ComponentName("com.limelight.noir", "com.limelight.ShortcutTrampoline")

    @Before
    fun fakeArtemis() {
        // FileProvider caches folder roots statically; each Robolectric test has a new data dir.
        (androidx.core.content.FileProvider::class.java.getDeclaredField("sCache").apply { isAccessible = true }
            .get(null) as MutableMap<*, *>).clear()
        // Register an app that opens .art files, like Artemis does.
        val pm = shadowOf(app.packageManager)
        pm.installPackage(android.content.pm.PackageInfo().apply {
            packageName = artemis.packageName
            applicationInfo = android.content.pm.ApplicationInfo().apply { packageName = artemis.packageName; nonLocalizedLabel = "Artemis" }
        })
        pm.addActivityIfNotPresent(artemis)
        pm.addIntentFilterForActivity(artemis, IntentFilter(Intent.ACTION_VIEW).apply {
            addCategory(Intent.CATEGORY_DEFAULT)
            addDataScheme("content")
            addDataType("*/*")
        })
    }

    private fun saveSampleArt(name: String = "My Desktop!.art") {
        val src = File(app.cacheDir, name).apply { writeText("{\"host\":\"pc\",\"app\":\"Desktop\"}") }
        PcStream.saveArt(app, Uri.fromFile(src), name)
    }

    @Test
    fun noArtMeansNoIntent() {
        File(app.filesDir, "pcstream").deleteRecursively()
        assertNull(PcStream.launchIntent(app))
    }

    @Test
    fun savesArtWithSafeNameAndTargetsArtemis() {
        saveSampleArt()
        assertEquals("My_Desktop_.art", PcStream.artFile(app)!!.name)
        val i = PcStream.launchIntent(app)!!
        assertEquals(artemis.packageName, i.component!!.packageName)
        assertTrue(i.data.toString().endsWith(".art"))
        assertTrue(i.flags and Intent.FLAG_GRANT_READ_URI_PERMISSION != 0)
        assertEquals("Artemis", PcStream.streamerName(app))
    }

    @Test
    fun watchPressWithPermissionOpensArtemis() {
        saveSampleArt()
        ShadowSettings.setCanDrawOverlays(true)
        sendWatchPress()
        val started = shadowOf(app).nextStartedActivity
        assertNotNull(started)
        assertEquals(artemis.packageName, started.component!!.packageName)
        assertTrue(PcStream.lastTrigger(app) > 0)
    }

    @Test
    fun watchPressWithoutPermissionFallsBackToNotification() {
        saveSampleArt()
        ShadowSettings.setCanDrawOverlays(false)
        assertEquals("Start PC stream", PcStream.launch(app, fromWatch = true))
        assertNull(shadowOf(app).nextStartedActivity)
    }

    @Test
    fun watchAppIsBundled() {
        val vm = MainViewModel(app)
        assertEquals(1L, vm.bundledWatchVersion)
        val f = File(app.cacheDir, "w.apk")
        app.assets.open(MainViewModel.WATCH_APK_ASSET).use { i -> f.outputStream().use { i.copyTo(it) } }
        val meta = ApkInfo.parse(app, f, null)!!
        assertEquals("com.elisalas.wristload", meta.pkg)
        assertTrue(meta.isWatchApp)
        ZipFile(f).use { z -> assertNotNull(z.getEntry("classes.dex")) }
    }

    private fun sendWatchPress() {
        val svc = Robolectric.setupService(WatchCommandService::class.java)
        svc.onMessageReceived(object : MessageEvent {
            override fun getRequestId() = 1
            override fun getPath() = PcStream.PATH
            override fun getData() = ByteArray(0)
            override fun getSourceNodeId() = "watch"
        })
    }
}
