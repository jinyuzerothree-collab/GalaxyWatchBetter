package com.watchbetter.tile

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Color
import android.util.TypedValue
import androidx.wear.protolayout.ActionBuilders
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DimensionBuilders.dp
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.sp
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
import androidx.wear.protolayout.LayoutElementBuilders.Text
import androidx.wear.protolayout.LayoutElementBuilders.VERTICAL_ALIGN_BOTTOM
import androidx.wear.protolayout.LayoutElementBuilders.VERTICAL_ALIGN_CENTER
import androidx.wear.protolayout.ModifiersBuilders.Background
import androidx.wear.protolayout.ModifiersBuilders.Clickable
import androidx.wear.protolayout.ModifiersBuilders.Corner
import androidx.wear.protolayout.ModifiersBuilders.Modifiers
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture
import com.watchbetter.R
import com.watchbetter.WatchBetterPrefs
import java.nio.ByteBuffer

/**
 * 表盘原生 `2x1` 半卡小组件：「体检得分」（1:1 像素级复刻三星健康 7.1.4 `qf8.e()` + `w9f.java` + `acf.java` + `bra.java`）：
 * - 直接以精确尺寸的 `cardBox` 作为根元素（移除外层 expand 包装，彻底消除与官方能量得分卡的高度差！）
 * - 使用手表真实屏幕 `displayMetrics` 分档查表（values / values-w203dp / values-w234dp），不受 Multi-Tile 槽位宽干扰：
 *   Watch 7 40mm (`w203dp`) 严格锁定 `174.29×67.67dp`、`r=36.91dp`、圆槽 `41.01dp`、小人 `26.66dp`、
 *   左右边距 `12.3dp`、图文间距 `8.2dp`、标题数值行距 `2.05dp`、分隔符间距 `5.13dp`；
 * - 字号与原厂 `bra.o()`/`bra.p()` 完全一致：以 `13dp / 18dp / 12dp` 经 `TypedValue.deriveDimension(SP)` 转换，
 *   避免随系统字体缩放变形导致右侧行距失真；
 * - 主题底色与能量得分明显区分，动态小人采用温润柔和的低饱和自然色（柔和天青/薄荷青/暖杏米金/暖沙橘），
 *   彻底告别诡异高饱和粉色小人！
 */
class ReportTileService : TileService() {

    companion object {
        private const val RESOURCES_VERSION = "wb_score_2x1_v14"
        private const val RES_BG_EXCELLENT = "wb_tile_2x1_bg_excellent"
        private const val RES_BG_GOOD = "wb_tile_2x1_bg_good"
        private const val RES_BG_FAIR = "wb_tile_2x1_bg_fair"
        private const val RES_BG_ATTENTION = "wb_tile_2x1_bg_attention"
        private const val RES_BG_IDLE = "wb_tile_2x1_bg_idle"
        private const val RES_MASCOT_EXCELLENT = "wb_mascot_excellent"
        private const val RES_MASCOT_GOOD = "wb_mascot_good"
        private const val RES_MASCOT_FAIR = "wb_mascot_fair"
        private const val RES_MASCOT_ATTENTION = "wb_mascot_attention"
        private const val RES_MASCOT_IDLE = "wb_mascot_idle_checkup"

        private const val COLOR_ICON_WELL = 0x99000000.toInt() // 官方 es_half_tile_icon_area_background_color
        private const val COLOR_TEXT_WHITE = 0xFFFFFFFF.toInt()
        // 与三星能量得分原生色板 1:1 统一：优秀蓝 / 良好绿 / 一般暖琥珀 / 注意珊瑚橙
        private const val COLOR_TIER_EXCELLENT = 0xFF9AC9FF.toInt() // 晴空蓝 #4B9EFF 浅字
        private const val COLOR_TIER_GOOD = 0xFF9BF5D8.toInt()      // 清透绿 #34D399 浅字
        private const val COLOR_TIER_FAIR = 0xFFFFDF8A.toInt()      // 暖琥珀 #F4A900 浅字
        private const val COLOR_TIER_ATTENTION = 0xFFFFBFA6.toInt() // 珊瑚橙 #F26C36 浅字
        private const val COLOR_TIER_IDLE = 0xFFD0D4DC.toInt()

        fun requestRefresh(context: Context) {
            runCatching {
                getUpdater(context.applicationContext).requestUpdate(ReportTileService::class.java)
            }
        }
    }

