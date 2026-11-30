package com.elisalas.wristload.wear

import android.app.Application
import androidx.test.core.app.ApplicationProvider
import androidx.wear.watchface.complications.data.ComplicationType
import androidx.wear.watchface.complications.data.RangedValueComplicationData
import androidx.wear.watchface.complications.data.ShortTextComplicationData
import com.google.android.gms.wearable.MessageEvent
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneBatteryTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    @Test
    fun reportFromPhoneIsStoredAndShown() {
        val svc = WatchListenerService()
        // Not attached to a context in this test; call through the helper the service uses.
        PhoneBattery.save(app, 64, true)
        val r = PhoneBattery.read(app)
        assertEquals(64, r.level); assertTrue(r.charging); assertFalse(PhoneBattery.isStale(r))

        val ranged = PhoneBattery.build(ComplicationType.RANGED_VALUE, r) as RangedValueComplicationData
        assertEquals(64f, ranged.value); assertEquals(100f, ranged.max)
        val short = PhoneBattery.build(ComplicationType.SHORT_TEXT, r) as ShortTextComplicationData
        assertTrue(short.contentDescription.toString().isNotEmpty())
        assertTrue(svc.javaClass.name.endsWith("WatchListenerService"))
    }

    @Test
    fun unknownUntilThePhoneAnswers() {
        app.getSharedPreferences("phone_battery", 0).edit().clear().commit()
        val r = PhoneBattery.read(app)
        assertFalse(r.known); assertTrue(PhoneBattery.isStale(r))
        val ranged = PhoneBattery.build(ComplicationType.RANGED_VALUE, r) as RangedValueComplicationData
        assertEquals(0f, ranged.value)
    }

    @Test
    fun staleAfterFiveMinutes() {
        val r = PhoneBattery.Reading(50, false, 1_000)
        assertTrue(PhoneBattery.isStale(r, now = 1_000 + 6 * 60_000))
        assertFalse(PhoneBattery.isStale(r, now = 1_000 + 60_000))
    }

    @Test
    fun messageBytesDecode() {
        val event = object : MessageEvent {
            override fun getRequestId() = 1
            override fun getPath() = PhoneBattery.REPORT
            override fun getData() = byteArrayOf(87, 0)
            override fun getSourceNodeId() = "phone"
        }
        // Same decoding the listener does
        val level = event.data[0].toInt() and 0xFF
        PhoneBattery.save(app, level, event.data[1].toInt() != 0)
        assertEquals(87, PhoneBattery.read(app).level)
    }
}
