package com.elisalas.wristload

import android.app.Application
import android.content.pm.ApplicationInfo
import android.content.pm.PackageInfo
import androidx.test.core.app.ApplicationProvider
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.io.File

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class PhoneAppsTest {
    private val app = ApplicationProvider.getApplicationContext<Application>()

    private fun add(pkg: String, label: String, flags: Int, splits: List<String> = emptyList()) {
        val dir = File(app.cacheDir, pkg).apply { mkdirs() }
        val base = File(dir, "base.apk").apply { writeBytes(ByteArray(2000)) }
        val splitFiles = splits.map { File(dir, it).apply { writeBytes(ByteArray(500)) } }
        val ai = ApplicationInfo().apply {
            packageName = pkg; nonLocalizedLabel = label; this.flags = flags
            sourceDir = base.path; publicSourceDir = base.path
            splitSourceDirs = splitFiles.map { it.path }.toTypedArray().takeIf { it.isNotEmpty() }
        }
        shadowOf(app.packageManager).installPackage(PackageInfo().apply {
            packageName = pkg; versionName = "1.0"; applicationInfo = ai
        })
    }

    @Test
    fun listsUserAndUpdatedAppsWithTheirSplits() {
        add("com.google.android.youtube", "YouTube",
            ApplicationInfo.FLAG_SYSTEM or ApplicationInfo.FLAG_UPDATED_SYSTEM_APP,
            listOf("split_config.arm64_v8a.apk", "split_config.xxhdpi.apk"))
        add("app.revanced.android.gms", "GmsCore", 0)
        add("com.samsung.untouched", "Factory app", ApplicationInfo.FLAG_SYSTEM)

        val apps = PhoneApps.list(app)
        val names = apps.map { it.label }
        assertTrue("YouTube" in names && "GmsCore" in names)
        assertTrue("Factory app" !in names)
        val yt = apps.single { it.pkg == "com.google.android.youtube" }
        assertEquals(3, yt.files.size)
        assertEquals("base.apk", yt.files.first().name)
        assertTrue(yt.isBundle && yt.bytes == 3000L)
        assertTrue(!apps.single { it.label == "GmsCore" }.isBundle)
    }

    @Test
    fun findsWhichProcessorsAnAppIsBuiltFor() {
        val dir = File(app.cacheDir, "abi").apply { mkdirs() }
        val base = File(dir, "base.apk")
        java.util.zip.ZipOutputStream(base.outputStream()).use { z ->
            z.putNextEntry(java.util.zip.ZipEntry("classes.dex")); z.write(1); z.closeEntry()
        }
        val split = File(dir, "split_config.arm64_v8a.apk").apply { writeBytes(ByteArray(10)) }
        assertEquals(setOf("arm64-v8a"), PhoneApps.abisOf(listOf(base, split)))
        val fat = File(dir, "fat.apk")
        java.util.zip.ZipOutputStream(fat.outputStream()).use { z ->
            for (a in listOf("armeabi-v7a", "arm64-v8a")) { z.putNextEntry(java.util.zip.ZipEntry("lib/$a/libx.so")); z.write(1); z.closeEntry() }
        }
        assertEquals(setOf("armeabi-v7a", "arm64-v8a"), PhoneApps.abisOf(listOf(fat)))
        assertTrue(PhoneApps.abisOf(listOf(base)).isEmpty())
    }
}

class WatchLinkParseTest {
    @org.junit.Test
    fun readsTheWatchsAnnouncedAddress() {
        org.junit.Assert.assertEquals(Endpoint("192.168.1.20", 37123), WatchLink.parse("192.168.1.20:37123"))
        org.junit.Assert.assertEquals(Endpoint("10.0.0.5", 0), WatchLink.parse("10.0.0.5:0"))
        org.junit.Assert.assertNull(WatchLink.parse(":0"))
        org.junit.Assert.assertNull(WatchLink.parse("garbage"))
    }
}

@org.junit.runner.RunWith(org.robolectric.RobolectricTestRunner::class)
@org.robolectric.annotation.Config(sdk = [34])
class WatchSizeTest {
    @org.junit.Test
    fun readsWatchDensity() {
        val vm = MainViewModel(androidx.test.core.app.ApplicationProvider.getApplicationContext())
        org.junit.Assert.assertEquals(320 to 240, vm.parseDensity("Physical density: 320\nOverride density: 240\n"))
        org.junit.Assert.assertEquals(340 to null, vm.parseDensity("Physical density: 340"))
    }
}

class NetworkCheckTest {
    @org.junit.Test
    fun spotsAWatchOnAnotherWifi() {
        org.junit.Assert.assertTrue(WatchFinder.differentNetwork("10.0.0.191", listOf("192.168.68.52")))
        org.junit.Assert.assertFalse(WatchFinder.differentNetwork("192.168.68.75", listOf("192.168.68.52")))
        org.junit.Assert.assertFalse(WatchFinder.differentNetwork("10.0.0.191", listOf("10.0.0.12", "100.84.3.9")))
        org.junit.Assert.assertFalse(WatchFinder.differentNetwork("10.0.0.191", emptyList()))
    }
}
