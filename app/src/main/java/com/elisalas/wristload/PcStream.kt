package com.elisalas.wristload

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.provider.Settings
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import androidx.core.content.FileProvider
import com.google.android.gms.wearable.MessageEvent
import com.google.android.gms.wearable.WearableListenerService
import java.io.File

/**
 * "Stream my PC" shortcut: opens Artemis straight into a saved .art game entry
 * (exported from Artemis), so a watch button press starts the stream.
 */
object PcStream {

    const val PATH = "/wristload/stream-pc"
    private const val CHANNEL = "pcstream"

    private fun dir(ctx: Context) = File(ctx.filesDir, "pcstream").apply { mkdirs() }

    /** The saved .art file, if one has been chosen. */
    fun artFile(ctx: Context): File? = dir(ctx).listFiles { f -> f.name.endsWith(".art") }?.firstOrNull()

    /** Saves a copy of the chosen .art file (replacing any previous one). */
    fun saveArt(ctx: Context, uri: Uri, displayName: String?) {
        val base = (displayName ?: "Desktop.art").substringBeforeLast('.').replace(Regex("[^A-Za-z0-9_-]"), "_").ifBlank { "Desktop" }
        dir(ctx).listFiles()?.forEach { it.delete() }
        val out = File(dir(ctx), "$base.art")
        ctx.contentResolver.openInputStream(uri)!!.use { input -> out.outputStream().use { input.copyTo(it) } }
    }

    fun saveArt(ctx: Context, file: File) = saveArt(ctx, Uri.fromFile(file), file.name)

    /** Any .art files the user has exported into Downloads. */
    fun artFilesInDownloads(): List<File> = runCatching {
        android.os.Environment.getExternalStoragePublicDirectory(android.os.Environment.DIRECTORY_DOWNLOADS)
            .walkTopDown().maxDepth(2).filter { it.isFile && it.name.endsWith(".art", true) }.toList()
    }.getOrDefault(emptyList())

    /** Intent that makes Artemis open the saved entry and start streaming. */
    fun launchIntent(ctx: Context): Intent? {
        val f = artFile(ctx) ?: return null
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", f)
        val intent = Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/octet-stream")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_GRANT_READ_URI_PERMISSION)
        // Prefer Artemis (a Moonlight fork, package com.limelight.*) so no "Open with" picker shows.
        val matches = ctx.packageManager.queryIntentActivities(intent, PackageManager.MATCH_DEFAULT_ONLY)
        val target = matches.firstOrNull { it.activityInfo.packageName.startsWith("com.limelight") }
            ?: matches.firstOrNull()
            ?: return null
        intent.setClassName(target.activityInfo.packageName, target.activityInfo.name)
        return intent
    }

    /** Name of the installed Artemis/Moonlight app, or null if none can open .art files. */
    fun streamerName(ctx: Context): String? = runCatching {
        val probe = Intent(Intent.ACTION_VIEW).setDataAndType(
            Uri.parse("content://${ctx.packageName}.files/pcstream/probe.art"), "application/octet-stream"
        )
        val info = ctx.packageManager.queryIntentActivities(probe, PackageManager.MATCH_DEFAULT_ONLY)
            .firstOrNull { it.activityInfo.packageName.startsWith("com.limelight") }
            ?: return null
        info.activityInfo.applicationInfo.loadLabel(ctx.packageManager).toString()
    }.getOrNull()

    /** Android only lets a background app open another app if it may draw over other apps. */
    fun canLaunchFromBackground(ctx: Context) = Settings.canDrawOverlays(ctx)

    fun overlaySettings(ctx: Context) =
        Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))

    fun lastTrigger(ctx: Context): Long =
        ctx.getSharedPreferences("wristload", Context.MODE_PRIVATE).getLong("pcStreamLast", 0)

    /**
     * Starts the stream. From the watch (background) this needs "Display over other apps";
     * without it we post a notification you can tap instead.
     */
    fun launch(ctx: Context, fromWatch: Boolean): String {
        ctx.getSharedPreferences("wristload", Context.MODE_PRIVATE).edit()
            .putLong("pcStreamLast", System.currentTimeMillis()).apply()
        val intent = launchIntent(ctx)
            ?: return notify(ctx, "PC stream isn't set up", "Open WristLoad and choose your Artemis .art file.", null)
        if (fromWatch && !canLaunchFromBackground(ctx)) {
            return notify(ctx, "Start PC stream", "Tap to open Artemis. (Allow \"Display over other apps\" in WristLoad to skip this tap.)", intent)
        }
        return runCatching { ctx.startActivity(intent); "Opening Artemis" }
            .getOrElse { notify(ctx, "Start PC stream", "Tap to open Artemis.", intent) }
    }

    private fun notify(ctx: Context, title: String, body: String, intent: Intent?): String {
        val nm = ctx.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel(CHANNEL, "PC stream", NotificationManager.IMPORTANCE_HIGH))
        val tap = intent ?: Intent(ctx, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        val pi = PendingIntent.getActivity(ctx, 7, tap, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = NotificationCompat.Builder(ctx, CHANNEL)
            .setSmallIcon(android.R.drawable.ic_media_play)
            .setContentTitle(title)
            .setContentText(body)
            .setStyle(NotificationCompat.BigTextStyle().bigText(body))
            .setPriority(NotificationCompat.PRIORITY_HIGH)
            .setContentIntent(pi)
            .setAutoCancel(true)
            .build()
        val allowed = android.os.Build.VERSION.SDK_INT < 33 ||
            ContextCompat.checkSelfPermission(ctx, Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED
        if (allowed) nm.notify(7, n)
        return title
    }
}

/** Receives button presses from the PC Stream watch app. */
class WatchCommandService : WearableListenerService() {
    override fun onMessageReceived(event: MessageEvent) {
        when (event.path) {
            PcStream.PATH -> PcStream.launch(applicationContext, fromWatch = true)
            BatteryReporter.REQUEST -> BatteryReporter.sendTo(applicationContext, event.sourceNodeId)
            WatchLink.READY -> WatchLink.onReady(event.data)
        }
    }
}