    private data class HalfTileMetrics(
        val cardW: Float,
        val cardH: Float,
        val cardR: Float,
        val iconWell: Float,
        val mascotSize: Float,
        val edgeSpacer: Float,
        val iconTextGap: Float,
        val titleValueGap: Float,
        val sepMargin: Float
    )

    /** 1:1 对照三星健康 7.1.4 values / values-w203dp / values-w234dp 的精确原厂数值 */
    private fun resolveSamsungHalfTileMetrics(): HalfTileMetrics {
        val dm = resources.displayMetrics
        val fullScreenW = dm.widthPixels / dm.density
        return when {
            fullScreenW >= 230f -> HalfTileMetrics(
                cardW = 200.91f,
                cardH = 78.00f,
                cardR = 42.55f,
                iconWell = 47.27f,
                mascotSize = 30.73f,
                edgeSpacer = 14.18f,
                iconTextGap = 9.45f,
                titleValueGap = 2.36f,
                sepMargin = 5.91f
            )
            fullScreenW >= 200f -> HalfTileMetrics(
                cardW = 174.29f,
                cardH = 67.67f,
                cardR = 36.91f,
                iconWell = 41.01f,
                mascotSize = 26.66f,
                edgeSpacer = 12.30f,
                iconTextGap = 8.20f,
                titleValueGap = 2.05f,
                sepMargin = 5.13f
            )
            else -> HalfTileMetrics(
                cardW = 170.00f,
                cardH = 66.00f,
                cardR = 36.00f,
                iconWell = 40.00f,
                mascotSize = 26.00f,
                edgeSpacer = 12.00f,
                iconTextGap = 8.00f,
                titleValueGap = 2.00f,
                sepMargin = 5.00f
            )
        }
    }

    /** 1:1 复刻三星健康 `bra.o()`：以固定 dp 转 sp，防止不同 fontScale 下行高/间距漂移 */
    private fun fixedDpAsSp(dpSize: Float): Float {
        val dm = resources.displayMetrics
        val px = dpSize * dm.density
        return TypedValue.deriveDimension(TypedValue.COMPLEX_UNIT_SP, px, dm)
    }

    private fun hSpacer(widthDp: Float): Box = Box.Builder()
        .setWidth(dp(widthDp))
        .setHeight(expand())
        .build()

    private fun vSpacer(heightDp: Float): Box = Box.Builder()
        .setWidth(expand())
        .setHeight(dp(heightDp))
        .build()

