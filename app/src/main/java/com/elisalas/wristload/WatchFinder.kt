package com.elisalas.wristload

import android.content.Context
import android.net.nsd.NsdManager
import android.net.nsd.NsdServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import kotlinx.coroutines.delay
import java.net.Inet4Address
import java.net.NetworkInterface
import java.util.concurrent.ConcurrentLinkedQueue
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicBoolean

data class Endpoint(val host: String, val port: Int) {
    override fun toString() = "$host:$port"
}

/**
 * Finds wireless-debugging services on the local Wi-Fi via mDNS, the same way
 * Android Studio does. Pairing and connecting each advertise their own port.
 */
class WatchFinder(context: Context) {

    private val app = context.applicationContext
    private val nsd = app.getSystemService(Context.NSD_SERVICE) as NsdManager
    private val wifi = app.getSystemService(Context.WIFI_SERVICE) as WifiManager

    suspend fun findPairing(timeoutMs: Long = 6000) = find(PAIRING, timeoutMs)
    suspend fun findConnect(timeoutMs: Long = 6000) = find(CONNECT, timeoutMs)

    private suspend fun find(type: String, timeoutMs: Long): List<Endpoint> {
        val found = CopyOnWriteArrayList<Endpoint>()
        val pending = ConcurrentLinkedQueue<NsdServiceInfo>()
        val resolving = AtomicBoolean(false)
        val ownIps = localIps()

        fun resolveNext() {
            if (!resolving.compareAndSet(false, true)) return
            val next = pending.poll() ?: run { resolving.set(false); return }
            @Suppress("DEPRECATION")
            nsd.resolveService(next, object : NsdManager.ResolveListener {
                override fun onResolveFailed(info: NsdServiceInfo, code: Int) {
                    resolving.set(false); resolveNext()
                }

                override fun onServiceResolved(info: NsdServiceInfo) {
                    val host = hostOf(info)
                    if (host != null && host !in ownIps) {
                        val ep = Endpoint(host, info.port)
                        if (found.none { it == ep }) found.add(ep)
                    }
                    resolving.set(false); resolveNext()
                }
            })
        }

        val listener = object : NsdManager.DiscoveryListener {
            override fun onStartDiscoveryFailed(t: String, c: Int) {}
            override fun onStopDiscoveryFailed(t: String, c: Int) {}
            override fun onDiscoveryStarted(t: String) {}
            override fun onDiscoveryStopped(t: String) {}
            override fun onServiceLost(info: NsdServiceInfo) {}
            override fun onServiceFound(info: NsdServiceInfo) {
                pending.add(info); resolveNext()
            }
        }

        val lock = wifi.createMulticastLock("wristload-mdns").apply {
            setReferenceCounted(false); acquire()
        }
        try {
            nsd.discoverServices(type, NsdManager.PROTOCOL_DNS_SD, listener)
            // Return early as soon as something shows up (plus a moment for stragglers).
            var waited = 0L
            while (waited < timeoutMs) {
                delay(250); waited += 250
                if (found.isNotEmpty() && waited >= 1500) break
            }
        } finally {
            runCatching { nsd.stopServiceDiscovery(listener) }
            runCatching { lock.release() }
        }
        return found.toList()
    }

    private fun hostOf(info: NsdServiceInfo): String? {
        val addr = if (Build.VERSION.SDK_INT >= 34) {
            info.hostAddresses.firstOrNull { it is Inet4Address } ?: info.hostAddresses.firstOrNull()
        } else {
            @Suppress("DEPRECATION") info.host
        }
        return addr?.hostAddress
    }

    private fun localIps(): Set<String> = runCatching {
        NetworkInterface.getNetworkInterfaces().toList()
            .flatMap { it.inetAddresses.toList() }
            .mapNotNull { it.hostAddress }
            .toSet()
    }.getOrDefault(emptySet())

    companion object {
        /** This phone's own IPv4 addresses (Wi-Fi etc.), for spotting a watch on a different network. */
        fun phoneIpv4s(): List<String> = runCatching {
            NetworkInterface.getNetworkInterfaces().toList().filter { it.isUp && !it.isLoopback }
                .flatMap { it.inetAddresses.toList() }.filterIsInstance<Inet4Address>().mapNotNull { it.hostAddress }
        }.getOrDefault(emptyList())

        /** True when [watchIp] can't be on the same Wi-Fi as any of [phoneIps] (different first two numbers). */
        fun differentNetwork(watchIp: String, phoneIps: List<String>): Boolean {
            fun net(ip: String) = ip.split('.').take(2).joinToString(".")
            val phoneWifi = phoneIps.filter { !it.startsWith("100.") } // skip mobile-data/VPN style addresses
            return phoneWifi.isNotEmpty() && phoneWifi.none { net(it) == net(watchIp) }
        }

        const val PAIRING = "_adb-tls-pairing._tcp"
        const val CONNECT = "_adb-tls-connect._tcp"
    }
}
