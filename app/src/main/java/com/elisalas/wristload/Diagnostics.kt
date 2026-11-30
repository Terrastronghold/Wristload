package com.elisalas.wristload

import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Crash capture and a short in-app log, so problems can be reported in one copy/paste. */
object Diagnostics {
    private val log = ArrayDeque<String>()
    private val fmt = SimpleDateFormat("HH:mm:ss", Locale.US)

    fun note(msg: String) = synchronized(log) {
        log.addLast("${fmt.format(Date())} $msg")
        while (log.size > 80) log.removeFirst()
    }

    fun recent(): String = synchronized(log) { log.joinToString("\n") }

    private fun crashFile(ctx: Context) = File(ctx.filesDir, "last_crash.txt")

    /** Saves any crash's details before the app closes. */
    fun install(ctx: Context) {
        val app = ctx.applicationContext
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        if (previous is Handler) return
        Thread.setDefaultUncaughtExceptionHandler(Handler(app, previous))
    }

    private class Handler(val ctx: Context, val previous: Thread.UncaughtExceptionHandler?) : Thread.UncaughtExceptionHandler {
        override fun uncaughtException(t: Thread, e: Throwable) {
            runCatching {
                val sw = StringWriter(); e.printStackTrace(PrintWriter(sw))
                crashFile(ctx).writeText("Crash at ${Date()} on thread ${t.name}\n$sw\n--- recent ---\n${recent()}")
            }
            previous?.uncaughtException(t, e)
        }
    }

    /** The saved crash report from last time, removed once read. */
    fun takeCrash(ctx: Context): String? = crashFile(ctx).takeIf { it.exists() }?.let { f -> f.readText().also { f.delete() } }

    fun header(): String = "WristLoad ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE}) · ${Build.MANUFACTURER} ${Build.MODEL} · Android ${Build.VERSION.RELEASE}"

    fun stack(e: Throwable): String = StringWriter().also { e.printStackTrace(PrintWriter(it)) }.toString().lines().take(12).joinToString("\n")
}