    override fun onTileRequest(
        requestParams: RequestBuilders.TileRequest
    ): ListenableFuture<TileBuilders.Tile> {
        val spPrefs = WatchBetterPrefs.prefs(this)
        val rawScore = spPrefs.getInt(WatchBetterPrefs.KEY_RPT_SCORE, -1)
        val state = spPrefs.getString(WatchBetterPrefs.KEY_RPT_STATE, "idle").orEmpty()
        val isOfflineWaiting = state == "waiting_phone" || state == "cached"
        val score = if (isOfflineWaiting) -1 else rawScore

        val m = resolveSamsungHalfTileMetrics()
        val titleSp = fixedDpAsSp(13f)
        val scoreSp = fixedDpAsSp(18f)
        val tagSp = fixedDpAsSp(12f)

        val bgRes: String
        val mascotRes: String
        val tierWord: String
        val tierColor: Int
        when {
            score >= 85 -> {
                bgRes = RES_BG_EXCELLENT
                mascotRes = RES_MASCOT_EXCELLENT
                tierWord = "优秀"
                tierColor = COLOR_TIER_EXCELLENT
            }
            score >= 75 -> {
                bgRes = RES_BG_GOOD
                mascotRes = RES_MASCOT_GOOD
                tierWord = "良好"
                tierColor = COLOR_TIER_GOOD
            }
            score >= 60 -> {
                bgRes = RES_BG_FAIR
                mascotRes = RES_MASCOT_FAIR
                tierWord = "一般"
                tierColor = COLOR_TIER_FAIR
            }
            score >= 0 -> {
                bgRes = RES_BG_ATTENTION
                mascotRes = RES_MASCOT_ATTENTION
                tierWord = "注意"
                tierColor = COLOR_TIER_ATTENTION
            }
            else -> {
                bgRes = RES_BG_IDLE
                mascotRes = RES_MASCOT_IDLE
                tierWord = ""
                tierColor = COLOR_TIER_IDLE
            }
        }

        val valueLine: LayoutElementBuilders.LayoutElement = when {
            isOfflineWaiting -> Text.Builder()
                .setText("连接至您的手机。")
                .setMaxLines(1)
                .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
                .setFontStyle(
                    FontStyle.Builder()
                        .setPreferredFontFamilies("sec")
                        .setSize(sp(fixedDpAsSp(12.5f)))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                        .setColor(argb(0xFFB8C5E6.toInt()))
                        .build()
                )
                .build()

            state == "analyzing" -> Text.Builder()
                .setText("评分计算中…")
                .setMaxLines(1)
                .setFontStyle(
                    FontStyle.Builder()
                        .setPreferredFontFamilies("sec")
                        .setSize(sp(titleSp))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                        .setColor(argb(COLOR_TEXT_WHITE))
                        .build()
                )
                .build()

            score >= 0 -> Row.Builder()
                .setWidth(expand())
                .setHeight(wrap())
                .setVerticalAlignment(VERTICAL_ALIGN_BOTTOM)
                .addContent(
                    Text.Builder()
                        .setText(score.toString())
                        .setMaxLines(1)
                        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
                        .setFontStyle(
                            FontStyle.Builder()
                                .setPreferredFontFamilies("sec")
                                .setSize(sp(scoreSp))
                                .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                .setColor(argb(COLOR_TEXT_WHITE))
                                .build()
                        )
                        .build()
                )
                .addContent(hSpacer(m.sepMargin))
                .addContent(
                    Text.Builder()
                        .setText("|")
                        .setMaxLines(1)
                        .setFontStyle(
                            FontStyle.Builder()
                                .setPreferredFontFamilies("sec")
                                .setSize(sp(tagSp))
                                .setWeight(LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                                .setColor(argb(tierColor))
                                .build()
                        )
                        .build()
                )
                .addContent(hSpacer(m.sepMargin))
                .addContent(
                    Text.Builder()
                        .setText(tierWord)
                        .setMaxLines(1)
                        .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
                        .setFontStyle(
                            FontStyle.Builder()
                                .setPreferredFontFamilies("sec")
                                .setSize(sp(tagSp))
                                .setWeight(LayoutElementBuilders.FONT_WEIGHT_MEDIUM)
                                .setColor(argb(tierColor))
                                .build()
                        )
                        .build()
                )
                .build()

            else -> Text.Builder()
                .setText("连接至您的手机。")
                .setMaxLines(1)
                .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
                .setFontStyle(
                    FontStyle.Builder()
                        .setPreferredFontFamilies("sec")
                        .setSize(sp(fixedDpAsSp(12.5f)))
                        .setWeight(LayoutElementBuilders.FONT_WEIGHT_NORMAL)
                        .setColor(argb(0xFFB8C5E6.toInt()))
                        .build()
                )
                .build()
        }

        val click = launchReportAction()
        // 1:1 复刻 w9f.java + qf8.e()：cardBox 直接作为根元素，绝不外包多余 expand() 盒，与官方能量得分卡严丝合缝！
        val cardBox = Box.Builder()
            .setWidth(dp(m.cardW))
            .setHeight(dp(m.cardH))
            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
            .setModifiers(
                Modifiers.Builder()
                    .setClickable(click)
                    .setBackground(
                        Background.Builder()
                            .setCorner(Corner.Builder().setRadius(dp(m.cardR)).build())
                            .build()
                    )
                    .build()
            )
            .addContent(
                Image.Builder()
                    .setResourceId(bgRes)
                    .setWidth(dp(m.cardW))
                    .setHeight(dp(m.cardH))
                    .setContentScaleMode(CONTENT_SCALE_MODE_FILL_BOUNDS)
                    .build()
            )
            .addContent(
                Row.Builder()
                    .setWidth(expand())
                    .setHeight(expand())
                    .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                    .addContent(hSpacer(m.edgeSpacer))
                    // 左侧 41.01dp 半透黑圆容器 + 26.66dp 温和色动态萌宠 (1:1 对齐 w9f.java)
                    .addContent(
                        Box.Builder()
                            .setWidth(dp(m.iconWell))
                            .setHeight(dp(m.iconWell))
                            .setHorizontalAlignment(HORIZONTAL_ALIGN_CENTER)
                            .setVerticalAlignment(VERTICAL_ALIGN_CENTER)
                            .setModifiers(
                                Modifiers.Builder()
                                    .setBackground(
                                        Background.Builder()
                                            .setColor(argb(COLOR_ICON_WELL))
                                            .setCorner(Corner.Builder().setRadius(dp(m.iconWell * 0.5f)).build())
                                            .build()
                                    )
                                    .build()
                            )
                            .addContent(
                                Image.Builder()
                                    .setResourceId(mascotRes)
                                    .setWidth(dp(m.mascotSize))
                                    .setHeight(dp(m.mascotSize))
                                    .build()
                            )
                            .build()
                    )
                    .addContent(hSpacer(m.iconTextGap))
                    // 右侧整宽信息区：expand() 列宽 + 13dp 标题 + 2.05dp 原厂行距 + 18dp|12dp 数值行 (1:1 对齐 w9f.java)
                    .addContent(
                        Column.Builder()
                            .setWidth(expand())
                            .setHeight(wrap())
                            .setHorizontalAlignment(HORIZONTAL_ALIGN_START)
                            .addContent(
                                Text.Builder()
                                    .setText("体检得分")
                                    .setMaxLines(2)
                                    .setOverflow(LayoutElementBuilders.TEXT_OVERFLOW_ELLIPSIZE)
                                    .setFontStyle(
                                        FontStyle.Builder()
                                            .setPreferredFontFamilies("sec")
                                            .setSize(sp(titleSp))
                                            .setWeight(LayoutElementBuilders.FONT_WEIGHT_BOLD)
                                            .setColor(argb(COLOR_TEXT_WHITE))
                                            .build()
                                    )
                                    .build()
                            )
                            .addContent(vSpacer(if (score < 0 && state != "analyzing") 0f else m.titleValueGap))
                            .addContent(valueLine)
                            .build()
                    )
                    .addContent(hSpacer(m.edgeSpacer))
                    .build()
            )
            .build()

        val tile = TileBuilders.Tile.Builder()
            .setResourcesVersion(RESOURCES_VERSION)
            .setFreshnessIntervalMillis(30 * 60 * 1000L)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(cardBox))
            .build()

        return Futures.immediateFuture(tile)
    }

