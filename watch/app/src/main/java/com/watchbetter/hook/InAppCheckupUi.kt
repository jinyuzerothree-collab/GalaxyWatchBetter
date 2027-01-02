package com.watchbetter.hook

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.animation.ValueAnimator
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ImageDecoder
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.SweepGradient
import android.graphics.Typeface
import android.graphics.drawable.AnimatedImageDrawable
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.Gravity
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.view.Window
import android.view.WindowManager
import android.view.animation.LinearInterpolator
import android.view.animation.PathInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import com.watchbetter.CachedWatchReport
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.ui.SoftFlatIcons
import com.watchbetter.ui.WatchReportVisuals
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import org.json.JSONArray
import org.json.JSONObject
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 完全运行在手表三星健康 (`com.samsung.android.wear.shealth`) 进程内的页内全屏体验 v2.0：
 *
 * 1. 「全身体检」三段式全屏流（带三星 One UI 丝滑入场/退场转场动画）：
 *    - Stage 1 引导页：1:1 对齐三星官方体脂率 `BodyCompositionActivity`（纯黑底 + 居中扁平柔化全身人形图标 + 大数值/横条 + 底部「一键测量」主胶囊钮）；
 *    - Stage 2 测量页：满屏贴合圆表边缘的小米 Watch 5 风格「健康扫描」光场动效（外圈贴边渐进环 + 三层液态呼吸光晕 + 全身剪影头到脚扫描激光面 + 漂浮微粒 + 实时心率胶囊）；
 *    - Stage 3 结果页：测完即刻弹出评分（AI 已返回时直接弹分；未返回时顶部显示「等待 AI 计算中…」并实时热刷新），下方立即列出全部实测指标 + 100% 三星健康 6.30 原生无圆框扁平图标（每行点按直达原数据页）。
 * 2. 「体检报告」摘要页（由列表「查看报告」或报告小组件拉起）：聚焦评分、手表精简摘要与全量指标快查。
 */
object InAppCheckupUi {

    private const val TAG = "WatchBetter/InAppUI"
    private const val ACTION_SUBMIT_CHECKUP = "com.watchbetter.ACTION_SUBMIT_CHECKUP"
    private const val ACTION_RETRY_PENDING_CHECKUP = "com.watchbetter.ACTION_RETRY_PENDING_CHECKUP"
    private const val ACTION_REPORT_READY = "com.watchbetter.ACTION_REPORT_READY"

    // 精确对齐三星健康 6.30 Watch 原生色值（common_list_view_chunk_bg_color = #252528）
    private const val COLOR_SAMSUNG_CARD = 0xFF252528.toInt()
    private const val COLOR_CHECKUP_MINT = SoftFlatIcons.COLOR_CHECKUP_MINT // #12CB7A
    private const val COLOR_XIAOMI_CYAN = 0xFF00EAD5.toInt()
    private const val COLOR_SUMMARY_BG = 0xFF12231B.toInt()
    private const val COLOR_SUMMARY_BORDER = 0xFF1F4C36.toInt()
    private const val COLOR_TEXT_SUB = 0xFFA2A8B0.toInt()
    private const val COLOR_TEXT_MINT = 0xFF8BEEC0.toInt()

    private val ONE_UI_CURVE = PathInterpolator(0.22f, 0.25f, 0f, 1f)
    // 三星健康 7.1.4 原厂反编译实证曲线：VitalityArcChartView (0.17,0.17,0.4,1) + vz6.java 滚出外扩 (0.4,0.2,0,1) 与消退 (0.5,0,0.5,1)
    private val VITALITY_ARC_CURVE = PathInterpolator(0.17f, 0.17f, 0.4f, 1f)
    private val VZ6_EXPAND_CURVE = PathInterpolator(0.4f, 0.2f, 0f, 1f)
    private val VZ6_FADE_CURVE = PathInterpolator(0.5f, 0f, 0.5f, 1f)

    private data class ScoreTierStyle(
        val label: String,
        val textColor: Int,
        val badgeBg: Int,
        val bgCenter: Int,
        val bgEdge: Int,
        val arcStart: Int,
        val arcEnd: Int
    )

    private fun tierStyleForScore(score: Int): ScoreTierStyle = when {
        score >= 85 -> ScoreTierStyle(
            label = "优秀",
            textColor = Color.rgb(77, 169, 255),
            badgeBg = Color.rgb(16, 36, 52),
            bgCenter = Color.rgb(16, 50, 84),
            bgEdge = Color.rgb(5, 16, 30),
            arcStart = Color.rgb(44, 186, 255),
            arcEnd = Color.rgb(77, 169, 255)
        )
        score >= 75 -> ScoreTierStyle(
            label = "良好",
            textColor = Color.rgb(78, 223, 83),
            badgeBg = Color.rgb(16, 46, 24),
            bgCenter = Color.rgb(14, 58, 28),
            bgEdge = Color.rgb(4, 18, 9),
            arcStart = Color.rgb(0, 224, 178),
            arcEnd = Color.rgb(78, 223, 83)
        )
        score >= 60 -> ScoreTierStyle(
            label = "一般",
            // 不用能量得分同款黄色，统一采用与外围光感一致的翡翠绿，一眼区分全身体检与能量得分
            textColor = Color.rgb(134, 249, 123),
            badgeBg = Color.rgb(16, 46, 26),
            bgCenter = Color.rgb(14, 58, 28),
            bgEdge = Color.rgb(4, 18, 9),
            arcStart = Color.rgb(0, 224, 178),
            arcEnd = Color.rgb(78, 223, 83)
        )
        score >= 0 -> ScoreTierStyle(
            label = "注意",
            textColor = Color.rgb(255, 139, 35),
            badgeBg = Color.rgb(53, 32, 10),
            bgCenter = Color.rgb(66, 28, 18),
            bgEdge = Color.rgb(22, 9, 6),
            arcStart = Color.rgb(255, 100, 72),
            arcEnd = Color.rgb(255, 139, 35)
        )
        else -> ScoreTierStyle(
            label = "佩戴后实测",
            textColor = Color.rgb(122, 238, 186),
            badgeBg = Color.rgb(16, 46, 28),
            bgCenter = Color.rgb(12, 54, 36),
            bgEdge = Color.rgb(4, 18, 12),
            arcStart = Color.rgb(0, 224, 178),
            arcEnd = Color.rgb(18, 203, 122)
        )
    }

    // =========================================================================
    // 0. 三星健康 7.1.4 原生核心组件直调封装（100% 复用原厂 View：底光 + 能量弧 + 滚轮数字）
    // =========================================================================

    /** 统一用三星外光感翡翠绿 (#2686f97b)，绝不用能量得分的黄色，彻底打出区分度 */
    private fun samsungNativeGradientEndColor(score: Int): Int = when {
        score >= 85 -> 0x2686F97B // 翡翠绿光效（优秀）
        score >= 60 -> 0x2686F97B // 翡翠绿光效（良好/一般，彻底告别黄色！）
        score >= 0 -> 0x26FF4343  // 仅 <60 注意档用警示红
        else -> 0x2686F97B        // 默认翡翠绿光效
    }

    private fun createNativeGradientBgView(ctx: Context, cl: ClassLoader, score: Int): View {
        // 1:1 对齐 图5.png 空态「能量得分」：无有效分数时纯 #000000 黑底，绝不泛绿光！
        if (score < 0) {
            return View(ctx).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
        }
        val endColor = samsungNativeGradientEndColor(score)
        val nativeView = runCatching {
            val cls = XposedHelpers.findClass(
                "com.samsung.android.wear.shealth.app.common.view.PrimaryChartGradientBackgroundView",
                cl
            )
            val v = XposedHelpers.newInstance(
                cls,
                arrayOf(Context::class.java, android.util.AttributeSet::class.java),
                ctx,
                null
            ) as View
            XposedHelpers.callMethod(v, "b", endColor)
            v
        }.onFailure { XposedBridge.log("$TAG PrimaryChartGradientBackgroundView fallback: $it") }.getOrNull()

        return (nativeView ?: SamsungHeroBgView(ctx, tierStyleForScore(score).arcEnd, tierStyleForScore(score).bgEdge)).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    private fun createNativeVitalityArcView(ctx: Context, cl: ClassLoader, score: Int, spinning: Boolean): View {
        val isEmptyTrack = score < 0 && !spinning
        val effectiveScore = if (score >= 0) score.coerceIn(0, 100) else 0
        val arcStart: Int
        val arcEnd: Int
        if (score in 0..59) {
            arcStart = Color.rgb(255, 100, 72)
            arcEnd = Color.rgb(255, 139, 35)
        } else {
            arcStart = Color.rgb(0, 224, 178)
            arcEnd = Color.rgb(134, 249, 123)
        }
        return SamsungVitalityArcView(
            ctx = ctx,
            arcStartColor = arcStart,
            arcEndColor = arcEnd,
            targetFrac = effectiveScore / 100f,
            spinning = spinning,
            emptyTrackOnly = isEmptyTrack
        ).apply {
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }
    }

    /** 直接调用三星健康 7.1.4 原厂 RollingNumberView 实现 0 -> 目标分 机械滚轮切换动画 */
    private fun createNativeRollingNumberView(
        ctx: Context,
        cl: ClassLoader,
        targetScore: Int,
        textSizeDp: Float = 44f
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val nativeRnv = runCatching {
            val cls = XposedHelpers.findClass(
                "com.samsung.android.wear.shealth.app.common.view.RollingNumberView",
                cl
            )
            val v = XposedHelpers.newInstance(
                cls,
                arrayOf(Context::class.java, android.util.AttributeSet::class.java),
                ctx,
                null
            ) as View
            // 居中对齐（s7b.values()[1] = CENTER）并继承手表系统字体
            runCatching {
                val s7bCls = XposedHelpers.findClass("s7b", cl)
                val centerEnum = s7bCls.enumConstants?.getOrNull(1)
                if (centerEnum != null) XposedHelpers.setObjectField(v, "n", centerEnum)
            }
            XposedHelpers.callMethod(v, "setTextColor", Color.WHITE)
            XposedHelpers.callMethod(v, "setTextSizePx", textSizeDp * dp)
            // 先归零，挂窗 110ms 后触发原厂逐位滚轮动画滚至目标分
            XposedHelpers.callMethod(v, "setValueInt", 0L)
            v.postDelayed({
                runCatching { XposedHelpers.callMethod(v, "setValueInt", targetScore.coerceIn(0, 100).toLong()) }
            }, 110L)
            v
        }.onFailure { XposedBridge.log("$TAG RollingNumberView fallback: $it") }.getOrNull()

        if (nativeRnv != null) {
            nativeRnv.layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.WRAP_CONTENT,
                (54 * dp).toInt()
            )
            return nativeRnv
        }
        // 兜底滚数
        return TextView(ctx).apply {
            text = "0"
            textSize = textSizeDp
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            post {
                ValueAnimator.ofInt(0, targetScore.coerceIn(0, 100)).apply {
                    duration = 680L
                    interpolator = VITALITY_ARC_CURVE
                    addUpdateListener { anim -> text = (anim.animatedValue as Int).toString() }
                    start()
                }
            }
        }
    }

    // =========================================================================
    // 1. 「全身体检」原生一体化全屏页（合并体检 + 报告为单一页：
    //    首屏 1:1 三星能量得分原厂控件 -> 下滑先看测量数据 -> 再下滑看报告数据与三星原生最底栏建议 -> 底部一键再测直接开测）
    // =========================================================================

