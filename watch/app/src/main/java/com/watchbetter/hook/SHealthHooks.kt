package com.watchbetter.hook

import android.app.Activity
import android.content.BroadcastReceiver
import android.content.Context
import android.content.ContextWrapper
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Color
import android.graphics.Typeface
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import com.watchbetter.RegionProfile
import com.watchbetter.RegionSection
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.ui.SoftFlatIcons
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import org.json.JSONArray
import org.json.JSONObject
import java.lang.ref.WeakReference
import kotlin.math.abs

/**
 * 三星健康 Wear OS (`com.samsung.android.wear.shealth` 6.30.7.007 / One UI 8 Watch) 全能 Hook v1.2：
 *
 * 模块 A · 首页极简绿色原生「一键体检」单卡注入（去 AI 味、用三星原生图标、翡翠绿卡片底色）
 *         - 点击卡片主体：直接在三星健康页内启动小米 Watch 5 风格一键体检（不跳回 WatchBetter）
 *         - 卡片内置「查看报告」按钮：直接在三星健康页内打开三星原生风格完整体检报告
 *         - 响应表盘绿色 Wear OS 小组件的直达广播/挂起指令
 * 模块 B · 三星健康全量加密库直读桥（含个人隐私档案 + 16+ 项生理指标，零残缺）
 * 模块 C · Watch 8 / Ultra / 国行受限功能全链路解锁
 */
object SHealthHooks {

    private const val TAG = "WatchBetter/SHealth"
    private const val CLIENT_CHECKUP = "custom.watchbetter_one_click_checkup"
    private const val CLIENT_REPORT = "custom.watchbetter_checkup_report"
    private const val CLIENT_NOISE = "custom.watchbetter_noise_monitor"
    private const val VIEW_TYPE_CHECKUP = 888
    private const val VIEW_TYPE_REPORT = 889
    private const val VIEW_TYPE_NOISE = 890
    private const val CUSTOM_CALL_ALL = "watchbetter.checkup.all"
    private const val TAG_REPORT_PILL = "wb_shealth_report_pill"
    private const val TAG_FALLBACK_BTN = "wb_shealth_fab"
    private const val ACTION_SHEALTH_INAPP = "com.watchbetter.SHEALTH_INAPP_ACTION"

    @Volatile private var lastObservedReportTime: Long = -1L
    @Volatile private var lastObservedReportState: String = ""
    @Volatile private var lastObservedNoiseTs: Long = -1L
    @Volatile private var inAppReceiverRegistered = false
    private val ensuredCompanionLinkOnStart = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var currentActivityRef: WeakReference<Activity>? = null
    @Volatile private var homeActivityRef: WeakReference<Activity>? = null
    @Volatile private var lastCardClickMs: Long = 0L
    @Volatile private var lastDispatchedTriggerTs: Long = 0L

    // 7.1.4 首页卡片类与资源缓存（消除滚动 bind 时的重复反射查找与 Drawable 重建）
    @Volatile private var home714ClassesReady = false
    @Volatile private var cachedAuaCls: Class<*>? = null
    @Volatile private var cachedMj7Cls: Class<*>? = null
    @Volatile private var cachedNj7Cls: Class<*>? = null
    @Volatile private var cachedP8fCls: Class<*>? = null
    @Volatile private var cachedPf6Cls: Class<*>? = null
    @Volatile private var cachedG14Cls: Class<*>? = null
    private val cachedBgByRes = java.util.concurrent.ConcurrentHashMap<Int, android.graphics.drawable.Drawable>()
    private val cachedIconByKey = java.util.concurrent.ConcurrentHashMap<String, android.graphics.drawable.Drawable>()

    // nv1 分场景区域 3s 内存缓存
    @Volatile private var cachedRegionAtMs: Long = 0L
    @Volatile private var cachedMapProfile: RegionProfile = RegionSection.SHEALTH_MAP.optimalDefault
    @Volatile private var cachedHealthProfile: RegionProfile = RegionSection.SHEALTH_HEALTH.optimalDefault

    // Watch 7 原生听力健康 (7.1.4.001) 麦克风直驱桥状态（严格仅在前台 HearingMainActivity 活跃时录音，绝不后台常驻 AudioIn 唤醒锁！）
    private val hearingMicRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    private val hearingActivityVisible = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var hearingMicThread: Thread? = null
    private val hearingBgRunning = java.util.concurrent.atomic.AtomicBoolean(false)
    @Volatile private var hearingBgThread: Thread? = null
    @Volatile private var activeX07Ref: WeakReference<Any>? = null
    private val hearingPendingSamples = ArrayList<Any>()
    private val hearingPendingReadings = ArrayList<Pair<Long, Int>>()
    private val hearingSampleLock = Any()

    private fun stopHearingMicLoopGlobal() {
        hearingMicRunning.set(false)
        hearingMicThread?.let { runCatching { it.interrupt() } }
        hearingMicThread = null
    }

