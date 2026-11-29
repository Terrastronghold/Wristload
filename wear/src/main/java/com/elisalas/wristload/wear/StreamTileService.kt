package com.elisalas.wristload.wear

import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ModifiersBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** A one-tap tile: a big round "Stream PC" button that opens [StreamActivity]. */
class StreamTileService : TileService() {

    public override fun onTileRequest(req: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        Futures.immediateFuture(buildTile(this))

    public override fun onTileResourcesRequest(req: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(RES_VERSION).build())

    companion object {
        const val RES_VERSION = "1"

        fun buildTile(context: android.content.Context): TileBuilders.Tile {
        val packageName = context.packageName
        val launch = ModifiersBuilders.Clickable.Builder()
            .setId("stream")
            .setOnClick(
                ActionBuilders.LaunchAction.Builder()
                    .setAndroidActivity(
                        ActionBuilders.AndroidActivity.Builder()
                            .setPackageName(packageName)
                            .setClassName(StreamActivity::class.java.name)
                            .build()
                    ).build()
            ).build()

        val button = LayoutElementBuilders.Box.Builder()
            .setWidth(dp(120f)).setHeight(dp(120f))
            .setModifiers(
                ModifiersBuilders.Modifiers.Builder()
                    .setClickable(launch)
                    .setBackground(
                        ModifiersBuilders.Background.Builder()
                            .setColor(argb(0xFF1565C0.toInt()))
                            .setCorner(ModifiersBuilders.Corner.Builder().setRadius(dp(60f)).build())
                            .build()
                    ).build()
            )
            .addContent(
                LayoutElementBuilders.Column.Builder()
                    .addContent(Text.Builder(context, "▶").setTypography(Typography.TYPOGRAPHY_DISPLAY3).setColor(argb(0xFFFFFFFF.toInt())).build())
                    .addContent(Text.Builder(context, "Stream PC").setTypography(Typography.TYPOGRAPHY_BUTTON).setColor(argb(0xFFFFFFFF.toInt())).build())
                    .build()
            )
            .build()

        val root = LayoutElementBuilders.Box.Builder()
            .setWidth(androidx.wear.protolayout.DimensionBuilders.expand())
            .setHeight(androidx.wear.protolayout.DimensionBuilders.expand())
            .addContent(button)
            .build()

        return TileBuilders.Tile.Builder()
            .setResourcesVersion(RES_VERSION)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
            .build()
        }
    }
}
