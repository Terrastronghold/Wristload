package com.elisalas.wristload

import android.content.Context
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import java.io.File

/** What we can learn from an APK file without installing it. */
data class ApkMeta(
    val pkg: String,
    val label: String,
    val versionCode: Long,
    val versionName: String?,
    val isWatchApp: Boolean,
    val icon: File?,
)

object ApkInfo {

    private const val ICON_PX = 96

    /**
     * Reads name, version, icon and whether it targets watches.
     * [iconOut] is where the icon PNG is written (null = don't save an icon).
     */
    @Suppress("DEPRECATION")
    fun parse(ctx: Context, apk: File, iconOut: File?): ApkMeta? = runCatching {
        val pm = ctx.packageManager
        val info = pm.getPackageArchiveInfo(apk.path, PackageManager.GET_CONFIGURATIONS) ?: return null
        val ai = info.applicationInfo ?: return null
        // Needed so the package manager can load resources from the loose file.
        ai.sourceDir = apk.path
        ai.publicSourceDir = apk.path
        val label = runCatching { ai.loadLabel(pm).toString() }.getOrNull()?.takeIf { it.isNotBlank() } ?: info.packageName
        val watch = info.reqFeatures?.any { it.name == "android.hardware.type.watch" } == true
        var iconFile: File? = null
        if (iconOut != null) {
            runCatching {
                val bmp = toBitmap(ai.loadIcon(pm))
                iconOut.parentFile?.mkdirs()
                iconOut.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
                iconFile = iconOut
            }
        }
        ApkMeta(info.packageName, label, info.longVersionCode, info.versionName, watch, iconFile)
    }.getOrNull()

    private fun toBitmap(d: Drawable): Bitmap {
        if (d is BitmapDrawable && d.bitmap != null) {
            return Bitmap.createScaledBitmap(d.bitmap, ICON_PX, ICON_PX, true)
        }
        val bmp = Bitmap.createBitmap(ICON_PX, ICON_PX, Bitmap.Config.ARGB_8888)
        val c = Canvas(bmp)
        d.setBounds(0, 0, ICON_PX, ICON_PX)
        d.draw(c)
        return bmp
    }
}

/** Remembers names/icons of watch apps so each version is only pulled once. */
class IconStore(ctx: Context) {
    private val dir = File(ctx.filesDir, "icons").apply { mkdirs() }
    private val prefs = ctx.getSharedPreferences("app_meta", Context.MODE_PRIVATE)

    private fun key(pkg: String, ver: String) = "$pkg@$ver"

    fun iconFileFor(pkg: String, ver: String) = File(dir, key(pkg, ver).replace('@', '_') + ".png")
    fun label(pkg: String, ver: String): String? = prefs.getString("label:" + key(pkg, ver), null)
    fun icon(pkg: String, ver: String): File? = iconFileFor(pkg, ver).takeIf { it.exists() }
    fun known(pkg: String, ver: String) = prefs.contains("label:" + key(pkg, ver)) || prefs.getBoolean("skip:" + key(pkg, ver), false)

    fun save(pkg: String, ver: String, label: String) {
        prefs.edit().putString("label:" + key(pkg, ver), label).apply()
    }

    fun skip(pkg: String, ver: String) {
        prefs.edit().putBoolean("skip:" + key(pkg, ver), true).apply()
    }
}

/** "All files access" granted? Never throws (some environments have no external storage). */
fun hasFilesAccess(): Boolean = runCatching { android.os.Environment.isExternalStorageManager() }.getOrDefault(false)
