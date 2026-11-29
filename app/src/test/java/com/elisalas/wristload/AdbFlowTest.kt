package com.elisalas.wristload

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import kotlin.random.Random

/** End-to-end against [FakeWatch]: the exact calls WristLoad makes to a real watch. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class AdbFlowTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private val watch = FakeWatch()
    private lateinit var adb: WatchAdb

    @Before
    fun connect() {
        WatchAdb::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        watch.start()
        adb = WatchAdb.get(app)
        adb.connect("127.0.0.1", watch.port)
        assertTrue(adb.isConnected)
    }

    @After
    fun tearDown() { runCatching { adb.disconnect() }; watch.close() }

    @Test(timeout = 30_000)
    fun manyInstantRepliesNeverHang() {
        // Before the fix, an instant OKAY could be missed and this would hang on some iteration.
        repeat(300) { assertEquals("Galaxy Watch9", adb.exec("getprop ro.product.model").trim()) }
    }

    @Test(timeout = 30_000)
    fun installStreamsWholeApkWithProgress() {
        val bytes = Random(1).nextBytes(3 * 1024 * 1024 + 123)
        val apk = File(app.cacheDir, "big.apk").apply { writeBytes(bytes) }
        val ticks = mutableListOf<Float>()
        val out = adb.install(apk) { ticks += it }
        assertEquals("Success", out)
        val got = watch.received.entries.single { it.key.startsWith("exec:cmd package install -r -t -S") }.value.toByteArray()
        assertArrayEquals(bytes, got)
        assertTrue(ticks.size > 10 && ticks.last() == 1f)
    }

    @Test(timeout = 30_000)
    fun bundleInstallCreatesWritesAndCommits() {
        val parts = listOf("base.apk" to 900_000, "split_config.arm64_v8a.apk" to 300_000, "split_config.en.apk" to 5_000)
            .map { (n, size) -> File(app.cacheDir, n).apply { writeBytes(Random(size).nextBytes(size)) } }
        val out = adb.installMultiple(parts) { }
        assertEquals("Success", out)
        assertTrue(watch.sessionCommitted)
        assertEquals(3, watch.received.keys.count { it.contains("install-write") && it.contains(" 42 ") })
    }

    @Test(timeout = 30_000)
    fun pullCopiesFileOffTheWatch() {
        val content = Random(7).nextBytes(700_000)
        watch.files["/data/app/x/base.apk"] = content
        val dest = File(app.cacheDir, "pulled.apk")
        adb.pull("/data/app/x/base.apk", dest)
        assertArrayEquals(content, dest.readBytes())
    }
}
