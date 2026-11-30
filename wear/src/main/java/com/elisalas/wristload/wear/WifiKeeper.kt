package com.elisalas.wristload.wear

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.ConnectivityManager
import android.net.LinkProperties
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.provider.Settings
import com.google.android.gms.wearable.Wearable
import java.net.Inet4Address

/**
 * Keeps the watch reachable for WristLoad. Galaxy Watch turns Wi-Fi off while Bluetooth is connected,
 * and Android turns Wireless debugging off whenever Wi-Fi drops. The phone asks (over Bluetooth, which stays
 * up) and this holds a Wi-Fi network request — which makes Wear OS turn Wi-Fi on — and switches Wireless
 * debugging back on (WristLoad grants WRITE_SECURE_SETTINGS over ADB). Then it tells the phone its address.
 */
object WifiHold {
    const val WAKE = "/wristload/wifi"
    const val READY = "/wristload/wifi-ready"

    private val main = Handler(Looper.getMainLooper())
    private var callback: ConnectivityManager.NetworkCallback? = null
    private var network: Network? = null
    private var replyTo: String? = null
    private var onRelease: (() -> Unit)? = null
    private val release = Runnable { stop() }

    /** Hold Wi-Fi for [minutes] (renewed by each new request). */
    fun hold(ctx: Context, minutes: Int, node: String?, onEnd: (() -> Unit)? = null) { main.post {
        val app = ctx.applicationContext
        replyTo = node ?: replyTo
        if (onEnd != null) onRelease = onEnd
        main.removeCallbacks(release)
        main.postDelayed(release, minutes.coerceIn(1, 30) * 60_000L)
        ensureWirelessDebugging(app)
        val cm = app.getSystemService(ConnectivityManager::class.java)
        if (callback == null) {
            val cb = object : ConnectivityManager.NetworkCallback() {
                override fun onAvailable(n: Network) {
                    network = n
                    main.post { ensureWirelessDebugging(app); main.postDelayed({ announce(app) }, 1500) }
                }
                override fun onLost(n: Network) { if (network == n) network = null }
            }
            callback = cb
            runCatching {
                cm.requestNetwork(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(), cb)
            }.onFailure { callback = null }
        } else if (network != null) {
            announce(app)
        }
    } }

    fun stop() { main.post {
        main.removeCallbacks(release)
        // Context-free unregister: the callback was registered on the application context's manager.
        callback?.let { cb -> appCm?.let { runCatching { it.unregisterNetworkCallback(cb) } } }
        callback = null; network = null
        onRelease?.invoke(); onRelease = null
    } }

    private var appCm: ConnectivityManager? = null

    /** Turns Wireless debugging back on if Android switched it off when Wi-Fi dropped. */
    fun ensureWirelessDebugging(ctx: Context) {
        appCm = ctx.getSystemService(ConnectivityManager::class.java)
        runCatching {
            val cr = ctx.contentResolver
            if (Settings.Global.getInt(cr, "adb_wifi_enabled", 0) != 1) Settings.Global.putInt(cr, "adb_wifi_enabled", 1)
        }
    }

    private fun announce(ctx: Context) {
        val n = network ?: return
        val lp: LinkProperties? = runCatching { ctx.getSystemService(ConnectivityManager::class.java).getLinkProperties(n) }.getOrNull()
        val ip = lp?.linkAddresses?.map { it.address }?.firstOrNull { it is Inet4Address }?.hostAddress ?: ""
        val port = adbPort()
        val data = "$ip:$port".toByteArray()
        runCatching {
            val mc = Wearable.getMessageClient(ctx)
            val target = replyTo
            if (target != null) mc.sendMessage(target, READY, data)
            else Wearable.getNodeClient(ctx).connectedNodes.addOnSuccessListener { nodes -> nodes.forEach { mc.sendMessage(it.id, READY, data) } }
        }
    }

    /** Wireless debugging's current port, if the system lets us read it (0 = unknown; the phone then uses mDNS). */
    private fun adbPort(): Int = runCatching {
        val sp = Class.forName("android.os.SystemProperties")
        (sp.getMethod("get", String::class.java).invoke(null, "service.adb.tls.port") as String).trim().toInt()
    }.getOrDefault(0)
}

/** Foreground service so the Wi-Fi request survives while WristLoad is in use. */
class WifiKeeperService : Service() {
    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "WristLoad connection", NotificationManager.IMPORTANCE_MIN))
        val note = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_tile)
            .setContentTitle("WristLoad")
            .setContentText("Keeping Wi-Fi on for your phone")
            .setOngoing(true)
            .build()
        runCatching {
            if (Build.VERSION.SDK_INT >= 29) startForeground(1, note, ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
            else startForeground(1, note)
        }
        val minutes = intent?.getIntExtra(EXTRA_MINUTES, 5) ?: 5
        WifiHold.hold(this, minutes, intent?.getStringExtra(EXTRA_NODE)) { stopSelf() }
        return START_NOT_STICKY
    }

    override fun onDestroy() { WifiHold.stop(); super.onDestroy() }

    companion object {
        const val CHANNEL = "connection"
        const val EXTRA_MINUTES = "minutes"
        const val EXTRA_NODE = "node"

        /** Starts the keeper; if the system won't allow a foreground start, holds Wi-Fi in-process instead. */
        fun start(ctx: Context, minutes: Int, node: String?) {
            val i = Intent(ctx, WifiKeeperService::class.java).putExtra(EXTRA_MINUTES, minutes).putExtra(EXTRA_NODE, node)
            runCatching { ctx.startForegroundService(i) }.onFailure { WifiHold.hold(ctx, minutes, node) }
        }
    }
}
