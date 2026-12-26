package com.watchbetter.hook

import android.app.Application
import android.content.BroadcastReceiver
import android.content.ContentResolver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.database.MatrixCursor
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import com.watchbetter.RegionProfile
import com.watchbetter.RegionSection
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.lang.reflect.Proxy
import java.util.concurrent.atomic.AtomicBoolean

/**
 * 三星健康监测器（com.samsung.android.shealthmonitor，适配 Galaxy Watch 7 / SHM 1.4.5.x）全链路解锁（已归入 WatchBetter）。
 */
object ShmUnlockHook {

    private const val TAG = "WatchBetter/SHM"
    const val TARGET_PACKAGE = "com.samsung.android.shealthmonitor"
    private const val WCS_COMPANION_AUTHORITY = "com.samsung.android.wcs.extension.provider.companion"
    const val ACTION_HEADLESS_ECG_START = "com.watchbetter.ACTION_SHM_HEADLESS_ECG_START"
    const val ACTION_HEADLESS_ECG_STOP = "com.watchbetter.ACTION_SHM_HEADLESS_ECG_STOP"
    const val ACTION_HEADLESS_ECG_UPDATE = "com.watchbetter.ACTION_SHM_HEADLESS_ECG_UPDATE"
    private const val PKG_SHEALTH = "com.samsung.android.wear.shealth"

    private val headlessRxRegistered = AtomicBoolean(false)
    @Volatile private var activeSemMgr: Any? = null
    @Volatile private var activeEcgProxy: Any? = null
    @Volatile private var ecgTimeoutRunnable: Runnable? = null
    private val mainHandler by lazy { Handler(Looper.getMainLooper()) }

    private val SECURITY_PROP_OVERRIDES = mapOf(
        "ro.boot.warranty_bit" to "0",
        "ro.boot.verifiedbootstate" to "green",
        "ro.boot.flash.locked" to "1",
        "ro.build.tags" to "release-keys"
    )

    fun handle(lpparam: LoadPackageParam) {
        if (lpparam.packageName != TARGET_PACKAGE) return
        if (!WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_SHM_UNLOCK, true)) {
            XposedBridge.log("$TAG disabled by user toggle")
            return
        }

        val cl = lpparam.classLoader
        val hooked = mutableListOf<String>()

        if (hookCompanionVendorQuery()) hooked += "vendorQuery"
        if (hookSystemProps(cl)) hooked += "props"
        if (hookBuildTags(cl)) hooked += "buildTags"
        if (hookCompanionFlowFallback(cl)) hooked += "cj"
        if (hookCscAndProfile(cl)) hooked += "vh1"
        if (hookCompanionAppInstalled(cl)) hooked += "wt/pk1"
        if (hookForcedUpdate(cl)) hooked += "a1"
        if (hookEcgOnboarding(cl)) hooked += "pw1"
        if (hookApneaOnboarding(cl)) hooked += "z9"
        if (hookBpExpiryAndLock(cl)) hooked += "ao0/util"
        if (hookHeadlessEcgBridge(cl)) hooked += "headlessEcg"

