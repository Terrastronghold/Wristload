package com.elisalas.wristload

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import org.json.JSONObject
import java.io.File
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

data class UpdateInfo(val version: String, val notes: String, val apkUrl: String, val sizeBytes: Long)

/**
 * Checks the app's GitHub releases for a newer version and installs it.
 * Releases are tagged like "v1.2.0" with the APK attached.
 */
class Updater(private val ctx: Context) {

    private val prefs = ctx.getSharedPreferences("wristload", Context.MODE_PRIVATE)

    /** "owner/repo" — baked in at build time, or set in the app from a GitHub username. */
    val repo: String get() = prefs.getString("updateRepo", null)?.takeIf { it.isNotBlank() } ?: BuildConfig.UPDATE_REPO
    val enabled get() = repo.isNotBlank()

    /** Accepts "eli", "eli/wristload" or a github.com URL. */
    fun setSource(input: String) {
        val cleaned = input.trim().removePrefix("https://").removePrefix("http://")
            .removePrefix("github.com/").removePrefix("@").trimEnd('/')
        val repo = if (cleaned.contains('/')) cleaned.split('/').take(2).joinToString("/") else "$cleaned/wristload"
        prefs.edit().putString("updateRepo", repo).apply()
    }

    /** Returns the newer release, or null if we're up to date. Runs network I/O: call off the main thread. */
    fun check(): UpdateInfo? {
        if (!enabled) return null
        // Primary: a small manifest on the repo's "updates" branch (what Claude publishes to).
        runCatching { checkViaManifest() }.getOrNull()?.let { return it.takeIf { u -> u.version.isNotEmpty() } }
        return try {
            checkViaApi()
        } catch (e: IOException) {
            // The API allows 60 checks/hour per network; the plain website has no such limit.
            checkViaRedirect() ?: throw e
        }
    }

    /**
     * Reads https://raw.githubusercontent.com/<repo>/updates/latest.json:
     * {"version":"1.2.0","notes":"...","apk":"WristLoad.apk","size":123}
     * Returns UpdateInfo with an empty version when the manifest exists but we're up to date,
     * or null when there's no manifest (so the releases fallback runs).
     */
    private fun checkViaManifest(): UpdateInfo? {
        val base = "https://raw.githubusercontent.com/$repo/updates/"
        val json = JSONObject(httpGet(base + "latest.json?t=" + System.currentTimeMillis() / 60_000))
        val version = json.getString("version").removePrefix("v")
        if (!isNewer(version, BuildConfig.VERSION_NAME)) return UpdateInfo("", "", "", -1)
        val apk = json.optString("apk", ASSET_NAME)
        return UpdateInfo(version, json.optString("notes").trim(), base + apk, json.optLong("size", -1))
    }

    /** github.com/x/y/releases/latest redirects to .../releases/tag/v1.2.0 */
    private fun checkViaRedirect(): UpdateInfo? {
        val c = URL("https://github.com/$repo/releases/latest").openConnection() as HttpURLConnection
        c.instanceFollowRedirects = false
        c.connectTimeout = 15_000
        c.setRequestProperty("User-Agent", "WristLoad")
        val loc = try { c.getHeaderField("Location") } finally { c.disconnect() } ?: return null
        val tag = loc.substringAfterLast("/tag/", "").takeIf { it.isNotBlank() } ?: return null
        val version = tag.removePrefix("v")
        if (!isNewer(version, BuildConfig.VERSION_NAME)) return null
        return UpdateInfo(version, "", "https://github.com/$repo/releases/download/$tag/$ASSET_NAME", -1)
    }

    private fun checkViaApi(): UpdateInfo? {
        val json = JSONObject(httpGet("https://api.github.com/repos/$repo/releases/latest"))
        val tag = json.getString("tag_name").removePrefix("v")
        if (!isNewer(tag, BuildConfig.VERSION_NAME)) return null
        val assets = json.getJSONArray("assets")
        for (i in 0 until assets.length()) {
            val a = assets.getJSONObject(i)
            if (a.getString("name").endsWith(".apk")) {
                return UpdateInfo(
                    tag,
                    json.optString("body").trim(),
                    a.getString("browser_download_url"),
                    a.optLong("size", -1)
                )
            }
        }
        return null
    }

    fun download(info: UpdateInfo, onProgress: (Float) -> Unit): File {
        val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val out = File(dir, "WristLoad-${info.version}.apk")
        val conn = open(info.apkUrl)
        val total = conn.contentLengthLong.takeIf { it > 0 } ?: info.sizeBytes
        conn.inputStream.use { input ->
            out.outputStream().use { o ->
                val buf = ByteArray(64 * 1024)
                var done = 0L
                while (true) {
                    val n = input.read(buf)
                    if (n < 0) break
                    o.write(buf, 0, n)
                    done += n
                    if (total > 0) onProgress(done.toFloat() / total)
                }
            }
        }
        return out
    }

    fun canInstall() = ctx.packageManager.canRequestPackageInstalls()

    fun permissionIntent() = Intent(
        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
        Uri.parse("package:${ctx.packageName}")
    )

    /** Hands the APK to Android's installer, which shows the one-tap "Update" screen. */
    fun installIntent(apk: File): Intent {
        val uri = FileProvider.getUriForFile(ctx, "${ctx.packageName}.files", apk)
        return Intent(Intent.ACTION_VIEW)
            .setDataAndType(uri, "application/vnd.android.package-archive")
            .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
    }

    private fun httpGet(url: String): String = open(url).inputStream.bufferedReader().use { it.readText() }

    private fun open(url: String): HttpURLConnection {
        var u = URL(url)
        repeat(5) {
            val c = u.openConnection() as HttpURLConnection
            c.connectTimeout = 15_000
            c.readTimeout = 30_000
            c.instanceFollowRedirects = false
            c.setRequestProperty("Accept", "application/vnd.github+json, application/octet-stream")
            c.setRequestProperty("User-Agent", "WristLoad")
            when (c.responseCode) {
                in 200..299 -> return c
                301, 302, 303, 307, 308 -> {
                    u = URL(u, c.getHeaderField("Location")); c.disconnect()
                }
                404 -> throw IOException("No releases published yet")
                403 -> throw IOException("GitHub is rate-limiting update checks; try again in a bit")
                else -> throw IOException("Update server returned ${c.responseCode}")
            }
        }
        throw IOException("Too many redirects")
    }

    companion object {
        /** Every release attaches the APK under this exact name. */
        const val ASSET_NAME = "WristLoad.apk"

        /** "1.10.0" > "1.9.2" — compares numeric parts. */
        fun isNewer(candidate: String, current: String): Boolean {
            val a = candidate.split('.', '-').map { it.toIntOrNull() ?: 0 }
            val b = current.split('.', '-').map { it.toIntOrNull() ?: 0 }
            for (i in 0 until maxOf(a.size, b.size)) {
                val x = a.getOrElse(i) { 0 }
                val y = b.getOrElse(i) { 0 }
                if (x != y) return x > y
            }
            return false
        }
    }
}
