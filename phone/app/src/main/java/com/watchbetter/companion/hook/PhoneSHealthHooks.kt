package com.watchbetter.companion.hook

import android.animation.Animator
import android.animation.AnimatorListenerAdapter
import android.app.Activity
import android.app.AlertDialog
import android.app.Dialog
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.res.Configuration
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.DashPathEffect
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.ColorDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.GradientDrawable
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.text.TextUtils
import android.view.Gravity
import android.view.MotionEvent
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.view.ViewTreeObserver
import android.view.Window
import android.view.animation.PathInterpolator
import kotlin.math.abs
import android.widget.FrameLayout
import android.widget.HorizontalScrollView
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import android.widget.Toast
import com.watchbetter.companion.ui.PhoneVisualAssets
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import org.json.JSONArray
import org.json.JSONObject
import java.lang.reflect.Proxy
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlin.math.min

/**
 * 手机端三星健康 (`com.sec.android.app.shealth`) 原生平铺大白块卡片 + 页内直开报告 + 全库解密 Hook v1.2.1：
 * 1. 彻底移除悬浮小蓝条，直接把与三星健康原版风格完全一致的「一键体检」圆角大白块（深色模式为深灰块）
 *    无缝平铺进首页卡片流（自动适配 LinearLayout 卡片流与 RecyclerView 卡片流，随列表同速丝滑滚动、切 Tab 自动隐藏）；
 * 2. 卡片内置独立主题图标（优先复用手机三星健康原生健康图标，兜底精致白线心电绿圆徽）、原版标题/数值/摘要与右侧「查看报告」按钮；
 * 3. 点击卡片在三星健康内部全屏展开 One UI 原生风格「体检报告」页（绝不跳转外部 App！），支持查看全部实测指标、翻阅历史报告与一键解密导出全量明文库；
 * 4. 同步解锁手机端三星健康 Watch 8/Ultra 能力门禁（Vitals / 训练负荷 / 体能指数 / 能量分 / 抗氧化 / 血管负荷 / AGEs / 开发者 FeatureManager）。
 */
object PhoneSHealthHooks {

    private const val TAG = "WBCompanion/PhoneSHealth"
    private const val HOME_DASHBOARD_CLS = "com.samsung.android.app.shealth.home.HomeDashboardActivity"
    private const val CARD_TAG = "wb_shealth_native_tile_card"
    private const val UNIFORM_LINE_STROKE_DP = 1.9f
    private const val HOST_CLIP_TAG = "wb_shealth_native_tile_clip_host"
    private const val PADDED_LIST_TAG_KEY = 0x5742_1201
    private const val BOUND_LIST_TAG_KEY = 0x5742_1202
    private const val SPACER_ORIG_H_TAG_KEY = 0x5742_1203
    const val ACTION_DECRYPT_SHEALTH_DB = "com.watchbetter.companion.ACTION_DECRYPT_SHEALTH_DB"
    const val ACTION_DECRYPT_RESULT = "com.watchbetter.companion.ACTION_DECRYPT_RESULT"
    const val ACTION_SYNC_NOISE_TO_SHEALTH = "com.watchbetter.companion.ACTION_SYNC_NOISE_TO_SHEALTH"
    const val ACTION_NOISE_SYNC_RESULT = "com.watchbetter.companion.ACTION_NOISE_SYNC_RESULT"
    const val ACTION_OPEN_INAPP_REPORT = "com.watchbetter.companion.ACTION_OPEN_INAPP_REPORT"
    private val PROVIDER_URI: Uri = Uri.parse("content://com.watchbetter.companion.reportprovider")

    @Volatile private var receiverRegistered = false
    @Volatile private var currentHomeTabIsMe = true
    @Volatile private var lastSyncedNoiseEndMs: Long = 0L
    @Volatile private var latestHomeActRef: java.lang.ref.WeakReference<Activity>? = null
    @Volatile private var activeReportDialogRef: java.lang.ref.WeakReference<Dialog>? = null
    @Volatile private var lastConsumedOpenReportTs: Long = 0L
    @Volatile private var inProcessPendingOpenTs: Long = 0L

    private val EXTRA_WATCH_CAPABILITIES = setOf(
        "tracker.vitals",
        "tracker.training_load",
        "program.fitness_index",
        "tracker.vitality",
        "tracker.antioxidant",
        "tracker.vascular_load",
        "tracker.age",
        "tracker.exercise_training_planner",
        "tracker.skin_temperature",
        "tracker.hearing",
        "tracker.heart_health_score",
        "tracker.medication"
    )

    private val FORCED_FEATURE_KEYS = setOf(
        "vitality_show_tile_without_capabilities",
        "vitality_tile_force_enable",
        "exercise_periodization_training",
        "exercise_multi_sport",
        "exercise_navigation_gpx_force_enable",
        "exercise_navigation_gpx_walking",
        "exercise_navigation_gpx_running",
        "exercise_navigation_gpx_hiking",
        "exercise_track_back",
        "hearing_force_enabled",
        "hearing_health",
        "hearing",
        "noise",
        "ambient_noise",
        "sound_monitoring",
        "sound_exposure"
    )

