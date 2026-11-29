package com.elisalas.wristload

import java.io.File
import java.io.IOException
import java.util.zip.ZipFile

/**
 * Split-APK bundles (.apkm from APKMirror, .xapk, .apks): a zip holding a base APK
 * plus "split" APKs for CPU type, screen density and language.
 */
object Bundles {

    enum class Kind { APK, BUNDLE, UNKNOWN }

    private val ABI_TOKENS = listOf("arm64_v8a", "armeabi_v7a", "armeabi", "x86_64", "x86")

    /** A plain APK has AndroidManifest.xml at its root; a bundle contains .apk files. */
    fun kindOf(f: File): Kind = runCatching {
        ZipFile(f).use { z ->
            val names = z.entries().asSequence().map { it.name }.toList()
            when {
                "AndroidManifest.xml" in names -> Kind.APK
                names.any { it.endsWith(".apk", ignoreCase = true) } -> Kind.BUNDLE
                else -> Kind.UNKNOWN
            }
        }
    }.getOrDefault(Kind.UNKNOWN)

    /** Unzips every .apk inside [bundle] into [dir]. Returns them, base first. */
    fun extract(bundle: File, dir: File): List<File> {
        dir.mkdirs()
        val out = mutableListOf<File>()
        ZipFile(bundle).use { z ->
            for (e in z.entries()) {
                if (e.isDirectory || !e.name.endsWith(".apk", ignoreCase = true)) continue
                if (e.name.startsWith("standalones/")) continue // bundletool's alternate full APKs
                val name = e.name.substringAfterLast('/').replace(Regex("[^A-Za-z0-9._-]"), "_")
                val f = File(dir, name)
                z.getInputStream(e).use { input -> f.outputStream().use { input.copyTo(it) } }
                out += f
            }
        }
        if (out.isEmpty()) throw IOException("No APKs inside this bundle")
        return out.sortedBy { if (isBase(it)) 0 else 1 }
    }

    /** Pulls just the base APK out (for reading the app's name/icon). */
    fun extractBase(bundle: File, dest: File): File? = runCatching {
        ZipFile(bundle).use { z ->
            val apks = z.entries().asSequence().filter { !it.isDirectory && it.name.endsWith(".apk", true) && !it.name.startsWith("standalones/") }.toList()
            val base = apks.firstOrNull { isBaseName(it.name.substringAfterLast('/')) }
                ?: apks.maxByOrNull { it.size } ?: return null
            dest.parentFile?.mkdirs()
            z.getInputStream(base).use { input -> dest.outputStream().use { input.copyTo(it) } }
            dest
        }
    }.getOrNull()

    fun isBase(f: File) = isBaseName(f.name)

    private fun isBaseName(name: String): Boolean {
        val n = name.lowercase()
        if (n == "base.apk" || n == "base-master.apk") return true
        if (n.startsWith("base-")) return false // bundletool splits: base-arm64_v8a.apk, base-en.apk
        return !n.startsWith("split_") && !n.startsWith("config.") && !n.contains(".config.")
    }

    /** "split_config.arm64_v8a.apk" → "arm64_v8a"; null if it isn't a CPU split. */
    fun abiOf(f: File): String? {
        val n = f.name.lowercase().removeSuffix(".apk")
        val candidates = listOf(n.substringAfterLast('.'), n.substringAfterLast('-'))
        return ABI_TOKENS.firstOrNull { it in candidates }
    }

    /**
     * Keeps the base, feature splits, all density/language splits, and only the CPU
     * split that best matches the watch (e.g. "arm64-v8a,armeabi-v7a,armeabi").
     */
    fun select(splits: List<File>, watchAbiList: String?): List<File> {
        val abiSplits = splits.filter { abiOf(it) != null }
        if (abiSplits.isEmpty()) return splits
        val wanted = (watchAbiList ?: "arm64-v8a,armeabi-v7a,armeabi")
            .split(',').map { it.trim().replace('-', '_').lowercase() }.filter { it.isNotEmpty() }
        val pick = wanted.firstOrNull { w -> abiSplits.any { abiOf(it) == w } }
            ?: return splits.filter { abiOf(it) == null } + abiSplits.first()
        return splits.filter { abiOf(it) == null || abiOf(it) == pick }
    }
}
