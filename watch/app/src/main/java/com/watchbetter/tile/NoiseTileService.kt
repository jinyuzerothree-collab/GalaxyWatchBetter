package com.watchbetter.tile

import android.content.Context
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
import androidx.wear.protolayout.DimensionBuilders.weight
import androidx.wear.protolayout.DimensionBuilders.wrap
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.LayoutElementBuilders.Box
import androidx.wear.protolayout.LayoutElementBuilders.CONTENT_SCALE_MODE_FILL_BOUNDS
import androidx.wear.protolayout.LayoutElementBuilders.Column
import androidx.wear.protolayout.LayoutElementBuilders.FontStyle
import androidx.wear.protolayout.LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER
import androidx.wear.protolayout.LayoutElementBuilders.HORIZONTAL_ALIGN_START
import androidx.wear.protolayout.LayoutElementBuilders.Image
import androidx.wear.protolayout.LayoutElementBuilders.Row
import androidx.wear.protolayout.LayoutElementBuilders.Spacer
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.LayoutElementBuilders.VERTICAL_ALIGN_CENTER
import androidx.wear.protolayout.ModifiersBuilders.Background
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Corner
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ModifiersBuilders.Padding
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.watchbetter.R
import com.watchbetter.WatchBetterPrefs

/**
 * 兼容旧入口：2x1 半卡环境噪音快捷磁贴（选择器默认隐藏，直接使用三星健康 7.1.4 原生听力健康小组件）。
 */
class NoiseTileService : TileService() {

    companion object {
        private const val RESOURCES_VERSION = "wb_noise_2x1_v4"
        private const val RES_BG_BLUE = "wb_tile_2x1_bg_blue"
        private const val RES_ICON_NOISE = "wb_ic_noise_monitor"

        fun requestRefresh(context: Context) {
            runCatching {
                getUpdater(context.applicationContext).requestUpdate(NoiseTileService::class.java)
            }
        }
    }

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        val sp = WatchBetterPrefs.prefs(this)
        val ts = sp.getLong(WatchBetterPrefs.KEY_NOISE_LAST_TS, 0L)
        val db = sp.getFloat(WatchBetterPrefs.KEY_NOISE_LAST_DB, 0f)
        val subText = if (ts > 0L && db > 0f) "${db.toInt()} 分贝" else "实时监测"

        val click = launchNoiseAction()
        val root = Box.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
            .setModifiers(
                Modifiers.Builder()
                    .setClickable(click)
                    .setPadding(Padding.Builder().setStart(dp(4f)).setEnd(dp(4f)).setTop(dp(2f)).setBottom(dp(2f)).build())
                    .build()
            )
            .addContent(
                Box.Builder()
                    .setWidth(expand())
                    .setHeight(expand())
                    .addContent(
                        Image.Builder()
                            .setResourceId(RES_BG_BLUE)
                            .setWidth(expand())
                            .setHeight(expand())
                            .setContentScaleMode(CONTENT_SCALE_MODE_FILL_BOUNDS)
                            .build()
                    )
                    .addContent(
                        Row.Builder()
                            .setWidth(expand())
                            .setHeight(expand())
                            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                            .setModifiers(
                                Modifiers.Builder()
                                    .setPadding(Padding.Builder().setStart(dp(12f)).setEnd(dp(12f)).setTop(dp(6f)).setBottom(dp(6f)).build())
                                    .build()
                            )
                            .addContent(
                                Box.Builder()
                                    .setWidth(dp(34f))
                                    .setHeight(dp(34f))
                                    .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
                                    .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                                    .setModifiers(
                                        Modifiers.Builder()
                                            .setBackground(
                                                Background.Builder()
                                                    .setColor(argb(0x2AFFFFFF))
                                                    .setCorner(Corner.Builder().setRadius(dp(17f)).build())
                                                    .build()
                                            )
                                            .build()
                                    )
                                    .addContent(
                                        Image.Builder()
                                            .setResourceId(RES_ICON_NOISE)
                                            .setWidth(dp(20f))
                                            .setHeight(dp(20f))
                                            .build()
                                    )
                                    .build()
                            )
                            .addContent(Spacer.Builder().setWidth(dp(8f)).build())
                            .addContent(
                                Column.Builder()
                                    .setWidth(weight(1f))
                                    .setHeight(wrap())
                                    .setHorizontalAlignment(HORIZONTAL_ALIGN_START)
                                    .addContent(
                                        Text.Builder()
                                            .setText("环境噪音")
                                            .setMaxLines(1)
                                            .setFontStyle(FontStyle.Builder().setSize(sp(11.5f)).setColor(argb(0xFFB4D8F8.toInt())).build())
                                            .build()
                                    )
                                    .addContent(Spacer.Builder().setHeight(dp(2f)).build())
                                    .addContent(
                                        Text.Builder()
                                            .setText(subText)
                                            .setMaxLines(1)
                                            .setFontStyle(
                                                FontStyle.Builder()
                                                    .setSize(sp(14.5f))
                                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                                    .setColor(argb(0xFFFFFFFF.toInt()))
                                                    .build()
                                            )
                                            .build()
                                    )
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(15 * 60 * 1000L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(root))
            .build()

        return Futures.immediateFuture(tile)
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        return Futures.immediateFuture(
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .addIdToImageMapping(
                    RES_BG_BLUE,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.tile_2x1_bg_blue)
                                .build()
                        )
                        .build()
                )
                .addIdToImageMapping(
                    RES_ICON_NOISE,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_noise_monitor)
                                .build()
                        )
                        .build()
                )
                .build()
        )
    }

    private fun launchNoiseAction(): Clickable {
        val launch = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(TileLaunchTrampolineActivity::class.java.name)
                    .addKeyToExtraMapping(
                        TileLaunchTrampolineActivity.EXTRA_MODE,
                        ActionBuilders.AndroidStringExtra.Builder().setValue("noise").build()
                    )
                    .build()
            )
            .build()
        return Clickable.Builder()
            .setId("wb_tile_noise")
            .setOnClick(launch)
            .build()
    }
}
