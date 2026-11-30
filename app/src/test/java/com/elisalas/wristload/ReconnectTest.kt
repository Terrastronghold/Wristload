package com.elisalas.wristload

import android.app.Application
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.net.ServerSocket

/** The watch's connection drops; WristLoad finds it again without the user tapping anything. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class ReconnectTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()
    private fun settle(ms: Long = 3000) { val end = System.currentTimeMillis() + ms; while (System.currentTimeMillis() < end) { Thread.sleep(25); shadowOf(Looper.getMainLooper()).idle() } }

    @Test(timeout = 60_000)
    fun reconnectsAfterTheWatchDropsOff() {
        WatchAdb::class.java.getDeclaredField("instance").apply { isAccessible = true }.set(null, null)
        val port = ServerSocket(0).use { it.localPort }
        var watch = FakeWatch(port).also { it.start() }
        val vm = MainViewModel(app)
        vm.connect(Endpoint("127.0.0.1", port))
        var t = 0; while (vm.conn.value !is Conn.Connected && t++ < 200) settle(50)
        assertTrue("connected first", vm.conn.value is Conn.Connected)

        // Wi-Fi blip: the old connection dies, the watch comes back on the same address
        watch.close()
        watch = FakeWatch(port).also { it.start() }
        runCatching { WatchAdb.get(app).exec("echo ok") } // the next command notices the dead link
        val ok = runBlocking { vm.autoReconnect() }
        assertTrue("reconnected by itself", ok && vm.conn.value is Conn.Connected)
        watch.close()
    }
}