    fun handle(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        if (PhoneHookPrefs.isEnabledHook(PhoneHookPrefs.KEY_SHEALTH_CAPABILITY_UNLOCK, true)) {
            if (hookCapabilitiesAndFeatures(cl)) armed += "capabilities+FeatureMgr"
        }
        if (hookHomeWhiteCardAndDecrypt(cl)) armed += "homeOnlyWhiteCard+noiseDbSync"

        XposedBridge.log("$TAG armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    private fun hookCapabilitiesAndFeatures(cl: ClassLoader): Boolean {
        var ok = false
        val fmCls = XposedHelpers.findClassIfExists("com.samsung.android.app.shealth.config.FeatureManager", cl)
        if (fmCls != null) {
            ok = runHook("FeatureManager") {
                // 仅按白名单放行 isSupported，绝不全局覆写 isEnabled（避免触发 7.1.x 内部实验开关异常）
                XposedBridge.hookAllMethods(fmCls, "isSupported", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull()?.toString() ?: return
                        if (key in FORCED_FEATURE_KEYS) param.result = true
                    }
                })
                XposedBridge.hookAllMethods(fmCls, "getStringValue", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull()?.toString() ?: return
                        if (key == "medication_account_country" || key == "medication_device_country") {
                            val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHEALTH)
                            if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.iso.isNotBlank()) {
                                param.result = p.iso
                            }
                        }
                    }
                })
            } || ok
        }

        ok = hookMedicationCountryUtil(cl) || ok
        ok = hookWeRunEntry(cl) || ok

        val spImpl = XposedHelpers.findClassIfExists("android.app.SharedPreferencesImpl", cl)
        if (spImpl != null) {
            ok = runHook("service_capability_list") {
                XposedBridge.hookAllMethods(spImpl, "getStringSet", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull() as? String ?: return
                        if (key != "service_capability_list") return
                        @Suppress("UNCHECKED_CAST")
                        val orig = param.result as? Set<String>
                        val merged = LinkedHashSet<String>()
                        if (orig != null) merged.addAll(orig)
                        merged.addAll(EXTRA_WATCH_CAPABILITIES)
                        param.result = merged
                    }
                })
            } || ok
        }
        return ok
    }

    private fun isPackageInstalled(ctx: Context, pkg: String): Boolean = runCatching {
        ctx.packageManager.getPackageInfo(pkg, 0)
        true
    }.getOrDefault(false)

    private fun hookMedicationCountryUtil(cl: ClassLoader): Boolean = runHook("MedicationCountryUtil") {
        val eqkCls = XposedHelpers.findClassIfExists("eqk", cl)
            ?: error("eqk class not found")
        val countries = runCatching { XposedHelpers.getStaticObjectField(eqkCls, "a") as? Collection<*> }.getOrNull()
        require(countries != null && "US" in countries && "KR" in countries) {
            "eqk field 'a' mismatch ($countries)"
        }
        val isoHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHEALTH)
                if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.iso.isNotBlank()) {
                    param.result = p.iso
                }
            }
        }
        for (m in listOf("a", "b", "c")) {
            XposedBridge.hookAllMethods(eqkCls, m, isoHook)
        }
        XposedBridge.hookAllMethods(eqkCls, "d", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHEALTH)
                if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM) {
                    param.result = (p == PhoneHookPrefs.PhoneRegionProfile.CN)
                }
            }
        })
        val allowHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHEALTH)
                if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM) {
                    param.result = (p != PhoneHookPrefs.PhoneRegionProfile.CN)
                }
            }
        }
        for (m in listOf("e", "f", "g")) {
            XposedBridge.hookAllMethods(eqkCls, m, allowHook)
        }
        XposedBridge.log("$TAG MedicationCountryUtil (eqk) wired -> dynamic PhoneRegionSection.PHONE_SHEALTH")
    }

    private fun hookWeRunEntry(cl: ClassLoader): Boolean = runHook("WeRunEntry") {
        var armedCount = 0
        val qnaCls = XposedHelpers.findClassIfExists("qna0", cl)
        if (qnaCls != null) {
            val hasComp = runCatching { XposedHelpers.getStaticObjectField(qnaCls, "Companion") }.getOrNull() != null
            val hasD = runCatching { qnaCls.getDeclaredMethod("d", Activity::class.java) }.getOrNull() != null
            if (hasComp && hasD) {
                armedCount += XposedBridge.hookAllMethods(qnaCls, "d", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val act = param.args.firstOrNull() as? Activity ?: return
                        if (isPackageInstalled(act, "com.samsung.android.swsportplugin")) {
                            param.result = true
                        }
                    }
                }).size
            }
        }
        XposedHelpers.findClassIfExists(
            "com.samsung.android.app.shealth.home.settings.connected.HomeSettingsWeRunWebViewActivity",
            cl
        )?.let { weRunCls ->
            val parentOrSelf = weRunCls.superclass ?: weRunCls
            armedCount += XposedBridge.hookAllMethods(parentOrSelf, "onCreate", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val act = param.thisObject as? Activity ?: return
                    if (act.javaClass.name != weRunCls.name) return
                    val url = act.intent?.getStringExtra("url")
                        ?: act.intent?.getStringExtra("extra_url")
                    if (!url.isNullOrBlank()) return
                    if (!isPackageInstalled(act, "com.samsung.android.swsportplugin")) return
                    runCatching {
                        val launchIntent = Intent().apply {
                            setClassName(
                                "com.samsung.android.swsportplugin",
                                "com.samsung.android.swsportplugin.LauncherActivity"
                            )
                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        }
                        act.startActivity(launchIntent)
                        act.finish()
                    }
                }
            }).size
        }
        require(armedCount > 0) { "no WeRun targets found" }
        XposedBridge.log("$TAG WeRun entry hooked (hooks=$armedCount)")
    }

    private fun isHomeMeTabActive(act: Activity): Boolean {
        val tabStr = runCatching {
            val vm = XposedHelpers.callMethod(act, "getMViewModel")
            XposedHelpers.getObjectField(vm, "b") as? String
        }.getOrNull()
        if (!tabStr.isNullOrBlank()) {
            val isMe = tabStr.equals("me", ignoreCase = true) || tabStr.equals("home", ignoreCase = true)
            currentHomeTabIsMe = isMe
            return isMe
        }
        return currentHomeTabIsMe
    }

    private fun hideInjectedCards(act: Activity) {
        val decor = act.window?.decorView as? ViewGroup ?: return
        decor.findViewWithTag<View>(HOST_CLIP_TAG)?.visibility = View.GONE
        decor.findViewWithTag<View>(CARD_TAG)?.visibility = View.GONE
    }

    private fun isWatchCheckupOpenIntent(intent: Intent?): Boolean {
        if (intent == null) return false
        if (intent.getBooleanExtra("wb_open_checkup_report", false)) return true
        val dataStr = runCatching { intent.dataString }.getOrNull().orEmpty()
        return dataStr.contains("wb_open_checkup=1", ignoreCase = true)
    }

    private fun isVitalityOrEnergyTarget(intent: Intent?): Boolean {
        if (intent == null) return false
        val cmp = runCatching { intent.component?.className.orEmpty() }.getOrDefault("")
        val data = runCatching { intent.dataString.orEmpty() }.getOrDefault("")
        val scId = runCatching { intent.getStringExtra("sc_id").orEmpty() }.getOrDefault("")
        return cmp.contains("Vitality", true) ||
            cmp.contains("EnergyScore", true) ||
            data.contains("tracker.vitality", true) ||
            scId.equals("tracker.vitality", true)
    }

    private fun handleWatchCheckupIntercept(act: Activity, intent: Intent?, cl: ClassLoader, stripDataNow: Boolean = true): Boolean {
        if (!isWatchCheckupOpenIntent(intent)) return false
        val now = System.currentTimeMillis()
        inProcessPendingOpenTs = now
        // 必须在三星原版 DeepLink/HomeDashboard 解析 sc_id 前清掉 Intent.data，彻底根治「先闪我们页再跳能量得分」
        if (stripDataNow && intent != null) {
            runCatching {
                intent.data = null
                intent.removeExtra("wb_open_checkup_report")
            }
        }
        val clsName = act.javaClass.name
        val isRealHomeDashboard = clsName == HOME_DASHBOARD_CLS || clsName.endsWith(".HomeDashboardActivity")
        if (!isRealHomeDashboard) {
            // 来自手表 REMOTE_INTENT 的 DeepLink 跳板页：直接无动画转到 HomeDashboardActivity 并关闭跳板
            runCatching {
                val homeIntent = Intent().apply {
                    setClassName(act.packageName, HOME_DASHBOARD_CLS)
                    addFlags(
                        Intent.FLAG_ACTIVITY_CLEAR_TOP or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_NO_ANIMATION
                    )
                    putExtra("wb_open_checkup_report", true)
                    putExtra("wb_open_req_ts", now)
                }
                act.startActivity(homeIntent)
                act.finish()
                @Suppress("DEPRECATION")
                act.overridePendingTransition(0, 0)
            }
            return true
        }
        lastConsumedOpenReportTs = now
        Handler(Looper.getMainLooper()).postDelayed({
            if (!act.isFinishing && !act.isDestroyed) {
                openFullInAppReportSheet(act, cl)
            }
        }, 180L)
        return true
    }

    private fun hookHomeWhiteCardAndDecrypt(cl: ClassLoader): Boolean = runHook("homeWhiteCard") {
        val actCls = XposedHelpers.findClass("android.app.Activity", cl)

        // 1) 在 beforeHookedMethod 前置拦截携带 wb_open_checkup=1 的深链，抢在三星原版路由器之前清掉 data
        XposedBridge.hookAllMethods(actCls, "onCreate", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val act = param.thisObject as? Activity ?: return
                handleWatchCheckupIntercept(act, act.intent, cl, stripDataNow = true)
            }
        })
        XposedBridge.hookAllMethods(actCls, "onNewIntent", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val act = param.thisObject as? Activity ?: return
                val newIntent = param.args.firstOrNull() as? Intent ?: return
                handleWatchCheckupIntercept(act, newIntent, cl, stripDataNow = true)
            }
        })

        // 2) 3 秒内拦截因手表「在手机上显示」残留触发的误跳能量得分 (Vitality/EnergyScore) Activity
        for (startMethod in listOf("startActivity", "startActivityForResult")) {
            XposedBridge.hookAllMethods(actCls, startMethod, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val elapsed = System.currentTimeMillis() - inProcessPendingOpenTs
                    if (elapsed !in 0L..3500L) return
                    val targetIntent = param.args.firstOrNull { it is Intent } as? Intent ?: return
                    if (isVitalityOrEnergyTarget(targetIntent)) {
                        XposedBridge.log("$TAG suppressed stray EnergyScore redirect during watch open-on-phone (${elapsed}ms)")
                        param.result = null
                    }
                }
            })
        }

        XposedBridge.hookAllMethods(actCls, "onResume", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val act = param.thisObject as? Activity ?: return
                ensureCompanionReceivers(act.applicationContext, cl)

                if (handleWatchCheckupIntercept(act, act.intent, cl)) return

                // 严格仅锁定 HomeDashboardActivity！绝不注入血管负荷 / 设置 / 任何子页 MainActivity，彻底根治闪退与乱显！
                val clsName = act.javaClass.name
                val isRealHomeDashboard = clsName == HOME_DASHBOARD_CLS ||
                    clsName.endsWith(".HomeDashboardActivity")
                if (!isRealHomeDashboard) return
                latestHomeActRef = java.lang.ref.WeakReference(act)

                // 冷启动自动补写手表缓存的环境噪音到手机三星健康 sound_level 库
                replayPendingWatchNoiseIfAny(act.applicationContext, cl)

                // 检测手表端点击「在手机上显示」留下的直跳标记（支持进程内深链标记 + XSharedPreferences 60秒窗口）
                val pendingOpenTs = maxOf(inProcessPendingOpenTs, PhoneHookPrefs.readPendingOpenReportTsHook())
                if (pendingOpenTs > lastConsumedOpenReportTs &&
                    (System.currentTimeMillis() - pendingOpenTs) in 0L..60_000L
                ) {
                    lastConsumedOpenReportTs = pendingOpenTs
                    Handler(Looper.getMainLooper()).postDelayed({
                        if (!act.isFinishing && !act.isDestroyed) {
                            openFullInAppReportSheet(act, cl)
                        }
                    }, 240L)
                }

                if (!PhoneHookPrefs.isEnabledHook(PhoneHookPrefs.KEY_SHEALTH_REPORT_OVERLAY, true)) {
                    removeInjectedCards(act)
                    return
                }

                if (!isHomeMeTabActive(act)) {
                    hideInjectedCards(act)
                    return
                }

                scheduleHomeCardMount(act, cl)
            }
        })

        // 精准追踪 HomeDashboardActivity 底部 Tab 切换（仅在 "me" 首页展示，切去一起/健身/我的/设置瞬间隐藏）
        XposedHelpers.findClassIfExists(HOME_DASHBOARD_CLS, cl)?.let { homeCls ->
            runHook("HomeDashboardActivity.onTabChanged") {
                XposedBridge.hookAllMethods(homeCls, "onTabChanged\$Home_prodFinalRelease", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val act = param.thisObject as? Activity ?: return
                        val tagObj = param.args.firstOrNull()
                        val tagClass = tagObj?.javaClass?.simpleName.orEmpty()
                        val tagStr = tagObj?.toString().orEmpty().lowercase()
                        val vmTab = runCatching {
                            val vm = XposedHelpers.callMethod(act, "getMViewModel")
                            (XposedHelpers.getObjectField(vm, "b") as? String).orEmpty().lowercase()
                        }.getOrDefault("")
                        val isMe = when {
                            vmTab.isNotBlank() -> vmTab == "me" || vmTab == "home"
                            tagClass == "d" -> true
                            tagStr.contains("together") || tagStr.contains("mypage") || tagStr.contains("discover") || tagStr.contains("fitness") -> false
                            else -> tagStr.contains("me") || tagStr.contains("home")
                        }
                        currentHomeTabIsMe = isMe
                        if (!isMe || !PhoneHookPrefs.isEnabledHook(PhoneHookPrefs.KEY_SHEALTH_REPORT_OVERLAY, true)) {
                            hideInjectedCards(act)
                        } else {
                            scheduleHomeCardMount(act, cl)
                        }
                    }
                })
            }
        }
    }

    private fun scheduleHomeCardMount(act: Activity, cl: ClassLoader) {
        val decor = act.window?.decorView ?: return
        val main = Handler(Looper.getMainLooper())
        for (delay in longArrayOf(180L, 650L, 1450L, 2800L)) {
            main.postDelayed({
                if (!act.isFinishing && !act.isDestroyed && isHomeMeTabActive(act)) {
                    attachOrRefreshNativeHomeCard(act, cl)
                }
            }, delay)
        }
        decor.post {
            if (!act.isFinishing && !act.isDestroyed && isHomeMeTabActive(act)) {
                attachOrRefreshNativeHomeCard(act, cl)
            }
        }
    }

    private fun ensureCompanionReceivers(appCtx: Context, cl: ClassLoader) {
        if (receiverRegistered) return
        receiverRegistered = true
        runCatching {
            val receiver = object : BroadcastReceiver() {
                override fun onReceive(context: Context, intent: Intent) {
                    when (intent.action) {
                        ACTION_DECRYPT_SHEALTH_DB -> {
                            Thread {
                                val res = SamsungHealthDbDecryptor.decryptAndExportAll(appCtx, cl)
                                val reply = Intent(ACTION_DECRYPT_RESULT).apply {
                                    `package` = PhoneHookPrefs.MODULE_PKG
                                    putExtra("ok", res.ok)
                                    putExtra("message", res.message)
                                    putExtra("output_dir", res.outputDir)
                                    putExtra("metrics_json", res.fullMetricsJson)
                                }
                                appCtx.sendBroadcast(reply)
                            }.start()
                        }
                        ACTION_SYNC_NOISE_TO_SHEALTH -> {
                            val rawJson = intent.getStringExtra("noise_json") ?: return
                            Thread {
                                syncWatchNoiseToSHealthDb(appCtx, cl, rawJson)
                            }.start()
                        }
                        ACTION_OPEN_INAPP_REPORT -> {
                            val reqTs = intent.getLongExtra("req_ts", System.currentTimeMillis())
                            if (reqTs <= lastConsumedOpenReportTs) return
                            val act = latestHomeActRef?.get() ?: return
                            if (act.isFinishing || act.isDestroyed) return
                            lastConsumedOpenReportTs = reqTs
                            Handler(Looper.getMainLooper()).post {
                                if (!act.isFinishing && !act.isDestroyed) {
                                    openFullInAppReportSheet(act, cl)
                                }
                            }
                        }
                    }
                }
            }
            val filter = IntentFilter().apply {
                addAction(ACTION_DECRYPT_SHEALTH_DB)
                addAction(ACTION_SYNC_NOISE_TO_SHEALTH)
                addAction(ACTION_OPEN_INAPP_REPORT)
            }
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                appCtx.registerReceiver(receiver, filter, Context.RECEIVER_EXPORTED)
            } else {
                appCtx.registerReceiver(receiver, filter)
            }
        }
    }

    private fun replayPendingWatchNoiseIfAny(appCtx: Context, cl: ClassLoader) {
        val pending = PhoneHookPrefs.readPendingWatchNoiseHook() ?: return
        val endMs = runCatching { JSONObject(pending).optLong("end_time", 0L) }.getOrDefault(0L)
        if (endMs <= 0L || endMs <= lastSyncedNoiseEndMs) return
        Thread {
            syncWatchNoiseToSHealthDb(appCtx, cl, pending)
        }.start()
    }

    /**
     * 在手机端三星健康 (`com.sec.android.app.shealth`) 进程内直接调用原生 HealthDataStore + HealthDataResolver，
     * 将手表采集的环境噪音写入 `com.samsung.health.sound_level` 与 `com.samsung.health.sound_level_summary`，
     * 写完后向手机伴侣广播确认回执，让手表端实时显示「已写入手机三星健康噪音库」！
     */
    private fun syncWatchNoiseToSHealthDb(appCtx: Context, cl: ClassLoader, rawJson: String) {
        var storeObj: Any? = null
        try {
            val o = JSONObject(rawJson)
            val startMs = o.optLong("start_time", 0L)
            val endMs = o.optLong("end_time", System.currentTimeMillis())
            val safeStart = if (startMs in 1L..endMs) startMs else (endMs - 15_000L).coerceAtLeast(1L)
            val timeOffset = o.optLong("time_offset", java.util.TimeZone.getDefault().getOffset(endMs).toLong())
            val avg = o.optDouble("average", 45.0).toFloat().coerceIn(20f, 130f)
            val minVal = o.optDouble("min", avg.toDouble()).toFloat().coerceIn(20f, avg)
            val maxVal = o.optDouble("max", avg.toDouble()).toFloat().coerceIn(avg, 135f)
            val durationMs = o.optLong("duration", (endMs - safeStart).coerceAtLeast(1000L)).coerceAtLeast(1000L)
            val over80Ms = o.optLong("over_80db", 0L).coerceIn(0L, durationMs)
            val sourceType = o.optInt("source_type", 1) // 1 = Environmental

            val storeCls = XposedHelpers.findClass("com.samsung.android.sdk.healthdata.HealthDataStore", cl)
            val listenerCls = XposedHelpers.findClass("com.samsung.android.sdk.healthdata.HealthDataStore\$ConnectionListener", cl)
            val resolverCls = XposedHelpers.findClass("com.samsung.android.sdk.healthdata.HealthDataResolver", cl)
            val insertBuilderCls = XposedHelpers.findClass("com.samsung.android.sdk.healthdata.HealthDataResolver\$InsertRequest\$Builder", cl)
            val healthDataCls = XposedHelpers.findClass("com.samsung.android.sdk.healthdata.HealthData", cl)
            val devMgrCls = XposedHelpers.findClass("com.samsung.android.sdk.healthdata.HealthDeviceManager", cl)

            val latch = CountDownLatch(1)
            val connected = java.util.concurrent.atomic.AtomicBoolean(false)
            val connErr = java.util.concurrent.atomic.AtomicReference("")

            val listenerProxy = Proxy.newProxyInstance(cl, arrayOf(listenerCls)) { _, method, args ->
                when (method.name) {
                    "onConnected" -> {
                        connected.set(true)
                        latch.countDown()
                    }
                    "onConnectionFailed" -> {
                        connErr.set(args?.firstOrNull()?.toString() ?: "connect_failed")
                        latch.countDown()
                    }
                    "onDisconnected" -> Unit
                }
                null
            }

            val store = XposedHelpers.newInstance(storeCls, appCtx, listenerProxy)
            storeObj = store
            XposedHelpers.callMethod(store, "connectService")
            latch.await(6, TimeUnit.SECONDS)

            if (!connected.get()) {
                sendNoiseResultToCompanion(appCtx, ok = false, written = false, msg = "HealthDataStore 未连接: ${connErr.get()}")
                return
            }

            // 优先匹配已绑定的 Galaxy Watch 设备 UUID，否则回落到本机 UUID
            val devUuid: String = runCatching {
                val devMgr = XposedHelpers.newInstance(devMgrCls, store)
                val allDevs = XposedHelpers.callMethod(devMgr, "getAllDevices") as? List<*>
                val watchDev = allDevs?.firstOrNull { d ->
                    val model = runCatching { XposedHelpers.callMethod(d, "getModel") as? String }.getOrNull().orEmpty()
                    val custom = runCatching { XposedHelpers.callMethod(d, "getCustomName") as? String }.getOrNull().orEmpty()
                    model.contains("SM-L", true) || model.contains("SM-R", true) ||
                        model.contains("Watch", true) || custom.contains("Watch", true)
                }
                val chosen = watchDev ?: XposedHelpers.callMethod(devMgr, "getLocalDevice")
                (chosen?.let { XposedHelpers.callMethod(it, "getUuid") as? String }).orEmpty()
            }.getOrDefault("")

            val resolver = XposedHelpers.newInstance(resolverCls, store, null)

            // 1) 写入主表 com.samsung.health.sound_level
            val data = XposedHelpers.newInstance(healthDataCls)
            if (devUuid.isNotBlank()) {
                XposedHelpers.callMethod(data, "setSourceDevice", devUuid)
                XposedHelpers.callMethod(data, "putString", "deviceuuid", devUuid)
            }
            XposedHelpers.callMethod(data, "putString", "pkg_name", appCtx.packageName)
            XposedHelpers.callMethod(data, "putLong", "start_time", safeStart)
            XposedHelpers.callMethod(data, "putLong", "end_time", endMs)
            XposedHelpers.callMethod(data, "putLong", "time_offset", timeOffset)
            XposedHelpers.callMethod(data, "putFloat", "average", avg)
            XposedHelpers.callMethod(data, "putFloat", "min", minVal)
            XposedHelpers.callMethod(data, "putFloat", "max", maxVal)
            XposedHelpers.callMethod(data, "putLong", "duration", durationMs)
            XposedHelpers.callMethod(data, "putLong", "over_80db", over80Ms)
            XposedHelpers.callMethod(data, "putInt", "source_type", sourceType)

            val builder = XposedHelpers.newInstance(insertBuilderCls)
            XposedHelpers.callMethod(builder, "setDataType", "com.samsung.health.sound_level")
            val insertReq = XposedHelpers.callMethod(builder, "build")
            XposedHelpers.callMethod(insertReq, "addHealthData", data)
            val holder = XposedHelpers.callMethod(resolver, "insert", insertReq)
            val baseResult = runCatching { XposedHelpers.callMethod(holder, "await") }.getOrNull()
            val status = runCatching { XposedHelpers.callMethod(baseResult, "getStatus") as? Int ?: 0 }.getOrDefault(0)

            // 2) 同步写入/刷新当日汇总表 com.samsung.health.sound_level_summary（便于趋势页立即可见）
            runCatching {
                val utcLocalDayStart = ((endMs + timeOffset) / 86_400_000L) * 86_400_000L
                val sumData = XposedHelpers.newInstance(healthDataCls)
                if (devUuid.isNotBlank()) {
                    XposedHelpers.callMethod(sumData, "setSourceDevice", devUuid)
                    XposedHelpers.callMethod(sumData, "putString", "deviceuuid", devUuid)
                }
                XposedHelpers.callMethod(sumData, "putString", "pkg_name", appCtx.packageName)
                XposedHelpers.callMethod(sumData, "putLong", "day_time", utcLocalDayStart)
                XposedHelpers.callMethod(sumData, "putFloat", "average", avg)
                XposedHelpers.callMethod(sumData, "putFloat", "min", minVal)
                XposedHelpers.callMethod(sumData, "putFloat", "max", maxVal)
                XposedHelpers.callMethod(sumData, "putLong", "duration", durationMs)
                XposedHelpers.callMethod(sumData, "putLong", "over_80db", over80Ms)
                XposedHelpers.callMethod(sumData, "putInt", "source_type", sourceType)

                val sumBuilder = XposedHelpers.newInstance(insertBuilderCls)
                XposedHelpers.callMethod(sumBuilder, "setDataType", "com.samsung.health.sound_level_summary")
                val sumReq = XposedHelpers.callMethod(sumBuilder, "build")
                XposedHelpers.callMethod(sumReq, "addHealthData", sumData)
                val sumHolder = XposedHelpers.callMethod(resolver, "insert", sumReq)
                runCatching { XposedHelpers.callMethod(sumHolder, "await") }
            }

            if (status == 1) {
                lastSyncedNoiseEndMs = endMs
                XposedBridge.log("$TAG inserted sound_level (${avg.toInt()}dB, dev=${devUuid.take(8)}) status=$status")
                sendNoiseResultToCompanion(
                    appCtx,
                    ok = true,
                    written = true,
                    msg = "已写入手机三星健康 (${avg.toInt()} dB)"
                )
            } else {
                XposedBridge.log("$TAG insert sound_level returned status=$status")
                sendNoiseResultToCompanion(
                    appCtx,
                    ok = false,
                    written = false,
                    msg = "三星健康写入返回码 status=$status"
                )
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG syncWatchNoiseToSHealthDb error: $t")
            sendNoiseResultToCompanion(appCtx, ok = false, written = false, msg = "写入异常: ${t.message?.take(42) ?: t.javaClass.simpleName}")
        } finally {
            runCatching { storeObj?.let { XposedHelpers.callMethod(it, "disconnectService") } }
        }
    }

    private fun sendNoiseResultToCompanion(appCtx: Context, ok: Boolean, written: Boolean, msg: String) {
        runCatching {
            val reply = Intent(ACTION_NOISE_SYNC_RESULT).apply {
                `package` = PhoneHookPrefs.MODULE_PKG
                putExtra("ok", ok)
                putExtra("written", written)
                putExtra("message", msg)
            }
            appCtx.sendBroadcast(reply)
        }
    }

    private fun removeInjectedCards(act: Activity) {
        val decor = act.window?.decorView as? ViewGroup ?: return
        decor.findViewWithTag<View>(CARD_TAG)?.let { (it.parent as? ViewGroup)?.removeView(it) }
        decor.findViewWithTag<View>(HOST_CLIP_TAG)?.let { (it.parent as? ViewGroup)?.removeView(it) }
    }

    // =========================================================================
    // 首页原版平铺大白块注入（零悬浮条，自动适配 LinearLayout 卡片流 & RecyclerView 卡片流）
    // =========================================================================

    private fun attachOrRefreshNativeHomeCard(act: Activity, cl: ClassLoader) {
        if (!isHomeMeTabActive(act)) {
            hideInjectedCards(act)
            return
        }
        val contentRoot = act.findViewById<ViewGroup>(android.R.id.content) ?: return
        val screenW = act.resources.displayMetrics.widthPixels

        // 若已经注入过且绑定的列表仍在窗口中且可见，确保恢复可见并刷新数据；否则彻底拆掉重绑（修复偶尔不显示！）
        val existingCard = contentRoot.findViewWithTag<ViewGroup>(CARD_TAG)
        if (existingCard != null) {
            val boundList = existingCard.getTag(BOUND_LIST_TAG_KEY) as? View
            val stillValid = boundList == null || (boundList.isAttachedToWindow && boundList.isShown && boundList.width >= screenW * 0.8f)
            if (stillValid) {
                contentRoot.findViewWithTag<View>(HOST_CLIP_TAG)?.visibility = View.VISIBLE
                existingCard.visibility = View.VISIBLE
                refreshCardAsync(act, existingCard)
                return
            }
            removeInjectedCards(act)
        }

        val screenH = act.resources.displayMetrics.heightPixels

        // 策略 1：优先检测首页是否为 ScrollView/NestedScrollView -> 纵向 LinearLayout 卡片容器（直接作为原生子卡片插入！）
        val linearFeed = findVerticalCardLinearFeed(contentRoot, screenW)
        if (linearFeed != null) {
            val siblingLp = linearFeed.getChildAt(if (linearFeed.childCount > 1) 1 else 0)?.layoutParams as? ViewGroup.MarginLayoutParams
            val dp = act.resources.displayMetrics.density
            val hMargin = siblingLp?.leftMargin?.takeIf { it > 0 } ?: (16 * dp).toInt()
            val vGap = siblingLp?.bottomMargin?.takeIf { it > 0 } ?: (12 * dp).toInt()

            val nativeStyle = inspectNativeCardStyle(linearFeed, act)
            val card = buildSamsungNativeHomeCard(act, cl, nativeStyle)
            val lp = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply {
                leftMargin = hMargin
                rightMargin = hMargin
                topMargin = (4 * dp).toInt()
                bottomMargin = vGap
            }
            val insertIdx = if (linearFeed.childCount > 0) 1 else 0
            linearFeed.addView(card, insertIdx, lp)
            refreshCardAsync(act, card)
            XposedBridge.log("$TAG injected native white card into LinearLayout feed at idx=$insertIdx")
            return
        }

        // 策略 2：首页为 RecyclerView / SeslRecyclerView 卡片流（外层通常包有 SwipeRefreshLayout，不能挂在 SwipeRefreshLayout 下！）
        // 精准适配三星健康 7.1.x：
        // - 优先将裁剪容器挂在紧邻 SwipeRefreshLayout 外层的 CoordinatorLayout/FrameLayout（如 new_me_root_layout），
        //   天然位于顶部胶囊与底部导航栏下方、随 AppBar 同帧移动且切 Tab 自动隐藏；
        // - 若 position=0 为原版透明占位 View（如 221px 高的顶部间隔），直接扩展其高度预留卡槽（绝不被 WindowInsets 重置！），
        //   把「一键体检」大白块严丝合缝贴合在原版首卡正上方，120fps 零漂移锁步滚动！
        val scrollList = findPrimaryVerticalRecyclerView(contentRoot, screenW, screenH) ?: return
        val dp = act.resources.displayMetrics.density
        val nativeStyle = inspectNativeCardStyle(scrollList, act)
        val hInset = detectNativeCardHorizontalInset(scrollList, screenW, nativeStyle.horizontalMarginPx)
        val cardGapPx = nativeStyle.verticalGapPx
        val topSpacerGapPx = (6 * dp).toInt()

        val card = buildSamsungNativeHomeCard(act, cl, nativeStyle).apply {
            setTag(BOUND_LIST_TAG_KEY, scrollList)
        }
        // 精确预测量本卡真实像素高度（1:1 对齐手机端三星健康官方「能量得分」大卡高度 ~168dp）
        val cardWidthSpec = View.MeasureSpec.makeMeasureSpec((screenW - hInset * 2).coerceAtLeast(200), View.MeasureSpec.EXACTLY)
        val cardHeightSpec = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED)
        card.measure(cardWidthSpec, cardHeightSpec)
        val cardHeightPx = card.measuredHeight.coerceIn((160 * dp).toInt(), (184 * dp).toInt())
        val slotTotalPx = cardHeightPx + cardGapPx

        val mountHost = findSafeOverlayHost(scrollList, contentRoot)
        val mountedInsideSubHost = mountHost !== contentRoot

        val getAdapterPosMethod = runCatching {
            findMethodUpHierarchy(scrollList.javaClass, "getChildAdapterPosition", View::class.java)
        }.getOrNull()

        fun findPosZeroChild(): View? {
            if (getAdapterPosMethod != null) {
                for (i in 0 until scrollList.childCount) {
                    val ch = scrollList.getChildAt(i) ?: continue
                    val pos = runCatching { getAdapterPosMethod.invoke(scrollList, ch) as? Int ?: -1 }.getOrDefault(-1)
                    if (pos == 0) return ch
                }
                return null
            }
            return scrollList.getChildAt(0)
        }

        // 判断 pos=0 是否为三星健康 7.1.x 原生纯 View 顶部间隔条
        val initialChild0 = findPosZeroChild()
        val useSpacerExpansion = initialChild0 != null &&
            initialChild0.javaClass == View::class.java &&
            initialChild0.height in (40 * dp).toInt()..(160 * dp).toInt()

        if (!useSpacerExpansion) {
            val origPadTop = scrollList.paddingTop
            if (scrollList.getTag(PADDED_LIST_TAG_KEY) == null) {
                scrollList.setTag(PADDED_LIST_TAG_KEY, origPadTop)
                scrollList.clipToPadding = false
                scrollList.setPadding(
                    scrollList.paddingLeft,
                    origPadTop + slotTotalPx,
                    scrollList.paddingRight,
                    scrollList.paddingBottom
                )
                val curOff = estimateVerticalScrollOffset(scrollList, origPadTop + slotTotalPx)
                if (curOff <= slotTotalPx) {
                    scrollToTopReflect(scrollList)
                    scrollList.post { scrollToTopReflect(scrollList) }
                }
            }
        }
        val baseTopPad = (scrollList.getTag(PADDED_LIST_TAG_KEY) as? Int) ?: scrollList.paddingTop

        val clipHost = FrameLayout(act).apply {
            tag = HOST_CLIP_TAG
            clipChildren = true
            clipToPadding = true
            isClickable = false
            isFocusable = false
        }
        installScrollThroughTouch(card, scrollList, act, cl)

        val cardLp = FrameLayout.LayoutParams(
            ViewGroup.LayoutParams.MATCH_PARENT,
            cardHeightPx,
            Gravity.TOP or Gravity.START
        ).apply {
            leftMargin = hInset
            rightMargin = hInset
            topMargin = 0
        }
        clipHost.addView(card, cardLp)

        val rvLoc = IntArray(2)
        val hostLoc = IntArray(2)
        scrollList.getLocationInWindow(rvLoc)
        mountHost.getLocationInWindow(hostLoc)

        if (mountedInsideSubHost) {
            mountHost.addView(
                clipHost,
                ViewGroup.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.MATCH_PARENT
                )
            )
        } else {
            val hostLp = FrameLayout.LayoutParams(
                scrollList.width.coerceAtLeast(1),
                scrollList.height.coerceAtLeast(1),
                Gravity.TOP or Gravity.START
            ).apply {
                leftMargin = 0
                topMargin = 0
            }
            clipHost.translationX = (rvLoc[0] - hostLoc[0]).toFloat()
            clipHost.translationY = (rvLoc[1] - hostLoc[1]).toFloat()
            mountHost.addView(clipHost, hostLp)
        }

        var loggedGeometry = false
        var spacerResizePosted = false
        var lastAppliedHostW = -1
        var lastAppliedHostH = -1

        fun syncCardPosition() {
            if (!clipHost.isAttachedToWindow) return
            if (!currentHomeTabIsMe) {
                if (clipHost.visibility != View.GONE) clipHost.visibility = View.GONE
                return
            }
            if (!scrollList.isAttachedToWindow || !scrollList.isShown) {
                if (clipHost.visibility != View.GONE) clipHost.visibility = View.GONE
                return
            }
            val rvW = scrollList.width
            val rvH = scrollList.height
            if (rvW < screenW * 0.8f || rvH < screenH * 0.35f) {
                if (clipHost.visibility != View.GONE) clipHost.visibility = View.GONE
                return
            }

            // 同步 clipHost 与 scrollList 相对偏移（纯 translation，零 requestLayout() 抖动）
            scrollList.getLocationInWindow(rvLoc)
            mountHost.getLocationInWindow(hostLoc)
            val relLeft = rvLoc[0] - hostLoc[0]
            val relTop = rvLoc[1] - hostLoc[1]

            if (!mountedInsideSubHost) {
                if (relLeft < -60 || relLeft > 60) {
                    if (clipHost.visibility != View.GONE) clipHost.visibility = View.GONE
                    return
                }
                clipHost.translationX = relLeft.toFloat()
                clipHost.translationY = relTop.toFloat()
                if (rvW != lastAppliedHostW || rvH != lastAppliedHostH) {
                    lastAppliedHostW = rvW
                    lastAppliedHostH = rvH
                    clipHost.post {
                        if (!clipHost.isAttachedToWindow) return@post
                        val lp = clipHost.layoutParams as? FrameLayout.LayoutParams ?: return@post
                        if (lp.width != rvW || lp.height != rvH || lp.leftMargin != 0 || lp.topMargin != 0) {
                            lp.width = rvW
                            lp.height = rvH
                            lp.leftMargin = 0
                            lp.topMargin = 0
                            clipHost.layoutParams = lp
                        }
                    }
                }
            }

            val child0 = findPosZeroChild()
            val cardTop: Int = if (useSpacerExpansion) {
                if (child0 != null && child0.javaClass == View::class.java) {
                    val savedOrig = child0.getTag(SPACER_ORIG_H_TAG_KEY) as? Int
                    val origH = if (savedOrig != null) {
                        savedOrig
                    } else {
                        val h = (child0.layoutParams?.height?.takeIf { it > 0 } ?: child0.height).coerceIn(1, (200 * dp).toInt())
                        child0.setTag(SPACER_ORIG_H_TAG_KEY, h)
                        h
                    }
                    val targetH = origH + cardHeightPx + cardGapPx
                    val clp = child0.layoutParams
                    if (clp != null && clp.height != targetH && !spacerResizePosted) {
                        spacerResizePosted = true
                        child0.post {
                            spacerResizePosted = false
                            val p = child0.layoutParams
                            if (p != null && p.height != targetH) {
                                p.height = targetH
                                child0.layoutParams = p
                            }
                        }
                    }
                    (if (mountedInsideSubHost) relTop else 0) + child0.top + origH + topSpacerGapPx
                } else {
                    Int.MIN_VALUE
                }
            } else {
                if (child0 != null) {
                    (if (mountedInsideSubHost) relTop else 0) + child0.top - cardGapPx - cardHeightPx
                } else {
                    val off = estimateVerticalScrollOffset(scrollList, baseTopPad + slotTotalPx)
                    if (scrollList.childCount == 0 || off > slotTotalPx + baseTopPad + 80) {
                        Int.MIN_VALUE
                    } else {
                        (if (mountedInsideSubHost) relTop else 0) + baseTopPad - off
                    }
                }
            }

            if (cardTop != Int.MIN_VALUE && cardTop + cardHeightPx > 0 && cardTop < rvH) {
                if (clipHost.visibility != View.VISIBLE) clipHost.visibility = View.VISIBLE
                if (card.visibility != View.VISIBLE) card.visibility = View.VISIBLE
                card.translationY = cardTop.toFloat()
            } else {
                if (card.visibility != View.GONE) card.visibility = View.GONE
            }

            if (!loggedGeometry && child0 != null) {
                loggedGeometry = true
                XposedBridge.log(
                    "$TAG synced white card geometry: mode=${if (useSpacerExpansion) "spacerExpand" else "padTop"}, " +
                        "host=${mountHost.javaClass.simpleName}, rel=($relLeft,$relTop) ${rvW}x$rvH, " +
                        "hInset=$hInset, child0=${child0.javaClass.simpleName}(top=${child0.top},h=${child0.layoutParams?.height}), cardTop=$cardTop"
                )
            }
        }

        val preDrawListener = ViewTreeObserver.OnPreDrawListener {
            syncCardPosition()
            true
        }
        scrollList.viewTreeObserver.addOnPreDrawListener(preDrawListener)
        scrollList.addOnLayoutChangeListener { _, _, _, _, _, _, _, _, _ -> syncCardPosition() }
        clipHost.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {}
            override fun onViewDetachedFromWindow(v: View) {
                runCatching {
                    if (scrollList.viewTreeObserver.isAlive) {
                        scrollList.viewTreeObserver.removeOnPreDrawListener(preDrawListener)
                    }
                }
            }
        })
        syncCardPosition()
        scrollList.post { syncCardPosition() }

        refreshCardAsync(act, card)
        XposedBridge.log(
            "$TAG mounted native white card on ${mountHost.javaClass.simpleName} " +
                "(mode=${if (useSpacerExpansion) "spacerExpand" else "padTop"}, rv=${scrollList.javaClass.simpleName}, parent=${scrollList.parent?.javaClass?.simpleName})"
        )
    }

    /** 向上寻找紧邻 SwipeRefreshLayout 外层的安全覆盖宿主（严格排除 ScrollView/NestedScrollView/CardView/SwipeRefresh 单子容器，彻底杜绝 IllegalStateException！） */
    private fun findSafeOverlayHost(scrollList: ViewGroup, fallbackContentRoot: ViewGroup): ViewGroup {
        var cur = scrollList.parent
        var hops = 0
        while (cur is ViewGroup && cur !== fallbackContentRoot && hops < 5) {
            val name = cur.javaClass.name
            val isForbiddenSingleChild = cur is ScrollView ||
                cur is HorizontalScrollView ||
                name.contains("ScrollView", ignoreCase = true) ||
                name.contains("SwipeRefresh", ignoreCase = true) ||
                name.contains("CardView", ignoreCase = true) ||
                name.contains("AdapterView", ignoreCase = true)
            val isSafe = !isForbiddenSingleChild && (
                cur.javaClass == FrameLayout::class.java ||
                    name.contains("CoordinatorLayout", ignoreCase = true)
                )
            if (isSafe && cur.width >= scrollList.width && cur.height >= scrollList.height) {
                return cur
            }
            cur = cur.parent
            hops++
        }
        return fallbackContentRoot
    }

    /** 在大白块上支持轻触直开页内报告、上下拖拽无感透传给底层 SwipeRefreshLayout/RecyclerView 丝滑滚动 */
    private fun installScrollThroughTouch(card: View, scrollList: ViewGroup, act: Activity, cl: ClassLoader) {
        val touchSlop = ViewConfiguration.get(act).scaledTouchSlop
        val touchTarget: ViewGroup = (scrollList.parent as? ViewGroup)
            ?.takeIf { it.javaClass.name.contains("SwipeRefresh", ignoreCase = true) }
            ?: scrollList
        var downRawX = 0f
        var downRawY = 0f
        var forwarding = false
        var isDispatching = false
        val rvLoc = IntArray(2)

        fun forwardToRv(ev: MotionEvent, actionOverride: Int? = null) {
            if (isDispatching) return
            isDispatching = true
            try {
                touchTarget.getLocationOnScreen(rvLoc)
                val copy = MotionEvent.obtain(ev)
                if (actionOverride != null) copy.action = actionOverride
                copy.setLocation(ev.rawX - rvLoc[0], ev.rawY - rvLoc[1])
                runCatching { touchTarget.dispatchTouchEvent(copy) }
                copy.recycle()
            } finally {
                isDispatching = false
            }
        }

        card.setOnTouchListener { v, ev ->
            when (ev.actionMasked) {
                MotionEvent.ACTION_DOWN -> {
                    downRawX = ev.rawX
                    downRawY = ev.rawY
                    forwarding = false
                    v.isPressed = true
                    v.animate().scaleX(0.985f).scaleY(0.985f).setDuration(90L).start()
                    true
                }
                MotionEvent.ACTION_MOVE -> {
                    val dy = abs(ev.rawY - downRawY)
                    val dx = abs(ev.rawX - downRawX)
                    if (!forwarding && (dy > touchSlop || dx > touchSlop * 1.5f)) {
                        forwarding = true
                        v.isPressed = false
                        v.animate().scaleX(1f).scaleY(1f).setDuration(110L).start()
                        // 补发起点 DOWN（eventTime 与 downTime 严格一致）再发当前 MOVE，让父级/列表顺畅接管手势
                        if (!isDispatching) {
                            isDispatching = true
                            try {
                                touchTarget.getLocationOnScreen(rvLoc)
                                val downEv = MotionEvent.obtain(
                                    ev.downTime, ev.downTime, MotionEvent.ACTION_DOWN,
                                    downRawX - rvLoc[0], downRawY - rvLoc[1], 0
                                )
                                runCatching { touchTarget.dispatchTouchEvent(downEv) }
                                downEv.recycle()
                            } finally {
                                isDispatching = false
                            }
                        }
                    }
                    if (forwarding) forwardToRv(ev)
                    true
                }
                MotionEvent.ACTION_UP -> {
                    v.isPressed = false
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    val wasForwarding = forwarding
                    forwarding = false
                    if (wasForwarding) {
                        forwardToRv(ev)
                    } else {
                        openFullInAppReportSheet(act, cl)
                    }
                    true
                }
                MotionEvent.ACTION_CANCEL -> {
                    v.isPressed = false
                    v.animate().scaleX(1f).scaleY(1f).setDuration(120L).start()
                    val wasForwarding = forwarding
                    forwarding = false
                    if (wasForwarding) {
                        forwardToRv(ev)
                    }
                    true
                }
                else -> false
            }
        }
    }

    private fun detectNativeCardHorizontalInset(scrollList: ViewGroup, screenW: Int, fallbackPx: Int): Int {
        val minValid = (8 * scrollList.resources.displayMetrics.density).toInt()
        val maxValid = (28 * scrollList.resources.displayMetrics.density).toInt()
        for (i in 0 until scrollList.childCount) {
            val ch = scrollList.getChildAt(i) ?: continue
            if (ch.width >= screenW * 0.7f && ch.left in minValid..maxValid) {
                return ch.left
            }
            if (ch is ViewGroup && ch.childCount > 0) {
                val inner = ch.getChildAt(0)
                val innerLeft = ch.left + ch.paddingLeft + (inner?.left ?: 0)
                if (inner != null && inner.width >= screenW * 0.7f && innerLeft in minValid..maxValid) {
                    return innerLeft
                }
            }
        }
        return fallbackPx
    }

    private fun scrollToTopReflect(scrollList: ViewGroup) {
        runCatching {
            val m = findMethodUpHierarchy(scrollList.javaClass, "scrollToPosition", Int::class.javaPrimitiveType!!)
            m?.invoke(scrollList, 0)
        }
    }

    private fun findMethodUpHierarchy(cls: Class<*>, name: String, vararg params: Class<*>): java.lang.reflect.Method? {
        var cur: Class<*>? = cls
        while (cur != null && cur != Any::class.java) {
            val m = runCatching { cur.getDeclaredMethod(name, *params) }.getOrNull()
            if (m != null) {
                m.isAccessible = true
                return m
            }
            cur = cur.superclass
        }
        return null
    }

    /** 计算滚动列表相对于顶部的精确像素偏移 */
    private fun estimateVerticalScrollOffset(list: ViewGroup, expectedFirstChildTop: Int): Int {
        // 1) 首选 RecyclerView.computeVerticalScrollOffset()（最稳，不依赖子项回收状态）
        val computed = runCatching {
            val m = View::class.java.getDeclaredMethod("computeVerticalScrollOffset")
            m.isAccessible = true
            (m.invoke(list) as? Int) ?: -1
        }.getOrDefault(-1)
        if (computed >= 0) return computed

        // 2) 兜底：根据首个可见子项的 top 推算
        val first = list.getChildAt(0) ?: return 0
        return (expectedFirstChildTop - first.top).coerceAtLeast(0)
    }

    private fun findVerticalCardLinearFeed(root: ViewGroup, screenW: Int): LinearLayout? {
        var best: LinearLayout? = null
        var bestScore = 0
        fun walk(v: View, inScroll: Boolean) {
            val scrollHere = inScroll ||
                v is ScrollView ||
                v.javaClass.name.contains("ScrollView", ignoreCase = true)
            if (v is LinearLayout && v.orientation == LinearLayout.VERTICAL && scrollHere && v.isShown) {
                var wideCards = 0
                for (i in 0 until v.childCount) {
                    val c = v.getChildAt(i)
                    if (c.isShown && c.width >= screenW * 0.78f && c.height >= 120) wideCards++
                }
                if (wideCards >= 3 && wideCards > bestScore) {
                    bestScore = wideCards
                    best = v
                }
            }
            if (v is ViewGroup) {
                for (i in 0 until v.childCount) walk(v.getChildAt(i), scrollHere)
            }
        }
        walk(root, false)
        return best
    }

    private fun findPrimaryVerticalRecyclerView(root: ViewGroup, screenW: Int, screenH: Int): ViewGroup? {
        var best: ViewGroup? = null
        var bestArea = 0L
        fun walk(v: View) {
            if (v !is ViewGroup || !v.isShown) return
            val clsName = v.javaClass.name
            val isRv = clsName.contains("RecyclerView", ignoreCase = true)
            if (isRv && v.width >= screenW * 0.85f && v.height >= screenH * 0.42f && v.childCount >= 2) {
                // 确认是纵向列表（子项大多接近屏宽，排除横向卡片条）
                var wideChildren = 0
                for (i in 0 until v.childCount) {
                    val ch = v.getChildAt(i)
                    if (ch.width >= screenW * 0.72f) wideChildren++
                }
                if (wideChildren >= 2) {
                    val area = v.width.toLong() * v.height.toLong()
                    if (area > bestArea) {
                        bestArea = area
                        best = v
                    }
                }
            }
            for (i in 0 until v.childCount) walk(v.getChildAt(i))
        }
        walk(root)
        return best
    }

    private data class NativeCardStyle(
        val surfaceColor: Int,
        val cornerRadiusPx: Float,
        val horizontalMarginPx: Int,
        val verticalGapPx: Int
    )

    private val ONE_UI_CURVE = PathInterpolator(0.22f, 0.25f, 0f, 1f)

    /**
     * 实时采样同屏相邻原生三星健康卡片的真实底色、圆角与纵向间距，确保「全身体检」大白块与相邻原生卡 100% 同色、同弧度、同间距！
     * 兜底使用经 SESL 实包验证的 One UI 标准色值（浅色 `#FFFCFCFF` / 深色 `#FF17171A`，26dp 圆角，零多余边框与阴影）。
     */
    private fun inspectNativeCardStyle(listView: ViewGroup, act: Activity): NativeCardStyle {
        val dp = act.resources.displayMetrics.density
        val isDark = isNightMode(act)
        var surfaceColor = if (isDark) Color.rgb(23, 23, 26) else Color.rgb(252, 252, 255)
        var cornerRadiusPx = 26f * dp
        var verticalGapPx = (12 * dp).toInt()
        val horizontalMarginPx = (12 * dp).toInt()

        runCatching {
            // 1) 测量相邻原生卡片的实际纵向间隔
            val cardTops = ArrayList<Pair<Int, Int>>()
            for (i in 0 until listView.childCount) {
                val ch = listView.getChildAt(i) ?: continue
                if (ch.javaClass == View::class.java || ch.height < (60 * dp).toInt()) continue
                cardTops.add(ch.top to ch.bottom)
            }
            if (cardTops.size >= 2) {
                val gap = cardTops[1].first - cardTops[0].second
                if (gap in (6 * dp).toInt()..(24 * dp).toInt()) {
                    verticalGapPx = gap
                }
            }

            // 2) 递归探测首个原生卡片容器的真实填充底色与圆角（支持拆解 RippleDrawable / LayerDrawable / DrawableWrapper）
            fun extractFromDrawable(d: android.graphics.drawable.Drawable?, depth: Int): Boolean {
                if (d == null || depth > 4) return false
                when (d) {
                    is GradientDrawable -> {
                        val col = runCatching { d.color?.defaultColor }.getOrNull()
                        if (col != null && Color.alpha(col) >= 220) {
                            val lum = (Color.red(col) + Color.green(col) + Color.blue(col)) / 3
                            val plausible = if (isDark) lum in 12..56 else lum >= 238
                            if (plausible) {
                                surfaceColor = col
                                val r = runCatching { d.cornerRadius }.getOrDefault(0f)
                                if (r in (14f * dp)..(36f * dp)) cornerRadiusPx = r
                                return true
                            }
                        }
                    }
                    is ColorDrawable -> {
                        if (Color.alpha(d.color) >= 220) {
                            val lum = (Color.red(d.color) + Color.green(d.color) + Color.blue(d.color)) / 3
                            if ((isDark && lum in 12..56) || (!isDark && lum >= 238)) {
                                surfaceColor = d.color
                                return true
                            }
                        }
                    }
                    is android.graphics.drawable.DrawableWrapper -> {
                        if (extractFromDrawable(d.drawable, depth + 1)) return true
                    }
                    is android.graphics.drawable.LayerDrawable -> {
                        for (idx in 0 until min(d.numberOfLayers, 4)) {
                            if (extractFromDrawable(d.getDrawable(idx), depth + 1)) return true
                        }
                    }
                }
                return false
            }

            fun probeBg(v: View, depth: Int): Boolean {
                if (depth > 4) return false
                if (extractFromDrawable(v.background, 0)) return true
                if (v is ViewGroup) {
                    for (j in 0 until min(v.childCount, 6)) {
                        if (probeBg(v.getChildAt(j), depth + 1)) return true
                    }
                }
                return false
            }

            for (i in 0 until listView.childCount) {
                val ch = listView.getChildAt(i) ?: continue
                if (ch.javaClass == View::class.java || ch.height < (60 * dp).toInt()) continue
                if (probeBg(ch, 0)) break
            }
        }

        return NativeCardStyle(surfaceColor, cornerRadiusPx, horizontalMarginPx, verticalGapPx)
    }

    private fun phoneScoreTier(score: Int, isDark: Boolean): Pair<String, Int> = when {
        // 1:1 对齐三星健康「能量得分」官方色板：优秀蓝 / 良好绿 / 一般暖琥珀 / 注意珊瑚橙
        score >= 85 -> "优秀" to (if (isDark) Color.rgb(96, 165, 250) else Color.rgb(43, 127, 255))
        score >= 75 -> "良好" to (if (isDark) Color.rgb(74, 222, 128) else Color.rgb(29, 185, 120))
        score >= 60 -> "一般" to (if (isDark) Color.rgb(251, 191, 36) else Color.rgb(229, 152, 0))
        score >= 0 -> "注意" to (if (isDark) Color.rgb(251, 146, 60) else Color.rgb(234, 88, 12))
        else -> "待测量" to (if (isDark) Color.rgb(153, 153, 158) else Color.rgb(122, 125, 132))
    }

    /** 1:1 复刻手机端三星健康能量得分卡左侧的灰色实心小圆 + 白色实心升/降三角 */
    private class ScoreDeltaArrowView(
        ctx: Context,
        private val isUp: Boolean,
        private val isDark: Boolean
    ) : View(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.rgb(107, 112, 123) else Color.rgb(123, 126, 133)
        }
        private val arrowPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            style = Paint.Style.FILL
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val cx = w * 0.5f
            val cy = h * 0.5f
            val r = min(w, h) * 0.5f
            canvas.drawCircle(cx, cy, r, bgPaint)
            path.reset()
            val triW = r * 0.92f
            val triH = r * 0.72f
            if (isUp) {
                path.moveTo(cx, cy - triH * 0.55f)
                path.lineTo(cx - triW * 0.5f, cy + triH * 0.45f)
                path.lineTo(cx + triW * 0.5f, cy + triH * 0.45f)
            } else {
                path.moveTo(cx, cy + triH * 0.55f)
                path.lineTo(cx - triW * 0.5f, cy - triH * 0.45f)
                path.lineTo(cx + triW * 0.5f, cy - triH * 0.45f)
            }
            path.close()
            canvas.drawPath(path, arrowPaint)
        }
    }

    private fun buildSamsungNativeHomeCard(
        act: Activity,
        cl: ClassLoader,
        style: NativeCardStyle
    ): LinearLayout {
        val dp = act.resources.displayMetrics.density
        val isDark = isNightMode(act)
        val textPrimary = if (isDark) Color.rgb(250, 250, 255) else Color.rgb(24, 26, 30)
        val textSecondary = if (isDark) Color.rgb(153, 153, 158) else Color.rgb(122, 125, 132)
        val accentDefault = if (isDark) Color.rgb(251, 191, 36) else Color.rgb(229, 152, 0)
        val cardColor = style.surfaceColor

        val card = LinearLayout(act).apply {
            tag = CARD_TAG
            orientation = LinearLayout.VERTICAL
            minimumHeight = (168 * dp).toInt()
            val padH = (21 * dp).toInt()
            val padV = (19 * dp).toInt()
            setPadding(padH, padV, padH, padV)
            background = GradientDrawable().apply {
                cornerRadius = style.cornerRadiusPx
                setColor(cardColor)
            }
            elevation = 0f
            isClickable = true
            isFocusable = true
            setOnClickListener { openFullInAppReportSheet(act, cl) }
        }

        // 顶部行：标题「全身体检」+ 右侧时间与动态评级小圆点（无评分时隐藏）
        val topRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            )
        }
        topRow.addView(TextView(act).apply {
            text = "全身体检"
            textSize = 16.5f
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
            setTextColor(textPrimary)
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })
        topRow.addView(TextView(act).apply {
            tag = "wb_card_time"
            text = ""
            textSize = 11.5f
            setTextColor(textSecondary)
            setPadding(0, 0, (6 * dp).toInt(), 0)
        })
        topRow.addView(View(act).apply {
            tag = "wb_card_top_dot"
            background = GradientDrawable().apply {
                shape = GradientDrawable.OVAL
                setColor(accentDefault)
            }
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams((6 * dp).toInt(), (6 * dp).toInt())
        })
        card.addView(topRow)

        // 主体双列：左侧 46sp 超大粗体分数 + 评级词 & 较上次差值箭头；右侧固定 154dp 紧致 7 天无边框圆点轨道图
        val bodyRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                0,
                1f
            ).apply { topMargin = (14 * dp).toInt() }
        }

        val leftCol = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                0,
                ViewGroup.LayoutParams.WRAP_CONTENT,
                1f
            ).apply { rightMargin = (10 * dp).toInt() }
        }
        leftCol.addView(TextView(act).apply {
            tag = "wb_card_score"
            text = "--"
            textSize = 46f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            includeFontPadding = false
            isSingleLine = true
        })
        val tierDeltaRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (4 * dp).toInt(), 0, 0)
        }
        tierDeltaRow.addView(TextView(act).apply {
            tag = "wb_card_tier"
            text = "待测量"
            textSize = 15f
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            setTextColor(textSecondary)
            includeFontPadding = false
        })
        tierDeltaRow.addView(LinearLayout(act).apply {
            tag = "wb_card_delta_wrap"
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            visibility = View.GONE
            setPadding((8 * dp).toInt(), 0, 0, 0)
        })
        leftCol.addView(tierDeltaRow)
        bodyRow.addView(leftCol)

        bodyRow.addView(PhoneSevenDayDotChartView(act, isDark).apply {
            tag = "wb_card_7day_chart"
            layoutParams = LinearLayout.LayoutParams((154 * dp).toInt(), (84 * dp).toInt())
        })
        card.addView(bodyRow)

        return card
    }

    /** 将最近体检报告映射为以今天结尾的 7 天每日最高/最新分数列表 (dayOfMonth to scoreOrNull) */
    private fun buildLastSevenDaysScores(reports: List<RemoteReport>): List<Pair<Int, Int?>> {
        val dayKeyFmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
        val byDay = HashMap<String, Int>()
        for (r in reports) {
            if (r.score < 0 || r.timestamp <= 0L) continue
            val k = dayKeyFmt.format(Date(r.timestamp))
            if (!byDay.containsKey(k)) byDay[k] = r.score
        }
        val cal = java.util.Calendar.getInstance()
        val out = ArrayList<Pair<Int, Int?>>(7)
        for (offset in -6..0) {
            val c = (cal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, offset) }
            val k = dayKeyFmt.format(c.time)
            val dom = c.get(java.util.Calendar.DAY_OF_MONTH)
            out.add(dom to byDay[k])
        }
        return out
    }

    private fun refreshCardAsync(act: Activity, card: ViewGroup) {
        Thread {
            val reports = queryReportsFromCompanion(act)
            val latest = reports.firstOrNull()
            val sevenDays = buildLastSevenDaysScores(reports)
            Handler(Looper.getMainLooper()).post {
                if (act.isFinishing || act.isDestroyed) return@post
                val isDark = isNightMode(act)
                val dp = act.resources.displayMetrics.density
                val timeTv = card.findViewWithTag<TextView>("wb_card_time")
                val topDot = card.findViewWithTag<View>("wb_card_top_dot")
                val scoreTv = card.findViewWithTag<TextView>("wb_card_score")
                val tierTv = card.findViewWithTag<TextView>("wb_card_tier")
                val deltaWrap = card.findViewWithTag<LinearLayout>("wb_card_delta_wrap")
                val chartView = card.findViewWithTag<PhoneSevenDayDotChartView>("wb_card_7day_chart")

                chartView?.updateDays(sevenDays)
                deltaWrap?.removeAllViews()
                if (latest == null) {
                    timeTv?.text = ""
                    topDot?.visibility = View.GONE
                    deltaWrap?.visibility = View.GONE
                    scoreTv?.text = "--"
                    tierTv?.text = "待手表体检"
                    tierTv?.setTextColor(if (isDark) Color.rgb(153, 153, 158) else Color.rgb(132, 132, 135))
                    return@post
                }
                val fmt = SimpleDateFormat("M月d日 HH:mm", Locale.CHINA)
                timeTv?.text = if (latest.timestamp > 0L) fmt.format(Date(latest.timestamp)) else ""
                scoreTv?.text = if (latest.score >= 0) "${latest.score}" else "--"
                val (tierText, tierColor) = phoneScoreTier(latest.score, isDark)
                tierTv?.text = if (latest.score >= 0) tierText else "分析中"
                tierTv?.setTextColor(tierColor)
                if (latest.score >= 0) {
                    topDot?.visibility = View.VISIBLE
                    (topDot?.background as? GradientDrawable)?.setColor(tierColor)
                } else {
                    topDot?.visibility = View.GONE
                }
                val prev = reports.getOrNull(1)
                val delta = if (latest.score >= 0 && prev != null && prev.score >= 0) latest.score - prev.score else null
                if (delta != null && delta != 0 && deltaWrap != null) {
                    deltaWrap.visibility = View.VISIBLE
                    deltaWrap.addView(ScoreDeltaArrowView(act, delta > 0, isDark).apply {
                        layoutParams = LinearLayout.LayoutParams((15 * dp).toInt(), (15 * dp).toInt()).apply {
                            rightMargin = (4 * dp).toInt()
                        }
                    })
                    deltaWrap.addView(TextView(act).apply {
                        text = kotlin.math.abs(delta).toString()
                        textSize = 13.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(if (isDark) Color.rgb(153, 153, 158) else Color.rgb(123, 126, 133))
                        includeFontPadding = false
                    })
                } else {
                    deltaWrap?.visibility = View.GONE
                }
            }
        }.start()
    }

    // =========================================================================
    // 页内全屏 One UI 原版转场动画「图文图表全身体检报告」页（支持原位数据深链直达！）
    // =========================================================================

    private fun openFullInAppReportSheet(act: Activity, cl: ClassLoader) {
        if (activeReportDialogRef?.get()?.isShowing == true) {
            XposedBridge.log("$TAG report page already showing, skip duplicate recreate")
            return
        }
        XposedBridge.log("$TAG opening in-app illustrated report page")
        Thread {
            val reports = queryReportsFromCompanion(act)
            Handler(Looper.getMainLooper()).post {
                if (act.isFinishing || act.isDestroyed) return@post
                runCatching {
                    showOneUiReportPage(act, cl, reports, 0)
                }.onFailure { err ->
                    XposedBridge.log("$TAG showOneUiReportPage failed: $err")
                }
            }
        }.start()
    }

    private fun showOneUiReportPage(
        act: Activity,
        cl: ClassLoader,
        reports: List<RemoteReport>,
        index: Int
    ) {
        val dp = act.resources.displayMetrics.density
        val screenW = act.resources.displayMetrics.widthPixels.toFloat()
        val isDark = isNightMode(act)
        val pageBg = if (isDark) Color.rgb(1, 1, 2) else Color.rgb(242, 243, 245)
        val cardBg = if (isDark) Color.rgb(23, 23, 26) else Color.WHITE
        val subCardBg = if (isDark) Color.rgb(33, 35, 40) else Color.rgb(246, 247, 249)
        val boxStroke = if (isDark) Color.rgb(52, 54, 60) else Color.rgb(230, 232, 236)
        val textPrimary = if (isDark) Color.rgb(250, 250, 255) else Color.rgb(1, 1, 2)
        val textSecondary = if (isDark) Color.rgb(153, 153, 158) else Color.rgb(122, 125, 132)

        var dismissing = false
        val dismissedOnce = java.util.concurrent.atomic.AtomicBoolean(false)
        activeReportDialogRef?.get()?.let { old ->
            runCatching { if (old.isShowing) old.dismiss() }
        }
        val dialog = Dialog(act, android.R.style.Theme_DeviceDefault_NoActionBar)
        activeReportDialogRef = java.lang.ref.WeakReference(dialog)
        dialog.setOnDismissListener {
            if (activeReportDialogRef?.get() === dialog) activeReportDialogRef = null
        }
        dialog.requestWindowFeature(Window.FEATURE_NO_TITLE)
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
        }

        val outer = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setBackgroundColor(pageBg)
        }

        fun finishDismiss(onDone: (() -> Unit)?) {
            if (!dismissedOnce.compareAndSet(false, true)) return
            outer.animate().setListener(null)
            runCatching { if (dialog.isShowing) dialog.dismiss() }
            if (activeReportDialogRef?.get() === dialog) activeReportDialogRef = null
            onDone?.invoke()
        }

        fun dismissAnimated(onDone: (() -> Unit)? = null) {
            if (dismissing) return
            dismissing = true
            outer.animate()
                .translationX(screenW * 0.24f)
                .alpha(0f)
                .setDuration(200L)
                .setInterpolator(ONE_UI_CURVE)
                .setListener(object : AnimatorListenerAdapter() {
                    override fun onAnimationEnd(animation: Animator) {
                        finishDismiss(onDone)
                    }
                    override fun onAnimationCancel(animation: Animator) {
                        finishDismiss(onDone)
                    }
                })
                .start()
            // 兜底防卡死：若窗口动画被中断，320ms 后强制关闭透明 Dialog 避免吞噬全局触摸
            Handler(Looper.getMainLooper()).postDelayed({
                finishDismiss(onDone)
            }, 320L)
        }

        fun jumpToOriginalMetric(key: String, label: String) {
            dismissAnimated {
                val ok = PhoneVisualAssets.openPhoneMetricDeepLink(act, key, label)
                if (!ok) {
                    Toast.makeText(act, "未找到「$label」原位页面", Toast.LENGTH_SHORT).show()
                }
            }
        }

        // 拦截系统返回键播放丝滑右滑退场动画
        dialog.setOnKeyListener { _, keyCode, event ->
            if (keyCode == android.view.KeyEvent.KEYCODE_BACK && event.action == android.view.KeyEvent.ACTION_UP) {
                dismissAnimated()
                true
            } else {
                false
            }
        }

        // 1:1 复刻手机端三星健康「能量得分」顶栏（< 体检得分 + 右侧 ⋮ 菜单，独立翡翠薄荷主题色）
        val statusBarPad = getStatusBarHeight(act)
        val heroTopColor = if (isDark) Color.rgb(16, 40, 32) else Color.rgb(228, 249, 239)
        val heroMidColor = if (isDark) Color.rgb(14, 24, 21) else Color.rgb(242, 251, 247)
        val outlineStroke = if (isDark) Color.rgb(50, 54, 62) else Color.rgb(228, 231, 236)
        val mintAccent = if (isDark) Color.rgb(52, 211, 153) else Color.rgb(13, 148, 118)
        outer.setBackgroundColor(pageBg)

        val topBar = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setBackgroundColor(heroTopColor)
            setPadding((10 * dp).toInt(), statusBarPad + (8 * dp).toInt(), (10 * dp).toInt(), (6 * dp).toInt())
        }
        val backCircle = TextView(act).apply {
            text = "‹"
            textSize = 28f
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            includeFontPadding = false
            layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (42 * dp).toInt())
            setOnClickListener { dismissAnimated() }
        }
        topBar.addView(backCircle)

        topBar.addView(TextView(act).apply {
            text = "体检得分"
            textSize = 19.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            setPadding((4 * dp).toInt(), 0, (8 * dp).toInt(), 0)
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
        })

        // 右上角极简 ⋮ 更多菜单（导出明文库 / 切换报告）
        var currentIndex = index.coerceIn(0, (reports.size - 1).coerceAtLeast(0))
        lateinit var bindReportContent: (targetIdx: Int, slideDir: Int) -> Unit

        val moreBtn = TextView(act).apply {
            text = "⋮"
            textSize = 22f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams((40 * dp).toInt(), (40 * dp).toInt())
            setOnClickListener { anchor ->
                val pm = android.widget.PopupMenu(act, anchor)
                pm.menu.add(0, 1, 0, "导出全量明文库 (.db)")
                if (reports.size > 1) {
                    val nextIdx = (currentIndex + 1) % reports.size
                    pm.menu.add(0, 2, 1, "查看下一份报告 (${nextIdx + 1}/${reports.size})")
                }
                pm.setOnMenuItemClickListener { item ->
                    when (item.itemId) {
                        1 -> {
                            triggerDecryptInPlace(act, cl)
                            true
                        }
                        2 -> {
                            val nextIdx = (currentIndex + 1) % reports.size
                            bindReportContent(nextIdx, -1)
                            true
                        }
                        else -> false
                    }
                }
                pm.show()
            }
        }
        topBar.addView(moreBtn)
        outer.addView(topBar)

        val scrollContent = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(0, 0, 0, (32 * dp).toInt())
        }
        val scroll = ScrollView(act).apply {
            isFillViewport = true
            isSmoothScrollingEnabled = true
            descendantFocusability = ViewGroup.FOCUS_BLOCK_DESCENDANTS
            layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f)
            addView(scrollContent)
        }
        outer.addView(scroll)

        val dayFmt = SimpleDateFormat("yyyyMMdd", Locale.CHINA)
        val sameDayKeys = reports.mapNotNull { rep ->
            if (rep.timestamp > 0L) dayFmt.format(Date(rep.timestamp)) else null
        }.groupingBy { it }.eachCount()

        bindReportContent = { targetIdx, slideDir ->
            currentIndex = if (reports.isEmpty()) 0 else targetIdx.coerceIn(0, reports.lastIndex)
            scrollContent.animate().cancel()
            scrollContent.removeAllViews()

            if (reports.isEmpty()) {
                val emptyWrap = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((14 * dp).toInt(), (16 * dp).toInt(), (14 * dp).toInt(), 0)
                }
                val emptyCard = makeWhiteSectionCard(act, cardBg).apply {
                    gravity = Gravity.CENTER_HORIZONTAL
                }
                emptyCard.addView(buildNativeSamsungMascotView(act, -1, isDark, 78).apply {
                    layoutParams = LinearLayout.LayoutParams((78 * dp).toInt(), (78 * dp).toInt()).apply {
                        bottomMargin = (12 * dp).toInt()
                    }
                })
                emptyCard.addView(TextView(act).apply {
                    text = "暂无体检得分"
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(textPrimary)
                })
                emptyCard.addView(TextView(act).apply {
                    text = "在手表三星健康完成一次全身体检后，这里将同步显示你的得分、因素与 7 天趋势。"
                    textSize = 13.5f
                    setTextColor(textSecondary)
                    gravity = Gravity.CENTER
                    setPadding(0, (8 * dp).toInt(), 0, 0)
                })
                emptyWrap.addView(emptyCard)
                scrollContent.addView(emptyWrap)
            } else {
                val safeIdx = currentIndex
                val r = reports[safeIdx]
                val dims = PhoneVisualAssets.computeFiveDimensions(r.score, r.metrics)
                val sevenDays = buildLastSevenDaysScores(reports)
                val (tierWord, tierColor) = phoneScoreTier(r.score, isDark)
                val isToday = r.timestamp > 0L && android.text.format.DateUtils.isToday(r.timestamp)
                val hasMultiSameDay = r.timestamp > 0L && (sameDayKeys[dayFmt.format(Date(r.timestamp))] ?: 0) > 1
                val timeSuffix = if (hasMultiSameDay && r.timestamp > 0L) {
                    " · " + SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(r.timestamp))
                } else ""
                val dateLabel = if (isToday) {
                    "今天$timeSuffix"
                } else if (r.timestamp > 0L) {
                    SimpleDateFormat("M月d日", Locale.CHINA).format(Date(r.timestamp)) + timeSuffix
                } else {
                    "今天"
                }

                // 顶部柔和薄荷渐变 Hero 区域（1:1 对齐三星能量得分视觉结构）
                val heroBand = LinearLayout(act).apply {
                    orientation = LinearLayout.VERTICAL
                    setPadding((20 * dp).toInt(), (4 * dp).toInt(), (20 * dp).toInt(), (18 * dp).toInt())
                    background = GradientDrawable(
                        GradientDrawable.Orientation.TOP_BOTTOM,
                        intArrayOf(heroTopColor, heroMidColor, pageBg)
                    )
                }

                // 日期切换胶囊：< [ 今天 ] >（reports[0] 为最新，原位无缝切换绝不关闭 Dialog！）
                val dateRow = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (18 * dp).toInt() }
                }
                val canGoOlder = safeIdx < reports.lastIndex
                val canGoNewer = safeIdx > 0
                dateRow.addView(TextView(act).apply {
                    text = "‹"
                    textSize = 24f
                    setTextColor(if (canGoOlder) textPrimary else Color.argb(65, Color.red(textSecondary), Color.green(textSecondary), Color.blue(textSecondary)))
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (38 * dp).toInt())
                    if (canGoOlder) {
                        setOnClickListener { bindReportContent(safeIdx + 1, -1) }
                    }
                })
                dateRow.addView(TextView(act).apply {
                    text = dateLabel
                    textSize = 15f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(textPrimary)
                    gravity = Gravity.CENTER
                    setPadding((18 * dp).toInt(), (8 * dp).toInt(), (18 * dp).toInt(), (8 * dp).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 22f * dp
                        setColor(if (isDark) Color.argb(120, 44, 52, 50) else Color.argb(200, 224, 228, 232))
                    }
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                        leftMargin = (10 * dp).toInt()
                        rightMargin = (10 * dp).toInt()
                    }
                })
                dateRow.addView(TextView(act).apply {
                    text = "›"
                    textSize = 24f
                    setTextColor(if (canGoNewer) textPrimary else Color.argb(65, Color.red(textSecondary), Color.green(textSecondary), Color.blue(textSecondary)))
                    gravity = Gravity.CENTER
                    layoutParams = LinearLayout.LayoutParams((42 * dp).toInt(), (38 * dp).toInt())
                    if (canGoNewer) {
                        setOnClickListener { bindReportContent(safeIdx - 1, 1) }
                    }
                })
                heroBand.addView(dateRow)

                // 超大粗体得分 + 等级词 + 右侧三星官方能量得分毛绒公仔
                val scoreHeroRow = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { bottomMargin = (16 * dp).toInt() }
                }
                val scoreLeft = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.BOTTOM
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                }
                scoreLeft.addView(TextView(act).apply {
                    text = if (r.score >= 0) "${r.score}" else "--"
                    textSize = 54f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(textPrimary)
                    includeFontPadding = false
                })
                scoreLeft.addView(TextView(act).apply {
                    text = tierWord
                    textSize = 18f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(tierColor)
                    setPadding((10 * dp).toInt(), 0, 0, (10 * dp).toInt())
                })
                scoreHeroRow.addView(scoreLeft)
                scoreHeroRow.addView(buildNativeSamsungMascotView(act, r.score, isDark, 84).apply {
                    layoutParams = LinearLayout.LayoutParams((84 * dp).toInt(), (84 * dp).toInt())
                })
                heroBand.addView(scoreHeroRow)

                // 简洁标题 + 2~3 行摘要（严禁出现「AI」字样）
                val cleanSummary = r.watchSummary.ifBlank { r.fullReport }
                    .lineSequence()
                    .filterNot { it.trim().startsWith("REMINDER:", ignoreCase = true) }
                    .joinToString(" ")
                    .replace("**", "")
                    .replace(Regex("""AI\s*"""), "")
                    .trim()
                val headlineText = when {
                    r.score >= 85 -> "状态出色，继续保持"
                    r.score >= 75 -> "整体稳健，节奏良好"
                    r.score >= 60 -> "放轻松，多留出恢复时间"
                    r.score >= 0 -> "今天更适合放慢节奏休息"
                    else -> "完成测量后查看综合状态"
                }
                val bodySummary = if (cleanSummary.isNotBlank()) {
                    cleanSummary.take(120)
                } else {
                    "综合心率、睡眠恢复、体成分与日常活动指标生成的今日健康摘要，可结合下方因素了解细节。"
                }
                heroBand.addView(TextView(act).apply {
                    text = headlineText
                    textSize = 16.5f
                    typeface = Typeface.DEFAULT_BOLD
                    setTextColor(textPrimary)
                    setPadding(0, 0, 0, (6 * dp).toInt())
                })
                heroBand.addView(TextView(act).apply {
                    text = bodySummary
                    textSize = 14f
                    setTextColor(if (isDark) Color.rgb(208, 214, 212) else Color.rgb(74, 80, 86))
                    setLineSpacing(4f * dp, 1f)
                    setPadding(0, 0, 0, (16 * dp).toInt())
                })

                // 细分割线 + 「此健康分析有用吗？」三星原厂矢量大拇指图标（风格完全统一）
                heroBand.addView(View(act).apply {
                    setBackgroundColor(if (isDark) Color.argb(38, 255, 255, 255) else Color.argb(24, 0, 0, 0))
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (1 * dp).toInt().coerceAtLeast(1)
                    ).apply { bottomMargin = (12 * dp).toInt() }
                })
                val feedbackRow = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                }
                feedbackRow.addView(TextView(act).apply {
                    text = "此健康分析有用吗？"
                    textSize = 12.5f
                    setTextColor(textSecondary)
                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                })
                val thumbPill = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    gravity = Gravity.CENTER_VERTICAL
                    setPadding((6 * dp).toInt(), (4 * dp).toInt(), (6 * dp).toInt(), (4 * dp).toInt())
                    background = GradientDrawable().apply {
                        cornerRadius = 18f * dp
                        setColor(if (isDark) Color.argb(120, 48, 52, 56) else Color.rgb(235, 237, 239))
                    }
                }
                var feedbackChoice = 0
                val idleThumbTint = if (isDark) Color.rgb(184, 190, 198) else Color.rgb(88, 92, 100)
                val upResId = act.resources.getIdentifier("thumb_up", "drawable", act.packageName)
                val downResId = act.resources.getIdentifier("thumb_down", "drawable", act.packageName)
                val thumbUpView = ImageView(act).apply {
                    if (upResId != 0) setImageResource(upResId)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setColorFilter(idleThumbTint, PorterDuff.Mode.SRC_IN)
                    setPadding((7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams((34 * dp).toInt(), (28 * dp).toInt())
                }
                val thumbDownView = ImageView(act).apply {
                    if (downResId != 0) setImageResource(downResId)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    setColorFilter(idleThumbTint, PorterDuff.Mode.SRC_IN)
                    setPadding((7 * dp).toInt(), (4 * dp).toInt(), (7 * dp).toInt(), (4 * dp).toInt())
                    layoutParams = LinearLayout.LayoutParams((34 * dp).toInt(), (28 * dp).toInt())
                }
                fun syncThumbTints() {
                    thumbUpView.setColorFilter(if (feedbackChoice == 1) mintAccent else idleThumbTint, PorterDuff.Mode.SRC_IN)
                    thumbDownView.setColorFilter(if (feedbackChoice == -1) mintAccent else idleThumbTint, PorterDuff.Mode.SRC_IN)
                }
                thumbUpView.setOnClickListener {
                    feedbackChoice = if (feedbackChoice == 1) 0 else 1
                    syncThumbTints()
                    if (feedbackChoice == 1) Toast.makeText(act, "感谢反馈，已记录", Toast.LENGTH_SHORT).show()
                }
                thumbDownView.setOnClickListener {
                    feedbackChoice = if (feedbackChoice == -1) 0 else -1
                    syncThumbTints()
                    if (feedbackChoice == -1) Toast.makeText(act, "收到，将持续优化解读内容", Toast.LENGTH_SHORT).show()
                }
                thumbPill.addView(thumbUpView)
                thumbPill.addView(thumbDownView)
                feedbackRow.addView(thumbPill)
                heroBand.addView(feedbackRow)
                scrollContent.addView(heroBand)

            // 以下全部卡片区域水平留白 14dp，严格复刻能量得分白色 26dp 卡片流
            val cardsWrap = LinearLayout(act).apply {
                orientation = LinearLayout.VERTICAL
                setPadding((14 * dp).toInt(), 0, (14 * dp).toInt(), 0)
            }

            // 卡片 1：「体检得分因素 >」+ 2×2 描边圆角子卡 + 柔和状态胶囊
            val factorCard = makeWhiteSectionCard(act, cardBg)
            val factorHead = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, (12 * dp).toInt())
            }
            factorHead.addView(TextView(act).apply {
                text = "体检得分因素"
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            factorHead.addView(TextView(act).apply {
                text = "›"
                textSize = 20f
                setTextColor(textSecondary)
            })
            factorCard.addView(factorHead)

            fun factorPillStyle(sc: Int): Triple<String, Int, Int> = when {
                sc >= 85 -> Triple("优秀", if (isDark) Color.rgb(18, 56, 48) else Color.rgb(220, 252, 231), if (isDark) Color.rgb(94, 234, 212) else Color.rgb(13, 148, 136))
                sc >= 75 -> Triple("良好", if (isDark) Color.rgb(22, 54, 34) else Color.rgb(226, 248, 220), if (isDark) Color.rgb(134, 239, 172) else Color.rgb(28, 138, 62))
                sc >= 60 -> Triple("一般", if (isDark) Color.rgb(62, 48, 18) else Color.rgb(254, 243, 199), if (isDark) Color.rgb(253, 224, 71) else Color.rgb(180, 110, 8))
                else -> Triple("注意", if (isDark) Color.rgb(68, 32, 18) else Color.rgb(255, 237, 213), if (isDark) Color.rgb(253, 186, 116) else Color.rgb(194, 65, 12))
            }
            val factorItems = dims.take(4).ifEmpty {
                listOf(
                    PhoneVisualAssets.DimensionScore("心肺循环", r.score.coerceAtLeast(60), mintAccent),
                    PhoneVisualAssets.DimensionScore("睡眠恢复", r.score.coerceAtLeast(60), mintAccent),
                    PhoneVisualAssets.DimensionScore("代谢负荷", r.score.coerceAtLeast(60), mintAccent),
                    PhoneVisualAssets.DimensionScore("身体成分", r.score.coerceAtLeast(60), mintAccent)
                )
            }
            val factorLinkKeys = listOf("heart_rate", "sleep", "stress", "body_fat")
            for (rowIdx in 0..1) {
                val gRow = LinearLayout(act).apply {
                    orientation = LinearLayout.HORIZONTAL
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        ViewGroup.LayoutParams.WRAP_CONTENT
                    ).apply { if (rowIdx == 0) bottomMargin = (10 * dp).toInt() }
                }
                for (colIdx in 0..1) {
                    val idx = rowIdx * 2 + colIdx
                    val d = factorItems.getOrNull(idx)
                    val cell = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding((14 * dp).toInt(), (13 * dp).toInt(), (12 * dp).toInt(), (13 * dp).toInt())
                        background = GradientDrawable().apply {
                            cornerRadius = 16f * dp
                            setColor(cardBg)
                            setStroke((1 * dp).toInt().coerceAtLeast(1), outlineStroke)
                        }
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f).apply {
                            if (colIdx == 0) rightMargin = (10 * dp).toInt()
                        }
                        if (d != null) {
                            val linkKey = factorLinkKeys.getOrElse(idx) { "heart_rate" }
                            setOnClickListener { jumpToOriginalMetric(linkKey, d.name) }
                        }
                    }
                    if (d != null) {
                        val (pillTxt, pillBg, pillFg) = factorPillStyle(d.score)
                        cell.addView(TextView(act).apply {
                            text = d.name
                            textSize = 14f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(textPrimary)
                            maxLines = 1
                            setPadding(0, 0, 0, (18 * dp).toInt())
                        })
                        cell.addView(TextView(act).apply {
                            text = pillTxt
                            textSize = 12f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(pillFg)
                            setPadding((9 * dp).toInt(), (3 * dp).toInt(), (9 * dp).toInt(), (3 * dp).toInt())
                            background = GradientDrawable().apply {
                                cornerRadius = 8f * dp
                                setColor(pillBg)
                            }
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.WRAP_CONTENT,
                                ViewGroup.LayoutParams.WRAP_CONTENT
                            )
                        })
                    }
                    gRow.addView(cell)
                }
                factorCard.addView(gRow)
            }
            cardsWrap.addView(factorCard)

            // 卡片 2：近期体检趋势卡片（1:1 复刻图 3：浅灰圆角竖条 + 平滑紫蓝曲线 + 平均值与较上次差值 + 右上角最大值与底部时间轴）
            if (r.metrics.isNotEmpty()) {
                cardsWrap.addView(TextView(act).apply {
                    text = "关于近期体检趋势的更多信息"
                    textSize = 13f
                    setTextColor(textSecondary)
                    setPadding((6 * dp).toInt(), (4 * dp).toInt(), 0, (6 * dp).toInt())
                })
                val detailCard = makeWhiteSectionCard(act, cardBg)
                val chronological = reports.reversed()
                val shortFmt = SimpleDateFormat("M/d", Locale.CHINA)
                val timeFmtShort = SimpleDateFormat("HH:mm", Locale.CHINA)
                val trendSeriesMeta = r.metrics.firstOrNull { it.key == "trend_series_json" }?.value.orEmpty()
                    val visibleMetrics = r.metrics.filter { it.status != "meta" && it.key != "trend_series_json" }
                visibleMetrics.forEachIndexed { mIdx, m ->
                    val isUnmeasured = m.status == "unmeasured" || m.value == "当前未测"
                    val hasLink = PhoneVisualAssets.phoneDeepLinkForMetric(m.key, m.label) != null
                    val band = if (isUnmeasured) null else PhoneVisualAssets.computeRangeBand(m.key, m.label, m.value, m.status)
                    val valTxt = if (isUnmeasured) "当前未测" else if (m.unit.isNotBlank()) "${m.value} ${m.unit}" else m.value

                    // 收集该指标的历史数值点（由旧到新，最多最近 10 次）
                    val historyPts = ArrayList<Pair<String, Float>>()
                    for (hr in chronological) {
                        val match = hr.metrics.firstOrNull {
                            (m.key.isNotBlank() && it.key == m.key) || it.label == m.label
                        } ?: continue
                        if (match.status == "unmeasured" || match.value == "当前未测") continue
                        val num = Regex("""-?\d+(?:\.\d+)?""").find(match.value)?.value?.toFloatOrNull() ?: continue
                        val lbl = if (hr.timestamp > 0L) {
                            if (android.text.format.DateUtils.isToday(hr.timestamp)) timeFmtShort.format(Date(hr.timestamp))
                            else shortFmt.format(Date(hr.timestamp))
                        } else ""
                        historyPts.add(lbl to num)
                    }
                    val trimmedHistory = if (historyPts.size > 10) historyPts.takeLast(10) else historyPts
                    val hasHistory = trimmedHistory.size >= 2
                    val fmtNum: (Float) -> String = { v ->
                        if (kotlin.math.abs(v - kotlin.math.round(v)) < 0.05f) kotlin.math.round(v).toInt().toString()
                        else String.format(Locale.CHINA, "%.1f", v)
                    }

                    val sec = LinearLayout(act).apply {
                        orientation = LinearLayout.VERTICAL
                        setPadding(0, if (mIdx == 0) 0 else (14 * dp).toInt(), 0, if (mIdx == visibleMetrics.lastIndex) 0 else (14 * dp).toInt())
                        if (hasLink) setOnClickListener { jumpToOriginalMetric(m.key, m.label) }
                    }
                    val hRow = LinearLayout(act).apply {
                        orientation = LinearLayout.HORIZONTAL
                        gravity = Gravity.CENTER_VERTICAL
                    }
                    hRow.addView(TextView(act).apply {
                        text = m.label
                        textSize = 15.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textPrimary)
                        layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                    })
                    hRow.addView(TextView(act).apply {
                        text = "i"
                        textSize = 11.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textSecondary)
                        gravity = Gravity.CENTER
                        background = GradientDrawable().apply {
                            shape = GradientDrawable.OVAL
                            setStroke((1.1f * dp).toInt().coerceAtLeast(1), textSecondary)
                        }
                        layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
                        setOnClickListener {
                            val hint = when {
                                hasHistory -> "${m.label} · 共 ${trimmedHistory.size} 次记录对比"
                                band != null -> "${m.label} · ${band.statusLabel}"
                                else -> "${m.label}：来自本次同步记录"
                            }
                            Toast.makeText(act, hint, Toast.LENGTH_SHORT).show()
                        }
                    })
                    sec.addView(hRow)
                    val subtitleText = when {
                        isUnmeasured -> "当前未测"
                        m.value.isBlank() || m.value == "--" -> "没有数据"
                        hasHistory -> {
                            val avg = trimmedHistory.map { it.second }.average().toFloat()
                            val lastVal = trimmedHistory.last().second
                            val prevVal = trimmedHistory[trimmedHistory.lastIndex - 1].second
                            val diff = lastVal - prevVal
                            val diffSign = if (diff >= 0f) "+" else ""
                            "平均：${fmtNum(avg)} ${m.unit} · 本次 $valTxt（较上次 ${diffSign}${fmtNum(diff)}）"
                        }
                        else -> "本次：$valTxt" + (band?.let { " · ${it.statusLabel}" } ?: "")
                    }
                    sec.addView(TextView(act).apply {
                        text = subtitleText
                        textSize = 13f
                        setTextColor(textSecondary)
                        setPadding(0, (3 * dp).toInt(), 0, if (hasHistory || band != null) (8 * dp).toInt() else 0)
                    })
                    if (hasHistory) {
                        sec.addView(PhoneMetricHistoryChartView(act, trimmedHistory, isDark).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                (112 * dp).toInt()
                            )
                        })
                    } else if (band != null) {
                        sec.addView(PhoneVisualAssets.MetricRangeBarView(act, band, mintAccent, isDark).apply {
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                (12 * dp).toInt()
                            )
                        })
                    }
                    detailCard.addView(sec)
                    if (mIdx < visibleMetrics.lastIndex) {
                        detailCard.addView(View(act).apply {
                            setBackgroundColor(outlineStroke)
                            layoutParams = LinearLayout.LayoutParams(
                                ViewGroup.LayoutParams.MATCH_PARENT,
                                (0.7f * dp).toInt().coerceAtLeast(1)
                            )
                        })
                    }
                }
                cardsWrap.addView(detailCard)
                if (trendSeriesMeta.isNotBlank()) {
                    runCatching {
                        val sObj = JSONObject(trendSeriesMeta)
                        fun parseSeries(key: String): List<Pair<String, Float>> {
                            val arr = sObj.optJSONArray(key) ?: return emptyList()
                            val list = ArrayList<Pair<String, Float>>(arr.length())
                            for (i in 0 until arr.length()) {
                                val o = arr.optJSONObject(i) ?: continue
                                list.add(o.optString("t") to o.optDouble("v", 0.0).toFloat())
                            }
                            return list
                        }
                        val hrPts = parseSeries("hr")
                        val stressPts = parseSeries("stress")
                        if (hrPts.size >= 2 || stressPts.size >= 2) {
                            val hCard = makeWhiteSectionCard(act, cardBg)
                            hCard.addView(TextView(act).apply {
                                text = "今日各时段趋势"
                                textSize = 16.5f
                                typeface = Typeface.DEFAULT_BOLD
                                setTextColor(textPrimary)
                                setPadding(0, 0, 0, (10 * dp).toInt())
                            })
                            if (hrPts.size >= 2) {
                                val avgHr = hrPts.map { it.second }.average().toInt()
                                val hrHead = LinearLayout(act).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                }
                                hrHead.addView(TextView(act).apply {
                                    text = "心率时段曲线"
                                    textSize = 15.5f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(textPrimary)
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                })
                                hrHead.addView(TextView(act).apply {
                                    text = "i"
                                    textSize = 11.5f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(textSecondary)
                                    gravity = Gravity.CENTER
                                    background = GradientDrawable().apply {
                                        shape = GradientDrawable.OVAL
                                        setStroke((1.1f * dp).toInt().coerceAtLeast(1), textSecondary)
                                    }
                                    layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
                                })
                                hCard.addView(hrHead)
                                hCard.addView(TextView(act).apply {
                                    text = "平均：$avgHr 次/分"
                                    textSize = 13f
                                    setTextColor(textSecondary)
                                    setPadding(0, (3 * dp).toInt(), 0, (6 * dp).toInt())
                                })
                                hCard.addView(PhoneMetricHistoryChartView(act, hrPts, isDark).apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        (118 * dp).toInt()
                                    ).apply { bottomMargin = if (stressPts.size >= 2) (14 * dp).toInt() else 0 }
                                })
                            }
                            if (stressPts.size >= 2) {
                                val avgSt = stressPts.map { it.second }.average().toInt()
                                val stHead = LinearLayout(act).apply {
                                    orientation = LinearLayout.HORIZONTAL
                                    gravity = Gravity.CENTER_VERTICAL
                                }
                                stHead.addView(TextView(act).apply {
                                    text = "压力时段曲线"
                                    textSize = 15.5f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(textPrimary)
                                    layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
                                })
                                stHead.addView(TextView(act).apply {
                                    text = "i"
                                    textSize = 11.5f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(textSecondary)
                                    gravity = Gravity.CENTER
                                    background = GradientDrawable().apply {
                                        shape = GradientDrawable.OVAL
                                        setStroke((1.1f * dp).toInt().coerceAtLeast(1), textSecondary)
                                    }
                                    layoutParams = LinearLayout.LayoutParams((20 * dp).toInt(), (20 * dp).toInt())
                                })
                                hCard.addView(stHead)
                                hCard.addView(TextView(act).apply {
                                    text = "平均：$avgSt 分"
                                    textSize = 13f
                                    setTextColor(textSecondary)
                                    setPadding(0, (3 * dp).toInt(), 0, (6 * dp).toInt())
                                })
                                hCard.addView(PhoneMetricHistoryChartView(act, stressPts, isDark).apply {
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.MATCH_PARENT,
                                        (118 * dp).toInt()
                                    )
                                })
                            }
                            cardsWrap.addView(hCard)
                        }
                    }
                }
            }

            // 卡片 3：「过去 7 天的体检得分 >」（1:1 复刻图 4：浅灰折线 + 彩色圆点 + 顶部数值 + 虚线均值线 + 右侧描边「平均值 XX」胶囊）
            val trendCard = makeWhiteSectionCard(act, cardBg)
            val trendHead = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER_VERTICAL
                setPadding(0, 0, 0, (10 * dp).toInt())
            }
            trendHead.addView(TextView(act).apply {
                text = "过去 7 天的体检得分"
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textPrimary)
                layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f)
            })
            trendHead.addView(TextView(act).apply {
                text = "›"
                textSize = 20f
                setTextColor(textSecondary)
            })
            trendCard.addView(trendHead)
            trendCard.addView(PhoneEnergySevenDayTrendView(act, sevenDays, isDark).apply {
                layoutParams = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, (142 * dp).toInt())
            })
            cardsWrap.addView(trendCard)

            // 卡片 4：干净的分段健康解读卡片（彻底移除「AI」字样）
            val reportText = r.fullReport.ifBlank { r.watchSummary }
            if (reportText.isNotBlank()) {
                val sections = parseReportSections(reportText)
                if (sections.isNotEmpty()) {
                    val readCard = makeWhiteSectionCard(act, cardBg)
                    readCard.addView(TextView(act).apply {
                        text = "健康解读"
                        textSize = 16.5f
                        typeface = Typeface.DEFAULT_BOLD
                        setTextColor(textPrimary)
                        setPadding(0, 0, 0, (10 * dp).toInt())
                    })
                    sections.forEachIndexed { sIdx, sec ->
                        readCard.addView(TextView(act).apply {
                            text = sec.title.replace(Regex("""AI\s*"""), "")
                            textSize = 14.5f
                            typeface = Typeface.DEFAULT_BOLD
                            setTextColor(mintAccent)
                            setPadding(0, if (sIdx == 0) 0 else (12 * dp).toInt(), 0, (4 * dp).toInt())
                        })
                        readCard.addView(TextView(act).apply {
                            val cleanBody = sec.body.replace(Regex("""AI\s*"""), "")
                            text = cleanBody
                            textSize = 13.8f
                            setTextColor(textPrimary)
                            setLineSpacing(5f * dp, 1f)
                            setOnLongClickListener {
                                val cm = act.getSystemService(Context.CLIPBOARD_SERVICE) as? android.content.ClipboardManager
                                cm?.setPrimaryClip(android.content.ClipData.newPlainText("健康解读", cleanBody))
                                Toast.makeText(act, "已复制该段解读", Toast.LENGTH_SHORT).show()
                                true
                            }
                        })
                        val cited = PhoneVisualAssets.matchCitedMetrics("${sec.title}\n${sec.body}", r.metrics)
                        if (cited.isNotEmpty()) {
                            val chipScroll = HorizontalScrollView(act).apply {
                                isHorizontalScrollBarEnabled = false
                                layoutParams = LinearLayout.LayoutParams(
                                    ViewGroup.LayoutParams.MATCH_PARENT,
                                    ViewGroup.LayoutParams.WRAP_CONTENT
                                ).apply { topMargin = (8 * dp).toInt() }
                            }
                            val chipRow = LinearLayout(act).apply { orientation = LinearLayout.HORIZONTAL }
                            for (cm in cited) {
                                val cVal = if (cm.unit.isNotBlank()) "${cm.value}${cm.unit}" else cm.value
                                chipRow.addView(TextView(act).apply {
                                    text = "${cm.label} $cVal ↗"
                                    textSize = 11.5f
                                    typeface = Typeface.DEFAULT_BOLD
                                    setTextColor(mintAccent)
                                    setPadding((10 * dp).toInt(), (5 * dp).toInt(), (10 * dp).toInt(), (5 * dp).toInt())
                                    layoutParams = LinearLayout.LayoutParams(
                                        ViewGroup.LayoutParams.WRAP_CONTENT,
                                        ViewGroup.LayoutParams.WRAP_CONTENT
                                    ).apply { rightMargin = (8 * dp).toInt() }
                                    background = GradientDrawable().apply {
                                        cornerRadius = 14f * dp
                                        setColor(if (isDark) Color.rgb(22, 48, 38) else Color.rgb(228, 248, 238))
                                    }
                                    setOnClickListener { jumpToOriginalMetric(cm.key, cm.label) }
                                })
                            }
                            chipScroll.addView(chipRow)
                            readCard.addView(chipScroll)
                        }
                    }
                    cardsWrap.addView(readCard)
                }
            }

            scrollContent.addView(cardsWrap)
            }

            // 底部三星原生风格「测量」胶囊按钮（1:1 对齐抗氧化/心率详情页），点击遥控手表开启体检
            val measureBtnWrap = LinearLayout(act).apply {
                orientation = LinearLayout.HORIZONTAL
                gravity = Gravity.CENTER
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    ViewGroup.LayoutParams.WRAP_CONTENT
                ).apply {
                    topMargin = (8 * dp).toInt()
                    bottomMargin = (26 * dp).toInt()
                }
            }
            val measureBtn = TextView(act).apply {
                text = "测量"
                textSize = 16.5f
                typeface = Typeface.DEFAULT_BOLD
                setTextColor(textPrimary)
                gravity = Gravity.CENTER
                includeFontPadding = false
                minWidth = (188 * dp).toInt()
                setPadding((32 * dp).toInt(), (13 * dp).toInt(), (32 * dp).toInt(), (13 * dp).toInt())
                background = GradientDrawable().apply {
                    shape = GradientDrawable.RECTANGLE
                    cornerRadius = 25f * dp
                    setColor(if (isDark) Color.rgb(42, 45, 50) else Color.rgb(233, 236, 239))
                }
                setOnClickListener {
                    showOneUiCheckupConfirmDialog(act, isDark)
                }
            }
            measureBtnWrap.addView(measureBtn)
            scrollContent.addView(measureBtnWrap)

            scroll.scrollTo(0, 0)
            if (slideDir != 0) {
                scrollContent.translationX = slideDir * 24f * dp
                scrollContent.alpha = 0.28f
                scrollContent.animate()
                    .translationX(0f)
                    .alpha(1f)
                    .setDuration(180L)
                    .setInterpolator(ONE_UI_CURVE)
                    .start()
            } else {
                scrollContent.translationX = 0f
                scrollContent.alpha = 1f
            }
        }

        bindReportContent(currentIndex, 0)

        dialog.setContentView(outer)
        dialog.show()
        dialog.window?.apply {
            setBackgroundDrawable(ColorDrawable(Color.TRANSPARENT))
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT)
            statusBarColor = heroTopColor
            navigationBarColor = pageBg
            if (!isDark && Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
                insetsController?.setSystemBarsAppearance(
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS,
                    android.view.WindowInsetsController.APPEARANCE_LIGHT_STATUS_BARS or
                        android.view.WindowInsetsController.APPEARANCE_LIGHT_NAVIGATION_BARS
                )
            }
        }

        // One UI 原生右滑入场转场动画（260ms SineInOut90）
        outer.translationX = screenW * 0.24f
        outer.alpha = 0f
        outer.animate()
            .translationX(0f)
            .alpha(1f)
            .setDuration(260L)
            .setInterpolator(ONE_UI_CURVE)
            .start()
    }

    private data class ReportSection(val title: String, val body: String, val iconKey: String)

    private fun parseReportSections(raw: String): List<ReportSection> {
        val clean = raw.replace("**", "").replace("### ", "").replace("## ", "").trim()
        val lines = clean.lines()
        val sections = ArrayList<ReportSection>()
        var curTitle = "深度健康解读"
        val curBody = StringBuilder()
        val headingRegex = Regex("""^(?:[1-6][.、)]\s*|【([^】]+)】)(.+)?$""")

        fun flush() {
            val txt = curBody.toString().trim()
            if (txt.isNotBlank()) {
                val iconKey = when {
                    curTitle.contains("心肺") || curTitle.contains("血管") -> "vascular_load"
                    curTitle.contains("抗氧化") || curTitle.contains("AGE") || curTitle.contains("体成分") -> "antioxidant"
                    curTitle.contains("睡眠") || curTitle.contains("恢复") || curTitle.contains("风险") -> "sleep"
                    curTitle.contains("行动") || curTitle.contains("建议") || curTitle.contains("运动") -> "steps"
                    else -> "checkup"
                }
                sections.add(ReportSection(curTitle, txt, iconKey))
            }
            curBody.clear()
        }

        for (line in lines) {
            val trimmed = line.trim()
            val m = headingRegex.matchEntire(trimmed)
            if (m != null && trimmed.length <= 34) {
                flush()
                curTitle = (m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { trimmed }).trim()
            } else if (trimmed.isNotEmpty()) {
                if (curBody.isNotEmpty()) curBody.append('\n')
                curBody.append(trimmed)
            }
        }
        flush()
        return if (sections.isEmpty()) listOf(ReportSection("深度健康解读", clean, "checkup")) else sections
    }

    private fun makeWhiteSectionCard(act: Activity, bgColor: Int): LinearLayout {
        val dp = act.resources.displayMetrics.density
        return LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (12 * dp).toInt() }
            val pad = (18 * dp).toInt()
            setPadding(pad, pad, pad, pad)
            background = GradientDrawable().apply {
                cornerRadius = 26 * dp
                setColor(bgColor)
            }
        }
    }

    private fun triggerDecryptInPlace(act: Activity, cl: ClassLoader) {
        Toast.makeText(act, "正在解密三星健康全量数据库...", Toast.LENGTH_SHORT).show()
        Thread {
            val res = SamsungHealthDbDecryptor.decryptAndExportAll(act.applicationContext, cl)
            Handler(Looper.getMainLooper()).post {
                if (!act.isFinishing && !act.isDestroyed) {
                    AlertDialog.Builder(act)
                        .setTitle(if (res.ok) "全量明文库导出成功" else "解密未完成")
                        .setMessage(res.message)
                        .setPositiveButton("确定", null)
                        .show()
                }
            }
        }.start()
    }

    private data class RemoteReport(
        val id: String,
        val timestamp: Long,
        val device: String,
        val model: String,
        val score: Int,
        val watchSummary: String,
        val fullReport: String,
        val metrics: List<PhoneVisualAssets.MetricDisplayInfo>
    )

    private fun queryReportsFromCompanion(ctx: Context): List<RemoteReport> {
        // 优先查询实时 ContentProvider（含全部历史报告），避免过期单条镜像遮蔽 7 天趋势图
        try {
            val bundle = ctx.contentResolver.call(PROVIDER_URI, "get_all", null, null)
            val raw = bundle?.getString("data")
            if (!raw.isNullOrBlank()) {
                val parsed = parseReportsJsonArray(raw)
                if (parsed.isNotEmpty()) return parsed
            }
        } catch (_: Throwable) {
        }
        val mirroredJson = PhoneHookPrefs.readReportsJsonHook()
        if (!mirroredJson.isNullOrBlank()) {
            val parsed = parseReportsJsonArray(mirroredJson)
            if (parsed.isNotEmpty()) return parsed
        }
        val cached = PhoneHookPrefs.readLatestReportHook() ?: return emptyList()
        val parsedMetrics = cached.metricsLine
            .split(" · ")
            .filter { it.isNotBlank() }
            .map { seg ->
                val idx = seg.indexOf(' ')
                val lbl = if (idx > 0) seg.substring(0, idx) else seg
                val value = if (idx > 0) seg.substring(idx + 1) else ""
                PhoneVisualAssets.MetricDisplayInfo(key = lbl, label = lbl, value = value)
            }
        return listOf(
            RemoteReport(
                id = cached.id,
                timestamp = cached.timestamp,
                device = cached.device,
                model = cached.model,
                score = cached.score,
                watchSummary = cached.watchSummary,
                fullReport = cached.fullReport,
                metrics = parsedMetrics
            )
        )
    }

    private fun parseReportsJsonArray(raw: String): List<RemoteReport> = runCatching {
        val arr = JSONArray(raw)
        val out = mutableListOf<RemoteReport>()
        for (i in 0 until arr.length()) {
            val o = arr.optJSONObject(i) ?: continue
            val mArr = o.optJSONArray("metrics") ?: JSONArray()
            val mList = mutableListOf<PhoneVisualAssets.MetricDisplayInfo>()
            for (j in 0 until mArr.length()) {
                val mo = mArr.optJSONObject(j) ?: continue
                val key = mo.optString("key")
                val lbl = mo.optString("label")
                val v = mo.optString("value")
                val unit = mo.optString("unit")
                val status = mo.optString("status", "normal")
                if (lbl.isNotBlank() && v.isNotBlank()) {
                    mList += PhoneVisualAssets.MetricDisplayInfo(
                        key = key.ifBlank { lbl },
                        label = lbl,
                        value = v,
                        unit = unit,
                        status = status
                    )
                }
            }
            out += RemoteReport(
                id = o.optString("id"),
                timestamp = o.optLong("timestamp", 0L),
                device = o.optString("device", "Galaxy Watch 7"),
                model = o.optString("model", ""),
                score = o.optInt("score", -1),
                watchSummary = o.optString("watchSummary", ""),
                fullReport = o.optString("fullReport", ""),
                metrics = mList
            )
        }
        out
    }.getOrDefault(emptyList())

    private fun isNightMode(ctx: Context): Boolean =
        (ctx.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

    private fun getStatusBarHeight(ctx: Context): Int {
        val id = ctx.resources.getIdentifier("status_bar_height", "dimen", "android")
        return if (id > 0) ctx.resources.getDimensionPixelSize(id) else (28 * ctx.resources.displayMetrics.density).toInt()
    }

    /** 复刻手机端三星健康活动页点状虚线引导摘要行（左标签 ········ 右粗值） */
    private fun buildDottedLeaderRow(
        ctx: Context,
        label: String,
        value: String,
        textPrimary: Int,
        textSecondary: Int,
        isDark: Boolean
    ): LinearLayout {
        val dp = ctx.resources.displayMetrics.density
        val row = LinearLayout(ctx).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(0, (5 * dp).toInt(), 0, (5 * dp).toInt())
        }
        row.addView(TextView(ctx).apply {
            text = label
            textSize = 13f
            setTextColor(textSecondary)
            maxLines = 1
        })
        row.addView(object : View(ctx) {
            private val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                color = if (isDark) Color.argb(72, 255, 255, 255) else Color.rgb(210, 214, 220)
            }
            override fun onDraw(canvas: Canvas) {
                val cy = height * 0.55f
                var x = 6f * dp
                while (x < width - 6f * dp) {
                    canvas.drawCircle(x, cy, 1.1f * dp, p)
                    x += 5.5f * dp
                }
            }
        }.apply {
            layoutParams = LinearLayout.LayoutParams(0, (14 * dp).toInt(), 1f)
        })
        row.addView(TextView(ctx).apply {
            text = value
            textSize = 13.5f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(textPrimary)
            maxLines = 1
        })
        return row
    }

    /** 1:1 复刻图 6 手机端三星健康能量得分卡右侧「7 天竖向胶囊轨道点阵图」（独立清透翠绿主题色，密度 1:1 对齐 38px轨/26px距） */
    private class PhoneSevenDayDotChartView(
        ctx: Context,
        private val isDark: Boolean
    ) : View(ctx) {
        private var days: List<Pair<Int, Int?>> = emptyList()
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.rgb(45, 48, 56) else Color.rgb(236, 238, 242)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val dayPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
        }
        private val rf = RectF()

        fun updateDays(list: List<Pair<Int, Int?>>) {
            days = list
            invalidate()
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dp = resources.displayMetrics.density
            val list = if (days.isNotEmpty()) days else {
                val cal = java.util.Calendar.getInstance()
                (-6..0).map { off ->
                    val c = (cal.clone() as java.util.Calendar).apply { add(java.util.Calendar.DAY_OF_YEAR, off) }
                    c.get(java.util.Calendar.DAY_OF_MONTH) to null
                }
            }
            val labelH = 20f * dp
            val trackTop = 2f * dp
            val trackBot = (h - labelH).coerceAtLeast(trackTop + 24f * dp)
            val trackW = 12.6f * dp
            val colW = w / list.size
            dayPaint.textSize = 11f * dp

            list.forEachIndexed { idx, (dom, sc) ->
                val cx = colW * (idx + 0.5f)
                rf.set(cx - trackW * 0.5f, trackTop, cx + trackW * 0.5f, trackBot)
                canvas.drawRoundRect(rf, trackW * 0.5f, trackW * 0.5f, trackPaint)

                if (sc != null) {
                    val frac = (sc.coerceIn(10, 100) / 100f)
                    val dotR = trackW * 0.5f
                    val cy = (trackBot - dotR) - (trackBot - trackTop - dotR * 2f) * frac
                    dotPaint.color = when {
                        sc >= 85 -> Color.rgb(43, 127, 255)   // 优秀蓝
                        sc >= 75 -> Color.rgb(30, 184, 122)   // 良好绿
                        sc >= 60 -> Color.rgb(244, 169, 0)    // 一般暖琥珀
                        else -> Color.rgb(242, 108, 54)       // 注意珊瑚橙
                    }
                    canvas.drawCircle(cx, cy, dotR, dotPaint)
                }
                val isToday = idx == list.lastIndex
                dayPaint.typeface = if (isToday) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                dayPaint.color = if (isToday) {
                    if (isDark) Color.rgb(242, 244, 248) else Color.rgb(28, 30, 34)
                } else {
                    if (isDark) Color.rgb(153, 153, 158) else Color.rgb(122, 126, 134)
                }
                canvas.drawText(dom.toString(), cx, h - 3f * dp, dayPaint)
            }
        }
    }

    /** 优先加载三星健康官方能量得分毛绒公仔 PNG (`vitality_level_character_*`)，缺省时兜底手绘 */
    private fun buildNativeSamsungMascotView(act: Activity, score: Int, isDark: Boolean, sizeDp: Int): View {
        val resName = when {
            score >= 85 -> "vitality_level_character_excellent"
            score >= 70 || score < 0 -> "vitality_level_character_good"
            score >= 55 -> "vitality_level_character_fair"
            else -> "vitality_level_character_need_attention"
        }
        val resId = act.resources.getIdentifier(resName, "drawable", act.packageName)
        val view: View = if (resId != 0) {
            ImageView(act).apply {
                setImageResource(resId)
                scaleType = ImageView.ScaleType.FIT_CENTER
            }
        } else {
            PhoneMintMascotView(act, score, isDark)
        }
        // 为体检得分公仔添加柔和漂浮 + 呼吸弹性动效，点击轻弹反馈，离屏自动停止防泄漏
        val animList = ArrayList<android.animation.Animator>()
        val dp = act.resources.displayMetrics.density
        view.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) {
                if (animList.isNotEmpty()) return
                val floatY = android.animation.ObjectAnimator.ofFloat(v, View.TRANSLATION_Y, -3.5f * dp, 3.5f * dp).apply {
                    duration = 1900L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                }
                val breatheX = android.animation.ObjectAnimator.ofFloat(v, View.SCALE_X, 0.97f, 1.03f).apply {
                    duration = 1600L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                }
                val breatheY = android.animation.ObjectAnimator.ofFloat(v, View.SCALE_Y, 1.03f, 0.97f).apply {
                    duration = 1600L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                }
                val sway = android.animation.ObjectAnimator.ofFloat(v, View.ROTATION, -2.5f, 2.5f).apply {
                    duration = 2400L
                    repeatMode = android.animation.ValueAnimator.REVERSE
                    repeatCount = android.animation.ValueAnimator.INFINITE
                    interpolator = android.view.animation.AccelerateDecelerateInterpolator()
                }
                animList += listOf(floatY, breatheX, breatheY, sway)
                animList.forEach { it.start() }
            }

            override fun onViewDetachedFromWindow(v: View) {
                animList.forEach { it.cancel() }
                animList.clear()
            }
        })
        view.setOnClickListener { v ->
            v.animate().scaleX(1.12f).scaleY(0.90f).setDuration(90L).withEndAction {
                v.animate().scaleX(1f).scaleY(1f).setDuration(180L).start()
            }.start()
        }
        return view
    }

    /** 柔和毛绒薄荷绿双球吉祥物（仅在宿主找不到原厂 PNG 时兜底） */
    private class PhoneMintMascotView(
        ctx: Context,
        private val score: Int,
        private val isDark: Boolean
    ) : View(ctx) {
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val facePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.rgb(18, 42, 34) else Color.rgb(28, 66, 52)
            strokeCap = Paint.Cap.ROUND
        }
        private val rf = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val cx = w * 0.5f
            val baseCol = when {
                score >= 85 -> Color.rgb(45, 212, 168)
                score >= 70 -> Color.rgb(52, 211, 153)
                score >= 0 -> Color.rgb(110, 224, 180)
                else -> Color.rgb(156, 174, 168)
            }
            val hiCol = Color.rgb(
                (Color.red(baseCol) + 46).coerceAtMost(255),
                (Color.green(baseCol) + 34).coerceAtMost(255),
                (Color.blue(baseCol) + 36).coerceAtMost(255)
            )
            val lowCol = Color.rgb(
                (Color.red(baseCol) - 24).coerceAtLeast(0),
                (Color.green(baseCol) - 38).coerceAtLeast(0),
                (Color.blue(baseCol) - 28).coerceAtLeast(0)
            )
            // 底部柔影
            fillPaint.shader = null
            fillPaint.color = Color.argb(if (isDark) 70 else 28, 12, 92, 68)
            rf.set(cx - w * 0.28f, h * 0.84f, cx + w * 0.28f, h * 0.94f)
            canvas.drawOval(rf, fillPaint)

            // 下身圆球
            fillPaint.shader = android.graphics.RadialGradient(
                cx - w * 0.08f, h * 0.58f, w * 0.42f,
                intArrayOf(hiCol, baseCol, lowCol),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            rf.set(cx - w * 0.34f, h * 0.40f, cx + w * 0.34f, h * 0.88f)
            canvas.drawRoundRect(rf, w * 0.28f, w * 0.24f, fillPaint)

            // 上头圆球
            fillPaint.shader = android.graphics.RadialGradient(
                cx - w * 0.08f, h * 0.28f, w * 0.36f,
                intArrayOf(hiCol, baseCol, lowCol),
                floatArrayOf(0f, 0.65f, 1f),
                Shader.TileMode.CLAMP
            )
            rf.set(cx - w * 0.30f, h * 0.14f, cx + w * 0.30f, h * 0.54f)
            canvas.drawRoundRect(rf, w * 0.26f, w * 0.22f, fillPaint)

            // 温柔腮红与豆豆眼
            fillPaint.shader = null
            fillPaint.color = Color.argb(85, 255, 255, 255)
            canvas.drawCircle(cx - w * 0.14f, h * 0.36f, w * 0.036f, fillPaint)
            canvas.drawCircle(cx + w * 0.14f, h * 0.36f, w * 0.036f, fillPaint)

            canvas.drawCircle(cx - w * 0.095f, h * 0.31f, w * 0.025f, facePaint)
            canvas.drawCircle(cx + w * 0.095f, h * 0.31f, w * 0.025f, facePaint)
            facePaint.style = Paint.Style.STROKE
            facePaint.strokeWidth = w * 0.024f
            rf.set(cx - w * 0.055f, h * 0.32f, cx + w * 0.055f, h * 0.39f)
            canvas.drawArc(rf, 18f, 144f, false, facePaint)
            facePaint.style = Paint.Style.FILL
        }
    }

    /** 1:1 复刻三星健康睡眠页图 3 历史趋势图：浅灰圆角竖条 + 平滑紫蓝曲线 + 右上角最大值 + 底部时间轴 */
    private class PhoneMetricHistoryChartView(
        ctx: Context,
        private val points: List<Pair<String, Float>>,
        private val isDark: Boolean
    ) : View(ctx) {
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (isDark) Color.rgb(67, 72, 84) else Color.rgb(208, 212, 220)
        }
        private val curvePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            color = Color.parseColor("#6B63E8")
        }
        private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (isDark) Color.rgb(54, 58, 66) else Color.rgb(228, 232, 238)
        }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.rgb(148, 154, 164) else Color.rgb(140, 146, 156)
        }
        private val rf = RectF()
        private val path = android.graphics.Path()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || points.size < 2) return
            val dp = resources.displayMetrics.density
            val topPad = 18f * dp
            val botPad = 20f * dp
            val sidePad = 14f * dp
            val chartH = (h - topPad - botPad).coerceAtLeast(36f * dp)
            val baseY = topPad + chartH

            val values = points.map { it.second }
            val rawMin = values.minOrNull() ?: 0f
            val rawMax = values.maxOrNull() ?: 1f
            val span = (rawMax - rawMin).coerceAtLeast(rawMax * 0.18f).coerceAtLeast(1f)
            val minV = (rawMin - span * 0.25f)
            val maxV = (rawMax + span * 0.18f)
            val range = (maxV - minV).coerceAtLeast(0.1f)

            axisPaint.strokeWidth = 0.8f * dp
            canvas.drawLine(sidePad, topPad, w - sidePad, topPad, axisPaint)
            canvas.drawLine(sidePad, baseY, w - sidePad, baseY, axisPaint)

            // 右对齐最大值标签
            labelPaint.textSize = 10.5f * dp
            labelPaint.textAlign = Paint.Align.RIGHT
            val maxTxt = if (kotlin.math.abs(rawMax - kotlin.math.round(rawMax)) < 0.05f) {
                kotlin.math.round(rawMax).toInt().toString()
            } else {
                String.format(Locale.CHINA, "%.1f", rawMax)
            }
            canvas.drawText(maxTxt, w - sidePad, topPad - 4f * dp, labelPaint)

            val n = points.size
            val availW = w - sidePad * 2f
            val stepX = if (n > 1) availW / n else availW
            val barW = 3.8f * dp

            val xs = FloatArray(n)
            val ys = FloatArray(n)
            for (i in 0 until n) {
                val cx = sidePad + stepX * (i + 0.5f)
                val v = points[i].second
                val frac = ((v - minV) / range).coerceIn(0.08f, 0.96f)
                val cy = baseY - chartH * frac
                xs[i] = cx
                ys[i] = cy

                // 浅灰圆角竖条（模拟三星健康图 3 区间柱体）
                val halfSpread = (chartH * 0.16f).coerceAtLeast(8f * dp)
                val barTop = (cy - halfSpread).coerceAtLeast(topPad + 2f * dp)
                val barBot = (cy + halfSpread).coerceAtMost(baseY - 2f * dp)
                rf.set(cx - barW * 0.5f, barTop, cx + barW * 0.5f, barBot)
                canvas.drawRoundRect(rf, barW * 0.5f, barW * 0.5f, barPaint)
            }

            // 平滑紫蓝三次贝塞尔趋势曲线
            path.reset()
            path.moveTo(xs[0], ys[0])
            for (i in 1 until n) {
                val prevX = xs[i - 1]
                val prevY = ys[i - 1]
                val curX = xs[i]
                val curY = ys[i]
                val midX = (prevX + curX) * 0.5f
                path.cubicTo(midX, prevY, midX, curY, curX, curY)
            }
            curvePaint.strokeWidth = UNIFORM_LINE_STROKE_DP * dp
            canvas.drawPath(path, curvePaint)

            // 底部 X 轴时间/日期标签（最多 4 个均匀刻度，1:1 复刻三星睡眠图：01:32 · 03:18 · 05:04 · 06:50）
            labelPaint.textSize = 10f * dp
            val indices = when {
                n <= 4 -> (0 until n).toList()
                else -> listOf(0, (n - 1) / 3, ((n - 1) * 2) / 3, n - 1).distinct()
            }
            for (idx in indices) {
                val txt = points[idx].first
                if (txt.isBlank()) continue
                labelPaint.textAlign = when (idx) {
                    0 -> Paint.Align.LEFT
                    n - 1 -> Paint.Align.RIGHT
                    else -> Paint.Align.CENTER
                }
                val lx = when (idx) {
                    0 -> sidePad
                    n - 1 -> w - sidePad
                    else -> xs[idx]
                }
                canvas.drawLine(xs[idx], baseY, xs[idx], baseY + 3f * dp, axisPaint)
                canvas.drawText(txt, lx, h - 4f * dp, labelPaint)
            }
        }
    }

    /** 1:1 复刻三星健康「抗氧化指数」底部弹窗（纯白圆角卡片 + 极简手表示意 + 底部双键取消|确定，无廉价 Toast） */
    private fun showOneUiCheckupConfirmDialog(act: Activity, isDark: Boolean) {
        val dp = act.resources.displayMetrics.density
        val dialog = android.app.Dialog(act)
        dialog.requestWindowFeature(android.view.Window.FEATURE_NO_TITLE)
        val cardBg = if (isDark) Color.rgb(32, 34, 38) else Color.WHITE
        val titleCol = if (isDark) Color.rgb(242, 244, 248) else Color.rgb(24, 26, 30)
        val bodyCol = if (isDark) Color.rgb(190, 196, 206) else Color.rgb(52, 56, 62)
        val dividerCol = if (isDark) Color.rgb(62, 66, 74) else Color.rgb(220, 224, 230)

        val outer = FrameLayout(act).apply {
            setPadding((12 * dp).toInt(), 0, (12 * dp).toInt(), (14 * dp).toInt())
        }
        val card = LinearLayout(act).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding((22 * dp).toInt(), (20 * dp).toInt(), (22 * dp).toInt(), (8 * dp).toInt())
            background = GradientDrawable().apply {
                shape = GradientDrawable.RECTANGLE
                cornerRadius = 26f * dp
                setColor(cardBg)
            }
        }

        card.addView(TextView(act).apply {
            text = "全身体检"
            textSize = 18f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(titleCol)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (14 * dp).toInt() }
        })

        val nativeWatchAnim: View? = runCatching {
            val rawId = act.resources.getIdentifier("antioxidant_measuring_help_dialog", "raw", act.packageName)
            val lottieCls = act.classLoader.loadClass("com.airbnb.lottie.LottieAnimationView")
            if (rawId != 0) {
                val lv = lottieCls.getConstructor(Context::class.java).newInstance(act) as View
                lottieCls.getMethod("setAnimation", Int::class.javaPrimitiveType!!).invoke(lv, rawId)
                lottieCls.getMethod("setRepeatCount", Int::class.javaPrimitiveType!!).invoke(lv, -1)
                lottieCls.getMethod("playAnimation").invoke(lv)
                lv
            } else null
        }.getOrNull()

        if (nativeWatchAnim != null) {
            card.addView(nativeWatchAnim.apply {
                layoutParams = LinearLayout.LayoutParams(
                    ViewGroup.LayoutParams.MATCH_PARENT,
                    (176 * dp).toInt()
                ).apply { bottomMargin = (14 * dp).toInt() }
            })
        } else {
            val fallbackId = act.resources.getIdentifier("about_skin_antioxidant", "drawable", act.packageName)
            if (fallbackId != 0) {
                card.addView(ImageView(act).apply {
                    setImageResource(fallbackId)
                    scaleType = ImageView.ScaleType.FIT_CENTER
                    layoutParams = LinearLayout.LayoutParams(
                        ViewGroup.LayoutParams.MATCH_PARENT,
                        (148 * dp).toInt()
                    ).apply { bottomMargin = (14 * dp).toInt() }
                })
            }
        }

        card.addView(TextView(act).apply {
            text = "请佩戴好手表并保持静止，手表将自动开始全身体检。"
            textSize = 14.5f
            setTextColor(bodyCol)
            gravity = Gravity.CENTER
            setLineSpacing(3f * dp, 1f)
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                ViewGroup.LayoutParams.WRAP_CONTENT
            ).apply { bottomMargin = (18 * dp).toInt() }
        })

        val btnRow = LinearLayout(act).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT,
                (48 * dp).toInt()
            )
        }
        btnRow.addView(TextView(act).apply {
            text = "取消"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(titleCol)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener { dialog.dismiss() }
        })
        btnRow.addView(View(act).apply {
            setBackgroundColor(dividerCol)
            layoutParams = LinearLayout.LayoutParams((1 * dp).toInt().coerceAtLeast(1), (18 * dp).toInt())
        })
        btnRow.addView(TextView(act).apply {
            text = "确定"
            textSize = 16f
            typeface = Typeface.DEFAULT_BOLD
            setTextColor(titleCol)
            gravity = Gravity.CENTER
            layoutParams = LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT, 1f)
            setOnClickListener {
                dialog.dismiss()
                Thread {
                    val cpRes = runCatching {
                        act.contentResolver.call(
                            PROVIDER_URI,
                            "remote_start_checkup",
                            null,
                            null
                        )
                    }.getOrNull()
                    XposedBridge.log("$TAG remote_start_checkup cpRes=$cpRes connected=${cpRes?.getBoolean("connected_now", false)}")
                    if (cpRes == null) {
                        runCatching {
                            val i = Intent("com.watchbetter.companion.ACTION_REMOTE_START_CHECKUP").apply {
                                `package` = PhoneHookPrefs.MODULE_PKG
                            }
                            act.sendBroadcast(i)
                        }
                    } else if (!cpRes.getBoolean("connected_now", false)) {
                        Handler(Looper.getMainLooper()).post {
                            runCatching {
                                android.widget.Toast.makeText(act, "手表蓝牙未连接，请点亮手表后重试", android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    }
                }.start()
            }
        })
        card.addView(btnRow)
        outer.addView(card, FrameLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT))
        dialog.setContentView(outer)
        dialog.window?.apply {
            setBackgroundDrawable(android.graphics.drawable.ColorDrawable(Color.TRANSPARENT))
            setGravity(Gravity.BOTTOM)
            setLayout(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
        }
        dialog.show()
    }

    /** 1:1 复刻图 4「过去 7 天的能量得分」折线图：浅灰折线 + 彩点 + 顶部粗分 + 虚线平均线 + 右侧描边「平均值 XX」胶囊 */
    private class PhoneEnergySevenDayTrendView(
        ctx: Context,
        private val days: List<Pair<Int, Int?>>,
        private val isDark: Boolean
    ) : View(ctx) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = if (isDark) Color.rgb(86, 92, 102) else Color.rgb(214, 218, 224)
        }
        private val avgLinePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (isDark) Color.rgb(88, 94, 104) else Color.rgb(210, 214, 220)
        }
        private val pillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (isDark) Color.rgb(78, 84, 92) else Color.rgb(218, 222, 228)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val rf = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || days.isEmpty()) return
            val dp = resources.displayMetrics.density
            val rightPillW = 68f * dp
            val chartW = (w - rightPillW - 6f * dp).coerceAtLeast(80f * dp)
            val topPad = 24f * dp
            val botPad = 26f * dp
            val chartH = (h - topPad - botPad).coerceAtLeast(36f * dp)

            val scored = days.mapNotNull { it.second }
            val avg = if (scored.isNotEmpty()) scored.average().toInt() else 0
            val minV = ((scored.minOrNull() ?: 50) - 10).coerceIn(0, 80)
            val maxV = ((scored.maxOrNull() ?: 90) + 10).coerceIn(minV + 20, 100)
            fun yFor(v: Int): Float = topPad + chartH * (1f - ((v - minV).toFloat() / (maxV - minV).coerceAtLeast(1)))

            // 虚线平均线 + 右侧描边胶囊「平均值 XX」
            if (scored.isNotEmpty()) {
                val ay = yFor(avg)
                avgLinePaint.strokeWidth = 1.1f * dp
                avgLinePaint.pathEffect = DashPathEffect(floatArrayOf(3f * dp, 5f * dp), 0f)
                canvas.drawLine(0f, ay, chartW + 2f * dp, ay, avgLinePaint)
                avgLinePaint.pathEffect = null

                val pillLeft = chartW + 6f * dp
                val pillH = 22f * dp
                rf.set(pillLeft, ay - pillH * 0.5f, w - 1f * dp, ay + pillH * 0.5f)
                pillPaint.strokeWidth = 1f * dp
                canvas.drawRoundRect(rf, 6f * dp, 6f * dp, pillPaint)
                txtPaint.textSize = 10.5f * dp
                txtPaint.typeface = Typeface.DEFAULT
                txtPaint.color = if (isDark) Color.rgb(174, 180, 188) else Color.rgb(112, 118, 126)
                canvas.drawText("平均值 $avg", rf.centerX(), ay + 3.8f * dp, txtPaint)
            }

            val colW = chartW / days.size
            val pts = ArrayList<Triple<Float, Float, Int>>()
            days.forEachIndexed { idx, (dom, sc) ->
                val cx = colW * (idx + 0.5f)
                if (sc != null) pts.add(Triple(cx, yFor(sc), sc))
                val isToday = idx == days.lastIndex
                txtPaint.textSize = 11.5f * dp
                txtPaint.typeface = if (isToday) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                txtPaint.color = if (isToday) {
                    if (isDark) Color.rgb(250, 250, 255) else Color.rgb(20, 24, 28)
                } else {
                    if (isDark) Color.rgb(142, 148, 156) else Color.rgb(118, 124, 132)
                }
                canvas.drawText(dom.toString(), cx, h - 4f * dp, txtPaint)
            }

            linePaint.strokeWidth = UNIFORM_LINE_STROKE_DP * dp
            for (i in 0 until pts.size - 1) {
                canvas.drawLine(pts[i].first, pts[i].second, pts[i + 1].first, pts[i + 1].second, linePaint)
            }
            for ((px, py, sc) in pts) {
                val c = when {
                    sc >= 85 -> Color.rgb(43, 127, 255)
                    sc >= 75 -> Color.rgb(30, 184, 122)
                    sc >= 60 -> Color.rgb(244, 169, 0)
                    else -> Color.rgb(242, 108, 54)
                }
                dotPaint.color = c
                canvas.drawCircle(px, py, 4.2f * dp, dotPaint)
                txtPaint.textSize = 13f * dp
                txtPaint.typeface = Typeface.DEFAULT_BOLD
                txtPaint.color = c
                canvas.drawText("$sc", px, py - 9f * dp, txtPaint)
            }
        }
    }

    /** 1:1 复刻手机端三星健康活动页三环心形同心仪表（绿/蓝/紫三层圆润心形环） */
    private class PhoneTripleRingHeartView(
        ctx: Context,
        private val outerFrac: Float,
        private val midFrac: Float,
        private val innerFrac: Float,
        private val isDark: Boolean
    ) : View(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        private val path = Path()
        private val pm = android.graphics.PathMeasure()
        private val seg = Path()

        private fun buildHeartPath(cx: Float, cy: Float, scale: Float): Path {
            val p = Path()
            p.moveTo(cx, cy - 12f * scale)
            p.cubicTo(cx + 10f * scale, cy - 28f * scale, cx + 36f * scale, cy - 18f * scale, cx + 34f * scale, cy + 4f * scale)
            p.cubicTo(cx + 32f * scale, cy + 20f * scale, cx + 14f * scale, cy + 30f * scale, cx, cy + 38f * scale)
            p.cubicTo(cx - 14f * scale, cy + 30f * scale, cx - 32f * scale, cy + 20f * scale, cx - 34f * scale, cy + 4f * scale)
            p.cubicTo(cx - 36f * scale, cy - 18f * scale, cx - 10f * scale, cy - 28f * scale, cx, cy - 12f * scale)
            return p
        }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dp = resources.displayMetrics.density
            val cx = w * 0.5f
            val cy = h * 0.46f
            val baseScale = min(w, h) / 88f
            val stroke = 7.2f * dp

            val rings = listOf(
                Triple(baseScale * 1.00f, outerFrac.coerceIn(0.1f, 0.99f), Color.rgb(92, 206, 20)),
                Triple(baseScale * 0.76f, midFrac.coerceIn(0.1f, 0.99f), Color.rgb(34, 174, 245)),
                Triple(baseScale * 0.52f, innerFrac.coerceIn(0.1f, 0.99f), Color.rgb(164, 78, 252))
            )
            bgPaint.strokeWidth = stroke
            fgPaint.strokeWidth = stroke

            for ((sc, frac, col) in rings) {
                val hp = buildHeartPath(cx, cy, sc)
                bgPaint.color = Color.argb(if (isDark) 48 else 40, Color.red(col), Color.green(col), Color.blue(col))
                canvas.drawPath(hp, bgPaint)
                pm.setPath(hp, false)
                seg.reset()
                pm.getSegment(0f, pm.length * frac, seg, true)
                fgPaint.color = col
                canvas.drawPath(seg, fgPaint)
            }
        }
    }

    /** 1:1 复刻手机端抗氧化页三段式彩色横条 + 顶部悬浮圆点徽章 */
    private class PhoneThreeZoneStatusBarView(
        ctx: Context,
        private val score: Int,
        private val isDark: Boolean
    ) : View(ctx) {
        private val segPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val whitePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val rf = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return
            val dp = resources.displayMetrics.density
            val barH = 12f * dp
            val barTop = h - barH - 6f * dp
            val gap = 4.5f * dp
            val segW = (w - gap * 2f) / 3f

            val colors = intArrayOf(
                Color.rgb(255, 118, 56),
                Color.rgb(250, 194, 26),
                Color.rgb(54, 166, 255)
            )
            for (i in 0..2) {
                val x0 = i * (segW + gap)
                segPaint.color = colors[i]
                rf.set(x0, barTop, x0 + segW, barTop + barH)
                canvas.drawRoundRect(rf, 4f * dp, 4f * dp, segPaint)
            }

            val frac = (score.coerceIn(5, 96) / 100f)
            val mx = (w * frac).coerceIn(12f * dp, w - 12f * dp)
            val badgeCol = when {
                score >= 75 -> colors[2]
                score >= 60 -> colors[1]
                else -> colors[0]
            }
            // 竖向白色指示条穿透横条
            rf.set(mx - 2.6f * dp, barTop - 2f * dp, mx + 2.6f * dp, barTop + barH + 2f * dp)
            canvas.drawRoundRect(rf, 2.6f * dp, 2.6f * dp, whitePaint)
            segPaint.color = badgeCol
            rf.set(mx - 1.5f * dp, barTop - 1f * dp, mx + 1.5f * dp, barTop + barH + 1f * dp)
            canvas.drawRoundRect(rf, 1.5f * dp, 1.5f * dp, segPaint)

            // 顶部圆形指标徽章
            val badgeCy = barTop - 13f * dp
            canvas.drawCircle(mx, badgeCy, 9.5f * dp, segPaint)
            canvas.drawCircle(mx, badgeCy, 3.5f * dp, whitePaint)
        }
    }

    /** 1:1 复刻手机端抗氧化页「过去 7 天点线趋势图」（右侧分档标签 + 底部红字今日日期） */
    private class PhoneSevenDayLineTrendView(
        ctx: Context,
        private val days: List<Pair<Int, Int?>>,
        private val isDark: Boolean
    ) : View(ctx) {
        private val linePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
            color = if (isDark) Color.rgb(72, 76, 86) else Color.rgb(220, 224, 230)
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val lblPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val zonePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.RIGHT }

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || days.isEmpty()) return
            val dp = resources.displayMetrics.density
            val rightLabelW = 36f * dp
            val chartW = (w - rightLabelW).coerceAtLeast(40f * dp)
            val topPad = 12f * dp
            val botPad = 24f * dp
            val chartH = (h - topPad - botPad).coerceAtLeast(24f * dp)

            // 右侧三档色标（充足 / 一般 / 偏低）
            zonePaint.textSize = 10.5f * dp
            zonePaint.typeface = Typeface.DEFAULT_BOLD
            zonePaint.color = Color.rgb(54, 166, 255)
            canvas.drawText("优秀", w - 2f * dp, topPad + 8f * dp, zonePaint)
            zonePaint.color = Color.rgb(218, 164, 24)
            canvas.drawText("一般", w - 2f * dp, topPad + chartH * 0.52f, zonePaint)
            zonePaint.color = Color.rgb(236, 102, 52)
            canvas.drawText("偏低", w - 2f * dp, topPad + chartH, zonePaint)

            val colW = chartW / days.size
            val pts = ArrayList<Triple<Float, Float, Int>>()
            days.forEachIndexed { idx, (dom, sc) ->
                val cx = colW * (idx + 0.5f)
                if (sc != null) {
                    val y = topPad + chartH * (1f - sc.coerceIn(10, 100) / 100f)
                    pts.add(Triple(cx, y, sc))
                }
                val isToday = idx == days.lastIndex
                lblPaint.textSize = 11f * dp
                lblPaint.typeface = if (isToday) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
                lblPaint.color = if (isToday) Color.rgb(201, 75, 61) else (if (isDark) Color.rgb(153, 153, 158) else Color.rgb(132, 132, 135))
                canvas.drawText(dom.toString(), cx, h - 4f * dp, lblPaint)
            }

            linePaint.strokeWidth = UNIFORM_LINE_STROKE_DP * dp
            for (i in 0 until pts.size - 1) {
                canvas.drawLine(pts[i].first, pts[i].second, pts[i + 1].first, pts[i + 1].second, linePaint)
            }
            for ((px, py, sc) in pts) {
                dotPaint.color = when {
                    sc >= 85 -> Color.rgb(43, 127, 255)
                    sc >= 75 -> Color.rgb(30, 184, 122)
                    sc >= 60 -> Color.rgb(244, 169, 0)
                    else -> Color.rgb(242, 108, 54)
                }
                canvas.drawCircle(px, py, 4.2f * dp, dotPaint)
            }
        }
    }

    /** 1:1 复刻手机端活动页竖向圆角胶囊柱状图（五维健康分布） */
    private class PhoneVerticalCapsuleChartView(
        ctx: Context,
        private val dims: List<PhoneVisualAssets.DimensionScore>,
        private val isDark: Boolean
    ) : View(ctx) {
        private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.rgb(64, 68, 76) else Color.rgb(220, 224, 230)
            style = Paint.Style.STROKE
        }
        private val barPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val txtPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { textAlign = Paint.Align.CENTER }
        private val rf = RectF()

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f || dims.isEmpty()) return
            val dp = resources.displayMetrics.density
            val topPad = 20f * dp
            val botPad = 24f * dp
            val baseY = h - botPad
            val chartH = (baseY - topPad).coerceAtLeast(30f * dp)

            axisPaint.strokeWidth = 1.2f * dp
            canvas.drawLine(4f * dp, baseY, w - 4f * dp, baseY, axisPaint)

            val colW = w / dims.size
            val barW = 10f * dp
            dims.forEachIndexed { idx, d ->
                val cx = colW * (idx + 0.5f)
                val barH = (chartH * (d.score.coerceIn(12, 100) / 100f)).coerceAtLeast(10f * dp)
                val topY = baseY - barH - 4f * dp
                barPaint.color = d.color
                rf.set(cx - barW * 0.5f, topY, cx + barW * 0.5f, baseY - 3f * dp)
                canvas.drawRoundRect(rf, barW * 0.5f, barW * 0.5f, barPaint)

                txtPaint.textSize = 11f * dp
                txtPaint.typeface = Typeface.DEFAULT_BOLD
                txtPaint.color = if (isDark) Color.rgb(240, 244, 248) else Color.rgb(34, 38, 44)
                canvas.drawText("${d.score}", cx, topY - 4f * dp, txtPaint)

                txtPaint.textSize = 10.5f * dp
                txtPaint.typeface = Typeface.DEFAULT
                txtPaint.color = if (isDark) Color.rgb(153, 153, 158) else Color.rgb(122, 125, 132)
                canvas.drawText(d.name.take(4), cx, h - 4f * dp, txtPaint)
            }
        }
    }

    /** One UI 风格翠绿评分圆环 */
    private class PhoneScoreRingView(ctx: Context, private val score: Int, private val isDark: Boolean) : View(ctx) {
        private val bgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = if (isDark) Color.argb(55, 18, 203, 122) else Color.argb(42, 18, 203, 122)
        }
        private val fgPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeCap = Paint.Cap.ROUND
        }
        private val numPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = if (isDark) Color.rgb(250, 250, 255) else Color.rgb(1, 1, 2)
            typeface = Typeface.DEFAULT_BOLD
        }
        private val unitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = if (isDark) Color.rgb(153, 153, 158) else Color.rgb(132, 132, 135)
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val dp = resources.displayMetrics.density
            val cx = width / 2f
            val cy = height / 2f
            val stroke = 7f * dp
            val r = min(width, height) / 2f - stroke
            bgPaint.strokeWidth = stroke
            canvas.drawCircle(cx, cy, r, bgPaint)

            rect.set(cx - r, cy - r, cx + r, cy + r)
            fgPaint.strokeWidth = stroke
            fgPaint.shader = LinearGradient(
                cx - r, cy, cx + r, cy,
                Color.rgb(0, 234, 213),
                PhoneVisualAssets.COLOR_CHECKUP_MINT,
                Shader.TileMode.CLAMP
            )
            val sweep = if (score >= 0) (score.coerceIn(0, 100) / 100f) * 360f else 280f
            canvas.drawArc(rect, -90f, sweep, false, fgPaint)

            numPaint.textSize = 23f * dp
            canvas.drawText(if (score >= 0) "$score" else "--", cx, cy + 5f * dp, numPaint)
            unitPaint.textSize = 10.5f * dp
            canvas.drawText("分", cx, cy + 19f * dp, unitPaint)
        }
    }

    private inline fun runHook(name: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (t: Throwable) {
        XposedBridge.log("$TAG hook $name failed: $t")
        false
    }
}
