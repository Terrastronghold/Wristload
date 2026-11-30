package com.elisalas.wristload

import android.content.Context
import com.google.android.gms.tasks.Tasks
import com.google.android.gms.wearable.Wearable
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import java.util.concurrent.TimeUnit

/**
 * Talks to the WristLoad helper on the watch over Bluetooth (Wear Data Layer), which stays connected
 * when the watch's Wi-Fi doesn't. "Wake" makes the helper turn Wi-Fi and Wireless debugging back on;
 * it answers with its address once Wi-Fi is up.
 */
object WatchLink {
    const val WAKE = "/wristload/wifi"
    const val READY = "/wristload/wifi-ready"

    @Volatile private var lastReady: Pair<Endpoint, Long>? = null

    /** Address the watch announced in the last couple of minutes (port may be unknown → null). */
    fun announced(maxAgeMs: Long = 120_000): Endpoint? =
        lastReady?.takeIf { System.currentTimeMillis() - it.second < maxAgeMs }?.first?.takeIf { it.port > 0 }

    @Volatile var lastAnnouncedHost: String? = null; private set

    fun onReady(data: ByteArray) {
        val ep = parse(String(data)) ?: return
        lastAnnouncedHost = ep.host
        lastReady = ep to System.currentTimeMillis()
        Diagnostics.note("watch says Wi-Fi ready at $ep")
    }

    /** "192.168.1.20:37123" → Endpoint; port 0 when the watch couldn't read it. */
    fun parse(s: String): Endpoint? {
        val host = s.substringBeforeLast(':').trim()
        val port = s.substringAfterLast(':', "0").trim().toIntOrNull() ?: 0
        if (host.isEmpty() || !Regex("""\d{1,3}(\.\d{1,3}){3}""").matches(host)) return null
        return Endpoint(host, port)
    }

    /** Asks the watch to turn Wi-Fi + Wireless debugging on for [minutes]. True if a watch got the request. */
    suspend fun wake(ctx: Context, minutes: Int = 5): Boolean = withContext(Dispatchers.IO) {
        withTimeoutOrNull(6_000) {
            runCatching {
                val nodes = Tasks.await(Wearable.getNodeClient(ctx).connectedNodes, 4, TimeUnit.SECONDS)
                nodes.forEach {
                    Tasks.await(Wearable.getMessageClient(ctx).sendMessage(it.id, WAKE, byteArrayOf(minutes.toByte())), 3, TimeUnit.SECONDS)
                }
                nodes.isNotEmpty()
            }.getOrDefault(false)
        } ?: false
    }.also { Diagnostics.note("wake watch Wi-Fi: $it") }
}
