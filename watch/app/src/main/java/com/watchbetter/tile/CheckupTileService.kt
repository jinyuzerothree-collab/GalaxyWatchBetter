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
import org.json.JSONArray
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * 表盘原生 `2x2` 大卡小组件：「全身体检」（归入「三星健康」分组，1:1 复刻原厂 `qf8.d()` + `rn0.java` 精确尺寸）：
 * - 按屏幕宽度精确匹配三星健康 7.1.4 `common_full_tile_width/height/radius`（40mm 上为 195.1×141.7dp, r=70.8dp 跑道形），与身体成分卡严格等大！
 * - 顶居中标题「全身体检」+ 上次测量日期
 * - 中部 2 行实时体征/档案摘要（18dp 半透圆槽 + 白粗主数值 + 三段式状态条）
 * - 底部居中三星原生半透暗胶囊按钮「测量」（92×26.7dp，#66000000，点按直入页内实时体检）
 */
class CheckupTileService : TileService() {

    companion object {
        private const val RESOURCES_VERSION = "wb_checkup_2x2_v7"
        private const val RES_BG_2X2 = "wb_tile_2x2_bg_checkup"
        private const val RES_ICON_BODY = "wb_ic_full_body_checkup"
        private const val RES_ICON_REPORT = "wb_ic_checkup_report"

        private const val COLOR_TEXT_WHITE = 0xFFFFFFFF.toInt()
        private const val COLOR_TEXT_MUTED = 0xFFDBDEEE.toInt() // 官方 common_tile_text_gray_color
        private const val COLOR_ICON_WELL = 0x44000000.toInt()
        private const val COLOR_MEASURE_BTN = 0x66000000.toInt()
        private const val COLOR_SEG_DIM = 0x55000000.toInt()
        private const val COLOR_SEG_GREEN = 0xFF26DF66.toInt()
        private const val COLOR_SEG_AMBER = 0xFFFF9028.toInt()
        private const val COLOR_SEG_LIME = 0xFFC8FE35.toInt()

        fun requestRefresh(context: Context) {
            runCatching {
                getUpdater(context.applicationContext).requestUpdate(CheckupTileService::class.java)
            }
        }
    }

    private data class TileMetricRow(
        val iconRes: String,
        val valueText: String,
        val activeSegIndex: Int // 0 = low, 1 = normal, 2 = high
    )

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        val sp = WatchBetterPrefs.prefs(this)
        val ts = sp.getLong(WatchBetterPrefs.KEY_RPT_TIME, 0L)
        val score = sp.getInt(WatchBetterPrefs.KEY_RPT_SCORE, -1)
        val metricsJson = sp.getString(WatchBetterPrefs.KEY_RPT_METRICS_JSON, "").orEmpty()

        // 1:1 对齐三星健康 7.1.4 qf8.d()：按真实屏幕 displayMetrics 查表，绝不受 Multi-Tile 槽位宽压缩
        val fullScreenW = (resources.displayMetrics.widthPixels / resources.displayMetrics.density).coerceAtLeast(198f)
        val s = (fullScreenW / 198f).coerceIn(0.95f, 1.30f)
        val cardW = when {
            fullScreenW >= 230f -> 224.55f
            fullScreenW >= 200f -> 194.81f
            else -> 190f
        }
        val cardH = when {
            fullScreenW >= 230f -> 163.09f
            fullScreenW >= 200f -> 141.50f
            else -> 138f
        }
        val cardR = cardH * 0.5f

        val dateLabel = if (ts > 0L) {
            SimpleDateFormat("M月d日", Locale.CHINA).format(Date(ts))
        } else {
            "佩戴后一键实测"
        }

        val (row1, row2) = extractTwoHighlightRows(metricsJson, score)
        val openClick = launchAction("checkup")
        val measureClick = launchAction("measure")