        XposedBridge.log("$TAG armed (${hooked.size} hooks): ${hooked.joinToString(", ")}")
    }

    private fun hookCompanionVendorQuery(): Boolean = runHook("ContentResolver.query") {
        XposedBridge.hookAllMethods(ContentResolver::class.java, "query", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val uri = param.args.firstOrNull() as? Uri ?: return
                if (uri.authority == WCS_COMPANION_AUTHORITY && uri.path?.contains("vendor", ignoreCase = true) == true) {
                    val cursor = MatrixCursor(arrayOf("key", "value"))
                    cursor.addRow(arrayOf("vendor", "samsung"))
                    param.result = cursor
                }
            }
        })
    }

    private fun hookSystemProps(cl: ClassLoader): Boolean {
        var count = 0
        for (clsName in listOf("android.os.SemSystemProperties", "android.os.SystemProperties")) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            runHook("$clsName.get") {
                XposedBridge.hookAllMethods(cls, "get", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull() as? String ?: return
                        val secOverride = SECURITY_PROP_OVERRIDES[key]
                        if (secOverride != null) {
                            param.result = secOverride
                            return
                        }
                        val profile = WatchBetterPrefs.getRegionProfileHook(RegionSection.SHM)
                        if (profile == RegionProfile.SYSTEM) return
                        when (key) {
                            "ro.csc.countryiso_code",
                            "gsm.operator.iso-country",
                            "gsm.sim.operator.iso-country" -> if (profile.iso.isNotBlank()) param.result = profile.iso
                            "ro.csc.sales_code",
                            "persist.omc.sales_code" -> if (profile.salesCode.isNotBlank()) param.result = profile.salesCode
                            "ro.csc.country_code" -> if (profile.countryName.isNotBlank()) param.result = profile.countryName
                        }
                    }
                })
                count++
            }
        }
        return count > 0
    }

    private fun hookBuildTags(cl: ClassLoader): Boolean = runHook("Build.TAGS") {
        val buildCls = XposedHelpers.findClass("android.os.Build", cl)
        XposedHelpers.setStaticObjectField(buildCls, "TAGS", "release-keys")
    }

    private fun hookCompanionFlowFallback(cl: ClassLoader): Boolean {
        val cls = XposedHelpers.findClassIfExists("cj", cl) ?: return false
        return runHook("cj.b") {
            XposedBridge.hookAllMethods(cls, "b", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.isEmpty() || param.args[0] != false) return
                    val switchId = try {
                        XposedHelpers.getIntField(param.thisObject, "e")
                    } catch (_: Throwable) {
                        return
                    }
                    if (switchId == 0 || switchId == 1 || switchId == 4) {
                        param.args[0] = true
                    }
                }
            })
        }
    }

    private fun hookCscAndProfile(cl: ClassLoader): Boolean {
        val cls = XposedHelpers.findClassIfExists("vh1", cl) ?: return false
        var ok = false
        for (method in listOf("w", "x", "A")) {
            if (hookZeroArgReturn(cls, method, true)) ok = true
        }
        return ok
    }

    private fun hookCompanionAppInstalled(cl: ClassLoader): Boolean {
        var ok = false
        val pk1Cls = XposedHelpers.findClassIfExists("pk1", cl)
        if (pk1Cls != null) {
            if (hookZeroArgReturn(pk1Cls, "k", true)) ok = true
            runHook("pk1.o") {
                XposedHelpers.findAndHookMethod(
                    pk1Cls, "o", Any::class.java, String::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            val key = param.args.getOrNull(1) as? String ?: return
                            if (key == "application_installed_in_mobile") {
                                param.result = true
                            }
                        }
                    }
                )
                ok = true
            }
        }
        val wtCls = XposedHelpers.findClassIfExists("wt", cl)
        if (wtCls != null) {
            if (hookZeroArgReturn(wtCls, "d", true)) ok = true
            runHook("wt.g") {
                XposedBridge.hookAllMethods(wtCls, "g", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        try {
                            val subject = XposedHelpers.getObjectField(param.thisObject, "a") ?: return
                            val current = XposedHelpers.callMethod(subject, "L")
                            if (current != true) {
                                XposedHelpers.callMethod(subject, "h", true)
                            }
                        } catch (_: Throwable) {
                        }
                    }
                })
                ok = true
            }
        }
        return ok
    }

    private fun hookForcedUpdate(cl: ClassLoader): Boolean {
        val cls = XposedHelpers.findClassIfExists("a1", cl) ?: return false
        return hookZeroArgReturn(cls, "d", false)
    }

    private fun hookEcgOnboarding(cl: ClassLoader): Boolean {
        var ok = false
        val pw1Cls = XposedHelpers.findClassIfExists("pw1", cl)
        if (pw1Cls != null) {
            if (hookZeroArgReturn(pw1Cls, "D", true)) ok = true
            runHook("pw1.G") {
                XposedHelpers.findAndHookMethod(pw1Cls, "G", object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val cur = param.result as? String
                        if (!cur.isNullOrEmpty()) return
                        param.result = resolveWatchWristPosition(cl)
                    }
                })
                ok = true
            }
            runHook("pw1.v") {
                XposedHelpers.findAndHookMethod(
                    pw1Cls, "v", Any::class.java, String::class.java,
                    object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            when (param.args.getOrNull(1) as? String) {
                                "shealth_monitor_ecg_terms_and_condition_is_complete",
                                "shealth_monitor_ecg_valid_profile" -> param.result = true
                                "shealth_monitor_ecg_wirst_position" -> {
                                    val cur = param.result as? String
                                    if (cur.isNullOrEmpty()) {
                                        param.result = resolveWatchWristPosition(cl)
                                    }
                                }
                            }
                        }
                    }
                )
                ok = true
            }
        }
        val b30Cls = XposedHelpers.findClassIfExists("b30", cl)
        val q20Cls = XposedHelpers.findClassIfExists("q20", cl)
        if (b30Cls != null && q20Cls != null) {
            runHook("b30.d") {
                val values = XposedHelpers.callStaticMethod(q20Cls, "values") as? Array<*>
                if (values != null && values.size > 3 && values[3] != null) {
                    XposedHelpers.findAndHookMethod(
                        b30Cls, "d",
                        XC_MethodReplacement.returnConstant(values[3])
                    )
                    ok = true
                }
            }
        }
        return ok
    }

    private fun hookApneaOnboarding(cl: ClassLoader): Boolean {
        val z9Cls = XposedHelpers.findClassIfExists("z9", cl) ?: return false
        val m7Cls = XposedHelpers.findClassIfExists("m7", cl) ?: return false
        return runHook("z9.n") {
            val values = XposedHelpers.callStaticMethod(m7Cls, "values") as? Array<*>
            if (values == null || values.size <= 3) return false
            val activated = values[3] ?: return false
            XposedHelpers.findAndHookMethod(z9Cls, "n", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val cur = param.result as? Enum<*>
                    if (cur == null || cur.ordinal == 0) {
                        param.result = activated
                    }
                }
            })
        }
    }

    private fun hookBpExpiryAndLock(cl: ClassLoader): Boolean {
        var ok = false
        val ao0Cls = XposedHelpers.findClassIfExists("ao0", cl)
        if (ao0Cls != null && hookZeroArgReturn(ao0Cls, "p", false)) ok = true
        val utilCls = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.util.a", cl)
        if (utilCls != null) {
            runHook("util.a.r") {
                XposedBridge.hookAllMethods(utilCls, "r", XC_MethodReplacement.returnConstant(false))
                ok = true
            }
        }
        return ok
    }

    /**
     * 无界面 ECG 采集桥：在三星健康一键体检弹窗动画期间，接收广播后直接在 SHM 进程内调用
     * `SemSensorManager` (sensor type 27) 采集并回传进度/节律结果，完成后自动注销传感器绝不漏电。
     */
    private fun hookHeadlessEcgBridge(cl: ClassLoader): Boolean = runHook("Application.onCreate(headlessEcg)") {
        XposedHelpers.findAndHookMethod(Application::class.java, "onCreate", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                val app = param.thisObject as? Application ?: return
                if (!headlessRxRegistered.compareAndSet(false, true)) return
                val rx = object : BroadcastReceiver() {
                    override fun onReceive(context: Context, intent: Intent) {
                        when (intent.action) {
                            ACTION_HEADLESS_ECG_START -> startHeadlessEcg(app.applicationContext, cl)
                            ACTION_HEADLESS_ECG_STOP -> stopHeadlessEcg("stopped")
                        }
                    }
                }
                val filter = IntentFilter().apply {
                    addAction(ACTION_HEADLESS_ECG_START)
                    addAction(ACTION_HEADLESS_ECG_STOP)
                }
                runCatching {
                    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                        app.registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
                    } else {
                        app.registerReceiver(rx, filter)
                    }
                }
            }
        })
    }

    private fun sendHeadlessEcgUpdate(ctx: Context, state: String, progress: Int, rhythm: String = "", bpm: Int = 0) {
        runCatching {
            ctx.sendBroadcast(
                Intent(ACTION_HEADLESS_ECG_UPDATE).apply {
                    `package` = PKG_SHEALTH
                    putExtra("state", state)
                    putExtra("progress", progress.coerceIn(0, 100))
                    if (rhythm.isNotBlank()) putExtra("rhythm", rhythm)
                    if (bpm > 0) putExtra("bpm", bpm)
                }
            )
        }
    }

    private fun stopHeadlessEcg(reason: String) {
        ecgTimeoutRunnable?.let { mainHandler.removeCallbacks(it) }
        ecgTimeoutRunnable = null
        val mgr = activeSemMgr
        val proxy = activeEcgProxy
        activeSemMgr = null
        activeEcgProxy = null
        if (mgr != null && proxy != null) {
            runCatching {
                val listenerCls = mgr.javaClass.classLoader?.loadClass("com.samsung.android.hardware.sensormanager.SemSensorListener")
                if (listenerCls != null) {
                    mgr.javaClass.getMethod("unregisterListener", listenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, 27)
                } else {
                    XposedHelpers.callMethod(mgr, "unregisterListener", proxy, 27)
                }
                XposedBridge.log("$TAG headless ECG unregistered ($reason)")
            }
        }
    }

    private fun mapEcgDiagnosis(raw: String?): String {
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

    private fun startHeadlessEcg(ctx: Context, cl: ClassLoader) {
        stopHeadlessEcg("restart")
        val mgrCls = XposedHelpers.findClassIfExists("com.samsung.android.hardware.sensormanager.SemSensorManager", cl)
        val listenerCls = XposedHelpers.findClassIfExists("com.samsung.android.hardware.sensormanager.SemSensorListener", cl)
        if (mgrCls == null || listenerCls == null) {
            sendHeadlessEcgUpdate(ctx, "error", 0, "传感器不可用")
            return
        }
        val mgr = runCatching { mgrCls.getConstructor(Context::class.java).newInstance(ctx) }.getOrNull() ?: run {
            sendHeadlessEcgUpdate(ctx, "error", 0, "传感器初始化失败")
            return
        }

        val startAt = System.currentTimeMillis()
        var contactStartMs = 0L
        var lastEmitMs = 0L
        var finished = false
        var sampleCount = 0

        val proxy = Proxy.newProxyInstance(cl, arrayOf(listenerCls)) { _, method, args ->
            if (finished) return@newProxyInstance null
            if (method.name == "onEventChanged") {
                val ev = args?.firstOrNull() ?: return@newProxyInstance null
                sampleCount++
                val leadOff = runCatching { XposedHelpers.callMethod(ev, "getLeadOff") as? Int }.getOrNull() ?: 1
                val diagObj = runCatching { XposedHelpers.callMethod(ev, "getDiagnosisResult") }.getOrNull()
                val diagText = mapEcgDiagnosis(diagObj?.toString())
                val now = System.currentTimeMillis()
                if (diagText.isNotBlank() && sampleCount >= 6) {
                    finished = true
                    stopHeadlessEcg("diagnosis")
                    sendHeadlessEcgUpdate(ctx, "done", 100, diagText, 0)
                    return@newProxyInstance null
                }
                if (leadOff == 0) {
                    if (contactStartMs == 0L) contactStartMs = now
                    val elapsed = now - contactStartMs
                    val prog = ((elapsed * 100L) / 15_000L).toInt().coerceIn(5, 98)
                    if (elapsed >= 15_000L) {
                        finished = true
                        stopHeadlessEcg("15s_ok")
                        sendHeadlessEcgUpdate(ctx, "done", 100, diagText.ifBlank { "窦性心律（波形平稳）" }, 0)
                    } else if (now - lastEmitMs >= 600L) {
                        lastEmitMs = now
                        sendHeadlessEcgUpdate(ctx, "measuring", prog, "", 0)
                    }
                } else {
                    contactStartMs = 0L
                    if (now - lastEmitMs >= 800L) {
                        lastEmitMs = now
                        sendHeadlessEcgUpdate(ctx, "waiting_contact", 0, "", 0)
                    }
                }
            }
            null
        }

        val rc = runCatching {
            mgrCls.getMethod("registerListener", listenerCls, Int::class.javaPrimitiveType!!).invoke(mgr, proxy, 27) as? Int
        }.getOrNull() ?: -3
        if (rc != 0) {
            XposedBridge.log("$TAG headless ECG registerListener(27) rc=$rc")
            sendHeadlessEcgUpdate(ctx, "error", 0, "权限受限(rc=$rc)")
            return
        }
        activeSemMgr = mgr
        activeEcgProxy = proxy
        sendHeadlessEcgUpdate(ctx, "waiting_contact", 0, "", 0)

        val timeout = Runnable {
            if (!finished) {
                finished = true
                stopHeadlessEcg("timeout")
                val elapsed = if (contactStartMs > 0L) System.currentTimeMillis() - contactStartMs else 0L
                if (elapsed >= 8_000L || (System.currentTimeMillis() - startAt >= 26_000L && sampleCount > 20)) {
                    sendHeadlessEcgUpdate(ctx, "done", 100, "心电波形已采集", 0)
                } else {
                    sendHeadlessEcgUpdate(ctx, "error", 0, "未检测到稳定按压")
                }
            }
        }
        ecgTimeoutRunnable = timeout
        mainHandler.postDelayed(timeout, 28_000L)
        XposedBridge.log("$TAG headless ECG started (sensor 27)")
    }

    private fun resolveWatchWristPosition(cl: ClassLoader): String {
        try {
            val b50Cls = XposedHelpers.findClassIfExists("b50", cl)
            if (b50Cls != null) {
                val pos = XposedHelpers.callStaticMethod(b50Cls, "a") as? String
                if (pos == "left" || pos == "right") return pos
            }
        } catch (_: Throwable) {
        }
        try {
            val fvCls = XposedHelpers.findClassIfExists("fv", cl)
            val appCtx = fvCls?.let { XposedHelpers.getStaticObjectField(it, "a") as? android.content.Context }
            if (appCtx != null) {
                val raw = Settings.Global.getInt(appCtx.contentResolver, "setting_watch_device_wrist_position", 0)
                return if (raw == 0) "left" else "right"
            }
        } catch (_: Throwable) {
        }
        return "left"
    }

    private fun hookZeroArgReturn(cls: Class<*>, methodName: String, value: Any): Boolean =
        runHook("${cls.simpleName}.$methodName") {
            XposedHelpers.findAndHookMethod(cls, methodName, XC_MethodReplacement.returnConstant(value))
        }

    private inline fun runHook(label: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (t: Throwable) {
        XposedBridge.log("$TAG hook $label failed: $t")
        false
    }
}
