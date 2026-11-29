package com.elisalas.wristload.wear

import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.tiles.RequestBuilders
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [34])
class TileTest {
    @Test
    fun tileBuildsAndLaunchesStreamActivity() {
        val ctx = androidx.test.core.app.ApplicationProvider.getApplicationContext<android.app.Application>()
        val tile = StreamTileService.buildTile(ctx)
        assertEquals("1", tile.resourcesVersion)
        val root = tile.tileTimeline!!.timelineEntries.single().layout!!.root as androidx.wear.protolayout.LayoutElementBuilders.Box
        val button = root.contents.single() as androidx.wear.protolayout.LayoutElementBuilders.Box
        val action = button.modifiers!!.clickable!!.onClick as androidx.wear.protolayout.ActionBuilders.LaunchAction
        assertEquals(StreamActivity::class.java.name, action.androidActivity!!.className)
        assertEquals(ctx.packageName, action.androidActivity!!.packageName)
    }
}
