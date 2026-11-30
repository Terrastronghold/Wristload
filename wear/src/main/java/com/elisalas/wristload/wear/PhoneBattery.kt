package com.elisalas.wristload.wear

import android.content.ComponentName
import android.content.Context
import androidx.wear.watchface.complications.data.ComplicationData
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.PlainComplicationText
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import androidx.wear.watchface.complications.datasource.ComplicationDataSourceUpdateRequester
import androidx.wear.watchface.complications.datasource.ComplicationRequest
import androidx.wear.watchface.complications.datasource.SuspendingComplicationDataSourceService
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.Wearable
import com.google.android.gms.wearable.WearableListenerService

/**
 * Phone battery on the watch face. The watch asks WristLoad on the phone for its battery level;
 * the phone answers (and also reports by itself when the charger is plugged in or out).
 */
object PhoneBattery {
    const val REQUEST = "/wristload/battery-request"
    const val REPORT = "/wristload/battery"
    private const val STALE_MS = 5 * 60_000L

    data class Reading(val level: Int, val charging: Boolean, val at: Long) {
        val known get() = level in 0..100
    }

    private fun prefs(ctx: Context) = ctx.getSharedPreferences("phone_battery", Context.MODE_PRIVATE)

    fun read(ctx: Context) = prefs(ctx).let {
        Reading(it.getInt("level", -1), it.getBoolean("charging", false), it.getLong("at", 0))
    }

    /** Stores a reading from the phone and asks every watch face showing it to redraw. */
    fun save(ctx: Context, level: Int, charging: Boolean) {
        prefs(ctx).edit().putInt("level", level).putBoolean("charging", charging)
            .putLong("at", System.currentTimeMillis()).apply()
        runCatching {
            ComplicationDataSourceUpdateRequester
                .create(ctx, ComponentName(ctx, PhoneBatteryComplicationService::class.java))
                .requestUpdateAll()
        }
    }

    fun isStale(r: Reading, now: Long = System.currentTimeMillis()) = !r.known || now - r.at > STALE_MS

    /** Fire-and-forget: the answer arrives later in [WatchListenerService]. */
    fun askPhone(ctx: Context) {
        runCatching {
            Wearable.getNodeClient(ctx).connectedNodes.addOnSuccessListener { nodes ->
                nodes.forEach { Wearable.getMessageClient(ctx).sendMessage(it.id, REQUEST, ByteArray(0)) }
            }
        }
    }

    fun build(type: ComplicationType, r: Reading): ComplicationData? {
        val text = if (r.known) "${r.level}%" else "--"
        val desc = PlainComplicationText.Builder(
            if (r.known) "Phone battery ${r.level} percent${if (r.charging) ", charging" else ""}" else "Phone battery unknown"
        ).build()
        return when (type) {
            ComplicationType.RANGED_VALUE ->
                RangedValueComplicationData.Builder(
                    value = if (r.known) r.level.toFloat() else 0f, min = 0f, max = 100f, contentDescription = desc
                ).setText(PlainComplicationText.Builder(text).build()).build()
            ComplicationType.SHORT_TEXT ->
                ShortTextComplicationData.Builder(PlainComplicationText.Builder(text).build(), desc)
                    .setTitle(PlainComplicationText.Builder("Phone").build()).build()
            else -> null
        }
    }
}

/** Shows up in the watch's complication picker as "Phone battery". */
class PhoneBatteryComplicationService : SuspendingComplicationDataSourceService() {
    override suspend fun onComplicationRequest(request: ComplicationRequest): ComplicationData? {
        val r = PhoneBattery.read(this)
        if (PhoneBattery.isStale(r)) PhoneBattery.askPhone(this)
        return PhoneBattery.build(request.complicationType, r)
    }

    override fun getPreviewData(type: ComplicationType): ComplicationData? =
        PhoneBattery.build(type, PhoneBattery.Reading(64, false, 0))
}

/** Receives battery reports from WristLoad on the phone. */
class WatchListenerService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        if (event.path == WifiHold.WAKE) {
            val minutes = event.data.firstOrNull()?.toInt()?.and(0xFF) ?: 5
            WifiKeeperService.start(applicationContext, if (minutes > 0) minutes else 5, event.sourceNodeId)
            return
        }
        if (event.path == PhoneBattery.REPORT && event.data.isNotEmpty()) {
            val level = event.data[0].toInt() and 0xFF
            val charging = event.data.size > 1 && event.data[1].toInt() != 0
            PhoneBattery.save(applicationContext, level.coerceIn(0, 100), charging)
        }
    }
}
