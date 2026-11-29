package com.elisalas.wristload

import android.net.Uri
import androidx.test.core.app.ApplicationProvider
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import java.io.File
import java.nio.file.Files
import java.util.zip.ZipEntry
import java.util.zip.ZipOutputStream

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class BundleTest {
    private val realApk = File("build/outputs/apk/release/app-release.apk")
    private val tmp = Files.createTempDirectory("bundles").toFile()

    private fun zip(name: String, entries: Map<String, File?>): File {
        val out = File(tmp, name)
        ZipOutputStream(out.outputStream()).use { z ->
            for ((path, src) in entries) {
                z.putNextEntry(ZipEntry(path))
                if (src != null) src.inputStream().use { it.copyTo(z) } else z.write("PKdummy".toByteArray())
                z.closeEntry()
            }
        }
        return out
    }

    private val abis = "arm64-v8a,armeabi-v7a,armeabi"

    @Test
    fun apkmStyleBundle() {
        val b = zip("claude.apkm", linkedMapOf(
            "info.json" to null,
            "split_config.arm64_v8a.apk" to null,
            "base.apk" to realApk,
            "split_config.armeabi_v7a.apk" to null,
            "split_config.x86_64.apk" to null,
            "split_config.xxhdpi.apk" to null,
            "split_config.en.apk" to null,
        ))
        assertEquals(Bundles.Kind.BUNDLE, Bundles.kindOf(b))
        assertEquals(Bundles.Kind.APK, Bundles.kindOf(realApk))
        val parts = Bundles.extract(b, File(tmp, "x"))
        assertEquals(6, parts.size)
        assertEquals("base.apk", parts.first().name)
        val chosen = Bundles.select(parts, abis).map { it.name }.toSet()
        assertEquals(setOf("base.apk", "split_config.arm64_v8a.apk", "split_config.xxhdpi.apk", "split_config.en.apk"), chosen)
        // 32-bit-only watch falls back to armeabi-v7a
        assertTrue(Bundles.select(parts, "armeabi-v7a,armeabi").any { it.name == "split_config.armeabi_v7a.apk" })
    }

    @Test
    fun bundletoolStyleBundle() {
        val b = zip("app.apks", linkedMapOf(
            "toc.pb" to null,
            "splits/base-arm64_v8a.apk" to null,
            "splits/base-master.apk" to realApk,
            "splits/base-armeabi_v7a.apk" to null,
            "splits/base-en.apk" to null,
            "standalones/standalone-arm64_v8a.apk" to null,
        ))
        val parts = Bundles.extract(b, File(tmp, "y"))
        assertEquals("base-master.apk", parts.first().name)
        assertEquals(4, parts.size) // standalones skipped
        assertEquals(setOf("base-master.apk", "base-arm64_v8a.apk", "base-en.apk"), Bundles.select(parts, abis).map { it.name }.toSet())
        assertNotNull(Bundles.extractBase(b, File(tmp, "base.apk")))
    }

    @Test
    fun xapkStyleBundleQueuesWithNameAndParts() {
        val b = zip("Claude.xapk", linkedMapOf(
            "manifest.json" to null,
            "com.anthropic.claude.apk" to realApk,
            "config.arm64_v8a.apk" to null,
            "config.xxhdpi.apk" to null,
        ))
        val vm = MainViewModel(ApplicationProvider.getApplicationContext())
        vm.addApks(listOf(Uri.fromFile(b)))
        var waited = 0
        while (vm.queue.value.isEmpty() && waited < 5000) { Thread.sleep(50); waited += 50 }
        val item = vm.queue.value.single()
        assertEquals("WristLoad", item.meta?.label) // read from the base APK inside
        assertEquals(3, item.parts?.size)
        assertEquals("com.anthropic.claude.apk", item.parts!!.first().name)
    }
}
