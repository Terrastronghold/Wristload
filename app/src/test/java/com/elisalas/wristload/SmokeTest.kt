package com.elisalas.wristload

import android.view.LayoutInflater
import android.widget.FrameLayout
import androidx.lifecycle.ViewModelProvider
import androidx.recyclerview.widget.RecyclerView
import androidx.test.core.app.ApplicationProvider
import com.elisalas.wristload.databinding.DialogManualBinding
import com.elisalas.wristload.databinding.DialogPairBinding
import com.elisalas.wristload.databinding.ItemQueueBinding
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import android.os.Looper
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class SmokeTest {

    /** Lists diff on a background thread; give them a moment, then run the main queue. */
    private fun settle() = repeat(15) { Thread.sleep(20); shadowOf(Looper.getMainLooper()).idle() }

    private val builtApk = File("build/outputs/apk/release/app-release.apk")

    @Test
    fun activityLaunchesAndLayoutsInflate() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = controller.get()
        assertNotNull(act.findViewById(R.id.connectBtn))
        val inf = LayoutInflater.from(act)
        ItemQueueBinding.inflate(inf)
        DialogPairBinding.inflate(inf)
        DialogManualBinding.inflate(inf)
        val tb = act.findViewById<com.google.android.material.appbar.MaterialToolbar>(R.id.toolbar)
        for (id in listOf(R.id.help, R.id.about, R.id.checkUpdate)) tb.menu.performIdentifierAction(id, 0)
        act.findViewById<android.view.View>(R.id.pairBtn).performClick()
        controller.pause().stop().destroy()
    }

    @Suppress("UNCHECKED_CAST")
    @Test
    fun watchAppsAndPhoneApksRender() {
        val controller = Robolectric.buildActivity(MainActivity::class.java).setup()
        val act = controller.get()
        val vm = ViewModelProvider(act)[MainViewModel::class.java]
        fun <T> flow(name: String) = MainViewModel::class.java.getDeclaredField(name).apply { isAccessible = true }.get(vm) as MutableStateFlow<T>

        // Pretend names/icons are already cached so nothing tries to talk to a real watch.
        IconStore(act).apply { save("com.example.timer", "12", "Timer"); save("com.samsung.android.clock", "3", "Clock") }
        flow<Conn>("_conn").value = Conn.Connected(Endpoint("192.168.1.5", 40000), "Galaxy Watch9")
        flow<List<WatchApp>?>("_apps").value = listOf(
            WatchApp("com.example.timer", "12", "/data/app/x/base.apk", false, "Timer", null),
            WatchApp("com.samsung.android.clock", "3", "/system/app/c.apk", true),
        )
        val meta = ApkMeta("com.example.timer", "Timer", 13, "1.3", true, null)
        flow<List<PhoneApk>?>("_phoneApks").value = listOf(PhoneApk(File("/sdcard/Download/timer.apk"), meta))
        settle()

        val apps = act.findViewById<RecyclerView>(R.id.appsRecycler)
        assertEquals(1, apps.adapter!!.itemCount) // system app hidden by default
        vm.setShowSystem(true)
        settle()
        assertEquals(2, apps.adapter!!.itemCount)

        // Bind rows to catch view/adapter crashes.
        val parent = FrameLayout(act)
        for (rv in listOf(apps, act.findViewById(R.id.phoneRecycler))) {
            val ad = rv.adapter as RecyclerView.Adapter<RecyclerView.ViewHolder>
            for (i in 0 until ad.itemCount) ad.bindViewHolder(ad.createViewHolder(parent, 0), i)
        }
        // Update banner states
        val info = UpdateInfo("9.9.9", "New stuff", "https://example.com/a.apk", 10)
        for (s in listOf(UpdateState.Available(info), UpdateState.Downloading(info, .5f), UpdateState.Ready(info, File("x.apk")))) {
            flow<UpdateState>("_update").value = s
            settle()
        }
        controller.pause().stop().destroy()
    }

    @Test
    fun parsesPmOutput() {
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        val out = """
            package:/data/app/~~4sZfL0ZIMyKX==/com.foo.bar-abc==/base.apk=com.foo.bar versionCode:12
            package:/system/app/Clock/Clock.apk=com.samsung.clock versionCode:300
            junk line
        """.trimIndent()
        val list = vm.parsePackages(out, system = false)
        assertEquals(2, list.size)
        assertEquals("com.foo.bar", list[0].pkg)
        assertEquals("12", list[0].version)
        assertEquals("/data/app/~~4sZfL0ZIMyKX==/com.foo.bar-abc==/base.apk", list[0].path)
        assertEquals("com.samsung.clock", list[1].pkg)
    }

    @Test
    fun updateSourceParsing() {
        val u = Updater(ApplicationProvider.getApplicationContext())
        u.setSource("elisalas"); assertEquals("elisalas/wristload", u.repo)
        u.setSource("https://github.com/elisalas/wristload/"); assertEquals("elisalas/wristload", u.repo)
        u.setSource("@eli"); assertEquals("eli/wristload", u.repo)
    }

    @Test
    fun versionCompare() {
        assertTrue(Updater.isNewer("1.10.0", "1.9.2"))
        assertTrue(Updater.isNewer("1.1.1", "1.1.0"))
        assertFalse(Updater.isNewer("1.1.0", "1.1.0"))
        assertFalse(Updater.isNewer("1.0.9", "1.1.0"))
    }

    @Test
    fun readsApkLabelAndIcon() {
        assertTrue("build the APK first", builtApk.exists())
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        val icon = File(ctx.cacheDir, "t.png")
        val meta = ApkInfo.parse(ctx, builtApk, icon)
        println("Parsed: $meta")
        assertNotNull(meta)
        assertEquals("com.elisalas.wristload", meta!!.pkg)
        assertFalse(meta.isWatchApp)
    }

    @Test
    fun adbKeysGenerateAndReload() {
        val ctx = ApplicationProvider.getApplicationContext<android.app.Application>()
        WatchAdb::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        assertNotNull(WatchAdb.get(ctx))
        assertTrue(File(ctx.filesDir, "adb_key.pk8").length() > 0)
    }
}
