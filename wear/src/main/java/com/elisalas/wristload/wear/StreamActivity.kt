package com.elisalas.wristload.wear

import android.app.Activity
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.view.Gravity
import android.widget.TextView
import com.google.android.gms.wearable.Wearable

/**
 * Tells WristLoad on the phone to start the PC stream, then gets out of the way.
 * Deliberately tiny so the button press feels instant.
 */
class StreamActivity : Activity() {

    private lateinit var text: TextView
    private val handler = Handler(Looper.getMainLooper())

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        text = TextView(this).apply {
            gravity = Gravity.CENTER
            textSize = 16f
            setTextColor(Color.WHITE)
            setBackgroundColor(Color.BLACK)
            setPadding(24, 24, 24, 24)
            text = "Starting PC stream…"
        }
        setContentView(text)
        send()
    }

    private fun send() {
        Wearable.getNodeClient(this).connectedNodes
            .addOnSuccessListener { nodes ->
                if (nodes.isEmpty()) {
                    done("Phone not connected", ok = false); return@addOnSuccessListener
                }
                var pending = nodes.size
                var anyOk = false
                for (node in nodes) {
                    Wearable.getMessageClient(this).sendMessage(node.id, PATH, ByteArray(0))
                        .addOnCompleteListener { t ->
                            if (t.isSuccessful) anyOk = true
                            if (--pending == 0) {
                                if (anyOk) done("Opening on your phone ✓", ok = true)
                                else done("Couldn't reach WristLoad on the phone", ok = false)
                            }
                        }
                }
            }
            .addOnFailureListener { done("Couldn't reach the phone", ok = false) }
    }

    private fun done(message: String, ok: Boolean) {
        text.text = message
        buzz(ok)
        handler.postDelayed({ finish() }, if (ok) 900L else 2500L)
    }

    private fun buzz(ok: Boolean) {
        val v = getSystemService(Vibrator::class.java) ?: return
        val effect = if (ok) VibrationEffect.createOneShot(60, VibrationEffect.DEFAULT_AMPLITUDE)
        else VibrationEffect.createWaveform(longArrayOf(0, 80, 80, 80), -1)
        runCatching { v.vibrate(effect) }
    }

    companion object {
        const val PATH = "/wristload/stream-pc"
    }
}