    /**
     * 将原厂能量得分萌宠调校为温润柔和的自然低饱和粉彩色（彻底避免高饱和诡异粉色/荧光色），
     * 同时完整保留眼睛深暗部与面部高光细节；异常时自动回退至全身体检图标。
     */
    private fun gentleMascotImg(
        resId: Int,
        targetHueDeg: Float,
        satScale: Float,
        maxSat: Float,
        valBoost: Float
    ): ResourceBuilders.ImageResource {
        val inline = runCatching {
            val opts = BitmapFactory.Options().apply { inPreferredConfig = Bitmap.Config.ARGB_8888 }
            val raw = BitmapFactory.decodeResource(resources, resId, opts) ?: return@runCatching null
            val size = 64
            val bmp = Bitmap.createScaledBitmap(raw, size, size, true)
            if (bmp !== raw) raw.recycle()
            val pixels = IntArray(size * size)
            bmp.getPixels(pixels, 0, size, 0, 0, size, size)
            val hsv = FloatArray(3)
            for (i in pixels.indices) {
                val c = pixels[i]
                val a = (c ushr 24) and 0xFF
                if (a < 8) continue
                Color.colorToHSV(c, hsv)
                // 仅迁移有彩度主体，保留黑眼珠与白色高光，控制饱和度柔和舒适不刺眼
                if (hsv[1] > 0.14f && hsv[2] > 0.16f) {
                    hsv[0] = targetHueDeg
                    hsv[1] = (hsv[1] * satScale).coerceIn(0.18f, maxSat)
                    hsv[2] = (hsv[2] * valBoost).coerceIn(0.32f, 1.0f)
                    pixels[i] = (a shl 24) or (Color.HSVToColor(hsv) and 0x00FFFFFF)
                }
            }
            bmp.setPixels(pixels, 0, size, 0, 0, size, size)
            val buf = ByteBuffer.allocate(bmp.byteCount)
            bmp.copyPixelsToBuffer(buf)
            bmp.recycle()
            ResourceBuilders.ImageResource.Builder()
                .setInlineResource(
                    ResourceBuilders.InlineImageResource.Builder()
                        .setData(buf.array())
                        .setWidthPx(size)
                        .setHeightPx(size)
                        .setFormat(ResourceBuilders.IMAGE_FORMAT_ARGB_8888)
                        .build()
                )
                .build()
        }.getOrNull()
        return inline ?: ResourceBuilders.ImageResource.Builder()
            .setAndroidResourceByResId(
                ResourceBuilders.AndroidImageResourceByResId.Builder()
                    .setResourceId(R.drawable.ic_full_body_checkup)
                    .build()
            )
            .build()
    }