    fun handle(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        val isSHealth714 = XposedHelpers.findClassIfExists(
            "com.samsung.android.wear.shealth.app.home.HomeActivity", cl
        ) != null &&
            XposedHelpers.findClassIfExists("hk7", cl) != null &&
            XposedHelpers.findClassIfExists("sxb", cl) != null
        val isSHealth630 = !isSHealth714 &&
            XposedHelpers.findClassIfExists(
                "com.samsung.android.wear.shealth.app.home.HomeFragment", cl
            ) != null &&
            XposedHelpers.findClassIfExists("z51", cl) != null

        armed += when {
            isSHealth714 -> "ver=7.1.4"
            isSHealth630 -> "ver=6.30"
            else -> "ver=generic"
        }

        hookActivityTrackingAndTileTrigger(cl)

        if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_AI_TILE, true)) {
            if (isSHealth714 && hookNativeHomeTile714(cl)) {
                armed += "home714(checkup+report)"
            } else if (isSHealth630 && hookNativeHomeTile(cl)) {
                armed += "greenNativeCard(checkup+report)"
            } else if (hookOverlayFallback(lpparam)) {
                armed += "overlayFallback"
            }
        }

        if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_DATA_BRIDGE, true)) {
            if (hookHealthDataBridge(cl)) armed += "fullDbBridge"
        }

        if (hookSHealthMeasurementSettings(cl)) armed += "autoCheckupSetting"

        armed += when {
            isSHealth714 -> hookExclusiveFeatures714(cl)
            isSHealth630 -> hookExclusiveFeatures(cl)
            else -> hookUniversalFeatureManager(cl)
        }

        XposedBridge.log("$TAG armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    /** 追踪三星健康前台 Activity（区分 HomeActivity 与普通页，销毁时清空避免 BadTokenException） */
    private fun hookActivityTrackingAndTileTrigger(cl: ClassLoader) {
        fun checkIntentOrPendingAction(act: Activity, intent: Intent?) {
            val intentMode = intent?.getStringExtra("wb_tile_mode")?.takeIf { it.isNotBlank() }
            if (intentMode != null) {
                val ts = intent.getLongExtra("wb_tile_ts", System.currentTimeMillis())
                runCatching { intent.removeExtra("wb_tile_mode") }
                WatchBetterPrefs.consumePendingSHealthActionHook()
                @Suppress("DEPRECATION")
                runCatching { act.overridePendingTransition(0, 0) }
                Handler(Looper.getMainLooper()).postAtFrontOfQueue {
                    val live = resolveLiveActivity(null) ?: act
                    if (!live.isFinishing && !live.isDestroyed) {
                        dispatchTriggeredActionOnce(live, cl, intentMode, ts)
                    }
                }
                return
            }
            val pending = WatchBetterPrefs.consumePendingSHealthActionHook()
            if (pending != null) {
                val ts = System.currentTimeMillis()
                @Suppress("DEPRECATION")
                runCatching { act.overridePendingTransition(0, 0) }
                Handler(Looper.getMainLooper()).postAtFrontOfQueue {
                    val live = resolveLiveActivity(null) ?: act
                    if (!live.isFinishing && !live.isDestroyed) {
                        dispatchTriggeredActionOnce(live, cl, pending, ts)
                    }
                }
            }
        }

        runHook("activityTracker") {
            val actCls = XposedHelpers.findClass("android.app.Activity", cl)
            XposedBridge.hookAllMethods(actCls, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    if (!act.isFinishing && !act.isDestroyed) {
                        currentActivityRef = WeakReference(act)
                        val name = act.javaClass.name
                        if (name.contains("HomeActivity", ignoreCase = true) ||
                            name.contains("Dashboard", ignoreCase = true)
                        ) {
                            homeActivityRef = WeakReference(act)
                        }
                        if (name.contains("Hearing", ignoreCase = true)) {
                            hearingActivityVisible.set(true)
                        }
                    }
                    ensureInAppActionReceiver(act.applicationContext, cl)
                    checkIntentOrPendingAction(act, act.intent)
                }
            })
            XposedBridge.hookAllMethods(actCls, "onNewIntent", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    if (!act.isFinishing && !act.isDestroyed) {
                        currentActivityRef = WeakReference(act)
                    }
                    ensureInAppActionReceiver(act.applicationContext, cl)
                    val newIntent = param.args.firstOrNull() as? Intent ?: return
                    checkIntentOrPendingAction(act, newIntent)
                }
            })
            XposedBridge.hookAllMethods(actCls, "onPause", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    if (act.javaClass.name.contains("Hearing", ignoreCase = true)) {
                        hearingActivityVisible.set(false)
                        stopHearingMicLoopGlobal()
                    }
                }
            })
            XposedBridge.hookAllMethods(actCls, "onDestroy", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    if (act.javaClass.name.contains("Hearing", ignoreCase = true)) {
                        hearingActivityVisible.set(false)
                        stopHearingMicLoopGlobal()
                    }
                    if (currentActivityRef?.get() === act) currentActivityRef = null
                    if (homeActivityRef?.get() === act) homeActivityRef = null
                }
            })
        }
    }

    private fun unwrapActivity(ctx: Context?): Activity? {
        var cur = ctx
        var depth = 0
        while (cur != null && depth < 12) {
            if (cur is Activity) {
                return if (!cur.isFinishing && !cur.isDestroyed) cur else null
            }
            cur = if (cur is ContextWrapper) cur.baseContext else null
            depth++
        }
        return null
    }

    private fun resolveLiveActivity(v: View?): Activity? {
        unwrapActivity(v?.rootView?.context)?.let { return it }
        unwrapActivity(v?.context)?.let { return it }
        currentActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { return it }
        homeActivityRef?.get()?.takeIf { !it.isFinishing && !it.isDestroyed }?.let { return it }
        return null
    }

    private fun launchWatchBetterFallback(ctx: Context, route: String) {
        runCatching {
            val launch = Intent().apply {
                setClassName(WatchBetterPrefs.MODULE_PKG, "com.watchbetter.ui.MainActivity")
                putExtra("route", route)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            ctx.startActivity(launch)
        }.onFailure {
            XposedBridge.log("$TAG launchWatchBetterFallback($route) failed: $it")
        }
    }

    private fun ensureInAppActionReceiver(appCtx: Context, cl: ClassLoader) {
        if (ensuredCompanionLinkOnStart.compareAndSet(false, true)) {
            Handler(Looper.getMainLooper()).postDelayed({
                runCatching {
                    appCtx.sendBroadcast(
                        Intent("com.watchbetter.ACTION_ENSURE_COMPANION_LINK").apply {
                            setClassName(WatchBetterPrefs.MODULE_PKG, "com.watchbetter.companion.CompanionAutoStartReceiver")
                            addFlags(Intent.FLAG_INCLUDE_STOPPED_PACKAGES)
                        }
                    )
                }
            }, 8_000L)
        }
        if (inAppReceiverRegistered) return
        inAppReceiverRegistered = true
        runCatching {
            val rx = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    if (intent.action != ACTION_SHEALTH_INAPP) return
                    val mode = intent.getStringExtra("wb_tile_mode") ?: "checkup"
                    val ts = intent.getLongExtra("wb_tile_ts", System.currentTimeMillis())
                    // 必须先确认有存活前台 Activity 再消费挂起标记，避免广播早于 onResume 到达时误吞测量指令！
                    val act = resolveLiveActivity(null) ?: return
                    WatchBetterPrefs.consumePendingSHealthActionHook()
                    Handler(Looper.getMainLooper()).post {
                        if (!act.isFinishing && !act.isDestroyed) {
                            dispatchTriggeredActionOnce(act, cl, mode, ts)
                        }
                    }
                }
            }
            val filter = IntentFilter(ACTION_SHEALTH_INAPP)
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(rx, filter)
            }
        }
    }

    private fun dispatchTriggeredActionOnce(act: Activity, cl: ClassLoader, mode: String, triggerTs: Long) {
        if (triggerTs > 0L && triggerTs == lastDispatchedTriggerTs) return
        if (triggerTs > 0L) lastDispatchedTriggerTs = triggerTs
        XposedBridge.log("$TAG dispatchInAppAction($mode, ts=$triggerTs) on ${act.javaClass.simpleName}")
        dispatchInAppAction(act, cl, mode)
    }

    private fun dispatchInAppAction(act: Activity, cl: ClassLoader, mode: String) {
        when (mode) {
            "noise", "hearing" -> {
                if (!tryLaunchNativeNoiseActivity(act) && !InAppCheckupUi.showNoiseDialog(act, cl)) {
                    launchWatchBetterFallback(act, "noise")
                }
            }
            "measure" -> {
                if (!InAppCheckupUi.showCheckupDialog(act, cl, autoStart = true)) {
                    launchWatchBetterFallback(act, "checkup")
                }
            }
            "report", "checkup" -> {
                if (!InAppCheckupUi.showCheckupDialog(act, cl, autoStart = false)) {
                    launchWatchBetterFallback(act, mode)
                }
            }
            else -> {
                if (!InAppCheckupUi.showCheckupDialog(act, cl, autoStart = false)) {
                    launchWatchBetterFallback(act, "checkup")
                }
            }
        }
    }

    // =========================================================================
    // 模块 A-7.1.4：三星健康 7.1.4.001 (One UI 8.5 Watch) HomeActivity + hk7 + oj7 单一聚合入口「全身体检」
    // 注：彻底合并「全身体检」与「查看报告」为单一横栏，副标直接显示 `72 | 一般`（与能量得分 1:1 对齐），
    //     点按直接进入融合评分/实测/报告的原生一体化页面！
    // =========================================================================

    private fun hookNativeHomeTile714(cl: ClassLoader): Boolean {
        val homeActCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.wear.shealth.app.home.HomeActivity", cl
        ) ?: return false
        val adapterCls = XposedHelpers.findClassIfExists("hk7", cl) ?: return false
        val collectorCls = XposedHelpers.findClassIfExists("fj7", cl) ?: return false

        fun injectIntoList714(src: List<*>): ArrayList<String> {
            val out = ArrayList<String>(src.size + 1)
            for (item in src) {
                val s = item as? String ?: continue
                if (s != CLIENT_CHECKUP && s != CLIENT_REPORT) out.add(s)
            }
            if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_AI_TILE, true)) {
                val headerIdx = out.indexOf("app.home.header")
                val insertAt = if (headerIdx >= 0) headerIdx + 1 else 0
                out.add(insertAt.coerceAtMost(out.size), CLIENT_CHECKUP)
            }
            return out
        }

        if (!home714ClassesReady) {
            home714ClassesReady = true
            cachedAuaCls = XposedHelpers.findClassIfExists("aua", cl)
            cachedMj7Cls = XposedHelpers.findClassIfExists("mj7", cl)
            cachedNj7Cls = XposedHelpers.findClassIfExists("nj7", cl)
            cachedP8fCls = XposedHelpers.findClassIfExists("p8f", cl)
            cachedPf6Cls = XposedHelpers.findClassIfExists("pf6", cl)
            cachedG14Cls = XposedHelpers.findClassIfExists("g14", cl)
        }

        return runHook("nativeHomeTile714") {
            // 1. 拦截 fj7.emit (case 0: 列表下发到 hk7)，在 app.home.header 之后插入全身体检 + 查看报告
            XposedBridge.hookAllMethods(collectorCls, "emit", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (runCatching { XposedHelpers.getIntField(param.thisObject, "i") }.getOrDefault(-1) != 0) return
                    val orig = param.args.firstOrNull() as? List<*> ?: return
                    param.args[0] = injectIntoList714(orig)
                }
            })

            // 2. 允许 SeslwWearableRecyclerView 对自定义卡片启用边缘缩放动效
            XposedHelpers.findAndHookMethod(
                adapterCls, "a", Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pos = param.args[0] as? Int ?: return
                        val sid = serviceIdAt714(param.thisObject, pos)
                        if (sid == CLIENT_CHECKUP || sid == CLIENT_REPORT) {
                            param.result = true
                        }
                    }
                }
            )

            // 3. 拦截 hk7.i(gxa, int) (onBindViewHolder) 绑定原生 oj7 (HomeCardView)
            XposedBridge.hookAllMethods(adapterCls, "i", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.size != 2) return
                    val pos = param.args[1] as? Int ?: return
                    val sid = serviceIdAt714(param.thisObject, pos) ?: return
                    if (sid != CLIENT_CHECKUP && sid != CLIENT_REPORT) return
                    val holder = param.args[0] ?: return
                    try {
                        val card = XposedHelpers.getObjectField(holder, "y") as? View ?: return
                        when (sid) {
                            CLIENT_CHECKUP -> bindCheckupEntryCard714(card, cl)
                            CLIENT_REPORT -> bindReportEntryCard714(card, cl)
                        }
                        param.result = null
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG hk7.i bind card failed: $t")
                    }
                }
            })

            // 4. 返回 HomeActivity 时若体检报告时间/状态有更新，立即刷新 hk7 列表副标题
            XposedHelpers.findAndHookMethod(homeActCls, "onResume", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching {
                        val latest = WatchBetterPrefs.readLatestReportHook(forceReload = true)
                        val ts = latest?.timestamp ?: 0L
                        val st = "${latest?.state.orEmpty()}:${latest?.durationMs ?: 0L}:${latest?.score ?: -1}"
                        if (ts != lastObservedReportTime || st != lastObservedReportState) {
                            lastObservedReportTime = ts
                            lastObservedReportState = st
                            val adapter = XposedHelpers.callMethod(param.thisObject, "x") ?: return@runCatching
                            XposedHelpers.callMethod(adapter, "e")
                        }
                    }
                }
            })
        }
    }

    private fun serviceIdAt714(adapter: Any, pos: Int): String? {
        return try {
            @Suppress("UNCHECKED_CAST")
            val list = XposedHelpers.getObjectField(adapter, "e") as? List<Any?> ?: return null
            if (pos !in list.indices) return null
            list[pos] as? String
        } catch (_: Throwable) {
            null
        }
    }

    private fun bindCheckupEntryCard714(card: View, cl: ClassLoader) {
        val latest = WatchBetterPrefs.readLatestReportHook()
        val isOfflineWaiting = latest != null && (
            latest.state == "waiting_phone" || latest.state == "cached" ||
                (latest.pendingSnapshotTs > 0L && latest.pendingSnapshotTs > latest.timestamp)
            )
        val hasValidScore = !isOfflineWaiting && latest != null && latest.score >= 0
        val primaryVal: String
        val primaryUnit: String?
        when {
            latest?.state == "analyzing" -> {
                primaryVal = "生成中"
                primaryUnit = null
            }
            hasValidScore -> {
                primaryVal = latest!!.score.toString()
                primaryUnit = when {
                    latest.score >= 85 -> "优秀"
                    latest.score >= 75 -> "良好"
                    latest.score >= 60 -> "一般"
                    else -> "注意"
                }
            }
            else -> {
                // 1:1 复刻 图10.png 底部无数据「能量得分」卡：仅白字标题 + 银灰图标 + 暗灰底色，无「待连手机」与亮绿光晕
                primaryVal = ""
                primaryUnit = null
            }
        }
        bindOneUi8HomeCard(
            card = card,
            cl = cl,
            title = "全身体检",
            primaryValue = primaryVal,
            primaryUnit = primaryUnit,
            whiteIcon = SoftFlatIcons.fullBodyCheckupDrawable(if (hasValidScore) Color.WHITE else Color.rgb(184, 188, 194)),
            fallbackIcon = if (hasValidScore) SoftFlatIcons.fullBodyCheckupDrawable() else SoftFlatIcons.fullBodyCheckupDrawable(Color.rgb(184, 188, 194)),
            nativeBgResId = if (hasValidScore) 2131231970 else 2131231976, // 0x7f0804e8 三星 7.1.4 官方无数据能量得分渐变底
            nj7Ordinal = if (hasValidScore) 0 else -1,
            fallbackGlowLeft = if (hasValidScore) Color.rgb(18, 56, 36) else Color.rgb(34, 36, 41)
        ) { clickedView ->
            val liveAct = resolveLiveActivity(clickedView)
            val shown = liveAct != null && InAppCheckupUi.showCheckupDialog(liveAct, cl, autoStart = false)
            if (!shown) {
                launchWatchBetterFallback(liveAct ?: clickedView.context, "checkup")
            }
        }
    }

    private fun bindReportEntryCard714(card: View, cl: ClassLoader) {
        val latest = WatchBetterPrefs.readLatestReportHook()
        val isOfflineWaiting = latest != null && (
            latest.state == "waiting_phone" || latest.state == "cached" ||
                (latest.pendingSnapshotTs > 0L && latest.pendingSnapshotTs > latest.timestamp)
            )
        val primaryVal: String
        val primaryUnit: String?
        when {
            isOfflineWaiting -> {
                primaryVal = "待连手机"
                primaryUnit = null
            }
            latest?.state == "analyzing" -> {
                primaryVal = "生成中"
                primaryUnit = null
            }
            latest != null && latest.score >= 0 -> {
                primaryVal = latest.score.toString()
                primaryUnit = when {
                    latest.score >= 85 -> "优秀"
                    latest.score >= 75 -> "良好"
                    latest.score >= 60 -> "一般"
                    else -> "注意"
                }
            }
            latest != null && latest.hasContent() -> {
                primaryVal = "已生成"
                primaryUnit = null
            }
            else -> {
                primaryVal = "暂无"
                primaryUnit = null
            }
        }
        bindOneUi8HomeCard(
            card = card,
            cl = cl,
            title = "查看报告",
            primaryValue = primaryVal,
            primaryUnit = primaryUnit,
            whiteIcon = SoftFlatIcons.checkupReportDrawable(Color.WHITE),
            fallbackIcon = SoftFlatIcons.checkupReportDrawable(),
            nativeBgResId = 2131231969, // 三星 7.1.4 原生左半发光蓝底 (oj7 / nj7.k)
            nj7Ordinal = 1,             // gradient_chart_08 (深海蓝 3D 质感)
            fallbackGlowLeft = Color.rgb(18, 38, 62)
        ) { clickedView ->
            val liveAct = resolveLiveActivity(clickedView)
            val shown = liveAct != null && InAppCheckupUi.showReportDialog(liveAct, cl, WatchBetterPrefs.readLatestReportHook())
            if (!shown) {
                launchWatchBetterFallback(liveAct ?: clickedView.context, "report")
            }
        }
    }

    /**
     * 1:1 调用三星健康 7.1.4.001 原生渲染管线（oj7 / aua / mj7 / pf6 / g14）：
     * - 背景：原生 aua(ctx.getDrawable(2131231970/2131231969)) —— 仅左半区柔和光晕，右半平黑 #1C1C1D，零描边
     * - 图标：原生 mj7(ctx, whiteSilhouette, nj7[ordinal]) —— 自动赋予三星原生 3D 渐变与内高光
     * - 标题与副标：严格走三星原生 TextAppearance 2132083637 + p8f.x + pf6/g14，100% 继承系统自定义字体且零截断！
     */
    private fun bindOneUi8HomeCard(
        card: View,
        cl: ClassLoader,
        title: String,
        primaryValue: String,
        primaryUnit: String?,
        whiteIcon: android.graphics.drawable.Drawable,
        fallbackIcon: android.graphics.drawable.Drawable,
        nativeBgResId: Int,
        nj7Ordinal: Int,
        fallbackGlowLeft: Int,
        onClick: (View) -> Unit
    ) {
        val ctx = card.context
        val dp = card.resources.displayMetrics.density
        var bindingRoot: View? = null
        try {
            // 1) 原生左半柔光无边框背景（按 resId 缓存，避免每次滚动绑定重复创建）
            val nativeBg = if (nativeBgResId != 0) {
                cachedBgByRes[nativeBgResId] ?: runCatching {
                    val auaCls = cachedAuaCls
                    val baseDr = ctx.getDrawable(nativeBgResId)
                    val built = if (auaCls != null && baseDr != null) {
                        XposedHelpers.newInstance(auaCls, baseDr) as? android.graphics.drawable.Drawable
                    } else baseDr
                    built?.also { cachedBgByRes[nativeBgResId] = it }
                }.getOrNull()
            } else null

            card.background = nativeBg ?: GradientDrawable(
                GradientDrawable.Orientation.LEFT_RIGHT,
                intArrayOf(fallbackGlowLeft, Color.rgb(28, 28, 29), Color.rgb(28, 28, 29))
            ).apply {
                cornerRadius = 999f * dp
            }

            // 2) 原生 3D 立体质感图标（按 title:nj7Ordinal 缓存）
            val iconCacheKey = "$title:$nj7Ordinal"
            val glossyIcon = if (nj7Ordinal >= 0) {
                cachedIconByKey[iconCacheKey] ?: runCatching {
                    val mj7Cls = cachedMj7Cls
                    val nj7Cls = cachedNj7Cls
                    val nj7Const = nj7Cls?.enumConstants?.getOrNull(nj7Ordinal)
                    if (mj7Cls != null && nj7Const != null) {
                        (XposedHelpers.newInstance(mj7Cls, ctx, whiteIcon, nj7Const) as? android.graphics.drawable.Drawable)
                            ?.also { cachedIconByKey[iconCacheKey] = it }
                    } else null
                }.getOrNull() ?: fallbackIcon
            } else fallbackIcon

            val binding = XposedHelpers.getObjectField(card, "C")
            if (binding != null) {
                bindingRoot = runCatching { XposedHelpers.callMethod(binding, "getRoot") as? View }.getOrNull()

                // 3) 标题（严格对齐三星 7.1.4 oj7.smali：无数据时用大白字 0x7f070c2f / 0x7f0603ed 并隐藏 E 垂直居中）
                val isEmptyCard = primaryValue.isBlank() && primaryUnit.isNullOrBlank()
                var nativeTypeface: Typeface? = null
                (XposedHelpers.getObjectField(binding, "I") as? TextView)?.apply {
                    text = title
                    runCatching { setTextAppearance(2132083637) }
                    runCatching {
                        val p8fCls = cachedP8fCls
                        if (p8fCls != null) {
                            XposedHelpers.callStaticMethod(p8fCls, "x", this, if (isEmptyCard) 2131168303 else 2131168302)
                        }
                    }
                    runCatching { setTextColor(ctx.getColor(if (isEmptyCard) 2131100653 else 2131100654)) }
                        .onFailure { setTextColor(if (isEmptyCard) Color.WHITE else Color.rgb(198, 202, 208)) }
                    visibility = View.VISIBLE
                    nativeTypeface = typeface
                }

                // 4) 图标位（F）
                (XposedHelpers.getObjectField(binding, "F") as? ImageView)?.apply {
                    visibility = View.VISIBLE
                    background = null
                    clearColorFilter()
                    setPadding(0, 0, 0, 0)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(glossyIcon)
                }

                (XposedHelpers.getObjectField(binding, "H") as? View)?.visibility = View.GONE
                (XposedHelpers.getObjectField(binding, "D") as? View)?.visibility = View.GONE

                // 5) 副标数值位（E）：无数据时完全清空隐藏（严格对齐 oj7.smali）；有数据时走原生 pf6 / g14
                (XposedHelpers.getObjectField(binding, "E") as? FrameLayout)?.apply {
                    removeAllViews()
                    if (isEmptyCard) {
                        visibility = View.GONE
                        return@apply
                    }
                    visibility = View.VISIBLE
                    val nativeSubView = runCatching {
                        if (!primaryUnit.isNullOrBlank()) {
                            val pf6Cls = cachedPf6Cls
                            if (pf6Cls != null) {
                                val fn = XposedHelpers.newInstance(pf6Cls, primaryValue, primaryUnit, 1)
                                XposedHelpers.callMethod(fn, "invoke", ctx) as? View
                            } else null
                        } else {
                            val g14Cls = cachedG14Cls
                            if (g14Cls != null) {
                                val fn = XposedHelpers.newInstance(g14Cls, primaryValue, 7)
                                XposedHelpers.callMethod(fn, "invoke", ctx) as? View
                            } else null
                        }
                    }.getOrNull()

                    if (nativeSubView != null) {
                        addView(nativeSubView)
                    } else {
                        val displayTxt = if (!primaryUnit.isNullOrBlank()) "$primaryValue $primaryUnit" else primaryValue
                        addView(TextView(context).apply {
                            text = displayTxt
                            textSize = if (!primaryUnit.isNullOrBlank()) 17f else 15f
                            if (nativeTypeface != null) typeface = nativeTypeface
                            setTextColor(Color.WHITE)
                            maxLines = 1
                            ellipsize = android.text.TextUtils.TruncateAt.END
                            includeFontPadding = false
                        })
                    }
                }
            }
            card.contentDescription = "$title, $primaryValue${primaryUnit.orEmpty()}"
        } catch (t: Throwable) {
            XposedBridge.log("$TAG bindOneUi8HomeCard($title) partial error: $t")
        }

        val clickHandler = View.OnClickListener { v ->
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastCardClickMs < 350L) return@OnClickListener
            lastCardClickMs = now
            onClick(v)
        }
        card.isClickable = true
        card.isFocusable = true
        card.setOnClickListener(clickHandler)
        if (bindingRoot != null && bindingRoot !== card) {
            bindingRoot.isClickable = true
            bindingRoot.setOnClickListener(clickHandler)
        }
    }

    // =========================================================================
    // 模块 A-6.30：三星健康 6.30.7.007 首页原生双入口卡片（「全身体检」+「查看报告」，扁平柔化无圆框图标）
    // =========================================================================

    private fun hookNativeHomeTile(cl: ClassLoader): Boolean {
        val homeFragCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.wear.shealth.app.home.HomeFragment", cl
        ) ?: return false
        val serviceIdCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.app.shealth.app.service.HServiceId", cl
        ) ?: return false
        val adapterCls = XposedHelpers.findClassIfExists("z51", cl) ?: return false

        fun injectCardsIfMissing(homeFrag: Any) {
            if (!WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_AI_TILE, true)) return
            val binding = XposedHelpers.getObjectField(homeFrag, "k0") ?: return
            val rv = XposedHelpers.getObjectField(binding, "w") ?: return
            val adapter = XposedHelpers.callMethod(rv, "getAdapter") ?: return
            if (!adapterCls.isInstance(adapter)) return

            @Suppress("UNCHECKED_CAST")
            val list = XposedHelpers.getObjectField(adapter, "d") as? MutableList<Any?> ?: return
            val hasCheckup = list.any { clientOf(it) == CLIENT_CHECKUP }
            val hasReport = list.any { clientOf(it) == CLIENT_REPORT }
            val hasNoise = list.any { clientOf(it) == CLIENT_NOISE }
            val wantNoise = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_NOISE_CARD, true)
            val latestReport = WatchBetterPrefs.readLatestReportHook()
            val latestNoise = WatchBetterPrefs.readNoiseStatusHook()

            var changed = false
            if (!hasCheckup) {
                val checkupId = XposedHelpers.callStaticMethod(serviceIdCls, "from", CLIENT_CHECKUP)
                val insertIdx = if (list.isNotEmpty()) 1 else 0
                list.add(insertIdx, checkupId)
                changed = true
            }
            if (!hasReport) {
                val reportId = XposedHelpers.callStaticMethod(serviceIdCls, "from", CLIENT_REPORT)
                val checkupIdx = list.indexOfFirst { clientOf(it) == CLIENT_CHECKUP }
                val insertIdx = if (checkupIdx >= 0) checkupIdx + 1 else if (list.isNotEmpty()) 1 else 0
                list.add(insertIdx.coerceAtMost(list.size), reportId)
                changed = true
            }
            if (wantNoise && !hasNoise) {
                val noiseId = XposedHelpers.callStaticMethod(serviceIdCls, "from", CLIENT_NOISE)
                val reportIdx = list.indexOfFirst { clientOf(it) == CLIENT_REPORT }
                val insertIdx = if (reportIdx >= 0) reportIdx + 1 else if (list.isNotEmpty()) 1 else 0
                list.add(insertIdx.coerceAtMost(list.size), noiseId)
                changed = true
            } else if (!wantNoise && hasNoise) {
                list.removeAll { clientOf(it) == CLIENT_NOISE }
                changed = true
            }
            val currentRptTs = latestReport?.timestamp ?: 0L
            val currentRptState = "${latestReport?.state.orEmpty()}:${latestReport?.durationMs ?: 0L}:${latestReport?.score ?: -1}"
            val currentNoiseTs = latestNoise?.timestamp ?: 0L
            if (changed ||
                currentRptTs != lastObservedReportTime ||
                currentRptState != lastObservedReportState ||
                currentNoiseTs != lastObservedNoiseTs
            ) {
                lastObservedReportTime = currentRptTs
                lastObservedReportState = currentRptState
                lastObservedNoiseTs = currentNoiseTs
                @Suppress("UNCHECKED_CAST")
                val typeCache = XposedHelpers.getObjectField(adapter, "e") as? MutableMap<Any?, Any?>
                typeCache?.clear()
                XposedHelpers.callMethod(adapter, "e") // notifyDataSetChanged
            }
        }

        return runHook("nativeHomeTile") {
            XposedHelpers.findAndHookMethod(homeFragCls, "i0", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching { injectCardsIfMissing(param.thisObject) }
                }
            })

            XposedHelpers.findAndHookMethod(homeFragCls, "N", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    runCatching { injectCardsIfMissing(param.thisObject) }
                }
            })

            XposedHelpers.findAndHookMethod(
                adapterCls, "d", Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pos = param.args[0] as? Int ?: return
                        when (clientAt(param.thisObject, pos)) {
                            CLIENT_CHECKUP -> param.result = VIEW_TYPE_CHECKUP
                            CLIENT_REPORT -> param.result = VIEW_TYPE_REPORT
                            CLIENT_NOISE -> param.result = VIEW_TYPE_NOISE
                        }
                    }
                }
            )

            // 注：SHealth 6.30.7.007 的 y51 经 R8 优化为零构造器类，原生 z51.j 对未注册 viewType
            // 会自动构造 tE2 + y51 并挂载 BN1(-1, -2)，无需也不应手动反射实例化 y51。

            XposedBridge.hookAllMethods(adapterCls, "i", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.size != 2) return
                    val pos = param.args[1] as? Int ?: return
                    val client = clientAt(param.thisObject, pos) ?: return
                    if (client != CLIENT_CHECKUP && client != CLIENT_REPORT && client != CLIENT_NOISE) return
                    val holder = param.args[0] ?: return
                    try {
                        val card = XposedHelpers.getObjectField(holder, "B") as? View ?: return
                        when (client) {
                            CLIENT_CHECKUP -> bindCheckupEntryCard(card, cl)
                            CLIENT_REPORT -> bindReportEntryCard(card, cl)
                            CLIENT_NOISE -> bindNoiseEntryCard(card, cl)
                        }
                        param.result = null
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG z51.i bind card failed: $t")
                    }
                }
            })

            XposedHelpers.findAndHookMethod(
                adapterCls, "a", Int::class.javaPrimitiveType,
                object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pos = param.args[0] as? Int ?: return
                        val client = clientAt(param.thisObject, pos)
                        if (client == CLIENT_CHECKUP || client == CLIENT_REPORT || client == CLIENT_NOISE) {
                            param.result = true
                        }
                    }
                }
            )

            // 修复插入 2 张自定义卡后 HomeFragment.o0 与 adapter.d 的索引偏移 (+2) 导致实时刷新错卡问题
            XposedHelpers.findClassIfExists("ya", cl)?.let { yaCls ->
                runHook("ya.run(homeUpdateIndexFix)") {
                    XposedHelpers.findAndHookMethod(yaCls, "run", object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (runCatching { XposedHelpers.getIntField(param.thisObject, "d") }.getOrDefault(-1) != 18) return
                            val homeFrag = XposedHelpers.getObjectField(param.thisObject, "e") ?: return
                            val serviceId = XposedHelpers.getObjectField(param.thisObject, "f") ?: return
                            val binding = XposedHelpers.getObjectField(homeFrag, "k0") ?: return
                            val rv = XposedHelpers.getObjectField(binding, "w") ?: return
                            val adapter = XposedHelpers.callMethod(rv, "getAdapter") ?: return
                            val items = XposedHelpers.getObjectField(adapter, "d") as? List<*> ?: return
                            val realIdx = items.indexOf(serviceId)
                            if (realIdx >= 0) {
                                XposedHelpers.callMethod(adapter, "f", realIdx)
                            }
                            param.result = null
                        }
                    })
                }
            }
        }
    }

    private fun clientOf(item: Any?): String? =
        if (item == null) null else runCatching { XposedHelpers.callMethod(item, "getClient") as? String }.getOrNull()

    private fun clientAt(adapter: Any, pos: Int): String? {
        return try {
            @Suppress("UNCHECKED_CAST")
            val list = XposedHelpers.getObjectField(adapter, "d") as? List<Any?> ?: return null
            if (pos !in list.indices) return null
            clientOf(list[pos])
        } catch (_: Throwable) {
            null
        }
    }

    /**
     * 首页卡片 1：「全身体检」——仅显示上次体检时间（不显示分数，分数放在报告页展示），
     * 点按直接进入满屏扫描体检页，测完一键直达图文报告页。
     */
    private fun bindCheckupEntryCard(card: View, cl: ClassLoader) {
        val latest = WatchBetterPrefs.readLatestReportHook()
        val timeStr = WatchBetterPrefs.formatShortCheckupTime(latest?.timestamp ?: 0L)
        val subtitle = if (timeStr.isNotBlank()) "上次 $timeStr" else "一键测量"
        bindNativeListCard(
            card = card,
            title = "全身体检",
            subtitle = subtitle,
            iconDrawable = SoftFlatIcons.fullBodyCheckupDrawable()
        ) { clickedView ->
            val liveAct = resolveLiveActivity(clickedView)
            val shown = liveAct != null && InAppCheckupUi.showCheckupDialog(liveAct, cl, autoStart = true)
            if (!shown) {
                launchWatchBetterFallback(liveAct ?: clickedView.context, "checkup")
            }
        }
    }

    /**
     * 首页卡片 2：「查看报告」——极简状态 + 生成耗时（如「报告已生成 · 耗时 4.2秒」）。
     */
    private fun bindReportEntryCard(card: View, cl: ClassLoader) {
        val latest = WatchBetterPrefs.readLatestReportHook()
        val elapsedStr = WatchBetterPrefs.formatElapsedSec(latest?.durationMs ?: 0L)
        val subtitle = when {
            latest?.state == "analyzing" -> "报告生成中…"
            latest != null && latest.hasContent() && elapsedStr.isNotBlank() ->
                "报告已生成 · 耗时 $elapsedStr"
            latest != null && latest.hasContent() && latest.score >= 0 ->
                "报告已生成 · ${latest.score}分"
            latest != null && latest.hasContent() ->
                "报告已生成"
            else -> "暂无报告"
        }
        bindNativeListCard(
            card = card,
            title = "查看报告",
            subtitle = subtitle,
            iconDrawable = SoftFlatIcons.checkupReportDrawable()
        ) { clickedView ->
            val liveAct = resolveLiveActivity(clickedView)
            val shown = liveAct != null && InAppCheckupUi.showReportDialog(liveAct, cl, WatchBetterPrefs.readLatestReportHook())
            if (!shown) {
                launchWatchBetterFallback(liveAct ?: clickedView.context, "report")
            }
        }
    }

    /**
     * 首页卡片 3：「环境噪音」——优先直达 7.x 原生听力健康 Activity；
     * 6.30.7.007 直接在三星健康页内拉起原生风格实时分贝仪弹窗（绝不跳回 WatchBetter，并自动蓝牙同步到手机三星健康）。
     */
    private fun bindNoiseEntryCard(card: View, cl: ClassLoader) {
        val noise = WatchBetterPrefs.readNoiseStatusHook()
        val db = noise?.lastDb ?: 0f
        val timeStr = WatchBetterPrefs.formatShortCheckupTime(noise?.timestamp ?: 0L)
        val subtitle = if (noise != null && noise.timestamp > 0L) {
            val level = when {
                db >= 85f -> "过吵预警"
                db >= 70f -> "偏吵"
                db >= 55f -> "适中"
                else -> "安静"
            }
            if (timeStr.isNotBlank()) "${db.toInt()} dB · $level · $timeStr" else "${db.toInt()} dB · $level"
        } else {
            "实时分贝 · 听力保护"
        }
        val iconColor = if (noise != null && noise.timestamp > 0L) {
            SoftFlatIcons.colorForNoiseDb(db)
        } else {
            SoftFlatIcons.COLOR_NOISE_BLUE
        }
        bindNativeListCard(
            card = card,
            title = "环境噪音",
            subtitle = subtitle,
            iconDrawable = SoftFlatIcons.noiseMonitorDrawable(iconColor)
        ) { clickedView ->
            val liveAct = resolveLiveActivity(clickedView)
            val hostCtx = liveAct ?: clickedView.context
            if (tryLaunchNativeNoiseActivity(hostCtx)) return@bindNativeListCard
            val shown = liveAct != null && InAppCheckupUi.showNoiseDialog(liveAct, cl)
            if (!shown) {
                launchWatchBetterFallback(hostCtx, "noise")
            }
        }
    }

    /** 探测当前三星健康包内是否自带 7.x 原生 HearingMainActivity；6.30.7.007 无此组件自动返回 false */
    private fun tryLaunchNativeNoiseActivity(hostCtx: Context): Boolean {
        return try {
            val pm = hostCtx.packageManager
            val pkgInfo = pm.getPackageInfo(
                hostCtx.packageName,
                android.content.pm.PackageManager.GET_ACTIVITIES
            )
            val exactMain = pkgInfo.activities?.firstOrNull {
                it.name == "com.samsung.android.wear.shealth.app.hearing.view.HearingMainActivity"
            }
            val candidate = exactMain ?: pkgInfo.activities?.firstOrNull { info ->
                val n = info.name.lowercase()
                (n.contains("hearingmain") || n.contains("ambientnoise") || n.contains("noiseactivity") ||
                    n.contains("soundmonitor") || n.contains("soundexposure")) &&
                    !n.contains("test") && !n.contains("heart") && !n.contains("info") && !n.contains("setting")
            } ?: return false
            val intent = Intent().apply {
                setClassName(hostCtx.packageName, candidate.name)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            hostCtx.startActivity(intent)
            true
        } catch (_: Throwable) {
            false
        }
    }

    private fun bindNativeListCard(
        card: View,
        title: String,
        subtitle: String,
        iconDrawable: android.graphics.drawable.Drawable,
        onClick: (View) -> Unit
    ) {
        var bindingRoot: View? = null
        try {
            val binding = XposedHelpers.getObjectField(card, "w")
            if (binding != null) {
                bindingRoot = runCatching { XposedHelpers.callMethod(binding, "getRoot") as? View }.getOrNull()
                val titleLayout = XposedHelpers.getObjectField(binding, "y")
                val titleInner = titleLayout?.let { XposedHelpers.getObjectField(it, "v") }
                val mainTitleTv = titleInner?.let { XposedHelpers.getObjectField(it, "x") as? TextView }
                mainTitleTv?.text = title
                mainTitleTv?.setTextColor(Color.WHITE)

                // 完全对齐三星健康 6.30 原生 home_list_icon_*：透明背景、零圆底托、零色滤镜、纯净扁平柔化剪影
                val iconView = XposedHelpers.getObjectField(binding, "w") as? ImageView
                iconView?.apply {
                    visibility = View.VISIBLE
                    background = null
                    clearColorFilter()
                    setPadding(0, 0, 0, 0)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setImageDrawable(iconDrawable)
                }

                // 清理旧版残留的内嵌胶囊按钮（若有 ViewHolder 复用）
                val subTv = XposedHelpers.getObjectField(binding, "x") as? TextView
                val textColumn = subTv?.parent as? LinearLayout
                textColumn?.findViewWithTag<View>(TAG_REPORT_PILL)?.let { stale ->
                    textColumn.removeView(stale)
                }
            }
            XposedHelpers.callMethod(card, "setTitleText", subtitle)
        } catch (t: Throwable) {
            XposedBridge.log("$TAG bindNativeListCard($title) partial error: $t")
        }

        val clickHandler = View.OnClickListener { v ->
            val now = android.os.SystemClock.uptimeMillis()
            if (now - lastCardClickMs < 350L) return@OnClickListener
            lastCardClickMs = now
            onClick(v)
        }
        card.isClickable = true
        card.isFocusable = true
        card.setOnClickListener(clickHandler)
        if (bindingRoot != null && bindingRoot !== card) {
            bindingRoot.isClickable = true
            bindingRoot.setOnClickListener(clickHandler)
        }
    }

    private fun hookOverlayFallback(lpparam: LoadPackageParam): Boolean = runHook("overlayFallback") {
        val actCls = XposedHelpers.findClass("android.app.Activity", lpparam.classLoader)
        XposedBridge.hookAllMethods(actCls, "onResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val act = param.thisObject as? Activity ?: return
                if (!act.javaClass.name.contains("HomeActivity", ignoreCase = true)) return
                val decor = act.window?.decorView as? ViewGroup ?: return
                if (decor.findViewWithTag<View>(TAG_FALLBACK_BTN) != null) return
                val dp = act.resources.displayMetrics.density
                val btn = TextView(act).apply {
                    tag = TAG_FALLBACK_BTN
                    text = "体检"
                    textSize = 12f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(Color.WHITE)
                    gravity = Gravity.CENTER
                    background = GradientDrawable().apply {
                        shape = GradientDrawable.OVAL
                        setColor(Color.argb(230, 29, 185, 84))
                    }
                    setOnClickListener { InAppCheckupUi.showCheckupDialog(act, lpparam.classLoader) }
                }
                val lp = FrameLayout.LayoutParams((44 * dp).toInt(), (44 * dp).toInt()).apply {
                    gravity = Gravity.BOTTOM or Gravity.END
                    rightMargin = (14 * dp).toInt()
                    bottomMargin = (52 * dp).toInt()
                }
                decor.addView(btn, lp)
            }
        })
    }

    // =========================================================================
    // 模块 B：三星健康加密库全量直读桥（16+ 生理与个人隐私表全读，零残缺）
    // =========================================================================

    private fun hookHealthDataBridge(cl: ClassLoader): Boolean {
        val providerCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.wear.shealth.provider.HealthDataProvider", cl
        ) ?: return false

        return runHook("HealthDataProvider") {
            XposedHelpers.findAndHookMethod(
                android.content.ContentProvider::class.java,
                "getCallingPackage",
                object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        if (!providerCls.isInstance(param.thisObject)) return
                        if (param.result == WatchBetterPrefs.MODULE_PKG) {
                            param.result = WatchBetterHookEntry.SHEALTH_PKG
                        }
                    }
                }
            )

            XposedBridge.hookAllMethods(providerCls, "call", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val method = when (param.args.size) {
                        3 -> param.args[0] as? String
                        4 -> param.args[1] as? String
                        else -> null
                    } ?: return
                    if (method != CUSTOM_CALL_ALL) return
                    val bundle = Bundle()
                    try {
                        val ctx = (param.thisObject as? android.content.ContentProvider)?.context
                        val root = JSONObject()
                        val items = JSONArray()
                        collectFullEncryptedDbMetrics(ctx, cl, items)
                        root.put("items", items)
                        root.put("ok", true)
                        bundle.putString("data", root.toString())
                    } catch (t: Throwable) {
                        XposedBridge.log("$TAG custom checkup db query failed: $t")
                        bundle.putString("error", t.message ?: "query_failed")
                    }
                    param.result = bundle
                }
            })
        }
    }

    /**
     * 在 wear.shealth 进程内直接同步查询全部生理与隐私表（零 root、零残缺）。
     * 自动适配 7.1.4.001 (`yy6.m(usa(...))` + `ty6`) 与 6.30.7.007 (`VX0.m(VL1(...))` + `NX0`)。
     * 注意：`ty6.f` / `NX0.f(int defaultVal, String colName)` 参数顺序与其他类型相反（反编译实证）。
     */
    fun collectFullEncryptedDbMetrics(ctx: Context?, cl: ClassLoader, out: JSONArray) {
        val queryReqCls = XposedHelpers.findClassIfExists("usa", cl)
            ?: XposedHelpers.findClassIfExists("VL1", cl)
            ?: return
        val resolverCls = XposedHelpers.findClassIfExists("yy6", cl)
            ?: XposedHelpers.findClassIfExists("VX0", cl)
            ?: return
        val filterCls = XposedHelpers.findClassIfExists("c36", cl)

        // 严格只截取当天数据：本地今日 00:00:00 与 UTC 今日 00:00:00（供 day_time 汇总表对齐）
        val localCal = java.util.Calendar.getInstance().apply {
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }
        val localTodayStartMs = localCal.timeInMillis
        val utcTodayStartMs = java.util.Calendar.getInstance(java.util.TimeZone.getTimeZone("UTC")).apply {
            set(java.util.Calendar.YEAR, localCal.get(java.util.Calendar.YEAR))
            set(java.util.Calendar.MONTH, localCal.get(java.util.Calendar.MONTH))
            set(java.util.Calendar.DAY_OF_MONTH, localCal.get(java.util.Calendar.DAY_OF_MONTH))
            set(java.util.Calendar.HOUR_OF_DAY, 0)
            set(java.util.Calendar.MINUTE, 0)
            set(java.util.Calendar.SECOND, 0)
            set(java.util.Calendar.MILLISECOND, 0)
        }.timeInMillis

        fun getFloat(row: Any, col: String, def: Float = -1f): Float =
            runCatching { XposedHelpers.callMethod(row, "e", col, def) as? Float ?: def }.getOrDefault(def)

        fun getInt(row: Any, col: String, def: Int = -1): Int =
            runCatching { XposedHelpers.callMethod(row, "f", def, col) as? Int ?: def }.getOrDefault(def)

        fun getLong(row: Any, col: String): Long =
            runCatching { XposedHelpers.callMethod(row, "g", col, 0L) as? Long ?: 0L }.getOrDefault(0L)

        fun getStr(row: Any, col: String): String =
            runCatching { XposedHelpers.callMethod(row, "h", col, "") as? String ?: "" }.getOrDefault("")

        fun queryLatestRow(
            table: String,
            sortCol: String,
            minTsMs: Long = if (sortCol == "day_time") utcTodayStartMs else localTodayStartMs,
            verifyEndCol: String = ""
        ): Any? {
            return try {
                val filterObj = if (filterCls != null && sortCol.isNotBlank() && minTsMs > 0L) {
                    runCatching {
                        XposedHelpers.callStaticMethod(filterCls, "e", sortCol, java.lang.Long.valueOf(minTsMs))
                    }.getOrNull()
                } else null
                val query = runCatching {
                    XposedHelpers.newInstance(
                        queryReqCls,
                        table,
                        null,
                        filterObj,
                        null,
                        if (sortCol.isNotBlank()) "$sortCol DESC" else null,
                        "1",
                        null
                    )
                }.getOrElse {
                    XposedHelpers.newInstance(
                        queryReqCls,
                        table,
                        null,
                        null,
                        null,
                        if (sortCol.isNotBlank()) "$sortCol DESC" else null,
                        "1",
                        null
                    )
                }
                val iterable = XposedHelpers.callStaticMethod(resolverCls, "m", query) ?: return null
                var firstRow: Any? = null
                try {
                    val iter = (iterable as? Iterable<*>)?.iterator()
                    if (iter != null && iter.hasNext()) {
                        firstRow = iter.next()
                    }
                } finally {
                    runCatching { XposedHelpers.callMethod(iterable, "close") }
                }
                val row = firstRow ?: return null
                // 双重校验时间戳必须落在今天之内，彻底杜绝拿昨天/前天旧数据充数
                if (minTsMs > 0L && sortCol.isNotBlank()) {
                    val rowTs = getLong(row, sortCol)
                    val altEndTs = if (verifyEndCol.isNotBlank()) getLong(row, verifyEndCol) else 0L
                    val effectiveTs = maxOf(rowTs, altEndTs)
                    if (effectiveTs < minTsMs) return null
                }
                row
            } catch (_: Throwable) {
                null
            }
        }

        fun addMetric(
            key: String,
            label: String,
            value: String,
            unit: String,
            source: String,
            time: Long,
            status: String = "normal"
        ) {
            if (value.isBlank()) return
            out.put(JSONObject().apply {
                put("key", key)
                put("label", label)
                put("value", value)
                put("unit", unit)
                put("source", source)
                put("status", status)
                put("time", if (time > 0L) time else System.currentTimeMillis())
            })
        }

        // 1. 血管负荷 (Vascular Load / MAP)：支持正/负基线偏离 + map_samples 兜底
        var gotVascular = false
        queryLatestRow("com.samsung.shealth.mean_arterial_pressure", "end_time")?.let { row ->
            val v = getFloat(row, "measurement", -9999f)
            val ts = getLong(row, "end_time").takeIf { it > 0L } ?: getLong(row, "start_time")
            if (v > -999f) {
                val sign = if (v > 0f) "+" else ""
                val st = if (abs(v) >= 5.0f) "warn" else "normal"
                addMetric("vascular_load", "血管负荷", "$sign%.1f".format(v), "基线偏离", "三星健康库", ts, st)
                gotVascular = true
            }
        }
        if (!gotVascular) {
            queryLatestRow("com.samsung.wear.mean_arterial_pressure.map_samples", "start_time")?.let { row ->
                val map = getFloat(row, "map", -1f)
                val sbp = getFloat(row, "sbp", -1f)
                val dbp = getFloat(row, "dbp", -1f)
                val ts = getLong(row, "start_time")
                if (map > 20f) {
                    val detail = if (sbp > 40f && dbp > 30f) "%.0f (%.0f/%.0f)".format(map, sbp, dbp) else "%.1f".format(map)
                    addMetric("vascular_load", "血管负荷 MAP", detail, "mmHg", "三星健康样本", ts)
                }
            }
        }

        // 2. 抗氧化指数（官方分级：<50 偏低 / <75 一般 / >=75 充足）
        queryLatestRow("com.samsung.health.antioxidant", "start_time")?.let { row ->
            val v = getInt(row, "antioxidant", -1)
            val ts = getLong(row, "start_time")
            if (v >= 0) {
                val grade = when {
                    v >= 75 -> "充足"
                    v >= 50 -> "一般"
                    else -> "偏低"
                }
                addMetric("antioxidant", "抗氧化指数", "$v ($grade)", "分", "三星健康库", ts, if (v < 50) "warn" else "normal")
            }
        }

        // 3. 夜间皮肤温度（均值 + 基线 + 偏差 + min~max；兼容 cycle.daily_temperature 兜底）
        var gotSkinTemp = false
        queryLatestRow("com.samsung.health.skin_temperature", "start_time")?.let { row ->
            val temp = getFloat(row, "temperature")
            val base = getFloat(row, "baseline")
            val minT = getFloat(row, "min")
            val maxT = getFloat(row, "max")
            val ts = getLong(row, "start_time")
            if (temp > 20f) {
                val parts = mutableListOf("%.1f".format(temp))
                if (base > 20f) {
                    val delta = temp - base
                    val sign = if (delta >= 0f) "+" else ""
                    parts += "基线%.1f(%s%.1f)".format(base, sign, delta)
                } else if (minT > 20f && maxT > 20f) {
                    parts += "%.1f~%.1f".format(minT, maxT)
                }
                val st = if (base > 20f && abs(temp - base) >= 0.8f) "warn" else "normal"
                addMetric("skin_temp", "夜间皮温", parts.joinToString(" "), "°C", "三星健康库", ts, st)
                gotSkinTemp = true
            }
        }
        if (!gotSkinTemp) {
            queryLatestRow("com.samsung.shealth.cycle.daily_temperature", "start_time")?.let { row ->
                val temp = getFloat(row, "skin_temperature").takeIf { it > 20f } ?: getFloat(row, "temperature")
                val ts = getLong(row, "start_time")
                if (temp > 20f) {
                    addMetric("skin_temp", "夜间皮温", "%.1f".format(temp), "°C", "三星睡眠皮温", ts)
                }
            }
        }

        // 4. AGEs 指数
        queryLatestRow("com.samsung.health.advanced_glycation_endproduct", "day_time")?.let { row ->
            val score = getInt(row, "score")
            val pct = getInt(row, "percent")
            val ts = getLong(row, "day_time")
            if (score > 0) {
                addMetric("ages", "AGEs 指数", if (pct >= 0) "$score (${pct}%)" else "$score", "分", "三星健康库", ts)
            }
        }

        // 5. 能量分 (Vitality)
        queryLatestRow("com.samsung.shealth.vitality_score", "day_time")?.let { row ->
            val total = getInt(row, "total_score")
            val ts = getLong(row, "day_time")
            if (total > 0) {
                addMetric("energy_score", "能量分", "$total", "分", "三星健康库", ts, if (total < 60) "warn" else "normal")
            }
        }

        // 6. 完整体成分 BIA（体重 / 体脂率 / 骨骼肌 / 基础代谢 / 体水分）
        queryLatestRow("com.samsung.health.weight", "start_time")?.let { row ->
            val ts = getLong(row, "start_time")
            val weight = getFloat(row, "weight")
            val bodyFat = getFloat(row, "body_fat")
            val muscle = getFloat(row, "skeletal_muscle").takeIf { it > 0f }
                ?: getFloat(row, "muscle_mass").takeIf { it > 0f }
                ?: getFloat(row, "skeletal_muscle_mass")
            val water = getFloat(row, "total_body_water")
            val bmr = getInt(row, "basal_metabolic_rate")
            if (weight > 10f) addMetric("weight", "体重", "%.1f".format(weight), "kg", "三星体成分", ts)
            if (bodyFat > 0f) addMetric("body_fat", "体脂率", "%.1f".format(bodyFat), "%", "三星体成分", ts)
            if (muscle > 0f) addMetric("muscle_mass", "骨骼肌", "%.1f".format(muscle), "kg", "三星体成分", ts)
            if (water > 0f) addMetric("body_water", "体水分", "%.1f".format(water), "kg", "三星体成分", ts)
            if (bmr > 0) addMetric("bmr", "基础代谢", "$bmr", "kcal", "三星体成分", ts)
        }

        // 7. 睡眠呼吸率
        queryLatestRow("com.samsung.health.respiratory_rate", "start_time")?.let { row ->
            val avg = getFloat(row, "average")
            val ts = getLong(row, "start_time")
            if (avg > 0f) addMetric("resp_rate", "睡眠呼吸率", "%.1f".format(avg), "次/分", "三星健康库", ts)
        }

        // 8. 核心基础生理表（心率含极值 / 血氧含最低值 / 压力 / 睡眠 / 步数活动汇总）
        queryLatestRow("com.samsung.shealth.tracker.heart_rate", "start_time")?.let { row ->
            val hr = getFloat(row, "heart_rate")
            val minHr = getFloat(row, "min")
            val maxHr = getFloat(row, "max")
            val ts = getLong(row, "start_time")
            if (hr > 20f) {
                val txt = if (minHr > 20f && maxHr > 20f) "%.0f (%.0f~%.0f)".format(hr, minHr, maxHr) else "%.0f".format(hr)
                addMetric("heart_rate", "最近心率", txt, "bpm", "三星健康库", ts, if (hr > 110f || hr < 48f) "warn" else "normal")
            }
        }
        queryLatestRow("com.samsung.shealth.tracker.oxygen_saturation", "start_time")?.let { row ->
            val spo2 = getFloat(row, "spo2")
            val minSp = getFloat(row, "min")
            val ts = getLong(row, "start_time")
            if (spo2 > 50f) {
                val txt = if (minSp > 50f && minSp < spo2) "%.0f (最低%.0f)".format(spo2, minSp) else "%.0f".format(spo2)
                addMetric("spo2", "血氧饱和度", txt, "%", "三星健康库", ts, if (spo2 < 94f) "warn" else "normal")
            }
        }
        var gotStress = false
        for (stressTbl in listOf("com.samsung.shealth.stress", "com.samsung.shealth.tracker.stress")) {
            if (gotStress) break
            queryLatestRow(stressTbl, "start_time")?.let { row ->
                val score = getFloat(row, "score").takeIf { it >= 0f }
                    ?: getFloat(row, "max").takeIf { it >= 0f }
                    ?: getFloat(row, "min")
                val ts = getLong(row, "start_time")
                if (score >= 0f) {
                    addMetric("stress", "压力指数", "%.0f".format(score), "分", "三星健康库", ts, if (score >= 70f) "warn" else "normal")
                    gotStress = true
                }
            }
        }
        var gotSleepScore = false
        var gotSleepDur = false
        for (sleepTbl in listOf("com.samsung.shealth.sleep_combined", "com.samsung.shealth.sleep")) {
            // 昨晚入睡、今天醒来的睡眠允许 start_time 在昨夜，只要 end_time >= 今日 00:00 即计入今天
            val sleepRow = queryLatestRow(sleepTbl, "end_time", minTsMs = localTodayStartMs)
                ?: queryLatestRow(sleepTbl, "start_time", minTsMs = localTodayStartMs - 14 * 3_600_000L, verifyEndCol = "end_time")
            sleepRow?.let { row ->
                val score = getInt(row, "sleep_score")
                val durMin = getInt(row, "sleep_duration").takeIf { it > 0 }
                    ?: getInt(row, "total_sleep_duration")
                val ts = getLong(row, "end_time").takeIf { it > 0L } ?: getLong(row, "start_time")
                if (!gotSleepScore && score > 0) {
                    addMetric("sleep_score", "睡眠评分", "$score", "分", "三星睡眠库", ts, if (score < 60) "warn" else "normal")
                    gotSleepScore = true
                }
                if (!gotSleepDur && durMin > 0) {
                    val hours = durMin / 60f
                    val valStr = if (score > 0) "%.1fh (评分%d)".format(hours, score) else "%.1fh".format(hours)
                    addMetric("sleep", "昨晚睡眠", valStr, "", "三星健康库", ts)
                    gotSleepDur = true
                }
            }
        }
        // 联合多表查询今日真实步数，彻底根治单表 day_summary 返回 0 导致手机端显示「步数 0」
        var bestSteps = 0
        var bestStepsTs = 0L
        queryLatestRow("com.samsung.wear.activity.day_summary", "day_time", minTsMs = localTodayStartMs)?.let { row ->
            val s = maxOf(getInt(row, "step_count"), getInt(row, "count"))
            val kcal = getFloat(row, "active_calorie")
            val activeMin = (getLong(row, "active_time") / 60_000L).toInt()
            val ts = getLong(row, "day_time")
            if (s > bestSteps) { bestSteps = s; bestStepsTs = ts }
            if (kcal > 1f) addMetric("active_cal", "活动消耗", "%.0f".format(kcal), "kcal", "三星日常活动", ts)
            if (activeMin > 0) addMetric("active_time", "活跃时长", "$activeMin", "分钟", "三星日常活动", ts)
        }
        if (bestSteps <= 0) {
            for (stepTbl in listOf("com.samsung.shealth.step_daily_trend", "com.samsung.shealth.tracker.pedometer_day_summary")) {
                queryLatestRow(stepTbl, "day_time", minTsMs = localTodayStartMs)?.let { row ->
                    val s = maxOf(getInt(row, "count"), getInt(row, "step_count"))
                    val ts = getLong(row, "day_time")
                    if (s > bestSteps) { bestSteps = s; bestStepsTs = ts }
                }
            }
        }
        if (bestSteps <= 0) {
            queryLatestRow("com.samsung.shealth.tracker.pedometer_step_count", "start_time", minTsMs = localTodayStartMs)?.let { row ->
                val s = maxOf(getInt(row, "count"), getInt(row, "step_count"))
                val ts = getLong(row, "start_time")
                if (s > bestSteps) { bestSteps = s; bestStepsTs = ts }
            }
        }
        if (bestSteps <= 0 && ctx != null) {
            runCatching {
                val uri = android.net.Uri.parse("content://com.samsung.android.wear.shealth.provider.steps/steps")
                ctx.contentResolver.query(uri, null, null, null, null)?.use { c ->
                    if (c.moveToFirst()) {
                        for (col in listOf("step_count", "count", "today_steps", "steps")) {
                            val idx = c.getColumnIndex(col)
                            if (idx >= 0) {
                                val v = c.getInt(idx)
                                if (v > bestSteps) { bestSteps = v; bestStepsTs = System.currentTimeMillis() }
                            }
                        }
                    }
                }
            }
        }
        if (bestSteps > 0) {
            addMetric("steps", "今日步数", "$bestSteps", "步", "三星日常活动", if (bestStepsTs > 0L) bestStepsTs else System.currentTimeMillis())
        }

        // 9. 最近运动 / 情绪 / 饮水 / 隐私健康告警（全量无遗漏）
        queryLatestRow("com.samsung.shealth.exercise", "start_time")?.let { row ->
            val durMin = (getLong(row, "duration") / 60_000L).toInt()
            val cal = getFloat(row, "calorie")
            val ts = getLong(row, "start_time")
            if (durMin > 0) {
                val txt = if (cal > 0f) "${durMin}分·%.0f千卡".format(cal) else "${durMin}分钟"
                addMetric("exercise_latest", "最近运动", txt, "", "三星运动库", ts)
            }
        }
        queryLatestRow("com.samsung.shealth.mood", "start_time")?.let { row ->
            val moodType = getInt(row, "mood_type")
            val emotions = getStr(row, "emotions")
            val ts = getLong(row, "start_time")
            if (moodType >= 0 || emotions.isNotBlank()) {
                val txt = emotions.ifBlank { "等级 $moodType" }
                addMetric("mood", "情绪记录", txt, "", "隐私情绪库", ts)
            }
        }
        queryLatestRow("com.samsung.shealth.alerted_heart_rate", "start_time")?.let { row ->
            val hr = getFloat(row, "heart_rate")
            val th = getFloat(row, "threshold")
            val ts = getLong(row, "start_time")
            if (hr > 20f) {
                addMetric("alerted_hr", "心率异常告警", "%.0f (阈值%.0f)".format(hr, th), "bpm", "隐私告警库", ts, "warn")
            }
        }
        queryLatestRow("com.samsung.health.water_intake", "start_time")?.let { row ->
            val amount = getFloat(row, "amount")
            val ts = getLong(row, "start_time")
            if (amount > 0f) addMetric("water", "最近饮水", "%.0f".format(amount), "ml", "三星饮食库", ts)
        }
        // 环境噪音（优先读 7.x 原生 sound_level，否则取 WatchBetter 实测缓存）
        var gotNoise = false
        queryLatestRow("com.samsung.health.sound_level", "start_time")?.let { row ->
            val avg = getFloat(row, "average")
            val maxDb = getFloat(row, "max")
            val ts = getLong(row, "start_time")
            if (avg > 15f) {
                val txt = if (maxDb > avg + 1f) "%.0f (峰值%.0f)".format(avg, maxDb) else "%.0f".format(avg)
                addMetric("noise", "环境噪音", txt, "dB", "三星听力库", ts, if (avg >= 85f) "warn" else "normal")
                gotNoise = true
            }
        }
        if (!gotNoise) {
            WatchBetterPrefs.readNoiseStatusHook()?.takeIf { it.timestamp >= localTodayStartMs && it.lastDb > 15f }?.let { n ->
                addMetric("noise", "环境噪音", "%.0f".format(n.lastDb), "dB", "实时声级计", n.timestamp, if (n.lastDb >= 85f) "warn" else "normal")
            }
        }
        // 7.1.4 新增：心脏健康分 / 训练负荷 / SHM 血压 / SHM 心电图
        queryLatestRow("com.samsung.shealth.heart_health_score", "day_time")?.let { row ->
            val total = getInt(row, "total_score")
            val ts = getLong(row, "day_time")
            if (total > 0) {
                addMetric("heart_health", "心脏健康分", "$total", "分", "三星健康库", ts, if (total < 60) "warn" else "normal")
            }
        }
        queryLatestRow("com.samsung.health.blood_pressure", "start_time")?.let { row ->
            val sys = getFloat(row, "systolic")
            val dia = getFloat(row, "diastolic")
            val pulse = getInt(row, "pulse")
            val ts = getLong(row, "start_time")
            if (sys > 40f && dia > 25f) {
                val txt = if (pulse > 20) "${sys.toInt()}/${dia.toInt()} (脉搏$pulse)" else "${sys.toInt()}/${dia.toInt()}"
                val st = if (sys >= 140f || dia >= 90f || sys < 90f || dia < 55f) "warn" else "normal"
                addMetric("blood_pressure", "血压", txt, "mmHg", "三星血压", ts, st)
            }
        }
        var gotEcg = false
        for (ecgTbl in listOf("com.samsung.health.electrocardiogram", "com.samsung.shealth.electrocardiogram")) {
            if (gotEcg) break
            queryLatestRow(ecgTbl, "start_time")?.let { row ->
                val ts = getLong(row, "start_time")
                val hr = getInt(row, "mean_hr").takeIf { it > 0 } ?: getInt(row, "heart_rate")
                val cls = getStr(row, "classification").ifBlank { getStr(row, "result") }
                val labelTxt = when {
                    cls.contains("sinus", true) || cls == "0" -> if (hr > 0) "窦性心律 ($hr bpm)" else "窦性心律"
                    cls.contains("afib", true) || cls == "1" -> if (hr > 0) "疑似房颤 ($hr bpm)" else "疑似房颤"
                    cls.isNotBlank() -> if (hr > 0) "$cls ($hr bpm)" else cls
                    hr > 0 -> "已记录 ($hr bpm)"
                    else -> "已记录"
                }
                val st = if (cls.contains("afib", true) || cls == "1") "warn" else "normal"
                addMetric("ecg", "心电图", labelTxt, "", "三星心电图", ts, st)
                gotEcg = true
            }
        }
        queryLatestRow("com.samsung.shealth.training_load.daily", "time")?.let { row ->
            val acc = getFloat(row, "accumulated_training_load")
            val ts = getLong(row, "time")
            if (acc > 0f) {
                addMetric("training_load", "训练负荷", "%.0f".format(acc), "", "三星运动库", ts)
            }
        }

        // 10. 个人隐私基础档案（身高 / 性别 / 出生年等，仅从三星健康本地私有 Profile 偏好读取，供模型计算 BMI 与年龄参考范围）
        if (ctx != null) {
            runCatching {
                val profilePrefs = listOf("user_profile", "profile_pref", "com.samsung.android.wear.shealth_preferences")
                for (name in profilePrefs) {
                    val sp = ctx.getSharedPreferences(name, Context.MODE_PRIVATE)
                    val all = sp.all
                    if (all.isEmpty()) continue
                    val height = (all["height"] as? Number)?.toFloat() ?: -1f
                    val gender = all["gender"]?.toString().orEmpty()
                    val birthYear = (all["birth_year"] as? Number)?.toInt() ?: -1
                    if (height in 100f..230f) {
                        addMetric("profile_height", "身高", "%.0f".format(height), "cm", "个人档案", System.currentTimeMillis())
                    }
                    if (gender.isNotBlank() && gender != "-1") {
                        addMetric("profile_gender", "性别档案", gender, "", "个人档案", System.currentTimeMillis())
                    }
                    if (birthYear in 1920..2020) {
                        addMetric("profile_birth", "出生年份", "$birthYear", "年", "个人档案", System.currentTimeMillis())
                    }
                }
            }
        }

        // 11. 今日心率 / 压力分时段趋势采样（最多 12 点，供手表与手机直接绘制折线图）
        runCatching {
            val seriesObj = JSONObject()
            val timeFmt = java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault())
            fun querySeries(table: String, valueCol: String, minVal: Float): JSONArray {
                val arr = JSONArray()
                val filterObj = if (filterCls != null) {
                    runCatching {
                        XposedHelpers.callStaticMethod(filterCls, "e", "start_time", java.lang.Long.valueOf(localTodayStartMs))
                    }.getOrNull()
                } else null
                val query = runCatching {
                    XposedHelpers.newInstance(queryReqCls, table, null, filterObj, null, "start_time DESC", "48", null)
                }.getOrNull() ?: return arr
                val iterable = XposedHelpers.callStaticMethod(resolverCls, "m", query) ?: return arr
                val rawPts = ArrayList<Pair<Long, Float>>()
                try {
                    val iter = (iterable as? Iterable<*>)?.iterator()
                    while (iter != null && iter.hasNext()) {
                        val r = iter.next() ?: continue
                        val ts = getLong(r, "start_time")
                        val v = getFloat(r, valueCol)
                        if (ts >= localTodayStartMs && v >= minVal) {
                            rawPts.add(ts to v)
                        }
                    }
                } finally {
                    runCatching { XposedHelpers.callMethod(iterable, "close") }
                }
                if (rawPts.size < 2) return arr
                val sorted = rawPts.sortedBy { it.first }
                val step = maxOf(1, sorted.size / 12)
                var idx = 0
                while (idx < sorted.size && arr.length() < 12) {
                    val (t, v) = sorted[idx]
                    arr.put(JSONObject().put("t", timeFmt.format(java.util.Date(t))).put("v", "%.1f".format(java.util.Locale.US, v).toDouble()))
                    idx += step
                }
                val last = sorted.last()
                if (arr.length() > 0 && arr.optJSONObject(arr.length() - 1)?.optString("t") != timeFmt.format(java.util.Date(last.first))) {
                    arr.put(JSONObject().put("t", timeFmt.format(java.util.Date(last.first))).put("v", "%.1f".format(java.util.Locale.US, last.second).toDouble()))
                }
                return arr
            }
            val hrSeries = querySeries("com.samsung.shealth.tracker.heart_rate", "heart_rate", 35f)
            if (hrSeries.length() >= 2) seriesObj.put("hr", hrSeries)
            val stressSeries = querySeries("com.samsung.shealth.stress", "score", 0f)
            if (stressSeries.length() >= 2) seriesObj.put("stress", stressSeries)
            if (seriesObj.length() > 0) {
                addMetric("trend_series_json", "时段趋势数据", seriesObj.toString(), "", "三星健康趋势", System.currentTimeMillis(), "meta")
            }
        }
    }

    // =========================================================================
    // 模块 C-7.1.4：三星健康 7.1.4.001 (One UI 8.5 Watch) 全链路精准解锁
    // 严格隔离 6.30 短混淆名，100% 使用 7.1.4.001 反编译实证符号，杜绝同名错类碰撞！
    // =========================================================================

    private fun hookExclusiveFeatures714(cl: ClassLoader): List<String> {
        val armed = mutableListOf<String>()

        val unlockAntioxidant = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_ANTIOXIDANT, true)
        val unlockVascular = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_VASCULAR, true)
        val unlockAges = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_AGES, true)
        val unlockRunningCoach = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_RUNNING_COACH, true)
        val unlockMultiSport = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_MULTI_SPORT, true)
        val unlockGpx = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_GPX_ROUTE, true)
        val unlockEnergy = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_ENERGY_SCORE, true)
        val unlockSkinTemp = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_SKIN_TEMP, true)
        val unlockMedication = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_MEDICATION, true)
        val unlockHearing = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_NOISE_CARD, true)

        // 1. 传感器能力缓存偏好 (v7c.x / v7c.y) + 底层传感可用性 (nvb.a)
        val forcedSensorPrefs = buildSet {
            if (unlockAntioxidant) add("sensor_antioxidant")
            if (unlockVascular) add("sensor_map_support")
            if (unlockHearing) add("sensor_hearing_support")
            if (unlockAges) add("sensor_advanced_glycation_endproduct_support")
            if (unlockEnergy) add("sensor_hrv_support")
            if (unlockSkinTemp) {
                add("sensor_women_health_skin_temperature_support")
                add("sensor_sleep_skin_temperature_support")
                add("sleep.skin_temperature.enable")
                add("skin_temperature_during_sleep")
                add("setting_sleep_skin_temp")
                add("sleep_skin_temp_enabled")
            }
            if (unlockVascular) {
                add("vascular_load_enable")
                // 严禁伪造 vascular_load_baseline_ready，避免干扰原生 3 晚基线状态机
                add("mean_arterial_pressure_support")
            }
        }
        if (forcedSensorPrefs.isNotEmpty()) {
            XposedHelpers.findClassIfExists("v7c", cl)?.let { v7cCls ->
                runHook("v7c.x/y(sensorPrefs714)") {
                    XposedHelpers.findAndHookMethod(v7cCls, "x", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if ((param.args[0] as? String) in forcedSensorPrefs) param.result = true
                        }
                    })
                    XposedHelpers.findAndHookMethod(
                        v7cCls, "y", String::class.java, Boolean::class.javaPrimitiveType,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if ((param.args[0] as? String) in forcedSensorPrefs) param.result = true
                            }
                        }
                    )
                    armed += "sensorPrefs(v7c)"
                }
            }
            val forcedSensorTypes = buildSet {
                if (unlockSkinTemp) add(50)
                if (unlockEnergy) add(57)
                if (unlockAges) add(63)
                if (unlockVascular) add(69)
            }
            if (forcedSensorTypes.isNotEmpty()) {
                XposedHelpers.findClassIfExists("nvb", cl)?.let { nvbCls ->
                    runHook("nvb.a(sensorAvail714)") {
                        XposedHelpers.findAndHookMethod(
                            nvbCls, "a", Int::class.javaPrimitiveType, Context::class.java,
                            object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    val sid = param.args[0] as? Int ?: return
                                    if (sid in forcedSensorTypes) param.result = true
                                }
                            }
                        )
                        armed += "sensorAvail(nvb)"
                    }
                }
            }
        }

        // 2. 机型白名单 (mj9.b) + 中心服务门控 (sxb.a)
        val policyUnlockedIds = buildSet {
            if (unlockAntioxidant) add("tracker.antioxidant")
            if (unlockVascular) {
                add("tracker.vascular_load")
                add("tracker.heart_health_score")
            }
            if (unlockAges) add("tracker.age")
            if (unlockRunningCoach) add("tracker.exercise_training_planner")
            if (unlockEnergy) add("tracker.vitality")
            if (unlockSkinTemp) {
                add("tracker.spo2")
                add("tracker.women_health")
                add("tracker.skin_temperature")
                add("tracker.sleep")
                add("sleep_skin_temperature")
            }
            if (unlockMedication) add("tracker.medication")
            if (unlockHearing) add("tracker.hearing")
            add("tracker.vitals")
            add("tracker.training_load")
        }
        if (policyUnlockedIds.isNotEmpty()) {
            XposedHelpers.findClassIfExists("mj9", cl)?.let { mj9Cls ->
                runHook("mj9.b(modelCap714)") {
                    XposedHelpers.findAndHookMethod(mj9Cls, "b", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val sid = param.args[0] as? String ?: return
                            if (sid in policyUnlockedIds) param.result = true
                        }
                    })
                    armed += "modelCap(mj9)"
                }
            }
            XposedHelpers.findClassIfExists("sxb", cl)?.let { sxbCls ->
                runHook("sxb.a(serviceSupport714)") {
                    XposedHelpers.findAndHookMethod(sxbCls, "a", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val sid = param.args[0] as? String ?: return
                            if (sid in policyUnlockedIds) param.result = true
                        }
                    })
                    armed += "policy(sxb)"
                }
            }
        }

        // 3. 分场景区域控制 (nv1.a / nv1.b / nv1.c / nv1.d) + 传感器策略放行 (base.util.a.d)：
        //    - 运动/跑步/路线/地图调用栈：按 RegionSection.SHEALTH_MAP 动态返回（默认 CN / 460 / isChina=true -> 高德地图）；
        //    - 非地图健康策略调用栈：按 RegionSection.SHEALTH_HEALTH 动态返回（默认 US -> 对齐手机端解锁用药/W8/能量分）。
        if (unlockSkinTemp || unlockMedication || unlockAntioxidant || unlockVascular || unlockHearing) {
            XposedHelpers.findClassIfExists("com.samsung.android.wear.shealth.base.util.a", cl)?.let { polCls ->
                runHook("SensorPolicyProvider(base.util.a.d)") {
                    XposedHelpers.findAndHookMethod(polCls, "d", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val sid = param.args[0] as? String ?: return
                            if (sid == "tracker.medication" && unlockMedication) {
                                param.result = true
                            } else if ((sid == "tracker.spo2" || sid == "tracker.stress" ||
                                    sid == "tracker.skin_temperature" || sid == "sleep_skin_temperature") && unlockSkinTemp) {
                                param.result = true
                            }
                        }
                    })
                    if (unlockSkinTemp) {
                        XposedHelpers.findAndHookMethod(polCls, "a", object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                param.result = true
                            }
                        })
                    }
                    armed += "sensorPolicy(med=true)"
                }
            }
        }
        XposedHelpers.findClassIfExists("nv1", cl)?.let { nv1Cls ->
            runHook("nv1.a/b/c/d(dynamicRegionSplit)") {
                val resolveProfile = {
                    val now = android.os.SystemClock.uptimeMillis()
                    if (now - cachedRegionAtMs >= 3_000L) {
                        cachedRegionAtMs = now
                        cachedMapProfile = WatchBetterPrefs.getRegionProfileHook(RegionSection.SHEALTH_MAP)
                        cachedHealthProfile = WatchBetterPrefs.getRegionProfileHook(RegionSection.SHEALTH_HEALTH)
                    }
                    val mapP = cachedMapProfile
                    val healthP = cachedHealthProfile
                    if (mapP == healthP) {
                        healthP
                    } else {
                        val actName = currentActivityRef?.get()?.javaClass?.name.orEmpty().lowercase()
                        val maybeMapUi = actName.isEmpty() ||
                            actName.contains("exercise") || actName.contains("running") ||
                            actName.contains("route") || actName.contains("map") ||
                            actName.contains("workout") || actName.contains("track") ||
                            actName.contains("outdoor") || actName.contains("gpx") ||
                            actName.contains("navi")
                        if (!maybeMapUi) {
                            healthP
                        } else if (isMapOrExerciseCaller()) {
                            mapP
                        } else {
                            healthP
                        }
                    }
                }
                val countryHook = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val profile = resolveProfile()
                        if (profile != RegionProfile.SYSTEM && profile.iso.isNotBlank()) {
                            param.result = profile.iso
                        }
                    }
                }
                XposedHelpers.findAndHookMethod(nv1Cls, "a", countryHook)
                XposedHelpers.findAndHookMethod(nv1Cls, "c", countryHook)
                XposedHelpers.findAndHookMethod(nv1Cls, "b", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val profile = resolveProfile()
                        if (profile != RegionProfile.SYSTEM && profile.mcc.isNotBlank()) {
                            param.result = profile.mcc
                        }
                    }
                })
                XposedHelpers.findAndHookMethod(nv1Cls, "d", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val profile = resolveProfile()
                        if (profile != RegionProfile.SYSTEM) {
                            param.result = (profile == RegionProfile.CN)
                        }
                    }
                })
                armed += "country(nv1=dyn)"
            }
        }

        // 4. Labs 实验室开关与 AGEs 设置强制启用 (sla.b / sla.f / sla.j)
        val forcedLabKeys = buildSet {
            if (unlockVascular) add("lab.enable.vascular_load")
            if (unlockAntioxidant) add("lab.enable.anti_oxidant")
            if (unlockAges) add("age.setting.enable")
        }
        if (forcedLabKeys.isNotEmpty()) {
            val qlaCls = XposedHelpers.findClassIfExists("qla", cl)
            val slaCls = XposedHelpers.findClassIfExists("sla", cl)
            if (qlaCls != null && slaCls != null) {
                runHook("sla(labPrefs714)") {
                    XposedHelpers.findAndHookMethod(
                        slaCls, "b", qlaCls, Boolean::class.javaPrimitiveType,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val key = runCatching { XposedHelpers.callMethod(param.args[0], "getKey") as? String }.getOrNull()
                                if (key in forcedLabKeys) param.result = true
                            }
                        }
                    )
                    XposedHelpers.findAndHookMethod(
                        slaCls, "f", qlaCls, Any::class.java, HashMap::class.java,
                        object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                val key = runCatching { XposedHelpers.callMethod(param.args[0], "getKey") as? String }.getOrNull()
                                if (key in forcedLabKeys) {
                                    param.result?.let { flow ->
                                        runCatching { XposedHelpers.callMethod(flow, "setValue", 1) }
                                    }
                                }
                            }
                        }
                    )
                    XposedHelpers.findAndHookMethod(
                        slaCls, "j", qlaCls, Any::class.java, HashMap::class.java,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val key = runCatching { XposedHelpers.callMethod(param.args[0], "getKey") as? String }.getOrNull()
                                if (key in forcedLabKeys) param.args[1] = 1
                            }
                        }
                    )
                    armed += "labPrefs(sla)"
                }
            }
        }

        // 5. 原生环境噪音 / 听力健康全链路解锁 (g27 + h27 + m27 + x37 + HearingMobileCapability + Watch 7 麦克风直驱桥)
        if (unlockHearing) {
            if (hookZeroArgBool(cl, "g27", "a", true)) armed += "hearing(g27)"
            hookZeroArgBool(cl, "h27", "a", true)
            hookZeroArgBool(cl, "m27", "isVisible", true)
            hookZeroArgBool(cl, "m27", "b", true)
            hookZeroArgBool(cl, "x37", "a", true)
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.HearingMobileCapability",
                "isSupported",
                true
            )
            if (hookHearingWatch7AudioBridge(cl)) {
                armed += "hearingMicBridge(i47+x07)"
            }
        }

        // 6. 抗氧化指数 (lp + bt + AntioxidantMobileCapability)
        if (unlockAntioxidant) {
            if (hookZeroArgBool(cl, "lp", "a", true)) armed += "antioxidant(lp)"
            hookZeroArgBool(cl, "bt", "isVisible", true)
            hookZeroArgBool(cl, "bt", "b", true)
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.AntioxidantMobileCapability",
                "isSupported",
                true
            )
        }

        // 7. 血管负荷 + 心脏健康分 (z0f + dk0=false + c1f + e77 + h77 + VascularLoadMobileCapability)
        if (unlockVascular) {
            if (hookZeroArgBool(cl, "z0f", "a", true)) armed += "vascular(z0f)"
            // 防止血压趋势门控反转隐藏血管负荷
            hookZeroArgBool(cl, "dk0", "a", false)
            hookZeroArgBool(cl, "c1f", "isVisible", true)
            hookZeroArgBool(cl, "c1f", "b", true)
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.VascularLoadMobileCapability",
                "isSupported",
                true
            )
            if (hookZeroArgBool(cl, "e77", "a", true)) armed += "heartHealth(e77)"
            hookZeroArgBool(cl, "h77", "isVisible", true)
            hookZeroArgBool(cl, "h77", "b", true)
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.HeartHealthMobileCapability",
                "isSupported",
                true
            )
        }

        // 8. AGEs 指数 (ac + dc + AgesFeature)
        if (unlockAges) {
            if (hookZeroArgBool(cl, "ac", "a", true)) armed += "ages(ac)"
            hookZeroArgBool(cl, "dc", "isVisible", true)
            hookZeroArgBool(cl, "dc", "b", true)
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.AgesFeature",
                "getAgeSupport",
                true
            )
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.AgesFeature",
                "getAgeScoreProcessingSupport",
                true
            )
        }

        // 9. 跑步教练 + 多项运动 + GPX 轨迹导航 (di4 + Sport + br6)
        if (unlockRunningCoach) {
            if (hookZeroArgBool(cl, "di4", "isVisible", true)) armed += "runningCoach(di4)"
            hookZeroArgBool(cl, "di4", "b", true)
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.Sport",
                "isPeriodizationTrainingSupport",
                true
            )
        }
        if (unlockGpx) {
            XposedHelpers.findClassIfExists("br6", cl)?.let { br6Cls ->
                runHook("br6.a(gpx714)") {
                    XposedBridge.hookAllMethods(br6Cls, "a", object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val typeName = param.args.firstOrNull()?.toString() ?: return
                            if (typeName == "CYCLING" || typeName == "HIKING" ||
                                typeName == "RUNNING" || typeName == "WALKING" ||
                                typeName == "TRAIL_RUNNING"
                            ) {
                                param.result = true
                            }
                        }
                    })
                    armed += "gpxRoute(br6)"
                }
            }
        }

        // 10. 能量分 / 用药 / Vitals / 训练负荷 / 女性皮温
        if (unlockEnergy) {
            if (hookZeroArgBool(cl, "t9f", "a", true)) armed += "energyScore(t9f)"
            hookZeroArgBool(cl, "v9f", "isVisible", true)
        }
        if (unlockMedication) {
            hookZeroArgBool(cl, "s69", "isVisible", true)
        }
        if (unlockSkinTemp) {
            hookZeroArgBool(
                cl,
                "com.samsung.android.wear.shealth.base.capability.mobile.WomenHealthMobileCapability",
                "isSupported",
                true
            )
        }
        if (hookZeroArgBool(cl, "ucf", "a", true)) armed += "vitals(ucf)"
        hookZeroArgBool(cl, "ycf", "isVisible", true)
        if (hookZeroArgBool(cl, "dke", "b", true)) armed += "trainingLoad(dke)"
        hookZeroArgBool(cl, "dke", "a", true)
        hookZeroArgBool(cl, "jke", "isVisible", true)
        hookZeroArgBool(
            cl,
            "com.samsung.android.wear.shealth.base.capability.mobile.TrainingLoadMobileCapability",
            "isSupported",
            true
        )

        // 11. 防止 7.1.4 在 Watch 7 上自行禁用 Hearing/Vascular/Antioxidant/Ages 原生 Tile/Activity 组件
        runHook("protectSHealth714Tiles") {
            val pmCls = XposedHelpers.findClassIfExists("android.app.ApplicationPackageManager", cl)
            if (pmCls != null) {
                XposedBridge.hookAllMethods(pmCls, "setComponentEnabledSetting", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val cn = param.args.getOrNull(0) as? android.content.ComponentName ?: return
                        val newState = (param.args.getOrNull(1) as? Int) ?: return
                        if (newState != android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_DISABLED) return
                        val clsName = cn.className.lowercase()
                        if (clsName.contains("hearing") || clsName.contains("vascular") ||
                            clsName.contains("antioxidant") || clsName.contains("ages")
                        ) {
                            param.args[1] = android.content.pm.PackageManager.COMPONENT_ENABLED_STATE_ENABLED
                        }
                    }
                })
                armed += "tileProtect"
            }
        }

        // 12. 官方 FeatureManager 通用开关 (含 7.1.4 实证 hearing_force_enabled!)
        armed += hookUniversalFeatureManager(cl)
        return armed
    }

    private fun resolveEnumConst(cls: Class<*>, name: String, fallbackIndex: Int = 0): Any {
        return runCatching { XposedHelpers.callStaticMethod(cls, "valueOf", name) }.getOrNull()
            ?: runCatching { XposedHelpers.getStaticObjectField(cls, name) }.getOrNull()
            ?: cls.enumConstants?.getOrNull(fallbackIndex)
            ?: cls.enumConstants?.first()
            ?: error("No enum constant $name in ${cls.name}")
    }

    /**
     * Galaxy Watch 7 原生听力健康 (7.1.4.001) 麦克风直驱桥：
     * - 放行 v7c.S(Context)：仅校验标准 RECORD_AUDIO，绕过 Watch 8 特权权限 CAPTURE_AUDIO_HOTWORD
     * - 放行 j37.<init> 佩戴位：即使放在桌面测试也能实时测噪
     * - 接管 x07 (HearingBackgroundSensor)：避免调用 Watch 8 专属 SemSoundTrigger DSP 崩溃，
     *   并通过 x07.h(b17) 把真实麦克风分贝序列交由三星原生 HearingTracker 落库 sound_level 并官方同步至手机！
     * - 接管 i47 (HearingOnDemandSensor)：打开原生 HearingMainActivity 时启动 AudioRecord 实时推送 m47/o57！
     */
    private fun hookHearingWatch7AudioBridge(cl: ClassLoader): Boolean {
        val v7cCls = XposedHelpers.findClassIfExists("v7c", cl) ?: return false
        val i47Cls = XposedHelpers.findClassIfExists("i47", cl) ?: return false
        val x07Cls = XposedHelpers.findClassIfExists("x07", cl) ?: return false
        val m47Cls = XposedHelpers.findClassIfExists("m47", cl) ?: return false
        val o57Cls = XposedHelpers.findClassIfExists("o57", cl) ?: return false
        val k47Cls = XposedHelpers.findClassIfExists("k47", cl) ?: return false
        val b17Cls = XposedHelpers.findClassIfExists("b17", cl) ?: return false
        val z07Cls = XposedHelpers.findClassIfExists("z07", cl) ?: return false
        val fueCls = XposedHelpers.findClassIfExists("fue", cl)

        fun broadcastNoiseSessionToWatchBetter(
            startMs: Long,
            endMs: Long,
            avgDb: Float,
            minDb: Float,
            maxDb: Float,
            over80Ms: Long,
            thresholdDb: Int
        ) {
            if (avgDb <= 15f) return
            val appCtx = runCatching { android.app.AndroidAppHelper.currentApplication() }.getOrNull()
                ?: currentActivityRef?.get()?.applicationContext
                ?: homeActivityRef?.get()?.applicationContext
                ?: return
            runCatching {
                val intent = Intent("com.watchbetter.ACTION_NOISE_FROM_SHEALTH").apply {
                    `package` = WatchBetterPrefs.MODULE_PKG
                    putExtra("start_ms", startMs)
                    putExtra("end_ms", endMs)
                    putExtra("avg_db", avgDb)
                    putExtra("min_db", minDb)
                    putExtra("max_db", maxDb)
                    putExtra("over80_ms", over80Ms)
                    putExtra("threshold_db", thresholdDb)
                }
                appCtx.sendBroadcast(intent)
            }
        }

        fun flushPendingSamplesToX07() {
            val x07Obj = activeX07Ref?.get()
            val snapshot: ArrayList<Any>
            val readings: ArrayList<Pair<Long, Int>>
            synchronized(hearingSampleLock) {
                if (hearingPendingSamples.isEmpty() && hearingPendingReadings.isEmpty()) return
                snapshot = ArrayList(hearingPendingSamples)
                readings = ArrayList(hearingPendingReadings)
                hearingPendingSamples.clear()
                hearingPendingReadings.clear()
            }
            val threshold = if (x07Obj != null) {
                runCatching { XposedHelpers.getIntField(x07Obj, "h") }.getOrDefault(85).takeIf { it > 0 } ?: 85
            } else 85

            if (x07Obj != null && snapshot.isNotEmpty()) {
                runCatching {
                    val normalType = resolveEnumConst(z07Cls, "NORMAL", 0)
                    val b17Obj = XposedHelpers.newInstance(b17Cls, normalType, threshold, snapshot)
                    XposedHelpers.callMethod(x07Obj, "h", b17Obj)
                    XposedBridge.log("$TAG hearingMicBridge flushed ${snapshot.size} samples -> native sound_level DB")
                }.onFailure {
                    XposedBridge.log("$TAG hearingMicBridge flush failed: $it")
                }
            }
            if (readings.isNotEmpty()) {
                val startMs = readings.first().first
                val endMs = readings.last().first.coerceAtLeast(startMs + 1000L)
                val avgDb = readings.map { it.second }.average().toFloat()
                val minDb = readings.minOf { it.second }.toFloat()
                val maxDb = readings.maxOf { it.second }.toFloat()
                val over80Ms = readings.count { it.second >= 80 } * 1000L
                broadcastNoiseSessionToWatchBetter(startMs, endMs, avgDb, minDb, maxDb, over80Ms, threshold)
            }
        }

        fun stopHearingMicLoop() {
            hearingMicRunning.set(false)
            hearingMicThread?.let { t ->
                runCatching { t.interrupt() }
            }
            hearingMicThread = null
            flushPendingSamplesToX07()
        }

        fun createWatchAudioRecord(sampleRate: Int, bufBytes: Int): android.media.AudioRecord? {
            for (src in intArrayOf(
                android.media.MediaRecorder.AudioSource.MIC,
                android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION,
                android.media.MediaRecorder.AudioSource.DEFAULT
            )) {
                val cand = runCatching {
                    android.media.AudioRecord(
                        src,
                        sampleRate,
                        android.media.AudioFormat.CHANNEL_IN_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT,
                        bufBytes
                    )
                }.getOrNull()
                if (cand != null && cand.state == android.media.AudioRecord.STATE_INITIALIZED) {
                    return cand
                }
                runCatching { cand?.release() }
            }
            return null
        }

        fun stopHearingBgSampler() {
            hearingBgRunning.set(false)
            hearingBgThread?.let { runCatching { it.interrupt() } }
            hearingBgThread = null
        }

        fun startHearingBgSampler() {
            // 默认关闭后台 15 分钟麦克风唤醒（大幅省电！前台打开噪音页与体检时仍按需实时采集）
            if (!WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_HEARING_BG_SAMPLING, false)) return
            if (hearingBgRunning.getAndSet(true)) return
            val bg = Thread({
                // 极低功耗策略：避免每分钟唤醒手表 CPU+音频 DSP 造成剧烈掉电！
                // 仅在屏幕亮屏交互时每 15 分钟做 1 次 180ms 轻量脉冲采样；熄屏休眠期间完全跳过，0 唤醒！
                // （前台打开环境噪音页时仍由 startHearingMicLoop 实时 200ms 连续测量）
                var firstDelay = 20_000L
                while (hearingBgRunning.get() && !Thread.currentThread().isInterrupted) {
                    try {
                        Thread.sleep(firstDelay)
                        firstDelay = 900_000L // 15 分钟
                    } catch (_: InterruptedException) {
                        break
                    }
                    if (!hearingBgRunning.get()) break
                    if (hearingMicRunning.get()) continue
                    val x07Obj = activeX07Ref?.get() ?: continue
                    val interactiveAndNotPowerSave = runCatching {
                        val ctx = (currentActivityRef?.get() ?: homeActivityRef?.get())?.applicationContext
                        val pm = ctx?.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                        val ultraSave = ctx != null && android.provider.Settings.Global.getInt(ctx.contentResolver, "wb_ultra_power_save", 0) == 1
                        val dailySave = ctx != null && android.provider.Settings.Global.getInt(ctx.contentResolver, "wb_daily_power_save", 0) == 1
                        (pm?.isInteractive == true) && (pm.isPowerSaveMode != true) && !ultraSave && !dailySave
                    }.getOrDefault(false)
                    if (!interactiveAndNotPowerSave) continue
                    var ar: android.media.AudioRecord? = null
                    try {
                        val sampleRate = 16000
                        val minBuf = android.media.AudioRecord.getMinBufferSize(
                            sampleRate,
                            android.media.AudioFormat.CHANNEL_IN_MONO,
                            android.media.AudioFormat.ENCODING_PCM_16BIT
                        ).coerceAtLeast(3200)
                        ar = createWatchAudioRecord(sampleRate, minBuf * 2) ?: continue
                        ar.startRecording()
                        val buf = ShortArray(2880) // ~180ms 单帧低功耗采样
                        var sumDb = 0.0
                        var frames = 0
                        if (hearingBgRunning.get() && !hearingMicRunning.get()) {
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
                        if (frames > 0) {
                            val dbInt = (sumDb / frames).toInt().coerceIn(30, 115)
                            val nowMs = System.currentTimeMillis()
                            val o57Obj = XposedHelpers.newInstance(o57Cls, java.time.Instant.now(), dbInt, dbInt)
                            val list = ArrayList<Any>(1).apply { add(o57Obj) }
                            val normalType = resolveEnumConst(z07Cls, "NORMAL", 0)
                            val threshold = runCatching { XposedHelpers.getIntField(x07Obj, "h") }.getOrDefault(85).takeIf { it > 0 } ?: 85
                            val b17Obj = XposedHelpers.newInstance(b17Cls, normalType, threshold, list)
                            runCatching { XposedHelpers.callMethod(x07Obj, "h", b17Obj) }
                            broadcastNoiseSessionToWatchBetter(
                                startMs = nowMs - 10_000L,
                                endMs = nowMs,
                                avgDb = dbInt.toFloat(),
                                minDb = (dbInt - 2).coerceAtLeast(30).toFloat(),
                                maxDb = (dbInt + 2).coerceAtMost(115).toFloat(),
                                over80Ms = if (dbInt >= 80) 10_000L else 0L,
                                thresholdDb = threshold
                            )
                        }
                    } catch (t: Throwable) {
                        if (hearingBgRunning.get()) {
                            XposedBridge.log("$TAG hearingBgSampler pulse error: $t")
                        }
                    } finally {
                        runCatching { ar?.stop() }
                        runCatching { ar?.release() }
                    }
                }
                hearingBgRunning.set(false)
            }, "WB-HearingBg")
            bg.isDaemon = true
            hearingBgThread = bg
            bg.start()
        }

        fun startHearingMicLoop(i47Obj: Any) {
            if (hearingMicRunning.getAndSet(true)) return
            val t = Thread({
                var ar: android.media.AudioRecord? = null
                try {
                    val sampleRate = 16000
                    val minBuf = android.media.AudioRecord.getMinBufferSize(
                        sampleRate,
                        android.media.AudioFormat.CHANNEL_IN_MONO,
                        android.media.AudioFormat.ENCODING_PCM_16BIT
                    ).coerceAtLeast(3200)
                    ar = createWatchAudioRecord(sampleRate, minBuf * 2)
                    if (ar == null) {
                        XposedBridge.log("$TAG hearingMicBridge AudioRecord init failed")
                        return@Thread
                    }
                    ar.startRecording()
                    val buf = ShortArray(3200) // ~200ms @ 16kHz
                    val notConnected = resolveEnumConst(k47Cls, "NOT_CONNECTED", 0)
                    var smoothedDb = 45.0
                    var lastSecStoreMs = 0L
                    var lastFlushMs = System.currentTimeMillis()

                    while (hearingMicRunning.get() && hearingActivityVisible.get() && !Thread.currentThread().isInterrupted) {
                        val read = ar.read(buf, 0, buf.size)
                        if (read <= 0) {
                            runCatching { Thread.sleep(100L) }
                            continue
                        }
                        var sumSq = 0.0
                        for (i in 0 until read) {
                            val s = buf[i].toDouble()
                            sumSq += s * s
                        }
                        val rms = kotlin.math.sqrt(sumSq / read).coerceAtLeast(1.0)
                        val rawDb = (20.0 * kotlin.math.log10(rms / 32768.0) + 96.0).coerceIn(30.0, 115.0)
                        smoothedDb = smoothedDb * 0.42 + rawDb * 0.58
                        val dbInt = smoothedDb.toInt().coerceIn(30, 115)
                        val nowInstant = java.time.Instant.now()

                        val o57Obj = XposedHelpers.newInstance(o57Cls, nowInstant, dbInt, dbInt)
                        val m47Obj = XposedHelpers.newInstance(m47Cls, notConnected, o57Obj)
                        runCatching { XposedHelpers.callMethod(i47Obj, "h", m47Obj) }

                        val nowMs = System.currentTimeMillis()
                        if (nowMs - lastSecStoreMs >= 1000L) {
                            lastSecStoreMs = nowMs
                            synchronized(hearingSampleLock) {
                                hearingPendingSamples.add(o57Obj)
                                hearingPendingReadings.add(nowMs to dbInt)
                                if (hearingPendingSamples.size > 120) {
                                    hearingPendingSamples.removeAt(0)
                                }
                                if (hearingPendingReadings.size > 120) {
                                    hearingPendingReadings.removeAt(0)
                                }
                            }
                        }
                        if (nowMs - lastFlushMs >= 12_000L) {
                            lastFlushMs = nowMs
                            flushPendingSamplesToX07()
                        }
                    }
                } catch (t: Throwable) {
                    if (hearingMicRunning.get()) {
                        XposedBridge.log("$TAG hearingMicBridge loop error: $t")
                    }
                } finally {
                    hearingMicRunning.set(false)
                    runCatching { ar?.stop() }
                    runCatching { ar?.release() }
                    flushPendingSamplesToX07()
                }
            }, "WB-HearingMic")
            t.isDaemon = true
            hearingMicThread = t
            t.start()
        }

        return runHook("hearingWatch7AudioBridge") {
            // 1. 仅要求标准 RECORD_AUDIO，绕过 Watch 8 特权权限 CAPTURE_AUDIO_HOTWORD
            XposedHelpers.findAndHookMethod(v7cCls, "S", Context::class.java, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val ctx = param.args[0] as? Context ?: return
                    val granted = ctx.checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) ==
                        android.content.pm.PackageManager.PERMISSION_GRANTED
                    param.result = granted
                }
            })

            // 2. 允许桌面/非紧贴手腕状态测试实时环境噪音 (j37.d = isWearOn)
            XposedHelpers.findClassIfExists("j37", cl)?.let { j37Cls ->
                XposedBridge.hookAllConstructors(j37Cls, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (param.args.size == 7 && param.args[3] is Boolean) {
                            param.args[3] = true
                        }
                    }
                })
            }

            // 3. 接管 x07 (HearingBackgroundSensor)，屏蔽 Watch 8 SemSoundTrigger DSP 调用并承接前后台 flush -> sound_level
            XposedBridge.hookAllConstructors(x07Cls, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    activeX07Ref = WeakReference(param.thisObject)
                }
            })
            XposedHelpers.findAndHookMethod(x07Cls, "m", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    activeX07Ref = WeakReference(param.thisObject)
                    runCatching {
                        val flag = XposedHelpers.getObjectField(param.thisObject, "j") as? java.util.concurrent.atomic.AtomicBoolean
                        flag?.set(false)
                    }
                    startHearingBgSampler()
                    param.result = null
                }
            })
            XposedHelpers.findAndHookMethod(x07Cls, "p", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    stopHearingBgSampler()
                    runCatching {
                        val flag = XposedHelpers.getObjectField(param.thisObject, "j") as? java.util.concurrent.atomic.AtomicBoolean
                        flag?.set(true)
                    }
                    flushPendingSamplesToX07()
                    param.result = null
                }
            })
            XposedBridge.hookAllMethods(x07Cls, "r", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    activeX07Ref = WeakReference(param.thisObject)
                    val setting = param.args.firstOrNull()
                    if (setting != null) {
                        runCatching {
                            val th = XposedHelpers.getIntField(setting, "a")
                            XposedHelpers.setIntField(param.thisObject, "h", th)
                        }
                    }
                    param.result = null
                }
            })
            XposedBridge.hookAllMethods(x07Cls, "c", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    activeX07Ref = WeakReference(param.thisObject)
                    flushPendingSamplesToX07()
                    param.result = fueCls?.let { XposedHelpers.getStaticObjectField(it, "a") }
                }
            })
            XposedBridge.hookAllMethods(x07Cls, "t", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    activeX07Ref = WeakReference(param.thisObject)
                    runCatching {
                        val flag = XposedHelpers.getObjectField(param.thisObject, "j") as? java.util.concurrent.atomic.AtomicBoolean
                        flag?.set(true)
                    }
                    flushPendingSamplesToX07()
                    param.result = fueCls?.let { XposedHelpers.getStaticObjectField(it, "a") }
                }
            })
            XposedBridge.hookAllMethods(x07Cls, "v", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    param.result = null
                }
            })

            // 4. 接管 i47 (HearingOnDemandSensor)：严格仅在用户实际打开 HearingMainActivity 前台页面时启动实时录音，
            //    严禁三星健康后台服务静默拉起长驻 AudioRecord 导致 AudioIn 唤醒锁持续耗电发热！
            XposedHelpers.findAndHookMethod(i47Cls, "m", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (hearingActivityVisible.get()) {
                        startHearingMicLoop(param.thisObject)
                    } else {
                        stopHearingMicLoop()
                    }
                    param.result = null
                }
            })
            XposedHelpers.findAndHookMethod(i47Cls, "p", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    stopHearingMicLoop()
                    param.result = null
                }
            })
        }
    }

    private fun hookUniversalFeatureManager(cl: ClassLoader): List<String> {
        val armed = mutableListOf<String>()
        val unlockRunningCoach = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_RUNNING_COACH, true)
        val unlockMultiSport = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_MULTI_SPORT, true)
        val unlockGpx = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_GPX_ROUTE, true)
        val unlockEnergy = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_ENERGY_SCORE, true)
        val unlockDevMgr = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_DEV_FEATURE_MGR, false)

        XposedHelpers.findClassIfExists("com.samsung.android.app.shealth.config.FeatureManager", cl)?.let { fmCls ->
            val forcedKeys = buildSet {
                if (unlockRunningCoach) add("exercise_periodization_training")
                if (unlockMultiSport) add("exercise_multi_sport")
                if (unlockGpx) {
                    add("exercise_navigation_gpx_force_enable")
                    add("exercise_navigation_gpx_walking")
                    add("exercise_navigation_gpx_running")
                    add("exercise_navigation_gpx_hiking")
                    add("exercise_track_back")
                }
                if (unlockEnergy) add("vitality_tile_force_enable")
                if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_NOISE_CARD, true)) {
                    add("hearing_force_enabled")
                    add("hearing_health")
                    add("hearing")
                    add("noise")
                    add("ambient_noise")
                    add("sound_monitoring")
                    add("sound_exposure")
                }
            }
            if (forcedKeys.isNotEmpty()) {
                runHook("FeatureManager.isSupported") {
                    XposedHelpers.findAndHookMethod(fmCls, "isSupported", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val key = param.args[0] as? String ?: return
                            if (key in forcedKeys) param.result = true
                        }
                    })
                    armed += "featureMgr(${forcedKeys.size})"
                }
            }
            if (unlockDevMgr && XposedHelpers.findClassIfExists("hk7", cl) == null) {
                if (hookZeroArgBool(cl, "com.samsung.android.app.shealth.config.FeatureManager", "isEnabled", true)) {
                    armed += "devFeatureMenu"
                }
            }
        }
        return armed
    }

    // =========================================================================
    // 模块 C-6.30：Watch 8 / Ultra / 国行受限功能全链路解锁（100% 对照 6.30.7.007 实机门禁）
    // =========================================================================

    private fun hookExclusiveFeatures(cl: ClassLoader): List<String> {
        val armed = mutableListOf<String>()

        val unlockAntioxidant = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_ANTIOXIDANT, true)
        val unlockVascular = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_VASCULAR, true)
        val unlockAges = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_AGES, true)
        val unlockRunningCoach = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_RUNNING_COACH, true)
        val unlockMultiSport = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_MULTI_SPORT, true)
        val unlockGpx = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_GPX_ROUTE, true)
        val unlockEnergy = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_ENERGY_SCORE, true)
        val unlockSkinTemp = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_SKIN_TEMP, true)
        val unlockMedication = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_MEDICATION, true)
        val unlockDevMgr = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_UNLOCK_DEV_FEATURE_MGR, false)

        if (unlockAntioxidant) {
            if (hookZeroArgBool(cl, "D7", "a", true)) armed += "antioxidant(D7)"
            hookMethodReturn(cl, "v12", "c", Context::class.java, true)
            hookZeroArgBool(cl, "E9", "isVisible", true)
            // 关键修复：E9.d() 原逻辑是 !isSupported() 反转陷阱，必须强制 true 才能进入 HomeFragment.i0() 列表！
            hookZeroArgBool(cl, "E9", "d", true)
            hookZeroArgBool(cl, "com.samsung.android.wear.shealth.base.capability.mobile.AntioxidantMobileCapability", "isSupported", true)
            // 防止手机能力 JSON 缺失 "antioxidant" 键时 AntioxidantMeasurePrepareActivity 弹窗提示更新并 finish()
            XposedHelpers.findClassIfExists("x8", cl)?.let { x8Cls ->
                runHook("x8.<init>(antioxidantCap)") {
                    XposedBridge.hookAllConstructors(x8Cls, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (param.args.size == 4 && param.args[0] == 0) {
                                param.args[3] = true
                            }
                        }
                    })
                }
            }
        }

        if (unlockVascular) {
            if (hookMethodReturn(cl, "v12", "f", Context::class.java, true)) armed += "vascular(v12.f)"
            hookZeroArgBool(cl, "HO2", "isVisible", true)
            // 同款反转陷阱修复：HO2.d() 原返回 !vT2.a()，必须强制 true
            hookZeroArgBool(cl, "HO2", "d", true)
            hookZeroArgBool(cl, "com.samsung.android.wear.shealth.base.capability.mobile.VascularLoadMobileCapability", "isSupported", true)
            XposedHelpers.findClassIfExists("vT2", cl)?.let { vt2Cls ->
                runHook("vT2.a") {
                    XposedBridge.hookAllMethods(vt2Cls, "a", XC_MethodReplacement.returnConstant(true))
                }
            }
        }

        if (unlockAges) {
            if (hookMethodReturn(cl, "v12", "b", Context::class.java, true)) armed += "ages(v12.b)"
            hookZeroArgBool(cl, "Q4", "isVisible", true)
            hookZeroArgBool(cl, "com.samsung.android.wear.shealth.base.capability.mobile.AgesFeature", "getAgeScoreProcessingSupport", true)
            // 防止手机能力为空时 AgeActivity 保持 isMobileHealthUpdateRequired=true 并 finish()
            XposedHelpers.findClassIfExists("q5", cl)?.let { q5Cls ->
                runHook("q5.<init>(ageUpdateReq)") {
                    XposedBridge.hookAllConstructors(q5Cls, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val flow = XposedHelpers.getObjectField(param.thisObject, "e") ?: return
                            runCatching { XposedHelpers.callMethod(flow, "setValue", false) }
                        }
                    })
                }
            }
            XposedHelpers.findClassIfExists("w1", cl)?.let { w1Cls ->
                val nk2Cls = XposedHelpers.findClassIfExists("NK2", cl)
                runHook("w1.emit(ageCap)") {
                    XposedBridge.hookAllMethods(w1Cls, "emit", object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if (runCatching { XposedHelpers.getIntField(param.thisObject, "d") }.getOrDefault(-1) == 6) {
                                val q5Obj = XposedHelpers.getObjectField(param.thisObject, "e") ?: return
                                val flow = XposedHelpers.getObjectField(q5Obj, "e") ?: return
                                runCatching { XposedHelpers.callMethod(flow, "setValue", false) }
                                if (nk2Cls != null) {
                                    param.result = XposedHelpers.getStaticObjectField(nk2Cls, "a")
                                }
                            }
                        }
                    })
                }
            }
        }

        if (unlockRunningCoach) {
            if (hookZeroArgBool(cl, "ip", "D", true)) armed += "runningCoach(ip.D)"
            hookZeroArgBool(cl, "qk0", "isVisible", true)
            hookZeroArgBool(cl, "qk0", "d", true)
            hookZeroArgBool(cl, "com.samsung.android.wear.shealth.base.capability.mobile.Sport", "isPeriodizationTrainingSupport", true)
        }

        // =====================================================================
        // 关键根治 1：强制 Labs 实验室开关（血管负荷 / 抗氧化 / AGEs）在 ZQ.E 与 Bi.q 恒返回 1
        // 彻底根治 VascularLoadActivity.finish() / AgeActivity.finish() / Antioxidant*Activity.finishAffinity() 闪退，
        // 并令 ZE2/YE2 重新启用全部 4 个原生 Wear OS 表盘磁贴！
        // =====================================================================
        val forcedLabKeys = buildSet {
            if (unlockVascular) add("lab.enable.vascular_load")
            if (unlockAntioxidant) add("lab.enable.anti_oxidant")
            if (unlockAges) add("lab.enable.age")
        }
        if (forcedLabKeys.isNotEmpty()) {
            val ti1Cls = XposedHelpers.findClassIfExists("TI1", cl)
            val zqCls = XposedHelpers.findClassIfExists("ZQ", cl)
            if (ti1Cls != null && zqCls != null) {
                runHook("ZQ.E(labSettings)") {
                    XposedHelpers.findAndHookMethod(zqCls, "E", ti1Cls, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val key = runCatching { XposedHelpers.callMethod(param.args[0], "getKey") as? String }.getOrNull()
                            if (key in forcedLabKeys) param.result = 1
                        }
                    })
                    armed += "labPrefs(ZQ.E)"
                }
            }
            XposedHelpers.findClassIfExists("Bi", cl)?.let { biCls ->
                if (ti1Cls != null) {
                    runHook("Bi.q(labSettings)") {
                        XposedHelpers.findAndHookMethod(
                            biCls, "q", ti1Cls, Any::class.java, HashMap::class.java,
                            object : XC_MethodHook() {
                                override fun beforeHookedMethod(param: MethodHookParam) {
                                    val key = runCatching { XposedHelpers.callMethod(param.args[0], "getKey") as? String }.getOrNull()
                                    if (key in forcedLabKeys) param.args[1] = 1
                                }
                            }
                        )
                    }
                }
            }
        }

        // =====================================================================
        // 关键根治 2：强制将已解锁项注入 DashboardConfig.getServiceIdOrder()，
        // 确保抗氧化指数 / 血管负荷 / AGEs / 跑步教练 / 能量分必然出现在手表三星健康首页列表！
        // =====================================================================
        val forcedHomeServiceIds = buildList {
            if (unlockAntioxidant) add("tracker.antioxidant")
            if (unlockVascular) add("tracker.vascular_load")
            if (unlockAges) add("tracker.age")
            if (unlockRunningCoach) add("tracker.exercise_training_planner")
            if (unlockEnergy) add("tracker.vitality")
        }
        if (forcedHomeServiceIds.isNotEmpty()) {
            XposedHelpers.findClassIfExists(
                "com.samsung.android.wear.shealth.setting.profile.DashboardConfig", cl
            )?.let { dcCls ->
                runHook("DashboardConfig.getServiceIdOrder") {
                    XposedBridge.hookAllMethods(dcCls, "getServiceIdOrder", object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            @Suppress("UNCHECKED_CAST")
                            val order = param.result as? MutableSet<String> ?: return
                            // 关键防护：order 为空时必须保持空，让 HomeFragment.i0() 走 IW0.a() 全量默认列表，
                            // 避免把常规步数/心率/睡眠/运动等卡片挤掉！
                            if (order.isNotEmpty()) {
                                order.addAll(forcedHomeServiceIds)
                            }
                        }
                    })
                    armed += "homeOrder(${forcedHomeServiceIds.size})"
                }
            }
        }

        // =====================================================================
        // 关键根治 3：修复 Watch -> Phone 能力上报缓存（f72.r / f72.s），
        // 避免 shw.main 缓存 false 导致手机端隐藏 Labs 开关与 DashboardConfig 条目
        // =====================================================================
        val forcedSensorPrefs = buildSet {
            if (unlockAntioxidant) add("sensor_antioxidant")
            if (unlockVascular) add("sensor_map_support")
            if (unlockAges) add("sensor_advanced_glycation_endproduct_support")
            if (unlockSkinTemp) {
                add("sensor_women_health_skin_temperature_support")
                add("sensor_sleep_skin_temperature_support")
                add("sleep.skin_temperature.enable")
                add("skin_temperature_during_sleep")
                add("setting_sleep_skin_temp")
                add("sleep_skin_temp_enabled")
            }
            if (unlockVascular) {
                add("vascular_load_enable")
                // 严禁伪造 vascular_load_baseline_ready，避免干扰原生 3 晚基线状态机
                add("mean_arterial_pressure_support")
            }
        }
        if (forcedSensorPrefs.isNotEmpty()) {
            XposedHelpers.findClassIfExists("f72", cl)?.let { f72Cls ->
                runHook("f72.r/s(sensorPrefs)") {
                    XposedHelpers.findAndHookMethod(f72Cls, "r", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            if ((param.args[0] as? String) in forcedSensorPrefs) param.result = true
                        }
                    })
                    XposedHelpers.findAndHookMethod(
                        f72Cls, "s", String::class.java, Boolean::class.javaPrimitiveType,
                        object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                if ((param.args[0] as? String) in forcedSensorPrefs) param.result = true
                            }
                        }
                    )
                    armed += "sensorPrefs(f72)"
                }
            }
        }

        if (unlockMultiSport) {
            if (hookZeroArgBool(cl, "ip", "C", true)) armed += "multiSport(ip.C)"
        }

        if (unlockGpx) {
            XposedHelpers.findClassIfExists("FU0", cl)?.let { fu0Cls ->
                runHook("FU0.a") {
                    XposedBridge.hookAllMethods(fu0Cls, "a", object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val typeName = param.args.firstOrNull()?.toString() ?: return
                            if (typeName == "CYCLING" || typeName == "HIKING" ||
                                typeName == "RUNNING" || typeName == "WALKING"
                            ) {
                                param.result = true
                            }
                        }
                    })
                    armed += "gpxRoute(FU0)"
                }
            }
        }

        if (unlockEnergy) {
            if (hookZeroArgBool(cl, "si2", "z", true)) armed += "energyScore(si2.z)"
        }

        if (unlockSkinTemp) {
            if (hookMethodReturn(cl, "v12", "d", Context::class.java, true)) armed += "skinTemp(v12.d)"
            hookZeroArgBool(cl, "e13", "t", true)
            hookZeroArgBool(cl, "com.samsung.android.wear.shealth.base.capability.mobile.WomenHealthMobileCapability", "isSupported", true)
        }

        if (unlockSkinTemp || unlockMedication || unlockAntioxidant || unlockVascular) {
            XposedHelpers.findClassIfExists("BC", cl)?.let { bcCls ->
                runHook("BC.b") {
                    XposedHelpers.findAndHookMethod(bcCls, "b", object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val profile = WatchBetterPrefs.getRegionProfileHook(RegionSection.SHEALTH_HEALTH)
                            if (profile != RegionProfile.SYSTEM && profile.iso.isNotBlank()) {
                                param.result = profile.iso
                            }
                        }
                    })
                    armed += "country(BC=dyn)"
                }
            }
            val policyUnlockedIds = buildSet {
                if (unlockAntioxidant) add("tracker.antioxidant")
                if (unlockVascular) add("tracker.vascular_load")
                if (unlockAges) add("tracker.age")
                if (unlockRunningCoach) add("tracker.exercise_training_planner")
                if (unlockEnergy) add("tracker.vitality")
                if (unlockSkinTemp) {
                    add("tracker.spo2")
                    add("tracker.women_health")
                }
                if (unlockMedication) add("tracker.medication")
                if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_NOISE_CARD, true)) {
                    add("tracker.hearing")
                }
            }
            XposedHelpers.findClassIfExists("w12", cl)?.let { w12Cls ->
                runHook("w12.d") {
                    XposedHelpers.findAndHookMethod(w12Cls, "d", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val sid = param.args[0] as? String ?: return
                            if (sid in policyUnlockedIds) param.result = true
                        }
                    })
                    armed += "policy(w12)"
                }
            }
            // 关键根治 4：同时放行 xb.e(String)，避免 detach/儿童账号模式短路拦截 DeepLink 与可见性！
            XposedHelpers.findClassIfExists("xb", cl)?.let { xbCls ->
                runHook("xb.e") {
                    XposedHelpers.findAndHookMethod(xbCls, "e", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val sid = param.args[0] as? String ?: return
                            if (sid in policyUnlockedIds) param.result = true
                        }
                    })
                    armed += "policy(xb.e)"
                }
            }
        }

        XposedHelpers.findClassIfExists("com.samsung.android.app.shealth.config.FeatureManager", cl)?.let { fmCls ->
            val forcedKeys = buildSet {
                if (unlockRunningCoach) add("exercise_periodization_training")
                if (unlockMultiSport) add("exercise_multi_sport")
                if (unlockGpx) {
                    add("exercise_navigation_gpx_force_enable")
                    add("exercise_navigation_gpx_walking")
                    add("exercise_navigation_gpx_running")
                    add("exercise_navigation_gpx_hiking")
                    add("exercise_track_back")
                }
                if (unlockEnergy) add("vitality_tile_force_enable")
                if (WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHEALTH_NOISE_CARD, true)) {
                    add("hearing_health")
                    add("hearing")
                    add("noise")
                    add("ambient_noise")
                    add("sound_monitoring")
                    add("sound_exposure")
                }
            }
            if (forcedKeys.isNotEmpty()) {
                runHook("FeatureManager.isSupported") {
                    XposedHelpers.findAndHookMethod(fmCls, "isSupported", String::class.java, object : XC_MethodHook() {
                        override fun beforeHookedMethod(param: MethodHookParam) {
                            val key = param.args[0] as? String ?: return
                            if (key in forcedKeys) param.result = true
                        }
                    })
                    armed += "featureMgr(${forcedKeys.size})"
                }
            }
            if (unlockDevMgr && XposedHelpers.findClassIfExists("hk7", cl) == null) {
                if (hookZeroArgBool(cl, "com.samsung.android.app.shealth.config.FeatureManager", "isEnabled", true)) {
                    armed += "devFeatureMenu"
                }
            }
        }

        return armed
    }

    /**
     * 在三星健康 → 设置 → 测量（参考「压力」行）下注入原厂风格「全身体检」自动测量选项。
     * 点开弹出圆形单选页（每天 1/2/3 次、每 4 小时、仅手动），同步写入 WatchBetterPrefs。
     */
    private fun hookSHealthMeasurementSettings(cl: ClassLoader): Boolean {
        val candidates = listOfNotNull(
            XposedHelpers.findClassIfExists("com.samsung.android.wear.shealth.app.settings.home.HomePreferenceFragment", cl),
            XposedHelpers.findClassIfExists("androidx.preference.PreferenceFragmentCompat", cl)
        ).distinct()
        if (candidates.isEmpty()) return false

        var hooked = false
        for (targetCls in candidates) {
            for (methodName in listOf("onViewCreated", "onStart", "onResume", "setPreferenceScreen")) {
                val ok = runHook("SHealthSettings.${targetCls.simpleName}.$methodName") {
                    val methods = targetCls.declaredMethods.filter { it.name == methodName } +
                        (targetCls.superclass?.declaredMethods?.filter { it.name == methodName }.orEmpty())
                    if (methods.any { !java.lang.reflect.Modifier.isAbstract(it.modifiers) }) {
                        XposedBridge.hookAllMethods(targetCls, methodName, object : XC_MethodHook() {
                            override fun afterHookedMethod(param: MethodHookParam) {
                                val frag = param.thisObject ?: return
                                runCatching {
                                    val screen = resolvePreferenceScreen(cl, frag) ?: return
                                    val viewCtx = (param.args?.firstOrNull() as? View)?.context
                                    val act = runCatching { XposedHelpers.callMethod(frag, "getActivity") as? Activity }.getOrNull()
                                        ?: unwrapActivity(viewCtx)
                                        ?: currentActivityRef?.get()
                                    val ctx = runCatching { XposedHelpers.callMethod(frag, "getContext") as? Context }.getOrNull()
                                        ?: viewCtx ?: act ?: return
                                    injectOrSyncAutoCheckupPref(cl, ctx, act, frag, screen)
                                }.onFailure {
                                    XposedBridge.log("$TAG injectOrSyncAutoCheckupPref failed: $it")
                                }
                            }
                        })
                    }
                }
                if (ok) hooked = true
            }
        }
        return hooked
    }

    private fun resolvePreferenceScreen(cl: ClassLoader, frag: Any): Any? {
        runCatching { XposedHelpers.callMethod(frag, "getPreferenceScreen") }.getOrNull()?.let { return it }
        val screenCls = XposedHelpers.findClassIfExists("androidx.preference.PreferenceScreen", cl) ?: return null
        val pm = runCatching { XposedHelpers.getObjectField(frag, "s0") }.getOrNull()
        if (pm != null) {
            for (f in pm.javaClass.declaredFields) {
                runCatching {
                    f.isAccessible = true
                    val v = f.get(pm)
                    if (v != null && screenCls.isInstance(v)) return v
                }
            }
        }
        var c: Class<*>? = frag.javaClass
        while (c != null && c != Any::class.java) {
            for (f in c.declaredFields) {
                runCatching {
                    f.isAccessible = true
                    val v = f.get(frag)
                    if (v != null && screenCls.isInstance(v)) return v
                }
            }
            c = c.superclass
        }
        return null
    }

    private fun injectOrSyncAutoCheckupPref(cl: ClassLoader, ctx: Context, act: Activity?, frag: Any, screen: Any) {
        val prefKey = "wb_auto_checkup_pref"
        val curMode = WatchBetterPrefs.getAutoCheckupModeHook()
        val curSummary = WatchBetterPrefs.autoCheckupModeLabel(curMode)

        val prefCls = XposedHelpers.findClassIfExists("androidx.preference.Preference", cl) ?: return
        val blaCls = XposedHelpers.findClassIfExists("bla", cl)
        val isObf714 = blaCls != null && runCatching { prefCls.getDeclaredField("u") }.isSuccess

        fun getChildren(group: Any): List<Any> {
            if (isObf714) {
                val list = runCatching { XposedHelpers.getObjectField(group, "k0") as? List<*> }.getOrNull() ?: return emptyList()
                return list.filterNotNull()
            }
            val cnt = runCatching { XposedHelpers.callMethod(group, "getPreferenceCount") as? Int }.getOrNull() ?: return emptyList()
            val out = ArrayList<Any>(cnt)
            for (i in 0 until cnt) {
                runCatching {
                    group.javaClass.getMethod("getPreference", Int::class.javaPrimitiveType!!).invoke(group, i)
                }.getOrNull()?.let { out.add(it) }
            }
            return out
        }

        fun getPrefKey(p: Any): String = if (isObf714) {
            runCatching { XposedHelpers.getObjectField(p, "u")?.toString() }.getOrNull().orEmpty()
        } else {
            runCatching { XposedHelpers.callMethod(p, "getKey")?.toString() }.getOrNull().orEmpty()
        }

        fun getPrefTitle(p: Any): String = if (isObf714) {
            runCatching { XposedHelpers.getObjectField(p, "q")?.toString() }.getOrNull().orEmpty()
        } else {
            runCatching { XposedHelpers.callMethod(p, "getTitle")?.toString() }.getOrNull().orEmpty()
        }

        fun getPrefOrder(p: Any): Int = if (isObf714) {
            runCatching { XposedHelpers.getIntField(p, "p") }.getOrNull() ?: 10
        } else {
            runCatching { XposedHelpers.callMethod(p, "getOrder") as? Int }.getOrNull() ?: 10
        }

        fun setPrefOrder(p: Any, ord: Int) {
            if (isObf714) {
                runCatching { XposedHelpers.setIntField(p, "p", ord) }
            } else {
                runCatching { p.javaClass.getMethod("setOrder", Int::class.javaPrimitiveType!!).invoke(p, ord) }
            }
        }

        fun setPrefSummary(p: Any, text: CharSequence) {
            if (isObf714) {
                runCatching { p.javaClass.getMethod("E", CharSequence::class.java).invoke(p, text) }
            } else {
                runCatching { p.javaClass.getMethod("setSummary", CharSequence::class.java).invoke(p, text) }
            }
        }

        fun findPrefByKey(group: Any, key: String): Any? {
            return if (isObf714) {
                runCatching { group.javaClass.getMethod("L", CharSequence::class.java).invoke(group, key) }.getOrNull()
            } else {
                runCatching { XposedHelpers.callMethod(group, "findPreference", key) }.getOrNull()
            }
        }

        fun findMatch(group: Any, depth: Int, pred: (String, String) -> Boolean): Pair<Any, Any>? {
            if (depth > 2) return null
            for (child in getChildren(group)) {
                val k = getPrefKey(child).lowercase()
                val t = getPrefTitle(child).lowercase()
                if (pred(k, t)) return group to child
                if (getChildren(child).isNotEmpty()) {
                    findMatch(child, depth + 1, pred)?.let { return it }
                }
            }
            return null
        }

        val existing = findPrefByKey(screen, prefKey)
        if (existing != null) {
            setPrefSummary(existing, styledBlueSummary(curSummary))
            return
        }

        val stressHit = findMatch(screen, depth = 0) { key, title ->
            key == "stress" || key.contains("stress") ||
                title.equals("压力", true) || title.equals("stress", true)
        } ?: run {
            val fn = frag.javaClass.name
            if (fn.contains("Setting", true) || fn.contains("HomePref", true)) {
                val children = getChildren(screen)
                val sample = children.take(8).joinToString("; ") { ch -> "(${getPrefKey(ch)},${getPrefTitle(ch)})" }
                XposedBridge.log("$TAG SHealth settings screen=$fn obf=$isObf714 count=${children.size} stress not found sample=[$sample]")
            }
            return
        }

        // 确保同屏存在「心率」或「睡眠」测量项，避免误注入到压力子页面
        val hasSibling = findMatch(screen, depth = 0) { key, title ->
            key.contains("heart") || key.contains("sleep") ||
                title.contains("心率") || title.contains("heart rate", true) ||
                title.contains("睡眠") || title.contains("sleep", true)
        } != null
        if (!hasSibling) return

        val (parentGroup, stressPref) = stressHit
        val stressOrder = getPrefOrder(stressPref)
        for (child in getChildren(parentGroup)) {
            if (child === stressPref) continue
            val ord = getPrefOrder(child)
            if (ord > stressOrder) {
                setPrefOrder(child, ord + 1)
            }
        }

        val pref = runCatching {
            prefCls.getConstructor(Context::class.java).newInstance(ctx)
        }.getOrElse {
            runCatching {
                prefCls.getConstructor(Context::class.java, android.util.AttributeSet::class.java).newInstance(ctx, null)
            }.getOrNull()
        } ?: return

        if (isObf714 && blaCls != null) {
            runCatching { XposedHelpers.setObjectField(pref, "u", prefKey) }
            runCatching { XposedHelpers.setIntField(pref, "p", stressOrder + 1) }
            runCatching {
                val layoutId = XposedHelpers.getIntField(stressPref, "P")
                if (layoutId != 0) XposedHelpers.setIntField(pref, "P", layoutId)
            }
            runCatching { pref.javaClass.getMethod("F", CharSequence::class.java).invoke(pref, "全身体检") }
            runCatching { pref.javaClass.getMethod("E", CharSequence::class.java).invoke(pref, styledBlueSummary(curSummary)) }
            val listener = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(blaCls)) { _, method, _ ->
                if (method.name == "u") {
                    val targetAct = act ?: (ctx as? Activity) ?: currentActivityRef?.get()
                    if (targetAct != null && !targetAct.isFinishing && !targetAct.isDestroyed) {
                        showAutoCheckupModeDialog(targetAct, pref)
                    }
                    if (method.returnType == Boolean::class.javaPrimitiveType) true else null
                } else {
                    if (method.returnType == Boolean::class.javaPrimitiveType) false else null
                }
            }
            runCatching { XposedHelpers.setObjectField(pref, "o", listener) }
            parentGroup.javaClass.getMethod("K", prefCls).invoke(parentGroup, pref)
            XposedBridge.log("$TAG injected 全身体检 setting below 压力 (obf714=true, order=${stressOrder + 1}, mode=$curMode, frag=${frag.javaClass.simpleName})")
        } else {
            val clickIf = XposedHelpers.findClassIfExists("androidx.preference.Preference\$OnPreferenceClickListener", cl) ?: return
            runCatching { pref.javaClass.getMethod("setKey", String::class.java).invoke(pref, prefKey) }
            runCatching { pref.javaClass.getMethod("setTitle", CharSequence::class.java).invoke(pref, "全身体检") }
            runCatching { pref.javaClass.getMethod("setSummary", CharSequence::class.java).invoke(pref, styledBlueSummary(curSummary)) }
            runCatching { pref.javaClass.getMethod("setOrder", Int::class.javaPrimitiveType!!).invoke(pref, stressOrder + 1) }
            runCatching { pref.javaClass.getMethod("setPersistent", Boolean::class.javaPrimitiveType!!).invoke(pref, false) }
            val listener = java.lang.reflect.Proxy.newProxyInstance(cl, arrayOf(clickIf)) { _, method, _ ->
                if (method.name == "onPreferenceClick") {
                    val targetAct = act ?: (ctx as? Activity) ?: currentActivityRef?.get()
                    if (targetAct != null && !targetAct.isFinishing && !targetAct.isDestroyed) {
                        showAutoCheckupModeDialog(targetAct, pref)
                    }
                    true
                } else null
            }
            pref.javaClass.getMethod("setOnPreferenceClickListener", clickIf).invoke(pref, listener)
            parentGroup.javaClass.getMethod("addPreference", prefCls).invoke(parentGroup, pref)
            XposedBridge.log("$TAG injected 全身体检 setting below 压力 (obf714=false, order=${stressOrder + 1}, mode=$curMode, frag=${frag.javaClass.simpleName})")
        }
    }

    private fun findPreferenceWithParent(
        group: Any,
        depth: Int,
        predicate: (key: String, title: String) -> Boolean
    ): Pair<Any, Any>? {
        if (depth > 2) return null
        val count = runCatching { XposedHelpers.callMethod(group, "getPreferenceCount") as? Int }.getOrNull() ?: return null
        for (i in 0 until count) {
            val child = runCatching {
                group.javaClass.getMethod("getPreference", Int::class.javaPrimitiveType!!).invoke(group, i)
            }.getOrNull() ?: continue
            val k = runCatching { XposedHelpers.callMethod(child, "getKey")?.toString()?.lowercase() }.getOrNull().orEmpty()
            val t = runCatching { XposedHelpers.callMethod(child, "getTitle")?.toString()?.lowercase() }.getOrNull().orEmpty()
            if (predicate(k, t)) return group to child
            val subCount = runCatching { XposedHelpers.callMethod(child, "getPreferenceCount") as? Int }.getOrNull()
            if (subCount != null && subCount > 0) {
                findPreferenceWithParent(child, depth + 1, predicate)?.let { return it }
            }
        }
        return null
    }

    private fun styledBlueSummary(text: String): CharSequence {
        val sp = android.text.SpannableString(text)
        sp.setSpan(
            android.text.style.ForegroundColorSpan(Color.rgb(96, 129, 255)),
            0,
            sp.length,
            android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE
        )
        return sp
    }

    internal fun showAutoCheckupModeDialog(act: Activity, pref: Any? = null) {
        val dp = act.resources.displayMetrics.density
        val dialog = android.app.Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar_Fullscreen)
        dialog.window?.setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.BLACK))

        val options = listOf(
            "daily_1" to "每天 1 次",
            "daily_2" to "每天 2 次",
            "daily_3" to "每天 3 次",
            "every_4h" to "每 4 小时",
            "manual" to "仅手动测量"
        )
        val currentMode = WatchBetterPrefs.getAutoCheckupModeHook()
        val radioTint = android.content.res.ColorStateList(
            arrayOf(intArrayOf(android.R.attr.state_checked), intArrayOf()),
            intArrayOf(Color.rgb(66, 105, 255), Color.rgb(142, 146, 155))
        )

        val scroll = android.widget.ScrollView(act).apply {
            setBackgroundColor(Color.BLACK)
            isVerticalScrollBarEnabled = false
        }
        val root = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((8 * dp).toInt(), (24 * dp).toInt(), (8 * dp).toInt(), (32 * dp).toInt())
        }

        root.addView(TextView(act).apply {
            text = "全身体检"
            textSize = 18f
            setTypeface(null, Typeface.BOLD)
            setTextColor(Color.WHITE)
            gravity = Gravity.CENTER
            setPadding(0, 0, 0, (14 * dp).toInt())
        })

        root.addView(TextView(act).apply {
            text = "测量"
            textSize = 13f
            setTextColor(Color.rgb(158, 158, 168))
            gravity = Gravity.START
            setPadding((14 * dp).toInt(), (2 * dp).toInt(), (14 * dp).toInt(), (8 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        // 对齐 One UI Watch 三星健康原厂「压力/心率」子页面：单一深灰圆角分组卡 + 细分割线 + 原生 RadioButton
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, (4 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 26f * dp
                setColor(Color.rgb(37, 37, 40))
            }
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }

        val radios = ArrayList<android.widget.RadioButton>(options.size)
        options.forEachIndexed { idx, (code, label) ->
            val selected = code == currentMode
            val row = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                minimumHeight = (48 * dp).toInt()
                setPadding((14 * dp).toInt(), (10 * dp).toInt(), (14 * dp).toInt(), (10 * dp).toInt())
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                )
            }
            val rb = android.widget.RadioButton(act).apply {
                isClickable = false
                isFocusable = false
                isChecked = selected
                buttonTintList = radioTint
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.WRAP_CONTENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply { marginEnd = (10 * dp).toInt() }
            }
            radios.add(rb)
            row.addView(rb)
            row.addView(TextView(act).apply {
                text = label
                textSize = 15f
                setTextColor(Color.WHITE)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            row.setOnClickListener { v ->
                radios.forEachIndexed { rIdx, item -> item.isChecked = (rIdx == idx) }
                runCatching { v.performHapticFeedback(android.view.HapticFeedbackConstants.CLOCK_TICK) }
                runCatching {
                    act.sendBroadcast(
                        Intent("com.watchbetter.ACTION_SET_AUTO_CHECKUP_MODE").apply {
                            `package` = WatchBetterPrefs.MODULE_PKG
                            putExtra("auto_checkup_mode", code)
                        }
                    )
                }
                val blue = styledBlueSummary(label)
                pref?.let { p ->
                    runCatching { p.javaClass.getMethod("E", CharSequence::class.java).invoke(p, blue) }
                        .onFailure { runCatching { p.javaClass.getMethod("setSummary", CharSequence::class.java).invoke(p, blue) } }
                }
                Handler(Looper.getMainLooper()).postDelayed({
                    runCatching { if (dialog.isShowing) dialog.dismiss() }
                }, 120L)
            }
            card.addView(row)
            if (idx < options.lastIndex) {
                card.addView(View(act).apply {
                    setBackgroundColor(Color.rgb(77, 77, 82))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        1
                    ).apply {
                        marginStart = (16 * dp).toInt()
                        marginEnd = (16 * dp).toInt()
                    }
                })
            }
        }
        root.addView(card)

        root.addView(TextView(act).apply {
            text = "佩戴手表时按所选频率自动测量全身体检。"
            textSize = 12.5f
            setTextColor(Color.rgb(158, 158, 168))
            gravity = Gravity.START
            setLineSpacing(2f * dp, 1f)
            setPadding((14 * dp).toInt(), (12 * dp).toInt(), (14 * dp).toInt(), (24 * dp).toInt())
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        })

        scroll.addView(root)
        dialog.setContentView(scroll)
        dialog.show()
    }

    private fun hookZeroArgBool(cl: ClassLoader, clsName: String, method: String, value: Boolean): Boolean {
        val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: return false
        return runHook("$clsName.$method") {
            XposedHelpers.findAndHookMethod(cls, method, XC_MethodReplacement.returnConstant(value))
        }
    }

    private fun hookMethodReturn(
        cl: ClassLoader,
        clsName: String,
        method: String,
        argType: Class<*>,
        value: Any
    ): Boolean {
        val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: return false
        return runHook("$clsName.$method") {
            XposedHelpers.findAndHookMethod(cls, method, argType, XC_MethodReplacement.returnConstant(value))
        }
    }

    private fun isMapOrExerciseCaller(): Boolean {
        val frames = Throwable().stackTrace
        val limit = minOf(frames.size, 18)
        var sawMap = false
        for (i in 2 until limit) {
            val f = frames[i]
            val cn = f.className.lowercase()
            val mn = f.methodName.lowercase()
            if (cn.contains("antioxidant") || cn.contains("vascular") || cn.contains("hearing") ||
                cn.contains("medication") || cn.contains("women") || cn.contains("skintemp") ||
                cn.contains("vitality") || cn.contains(".home.") || cn.contains(".age.")
            ) {
                return false
            }
            if (cn.contains("amap") || cn.contains(".map") || cn.contains("mapview") ||
                cn.contains("exercise") || cn.contains("running") || cn.contains("route") ||
                cn.contains("gpx") || cn.contains("trackback") || cn.contains("outdoor") ||
                cn.contains("location") || cn.contains("navi") || mn.contains("map") || mn.contains("amap")
            ) {
                sawMap = true
            }
        }
        return sawMap
    }

    private inline fun runHook(name: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (t: Throwable) {
        XposedBridge.log("$TAG hook $name failed: $t")
        false
    }
}