        val cardContent = Column.Builder()
            .setWidth(expand())
            .setHeight(expand())
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
            .setModifiers(
                Modifiers.Builder()
                    .setPadding(
                        Padding.Builder()
                            .setStart(dp(20f * s))
                            .setEnd(dp(20f * s))
                            .setTop(dp(9f * s))
                            .setBottom(dp(9f * s))
                            .build()
                    )
                    .build()
            )
            // 1) 顶部居中标题 + 日期（复刻 rn0.java 体脂 2x2 磁贴）
            .addContent(
                Text.Builder()
                    .setText("全身体检")
                    .setMaxLines(1)
                    .setFontStyle(
                        FontStyle.Builder()
                            .setSize(sp(13f))
                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                            .setColor(argb(COLOR_TEXT_WHITE))
                            .build()
                    )
                    .build()
            )
            .addContent(Spacer.Builder().setHeight(dp(1.5f * s)).build())
            .addContent(
                Text.Builder()
                    .setText(dateLabel)
                    .setMaxLines(1)
                    .setFontStyle(
                        FontStyle.Builder()
                            .setSize(sp(10.5f))
                            .setColor(argb(COLOR_TEXT_MUTED))
                            .build()
                    )
                    .build()
            )
            .addContent(Spacer.Builder().setHeight(dp(8f * s)).build())
            // 2) 中部两行核心摘要（图标圆槽 + 数值 + 三段式状态条）
            .addContent(buildMetricRowElement(row1, s))
            .addContent(Spacer.Builder().setHeight(dp(6.5f * s)).build())
            .addContent(buildMetricRowElement(row2, s))
            .addContent(Spacer.Builder().setHeight(dp(9f * s)).build())
            // 3) 底部居中三星原生半透暗胶囊按钮「测量」（90dp*s × 26dp*s）
            .addContent(
                Box.Builder()
                    .setWidth(dp(90f * s))
                    .setHeight(dp(26f * s))
                    .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                    .setModifiers(
                        Modifiers.Builder()
                            .setClickable(measureClick)
                            .setBackground(
                                Background.Builder()
                                    .setColor(argb(COLOR_MEASURE_BTN))
                                    .setCorner(Corner.Builder().setRadius(dp(13f * s)).build())
                                    .build()
                            )
                            .build()
                    )
                    .addContent(
                        Text.Builder()
                            .setText("测量")
                            .setMaxLines(1)
                            .setFontStyle(
                                FontStyle.Builder()
                                    .setSize(sp(12f))
                                    .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                    .setColor(argb(COLOR_TEXT_WHITE))
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            .build()

        // 严格对齐 qf8.d()：居中承载精确 cardW × cardH 跑道形卡片（无外缩 Padding），与官方身体成分 2x2 像素级等大！
        val cardBox = Box.Builder()
            .setWidth(dp(cardW))
            .setHeight(dp(cardH))
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
            .setModifiers(
                Modifiers.Builder()
                    .setClickable(openClick)
                    .setBackground(
                        Background.Builder()
                            .setCorner(Corner.Builder().setRadius(dp(cardR)).build())
                            .build()
                    )
                    .build()
            )
            .addContent(
                Image.Builder()
                    .setResourceId(RES_BG_2X2)
                    .setWidth(dp(cardW))
                    .setHeight(dp(cardH))
                    .setContentScaleMode(CONTENT_SCALE_MODE_FILL_BOUNDS)
                    .build()
            )
            .addContent(cardContent)
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(30 * 60 * 1000L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(cardBox))
            .build()

        return Futures.immediateFuture(tile)
    }

    private fun buildMetricRowElement(row: TileMetricRow, s: Float): Row {
        val segBuilder = Row.Builder()
            .setWidth(dp(62f * s))
            .setHeight(wrap())
            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)

        for (i in 0..2) {
            val segColor = if (i == row.activeSegIndex) {
                when (i) {
                    0 -> COLOR_SEG_LIME
                    1 -> COLOR_SEG_GREEN
                    else -> COLOR_SEG_AMBER
                }
            } else {
                COLOR_SEG_DIM
            }
            segBuilder.addContent(
                Box.Builder()
                    .setWidth(weight(1f))
                    .setHeight(dp(7f * s))
                    .setModifiers(
                        Modifiers.Builder()
                            .setBackground(
                                Background.Builder()
                                    .setColor(argb(segColor))
                                    .setCorner(Corner.Builder().setRadius(dp(3.5f * s)).build())
                                    .build()
                            )
                            .build()
                    )
                    .build()
            )
            if (i < 2) {
                segBuilder.addContent(Spacer.Builder().setWidth(dp(2.5f * s)).build())
            }
        }

        val well = 18f * s
        return Row.Builder()
            .setWidth(expand())
            .setHeight(wrap())
            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
            .addContent(
                Box.Builder()
                    .setWidth(dp(well))
                    .setHeight(dp(well))
                    .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
                    .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                    .setModifiers(
                        Modifiers.Builder()
                            .setBackground(
                                Background.Builder()
                                    .setColor(argb(COLOR_ICON_WELL))
                                    .setCorner(Corner.Builder().setRadius(dp(well * 0.5f)).build())
                                    .build()
                            )
                            .build()
                    )
                    .addContent(
                        Image.Builder()
                            .setResourceId(row.iconRes)
                            .setWidth(dp(11.5f * s))
                            .setHeight(dp(11.5f * s))
                            .build()
                    )
                    .build()
            )
            .addContent(Spacer.Builder().setWidth(dp(5f * s)).build())
            .addContent(
                Text.Builder()
                    .setText(row.valueText)
                    .setMaxLines(1)
                    .setModifiers(Modifiers.Builder().build())
                    .setFontStyle(
                        FontStyle.Builder()
                            .setSize(sp(11.5f))
                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                            .setColor(argb(COLOR_TEXT_WHITE))
                            .build()
                    )
                    .build()
            )
            .addContent(Spacer.Builder().setWidth(weight(1f)).build())
            .addContent(segBuilder.build())
            .build()
    }

    private fun extractTwoHighlightRows(metricsJson: String, score: Int): Pair<TileMetricRow, TileMetricRow> {
        var hrText = ""
        var hrSeg = 1
        var fatText = ""
        var fatSeg = 1
        var sleepText = ""
        var sleepSeg = 1
        var energyText = ""
        var energySeg = 1

        if (metricsJson.isNotBlank()) {
            runCatching {
                val arr = JSONArray(metricsJson)
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    val k = o.optString("key").lowercase()
                    val v = o.optString("value")
                    val st = o.optString("status", "normal")
                    val num = Regex("""\d+(\.\d+)?""").find(v)?.value?.toFloatOrNull()
                    when {
                        (k == "live_heart_rate" || k == "heart_rate") && hrText.isBlank() && num != null -> {
                            hrText = "${num.toInt()} bpm"
                            hrSeg = if (num < 52f) 0 else if (num > 100f) 2 else 1
                        }
                        k == "body_fat" && fatText.isBlank() && num != null -> {
                            fatText = "体脂 ${"%.1f".format(num)}%"
                            fatSeg = if (num < 12f) 0 else if (num > 25f) 2 else 1
                        }
                        (k == "sleep_score" || k == "sleep") && sleepText.isBlank() && num != null -> {
                            sleepText = if (k == "sleep_score") "睡眠 ${num.toInt()}分" else "睡眠 ${"%.1f".format(num)}h"
                            sleepSeg = if (st == "warn") 0 else 1
                        }
                        k == "energy_score" && energyText.isBlank() && num != null -> {
                            energyText = "能量 ${num.toInt()}分"
                            energySeg = if (num < 60f) 0 else 1
                        }
                    }
                }
            }
        }

        val first = when {
            hrText.isNotBlank() -> TileMetricRow(RES_ICON_BODY, hrText, hrSeg)
            fatText.isNotBlank() -> TileMetricRow(RES_ICON_BODY, fatText, fatSeg)
            else -> TileMetricRow(RES_ICON_BODY, "心率/体成分", 1)
        }
        val second = when {
            fatText.isNotBlank() && first.valueText != fatText -> TileMetricRow(RES_ICON_REPORT, fatText, fatSeg)
            sleepText.isNotBlank() -> TileMetricRow(RES_ICON_REPORT, sleepText, sleepSeg)
            energyText.isNotBlank() -> TileMetricRow(RES_ICON_REPORT, energyText, energySeg)
            score >= 0 -> TileMetricRow(RES_ICON_REPORT, "综合 ${score}分", if (score < 60) 0 else 1)
            else -> TileMetricRow(RES_ICON_REPORT, "睡眠/能量分", 1)
        }
        return first to second
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        return Futures.immediateFuture(
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                .addIdToImageMapping(
                    RES_BG_2X2,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.tile_2x2_bg_checkup)
                                .build()
                        )
                        .build()
                )
                .addIdToImageMapping(
                    RES_ICON_BODY,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_full_body_checkup)
                                .build()
                        )
                        .build()
                )
                .addIdToImageMapping(
                    RES_ICON_REPORT,
                    ResourceBuilders.ImageResource.Builder()
                        .setAndroidResourceByResId(
                            ResourceBuilders.AndroidImageResourceByResId.Builder()
                                .setResourceId(R.drawable.ic_checkup_report)
                                .build()
                        )
                        .build()
                )
                .build()
        )
    }

    private fun launchAction(mode: String): Clickable {
        val launch = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(TileLaunchTrampolineActivity::class.java.name)
                    .addKeyToExtraMapping(
                        TileLaunchTrampolineActivity.EXTRA_MODE,
                        ActionBuilders.AndroidStringExtra.Builder().setValue(mode).build()
                    )
                    .build()
            )
            .build()
        return Clickable.Builder()
            .setId("wb_tile_$mode")
            .setOnClick(launch)
            .build()
    }
}