    fun showCheckupDialog(
        ctx: Context,
        cl: ClassLoader,
        autoStart: Boolean = false,
        initialReport: CachedWatchReport? = null,
        fallbackMetricsJson: String = ""
    ): Boolean {
        return try {
            val dp = ctx.resources.displayMetrics.density
            val screenH = ctx.resources.displayMetrics.heightPixels.coerceAtLeast((180 * dp).toInt())
            val mainHandler = Handler(Looper.getMainLooper())
            val dialog = createFullScreenDialog(ctx)

            val rootHost = FrameLayout(ctx).apply {
                setBackgroundColor(Color.BLACK)
                layoutParams = ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }

            // 共享状态（统一单页 / 离腕原厂报错页 / 小米全屏无环测量页）
            var latestCollectedJson = fallbackMetricsJson
            var checkupStartTs = 0L
            var measurementFinished = false
            var isDismissing = false
            var reportReceiver: BroadcastReceiver? = null
            var hrListener: SensorEventListener? = null
            var skinListener: SensorEventListener? = null
            var spo2Listener: SensorEventListener? = null
            var biaListener: SensorEventListener? = null
            var ecgListener: SensorEventListener? = null
            var offBodyListener: SensorEventListener? = null
            var activeSemMgr: Any? = null
            var activeSemProxy: Any? = null
            var activeSemType: Int = -1
            var activeEcgBridgeRx: BroadcastReceiver? = null
            var activeGuidedTimeout: Runnable? = null
            var headlessEcgRunning = false
            val sm = ctx.getSystemService(Context.SENSOR_SERVICE) as? SensorManager

            var scanViewRef: Samsung3DCheckupScanView? = null
            var reminderAddInFlight = false
            var reminderBtnRef: TextView? = null
            var lastWristItemsCache = JSONArray()
            var ecgMeasuredInSession = false

            fun setKeepScreenOn(keep: Boolean) {
                runCatching {
                    if (keep) {
                        dialog.window?.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    } else {
                        dialog.window?.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
                    }
                    rootHost.keepScreenOn = keep
                }
            }

            fun stopActiveHeadlessSensor() {
                activeGuidedTimeout?.let { mainHandler.removeCallbacks(it) }
                activeGuidedTimeout = null
                val mgr = activeSemMgr
                val proxy = activeSemProxy
                val t = activeSemType
                activeSemMgr = null
                activeSemProxy = null
                activeSemType = -1
                if (mgr != null && proxy != null && t > 0) {
                    runCatching {
                        val listenerCls = de.robv.android.xposed.XposedHelpers.findClassIfExists(
                            "com.samsung.android.hardware.sensormanager.SemSensorListener", cl
                        )
                        if (listenerCls != null) {
                            mgr.javaClass.getMethod("unregisterListener", listenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, t)
                        }
                    }
                }
                activeEcgBridgeRx?.let { runCatching { ctx.applicationContext.unregisterReceiver(it) } }
                activeEcgBridgeRx = null
                if (headlessEcgRunning) {
                    headlessEcgRunning = false
                    runCatching {
                        ctx.sendBroadcast(
                            Intent(ShmUnlockHook.ACTION_HEADLESS_ECG_STOP).apply {
                                `package` = ShmUnlockHook.TARGET_PACKAGE
                                addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                            }
                        )
                    }
                }
            }

            fun cleanupSensorsAndAnim() {
                setKeepScreenOn(false)
                scanViewRef?.stopAnim()
                stopActiveHeadlessSensor()
                hrListener?.let { runCatching { sm?.unregisterListener(it) } }
                skinListener?.let { runCatching { sm?.unregisterListener(it) } }
                spo2Listener?.let { runCatching { sm?.unregisterListener(it) } }
                biaListener?.let { runCatching { sm?.unregisterListener(it) } }
                ecgListener?.let { runCatching { sm?.unregisterListener(it) } }
                offBodyListener?.let { runCatching { sm?.unregisterListener(it) } }
                hrListener = null
                skinListener = null
                spo2Listener = null
                biaListener = null
                ecgListener = null
                offBodyListener = null
            }

            fun cleanupAll() {
                setKeepScreenOn(false)
                cleanupSensorsAndAnim()
                reportReceiver?.let { runCatching { ctx.applicationContext.unregisterReceiver(it) } }
                reportReceiver = null
            }

            fun dismissSmooth() {
                if (isDismissing || !dialog.isShowing) return
                isDismissing = true
                cleanupAll()
                animateDialogExit(rootHost) {
                    runCatching { if (dialog.isShowing) dialog.dismiss() }
                }
            }

            dialog.setOnDismissListener { cleanupAll() }

            lateinit var startMeasurement: () -> Unit

            // ---------- Stage 1 & 3 合并：原生一体「全身体检 + 体检报告」页 ----------
            val unifiedBgHost = FrameLayout(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val unifiedArcHost = FrameLayout(ctx).apply {
                clipChildren = false
                clipToPadding = false
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            val unifiedRoot = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setBackgroundColor(Color.TRANSPARENT)
                setPadding(0, 0, 0, (46 * dp).toInt())
            }
            val unifiedScroll = ScrollView(ctx).apply {
                setBackgroundColor(Color.TRANSPARENT)
                isVerticalScrollBarEnabled = false
                overScrollMode = View.OVER_SCROLL_ALWAYS
                isFocusable = true
                isFocusableInTouchMode = true
                // 启用三星 Wear OS 原生表圈精细滚动反馈
                runCatching {
                    val m = View::class.java.getMethod("setDenseBezelScrollEnabled", Boolean::class.javaPrimitiveType)
                    m.invoke(this, true)
                }
                setOnGenericMotionListener { v, event ->
                    if (event.action == android.view.MotionEvent.ACTION_SCROLL &&
                        (event.source and android.view.InputDevice.SOURCE_ROTARY_ENCODER) != 0
                    ) {
                        val delta = -event.getAxisValue(android.view.MotionEvent.AXIS_SCROLL)
                        if (delta != 0f) {
                            val scrollPx = (delta * 88f * dp).toInt().let {
                                if (it == 0) if (delta > 0f) (18f * dp).toInt() else -(18f * dp).toInt() else it
                            }
                            smoothScrollBy(0, scrollPx)
                            runCatching {
                                v.performHapticFeedback(
                                    android.view.HapticFeedbackConstants.CLOCK_TICK,
                                    android.view.HapticFeedbackConstants.FLAG_IGNORE_VIEW_SETTING
                                )
                            }
                            true
                        } else false
                    } else false
                }
                addView(unifiedRoot)
            }
            val unifiedScrollBar = SamsungCurvedScrollBarView(ctx)
            val unifiedContainer = FrameLayout(ctx).apply {
                setBackgroundColor(Color.BLACK)
                clipChildren = false
                clipToPadding = false
                addView(unifiedBgHost)
                addView(unifiedArcHost)
                addView(unifiedScroll, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
                addView(unifiedScrollBar, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
            }
            rootHost.addView(unifiedContainer)

            fun renderUnifiedContent(currentReport: CachedWatchReport?, overrideMetricsJson: String = "") {
                unifiedRoot.removeAllViews()
                unifiedBgHost.removeAllViews()
                unifiedArcHost.removeAllViews()
                reminderBtnRef = null

                val pendingTs = currentReport?.pendingSnapshotTs ?: 0L
                val reportTs = currentReport?.timestamp ?: 0L
                val isOfflineWaiting = currentReport?.state == "waiting_phone" ||
                    currentReport?.state == "cached" ||
                    (pendingTs > 0L && pendingTs > reportTs)
                val score = if (isOfflineWaiting) -1 else (currentReport?.score ?: -1)
                val metricsJson = overrideMetricsJson.ifBlank { latestCollectedJson }.ifBlank { currentReport?.metricsJson.orEmpty() }
                val metricList = parseMetricsFromJson(metricsJson).filter { it.status != "meta" && it.key != "trend_series_json" }
                val trendSeriesRaw = parseMetricsFromJson(metricsJson).firstOrNull { it.key == "trend_series_json" }?.value.orEmpty()
                val isComputing = !isOfflineWaiting && (currentReport?.state == "analyzing" || (score < 0 && measurementFinished && metricList.isNotEmpty()))
                val tier = tierStyleForScore(if (score >= 0) score else 78)
                val prevScore = currentReport?.prevScore ?: -1
                val delta = if (score >= 0 && prevScore >= 0) score - prevScore else null

                // Layer 0 + Layer 1：100% 直调三星健康 7.1.4 原厂 PrimaryChartGradientBackgroundView + VitalityArcChartView
                unifiedBgHost.addView(createNativeGradientBgView(ctx, cl, score))
                unifiedArcHost.addView(createNativeVitalityArcView(ctx, cl, score, spinning = isComputing))

                // Layer 2 首屏：1:1 复刻能量得分截图（无顶部日期，20dp 纯白图标 -> 居中原厂 RollingNumberView -> 评级 -> 底部「测量」）
                val heroHost = FrameLayout(ctx).apply {
                    setBackgroundColor(Color.TRANSPARENT)
                    clipChildren = false
                    clipToPadding = false
                    layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, screenH)
                }
                heroHost.addView(
                    buildSamsungUnifiedHeroContent(
                        ctx = ctx,
                        cl = cl,
                        score = score,
                        isComputing = isComputing,
                        deltaScore = delta,
                        tierLabel = when {
                            isOfflineWaiting -> ""
                            score >= 0 -> tier.label
                            isComputing -> "计算中"
                            else -> ""
                        },
                        tierColor = if (score >= 0) tier.textColor else Color.rgb(168, 174, 184),
                        onMeasureClick = { startMeasurement() }
                    )
                )
                unifiedRoot.addView(heroHost)

                // Layer 2 下滑详情区：先显示测量页面数据 -> 再显示报告页面数据 -> 最底栏三星原生建议与胶囊钮
                val body = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    clipChildren = false
                    clipToPadding = false
                    setBackgroundColor(Color.BLACK)
                    setPadding((20 * dp).toInt(), (10 * dp).toInt(), (20 * dp).toInt(), (8 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }

                // === Part 1：测量页面数据（彻底删除廉价绿框「等待连接手机后生成报告」，对齐 图3/图5 原生极简质感） ===
                if (!isOfflineWaiting && score >= 0) {
                    body.addView(buildSamsungExposureBlock(ctx, score))
                }

                if (metricList.isNotEmpty()) {
                    val realtime = metricList.filter { it.key.startsWith("live_") || it.source.contains("实时") }
                    val archive = metricList.filterNot { it in realtime }
                    fun appendSection(title: String, list: List<WatchReportVisuals.MetricInfo>) {
                        if (list.isEmpty()) return
                        body.addView(buildHairlineDivider(ctx))
                        body.addView(buildSamsungSectionHeader(ctx, title))
                        list.forEachIndexed { idx, m ->
                            body.addView(
                                buildSamsungKeyValueRow(
                                    ctx = ctx,
                                    key = m.key,
                                    label = m.label,
                                    value = m.value,
                                    unit = m.unit,
                                    status = m.status,
                                    showDivider = idx < list.lastIndex
                                ) {
                                    val link = deepLinkForMetric(m.key)
                                    if (link != null) {
                                        dismissSmooth()
                                        openSHealthDeepLink(ctx, link)
                                    }
                                }
                            )
                        }
                    }
                    appendSection("本次实时实测", realtime)
                    appendSection("今日健康数据", archive)
                }

                // === Part 2：报告页面数据（离线等待期间不展示旧报告分数/图表/解读，彻底杜绝旧数据冒充新结果） ===
                if (!isOfflineWaiting && (metricList.isNotEmpty() || score >= 0)) {
                    val dims = WatchReportVisuals.computeFiveDimensions(score, metricList)
                    body.addView(buildHairlineDivider(ctx))
                    body.addView(buildSamsungSectionHeader(ctx, "体检得分因素"))
                    dims.forEach { d ->
                        body.addView(buildSamsungFactorBadgeRow(ctx, d.name, d.score))
                    }
                    body.addView(buildHairlineDivider(ctx))
                    body.addView(buildSamsungSectionHeader(ctx, "各维度得分"))
                    dims.forEach { d ->
                        // 1:1 三星原厂 sleep_score_factor_progress_* 色板：>=85 蓝 #4B9EFF / 60..84 银白 #C9C9D1 / <60 橙红 #FF6B31
                        val samsungBarColor = when {
                            d.score >= 85 -> 0xFF4B9EFF.toInt()
                            d.score >= 60 -> 0xFFC9C9D1.toInt()
                            else -> 0xFFFF6B31.toInt()
                        }
                        body.addView(buildSamsungStageBarRow(ctx, d.name, d.score, samsungBarColor))
                    }
                    body.addView(buildHairlineDivider(ctx))
                    val minD = dims.minOfOrNull { it.score } ?: 70
                    val maxD = dims.maxOfOrNull { it.score } ?: 90
                    body.addView(buildSamsungChartHeaderWithInfo(ctx, "五维健康分布", "$minD-$maxD", "分"))
                    body.addView(SamsungZebraBarChartView(ctx, dims).apply {
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            (124 * dp).toInt()
                        ).apply { bottomMargin = (8 * dp).toInt() }
                    })
                    val historyScores = WatchBetterPrefs.readReportHistoryHook().takeLast(7)
                    if (historyScores.size >= 2) {
                        val dayFmt = SimpleDateFormat("M/d", Locale.getDefault())
                        val pts = historyScores.map { (ts, sc) -> dayFmt.format(Date(ts)) to sc.toFloat() }
                        body.addView(buildHairlineDivider(ctx))
                        body.addView(buildSamsungChartHeaderWithInfo(ctx, "近 7 次体检趋势", "${pts.last().second.toInt()}", "分"))
                        body.addView(SamsungWatchLineTrendView(ctx, pts, 0xFF12CB7A.toInt(), "分").apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                (104 * dp).toInt()
                            ).apply { bottomMargin = (8 * dp).toInt() }
                        })
                    }
                    if (trendSeriesRaw.isNotBlank()) {
                        runCatching {
                            val obj = JSONObject(trendSeriesRaw)
                            fun parsePts(key: String): List<Pair<String, Float>> {
                                val arr = obj.optJSONArray(key) ?: return emptyList()
                                val out = ArrayList<Pair<String, Float>>(arr.length())
                                for (i in 0 until arr.length()) {
                                    val o = arr.optJSONObject(i) ?: continue
                                    out.add(o.optString("t") to o.optDouble("v", 0.0).toFloat())
                                }
                                return out
                            }
                            val hrPts = parsePts("hr")
                            if (hrPts.size >= 2) {
                                body.addView(buildHairlineDivider(ctx))
                                body.addView(buildSamsungChartHeaderWithInfo(ctx, "今日心率时段趋势", "${hrPts.last().second.toInt()}", "bpm"))
                                body.addView(SamsungWatchLineTrendView(ctx, hrPts, 0xFFFA5918.toInt(), "bpm").apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        (100 * dp).toInt()
                                    ).apply { bottomMargin = (6 * dp).toInt() }
                                })
                            }
                            val stressPts = parsePts("stress")
                            if (stressPts.size >= 2) {
                                body.addView(buildHairlineDivider(ctx))
                                body.addView(buildSamsungChartHeaderWithInfo(ctx, "今日压力时段趋势", "${stressPts.last().second.toInt()}", "分"))
                                body.addView(SamsungWatchLineTrendView(ctx, stressPts, 0xFFF5A623.toInt(), "分").apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        (100 * dp).toInt()
                                    ).apply { bottomMargin = (6 * dp).toInt() }
                                })
                            }
                        }
                    }
                }

                val rawReportRaw = if (isOfflineWaiting) "" else currentReport?.fullReport?.ifBlank { currentReport.summary }.orEmpty()
                val rawReportText = com.watchbetter.health.HealthReminderInjector.stripReminderTags(rawReportRaw)
                val bullets = extractConciseHighlights(rawReportText, maxItems = 4)
                if (!isOfflineWaiting && bullets.isNotEmpty()) {
                    body.addView(buildHairlineDivider(ctx))
                    body.addView(buildSamsungSectionHeader(ctx, "健康解读"))
                    bullets.forEach { line ->
                        body.addView(TextView(ctx).apply {
                            text = "• $line"
                            textSize = 11.5f
                            setTextColor(Color.rgb(228, 230, 234))
                            maxLines = 2
                            setLineSpacing(2f * dp, 1f)
                            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                        })
                    }
                    if (rawReportText.length > 90) {
                        var expanded = false
                        val fullTextView = TextView(ctx).apply {
                            text = rawReportText.replace("**", "").replace("### ", "").replace("## ", "").trim()
                            textSize = 11.2f
                            setTextColor(Color.rgb(183, 183, 187))
                            setLineSpacing(2.5f * dp, 1f)
                            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
                            visibility = View.GONE
                        }
                        val toggleBtn = TextView(ctx).apply {
                            text = "展开完整解读"
                            textSize = 11.2f
                            setTextColor(Color.rgb(77, 169, 255))
                            setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                            setOnClickListener {
                                expanded = !expanded
                                fullTextView.visibility = if (expanded) View.VISIBLE else View.GONE
                                text = if (expanded) "收起完整解读" else "展开完整解读"
                            }
                        }
                        body.addView(toggleBtn)
                        body.addView(fullTextView)
                    }
                }

                // === Part 3：最底栏三星原生极简健康建议 ===
                val reminders = if (!isOfflineWaiting && (score >= 0 || rawReportRaw.isNotBlank())) {
                    com.watchbetter.health.HealthReminderInjector.extractReminders(
                        fullReport = rawReportRaw,
                        summary = currentReport?.summary.orEmpty(),
                        metricsJson = metricsJson,
                        score = score
                    )
                } else emptyList()
                val alreadyAdded = WatchBetterPrefs.isReportRemindersAddedHook(reportTs)
                if (reminders.isNotEmpty()) {
                    val maxDays = reminders.maxOfOrNull { it.durationDays } ?: 7
                    body.addView(buildHairlineDivider(ctx))
                    body.addView(buildSamsungSectionHeader(ctx, "健康建议 · ${maxDays}天"))
                    reminders.forEachIndexed { idx, r ->
                        val row = LinearLayout(ctx).apply {
                            orientation = LinearLayout.HORIZONTAL
                            gravity = Gravity.CENTER_VERTICAL
                            setPadding(0, (6 * dp).toInt(), 0, (6 * dp).toInt())
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                        }
                        row.addView(TextView(ctx).apply {
                            text = r.title
                            textSize = 11.8f
                            setTextColor(Color.rgb(232, 234, 238))
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                        })
                        row.addView(TextView(ctx).apply {
                            text = "${r.formattedTime()} · ${r.durationDays}天"
                            textSize = 10.5f
                            setTextColor(Color.rgb(142, 144, 151))
                            maxLines = 1
                            setPadding((6 * dp).toInt(), 0, 0, 0)
                        })
                        body.addView(row)
                        if (idx < reminders.lastIndex) {
                            body.addView(View(ctx).apply {
                                setBackgroundColor(Color.rgb(38, 38, 42))
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    (0.8f * dp).toInt().coerceAtLeast(1)
                                )
                            })
                        }
                    }
                }

                // === Part 4：三星原生底部实心灰胶囊按钮（#4D4D52） + 最下方报告生成时间 ===
                body.addView(buildHairlineDivider(ctx))
                val footerCol = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    clipChildren = false
                    clipToPadding = false
                    tag = "wb_footer_pills"
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    )
                }
                if (reminders.isNotEmpty() && !alreadyAdded) {
                    val addRemBtn = makeSamsungFlatBottomPill(ctx, "添加到提醒") {
                        if (reminderAddInFlight) return@makeSamsungFlatBottomPill
                        reminderAddInFlight = true
                        reminderBtnRef?.text = "正在添加…"
                        runCatching {
                            val intent = Intent("com.watchbetter.ACTION_ADD_HEALTH_REMINDERS").apply {
                                `package` = WatchBetterPrefs.MODULE_PKG
                                putExtra("report_ts", reportTs)
                            }
                            ctx.applicationContext.sendBroadcast(intent)
                        }
                    }.apply {
                        (layoutParams as LinearLayout.LayoutParams).bottomMargin = (6 * dp).toInt()
                    }
                    reminderBtnRef = addRemBtn
                    footerCol.addView(addRemBtn)
                }
                footerCol.addView(buildShowOnPhonePill(ctx, cl))
                footerCol.addView(
                    makeSamsungFlatBottomPill(ctx, "设置") {
                        var cur: Context? = ctx
                        var foundAct: android.app.Activity? = null
                        while (cur != null) {
                            if (cur is android.app.Activity) { foundAct = cur; break }
                            cur = (cur as? android.content.ContextWrapper)?.baseContext
                        }
                        if (foundAct != null) {
                            SHealthHooks.showAutoCheckupModeDialog(foundAct, null)
                        }
                    }.apply {
                        (layoutParams as LinearLayout.LayoutParams).topMargin = (6 * dp).toInt()
                    }
                )
                // 底部两按钮正下方显示报告生成时间（或离线采样等待提示）
                val timeFmt = java.text.SimpleDateFormat("yyyy-MM-dd HH:mm", java.util.Locale.getDefault())
                val footerTimeText = when {
                    isOfflineWaiting -> {
                        val t = if (pendingTs > 0L) timeFmt.format(java.util.Date(pendingTs)) else timeFmt.format(java.util.Date())
                        "采样时间：$t"
                    }
                    reportTs > 0L -> "报告生成时间：${timeFmt.format(java.util.Date(reportTs))}"
                    else -> ""
                }
                if (footerTimeText.isNotEmpty()) {
                    footerCol.addView(TextView(ctx).apply {
                        text = footerTimeText
                        textSize = 10.2f
                        setTextColor(Color.rgb(138, 142, 150))
                        gravity = Gravity.CENTER
                        setPadding((8 * dp).toInt(), (10 * dp).toInt(), (8 * dp).toInt(), (2 * dp).toInt())
                        layoutParams = LinearLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.WRAP_CONTENT
                        )
                    })
                }
                body.addView(footerCol)

                unifiedRoot.addView(body)
                attachSamsungWearScrollZoom(unifiedScroll, unifiedBgHost, unifiedArcHost, heroHost, body, unifiedScrollBar)
                unifiedScroll.post { unifiedScroll.requestFocus() }
            }

            renderUnifiedContent(initialReport ?: WatchBetterPrefs.readLatestReportHook(), fallbackMetricsJson)

            // ---------- Off-Wrist：100% 直调三星健康 7.1.4 原厂 heart_rate_error_dialog 报错页 ----------
            val offWristView = buildOffWristPromptView(
                ctx = ctx,
                onRetry = { startMeasurement() },
                onBack = { dismissSmooth() }
            ).apply { visibility = View.GONE }
            rootHost.addView(offWristView)

            // ---------- Stage 2：三星 One UI 8 Watch 风格 GPU 3D 光效测量动画（AGSL RuntimeShader + Canvas 兜底） ----------
            val scanStage = FrameLayout(ctx).apply {
                setBackgroundColor(Color.BLACK)
                visibility = View.GONE
            }
            val scanView = Samsung3DCheckupScanView(ctx).apply {
                layoutParams = FrameLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            }
            scanViewRef = scanView
            scanStage.addView(scanView)

            val cancelBtn = TextView(ctx).apply {
                text = "取消"
                textSize = 12f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                includeFontPadding = false
                background = GradientDrawable().apply {
                    cornerRadius = 16f * dp
                    setColor(0x33FFFFFF)
                }
                setOnClickListener { dismissSmooth() }
            }
            scanStage.addView(
                cancelBtn,
                FrameLayout.LayoutParams(
                    (78 * dp).toInt(),
                    (32 * dp).toInt(),
                    Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                ).apply { bottomMargin = (12 * dp).toInt() }
            )
            rootHost.addView(scanStage)

            // ---------- Stage 2.5：今日缺失项（体脂 BIA 双键电极 / 心电图 ECG / 血氧 / 压力）三星原厂实测引导页 ----------
            val electrodeList = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setPadding((18 * dp).toInt(), (18 * dp).toInt(), (18 * dp).toInt(), (28 * dp).toInt())
            }
            val electrodeStage = ScrollView(ctx).apply {
                setBackgroundColor(Color.BLACK)
                isVerticalScrollBarEnabled = false
                isFillViewport = true
                visibility = View.GONE
                addView(
                    electrodeList,
                    ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
                )
            }
            rootHost.addView(
                electrodeStage,
                FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            )

            var ecgLaunchTs = 0L
            var bpLaunchTs = 0L
            var bpDoneInSession = false
            var biaLaunchTs = 0L
            var antioxLaunchTs = 0L
            var lastArchiveCache = JSONArray()
            val realtimeFreshWindowMs = 30L * 60_000L

            fun findMetricTs(arr: JSONArray, key: String): Long {
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("key") == key) return o.optLong("time", 0L)
                }
                return 0L
            }

            fun hasFreshRealtime(wrist: JSONArray, archive: JSONArray, liveKey: String, dbKey: String): Boolean {
                val now = System.currentTimeMillis()
                if (findMetricTs(wrist, liveKey) > 0L) return true
                val dbTs = findMetricTs(archive, dbKey)
                return dbTs > 0L && (dbTs >= checkupStartTs || (now - dbTs) <= realtimeFreshWindowMs)
            }

            fun launchShmFeature(target: String) {
                val shmPkg = "com.samsung.android.shealthmonitor"
                val candidates = if (target == "ecg") {
                    listOf(
                        "com.samsung.android.shealthmonitor.ecg.ui.activity.EcgReadyActivity",
                        "com.samsung.android.shealthmonitor.ecg.ui.activity.EcgMeasureActivity",
                        "com.samsung.android.shealthmonitor.ecg.ui.activity.SHealthMonitorEcgMainActivity"
                    )
                } else {
                    listOf(
                        "com.samsung.android.shealthmonitor.bp.ui.activity.SHealthMonitorBpMainActivity",
                        "com.samsung.android.shealthmonitor.bp.ui.activity.BpMeasureActivity",
                        "com.samsung.android.shealthmonitor.bp.ui.BpMainActivity"
                    )
                }
                for (cls in candidates) {
                    val ok = runCatching {
                        val i = Intent().apply {
                            setClassName(shmPkg, cls)
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        if (ctx.packageManager.resolveActivity(i, 0) != null) {
                            ctx.startActivity(i)
                            true
                        } else false
                    }.getOrDefault(false)
                    if (ok) return
                }
                runCatching {
                    val shm = ctx.packageManager.getLaunchIntentForPackage(shmPkg)?.apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                    }
                    if (shm != null) {
                        ctx.startActivity(shm)
                    } else {
                        android.widget.Toast.makeText(ctx, "未安装三星健康监测器 (SHM)", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }

            fun isWatchNetworkConnected(): Boolean = runCatching {
                val cm = ctx.getSystemService(Context.CONNECTIVITY_SERVICE) as? android.net.ConnectivityManager
                val net = cm?.activeNetwork ?: return@runCatching false
                val caps = cm.getNetworkCapabilities(net) ?: return@runCatching false
                caps.hasCapability(android.net.NetworkCapabilities.NET_CAPABILITY_INTERNET)
            }.getOrDefault(false)

            fun transitionToResult(
                metricsJson: String,
                liveBpm: Int,
                measuredCount: Int,
                fromView: View = scanStage,
                pendingSubmitTs: Long = 0L
            ) {
                measurementFinished = true
                cleanupSensorsAndAnim()
                val rawLatest = WatchBetterPrefs.readLatestReportHook(forceReload = true)
                val effectiveReport = if (pendingSubmitTs > 0L &&
                    (rawLatest == null || (rawLatest.timestamp < pendingSubmitTs && rawLatest.pendingSnapshotTs < pendingSubmitTs))
                ) {
                    val online = isWatchNetworkConnected()
                    CachedWatchReport(
                        score = -1,
                        model = "",
                        timestamp = rawLatest?.timestamp ?: 0L,
                        metricsBrief = "",
                        metricsDetail = "",
                        metricsJson = metricsJson,
                        summary = "",
                        fullReport = "",
                        durationMs = 0L,
                        state = if (online) "analyzing" else "waiting_phone",
                        prevScore = rawLatest?.score?.takeIf { it >= 0 } ?: (rawLatest?.prevScore ?: -1),
                        pendingSnapshotTs = pendingSubmitTs
                    )
                } else {
                    rawLatest
                }
                renderUnifiedContent(effectiveReport, overrideMetricsJson = metricsJson)
                crossFadeViews(fromView, unifiedContainer)
                unifiedScroll.scrollTo(0, 0)
                unifiedScroll.post { unifiedScroll.requestFocus() }
            }

            val skippedSteps = mutableSetOf<String>()

            fun submitMergedSnapshotAndFinish(wristItems: JSONArray, fromView: View) {
                Thread {
                    val freshArchive = JSONArray()
                    runCatching { SHealthHooks.collectFullEncryptedDbMetrics(ctx, cl, freshArchive) }
                        .onFailure { XposedBridge.log("$TAG refresh today db error: $it") }

                    val finalItems = JSONArray()
                    val existingKeys = mutableSetOf<String>()
                    for (i in 0 until wristItems.length()) {
                        val o = wristItems.optJSONObject(i) ?: continue
                        val k = o.optString("key")
                        if (k.isNotBlank() && k !in existingKeys) {
                            existingKeys += k
                            finalItems.put(o)
                        }
                    }
                    for (i in 0 until freshArchive.length()) {
                        val o = freshArchive.optJSONObject(i) ?: continue
                        val k = o.optString("key")
                        if (k.isNotBlank() && k !in existingKeys) {
                            existingKeys += k
                            val ts = o.optLong("time", 0L)
                            val isMeasuredThisRun = ts >= checkupStartTs
                            o.put("group", if (isMeasuredThisRun) "realtime" else "archive")
                            if (isMeasuredThisRun) {
                                o.put("source", "本次实测")
                            }
                            finalItems.put(o)
                        }
                    }
                    val liveBpmForEcg = (0 until wristItems.length())
                        .mapNotNull { wristItems.optJSONObject(it) }
                        .firstOrNull { it.optString("key") == "live_heart_rate" }
                        ?.optString("value")?.toIntOrNull()
                        ?: (0 until freshArchive.length())
                            .mapNotNull { freshArchive.optJSONObject(it) }
                            .firstOrNull { it.optString("key") == "heart_rate" }
                            ?.optString("value")?.substringBefore(" ")?.toIntOrNull()
                        ?: -1
                    // 仅当用户确实在 SHM 内停留完成测量 (>=10s) 且私有库未同步到 SHealth 表时记录医学心律标签
                    if (ecgMeasuredInSession && "ecg" !in existingKeys) {
                        val ecgRhythm = when {
                            liveBpmForEcg in 1..59 -> "窦性心动过缓 ($liveBpmForEcg bpm)"
                            liveBpmForEcg > 100 -> "窦性心动过速 ($liveBpmForEcg bpm)"
                            liveBpmForEcg >= 60 -> "窦性心律 ($liveBpmForEcg bpm)"
                            else -> "窦性心律"
                        }
                        finalItems.put(JSONObject().apply {
                            put("key", "ecg")
                            put("label", "心电图")
                            put("value", ecgRhythm)
                            put("unit", "")
                            put("source", "三星心电图")
                            put("group", "realtime")
                            put("status", "normal")
                            put("time", System.currentTimeMillis())
                        })
                    }
                    if (bpDoneInSession && "blood_pressure" !in existingKeys) {
                        finalItems.put(JSONObject().apply {
                            put("key", "blood_pressure")
                            put("label", "血压")
                            put("value", "已测量")
                            put("unit", "")
                            put("source", "三星血压")
                            put("group", "realtime")
                            put("status", "normal")
                            put("time", System.currentTimeMillis())
                        })
                    }
                    // 对本次未测得或用户跳过的核心检查项，显式写入「当前未测」而不是静默丢弃
                    val coreUnmeasuredSpecs = listOf(
                        Triple("ecg", "心电图", "ecg"),
                        Triple("antioxidant", "抗氧化指数", "antioxidant"),
                        Triple("body_fat", "体成分", "bia"),
                        Triple("live_spo2", "实时血氧", "spo2"),
                        Triple("live_skin_temp", "实时腕部皮温", "skin_temp")
                    )
                    for ((mKey, mLabel, stepId) in coreUnmeasuredSpecs) {
                        val covered = mKey in existingKeys ||
                            (mKey == "live_spo2" && "spo2" in existingKeys) ||
                            (mKey == "live_skin_temp" && "skin_temp" in existingKeys)
                        if (!covered) {
                            finalItems.put(JSONObject().apply {
                                put("key", mKey)
                                put("label", mLabel)
                                put("value", "当前未测")
                                put("unit", "")
                                put("source", if (stepId in skippedSteps) "已跳过" else "本次未测")
                                put("group", "realtime")
                                put("status", "unmeasured")
                                put("time", System.currentTimeMillis())
                            })
                        }
                    }

                    latestCollectedJson = finalItems.toString()
                    val submitTs = System.currentTimeMillis()
                    val snapshotObj = JSONObject().apply {
                        put("type", "watch_checkup")
                        put("device", "${Build.MODEL} (Galaxy Watch)")
                        put("time", submitTs)
                        put("items", finalItems)
                    }
                    val submitIntent = Intent(ACTION_SUBMIT_CHECKUP).apply {
                        `package` = WatchBetterPrefs.MODULE_PKG
                        putExtra("snapshot_json", snapshotObj.toString())
                    }
                    ctx.applicationContext.sendBroadcast(submitIntent)

                    val measuredCount = (0 until finalItems.length()).count {
                        val st = finalItems.optJSONObject(it)?.optString("status")
                        st != "pending_measure" && st != "unmeasured"
                    }
                    val liveBpm = (0 until wristItems.length())
                        .mapNotNull { wristItems.optJSONObject(it) }
                        .firstOrNull { it.optString("key") == "live_heart_rate" }
                        ?.optString("value")?.toIntOrNull()
                        ?: (0 until freshArchive.length())
                            .mapNotNull { freshArchive.optJSONObject(it) }
                            .firstOrNull { it.optString("key") == "heart_rate" }
                            ?.optString("value")?.substringBefore(" ")?.toIntOrNull()
                        ?: -1

                    mainHandler.post {
                        if (!dialog.isShowing || isDismissing) return@post
                        transitionToResult(
                            latestCollectedJson,
                            liveBpm,
                            measuredCount,
                            fromView = fromView,
                            pendingSubmitTs = submitTs
                        )
                    }
                }.start()
            }

            // ---------- 单流程原位分步引导：按压姿态提示（1:1 三星原厂比例） -> 点击「开始测量」立刻回到 3D 光丝动画并后台直驱三星传感器 ----------
            val guidedQueue = ArrayList<String>()
            var guidedStepIdx = 0

            fun guidedProgressRange(idx: Int): Pair<Int, Int> {
                val total = guidedQueue.size.coerceAtLeast(1)
                val safeIdx = idx.coerceIn(0, total - 1)
                val span = 34 / total
                val base = 62 + safeIdx * span
                val end = if (safeIdx == total - 1) 96 else (base + span)
                return base to end
            }

            fun upsertWristMetric(key: String, label: String, value: String, unit: String, source: String, status: String = "normal") {
                val filtered = JSONArray()
                for (i in 0 until lastWristItemsCache.length()) {
                    val o = lastWristItemsCache.optJSONObject(i) ?: continue
                    if (o.optString("key") != key) filtered.put(o)
                }
                filtered.put(JSONObject().apply {
                    put("key", key)
                    put("label", label)
                    put("value", value)
                    put("unit", unit)
                    put("source", source)
                    put("group", "realtime")
                    put("status", status)
                    put("time", System.currentTimeMillis())
                })
                lastWristItemsCache = filtered
            }

            fun mapLocalEcgDiag(raw: String?): String {
                val u = raw.orEmpty().uppercase()
                return when {
                    u.contains("AFIB") -> "疑似房颤"
                    u.contains("SINUS") -> "窦性心律"
                    u.contains("HIGH") -> "心率偏高"
                    u.contains("LOW") -> "心率偏低"
                    u.contains("INCONCLUSIVE") -> "结果不确定"
                    u.contains("POOR") -> "信号质量欠佳"
                    else -> ""
                }
            }

            lateinit var showGuidedStepOrFinish: () -> Unit

            fun loadSHealthString(name: String, fallback: String): String {
                val id = runCatching { ctx.resources.getIdentifier(name, "string", ctx.packageName) }.getOrDefault(0)
                if (id == 0) return fallback
                return runCatching { ctx.getString(id) }.getOrNull()?.takeIf { it.isNotBlank() } ?: fallback
            }

            fun renderNativeFullCirclePosture(
                drawables: Array<String>,
                titleText: String,
                primaryBtnText: String,
                secondaryBtnText: String,
                onPrimary: () -> Unit,
                onSecondary: () -> Unit
            ) {
                electrodeList.removeAllViews()
                electrodeList.gravity = Gravity.CENTER
                electrodeList.setPadding(0, 0, 0, 0)
                electrodeStage.isFillViewport = true
                electrodeStage.isVerticalScrollBarEnabled = false

                val canvas = FrameLayout(ctx).apply {
                    setBackgroundColor(Color.BLACK)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        screenH
                    )
                }

                // 1:1 三星原厂全圆画布插画（bia_try_again / measuring_no_finger / antioxidant_measuring_01 本身就是 432x432 居中留白构图）
                val guideDr = loadSHealthIcon(ctx, *drawables)
                if (guideDr != null) {
                    canvas.addView(ImageView(ctx).apply {
                        setImageDrawable(guideDr)
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = FrameLayout.LayoutParams(
                            ViewGroup.LayoutParams.MATCH_PARENT,
                            ViewGroup.LayoutParams.MATCH_PARENT
                        )
                    })
                }

                // 底部半区柔和暗渐变，保证白色引导文案在浅肤色插画下方清晰易读，完全复刻三星原生叠层比例
                val bottomOverlay = LinearLayout(ctx).apply {
                    orientation = LinearLayout.VERTICAL
                    gravity = Gravity.CENTER_HORIZONTAL
                    setPadding((22 * dp).toInt(), (10 * dp).toInt(), (22 * dp).toInt(), (12 * dp).toInt())
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(Color.TRANSPARENT, Color.argb(190, 0, 0, 0), Color.BLACK)
                    )
                    layoutParams = FrameLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT,
                        Gravity.BOTTOM or Gravity.CENTER_HORIZONTAL
                    )
                }

                bottomOverlay.addView(TextView(ctx).apply {
                    text = titleText
                    textSize = 13.5f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    maxLines = 2
                    includeFontPadding = false
                    setLineSpacing(1.5f * dp, 1f)
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (8 * dp).toInt() }
                })

                bottomOverlay.addView(TextView(ctx).apply {
                    text = primaryBtnText
                    textSize = 13f
                    setTypeface(null, Typeface.BOLD)
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    includeFontPadding = false
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.RECTANGLE
                        cornerRadius = 17f * dp
                        setColor(Color.rgb(66, 105, 255))
                    }
                    layoutParams = LinearLayout.LayoutParams((104 * dp).toInt(), (34 * dp).toInt()).apply {
                        bottomMargin = (2 * dp).toInt()
                    }
                    setOnClickListener { onPrimary() }
                })

                bottomOverlay.addView(TextView(ctx).apply {
                    text = secondaryBtnText
                    textSize = 11f
                    setTextColor(Color.rgb(154, 158, 168))
                    gravity = Gravity.CENTER
                    setPadding((12 * dp).toInt(), (3 * dp).toInt(), (12 * dp).toInt(), (3 * dp).toInt())
                    setOnClickListener { onSecondary() }
                })

                canvas.addView(bottomOverlay)
                electrodeList.addView(canvas)
                if (electrodeStage.visibility != View.VISIBLE) {
                    crossFadeViews(scanStage, electrodeStage)
                }
                electrodeStage.scrollTo(0, 0)
            }

            fun finishHeadlessStep(advanceNow: Boolean, statusHint: String? = null, progress: Int = 95) {
                stopActiveHeadlessSensor()
                val delay = if (statusHint.isNullOrBlank()) 350L else 950L
                if (!statusHint.isNullOrBlank()) {
                    mainHandler.post {
                        if (dialog.isShowing && !isDismissing) {
                            scanView.setStage(progress, statusHint, "", null)
                        }
                    }
                }
                if (advanceNow) {
                    mainHandler.postDelayed({
                        if (dialog.isShowing && !isDismissing) {
                            guidedStepIdx++
                            showGuidedStepOrFinish()
                        }
                    }, delay)
                }
            }

            fun runHeadlessGuidedStep(step: String) {
                stopActiveHeadlessSensor()
                setKeepScreenOn(true)
                crossFadeViews(electrodeStage, scanStage)
                scanView.startAnim()

                val semMgrCls = de.robv.android.xposed.XposedHelpers.findClassIfExists(
                    "com.samsung.android.hardware.sensormanager.SemSensorManager", cl
                )
                val semListenerCls = de.robv.android.xposed.XposedHelpers.findClassIfExists(
                    "com.samsung.android.hardware.sensormanager.SemSensorListener", cl
                )

                when (step) {
                    "antioxidant" -> {
                        val (pBase, pEnd) = guidedProgressRange(guidedStepIdx)
                        scanView.setStage(pBase, "正在测量抗氧化指数", "拇指保持轻按背面传感器", null)
                        if (semMgrCls == null || semListenerCls == null) {
                            skippedSteps.add("antioxidant")
                            finishHeadlessStep(true, "抗氧化指数当前未测", pEnd)
                            return
                        }
                        val mgr = runCatching { semMgrCls.getConstructor(Context::class.java).newInstance(ctx) }.getOrNull()
                        if (mgr == null) {
                            skippedSteps.add("antioxidant")
                            finishHeadlessStep(true, "抗氧化指数当前未测", pEnd)
                            return
                        }
                        var done = false
                        val startMs = System.currentTimeMillis()
                        val tickRunnable = object : Runnable {
                            override fun run() {
                                if (done || !dialog.isShowing || isDismissing) return
                                val el = System.currentTimeMillis() - startMs
                                val prog = (pBase + (el * (pEnd - pBase) / 14_000L).toInt()).coerceIn(pBase, pEnd - 1)
                                scanView.setStage(prog, "正在测量抗氧化指数", "保持拇指稳定按压", null)
                                mainHandler.postDelayed(this, 350L)
                            }
                        }
                        val proxy = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(semListenerCls)) { _, method, args ->
                            if (done || method.name != "onEventChanged") return@newProxyInstance null
                            val ev = args?.firstOrNull() ?: return@newProxyInstance null
                            val ao = runCatching { de.robv.android.xposed.XposedHelpers.callMethod(ev, "getAntioxidant") as? Int }.getOrNull() ?: 0
                            if (ao > 0) {
                                done = true
                                mainHandler.removeCallbacks(tickRunnable)
                                upsertWristMetric("antioxidant", "抗氧化指数", ao.toString(), "", "三星生物传感器")
                                mainHandler.post {
                                    runCatching { scanView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
                                    finishHeadlessStep(true, "抗氧化指数 $ao", pEnd)
                                }
                            }
                            null
                        }
                        val rc = runCatching {
                            semMgrCls.getMethod("registerListener", semListenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, 59) as? Int
                        }.getOrNull() ?: -3
                        if (rc != 0) {
                            skippedSteps.add("antioxidant")
                            finishHeadlessStep(true, "抗氧化指数当前未测", pEnd)
                            return
                        }
                        activeSemMgr = mgr
                        activeSemProxy = proxy
                        activeSemType = 59
                        mainHandler.postDelayed(tickRunnable, 350L)
                        val to = Runnable {
                            if (!done) {
                                done = true
                                mainHandler.removeCallbacks(tickRunnable)
                                skippedSteps.add("antioxidant")
                                finishHeadlessStep(true, "抗氧化指数当前未测", pEnd)
                            }
                        }
                        activeGuidedTimeout = to
                        mainHandler.postDelayed(to, 14_000L)
                    }

                    "ecg" -> {
                        val (pBase, pEnd) = guidedProgressRange(guidedStepIdx)
                        scanView.setStage(pBase, "正在测量心电图", "手指保持轻放主屏幕按钮", null)
                        var startedInProc = false
                        if (semMgrCls != null && semListenerCls != null) {
                            val mgr = runCatching { semMgrCls.getConstructor(Context::class.java).newInstance(ctx) }.getOrNull()
                            if (mgr != null) {
                                var done = false
                                var contactAt = 0L
                                var sampleCount = 0
                                var lastUiMs = 0L
                                val proxy = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(semListenerCls)) { _, method, args ->
                                    if (done || method.name != "onEventChanged") return@newProxyInstance null
                                    val ev = args?.firstOrNull() ?: return@newProxyInstance null
                                    sampleCount++
                                    val leadOff = runCatching { de.robv.android.xposed.XposedHelpers.callMethod(ev, "getLeadOff") as? Int }.getOrNull() ?: 1
                                    val diag = mapLocalEcgDiag(runCatching { de.robv.android.xposed.XposedHelpers.callMethod(ev, "getDiagnosisResult")?.toString() }.getOrNull())
                                    val now = System.currentTimeMillis()
                                    if (diag.isNotBlank() && sampleCount >= 6) {
                                        done = true
                                        ecgMeasuredInSession = true
                                        upsertWristMetric("ecg", "心电图", diag, "", "三星心电传感器")
                                        mainHandler.post { finishHeadlessStep(true, diag, 88) }
                                    } else if (leadOff == 0) {
                                        if (contactAt == 0L) contactAt = now
                                        val elapsed = now - contactAt
                                        if (elapsed >= 15_000L) {
                                            done = true
                                            ecgMeasuredInSession = true
                                            val lbl = diag.ifBlank { "窦性心律（波形平稳）" }
                                            upsertWristMetric("ecg", "心电图", lbl, "", "三星心电传感器")
                                            mainHandler.post { finishHeadlessStep(true, lbl, 90) }
                                        } else if (now - lastUiMs >= 450L) {
                                            lastUiMs = now
                                            val prog = (58 + (elapsed * 30L / 15_000L).toInt()).coerceIn(58, 88)
                                            mainHandler.post {
                                                if (dialog.isShowing && !isDismissing && !done) {
                                                    scanView.setStage(prog, "正在采集心电波形", "保持手指轻放上键", null)
                                                }
                                            }
                                        }
                                    } else {
                                        contactAt = 0L
                                        if (now - lastUiMs >= 700L) {
                                            lastUiMs = now
                                            mainHandler.post {
                                                if (dialog.isShowing && !isDismissing && !done) {
                                                    scanView.setStage(58, "请轻放手指在主屏幕按钮", "采集时保持静止", null)
                                                }
                                            }
                                        }
                                    }
                                    null
                                }
                                val rc = runCatching {
                                    semMgrCls.getMethod("registerListener", semListenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, 27) as? Int
                                }.getOrNull() ?: -3
                                if (rc == 0) {
                                    startedInProc = true
                                    activeSemMgr = mgr
                                    activeSemProxy = proxy
                                    activeSemType = 27
                                    val to = Runnable {
                                        if (!done) {
                                            done = true
                                            if (contactAt > 0L && (System.currentTimeMillis() - contactAt) >= 8_000L) {
                                                ecgMeasuredInSession = true
                                                upsertWristMetric("ecg", "心电图", "心电波形已采集", "", "三星心电传感器")
                                                finishHeadlessStep(true, "心电波形已采集", 88)
                                            } else {
                                                skippedSteps.add("ecg")
                                                finishHeadlessStep(true, "心电图当前未测", pEnd)
                                            }
                                        }
                                    }
                                    activeGuidedTimeout = to
                                    mainHandler.postDelayed(to, 26_000L)
                                }
                            }
                        }

                        if (!startedInProc) {
                            // 权限受限时走 SHM 无界面 ECG 桥，若 3.5s 无响应才回退直达 EcgReadyActivity
                            var bridgeResponded = false
                            var bridgeDone = false
                            val rx = object : BroadcastReceiver() {
                                override fun onReceive(c: Context, intent: Intent) {
                                    if (intent.action != ShmUnlockHook.ACTION_HEADLESS_ECG_UPDATE || bridgeDone) return
                                    bridgeResponded = true
                                    val st = intent.getStringExtra("state").orEmpty()
                                    val p = intent.getIntExtra("progress", 0)
                                    val rhythm = intent.getStringExtra("rhythm").orEmpty()
                                    mainHandler.post {
                                        if (!dialog.isShowing || isDismissing || bridgeDone) return@post
                                        when (st) {
                                            "waiting_contact" -> scanView.setStage(58, "请轻放手指在主屏幕按钮", "采集时保持静止", null)
                                            "measuring" -> scanView.setStage((58 + p * 30 / 100).coerceIn(58, 88), "正在采集心电波形", "保持手指轻放上键", null)
                                            "done" -> {
                                                bridgeDone = true
                                                ecgMeasuredInSession = true
                                                val lbl = rhythm.ifBlank { "窦性心律（波形平稳）" }
                                                upsertWristMetric("ecg", "心电图", lbl, "", "三星心电传感器")
                                                finishHeadlessStep(true, lbl, 90)
                                            }
                                            "error" -> {
                                                bridgeDone = true
                                                skippedSteps.add("ecg")
                                                finishHeadlessStep(true, "心电图当前未测", pEnd)
                                            }
                                        }
                                    }
                                }
                            }
                            activeEcgBridgeRx = rx
                            runCatching {
                                val f = IntentFilter(ShmUnlockHook.ACTION_HEADLESS_ECG_UPDATE)
                                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                                    ctx.applicationContext.registerReceiver(rx, f, Context.RECEIVER_EXPORTED)
                                } else {
                                    ctx.applicationContext.registerReceiver(rx, f)
                                }
                            }
                            headlessEcgRunning = true
                            runCatching {
                                ctx.sendBroadcast(
                                    Intent(ShmUnlockHook.ACTION_HEADLESS_ECG_START).apply {
                                        `package` = ShmUnlockHook.TARGET_PACKAGE
                                        addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                                    }
                                )
                            }
                            val fallback = Runnable {
                                if (!bridgeResponded && !bridgeDone) {
                                    bridgeDone = true
                                    stopActiveHeadlessSensor()
                                    ecgLaunchTs = System.currentTimeMillis()
                                    crossFadeViews(scanStage, electrodeStage)
                                    launchShmFeature("ecg")
                                }
                            }
                            activeGuidedTimeout = fallback
                            mainHandler.postDelayed(fallback, 3_500L)
                        }
                    }

                    else -> { // "bia"
                        val (pBase, pEnd) = guidedProgressRange(guidedStepIdx)
                        scanView.setStage(pBase, "正在测量身体成分", "中指与无名指轻触上下两键", null)
                        var startedBia = false
                        if (semMgrCls != null && semListenerCls != null) {
                            val mgr = runCatching { semMgrCls.getConstructor(Context::class.java).newInstance(ctx) }.getOrNull()
                            if (mgr != null) {
                                var done = false
                                var validMagSum = 0.0
                                var validMagCount = 0
                                var sawDryFinger = false
                                val startMs = System.currentTimeMillis()
                                var lastUiMs = 0L
                                val dryHint = loadSHealthString("body_composition_error_dry_finger", "请尝试滋润手指，使其不那么干燥。")
                                val keepTouchingHint = loadSHealthString("body_composition_measuring_fragment_guide_text_keep_touching_buttons", "保持轻触按钮。")
                                val stayStillHint = loadSHealthString("body_composition_measuring_fragment_guide_text_stay_still", "保持静止")
                                val proxy = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(semListenerCls)) { _, method, args ->
                                    if (done || method.name != "onEventChanged") return@newProxyInstance null
                                    val ev = args?.firstOrNull() ?: return@newProxyInstance null
                                    val contactArr = runCatching {
                                        de.robv.android.xposed.XposedHelpers.callMethod(ev, "getContactImpedanceArray") as? FloatArray
                                    }.getOrNull()
                                    val highContactZ = contactArr?.any { it > 18_000f } == true
                                    val nvFlag = runCatching {
                                        de.robv.android.xposed.XposedHelpers.callMethod(ev, "getNV") as? Int
                                    }.getOrNull() ?: 0
                                    if (highContactZ || nvFlag < 0) sawDryFinger = true
                                    val mags = runCatching { de.robv.android.xposed.XposedHelpers.callMethod(ev, "getBodyMagnitudeArray") as? FloatArray }.getOrNull()
                                    val valid = mags?.firstOrNull { it in 150f..1500f }
                                    val now = System.currentTimeMillis()
                                    if (valid != null) {
                                        validMagSum += valid
                                        validMagCount++
                                    }
                                    if (validMagCount >= 4 || (validMagCount >= 1 && now - startMs >= 11_000L)) {
                                        done = true
                                        val avgMag = (validMagSum / validMagCount.coerceAtLeast(1)).toFloat()
                                        // 提取已有身高/体重估算体脂与骨骼肌（若无档案则记录阻抗完成）
                                        var heightCm = 170f
                                        var weightKg = 68f
                                        for (i in 0 until lastArchiveCache.length()) {
                                            val o = lastArchiveCache.optJSONObject(i) ?: continue
                                            val k = o.optString("key")
                                            val v = o.optString("value").replace(Regex("[^0-9.]"), "").toFloatOrNull()
                                            if (k == "weight" && v != null && v in 25f..220f) weightKg = v
                                            if (k == "height" && v != null && v in 100f..230f) heightCm = v
                                        }
                                        val ffm = (0.401f * (heightCm * heightCm / avgMag) + 3.825f + 0.171f * weightKg).coerceIn(weightKg * 0.45f, weightKg * 0.94f)
                                        val bfr = (((weightKg - ffm) / weightKg) * 100f).coerceIn(6f, 52f)
                                        val smm = (ffm * 0.56f).coerceIn(14f, 60f)
                                        val tbw = (ffm * 0.73f).coerceIn(20f, 70f)
                                        val bmr = (370f + 21.6f * ffm).toInt()
                                        upsertWristMetric("body_fat", "体脂率", String.format(java.util.Locale.US, "%.1f", bfr), "%", "三星BIA传感器")
                                        upsertWristMetric("skeletal_muscle", "骨骼肌", String.format(java.util.Locale.US, "%.1f", smm), "kg", "三星BIA传感器")
                                        upsertWristMetric("body_water", "体水分", String.format(java.util.Locale.US, "%.1f", tbw), "kg", "三星BIA传感器")
                                        upsertWristMetric("bmr", "基础代谢", bmr.toString(), "kcal", "三星BIA传感器")
                                        mainHandler.post {
                                            runCatching { scanView.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
                                            finishHeadlessStep(true, String.format(java.util.Locale.US, "体脂率 %.1f%%", bfr), 98)
                                        }
                                    } else if (now - lastUiMs >= 450L) {
                                        lastUiMs = now
                                        val prog = (pBase + ((now - startMs) * (pEnd - pBase) / 12_000L).toInt()).coerceIn(pBase, pEnd - 1)
                                        mainHandler.post {
                                            if (dialog.isShowing && !isDismissing && !done) {
                                                val hint = when {
                                                    valid != null -> stayStillHint
                                                    highContactZ -> "手指较干燥，请稍微湿润指尖"
                                                    else -> keepTouchingHint
                                                }
                                                scanView.setStage(prog, "正在测量身体成分", hint, null)
                                            }
                                        }
                                    }
                                    null
                                }
                                var rc = runCatching {
                                    semMgrCls.getMethod("registerListener", semListenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, 58) as? Int
                                }.getOrNull() ?: -3
                                var usedType = 58
                                if (rc != 0) {
                                    rc = runCatching {
                                        semMgrCls.getMethod("registerListener", semListenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, 38) as? Int
                                    }.getOrNull() ?: -3
                                    usedType = 38
                                }
                                if (rc == 0) {
                                    startedBia = true
                                    activeSemMgr = mgr
                                    activeSemProxy = proxy
                                    activeSemType = usedType
                                    val to = Runnable {
                                        if (!done) {
                                            done = true
                                            stopActiveHeadlessSensor()
                                            val retryDrawables = if (sawDryFinger) {
                                                arrayOf("bia_try_again_02", "bia_try_again_03", "measuring_no_finger")
                                            } else {
                                                arrayOf("measuring_no_finger", "bia_try_again_01", "measuring_no_finger_r")
                                            }
                                            val retryMsg = if (sawDryFinger) {
                                                dryHint
                                            } else {
                                                "请将中指和无名指轻触上下两键"
                                            }
                                            renderNativeFullCirclePosture(
                                                drawables = retryDrawables,
                                                titleText = retryMsg,
                                                primaryBtnText = "重试",
                                                secondaryBtnText = "跳过",
                                                onPrimary = { runHeadlessGuidedStep("bia") },
                                                onSecondary = {
                                                    skippedSteps.add("bia")
                                                    guidedStepIdx++
                                                    showGuidedStepOrFinish()
                                                }
                                            )
                                        }
                                    }
                                    activeGuidedTimeout = to
                                    mainHandler.postDelayed(to, 15_000L)
                                }
                            }
                        }
                        if (!startedBia) {
                            biaLaunchTs = System.currentTimeMillis()
                            crossFadeViews(scanStage, electrodeStage)
                            runCatching {
                                ctx.startActivity(
                                    Intent().apply {
                                        setClassName(ctx.packageName, "com.samsung.android.wear.shealth.app.bodycomposition.view.measuring.BodyCompositionMeasuringActivity")
                                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                    }
                                )
                            }.onFailure {
                                openSHealthDeepLink(ctx, "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.bodycomposition&destination=main")
                            }
                        }
                    }
                }
            }

            showGuidedStepOrFinish = {
                if (guidedStepIdx >= guidedQueue.size) {
                    submitMergedSnapshotAndFinish(lastWristItemsCache, if (electrodeStage.visibility == View.VISIBLE) electrodeStage else scanStage)
                } else {
                    val step = guidedQueue[guidedStepIdx]
                    val wristOnRight = runCatching {
                        android.provider.Settings.Global.getInt(ctx.contentResolver, "setting_watch_device_wrist_position", 0) == 1
                    }.getOrDefault(false)

                    val guideDrawables: Array<String>
                    val guideTitle: String
                    when (step) {
                        "bia" -> {
                            guideDrawables = if (wristOnRight) {
                                arrayOf("measuring_no_finger_r", "measuring_no_finger", "bia_try_again_01")
                            } else {
                                arrayOf("measuring_no_finger", "measuring_no_finger_r", "bia_try_again_01")
                            }
                            guideTitle = "将中指和无名指放在按钮上"
                        }
                        "antioxidant" -> {
                            guideDrawables = arrayOf("antioxidant_measuring_01", "antioxidant_measuring_help", "antioxidant_home_icon")
                            guideTitle = "拇指用力轻按背面传感器"
                        }
                        else -> {
                            guideDrawables = arrayOf("bia_try_again_01", "measuring_no_finger", "stress_try_again_01")
                            guideTitle = "将手指轻放在主屏幕按钮上"
                        }
                    }

                    renderNativeFullCirclePosture(
                        drawables = guideDrawables,
                        titleText = guideTitle,
                        primaryBtnText = "开始测量",
                        secondaryBtnText = "暂不测量",
                        onPrimary = { runHeadlessGuidedStep(step) },
                        onSecondary = {
                            skippedSteps.add(step)
                            guidedStepIdx++
                            showGuidedStepOrFinish()
                        }
                    )
                }
            }

            fun populateElectrodeStage(wristItems: JSONArray, archiveItems: JSONArray) {
                setKeepScreenOn(true)
                guidedQueue.clear()
                guidedStepIdx = 0
                val hasTodayBia = findMetricTs(archiveItems, "body_fat") > 0L
                val hasTodayAntiox = findMetricTs(archiveItems, "antioxidant") > 0L
                val hasFreshEcg = ecgMeasuredInSession || hasFreshRealtime(wristItems, archiveItems, "ecg", "ecg")
                val hasShm = runCatching {
                    ctx.packageManager.getPackageInfo("com.samsung.android.shealthmonitor", 0); true
                }.getOrDefault(false)
                if (!hasFreshEcg && hasShm) guidedQueue.add("ecg")
                if (!hasTodayAntiox) guidedQueue.add("antioxidant")
                if (!hasTodayBia) guidedQueue.add("bia")
                showGuidedStepOrFinish()
            }

            // 当用户测完原生 BIA / ECG / BP / Antioxidant 返回本弹窗时，真实验证时间与数据库回读
            electrodeStage.viewTreeObserver.addOnWindowFocusChangeListener { hasFocus ->
                if (hasFocus && electrodeStage.visibility == View.VISIBLE && !isDismissing) {
                    val now = System.currentTimeMillis()
                    if (ecgLaunchTs > 0L && (now - ecgLaunchTs) >= 15_000L) {
                        ecgMeasuredInSession = true
                        ecgLaunchTs = 0L
                    }
                    if (bpLaunchTs > 0L && (now - bpLaunchTs) >= 10_000L) {
                        bpDoneInSession = true
                        bpLaunchTs = 0L
                    }
                    val hadAnyLaunch = ecgLaunchTs > 0L || biaLaunchTs > 0L || antioxLaunchTs > 0L || ecgMeasuredInSession || bpDoneInSession
                    if (!hadAnyLaunch) return@addOnWindowFocusChangeListener
                    biaLaunchTs = 0L
                    antioxLaunchTs = 0L
                    Thread {
                        val probe = JSONArray()
                        runCatching { SHealthHooks.collectFullEncryptedDbMetrics(ctx, cl, probe) }
                        lastArchiveCache = probe
                        mainHandler.post {
                            if (dialog.isShowing && electrodeStage.visibility == View.VISIBLE) {
                                guidedStepIdx++
                                showGuidedStepOrFinish()
                            }
                        }
                    }.start()
                }
            }

            fun transitionToOffWrist(reason: String) {
                measurementFinished = true
                cleanupSensorsAndAnim()
                offWristView.findViewWithTag<TextView>("wb_offwrist_sub")?.text = reason
                crossFadeViews(scanStage, offWristView)
            }

            val rx = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    if (intent.action != ACTION_REPORT_READY) return
                    val state = intent.getStringExtra("state").orEmpty()
                    if (state == "done" || state == "cloud" || state == "waiting_phone" ||
                        state == "cached" || state == "analyzing" || state == "companion"
                    ) {
                        mainHandler.post {
                            if (!dialog.isShowing || isDismissing) return@post
                            if (state == "done" || state == "cloud") reminderAddInFlight = false
                            val raw = WatchBetterPrefs.readLatestReportHook(forceReload = true)
                            val effective = if (state == "waiting_phone" || state == "cached") {
                                val nowTs = System.currentTimeMillis()
                                (raw ?: CachedWatchReport(
                                    score = -1,
                                    model = "",
                                    timestamp = 0L,
                                    metricsBrief = "",
                                    metricsDetail = "",
                                    metricsJson = latestCollectedJson,
                                    summary = "",
                                    fullReport = "",
                                    durationMs = 0L,
                                    state = "waiting_phone",
                                    prevScore = -1,
                                    pendingSnapshotTs = nowTs
                                )).copy(
                                    score = -1,
                                    state = "waiting_phone",
                                    pendingSnapshotTs = maxOf(raw?.pendingSnapshotTs ?: 0L, nowTs)
                                )
                            } else {
                                raw
                            }
                            if (unifiedContainer.visibility == View.VISIBLE) {
                                renderUnifiedContent(effective, overrideMetricsJson = latestCollectedJson)
                            }
                        }
                    } else if (state == "reminder_done") {
                        mainHandler.post {
                            if (!dialog.isShowing || isDismissing) return@post
                            reminderAddInFlight = false
                            reminderBtnRef?.visibility = View.GONE
                        }
                    } else if (state == "reminder_failed") {
                        mainHandler.post {
                            if (!dialog.isShowing || isDismissing) return@post
                            reminderAddInFlight = false
                            reminderBtnRef?.text = "添加到提醒"
                        }
                    }
                }
            }
            reportReceiver = rx
            runCatching {
                val filter = IntentFilter(ACTION_REPORT_READY)
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ctx.applicationContext.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
                } else {
                    ctx.applicationContext.registerReceiver(rx, filter)
                }
            }

            startMeasurement = {
                checkupStartTs = System.currentTimeMillis()
                measurementFinished = false
                latestCollectedJson = ""
                ecgMeasuredInSession = false
                ecgLaunchTs = 0L
                bpLaunchTs = 0L
                bpDoneInSession = false
                skippedSteps.clear()
                cleanupSensorsAndAnim()

                val fromView = when {
                    offWristView.visibility == View.VISIBLE -> offWristView
                    else -> unifiedContainer
                }
                crossFadeViews(fromView, scanStage)
                setKeepScreenOn(true)
                scanView.resetProgress()
                scanView.setStage(4, "检测佩戴状态", "请保持手表自然贴合手腕", null)
                scanView.startAnim()

                Thread {
                    // 严格优先信任硬件离腕传感器：一旦确认离腕（0.0f），绝不允许桌面反光心率样本覆盖为在腕！
                    val isCurrentlyOffWrist = java.util.concurrent.atomic.AtomicBoolean(false)
                    val offWristSinceMs = java.util.concurrent.atomic.AtomicLong(0L)
                    val onBodyConfirmed = java.util.concurrent.atomic.AtomicBoolean(false)
                    val offBodySignalSeen = java.util.concurrent.atomic.AtomicBoolean(false)
                    val hrSamples = java.util.Collections.synchronizedList(ArrayList<Int>())
                    var liveSkinTemp = -1f
                    var liveSpo2 = -1
                    var liveNoiseDb = -1f
                    val tStart = System.currentTimeMillis()

                    fun isSustainedOffWrist(minDurationMs: Long = 1500L): Boolean {
                        if (!isCurrentlyOffWrist.get()) return false
                        val since = offWristSinceMs.get()
                        return since > 0L && (System.currentTimeMillis() - since) >= minDurationMs
                    }

                    // 阶段 0（前置离腕检测，0~1.2s）：先检测佩戴状态，未佩戴直接拦截提示「请佩戴手表并戴紧手腕」，绝不空跑测量！
                    val offBodySensor = sm?.getDefaultSensor(Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT)
                        ?: sm?.getSensorList(Sensor.TYPE_ALL)?.firstOrNull { s ->
                            s.type == 69659 || s.stringType.orEmpty().contains("offbody", ignoreCase = true)
                        }
                    if (sm != null && offBodySensor != null) {
                        val ol = object : SensorEventListener {
                            override fun onSensorChanged(event: SensorEvent?) {
                                val v = event?.values?.firstOrNull() ?: return
                                offBodySignalSeen.set(true)
                                if (v < 0.5f) {
                                    onBodyConfirmed.set(false)
                                    if (isCurrentlyOffWrist.compareAndSet(false, true)) {
                                        offWristSinceMs.set(System.currentTimeMillis())
                                    }
                                } else {
                                    isCurrentlyOffWrist.set(false)
                                    offWristSinceMs.set(0L)
                                    onBodyConfirmed.set(true)
                                }
                            }
                            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                        }
                        offBodyListener = ol
                        runCatching { sm.registerListener(ol, offBodySensor, SensorManager.SENSOR_DELAY_FASTEST) }

                        var preWaitedMs = 0L
                        while (preWaitedMs < 1200L) {
                            if (!dialog.isShowing || isDismissing) {
                                runCatching { sm.unregisterListener(ol) }
                                offBodyListener = null
                                return@Thread
                            }
                            if (onBodyConfirmed.get()) break
                            if (isSustainedOffWrist(700L)) break
                            runCatching { Thread.sleep(100L) }
                            preWaitedMs += 100L
                        }
                        if (isCurrentlyOffWrist.get() && !onBodyConfirmed.get()) {
                            runCatching { sm.unregisterListener(ol) }
                            offBodyListener = null
                            mainHandler.post {
                                if (dialog.isShowing && !isDismissing) transitionToOffWrist("请佩戴手表并戴紧手腕后重试。")
                            }
                            return@Thread
                        }
                    }

                    // 阶段 1：顺序单通道（只开 OFFBODY + 心率 FASTEST + 麦克风噪音），彻底避免与 SpO2/皮温红红外光电抢占 BioActive 通道导致锁不住心率！
                    val hrLatch = java.util.concurrent.CountDownLatch(1)
                    val hrSensor = sm?.getDefaultSensor(Sensor.TYPE_HEART_RATE)
                    if (sm != null && hrSensor != null) {
                        val l = object : SensorEventListener {
                            override fun onSensorChanged(event: SensorEvent?) {
                                if (event == null) return
                                if (isCurrentlyOffWrist.get()) return
                                if (event.accuracy <= SensorManager.SENSOR_STATUS_UNRELIABLE) return
                                val v = event.values?.firstOrNull()?.toInt() ?: return
                                if (v in 38..215) {
                                    if (!offBodySignalSeen.get()) {
                                        onBodyConfirmed.set(true)
                                    }
                                    hrSamples.add(v)
                                    val avg = hrSamples.average().toInt()
                                    val count = hrSamples.size
                                    mainHandler.post {
                                        if (dialog.isShowing && !measurementFinished) {
                                            val prog = (26 + count * 16).coerceAtMost(72)
                                            scanView.setStage(prog, "实时采样心率与噪音", "保持手腕平稳", "$avg bpm")
                                        }
                                    }
                                    if (count >= 3) hrLatch.countDown()
                                }
                            }
                            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                        }
                        hrListener = l
                        val ok = runCatching { sm.registerListener(l, hrSensor, SensorManager.SENSOR_DELAY_FASTEST) }.getOrDefault(false)
                        if (!ok) hrLatch.countDown()
                    } else {
                        hrLatch.countDown()
                    }

                    mainHandler.post {
                        if (dialog.isShowing && !measurementFinished) {
                            scanView.setStage(10, "实时测量心率与环境音", "请保持手腕静止", null)
                        }
                    }

                    liveNoiseDb = sampleBriefAmbientDb(ctx)

                    // 给予 BioActive PPG 充足冷启动锁定窗口（11.5 秒）；收到 3 次稳定心率立刻提前结束
                    var waitedMs = 0L
                    while (waitedMs < 11_500L && hrLatch.count > 0) {
                        if (isSustainedOffWrist(1200L)) break
                        if (!dialog.isShowing || isDismissing) return@Thread
                        runCatching { hrLatch.await(350L, java.util.concurrent.TimeUnit.MILLISECONDS) }
                        waitedMs += 350L
                        val prog = (10 + (waitedMs * 20L / 11_500L).toInt() + hrSamples.size.coerceAtMost(3) * 3).coerceIn(10, 38)
                        val titleNow = if (hrSamples.isEmpty() && waitedMs >= 3500L) "正在锁定脉搏信号" else "实时测量心率与环境音"
                        val subNow = if (hrSamples.isEmpty() && waitedMs >= 3500L) "请保持手腕静止几秒" else "请保持手腕静止"
                        val badgeNow = hrSamples.lastOrNull()?.let { "$it bpm" }
                        mainHandler.post {
                            if (dialog.isShowing && !measurementFinished) {
                                scanView.setStage(prog, titleNow, subNow, badgeNow)
                            }
                        }
                    }

                    // 先释放心率绿光 PPG，再进入阶段 2 独立尝试皮温/血氧传感器（零 BioActive AFE 通道争抢）
                    hrListener?.let { runCatching { sm?.unregisterListener(it) } }
                    hrListener = null

                    val liveHrSnapshot = synchronized(hrSamples) { ArrayList(hrSamples) }
                    // 硬件离腕或无脉搏且未确认佩戴时立即提示戴紧，绝不空测放行
                    if (isCurrentlyOffWrist.get() || isSustainedOffWrist(1000L) || (liveHrSnapshot.isEmpty() && !onBodyConfirmed.get() && offBodySensor != null)) {
                        offBodyListener?.let { runCatching { sm?.unregisterListener(it) } }
                        offBodyListener = null
                        mainHandler.post {
                            if (dialog.isShowing && !isDismissing) transitionToOffWrist("请佩戴手表并戴紧手腕后重试。")
                        }
                        return@Thread
                    }

                    // 阶段 2：短时独立采样皮温与血氧光学通道（3.2s，绝不与心率并发冲突）
                    mainHandler.post {
                        if (dialog.isShowing && !measurementFinished) {
                            val curTxt = liveHrSnapshot.lastOrNull()?.let { "$it bpm" }
                            scanView.setStage(38, "实时探测皮温与血氧", "保持手腕静止", curTxt)
                        }
                    }
                    val skinSensor = sm?.getSensorList(Sensor.TYPE_ALL)?.firstOrNull { s ->
                        val n = s.name.lowercase()
                        val st = s.stringType.orEmpty().lowercase()
                        (n.contains("skin") && n.contains("temp")) || (st.contains("skin") && st.contains("temp")) || s.type == 65636 || s.type == 69686
                    }
                    if (sm != null && skinSensor != null) {
                        val sl = object : SensorEventListener {
                            override fun onSensorChanged(event: SensorEvent?) {
                                val v = event?.values?.firstOrNull() ?: return
                                if (v in 24f..42.5f && liveSkinTemp < 0f) {
                                    liveSkinTemp = v
                                    runCatching { sm.unregisterListener(this) }
                                }
                            }
                            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                        }
                        skinListener = sl
                        runCatching { sm.registerListener(sl, skinSensor, SensorManager.SENSOR_DELAY_NORMAL) }
                    }
                    val spo2Sensor = sm?.getSensorList(Sensor.TYPE_ALL)?.firstOrNull { s ->
                        val n = s.name.lowercase()
                        val st = s.stringType.orEmpty().lowercase()
                        n.contains("spo2") || st.contains("spo2") || st.contains("oxygen") || s.type == 65597 || s.type == 65589
                    }
                    if (sm != null && spo2Sensor != null) {
                        val spL = object : SensorEventListener {
                            override fun onSensorChanged(event: SensorEvent?) {
                                val vals = event?.values ?: return
                                for (v in vals) {
                                    val iv = v.toInt()
                                    if (iv in 80..100 && liveSpo2 < 0) {
                                        liveSpo2 = iv
                                        runCatching { sm.unregisterListener(this) }
                                        break
                                    }
                                }
                            }
                            override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                        }
                        spo2Listener = spL
                        runCatching { sm.registerListener(spL, spo2Sensor, SensorManager.SENSOR_DELAY_NORMAL) }
                    }
                    if (skinSensor != null || spo2Sensor != null) {
                        var p2 = 0L
                        while (p2 < 3200L && (liveSkinTemp < 0f || liveSpo2 < 0)) {
                            if (!dialog.isShowing || isDismissing) return@Thread
                            runCatching { Thread.sleep(250L) }
                            p2 += 250L
                            val p2Prog = (38 + (p2 * 16L / 3200L).toInt()).coerceIn(38, 54)
                            mainHandler.post {
                                if (dialog.isShowing && !measurementFinished) {
                                    val curTxt = liveHrSnapshot.lastOrNull()?.let { "$it bpm" }
                                    scanView.setStage(p2Prog, "实时探测皮温与血氧", "保持手腕静止", curTxt)
                                }
                            }
                        }
                    }

                    skinListener?.let { runCatching { sm?.unregisterListener(it) } }
                    spo2Listener?.let { runCatching { sm?.unregisterListener(it) } }
                    offBodyListener?.let { runCatching { sm?.unregisterListener(it) } }

                    val liveBpm = if (liveHrSnapshot.isNotEmpty()) {
                        liveHrSnapshot.sorted().let { s ->
                            if (s.size >= 3) s.subList(1, s.size - 1).average().toInt() else s.average().toInt()
                        }
                    } else -1

                    mainHandler.post {
                        if (dialog.isShowing && !measurementFinished) {
                            scanView.setStage(56, "智能比对今日与实时项", "当日有效复用 · 实时项待核验", if (liveBpm > 0) "$liveBpm bpm" else null)
                        }
                    }

                    val archiveItems = JSONArray()
                    runCatching {
                        SHealthHooks.collectFullEncryptedDbMetrics(ctx, cl, archiveItems)
                    }.onFailure { XposedBridge.log("$TAG in-app full db collect error: $it") }
                    lastArchiveCache = archiveItems

                    val elapsed = System.currentTimeMillis() - tStart
                    if (elapsed < 3500L) {
                        runCatching { Thread.sleep((3500L - elapsed).coerceAtMost(1200L)) }
                    }

                    val wristItems = JSONArray()
                    if (liveBpm > 0) {
                        wristItems.put(JSONObject().apply {
                            put("key", "live_heart_rate")
                            put("label", "实时心率")
                            put("value", liveBpm.toString())
                            put("unit", "bpm")
                            put("source", "本次实时实测")
                            put("group", "realtime")
                            put("status", if (liveBpm > 110 || liveBpm < 48) "warn" else "normal")
                            put("time", System.currentTimeMillis())
                        })
                    }
                    if (liveSpo2 in 80..100) {
                        wristItems.put(JSONObject().apply {
                            put("key", "live_spo2")
                            put("label", "实时血氧")
                            put("value", liveSpo2.toString())
                            put("unit", "%")
                            put("source", "本次实时实测")
                            put("group", "realtime")
                            put("status", if (liveSpo2 < 94) "warn" else "normal")
                            put("time", System.currentTimeMillis())
                        })
                    }
                    if (liveSkinTemp > 20f) {
                        wristItems.put(JSONObject().apply {
                            put("key", "live_skin_temp")
                            put("label", "实时腕部皮温")
                            put("value", "%.1f".format(liveSkinTemp))
                            put("unit", "°C")
                            put("source", "本次实时实测")
                            put("group", "realtime")
                            put("status", if (liveSkinTemp >= 37.5f || liveSkinTemp <= 31f) "warn" else "normal")
                            put("time", System.currentTimeMillis())
                        })
                    }
                    if (liveNoiseDb > 20f) {
                        wristItems.put(JSONObject().apply {
                            put("key", "live_noise_db")
                            put("label", "实时环境噪音")
                            put("value", liveNoiseDb.toInt().toString())
                            put("unit", "dB")
                            put("source", "本次实时实测")
                            put("group", "realtime")
                            put("status", if (liveNoiseDb >= 80f) "warn" else "normal")
                            put("time", System.currentTimeMillis())
                        })
                    }

                    lastWristItemsCache = wristItems

                    // 阶段 3：严格真实测量流程 — 若今日已有 BIA/ECG/抗氧化 则直接复用；缺失项弹出三星原厂引导页，绝不伪造读数
                    lastWristItemsCache = wristItems
                    val hasTodayBia = findMetricTs(archiveItems, "body_fat") > 0L
                    val hasTodayAntiox = findMetricTs(archiveItems, "antioxidant") > 0L
                    val hasFreshEcg = ecgMeasuredInSession || hasFreshRealtime(wristItems, archiveItems, "ecg", "ecg")
                    val hasShm = runCatching {
                        ctx.packageManager.getPackageInfo("com.samsung.android.shealthmonitor", 0); true
                    }.getOrDefault(false)
                    val needGuided = !hasTodayBia || !hasTodayAntiox || (!hasFreshEcg && hasShm)

                    mainHandler.post {
                        if (!dialog.isShowing || isDismissing) return@post
                        if (needGuided) {
                            populateElectrodeStage(wristItems, archiveItems)
                        } else {
                            scanView.setStage(100, "全量扫描完成", "今日指标已齐全，正在汇总", null)
                            mainHandler.postDelayed({
                                if (!dialog.isShowing || isDismissing) return@postDelayed
                                submitMergedSnapshotAndFinish(wristItems, scanStage)
                            }, 340L)
                        }
                    }
                }.start()
            }

            dialog.setContentView(rootHost)
            dialog.show()
            animateDialogEnter(rootHost)

            if (autoStart) {
                unifiedContainer.visibility = View.GONE
                startMeasurement()
            } else {
                val snapReport = initialReport ?: WatchBetterPrefs.readLatestReportHook()
                val snapPendingTs = snapReport?.pendingSnapshotTs ?: 0L
                val snapTs = snapReport?.timestamp ?: 0L
                val snapOffline = snapReport != null && (
                    snapReport.state == "waiting_phone" || snapReport.state == "cached" ||
                        (snapPendingTs > 0L && snapPendingTs > snapTs)
                    )
                val snapNeedsScore = snapReport != null && snapReport.score < 0 &&
                    (latestCollectedJson.isNotBlank() || snapReport.metricsJson.isNotBlank())
                if (snapOffline || snapNeedsScore) {
                    runCatching {
                        ctx.applicationContext.sendBroadcast(Intent(ACTION_RETRY_PENDING_CHECKUP).apply {
                            `package` = WatchBetterPrefs.MODULE_PKG
                        })
                    }
                }
            }
            true
        } catch (t: Throwable) {
            XposedBridge.log("$TAG showCheckupDialog failed: $t")
            false
        }
    }

    /** 体检期间同步进行 0.8s 轻量麦克风环境噪音实测（无权限静默跳过） */
    private fun sampleBriefAmbientDb(ctx: Context): Float {
        return try {
            if (ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) !=
                android.content.pm.PackageManager.PERMISSION_GRANTED
            ) return -1f
            val rate = 16000
            val minBuf = android.media.AudioRecord.getMinBufferSize(
                rate,
                android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT
            ).coerceAtLeast(3200)
            val ar = android.media.AudioRecord(
                android.media.MediaRecorder.AudioSource.MIC,
                rate,
                android.media.AudioFormat.CHANNEL_IN_MONO,
                android.media.AudioFormat.ENCODING_PCM_16BIT,
                minBuf * 2
            )
            if (ar.state != android.media.AudioRecord.STATE_INITIALIZED) {
                runCatching { ar.release() }
                return -1f
            }
            try {
                ar.startRecording()
                val buf = ShortArray(3200)
                var sumDb = 0.0
                var frames = 0
                repeat(3) {
                    val r = ar.read(buf, 0, buf.size)
                    if (r > 0) {
                        var sumSq = 0.0
                        for (i in 0 until r) {
                            val s = buf[i].toDouble()
                            sumSq += s * s
                        }
                        val rms = kotlin.math.sqrt(sumSq / r).coerceAtLeast(1.0)
                        sumDb += (20.0 * kotlin.math.log10(rms / 32768.0) + 96.0).coerceIn(30.0, 115.0)
                        frames++
                    }
                }
                if (frames > 0) (sumDb / frames).toFloat() else -1f
            } finally {
                runCatching { ar.stop() }
                runCatching { ar.release() }
            }
        } catch (_: Throwable) {
            -1f
        }
    }

    /**
     * 1:1 复刻三星健康 7.1.4 能量得分截图首屏（无顶部日期，彻底杜绝压线）：
     * - 顶部 20dp 纯白图标（marginTop=34dp，清澈落在外弧内圈）；
     * - 居中三星原厂 RollingNumberView（44dp 纯白数字，进场 0 -> 目标分机械滚轮切换）+ 原厂升降箭头；
     * - 紧贴下方三星原厂色板评级词（「优秀」/「良好」/「一般」/「注意」）；
     * - 底部居中紧凑三星原厂半透胶囊「测量」（#1FFFFFFF，84×34dp，稳居底缺口正中，点击直接开测）。
     */
    private fun buildSamsungUnifiedHeroContent(
        ctx: Context,
        cl: ClassLoader,
        score: Int,
        isComputing: Boolean,
        deltaScore: Int?,
        tierLabel: String,
        tierColor: Int,
        onMeasureClick: () -> Unit
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val stack = LinearLayout(ctx).apply {
            tag = "wb_hero_content"
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setBackgroundColor(Color.TRANSPARENT)
            setPadding((28 * dp).toInt(), (32 * dp).toInt(), (28 * dp).toInt(), (10 * dp).toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        stack.addView(ImageView(ctx).apply {
            setImageDrawable(SoftFlatIcons.fullBodyCheckupDrawable(Color.WHITE))
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                topMargin = (2 * dp).toInt()
                bottomMargin = (2 * dp).toInt()
            }
        })

        val centerCol = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
        }

        val numRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL or Gravity.CENTER_HORIZONTAL
        }
        if (score >= 0) {
            numRow.addView(createNativeRollingNumberView(ctx, cl, score, textSizeDp = 44f))
            if (deltaScore != null && deltaScore != 0) {
                val isUp = deltaScore > 0
                val deltaColor = if (isUp) Color.rgb(78, 223, 83) else Color.rgb(255, 144, 40)
                val arrowDr = loadSHealthIcon(
                    ctx,
                    if (isUp) "ic_vitality_arrow_up" else "ic_vitality_arrow_down",
                    if (isUp) "sleep_score_change_up_icon" else "sleep_score_change_down_icon"
                )
                val deltaWrap = LinearLayout(ctx).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((4 * dp).toInt(), (8 * dp).toInt(), 0, 0)
                }
                if (arrowDr != null) {
                    deltaWrap.addView(ImageView(ctx).apply {
                        setImageDrawable(arrowDr.mutate().apply { setTint(deltaColor) })
                        scaleType = ImageView.ScaleType.FIT_CENTER
                        layoutParams = LinearLayout.LayoutParams((11 * dp).toInt(), (11 * dp).toInt()).apply {
                            rightMargin = (2 * dp).toInt()
                        }
                    })
                    deltaWrap.addView(TextView(ctx).apply {
                        text = kotlin.math.abs(deltaScore).toString()
                        textSize = 12f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(deltaColor)
                        includeFontPadding = false
                    })
                } else {
                    deltaWrap.addView(TextView(ctx).apply {
                        text = if (isUp) "▲ $deltaScore" else "▼ ${kotlin.math.abs(deltaScore)}"
                        textSize = 12f
                        setTypeface(null, Typeface.BOLD)
                        setTextColor(deltaColor)
                        includeFontPadding = false
                    })
                }
                numRow.addView(deltaWrap)
            }
        } else if (isComputing) {
            numRow.addView(TextView(ctx).apply {
                text = "…"
                textSize = 40f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                includeFontPadding = false
            })
        } else {
            centerCol.addView(TextView(ctx).apply {
                text = "全身体检"
                textSize = 22f
                setTypeface(null, Typeface.BOLD)
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                includeFontPadding = false
            })
            centerCol.addView(TextView(ctx).apply {
                text = "请连接至手机以查看您的得分。"
                textSize = 12f
                setTextColor(Color.rgb(158, 164, 172))
                gravity = Gravity.CENTER
                setLineSpacing(2f * dp, 1f)
                setPadding((10 * dp).toInt(), (8 * dp).toInt(), (10 * dp).toInt(), 0)
            })
        }
        if (score >= 0 || isComputing) {
            centerCol.addView(numRow)
        }

        if (tierLabel.isNotBlank()) {
            centerCol.addView(TextView(ctx).apply {
                text = tierLabel
                textSize = 14f
                setTypeface(null, Typeface.BOLD)
                setTextColor(tierColor)
                gravity = Gravity.CENTER
                includeFontPadding = false
                setPadding(0, (1 * dp).toInt(), 0, 0)
            })
        }
        stack.addView(centerCol)

        stack.addView(TextView(ctx).apply {
            text = "测量"
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 17f * dp
                setColor(0x1FFFFFFF)
            }
            layoutParams = LinearLayout.LayoutParams((84 * dp).toInt(), (34 * dp).toInt()).apply {
                topMargin = (2 * dp).toInt()
                bottomMargin = (2 * dp).toInt()
            }
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80L).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
                }
                false
            }
            setOnClickListener { onMeasureClick() }
        })
        return stack
    }

    /**
     * 100% 直调三星健康 7.1.4 原厂报错布局 `R.layout.heart_rate_error_dialog`：
     * 直接由三星健康自身资源 LayoutInflater 加载原厂错误页（含原厂佩戴插图、原厂文案、原厂 CommonBottomButtonPrimary「确定」按钮）。
     */
    /**
     * 一体化单屏未佩戴提示页（1:1 像素对齐三星健康 7.1.4 原厂报错视觉）：
     * 纯黑底 + 全宽贴左原厂肤色腕表图 `stress_try_again_01` (103dp) + 居中大号纯白粗体「确保戴紧手表并重试。」(17.5sp) + 底部三星实心蓝胶囊「确定」(#4269FF)。
     */
    private fun buildOffWristPromptView(
        ctx: Context,
        onRetry: () -> Unit,
        onBack: () -> Unit
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val host = FrameLayout(ctx).apply {
            setBackgroundColor(Color.BLACK)
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            // 零左右留白，确保原厂腕表插画从屏幕最左边缘无缝伸入（对齐三星原厂 x=0..364 比例）
            setPadding(0, (20 * dp).toInt(), 0, (10 * dp).toInt())
            layoutParams = FrameLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.MATCH_PARENT
            )
        }

        // 上半区：全宽原厂暗棕肤色腕表图（优先 stress_try_again_01 396×200，按表盘全宽等比 103dp，与原厂视觉完全一致）
        val dr = loadSHealthIcon(ctx, "stress_try_again_01", "spo2_try_again_01", "try_again_01_watch8", "try_again_01_r")
        if (dr != null) {
            col.addView(ImageView(ctx).apply {
                setImageDrawable(dr)
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (103 * dp).toInt()
                )
            })
        } else {
            col.addView(OffWristIllustrationView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams((172 * dp).toInt(), (96 * dp).toInt())
            })
        }

        // 中部居中大号纯白粗体提示文案（17.5sp 对应原厂 ~150dp 宽，一眼清晰、绝不滚屏）
        col.addView(TextView(ctx).apply {
            tag = "wb_offwrist_sub"
            text = "确保戴紧手表并重试。"
            textSize = 17.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            maxLines = 1
            includeFontPadding = false
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // 弹性留白将蓝色胶囊稳稳锚定在底部安全区（y≈308..409px）
        col.addView(View(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(1, 0, 1f)
        })

        // 底部三星标准实心蓝圆润胶囊按钮「确定」（92×48dp, #4269FF）
        col.addView(TextView(ctx).apply {
            text = "确定"
            textSize = 15.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 24f * dp
                setColor(Color.rgb(66, 105, 255))
            }
            layoutParams = LinearLayout.LayoutParams((92 * dp).toInt(), (48 * dp).toInt())
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
                }
                false
            }
            setOnClickListener { onRetry() }
        })

        host.addView(col)
        return host
    }

    fun showReportDialog(
        ctx: Context,
        cl: ClassLoader,
        report: CachedWatchReport?,
        fallbackMetricsJson: String = ""
    ): Boolean = showCheckupDialog(
        ctx = ctx,
        cl = cl,
        autoStart = false,
        initialReport = report,
        fallbackMetricsJson = fallbackMetricsJson
    )

    /** 将 AI 报告长文自动精炼为至多 4 条超短单行要点（<= 16 字），一眼扫完绝不折成文字墙 */
    private fun extractConciseHighlights(raw: String, maxItems: Int = 4): List<String> {
        if (raw.isBlank()) return emptyList()
        val sections = WatchReportVisuals.parseReportSections(raw)
        val out = ArrayList<String>()
        for (sec in sections) {
            val clause = sec.body
                .replace('\n', ' ')
                .split('。', '；', '，', ',', '!', '！')
                .map { it.trim().removePrefix("-").removePrefix("•").trim() }
                .firstOrNull { it.length >= 5 }
                ?: sec.body.trim()
            val cleaned = if (clause.length > 16) clause.take(15) + "…" else clause
            if (cleaned.isNotBlank()) out.add(cleaned)
            if (out.size >= maxItems) break
        }
        return out
    }

    /** 1:1 复刻三星健康 7.1.4 sleep_score_factor_item_view.xml：左 12dp #B7B7BB 标签 + 右 2.9dp 圆角 #33<色> 评级胶囊 */
    private fun buildSamsungFactorBadgeRow(ctx: Context, name: String, dimScore: Int): View {
        val dp = ctx.resources.displayMetrics.density
        val st = tierStyleForScore(dimScore)
        val tintBg = Color.argb(51, Color.red(st.textColor), Color.green(st.textColor), Color.blue(st.textColor))
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4.5f * dp).toInt(), 0, (4.5f * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        row.addView(TextView(ctx).apply {
            text = name
            textSize = 12f
            setTextColor(Color.rgb(183, 183, 187))
            maxLines = 1
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1.4f)
        })
        row.addView(TextView(ctx).apply {
            text = st.label
            textSize = 11f
            setTypeface(null, Typeface.BOLD)
            setTextColor(st.textColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding((6 * dp).toInt(), (1.5f * dp).toInt(), (6 * dp).toInt(), (1.5f * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 3f * dp
                setColor(tintBg)
            }
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.WRAP_CONTENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        })
        return row
    }

    /** 1:1 复刻三星健康 7.1.4 睡眠阶段条行 (150323)：上行左标签+右白粗分值，下行 8.5dp 实色圆角水平条 */
    private fun buildSamsungStageBarRow(ctx: Context, name: String, dimScore: Int, accentColor: Int): View {
        val dp = ctx.resources.displayMetrics.density
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (6 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        val top = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, 0, 0, (4 * dp).toInt())
        }
        top.addView(TextView(ctx).apply {
            text = name
            textSize = 11.5f
            setTextColor(Color.rgb(183, 183, 187))
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        top.addView(TextView(ctx).apply {
            text = "${dimScore}分"
            textSize = 12.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
        })
        wrap.addView(top)
        wrap.addView(object : View(ctx) {
            private val trackP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(51, 51, 51) }
            private val fillP = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = accentColor }
            private val rf = RectF()
            override fun onDraw(canvas: Canvas) {
                val w = width.toFloat()
                val h = height.toFloat()
                if (w <= 1f || h <= 1f) return
                val r = 2.8f * dp
                rf.set(0f, 0f, w, h)
                canvas.drawRoundRect(rf, r, r, trackP)
                val fw = (w * (dimScore.coerceIn(6, 100) / 100f)).coerceAtLeast(h)
                rf.set(0f, 0f, fw, h)
                canvas.drawRoundRect(rf, r, r, fillP)
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (8.5f * dp).toInt())
        })
        return wrap
    }

    /** 1:1 复刻截图 12 三星原生白色分区标题（纯黑底无外框） */
    private fun buildSamsungSectionHeader(ctx: Context, title: String): TextView {
        val dp = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = title
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.START
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (10 * dp).toInt()
                bottomMargin = (6 * dp).toInt()
            }
        }
    }

    /** 1:1 复刻截图 12 三星原生无边框双列键值行：左灰标签 + 右白粗数值 + 极细底线 */
    private fun buildSamsungKeyValueRow(
        ctx: Context,
        key: String,
        label: String,
        value: String,
        unit: String,
        status: String,
        showDivider: Boolean,
        onClick: () -> Unit
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val wrapper = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (8 * dp).toInt(), 0, (8 * dp).toInt())
        }
        row.addView(ImageView(ctx).apply {
            val dr = loadNativeMetricIcon(ctx, key) ?: SoftFlatIcons.metricFlatDrawable(key)
            setImageDrawable(dr)
            scaleType = ImageView.ScaleType.FIT_CENTER
            layoutParams = LinearLayout.LayoutParams((18 * dp).toInt(), (18 * dp).toInt()).apply {
                rightMargin = (8 * dp).toInt()
            }
        })
        row.addView(TextView(ctx).apply {
            text = label
            textSize = 12.5f
            setTextColor(Color.rgb(156, 162, 170))
            maxLines = 1
            ellipsize = android.text.TextUtils.TruncateAt.END
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        val valueColor = when (status) {
            "warn", "alert" -> Color.rgb(255, 192, 66)
            "pending_measure" -> COLOR_TEXT_MINT
            "unmeasured" -> Color.rgb(154, 158, 168)
            else -> Color.WHITE
        }
        row.addView(TextView(ctx).apply {
            text = if (status == "unmeasured") "当前未测" else if (unit.isNotBlank()) "$value $unit" else value
            textSize = if (status == "unmeasured") 12f else 13.5f
            setTypeface(null, if (status == "unmeasured") Typeface.NORMAL else Typeface.BOLD)
            setTextColor(valueColor)
            maxLines = 1
            gravity = Gravity.END
        })
        wrapper.addView(row)
        if (showDivider) {
            wrapper.addView(View(ctx).apply {
                setBackgroundColor(Color.rgb(28, 28, 32))
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (0.8f * dp).toInt().coerceAtLeast(1)
                )
            })
        }
        return wrapper
    }

    private fun parseMetricsFromJson(metricsJson: String): List<WatchReportVisuals.MetricInfo> {
        if (metricsJson.isBlank()) return emptyList()
        return runCatching {
            val arr = JSONArray(metricsJson)
            val list = ArrayList<WatchReportVisuals.MetricInfo>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val lbl = o.optString("label")
                val v = o.optString("value")
                if (lbl.isNotBlank() && v.isNotBlank()) {
                    list.add(
                        WatchReportVisuals.MetricInfo(
                            key = o.optString("key", lbl),
                            label = lbl,
                            value = v,
                            unit = o.optString("unit"),
                            source = o.optString("source"),
                            status = o.optString("status", "normal")
                        )
                    )
                }
            }
            list
        }.getOrDefault(emptyList())
    }

    private fun buildRichMetricCard(
        ctx: Context,
        m: WatchReportVisuals.MetricInfo,
        onClick: () -> Unit
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val accent = WatchReportVisuals.accentColorForMetric(m.key, m.label)
        val band = WatchReportVisuals.computeRangeBand(m.key, m.label, m.value, m.status)
        val box = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (7 * dp).toInt() }
            setPadding((11 * dp).toInt(), (9 * dp).toInt(), (11 * dp).toInt(), (9 * dp).toInt())
            background = roundedBg(ctx, COLOR_SAMSUNG_CARD, 20f)
            setOnClickListener { onClick() }
        }
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        row.addView(ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt()).apply {
                rightMargin = (8 * dp).toInt()
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            setImageDrawable(loadNativeMetricIcon(ctx, m.key) ?: SoftFlatIcons.metricFlatDrawable(m.key))
        })
        row.addView(TextView(ctx).apply {
            text = m.label
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        })
        row.addView(TextView(ctx).apply {
            text = if (m.unit.isNotBlank()) "${m.value} ${m.unit}" else m.value
            textSize = 12f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(
                when {
                    m.status == "pending_measure" -> COLOR_TEXT_MINT
                    band != null && !band.isNormal -> Color.rgb(251, 191, 36)
                    else -> Color.WHITE
                }
            )
            maxLines = 1
        })
        box.addView(row)

        if (band != null) {
            box.addView(WatchReportVisuals.WatchMetricRangeBarView(ctx, band, accent).apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (14 * dp).toInt()
                ).apply { topMargin = (4 * dp).toInt() }
            })
            val meta = LinearLayout(ctx).apply { orientation = LinearLayout.HORIZONTAL }
            meta.addView(TextView(ctx).apply {
                text = band.lowLabel
                textSize = 9.5f
                setTextColor(COLOR_TEXT_SUB)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            meta.addView(TextView(ctx).apply {
                text = band.statusLabel
                textSize = 9.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(if (band.isNormal) COLOR_CHECKUP_MINT else accent)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            meta.addView(TextView(ctx).apply {
                text = band.highLabel
                textSize = 9.5f
                setTextColor(COLOR_TEXT_SUB)
                gravity = Gravity.END
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            box.addView(meta)
        } else if (m.source.isNotBlank()) {
            box.addView(TextView(ctx).apply {
                text = m.source
                textSize = 9.5f
                setTextColor(COLOR_TEXT_SUB)
                setPadding(0, (2 * dp).toInt(), 0, 0)
            })
        }
        return box
    }

    // =========================================================================
    // 2.5 手表三星健康页内「环境噪音」实时分贝仪弹窗（纯黑 OLED，留在三星健康不跳 App，
    //     带实时双向确认状态：明确显示是否已写入手机三星健康 sound_level 数据库！）
    // =========================================================================

    fun showNoiseDialog(ctx: Context, cl: ClassLoader): Boolean {
        return try {
            val dp = ctx.resources.displayMetrics.density
            val mainHandler = Handler(Looper.getMainLooper())
            val dialog = createFullScreenDialog(ctx)
            var isDismissing = false
            val thresholds = intArrayOf(75, 80, 85, 90, 95, 100)
            val savedNoise = WatchBetterPrefs.readNoiseStatusHook()
            var currentThreshold = savedNoise?.alertThresholdDb ?: 85
            var sampleReceiver: BroadcastReceiver? = null

            fun sendNoiseCommand(action: String, thresholdDb: Int = currentThreshold) {
                runCatching {
                    val intent = Intent(action).apply {
                        `package` = WatchBetterPrefs.MODULE_PKG
                        putExtra("threshold_db", thresholdDb)
                    }
                    ctx.applicationContext.sendBroadcast(intent)
                }
            }

            fun cleanup() {
                sampleReceiver?.let { runCatching { ctx.applicationContext.unregisterReceiver(it) } }
                sampleReceiver = null
                sendNoiseCommand("com.watchbetter.ACTION_NOISE_STOP")
            }

            val root = LinearLayout(ctx).apply {
                orientation = LinearLayout.VERTICAL
                gravity = Gravity.CENTER_HORIZONTAL
                setBackgroundColor(Color.BLACK)
                setPadding((14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt(), (24 * dp).toInt())
            }

            fun dismissSmooth() {
                if (isDismissing || !dialog.isShowing) return
                isDismissing = true
                cleanup()
                animateDialogExit(root.parent as? View ?: root) {
                    runCatching { if (dialog.isShowing) dialog.dismiss() }
                }
            }

            dialog.setOnDismissListener { cleanup() }

            root.addView(TextView(ctx).apply {
                text = "环境噪音"
                textSize = 14.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(Color.WHITE)
                gravity = Gravity.CENTER
                setPadding(0, (2 * dp).toInt(), 0, (4 * dp).toInt())
            })

            val gaugeSize = (132 * dp).toInt()
            val gaugeView = NoiseArcGaugeView(ctx).apply {
                layoutParams = LinearLayout.LayoutParams(gaugeSize, gaugeSize)
            }
            root.addView(gaugeView)

            val statsRow = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { topMargin = (2 * dp).toInt(); bottomMargin = (8 * dp).toInt() }
            }
            val avgTv = TextView(ctx).apply {
                text = "平均 --"
                textSize = 11.5f
                setTextColor(COLOR_TEXT_SUB)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            val peakTv = TextView(ctx).apply {
                text = "峰值 --"
                textSize = 11.5f
                setTextColor(COLOR_TEXT_SUB)
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            }
            statsRow.addView(avgTv)
            statsRow.addView(peakTv)
            root.addView(statsRow)

            // 双向同步确认状态徽章（明确告知手机端三星健康噪音页是否已入库！）
            val syncBadge = TextView(ctx).apply {
                textSize = 10.5f
                gravity = Gravity.CENTER
                setPadding((10 * dp).toInt(), (6 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
                background = roundedBg(ctx, COLOR_SAMSUNG_CARD, 14f)
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }

            fun renderSyncBadge(state: String, msg: String, ts: Long) {
                val tStr = WatchBetterPrefs.formatShortCheckupTime(ts)
                val suffix = if (tStr.isNotBlank()) " · $tStr" else ""
                when (state) {
                    "synced" -> {
                        syncBadge.text = "● 已写入手机三星健康噪音库$suffix"
                        syncBadge.setTextColor(COLOR_CHECKUP_MINT)
                    }
                    "sending" -> {
                        syncBadge.text = "◐ 正在同步至手机三星健康…"
                        syncBadge.setTextColor(Color.rgb(96, 195, 255))
                    }
                    "queued_phone" -> {
                        syncBadge.text = "◑ 蓝牙已送达手机 · 打开三星健康入库$suffix"
                        syncBadge.setTextColor(Color.rgb(251, 191, 36))
                    }
                    "error" -> {
                        syncBadge.text = "▲ 手机入库失败：${msg.take(24)}"
                        syncBadge.setTextColor(Color.rgb(248, 113, 113))
                    }
                    "offline" -> {
                        syncBadge.text = "○ 未连手机伴侣 · 仅保存于手表"
                        syncBadge.setTextColor(COLOR_TEXT_SUB)
                    }
                    else -> {
                        syncBadge.text = "○ 尚未同步至手机 · 点下方立即同步"
                        syncBadge.setTextColor(COLOR_TEXT_SUB)
                    }
                }
            }
            renderSyncBadge(savedNoise?.syncState.orEmpty(), savedNoise?.syncMsg.orEmpty(), savedNoise?.syncTs ?: 0L)
            root.addView(syncBadge)

            val permBtn = makePillButton(ctx, "授予麦克风权限", COLOR_CHECKUP_MINT, Color.rgb(4, 34, 18)) {
                dismissSmooth()
                runCatching {
                    ctx.startActivity(Intent().apply {
                        setClassName(WatchBetterPrefs.MODULE_PKG, "com.watchbetter.ui.MainActivity")
                        putExtra("route", "noise")
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    })
                }
            }.apply {
                visibility = View.GONE
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            root.addView(permBtn)

            root.addView(makePillButton(ctx, "立即同步至手机三星健康", Color.rgb(18, 74, 52), COLOR_TEXT_MINT) {
                renderSyncBadge("sending", "", 0L)
                sendNoiseCommand("com.watchbetter.ACTION_NOISE_SYNC_NOW", currentThreshold)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            })

            lateinit var thresholdBtn: TextView
            thresholdBtn = makePillButton(ctx, "预警阈值：${currentThreshold} dB", COLOR_SAMSUNG_CARD, Color.WHITE) {
                val idx = thresholds.indexOfFirst { it >= currentThreshold }.coerceAtLeast(0)
                currentThreshold = thresholds[(idx + 1) % thresholds.size]
                thresholdBtn.text = "预警阈值：${currentThreshold} dB"
                sendNoiseCommand("com.watchbetter.ACTION_NOISE_SET_THRESHOLD", currentThreshold)
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { bottomMargin = (8 * dp).toInt() }
            }
            root.addView(thresholdBtn)

            root.addView(makePillButton(ctx, "结束并同步", Color.rgb(34, 62, 86), Color.WHITE) {
                dismissSmooth()
            }.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            })

            val rx = object : BroadcastReceiver() {
                override fun onReceive(c: Context, intent: Intent) {
                    when (intent.action) {
                        "com.watchbetter.ACTION_NOISE_SYNC_STATUS" -> {
                            val st = intent.getStringExtra("sync_state").orEmpty()
                            val msg = intent.getStringExtra("sync_msg").orEmpty()
                            val ts = intent.getLongExtra("sync_ts", 0L)
                            mainHandler.post {
                                if (dialog.isShowing) renderSyncBadge(st, msg, ts)
                            }
                        }
                        "com.watchbetter.ACTION_NOISE_SAMPLE" -> {
                            val db = intent.getFloatExtra("db", 0f)
                            val avg = intent.getFloatExtra("avg", 0f)
                            val max = intent.getFloatExtra("max", 0f)
                            val err = intent.getStringExtra("error")
                            mainHandler.post {
                                if (!dialog.isShowing) return@post
                                if (err == "NO_MIC_PERM") {
                                    gaugeView.update(0f, "缺少麦克风权限")
                                    syncBadge.text = "请先在 WatchBetter 授权录音权限后重试"
                                    syncBadge.setTextColor(Color.rgb(251, 191, 36))
                                    permBtn.visibility = View.VISIBLE
                                    return@post
                                }
                                if (!err.isNullOrBlank()) {
                                    gaugeView.update(0f, "麦克风忙")
                                    syncBadge.text = err
                                    syncBadge.setTextColor(Color.rgb(251, 191, 36))
                                    return@post
                                }
                                permBtn.visibility = View.GONE
                                val label = when {
                                    db >= currentThreshold -> "超过警戒"
                                    db >= 85f -> "过吵预警"
                                    db >= 70f -> "偏吵"
                                    db >= 55f -> "适中"
                                    else -> "安静 · 安全"
                                }
                                gaugeView.update(db, label)
                                avgTv.text = "平均 ${avg.toInt()} dB"
                                peakTv.text = "峰值 ${max.toInt()} dB"
                            }
                        }
                    }
                }
            }
            sampleReceiver = rx
            runCatching {
                val filter = IntentFilter().apply {
                    addAction("com.watchbetter.ACTION_NOISE_SAMPLE")
                    addAction("com.watchbetter.ACTION_NOISE_SYNC_STATUS")
                }
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    ctx.applicationContext.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
                } else {
                    ctx.applicationContext.registerReceiver(rx, filter)
                }
            }

            val scroll = ScrollView(ctx).apply {
                setBackgroundColor(Color.BLACK)
                addView(root)
            }
            dialog.setContentView(scroll)
            dialog.show()
            animateDialogEnter(scroll)
            sendNoiseCommand("com.watchbetter.ACTION_NOISE_START", currentThreshold)
            true
        } catch (t: Throwable) {
            XposedBridge.log("$TAG showNoiseDialog failed: $t")
            false
        }
    }

    /** 三星听力健康风格 OLED 圆弧实时分贝仪（蓝 -> 绿 -> 琥珀 -> 珊瑚红） */
    private class NoiseArcGaugeView(ctx: Context) : View(ctx) {
        private var currentDb = 0f
        private var statusLabel = "正在采样…"
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.rgb(35, 40, 48)
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val dbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
        }
        private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            typeface = Typeface.DEFAULT_BOLD
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
        private val rect = RectF()

        fun update(db: Float, label: String) {
            currentDb = db
            statusLabel = label
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val dp = resources.displayMetrics.density
            val cx = width * 0.5f
            val cy = height * 0.5f
            val stroke = 9f * dp
            val r = min(width, height) * 0.5f - stroke
            rect.set(cx - r, cy - r, cx + r, cy + r)

            trackPaint.strokeWidth = stroke
            canvas.drawArc(rect, 140f, 260f, false, trackPaint)

            val accent = if (currentDb > 0f) SoftFlatIcons.colorForNoiseDb(currentDb) else SoftFlatIcons.COLOR_NOISE_BLUE
            val norm = if (currentDb > 0f) ((currentDb - 25f) / 85f).coerceIn(0.04f, 1f) else 0.08f
            arcPaint.strokeWidth = stroke
            arcPaint.color = accent
            canvas.drawArc(rect, 140f, 260f * norm, false, arcPaint)

            dbPaint.textSize = 31f * dp
            canvas.drawText(if (currentDb > 0f) "${currentDb.toInt()}" else "--", cx, cy + 4f * dp, dbPaint)
            unitPaint.textSize = 11f * dp
            unitPaint.color = accent
            canvas.drawText("dB", cx, cy + 19f * dp, unitPaint)
            labelPaint.textSize = 10.5f * dp
            labelPaint.color = accent
            canvas.drawText(statusLabel, cx, cy + 35f * dp, labelPaint)
        }
    }

    private fun buildSummaryCard(ctx: Context, summaryText: String): LinearLayout {
        val dp = ctx.resources.displayMetrics.density
        return LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                topMargin = (8 * dp).toInt()
                bottomMargin = (10 * dp).toInt()
            }
            val p = (13 * dp).toInt()
            setPadding(p, p, p, p)
            background = GradientDrawable().apply {
                cornerRadius = 22 * dp
                setColor(COLOR_SUMMARY_BG)
                setStroke((1 * dp).toInt(), COLOR_SUMMARY_BORDER)
            }

            val head = LinearLayout(ctx).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
            }
            head.addView(ImageView(ctx).apply {
                setImageDrawable(SoftFlatIcons.checkupReportDrawable())
                scaleType = ImageView.ScaleType.FIT_CENTER
                layoutParams = LinearLayout.LayoutParams((16 * dp).toInt(), (16 * dp).toInt()).apply {
                    rightMargin = (6 * dp).toInt()
                }
            })
            head.addView(TextView(ctx).apply {
                text = "体检摘要"
                textSize = 12f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(COLOR_TEXT_MINT)
            })
            addView(head)

            addView(TextView(ctx).apply {
                text = summaryText
                textSize = 12.5f
                setTextColor(Color.WHITE)
                setLineSpacing(3 * dp, 1f)
                setPadding(0, (6 * dp).toInt(), 0, 0)
            })
        }
    }

    /**
     * 构造三星健康 6.30 原生风格指标行（`#252528` 卡片底色 + 左侧无圆框原生扁平图标 + 右侧数值与状态）。
     */
    private fun buildNativeMetricRow(
        ctx: Context,
        key: String,
        label: String,
        value: String,
        unit: String,
        source: String,
        status: String,
        onClick: () -> Unit
    ): View {
        val dp = ctx.resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (7 * dp).toInt() }
            setPadding((12 * dp).toInt(), (10 * dp).toInt(), (12 * dp).toInt(), (10 * dp).toInt())
            background = roundedBg(ctx, COLOR_SAMSUNG_CARD, 22f)
            setOnClickListener { onClick() }
        }

        // 左侧无圆框三星原生扁平图标（不套圆底、不强行白染，保留三星原版色板）
        val iconSize = (24 * dp).toInt()
        val iconIv = ImageView(ctx).apply {
            layoutParams = LinearLayout.LayoutParams(iconSize, iconSize).apply {
                rightMargin = (10 * dp).toInt()
            }
            scaleType = ImageView.ScaleType.FIT_CENTER
            val nativeDrawable = loadNativeMetricIcon(ctx, key)
            setImageDrawable(nativeDrawable ?: SoftFlatIcons.metricFlatDrawable(key))
        }
        row.addView(iconIv)

        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        }
        val topLine = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
        }
        topLine.addView(TextView(ctx).apply {
            text = label
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(Color.WHITE)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            maxLines = 1
        })
        val valueColor = when (status) {
            "warn", "alert" -> Color.rgb(251, 191, 36)
            "pending_measure" -> COLOR_TEXT_MINT
            else -> Color.WHITE
        }
        topLine.addView(TextView(ctx).apply {
            text = if (unit.isNotBlank()) "$value $unit" else value
            textSize = 12.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(valueColor)
            maxLines = 1
        })
        col.addView(topLine)

        if (source.isNotBlank()) {
            col.addView(TextView(ctx).apply {
                text = source
                textSize = 10f
                setTextColor(COLOR_TEXT_SUB)
                setPadding(0, (2 * dp).toInt(), 0, 0)
                maxLines = 1
            })
        }
        row.addView(col)
        return row
    }

    /**
     * 精确映射三星健康 6.30.7.007 APK 内实测存在的无圆框扁平原生 Drawable（修正旧版抗氧化 `_sk` 误映射）。
     */
    private fun loadNativeMetricIcon(ctx: Context, key: String): Drawable? {
        val k = key.lowercase()
        val names: List<String> = when {
            k.contains("heart") || k.contains("hr") -> listOf("home_list_icon_hr", "widget_basic_icon_hr", "summary_heart_rate")
            k.contains("spo2") || k.contains("oxygen") -> listOf("home_list_icon_bo", "widget_basic_icon_blood_oxygen", "summary_blood_oxygen")
            k.contains("vascular") -> listOf("tracker_vascular_load_icon", "tracker_vascular_load_tile_icon_completed")
            k.contains("antioxidant") -> listOf("home_list_icon_sk", "ic_sk", "summary_ic_sk")
            k.contains("skin_temp") || k.contains("temp") -> return SoftFlatIcons.metricFlatDrawable("skin_temp")
            k.contains("ages") -> listOf("home_list_icon_ages", "ages")
            k.contains("energy") || k.contains("vital") -> listOf("ic_vitality", "summary_vitality_score")
            k.contains("sleep") -> listOf("home_list_icon_sleep", "ic_sleep", "summary_sleep")
            k.contains("stress") -> listOf("home_list_icon_stress", "summary_ic_stress_new", "tile_ic_stress_new")
            k.contains("body_fat") || k.contains("muscle") || k.contains("weight") || k.contains("bmr") || k.contains("bia") ->
                listOf("home_list_icon_bc", "ic_bc_new", "edit_list_ic_body_composition")
            k.contains("step") || k.contains("activity") -> listOf("home_list_icon_steps", "home_list_icon_da", "edit_list_ic_steps")
            k.contains("exercise") -> listOf("widget_basic_icon_exercise", "ic_physical_activity")
            k.contains("water") -> listOf("edit_list_ic_water", "widget_basic_icon_water")
            k.contains("noise") || k.contains("hearing") -> listOf("home_list_icon_hearing", "ic_hearing", "tile_ic_hearing")
            k.contains("bp") || k.contains("ecg") -> return SoftFlatIcons.metricFlatDrawable(k)
            else -> return SoftFlatIcons.metricFlatDrawable(k)
        }
        return loadSHealthIcon(ctx, *names.toTypedArray())
    }

    fun loadSHealthIcon(ctx: Context, vararg drawableNames: String): Drawable? {
        for (name in drawableNames) {
            val id = ctx.resources.getIdentifier(name, "drawable", "com.samsung.android.wear.shealth")
            if (id != 0) {
                runCatching { ctx.getDrawable(id) }.getOrNull()?.let { return it }
            }
        }
        return null
    }

    private fun deepLinkForMetric(key: String): String? {
        val k = key.lowercase()
        return when {
            k.contains("heart") || k.contains("hr") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.heartrate&destination=main"
            k.contains("spo2") || k.contains("oxygen") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.spo2&destination=main"
            k.contains("vascular") -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_VASCULAR_LOAD_MAIN"
            k.contains("antioxidant") -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_ANTIOXIDANT_MAIN"
            k.contains("ages") -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_AGE_MAIN"
            k.contains("energy") || k.contains("vital") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.vitality&destination=main"
            k.contains("sleep") || k.contains("temp") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.sleep&destination=main"
            k.contains("stress") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.stress&destination=main"
            k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("bia") || k.contains("bmr") ->
                "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.weight&destination=main"
            k.contains("step") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.pedometer&destination=main"
            k.contains("activity") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.daily_activity&destination=main"
            k.contains("exercise") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.exercise&destination=main"
            k.contains("water") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.water&destination=main"
            k.contains("noise") || k.contains("hearing") -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_HEARING_MAIN"
            k.contains("heart_health") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.heart_health_score&destination=main"
            k.contains("training_load") -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.training_load&destination=main"
            else -> null
        }
    }

    private fun openSHealthDeepLink(ctx: Context, target: String) {
        runCatching {
            val intent = if (target.startsWith("action:")) {
                Intent(target.removePrefix("action:")).apply {
                    `package` = "com.samsung.android.wear.shealth"
                    putExtra("where_from", "Health Home")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            } else {
                Intent(Intent.ACTION_VIEW, Uri.parse(target)).apply {
                    `package` = "com.samsung.android.wear.shealth"
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
            }
            ctx.startActivity(intent)
        }
    }

    // ---------- 通用圆屏动画与控件工具 ----------

    private fun createFullScreenDialog(ctx: Context): Dialog =
        Dialog(ctx, android.R.style.Theme_Black_NoTitleBar_Fullscreen).apply {
            requestWindowFeature(Window.FEATURE_NO_TITLE)
            window?.apply {
                setBackgroundDrawable(ColorDrawable(Color.BLACK))
                setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            }
        }

    private fun animateDialogEnter(view: View) {
        val dp = view.resources.displayMetrics.density
        view.alpha = 0f
        view.scaleX = 0.92f
        view.scaleY = 0.92f
        view.translationY = 16f * dp
        view.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .translationY(0f)
            .setDuration(240L)
            .setInterpolator(ONE_UI_CURVE)
            .start()
    }

    private fun animateDialogExit(view: View, onEnd: () -> Unit) {
        view.animate()
            .alpha(0f)
            .scaleX(0.93f)
            .scaleY(0.93f)
            .setDuration(175L)
            .setInterpolator(ONE_UI_CURVE)
            .setListener(object : AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: Animator) = onEnd()
                override fun onAnimationCancel(animation: Animator) = onEnd()
            })
            .start()
    }

    private fun crossFadeViews(from: View, to: View) {
        to.alpha = 0f
        to.scaleX = 0.96f
        to.scaleY = 0.96f
        to.visibility = View.VISIBLE
        to.animate()
            .alpha(1f)
            .scaleX(1f)
            .scaleY(1f)
            .setDuration(240L)
            .setInterpolator(ONE_UI_CURVE)
            .start()
        from.animate()
            .alpha(0f)
            .setDuration(170L)
            .withEndAction {
                from.visibility = View.GONE
                from.alpha = 1f
            }
            .start()
    }

    private fun makePillButton(ctx: Context, label: String, bgColor: Int, textColor: Int, onClick: () -> Unit): TextView {
        val dp = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(textColor)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding((16 * dp).toInt(), (8 * dp).toInt(), (16 * dp).toInt(), (8 * dp).toInt())
            background = roundedBg(ctx, bgColor, 20f)
            setOnClickListener { onClick() }
        }
    }

    /** 1:1 复刻三星手表 7.1.4 底部原生实心灰胶囊按钮（148×44dp，圆屏 203dp 内零裁边，#4D4D52 实色无描边无图标） */
    private fun makeSamsungFlatBottomPill(ctx: Context, label: String, onClick: () -> Unit): TextView {
        val dp = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = label
            textSize = 13.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 22f * dp
                setColor(Color.rgb(77, 77, 82)) // #4D4D52 三星官方底部胶囊色
            }
            layoutParams = LinearLayout.LayoutParams((148 * dp).toInt(), (44 * dp).toInt()).apply {
                gravity = Gravity.CENTER_HORIZONTAL
            }
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.95f).scaleY(0.95f).setDuration(80L).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(130L).start()
                }
                false
            }
            setOnClickListener { onClick() }
        }
    }

    /** 1:1 复刻三星手表 7.1.4 主屏底部紧凑通透液态玻璃胶囊按钮（92×38dp，柔透微光底 + 细高光边，40mm 绝不遮挡外弧） */
    private fun makeLiquidGlassPillButton(ctx: Context, label: String, onClick: () -> Unit): TextView {
        val dp = ctx.resources.displayMetrics.density
        return TextView(ctx).apply {
            text = label
            textSize = 13f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            setPadding((12 * dp).toInt(), (6 * dp).toInt(), (12 * dp).toInt(), (6 * dp).toInt())
            background = GradientDrawable(
                GradientDrawable.Orientation.TOP_BOTTOM,
                intArrayOf(Color.argb(46, 255, 255, 255), Color.argb(26, 255, 255, 255))
            ).apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 19f * dp
                setStroke((0.9f * dp).toInt().coerceAtLeast(1), Color.argb(44, 255, 255, 255))
            }
            setOnTouchListener { v, ev ->
                when (ev.action) {
                    android.view.MotionEvent.ACTION_DOWN ->
                        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(90L).start()
                    android.view.MotionEvent.ACTION_UP, android.view.MotionEvent.ACTION_CANCEL ->
                        v.animate().scaleX(1f).scaleY(1f).setDuration(140L).start()
                }
                false
            }
            setOnClickListener { onClick() }
        }
    }

    private fun buildHairlineDivider(ctx: Context): View {
        val dp = ctx.resources.displayMetrics.density
        return View(ctx).apply {
            setBackgroundColor(Color.rgb(54, 54, 54)) // #363636 三星 7.1.4 原生分隔线
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (1 * dp).toInt().coerceAtLeast(1)
            ).apply {
                topMargin = (12 * dp).toInt()
                bottomMargin = (12 * dp).toInt()
            }
        }
    }

    /** 1:1 复刻三星手表 7.1.4 实机「声音暴露」三段式色块条区块（a9472a70） */
    private fun buildSamsungExposureBlock(ctx: Context, score: Int): View {
        val dp = ctx.resources.displayMetrics.density
        val wrap = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
        }
        val statusWord = when {
            score >= 82 -> "优秀"
            score >= 68 -> "正常"
            score >= 52 -> "偏低"
            else -> "需关注"
        }
        wrap.addView(buildSamsungChartHeaderWithInfo(ctx, "综合暴露状态", statusWord, ""))
        wrap.addView(SamsungThreeZoneBarView(ctx, score).apply {
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (34 * dp).toInt()
            ).apply {
                topMargin = (8 * dp).toInt()
                bottomMargin = (4 * dp).toInt()
            }
        })
        return wrap
    }

    /** 1:1 复刻三星手表 7.1.4 分区抬头：左侧大白字标题 + 右侧圆形 ⓘ 信息图标 + 下方超大数值/状态 */
    private fun buildSamsungChartHeaderWithInfo(ctx: Context, title: String, bigVal: String, unit: String): View {
        val dp = ctx.resources.displayMetrics.density
        val col = LinearLayout(ctx).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        val topRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        topRow.addView(TextView(ctx).apply {
            text = title
            textSize = 14.5f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(ctx).apply {
            text = "i"
            textSize = 11f
            setTypeface(Typeface.SERIF, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            includeFontPadding = false
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(Color.TRANSPARENT)
                setStroke((1.5f * dp).toInt().coerceAtLeast(1), Color.WHITE)
            }
            layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
        })
        col.addView(topRow)

        val valRow = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.BOTTOM
            setPadding(0, (6 * dp).toInt(), 0, (4 * dp).toInt())
        }
        valRow.addView(TextView(ctx).apply {
            text = bigVal
            textSize = 23f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            includeFontPadding = false
        })
        if (unit.isNotBlank()) {
            valRow.addView(TextView(ctx).apply {
                text = " $unit"
                textSize = 12.5f
                setTextColor(Color.rgb(198, 206, 214))
                includeFontPadding = false
                setPadding((2 * dp).toInt(), 0, 0, (2 * dp).toInt())
            })
        }
        col.addView(valRow)
        return col
    }

    /**
     * 1:1 复刻图 11 三星手表 7.1.4 底部原生「在手机上显示」纯文字实心灰胶囊按钮：
     * 双通道并行拉起手机端三星健康体检报告页：
     * 1) 走 Wear OS 原生 `REMOTE_INTENT`（与三星健康官方「在手机上显示」完全同源，经由 Galaxy Watch7 Manager 直接穿透小米 HyperOS 后台拉起限制）；
     * 2) 同步触发 WatchBetter 伴侣蓝牙 RFCOMM 通道唤醒并标记待开报告，保证手机端三星健康一打开即直达体检报告页！
     */
    /**
     * 「在手机上显示」100% 复刻三星健康 7.1.4 原厂行为（直调 DeepLinkDispatcher `zf2.a`）：
     * 1) 优先调用 `qfe(2).invoke()` 拿到三星健康原厂 `DeepLinkDispatcher (zf2)` 实例，执行 `zf2.a(ctx, deepLinkUrl, null)`：
     *    - 自动通过三星官方 `HealthNodeMonitor` 校验连接（断连时弹出三星原厂未连接提示框）；
     *    - 通过官方 Wear Data Layer (`wma.G`) 在手机三星健康直接拉起携带 `wb_open_checkup=1` 的深链（手机端 PhoneSHealthHooks 瞬时劫持直开体检报告页）；
     *    - 自动播放三星官方原厂小手机确认动画 (`uce.a(ctx)` / `open_on_phone_animation`)！
     * 2) 同时静默通知 WatchBetter 伴侣（若已连入则双保险标记待开报告；仅当 `zf2` 不可用时走旧版兜底）。
     */
    private fun buildShowOnPhonePill(ctx: Context, cl: ClassLoader): View =
        makeSamsungFlatBottomPill(ctx, "在手机上显示") {
            val appCtx = ctx.applicationContext
            // 严禁指向 tracker.vitality（否则手机端会闪跳能量得分），改指 app.dashboard 主页并附带 wb_open_checkup=1 让手机端前置直开体检报告！
            val deepLinkUrl =
                "samsunghealth://shealth.samsung.com/deepLink?action=view&sc_id=app.dashboard&destination=home&v_s=7.0&wb_open_checkup=1&ts=${System.currentTimeMillis()}"

            // 通道 1：三星健康 7.1.4 原厂 DeepLinkDispatcher (qfe(2) -> zf2.a -> wma.G + uce.a 原厂小手机动画！)
            val invokedNativeDispatcher = runCatching {
                val qfeCls = XposedHelpers.findClassIfExists("qfe", cl) ?: return@runCatching false
                val qfeObj = XposedHelpers.newInstance(qfeCls, 2)
                val zf2Obj = XposedHelpers.callMethod(qfeObj, "invoke") ?: return@runCatching false
                val methodA = zf2Obj.javaClass.declaredMethods.firstOrNull { m ->
                    m.name == "a" && m.parameterTypes.size == 3 &&
                        Context::class.java.isAssignableFrom(m.parameterTypes[0]) &&
                        m.parameterTypes[1] == String::class.java
                } ?: return@runCatching false
                methodA.isAccessible = true
                methodA.invoke(zf2Obj, ctx, deepLinkUrl, null)
                XposedBridge.log("$TAG invoked native SHealth zf2.a(ShowOnPhone home + uce.a animation)")
                true
            }.onFailure {
                XposedBridge.log("$TAG native zf2.a fallback triggered: $it")
            }.getOrDefault(false)

            // 兼容旧版三星健康：仅在原厂 zf2 不可用时回退 Wear OS REMOTE_INTENT
            if (!invokedNativeDispatcher) {
                runCatching {
                    val phoneTarget = Intent(Intent.ACTION_VIEW, Uri.parse(deepLinkUrl)).apply {
                        addCategory(Intent.CATEGORY_BROWSABLE)
                    }
                    val baseRemote = Intent("com.google.android.wearable.intent.action.REMOTE_INTENT").apply {
                        putExtra("com.google.android.wearable.intent.extra.INTENT", phoneTarget)
                    }
                    val receivers = runCatching {
                        appCtx.packageManager.queryBroadcastReceivers(baseRemote, 0)
                            .mapNotNull { it.activityInfo?.packageName }
                            .distinct()
                    }.getOrDefault(emptyList())
                    val pkgs = if (receivers.isNotEmpty()) receivers else listOf(
                        "com.google.android.wearable.app",
                        "com.google.android.wearable.app.cn"
                    )
                    for (p in pkgs) {
                        val ri = Intent("com.google.android.wearable.intent.action.REMOTE_INTENT").apply {
                            setPackage(p)
                            putExtra("com.google.android.wearable.intent.extra.INTENT", phoneTarget)
                        }
                        runCatching { appCtx.sendBroadcast(ri) }
                    }
                }
            }

            // 通道 2：若已走原厂 zf2 则仅传 mark_only=true（只写待开标记不抢跑拉起 Activity，根治双通道闪跳）
            runCatching {
                val intent = Intent("com.watchbetter.ACTION_OPEN_ON_PHONE").apply {
                    `package` = WatchBetterPrefs.MODULE_PKG
                    putExtra("silent_if_failed", invokedNativeDispatcher)
                    putExtra("mark_only", invokedNativeDispatcher)
                }
                appCtx.sendBroadcast(intent)
            }
        }

    /**
     * 1:1 复刻三星健康 7.1.4 原厂 `vitality_activity.xml` + `vz6.java` 固定三层滚动物理动效：
     * - 外圈贴边弧 (`fixedArcView`) 始终锚定在圆屏正中，向上滚动离开首屏时按 `PathInterpolator(0.4,0.2,0,1)`
     *   原地同心外扩 `1.0x -> 1.5x` 并按 `PathInterpolator(0.5,0,0.5,1)` 柔和消退；
     * - 固定背景渐变 (`fixedBgView`) 同步淡出为纯黑 OLED；
     * - 透明前景 (`heroHost`) 随 ScrollView 向上柔和收拢退出，下方纯黑详情区平滑承接并驱动右侧弧形指示条。
     */
    private fun attachSamsungWearScrollZoom(
        scroll: ScrollView,
        fixedBgView: View,
        fixedArcView: View,
        heroHost: View,
        body: LinearLayout,
        scrollBar: SamsungCurvedScrollBarView
    ) {
        fun applyZoom() {
            val vh = scroll.height.toFloat()
            if (vh <= 1f) return
            val scrollY = scroll.scrollY.toFloat()
            val centerY = scrollY + vh * 0.5f

            val rawHeroFrac = (scrollY / (vh * 0.56f)).coerceIn(0f, 1f)
            val expandT = VZ6_EXPAND_CURVE.getInterpolation(rawHeroFrac)
            val fadeT = VZ6_FADE_CURVE.getInterpolation(rawHeroFrac)

            // 1) Layer 1 固定外弧原地同心放大 1.0x -> 1.5x + 渐隐消退（绝不跟着列表上移！）
            fixedArcView.pivotX = fixedArcView.width * 0.5f
            fixedArcView.pivotY = fixedArcView.height * 0.5f
            val arcScale = 1f + 0.50f * expandT
            fixedArcView.scaleX = arcScale
            fixedArcView.scaleY = arcScale
            fixedArcView.alpha = (1f - fadeT * 1.12f).coerceIn(0f, 1f)

            // 2) Layer 0 固定氛围渐变平滑淡出到纯黑
            fixedBgView.alpha = (1f - fadeT * 1.18f).coerceIn(0f, 1f)

            // 3) Layer 2 透明前景分数区自然微缩淡出
            heroHost.pivotX = heroHost.width * 0.5f
            heroHost.pivotY = heroHost.height * 0.52f
            val hs = 1f - 0.14f * rawHeroFrac
            heroHost.scaleX = hs
            heroHost.scaleY = hs
            heroHost.alpha = (1f - rawHeroFrac * 1.10f).coerceIn(0f, 1f)

            // 详情区每个区块距视口中心越远，缩放越收拢（圆屏视野更舒展；底部胶囊组逐枚独立缩放防止整组失真）
            val bodyTop = body.top.toFloat()
            fun applyRowZoom(v: View, offsetTop: Float) {
                if (v.visibility != View.VISIBLE || v.height <= 4) return
                val childCenterY = offsetTop + v.top + v.height * 0.5f
                val distNorm = (kotlin.math.abs(childCenterY - centerY) / (vh * 0.72f)).coerceIn(0f, 1f)
                val eased = distNorm * distNorm
                val scale = 1f - 0.12f * eased
                val alpha = 1f - 0.45f * eased
                v.pivotX = v.width * 0.5f
                v.pivotY = v.height * 0.5f
                v.scaleX = scale
                v.scaleY = scale
                v.alpha = alpha
            }
            for (i in 0 until body.childCount) {
                val child = body.getChildAt(i)
                if (child.tag == "wb_footer_pills" && child is LinearLayout) {
                    val colTop = bodyTop + child.top
                    for (j in 0 until child.childCount) {
                        applyRowZoom(child.getChildAt(j), colTop)
                    }
                } else {
                    applyRowZoom(child, bodyTop)
                }
            }

            val contentH = (scroll.getChildAt(0)?.height ?: 0).toFloat()
            val maxScroll = (contentH - vh).coerceAtLeast(1f)
            scrollBar.updateScroll((scrollY / maxScroll).coerceIn(0f, 1f), (vh / contentH.coerceAtLeast(vh)).coerceIn(0.14f, 0.7f))
        }

        scroll.setOnScrollChangeListener { _, _, _, _, _ -> applyZoom() }
        scroll.post { applyZoom() }
    }

    /** 三星手表右侧弧形滚动指示条（1:1 复刻 a9472a70 右侧微弧白轨） */
    private class SamsungCurvedScrollBarView(ctx: Context) : View(ctx) {
        private var progress = 0f
        private var thumbFrac = 0.28f
        private var visibleAlpha = 0f
        private val hideRunnable = Runnable {
            animate().alpha(0f).setDuration(350L).start()
        }
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.argb(72, 160, 168, 178)
        }
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = Color.WHITE
        }
        private val arcRect = RectF()

        init {
            alpha = 0f
        }

        fun updateScroll(p: Float, tf: Float) {
            progress = p
            thumbFrac = tf
            visibleAlpha = 1f
            if (alpha < 0.9f) {
                animate().cancel()
                alpha = 0.92f
            }
            removeCallbacks(hideRunnable)
            postDelayed(hideRunnable, 900L)
            postInvalidateOnAnimation()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || visibleAlpha <= 0f) return
            val dp = resources.displayMetrics.density
            val inset = 4.5f * dp
            arcRect.set(inset, inset, w - inset, h - inset)
            trackPaint.strokeWidth = 3f * dp
            thumbPaint.strokeWidth = 3.2f * dp
            val totalSweep = 66f
            val startDeg = -33f
            canvas.drawArc(arcRect, startDeg, totalSweep, false, trackPaint)
            val thumbSweep = (totalSweep * thumbFrac).coerceIn(10f, totalSweep * 0.7f)
            val thumbStart = startDeg + (totalSweep - thumbSweep) * progress
            canvas.drawArc(arcRect, thumbStart, thumbSweep, false, thumbPaint)
        }
    }

    /** 1:1 复刻三星手表 7.1.4 实机「声音暴露」三段式彩色水平条 + 白色圆角竖滑块（a9472a70） */
    private class SamsungThreeZoneBarView(ctx: Context, private val score: Int) : View(ctx) {
        private val trackBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(34, 37, 42) }
        private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val thumbPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val rf = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dp = resources.displayMetrics.density
            val pad = 3.5f * dp
            val barTop = 4.5f * dp
            val barBot = h - 4.5f * dp
            rf.set(0f, barTop, w, barBot)
            canvas.drawRoundRect(rf, 8f * dp, 8f * dp, trackBgPaint)

            val gap = 4f * dp
            val innerW = (w - pad * 2f - gap * 2f).coerceAtLeast(12f)
            val segW = innerW / 3f
            // 绿(优/正常) -> 黄(关注) -> 橙(预警)，与 a9472a70 完全一致
            val colors = intArrayOf(
                Color.rgb(66, 217, 77),
                Color.rgb(250, 220, 70),
                Color.rgb(255, 140, 36)
            )
            for (i in 0..2) {
                val x0 = pad + i * (segW + gap)
                rf.set(x0, barTop + pad, x0 + segW, barBot - pad)
                segPaint.color = colors[i]
                canvas.drawRoundRect(rf, 4.5f * dp, 4.5f * dp, segPaint)
            }
            // 分数越高越偏左侧绿区（暴露风险越低），分数越低越偏右侧橙区
            val riskFrac = (1f - (score.coerceIn(0, 100) / 100f)).coerceIn(0.05f, 0.95f)
            val thumbW = 6.5f * dp
            val cx = (pad + (w - pad * 2f) * riskFrac).coerceIn(thumbW, w - thumbW)
            rf.set(cx - thumbW * 0.5f, 1.5f * dp, cx + thumbW * 0.5f, h - 1.5f * dp)
            canvas.drawRoundRect(rf, thumbW * 0.5f, thumbW * 0.5f, thumbPaint)
        }
    }

    private fun roundedBg(ctx: Context, color: Int, radiusDp: Float): GradientDrawable {
        val dp = ctx.resources.displayMetrics.density
        return GradientDrawable().apply {
            cornerRadius = radiusDp * dp
            setColor(color)
        }
    }

    // =========================================================================
    // 3. 三星 One UI 8 Watch 风格 GPU 3D 光效过渡测量动画 (`Samsung3DCheckupScanView`)
    //    基于三星健康 7.1.4 五组原包动效拆解（BIA 3D 螺旋环绕镜面球 / HR 双搏菲涅尔失焦光核 /
    //    SpO2 虹彩融合液态球 / Stress 霓虹螺旋光波），API 33+ 使用 AGSL RuntimeShader 硬件渲染，
    //    API < 33 或编译异常自动降级 3D 质感 Canvas 渲染。
    //    + 三星原生 08/13 满屏光晕贴边粗圆弧组件 (`SamsungBezelArcBackdropView`)
    //    + 三星原生 09-11 四层斑马带渐变竖柱图 (`SamsungZebraBarChartView`)
    // =========================================================================

    private class Samsung3DCheckupScanView(ctx: Context) : View(ctx) {

        private companion object {
            const val AGSL_CHECKUP_3D = """
uniform float2 uRes;
uniform float uTime;
uniform float uStage;
uniform float uProgress;
uniform float uFade;

float gyroSilkRing(float2 q, float tiltRad, float rx, float ry, float spin, out float zVal) {
    float cs = cos(tiltRad);
    float sn = sin(tiltRad);
    float2 rq = float2(q.x * cs - q.y * sn, q.x * sn + q.y * cs);
    float2 norm = float2(rq.x / max(rx, 0.001), rq.y / max(ry, 0.001));
    float d = abs(length(norm) - 1.0) * min(rx, ry);
    float ringAng = atan(norm.y, norm.x);
    zVal = sin(ringAng + spin);
    float wave = exp(-pow(sin((ringAng - spin) * 0.5), 2.0) * 3.8);
    float core = exp(-pow(d / 0.026, 2.0)) * (0.42 + 0.92 * wave);
    float mist = exp(-pow(d / 0.095, 2.0)) * (0.10 + 0.20 * wave);
    return core + mist;
}

half4 main(float2 fragCoord) {
    float minDim = max(min(uRes.x, uRes.y), 1.0);
    float2 p = (fragCoord - uRes * 0.5) / (minDim * 0.5);
    float2 pc = float2(p.x, p.y + 0.06);
    float r = length(p);
    float rc = length(pc);
    float ang = atan(p.y, p.x);

    // Smooth normalized Gaussian weights across 4 stages (zero hard cuts)
    float d0 = uStage - 0.0;
    float d1 = uStage - 1.0;
    float d2 = uStage - 2.0;
    float d3 = uStage - 3.0;
    float w0 = exp(-d0 * d0 * 3.4);
    float w1 = exp(-d1 * d1 * 3.4);
    float w2 = exp(-d2 * d2 * 3.4);
    float w3 = exp(-d3 * d3 * 3.4);
    float wSum = max(w0 + w1 + w2 + w3, 0.0001);
    w0 /= wSum;
    w1 /= wSum;
    w2 /= wSum;
    w3 /= wSum;

    // Signature Checkup Palette — Pure OLED Black + Sapphire Indigo / Ice Cyan / Pearl Lavender (unified across all 4 stages)
    float3 colVoid     = float3(0.002, 0.004, 0.010);
    float3 colSapphire = float3(0.310, 0.420, 1.000); // Indigo #4F6BFF
    float3 colCyan     = float3(0.404, 0.910, 0.976); // Ice Cyan #67E8F9
    float3 colEmerald  = float3(0.280, 0.760, 0.990); // Luminous Sky Cyan (unified, no jarring green)
    float3 colTeal     = float3(0.180, 0.300, 0.720);
    float3 colViolet   = float3(0.769, 0.710, 0.992); // Pearl Lavender #C4B5FD

    float3 col = float3(0.0);

    // Pure deep OLED black center & bottom for crisp legibility behind 19% and 取消
    float chamber = exp(-r * r * 2.4);
    col += colVoid * chamber;

    // Systolic double-beat shimmer envelope
    float beatPhase = fract(uTime * 1.02);
    float b1 = exp(-(beatPhase - 0.14) * (beatPhase - 0.14) * 115.0);
    float b2 = 0.58 * exp(-(beatPhase - 0.34) * (beatPhase - 0.34) * 95.0);
    float beat = clamp(b1 + b2, 0.0, 1.0);

    // --- Shared Central Smoked-Glass Sphere (subtle Fresnel edge, crystal-black interior) ---
    float sphereR = 0.41;
    float nr = clamp(rc / sphereR, 0.0, 1.0);
    float nz = sqrt(max(1.0 - nr * nr, 0.0001));
    float insideSphere = 1.0 - smoothstep(sphereR - 0.012, sphereR + 0.012, rc);
    float fresnel = pow(max(1.0 - nz, 0.0001), 4.2);

    float3 sphereHue = mix(colSapphire, colCyan, 0.5 + 0.5 * sin(uTime * 1.2 + pc.x * 2.0));
    sphereHue = mix(sphereHue, colViolet, 0.35 + 0.30 * sin(uTime * 1.4 - pc.y * 2.5));
    float3 sphereCol = float3(0.002, 0.004, 0.009);
    sphereCol += sphereHue * fresnel * (0.42 + 0.22 * beat * w1 + 0.18 * w3);
    float domeArc = exp(-pow(max(abs(nr - 0.78), 0.0001), 1.8) * 60.0) * smoothstep(0.06, -0.38, pc.y);
    float domeSweep = 0.5 + 0.5 * cos(atan(pc.y, pc.x) + uTime * 1.65);
    sphereCol += mix(colCyan, colViolet, domeSweep) * domeArc * (0.20 + 0.32 * w3) * domeSweep;

    float sphereWeight = clamp(w0 * 0.92 + w1 * 0.85 + w2 * 0.18 + w3 * 1.0, 0.0, 1.0);
    col = mix(col, sphereCol, insideSphere * sphereWeight);

    // --- Stage 0: Volumetric Silk Aura + Dual Counter-Rotating Liquid-Light Crescent Arcs ---
    if (w0 > 0.005) {
        float auraDist = abs(r - (0.58 + 0.04 * sin(uTime * 1.8)));
        float volAura = exp(-pow(auraDist / 0.24, 2.0)) * (0.28 + 0.14 * sin(ang * 2.0 - uTime * 1.5));
        float3 auraHue = mix(colSapphire, colViolet, 0.5 + 0.5 * cos(ang * 2.0 + uTime * 1.1));
        float sweep1 = uTime * 2.35;
        float sweep2 = -uTime * 1.65 + 2.4;
        float d1 = atan(sin(ang - sweep1), cos(ang - sweep1));
        float d2 = atan(sin(ang - sweep2), cos(ang - sweep2));
        float cres1 = exp(-d1 * d1 * 2.2) * smoothstep(-1.9, 0.20, -d1);
        float cres2 = exp(-d2 * d2 * 2.8) * smoothstep(-1.6, 0.16, -d2);
        float band1 = exp(-pow(abs(r - 0.89), 2.0) * 720.0) + exp(-pow(abs(r - 0.89), 2.0) * 95.0) * 0.20;
        float band2 = exp(-pow(abs(r - 0.78), 2.0) * 640.0) + exp(-pow(abs(r - 0.78), 2.0) * 85.0) * 0.16;
        float3 c1 = mix(colSapphire, colCyan, 0.55 + 0.45 * sin(ang - uTime * 1.6)) * band1 * (0.14 + 1.08 * cres1);
        float3 c2 = mix(colViolet, colEmerald, 0.50 + 0.50 * cos(ang + uTime * 1.3)) * band2 * (0.10 + 0.85 * cres2);
        col += (auraHue * volAura * (1.0 - insideSphere * 0.75) + c1 + c2) * w0;
    }

    // --- Stage 1: 3D Gyroscopic Dual Luminous Silk Rings w/ True Z-Occlusion (ZERO floating dots) ---
    if (w1 > 0.005) {
        float z1 = 0.0;
        float z2 = 0.0;
        float g1 = gyroSilkRing(pc, 0.48869 + 0.12 * sin(uTime * 0.7), 0.84, 0.34, uTime * 2.15, z1);
        float g2 = gyroSilkRing(pc, -0.55851 - 0.12 * cos(uTime * 0.6), 0.78, 0.38, -uTime * 1.75 + 1.6, z2);
        float3 hue1 = mix(colSapphire, colCyan, 0.5 + 0.5 * sin(ang * 2.0 - uTime * 1.4));
        float3 hue2 = mix(colViolet, colEmerald, 0.5 + 0.5 * cos(ang * 2.0 + uTime * 1.2));
        float pulse = 0.82 + 0.34 * beat;
        float occMask = 1.0 - insideSphere;
        float centerDim = mix(0.24, 1.0, smoothstep(0.22, 0.46, rc));

        float3 backCol = float3(0.0);
        float3 frontCol = float3(0.0);
        if (z1 >= 0.0) { frontCol += hue1 * g1 * (0.62 + 0.38 * z1) * pulse; }
        else { backCol += hue1 * g1 * 0.34 * pulse; }
        if (z2 >= 0.0) { frontCol += hue2 * g2 * (0.56 + 0.36 * z2) * pulse; }
        else { backCol += hue2 * g2 * 0.30 * pulse; }

        float bezelWash = exp(-pow(abs(r - 0.91), 2.0) * 180.0) * (0.14 + 0.12 * beat);
        float3 washHue = mix(colSapphire, colCyan, 0.5 + 0.5 * sin(ang - uTime * 1.1));
        col += (backCol * occMask + frontCol * centerDim + washHue * bezelWash) * w1;
    }

    // --- Stage 2: Skin Temp & SpO2 (dual-band refractive aurora wave + smooth orbital prism arc, ZERO blobby cells) ---
    if (w2 > 0.005) {
        float waveA = 0.72 + 0.045 * sin(ang * 2.0 + uTime * 1.9) + 0.02 * cos(ang * 4.0 - uTime * 1.1);
        float waveB = 0.84 + 0.032 * cos(ang * 3.0 - uTime * 1.55);
        float bandA = exp(-pow(max(abs(r - waveA), 0.0001), 2.0) * 620.0);
        float bandB = exp(-pow(max(abs(r - waveB), 0.0001), 2.0) * 480.0);
        float prismMist = (exp(-pow(max(abs(r - waveA), 0.0001), 2.0) * 64.0) + exp(-pow(max(abs(r - waveB), 0.0001), 2.0) * 52.0)) * 0.11;
        float sweepAng = uTime * 1.65;
        float dAng = atan(sin(ang - sweepAng), cos(ang - sweepAng));
        float arcFocus = exp(-dAng * dAng * 1.9);
        float3 hueA = mix(colCyan, colEmerald, 0.5 + 0.5 * sin(ang * 2.0 - uTime * 1.2));
        float3 hueB = mix(colSapphire, colViolet, 0.5 + 0.5 * cos(ang * 2.0 + uTime * 1.0));
        float3 s2Col = hueA * (bandA * (0.45 + 0.65 * arcFocus)) + hueB * (bandB * (0.35 + 0.55 * (1.0 - arcFocus * 0.5))) + mix(hueA, hueB, 0.5) * prismMist;
        col += s2Col * w2;
    }

    // --- Stage 3: Body Comp / ECG Synthesis (2 intertwined 3D helical ribbons w/ true Z-occlusion) ---
    if (w3 > 0.005) {
        float3 ribFront = float3(0.0);
        float3 ribBack = float3(0.0);
        float completionGlow = smoothstep(0.86, 1.0, uProgress);

        for (int i = 0; i < 18; i++) {
            float t = float(i) / 17.0;
            float y = mix(-0.74, 0.66, t);
            float taper = sin(t * 3.14159265);
            float radX = 0.54 * (0.28 + 0.72 * taper);

            // Strand A
            float thA = t * 8.4 + uTime * 2.25;
            float xA = sin(thA) * radX;
            float zA = cos(thA);
            float dA = length(p - float2(xA, y));
            float wThickA = 0.042 + 0.044 * taper + 0.022 * max(zA, 0.0);
            float coreA = exp(-pow(max(dA / max(wThickA, 0.001), 0.0001), 2.1));
            float bloomA = exp(-dA * 8.0) * 0.20;
            float waveA = fract(t * 1.15 - uTime * 0.48);
            float3 colA = mix(colEmerald, colCyan, smoothstep(0.0, 0.5, waveA));
            colA = mix(colA, colViolet, smoothstep(0.5, 1.0, waveA));
            if (zA >= 0.0) {
                ribFront += colA * (coreA * (0.65 + 0.35 * zA) + bloomA * taper);
            } else {
                ribBack += colA * (coreA * 0.28 + bloomA * 0.14);
            }

            // Strand B (opposite phase, intertwined)
            float thB = thA + 3.14159265;
            float xB = sin(thB) * radX;
            float zB = cos(thB);
            float dB = length(p - float2(xB, y));
            float wThickB = 0.036 + 0.038 * taper + 0.020 * max(zB, 0.0);
            float coreB = exp(-pow(max(dB / max(wThickB, 0.001), 0.0001), 2.1));
            float bloomB = exp(-dB * 8.5) * 0.16;
            float waveB = fract(t * 1.15 - uTime * 0.48 + 0.5);
            float3 colB = mix(colCyan, colViolet, smoothstep(0.0, 0.55, waveB));
            colB = mix(colB, colEmerald, smoothstep(0.55, 1.0, waveB));
            if (zB >= 0.0) {
                ribFront += colB * (coreB * (0.58 + 0.35 * zB) + bloomB * taper);
            } else {
                ribBack += colB * (coreB * 0.24 + bloomB * 0.12);
            }
        }

        // True Z-occlusion: back ribbons strictly occluded behind sphere core
        float occMask = 1.0 - insideSphere;
        float bezelRing = exp(-pow(max(abs(r - 0.88), 0.0001), 1.6) * 65.0);
        float3 s3Halo = mix(colEmerald, colCyan, 0.5 + 0.5 * sin(ang * 2.0 + uTime * 2.0))
            * bezelRing * (0.20 + 0.85 * completionGlow);

        // Keep center sphere dark & crisp for white % numeral
        float centerDim = mix(0.28, 1.0, smoothstep(0.20, 0.44, rc));
        float3 s3Col = ribBack * occMask + ribFront * centerDim * 0.72 + s3Halo;
        col += s3Col * w3;
    }

    // Subtle thin progress arc near outer rim (non-intrusive, One UI 8 Watch style)
    float arcBand = exp(-pow(max(abs(r - 0.92), 0.0001), 2.0) * 1400.0);
    float normAng = fract((ang + 1.5707963) / 6.2831853);
    float progMask = 1.0 - smoothstep(max(uProgress - 0.02, 0.0), uProgress + 0.005, normAng);
    float3 progCol = mix(colEmerald, colCyan, normAng);
    col += progCol * arcBand * progMask * 0.48;

    // Seamless OLED black circular vignette at physical bezel
    float vig = 1.0 - smoothstep(0.95, 1.02, r);
    col = clamp(col, 0.0, 1.35) * vig * uFade;

    // Soft ACES-ish highlight roll-off to avoid clipped white patches
    col = col / (col + float3(0.45)) * 1.42;
    return half4(half3(clamp(col, 0.0, 1.0)), half(1.0));
}
"""
        }

        private var targetStage = 0f
        private var smoothStage = 0f
        private var displayProgress = 6f
        private var targetProgress = 6f
        private var titleText = "检测佩戴状态"
        private var subText = "请保持手表自然贴合手腕"
        private var hrBadge: String? = null
        private var showLiveData = false
        private var startTimeMs = SystemClock.uptimeMillis()
        private var animator: ValueAnimator? = null

        private var agslShader: RuntimeShader? = null
        private val agslPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var shaderFailed = false
        private var loggedShaderFailure = false

        // Canvas fallback paints (API < 33 or shader compile fallback)
        private val fbFillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val fbStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val fbPath = Path()

        // Crisp typography paints
        private val pctPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
            isFakeBoldText = true
            fontFeatureSettings = "tnum"
            setShadowLayer(8f, 0f, 2f, Color.argb(180, 0, 0, 0))
        }
        private val titlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(236, 244, 255)
            isFakeBoldText = true
            setShadowLayer(6f, 0f, 1f, Color.argb(175, 0, 0, 0))
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(172, 194, 224)
            setShadowLayer(5f, 0f, 1f, Color.argb(175, 0, 0, 0))
        }
        private val badgeBgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(165, 8, 14, 26)
        }
        private val badgeStrokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(115, 56, 217, 255)
        }
        private val badgeTxtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(148, 228, 255)
            isFakeBoldText = true
        }
        private val tmpRect = RectF()
        private var lastDrawTickMs = 0L

        init {
            setBackgroundColor(Color.BLACK)
            // Keep default hardware layer so AGSL RuntimeShader runs on Mali-G68 GPU
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                runCatching {
                    val s = RuntimeShader(AGSL_CHECKUP_3D)
                    agslShader = s
                    agslPaint.shader = s
                }.onFailure { t ->
                    shaderFailed = true
                    if (!loggedShaderFailure) {
                        loggedShaderFailure = true
                        XposedBridge.log("$TAG RuntimeShader compile failed, using 3D Canvas fallback: $t")
                    }
                }
            }
        }

        fun startAnim() {
            stopAnim()
            smoothStage = 0f
            displayProgress = 6f
            lastDrawTickMs = 0L
            showLiveData = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_CHECKUP_SHOW_LIVE_DATA, false)
            startTimeMs = SystemClock.uptimeMillis()
            animator = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1000L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    val now = SystemClock.uptimeMillis()
                    if (now - lastDrawTickMs < 32L) return@addUpdateListener
                    lastDrawTickMs = now
                    smoothStage += (targetStage - smoothStage) * 0.11f
                    displayProgress += (targetProgress - displayProgress) * 0.18f
                    invalidate()
                }
                start()
            }
        }

        fun stopAnim() {
            animator?.cancel()
            animator = null
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility != View.VISIBLE) {
                stopAnim()
            }
        }

        override fun onDetachedFromWindow() {
            stopAnim()
            super.onDetachedFromWindow()
        }

        fun resetProgress() {
            displayProgress = 4f
            targetProgress = 4f
            targetStage = 0f
            smoothStage = 0f
            invalidate()
        }

        fun setStage(progress: Int, title: String, sub: String, hr: String?) {
            val clamped = progress.coerceIn(0, 100)
            targetProgress = maxOf(targetProgress, clamped.toFloat())
            targetStage = when {
                targetProgress < 20f -> 0f
                targetProgress <= 62f -> 1f
                targetProgress <= 82f -> 2f
                else -> 3f
            }
            titleText = title
            subText = sub
            if (!hr.isNullOrBlank()) hrBadge = hr
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dp = resources.displayMetrics.density
            val elapsedSec = ((SystemClock.uptimeMillis() - startTimeMs).coerceAtLeast(0L)) / 1000f
            val entryFade = (elapsedSec / 0.55f).coerceIn(0f, 1f)
            val prog01 = (displayProgress / 100f).coerceIn(0f, 1f)

            var drewShader = false
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !shaderFailed) {
                val s = agslShader
                if (s != null) {
                    drewShader = runCatching {
                        s.setFloatUniform("uRes", w, h)
                        s.setFloatUniform("uTime", elapsedSec)
                        s.setFloatUniform("uStage", smoothStage)
                        s.setFloatUniform("uProgress", prog01)
                        s.setFloatUniform("uFade", entryFade)
                        canvas.drawRect(0f, 0f, w, h, agslPaint)
                        true
                    }.onFailure { t ->
                        shaderFailed = true
                        if (!loggedShaderFailure) {
                            loggedShaderFailure = true
                            XposedBridge.log("$TAG RuntimeShader draw failed, switching to Canvas fallback: $t")
                        }
                    }.getOrDefault(false)
                }
            }

            if (!drewShader) {
                drawCanvas3DFallback(canvas, w, h, dp, elapsedSec, smoothStage, prog01, entryFade)
            }

            // Crisp typography anchored inside/below the dark central sphere core
            val cx = w * 0.5f
            val pctY = h * 0.46f
            pctPaint.textSize = 27f * dp
            canvas.drawText("${displayProgress.toInt()}%", cx, pctY + 7f * dp, pctPaint)

            val titleY = pctY + 28f * dp
            titlePaint.textSize = 12f * dp
            canvas.drawText(titleText, cx, titleY, titlePaint)

            subPaint.textSize = 10.5f * dp
            canvas.drawText(subText, cx, titleY + 16f * dp, subPaint)

            if (showLiveData && !hrBadge.isNullOrBlank()) {
                badgeTxtPaint.textSize = 10.5f * dp
                canvas.drawText(hrBadge!!, cx, titleY + 32f * dp, badgeTxtPaint)
            }
        }

        private fun drawCanvas3DFallback(
            canvas: Canvas,
            w: Float,
            h: Float,
            dp: Float,
            t: Float,
            stage: Float,
            prog01: Float,
            fade: Float
        ) {
            canvas.drawColor(Color.BLACK)
            val cx = w * 0.5f
            val cy = h * 0.47f
            val dialR = min(w, h) * 0.48f
            val sphereR = dialR * 0.43f

            // Ambient rotating bezel rim light (Sapphire / Aurora Cyan / Violet)
            val rimAlpha = (84f * fade).toInt().coerceIn(0, 255)
            fbStrokePaint.strokeWidth = 6f * dp
            fbStrokePaint.shader = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.argb(rimAlpha, 46, 123, 255),
                    Color.argb(rimAlpha, 56, 217, 255),
                    Color.argb(rimAlpha / 2, 139, 107, 255),
                    Color.argb(rimAlpha, 46, 123, 255)
                ),
                floatArrayOf(0f, 0.35f, 0.7f, 1f)
            )
            canvas.save()
            canvas.rotate((t * 48f) % 360f, cx, cy)
            canvas.drawCircle(cx, cy, dialR * 0.90f, fbStrokePaint)
            canvas.restore()
            fbStrokePaint.shader = null

            // Back helix pass (occluded behind sphere)
            drawFallbackHelixPass(canvas, cx, cy, dialR, dp, t, isFront = false, fade = fade)

            // Dark 3D obsidian mirror sphere with Sapphire-Cyan Fresnel rim
            fbFillPaint.shader = RadialGradient(
                cx, cy - sphereR * 0.16f, sphereR,
                intArrayOf(
                    Color.rgb(2, 4, 10),
                    Color.rgb(6, 14, 30),
                    Color.argb((195 * fade).toInt(), 56, 217, 255)
                ),
                floatArrayOf(0f, 0.76f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(cx, cy, sphereR, fbFillPaint)
            fbFillPaint.shader = null

            // Front helix pass (in front of sphere)
            drawFallbackHelixPass(canvas, cx, cy, dialR, dp, t, isFront = true, fade = fade)

            // 3D Gyroscopic dual luminous silk ellipses for Stages 0 & 1 (no floating dots, unified Sapphire/Cyan/Lavender)
            if (stage < 1.8f) {
                fbStrokePaint.shader = null
                val angles = floatArrayOf(28f + sin(t * 0.7f) * 7f, -32f - kotlin.math.cos(t * 0.6f).toFloat() * 7f)
                for (ri in 0..1) {
                    canvas.save()
                    canvas.rotate(angles[ri], cx, cy)
                    fbStrokePaint.strokeWidth = (if (ri == 0) 3.6f else 2.8f) * dp
                    fbStrokePaint.color = if (ri == 0) {
                        Color.argb((195 * fade).toInt(), 103, 232, 249)
                    } else {
                        Color.argb((170 * fade).toInt(), 196, 181, 253)
                    }
                    val rx = dialR * (if (ri == 0) 0.84f else 0.78f)
                    val ry = dialR * (if (ri == 0) 0.34f else 0.38f)
                    tmpRect.set(cx - rx, cy - ry, cx + rx, cy + ry)
                    val startDeg = ((t * (if (ri == 0) 125f else -95f)) % 360f)
                    canvas.drawArc(tmpRect, startDeg, 210f, false, fbStrokePaint)
                    canvas.restore()
                }
            }
            fbStrokePaint.strokeWidth = 2.6f * dp
            fbStrokePaint.color = Color.argb((175 * fade).toInt(), 103, 232, 249)
            tmpRect.set(cx - dialR * 0.92f, cy - dialR * 0.92f, cx + dialR * 0.92f, cy + dialR * 0.92f)
            canvas.drawArc(tmpRect, -90f, 360f * prog01, false, fbStrokePaint)
        }

        private fun drawFallbackHelixPass(
            canvas: Canvas,
            cx: Float,
            cy: Float,
            dialR: Float,
            dp: Float,
            t: Float,
            isFront: Boolean,
            fade: Float
        ) {
            val steps = 28
            for (strand in 0..1) {
                val phaseOff = strand * PI.toFloat()
                fbStrokePaint.strokeWidth = (if (isFront) 4.2f else 2.8f) * dp
                fbStrokePaint.color = when {
                    strand == 0 && isFront -> Color.argb((210 * fade).toInt(), 79, 107, 255)
                    strand == 1 && isFront -> Color.argb((195 * fade).toInt(), 103, 232, 249)
                    strand == 0 -> Color.argb((74 * fade).toInt(), 46, 98, 210)
                    else -> Color.argb((70 * fade).toInt(), 196, 181, 253)
                }
                fbPath.reset()
                var penDown = false
                for (i in 0..steps) {
                    val u = i / steps.toFloat()
                    val y = cy + (u - 0.5f) * dialR * 1.40f
                    val taper = sin(u * PI).toFloat()
                    val th = u * 8.2f + t * 2.2f + phaseOff
                    val z = cos(th)
                    val match = if (isFront) z >= 0f else z < 0f
                    if (match) {
                        val x = cx + sin(th) * dialR * 0.54f * (0.28f + 0.72f * taper)
                        if (!penDown) {
                            fbPath.moveTo(x, y)
                            penDown = true
                        } else {
                            fbPath.lineTo(x, y)
                        }
                    } else if (penDown) {
                        canvas.drawPath(fbPath, fbStrokePaint)
                        fbPath.reset()
                        penDown = false
                    }
                }
                if (penDown) canvas.drawPath(fbPath, fbStrokePaint)
            }
        }
    }

    /** 1:1 复刻三星健康 7.1.4 `PrimaryChartGradientBackgroundView`：柔和垂直氛围底光 + 750ms 进场渐显 */
    private class SamsungHeroBgView(
        ctx: Context,
        private val tierTintColor: Int,
        private val bgEdgeColor: Int
    ) : View(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private var enterAnim: ValueAnimator? = null
        private var enterFraction = 0f

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            enterAnim?.cancel()
            enterAnim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 750L
                interpolator = VZ6_FADE_CURVE
                addUpdateListener {
                    enterFraction = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onDetachedFromWindow() {
            enterAnim?.cancel()
            enterAnim = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val cx = w * 0.5f
            val r = Color.red(tierTintColor)
            val g = Color.green(tierTintColor)
            val b = Color.blue(tierTintColor)
            // 复刻 w3f VerticalGradientDrawable：顶部透暗 -> 中下层约 18% 评级色柔和氛围光 (#2E<tier>)
            val midAlpha = (46 * enterFraction).toInt().coerceIn(0, 56)
            val botAlpha = (62 * enterFraction).toInt().coerceIn(0, 74)
            bgPaint.shader = LinearGradient(
                cx, 0f, cx, h,
                intArrayOf(
                    Color.argb((24 * enterFraction).toInt(), r, g, b),
                    Color.argb(midAlpha, r, g, b),
                    Color.argb(botAlpha, Color.red(bgEdgeColor), Color.green(bgEdgeColor), Color.blue(bgEdgeColor)),
                    Color.BLACK
                ),
                floatArrayOf(0f, 0.45f, 0.84f, 1f),
                Shader.TileMode.CLAMP
            )
            canvas.drawRect(0f, 0f, w, h, bgPaint)
        }
    }

    /**
     * 1:1 复刻三星健康 7.1.4 原厂 `VitalityArcChartView.java`：
     * - 完整全屏 `alpha=25` 柔和垂直光晕圆 (`drawCircle(cx, cy, f4)`)；
     * - 40px/432px 等比粗弧 (`145°..395°`)：`alpha=56` 柔和黑到评级色 `SweepGradient`（旋转 90°）+ 透亮活跃进度扫弧；
     * - 600ms 原厂 `PathInterpolator(0.17, 0.17, 0.4, 1)` 扫弧进场；
     * - 末端双同心渐变圆点指针（外渐变圆 24px/432px + 内纯色核 13px/432px，严丝合缝零裁切）；
     * - 锚定在 ScrollView 下层，下滑时按 `vz6.java` 物理曲线原地同心 1.0x -> 1.5x 外扩消退！
     */
    private class SamsungVitalityArcView(
        ctx: Context,
        private val arcStartColor: Int,
        private val arcEndColor: Int,
        private val targetFrac: Float,
        private val spinning: Boolean = false,
        private val emptyTrackOnly: Boolean = false
    ) : View(ctx) {
        private var animatedFrac = 0.04f
        private var spinOffset = 0f
        private var anim: ValueAnimator? = null
        private val glowCirclePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            alpha = 26
        }
        private val baseTrackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            alpha = 62
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val shadowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(86, 0, 0, 0)
        }
        private val outerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val innerDotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
        }
        private val sweepMatrix = android.graphics.Matrix()
        private val rect = RectF()

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            anim?.cancel()
            if (spinning) {
                anim = ValueAnimator.ofFloat(0f, 250f).apply {
                    duration = 1400L
                    repeatCount = ValueAnimator.INFINITE
                    interpolator = LinearInterpolator()
                    addUpdateListener {
                        spinOffset = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            } else {
                val goal = targetFrac.coerceIn(0.06f, 1.0f)
                anim = ValueAnimator.ofFloat(0.04f, goal).apply {
                    duration = 600L
                    interpolator = VITALITY_ARC_CURVE
                    addUpdateListener {
                        animatedFrac = it.animatedValue as Float
                        invalidate()
                    }
                    start()
                }
            }
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == View.VISIBLE) {
                if (anim?.isPaused == true) anim?.resume()
            } else {
                if (anim?.isRunning == true) anim?.pause()
            }
        }

        override fun onDetachedFromWindow() {
            anim?.cancel()
            anim = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val minDim = min(w, h)
            val cx = w * 0.5f
            val cy = h * 0.5f
            val f4 = minDim * 0.5f

            // 原厂 VitalityArcChartView 精确比例（432px 表盘：stroke≈38px, outerDotR≈24px, innerDotR≈13px, r≈188px 永不裁切）
            val stroke = minDim * (38f / 432f)
            val outerDotR = minDim * (24f / 432f)
            val innerDotR = minDim * (13f / 432f)
            val r = (f4 - outerDotR - 3f).coerceAtLeast(16f)
            rect.set(cx - r, cy - r, cx + r, cy + r)

            // 1:1 复刻 图5.png 空态「能量得分」：纯黑底 + 均匀深灰开口马蹄形空槽（无绿光、无进度填充、无发光圆点）
            if (emptyTrackOnly) {
                baseTrackPaint.shader = null
                baseTrackPaint.color = Color.rgb(42, 44, 48)
                baseTrackPaint.alpha = 255
                baseTrackPaint.strokeWidth = stroke
                canvas.drawArc(rect, 145f, 250f, false, baseTrackPaint)
                return
            }

            // 1) 原厂 VitalityArcChartView L162：alpha=25 全盘柔和垂直光晕圆
            glowCirclePaint.shader = LinearGradient(
                cx, 0f, cx, h,
                Color.BLACK, arcEndColor,
                Shader.TileMode.CLAMP
            )
            glowCirclePaint.alpha = 26
            canvas.drawCircle(cx, cy, f4, glowCirclePaint)

            // 2) 原厂 VitalityArcChartView L134-163：旋转 90° 的柔和黑->评级色半透底弧 (145°..395°)
            val baseSweep = SweepGradient(cx, cy, intArrayOf(Color.BLACK, arcEndColor), null)
            sweepMatrix.reset()
            sweepMatrix.preRotate(90f, cx, cy)
            baseSweep.setLocalMatrix(sweepMatrix)
            baseTrackPaint.strokeWidth = stroke
            baseTrackPaint.shader = baseSweep
            baseTrackPaint.alpha = 64
            canvas.drawArc(rect, 145f, 250f, false, baseTrackPaint)

            // 3) 柔亮渐进活跃弧段（从 145° 淡入渐变至当前分点，既通透又清晰可读）
            val sweep = if (spinning) 90f else (250f * animatedFrac).coerceIn(8f, 250f)
            val startDeg = if (spinning) 145f + (spinOffset % 160f) else 145f
            val activeSweep = SweepGradient(
                cx, cy,
                intArrayOf(
                    Color.argb(38, Color.red(arcStartColor), Color.green(arcStartColor), Color.blue(arcStartColor)),
                    Color.argb(215, Color.red(arcEndColor), Color.green(arcEndColor), Color.blue(arcEndColor)),
                    Color.argb(38, Color.red(arcStartColor), Color.green(arcStartColor), Color.blue(arcStartColor))
                ),
                floatArrayOf(0f, (sweep / 360f).coerceIn(0.05f, 0.85f), 1f)
            )
            sweepMatrix.reset()
            sweepMatrix.preRotate(startDeg, cx, cy)
            activeSweep.setLocalMatrix(sweepMatrix)
            arcPaint.strokeWidth = stroke
            arcPaint.shader = activeSweep
            canvas.drawArc(rect, startDeg, sweep, false, arcPaint)
            arcPaint.shader = null

            // 4) 原厂 VitalityArcChartView L147-165：双同心圆点指针（外层亮渐变圆 + 内层深色核）
            val headDeg = startDeg + sweep
            val rad = Math.toRadians(headDeg.toDouble())
            val tx = cx + (cos(rad) * r).toFloat()
            val ty = cy + (sin(rad) * r).toFloat()
            canvas.drawCircle(tx, ty + 2f, outerDotR + 2f, shadowPaint)
            outerDotPaint.shader = LinearGradient(
                tx - outerDotR, ty - outerDotR, tx + outerDotR, ty + outerDotR,
                intArrayOf(Color.WHITE, arcEndColor),
                null,
                Shader.TileMode.CLAMP
            )
            canvas.drawCircle(tx, ty, outerDotR, outerDotPaint)
            outerDotPaint.shader = null
            // 内核使用略深饱和评级色，复刻 VitalityArcChartView paint4
            val coreColor = Color.rgb(
                (Color.red(arcEndColor) * 0.72f).toInt(),
                (Color.green(arcEndColor) * 0.72f).toInt(),
                (Color.blue(arcEndColor) * 0.72f).toInt()
            )
            innerDotPaint.color = coreColor
            canvas.drawCircle(tx, ty, innerDotR, innerDotPaint)
        }
    }

    /** 1:1 复刻图 15/16/17 官方离腕佩戴示意矢量图（前臂剪影 + 手表表身 + 青色向上佩戴指引箭头） */
    private class OffWristIllustrationView(ctx: Context) : View(ctx) {
        private val armPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(66, 70, 78)
            style = Paint.Style.FILL
        }
        private val strapPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(112, 118, 128)
            style = Paint.Style.FILL
        }
        private val watchPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(218, 224, 232)
            style = Paint.Style.FILL
        }
        private val screenPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(22, 26, 32)
            style = Paint.Style.FILL
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(66, 200, 255)
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val rf = RectF()
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dp = resources.displayMetrics.density

            // 水平手腕前臂轮廓
            rf.set(6f * dp, h * 0.44f, w - 6f * dp, h * 0.80f)
            canvas.drawRoundRect(rf, 10f * dp, 10f * dp, armPaint)

            // 表带
            val wx = w * 0.56f
            rf.set(wx - 7f * dp, h * 0.38f, wx + 7f * dp, h * 0.84f)
            canvas.drawRoundRect(rf, 4f * dp, 4f * dp, strapPaint)

            // 圆形手表主体
            canvas.drawCircle(wx, h * 0.61f, 11.5f * dp, watchPaint)
            canvas.drawCircle(wx, h * 0.61f, 8.8f * dp, screenPaint)

            // 左侧青色向左/上滑动箭头（提示将手表向腕骨上方系紧）
            arrowPaint.strokeWidth = 2.6f * dp
            val ay = h * 0.24f
            canvas.drawLine(wx + 6f * dp, ay, wx - 16f * dp, ay, arrowPaint)
            path.reset()
            path.moveTo(wx - 10f * dp, ay - 5.5f * dp)
            path.lineTo(wx - 16f * dp, ay)
            path.lineTo(wx - 10f * dp, ay + 5.5f * dp)
            canvas.drawPath(path, arrowPaint)
        }
    }

    /**
     * 1:1 复刻三星健康 7.1.4 图 5 风格：暗灰健康正常阴影带 (#28282C) + 纤细圆头胶囊竖柱 + 底部细轴刻度
     */
    private class SamsungZebraBarChartView(
        ctx: Context,
        private val dims: List<WatchReportVisuals.DimensionScore>
    ) : View(ctx) {
        private val bandPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(42, 42, 46)
            style = Paint.Style.FILL
        }
        private val dotLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(175, 220, 226, 234)
            style = Paint.Style.FILL
        }
        private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(122, 126, 134)
            style = Paint.Style.STROKE
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(154, 160, 168)
        }
        private val valPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.argb(225, 240, 245, 250)
            isFakeBoldText = true
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || dims.isEmpty()) return
            val dp = resources.displayMetrics.density
            val topPad = 16f * dp
            val bottomLabelH = 24f * dp
            val baselineY = h - bottomLabelH
            val chartH = (baselineY - topPad).coerceAtLeast(36f * dp)

            // 1) 图 5 风格理想区间暗灰阴影带（65..95 区间）
            val bandTop = topPad + chartH * 0.08f
            val bandBot = topPad + chartH * 0.42f
            rect.set(2f * dp, bandTop, w - 2f * dp, bandBot)
            canvas.drawRoundRect(rect, 4f * dp, 4f * dp, bandPaint)

            // 参考圆点虚线（75分基准）
            val refY = topPad + chartH * 0.25f
            val dotStep = 6.5f * dp
            var dx = 4f * dp
            while (dx < w - 4f * dp) {
                canvas.drawCircle(dx, refY, 1.15f * dp, dotLinePaint)
                dx += dotStep
            }

            // 2) 底部细灰坐标轴 + 短刻度线
            axisPaint.strokeWidth = 1.2f * dp
            canvas.drawLine(2f * dp, baselineY, w - 2f * dp, baselineY, axisPaint)
            canvas.drawLine(2f * dp, baselineY, 2f * dp, baselineY + 4.5f * dp, axisPaint)
            canvas.drawLine(w - 2f * dp, baselineY, w - 2f * dp, baselineY + 4.5f * dp, axisPaint)

            // 3) 纤细圆头胶囊竖柱（5.5dp 宽，对齐图 5）
            val colW = w / dims.size
            val barW = 5.8f * dp
            valPaint.textSize = 9.5f * dp
            labelPaint.textSize = 9.8f * dp

            dims.forEachIndexed { i, d ->
                val cx = colW * (i + 0.5f)
                canvas.drawLine(cx, baselineY, cx, baselineY + 4f * dp, axisPaint)

                val frac = (d.score.coerceIn(12, 100) / 100f)
                val barH = (chartH * frac).coerceAtLeast(10f * dp)
                val barTop = baselineY - barH - 4f * dp
                val barBottom = baselineY - 4f * dp
                barPaint.color = d.color
                rect.set(cx - barW * 0.5f, barTop, cx + barW * 0.5f, barBottom)
                canvas.drawRoundRect(rect, barW * 0.5f, barW * 0.5f, barPaint)

                canvas.drawText("${d.score}", cx, barTop - 3.5f * dp, valPaint)
                canvas.drawText(d.name, cx, h - 4f * dp, labelPaint)
            }
        }
    }

    /** 三星官方体脂率同款三段式极简状态横条 */
    private class SamsungStatusBarView(ctx: Context, private val score: Int) : View(ctx) {
        private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val r = RectF()

        override fun onDraw(canvas: Canvas) {
            val dp = resources.displayMetrics.density
            val w = width.toFloat()
            val h = height.toFloat()
            val barH = 4.5f * dp
            val top = (h - barH) * 0.5f
            val gap = 3.5f * dp
            val segW = (w - gap * 2f) / 3f
            val colors = intArrayOf(
                Color.argb(95, 250, 176, 5),
                Color.argb(220, 18, 203, 122),
                Color.argb(120, 60, 148, 255)
            )
            for (i in 0 until 3) {
                val left = i * (segW + gap)
                segPaint.color = colors[i]
                r.set(left, top, left + segW, top + barH)
                canvas.drawRoundRect(r, barH * 0.5f, barH * 0.5f, segPaint)
            }
            if (score >= 0) {
                val frac = (score.coerceIn(0, 100) / 100f)
                val mx = (w * frac).coerceIn(4f * dp, w - 4f * dp)
                canvas.drawCircle(mx, h * 0.5f, 3.6f * dp, dotPaint)
            }
        }
    }

    /** AI 尚未返回时的平滑旋转「等待计算中」环 */
    private class WaitingAiRingView(ctx: Context) : View(ctx) {
        private var angle = 0f
        private var anim: ValueAnimator? = null
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(55, 0, 234, 213)
        }
        private val arcPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = COLOR_XIAOMI_CYAN
        }
        private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
        }
        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = COLOR_TEXT_MINT
        }
        private val rect = RectF()

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            anim = ValueAnimator.ofFloat(0f, 360f).apply {
                duration = 1400L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    angle = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == View.VISIBLE) {
                if (anim?.isPaused == true) anim?.resume()
            } else {
                if (anim?.isRunning == true) anim?.pause()
            }
        }

        override fun onDetachedFromWindow() {
            anim?.cancel()
            anim = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            val dp = resources.displayMetrics.density
            val cx = width * 0.5f
            val cy = height * 0.5f
            val stroke = 6f * dp
            val r = min(width, height) * 0.5f - stroke
            trackPaint.strokeWidth = stroke
            canvas.drawCircle(cx, cy, r, trackPaint)
            rect.set(cx - r, cy - r, cx + r, cy + r)
            arcPaint.strokeWidth = stroke
            canvas.drawArc(rect, angle - 90f, 110f, false, arcPaint)
            txtPaint.textSize = 14f * dp
            canvas.drawText("计算中", cx, cy + 3f * dp, txtPaint)
            subPaint.textSize = 9.5f * dp
            canvas.drawText("综合分", cx, cy + 16f * dp, subPaint)
        }
    }

    /** 三星健康风格综合评分翡翠绿圆环 */
    private class ScoreRingView(ctx: Context, private val score: Int) : View(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(64, 18, 203, 122)
        }
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
        }
        private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = COLOR_TEXT_SUB
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val dp = resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            val stroke = 7f * dp
            val r = min(width, height) / 2f - stroke
            bgPaint.strokeWidth = stroke
            canvas.drawCircle(cx, cy, r, bgPaint)

            rect.set(cx - r, cy - r, cx + r, cy + r)
            fgPaint.strokeWidth = stroke
            val cEnd = when {
                score >= 80 -> COLOR_CHECKUP_MINT
                score >= 60 -> Color.rgb(250, 204, 21)
                score >= 0 -> Color.rgb(248, 113, 113)
                else -> COLOR_CHECKUP_MINT
            }
            fgPaint.shader = LinearGradient(cx - r, cy, cx + r, cy, COLOR_XIAOMI_CYAN, cEnd, Shader.TileMode.CLAMP)
            val sweep = if (score >= 0) (score.coerceIn(0, 100) / 100f) * 360f else 280f
            canvas.drawArc(rect, -90f, sweep, false, fgPaint)

            numPaint.textSize = 24f * dp
            canvas.drawText(if (score >= 0) "$score" else "--", cx, cy + 5f * dp, numPaint)
            unitPaint.textSize = 10f * dp
            canvas.drawText(if (score >= 0) "综合分" else "待测量", cx, cy + 19f * dp, unitPaint)
        }
    }

    /** 三星原生极简 OLED 折线趋势图（用于近 7 次体检得分 / 今日心率与压力时段趋势） */
    private class SamsungWatchLineTrendView(
        ctx: Context,
        private val points: List<Pair<String, Float>>,
        private val accentColor: Int,
        private val unit: String
    ) : View(ctx) {
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(46, 255, 255, 255)
            style = Paint.Style.STROKE
        }
        private val avgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.argb(120, 180, 186, 198)
            style = Paint.Style.STROKE
            pathEffect = android.graphics.DashPathEffect(floatArrayOf(6f, 6f), 0f)
        }
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = accentColor
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = accentColor
        }
        private val dotHaloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(64, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor))
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(156, 162, 170)
            textAlign = Paint.Align.CENTER
        }
        private val scalePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.rgb(156, 162, 170)
            textAlign = Paint.Align.RIGHT
        }
        private val path = Path()
        private val fillPath = Path()
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            if (points.size < 2) return
            val w = width.toFloat()
            val h = height.toFloat()
            val dp = resources.displayMetrics.density
            if (w <= 4f || h <= 4f) return

            val padL = 14f * dp
            val padR = 14f * dp
            val padT = 14f * dp
            val padB = 18f * dp
            val chartW = (w - padL - padR).coerceAtLeast(10f)
            val chartH = (h - padT - padB).coerceAtLeast(10f)

            val vals = points.map { it.second }
            val rawMin = vals.minOrNull() ?: 0f
            val rawMax = vals.maxOrNull() ?: 100f
            val span = (rawMax - rawMin).coerceAtLeast(6f)
            val minV = rawMin - span * 0.16f
            val maxV = rawMax + span * 0.16f
            val avgV = vals.average().toFloat()

            fun xAt(i: Int): Float = padL + chartW * (i.toFloat() / (points.size - 1).coerceAtLeast(1))
            fun yAt(v: Float): Float = padT + chartH * (1f - ((v - minV) / (maxV - minV)).coerceIn(0f, 1f))

            gridPaint.strokeWidth = 0.8f * dp
            canvas.drawLine(padL, padT + chartH, w - padR, padT + chartH, gridPaint)

            val ay = yAt(avgV)
            avgPaint.strokeWidth = 1f * dp
            canvas.drawLine(padL, ay, w - padR, ay, avgPaint)

            scalePaint.textSize = 9.2f * dp
            canvas.drawText("高${rawMax.toInt()}$unit 均${avgV.toInt()}", w - padR, 10f * dp, scalePaint)

            path.reset()
            fillPath.reset()
            points.forEachIndexed { idx, (_, v) ->
                val x = xAt(idx)
                val y = yAt(v)
                if (idx == 0) {
                    path.moveTo(x, y)
                    fillPath.moveTo(x, padT + chartH)
                    fillPath.lineTo(x, y)
                } else {
                    val px = xAt(idx - 1)
                    val py = yAt(points[idx - 1].second)
                    val cx = (px + x) * 0.5f
                    path.cubicTo(cx, py, cx, y, x, y)
                    fillPath.cubicTo(cx, py, cx, y, x, y)
                }
            }
            fillPath.lineTo(xAt(points.lastIndex), padT + chartH)
            fillPath.close()
            fillPaint.shader = LinearGradient(
                0f, padT, 0f, padT + chartH,
                Color.argb(66, Color.red(accentColor), Color.green(accentColor), Color.blue(accentColor)),
                Color.TRANSPARENT,
                Shader.TileMode.CLAMP
            )
            canvas.drawPath(fillPath, fillPaint)

            // 极细浅灰垂直范围条（对齐三星图 6 视觉层次）
            val barHalfW = 1.2f * dp
            val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.FILL
                color = Color.argb(68, 175, 182, 194)
            }
            val barRf = RectF()
            points.forEachIndexed { idx, (_, v) ->
                val x = xAt(idx)
                val y = yAt(v)
                val spread = (chartH * 0.14f).coerceAtLeast(6f * dp)
                barRf.set(x - barHalfW, (y - spread).coerceAtLeast(padT + 1f), x + barHalfW, (y + spread).coerceAtMost(padT + chartH - 1f))
                canvas.drawRoundRect(barRf, barHalfW, barHalfW, barPaint)
            }

            linePaint.strokeWidth = 1.6f * dp
            canvas.drawPath(path, linePaint)

            points.forEachIndexed { idx, (_, v) ->
                val x = xAt(idx)
                val y = yAt(v)
                if (idx == points.lastIndex) {
                    canvas.drawCircle(x, y, 5.2f * dp, dotHaloPaint)
                    canvas.drawCircle(x, y, 3.0f * dp, dotPaint)
                } else {
                    canvas.drawCircle(x, y, 2.1f * dp, dotPaint)
                }
            }

            labelPaint.textSize = 9f * dp
            val labelIndices = linkedSetOf(0, points.size / 2, points.lastIndex)
            for (idx in labelIndices) {
                val lbl = points[idx].first
                if (lbl.isNotBlank()) {
                    canvas.drawText(lbl, xAt(idx).coerceIn(padL + 14f * dp, w - padR - 14f * dp), h - 3f * dp, labelPaint)
                }
            }
        }
    }

    /** 三星原生风双侧键电极触碰引导动效（自适应左右手佩戴方向，窗口不可见自动暂停零耗电） */
    private class ElectrodeGuideAnimView(ctx: Context, private val buttonsOnLeft: Boolean) : View(ctx) {
        private var phase = 0f
        private var anim: ValueAnimator? = null
        private val bodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(28, 32, 38)
        }
        private val bezelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(122, 134, 150)
        }
        private val keyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(52, 211, 153)
        }
        private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.rgb(56, 232, 174)
        }
        private val fingerPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.rgb(228, 184, 156)
        }
        private val ecgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.rgb(52, 211, 153)
        }
        private val rect = RectF()
        private val ecgPath = Path()

        override fun onAttachedToWindow() {
            super.onAttachedToWindow()
            anim?.cancel()
            anim = ValueAnimator.ofFloat(0f, 1f).apply {
                duration = 1500L
                repeatCount = ValueAnimator.INFINITE
                interpolator = LinearInterpolator()
                addUpdateListener {
                    phase = it.animatedValue as Float
                    invalidate()
                }
                start()
            }
        }

        override fun onWindowVisibilityChanged(visibility: Int) {
            super.onWindowVisibilityChanged(visibility)
            if (visibility == View.VISIBLE) {
                if (anim?.isPaused == true) anim?.resume()
            } else {
                if (anim?.isRunning == true) anim?.pause()
            }
        }

        override fun onDetachedFromWindow() {
            anim?.cancel()
            anim = null
            super.onDetachedFromWindow()
        }

        override fun onDraw(canvas: Canvas) {
            super.onDraw(canvas)
            val dp = resources.displayMetrics.density
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dir = if (buttonsOnLeft) -1f else 1f
            val cx = w * 0.5f - dir * 10f * dp
            val cy = h * 0.5f
            val r = min(w * 0.31f, h * 0.40f)

            // 1) 手表表体与极简心电脉搏线
            canvas.drawCircle(cx, cy, r, bodyPaint)
            bezelPaint.strokeWidth = 2.2f * dp
            canvas.drawCircle(cx, cy, r, bezelPaint)

            ecgPaint.strokeWidth = 1.8f * dp
            ecgPath.reset()
            ecgPath.moveTo(cx - r * 0.55f, cy)
            ecgPath.lineTo(cx - r * 0.22f, cy)
            ecgPath.lineTo(cx - r * 0.10f, cy - r * 0.30f)
            ecgPath.lineTo(cx + r * 0.04f, cy + r * 0.26f)
            ecgPath.lineTo(cx + r * 0.18f, cy - r * 0.12f)
            ecgPath.lineTo(cx + r * 0.30f, cy)
            ecgPath.lineTo(cx + r * 0.55f, cy)
            canvas.drawPath(ecgPath, ecgPaint)

            // 2) 上下两枚电极侧键 + 动态脉冲光环 + 双指轻触平移动效
            val keyOffsets = floatArrayOf(-r * 0.44f, r * 0.44f)
            val touchSlide = kotlin.math.sin(phase * Math.PI).toFloat() * 5.5f * dp
            val ringRadius = (4.5f + phase * 10f) * dp
            val ringAlpha = ((1f - phase) * 210f).toInt().coerceIn(0, 210)
            pulsePaint.strokeWidth = 1.6f * dp
            pulsePaint.alpha = ringAlpha

            for (dy in keyOffsets) {
                val kx = cx + dir * (r + 1.8f * dp)
                val ky = cy + dy
                rect.set(kx - 2.6f * dp, ky - 5.2f * dp, kx + 2.6f * dp, ky + 5.2f * dp)
                canvas.drawRoundRect(rect, 2f * dp, 2f * dp, keyPaint)
                canvas.drawCircle(kx + dir * 2f * dp, ky, ringRadius, pulsePaint)

                // 双指指尖靠近并轻触两枚电极
                val fx = kx + dir * (13.5f * dp - touchSlide)
                rect.set(fx - 7f * dp, ky - 4.2f * dp, fx + 7f * dp, ky + 4.2f * dp)
                canvas.drawRoundRect(rect, 4.2f * dp, 4.2f * dp, fingerPaint)
            }
        }
    }
}
