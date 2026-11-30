package com.elisalas.wristload

import android.content.Context
import android.content.pm.ApplicationInfo
import android.content.pm.PackageManager
import android.graphics.drawable.Drawable
import java.io.File

/** An app that's installed on this phone and can be copied to the watch. */
data class InstalledApp(
    val pkg: String,
    val label: String,
    val version: String,
    val files: List<File>,        // base APK first, then any split APKs
) {
    val bytes: Long get() = files.sumOf { it.length() }
    val isBundle: Boolean get() = files.size > 1
}

object PhoneApps {
    /** Apps the user installed or updated (YouTube counts — Samsung preinstalls it, Play updates it). */
    fun list(ctx: Context): List<InstalledApp> {
        val pm = ctx.packageManager
        @Suppress("DEPRECATION")
        val pkgs = runCatching { pm.getInstalledPackages(0) }.getOrDefault(emptyList())
        return pkgs.mapNotNull { pi ->
            val ai = pi.applicationInfo ?: return@mapNotNull null
            val system = ai.flags and ApplicationInfo.FLAG_SYSTEM != 0
            val updated = ai.flags and ApplicationInfo.FLAG_UPDATED_SYSTEM_APP != 0
            if (pi.packageName == ctx.packageName || (system && !updated)) return@mapNotNull null
            val files = (listOf(ai.sourceDir) + (ai.splitSourceDirs?.toList() ?: emptyList()))
                .filterNotNull().map(::File).filter { it.canRead() }
            if (files.isEmpty()) return@mapNotNull null
            InstalledApp(pi.packageName, pm.getApplicationLabel(ai).toString(), pi.versionName ?: "", files)
        }.sortedBy { it.label.lowercase() }
    }

    /** CPU types the app's native code is built for (e.g. "arm64-v8a"); empty means it runs anywhere. */
    fun abisOf(files: List<File>): Set<String> {
        val found = mutableSetOf<String>()
        for (f in files) {
            Bundles.abiOf(f)?.let { found += it.replace('_', '-') }
            runCatching {
                java.util.zip.ZipFile(f).use { z ->
                    for (e in z.entries()) {
                        val n = e.name
                        if (n.startsWith("lib/") && n.endsWith(".so")) found += n.substringAfter("lib/").substringBefore('/')
                    }
                }
            }
        }
        return found
    }

    /** Plain-words name for a CPU type. */
    fun abiName(abi: String): String = when (abi) {
        "arm64-v8a" -> "64-bit (arm64-v8a)"
        "armeabi-v7a", "armeabi" -> "32-bit (armeabi-v7a)"
        else -> abi
    }

    fun icon(ctx: Context, pkg: String): Drawable? =
        runCatching { ctx.packageManager.getApplicationIcon(pkg) }.getOrNull()

    fun sizeText(bytes: Long): String = when {
        bytes >= 1_000_000_000 -> "%.1f GB".format(bytes / 1e9)
        bytes >= 1_000_000 -> "%.0f MB".format(bytes / 1e6)
        else -> "%.0f KB".format(bytes / 1e3)
    }
}
