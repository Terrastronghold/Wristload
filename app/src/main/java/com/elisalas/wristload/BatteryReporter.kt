package com.elisalas.wristload

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.BatteryManager
import com.google.android.gms.wearable.Wearable

/** Sends this phone's battery level to the watch for Photo Face's "phone battery" ring. */
object BatteryReporter {
    const val REQUEST = "/wristload/battery-request"
    const val REPORT = "/wristload/battery"

    /** Level 0–100 and whether it's charging, from the system's sticky battery broadcast. */
    fun current(ctx: Context): Pair<Int, Boolean> {
        val i = ctx.registerReceiver(null, IntentFilter(Intent.ACTION_BATTERY_CHANGED)) ?: return -1 to false
        val level = i.getIntExtra(BatteryManager.EXTRA_LEVEL, -1)
        val scale = i.getIntExtra(BatteryManager.EXTRA_SCALE, 100).coerceAtLeast(1)
        val status = i.getIntExtra(BatteryManager.EXTRA_STATUS, -1)
        val charging = status == BatteryManager.BATTERY_STATUS_CHARGING || status == BatteryManager.BATTERY_STATUS_FULL
        return (if (level < 0) -1 else level * 100 / scale) to charging
    }

    fun payload(ctx: Context): ByteArray? {
        val (level, charging) = current(ctx)
        if (level < 0) return null
        return byteArrayOf(level.toByte(), if (charging) 1 else 0)
    }

    fun sendTo(ctx: Context, nodeId: String) {
        val data = payload(ctx) ?: return
        runCatching { Wearable.getMessageClient(ctx).sendMessage(nodeId, REPORT, data) }
    }

    fun sendToAll(ctx: Context) {
        val data = payload(ctx) ?: return
        runCatching {
            Wearable.getNodeClient(ctx).connectedNodes.addOnSuccessListener { nodes ->
                nodes.forEach { Wearable.getMessageClient(ctx).sendMessage(it.id, REPORT, data) }
            }
        }
    }
}

/** Charger plugged in or out: tell the watch right away so the ring shows it. */
class PowerReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) = BatteryReporter.sendToAll(context.applicationContext)
}