    private fun whiteTintedIconImg(resId: Int): ResourceBuilders.ImageResource {
        val inline = runCatching {
            val dr = androidx.core.content.ContextCompat.getDrawable(this, resId)?.mutate()
                ?: return@runCatching null
            val size = 64
            val bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888)
            val canvas = android.graphics.Canvas(bmp)
            dr.setBounds(0, 0, size, size)
            dr.draw(canvas)
            // 仅将亮色主体染纯白，胸口深色心电折线（#0D261C）转为透明镂空，还原原厂精致负空间层次
            val pixels = IntArray(size * size)
            bmp.getPixels(pixels, 0, size, 0, 0, size, size)
            val hsv = FloatArray(3)
            for (i in pixels.indices) {
                val c = pixels[i]
                val a = (c ushr 24) and 0xFF
                if (a < 8) continue
                Color.colorToHSV(c, hsv)
                pixels[i] = if (hsv[2] <= 0.28f) 0 else ((a shl 24) or 0x00FFFFFF)
            }
            bmp.setPixels(pixels, 0, size, 0, 0, size, size)
            val buf = ByteBuffer.allocate(bmp.byteCount)
            bmp.copyPixelsToBuffer(buf)
            bmp.recycle()
            ResourceBuilders.ImageResource.Builder()
                .setInlineResource(
                    ResourceBuilders.InlineImageResource.Builder()
                        .setData(buf.array())
                        .setWidthPx(size)
                        .setHeightPx(size)
                        .setFormat(ResourceBuilders.IMAGE_FORMAT_ARGB_8888)
                        .build()
                )
                .build()
        }.getOrNull()
        return inline ?: ResourceBuilders.ImageResource.Builder()
            .setAndroidResourceByResId(
                ResourceBuilders.AndroidImageResourceByResId.Builder()
                    .setResourceId(resId)
                    .build()
            )
            .build()
    }

    private fun energyGradientBg(topColor: Int, botColor: Int): ResourceBuilders.ImageResource {
        val w = 220
        val h = 88
        val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val canvas = android.graphics.Canvas(bmp)
        val paint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            shader = android.graphics.LinearGradient(
                0f, 0f, w.toFloat(), h.toFloat(),
                topColor, botColor,
                android.graphics.Shader.TileMode.CLAMP
            )
        }
        canvas.drawRect(0f, 0f, w.toFloat(), h.toFloat(), paint)
        val buf = ByteBuffer.allocate(bmp.byteCount)
        bmp.copyPixelsToBuffer(buf)
        bmp.recycle()
        return ResourceBuilders.ImageResource.Builder()
            .setInlineResource(
                ResourceBuilders.InlineImageResource.Builder()
                    .setData(buf.array())
                    .setWidthPx(w)
                    .setHeightPx(h)
                    .setFormat(ResourceBuilders.IMAGE_FORMAT_ARGB_8888)
                    .build()
            )
            .build()
    }

    override fun onTileResourcesRequest(
        requestParams: RequestBuilders.ResourcesRequest
    ): ListenableFuture<ResourceBuilders.Resources> {
        fun resImg(resId: Int) = ResourceBuilders.ImageResource.Builder()
            .setAndroidResourceByResId(
                ResourceBuilders.AndroidImageResourceByResId.Builder()
                    .setResourceId(resId)
                    .build()
            )
            .build()

        return Futures.immediateFuture(
            ResourceBuilders.Resources.Builder()
                .setVersion(RESOURCES_VERSION)
                // 对齐三星能量得分原厂渐变底色：蓝 #4B9EFF / 绿 #34D399 / 暖琥珀 #F4A900 / 珊瑚橙 #F26C36 / 空闲炭灰
                .addIdToImageMapping(RES_BG_EXCELLENT, energyGradientBg(0xFF1F4C86.toInt(), 0xFF142D52.toInt()))
                .addIdToImageMapping(RES_BG_GOOD, energyGradientBg(0xFF175E49.toInt(), 0xFF0E3A2D.toInt()))
                .addIdToImageMapping(RES_BG_FAIR, energyGradientBg(0xFF6B4A08.toInt(), 0xFF3E2A06.toInt()))
                .addIdToImageMapping(RES_BG_ATTENTION, energyGradientBg(0xFF6E2E17.toInt(), 0xFF421A0E.toInt()))
                .addIdToImageMapping(RES_BG_IDLE, energyGradientBg(0xFF394261.toInt(), 0xFF29314A.toInt()))
                // 四档动态小人与能量得分色板统一：优秀蓝 212° / 良好绿 158° / 一般暖琥珀 40° / 注意珊瑚橙 16°
                .addIdToImageMapping(RES_MASCOT_EXCELLENT, gentleMascotImg(R.drawable.wb_mascot_excellent, 212f, 0.72f, 0.68f, 1.12f))
                .addIdToImageMapping(RES_MASCOT_GOOD, gentleMascotImg(R.drawable.wb_mascot_good, 158f, 0.70f, 0.65f, 1.10f))
                .addIdToImageMapping(RES_MASCOT_FAIR, gentleMascotImg(R.drawable.wb_mascot_fair, 40f, 0.85f, 0.82f, 1.14f))
                .addIdToImageMapping(RES_MASCOT_ATTENTION, gentleMascotImg(R.drawable.wb_mascot_attention, 16f, 0.80f, 0.78f, 1.10f))
                .addIdToImageMapping(RES_MASCOT_IDLE, whiteTintedIconImg(R.drawable.ic_full_body_checkup))
                .build()
        )
    }

    private fun launchReportAction(): Clickable {
        val launch = ActionBuilders.LaunchAction.Builder()
            .setAndroidActivity(
                ActionBuilders.AndroidActivity.Builder()
                    .setPackageName(packageName)
                    .setClassName(TileLaunchTrampolineActivity::class.java.name)
                    .addKeyToExtraMapping(
                        TileLaunchTrampolineActivity.EXTRA_MODE,
                        ActionBuilders.AndroidStringExtra.Builder().setValue("report").build()
                    )
                    .build()
            )
            .build()
        return Clickable.Builder()
            .setId("wb_tile_report")
            .setOnClick(launch)
            .build()
    }
}
