package com.watchbetter.hook

import android.os.SystemClock
import android.view.View
import android.view.WindowManager
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * WatchBetter 系统级「彻底关闭充电动画与充电 AOD」Hook：
 * 作用域：`com.google.android.apps.wearable.systemui`（ClockworkSystemUI.apk）
 * 目标类：`com.google.android.clockwork.systemui.watchpower.WatchPowerUI`
 *
 * 开启 [WatchBetterPrefs.KEY_NO_CHARGING_ANIM_INTERACTIVE]（默认开启）后，**无论亮屏还是息屏**：
 * 1. 无条件拦截 `checkChargerConnectionVI` —— 不弹接电动画，也不触发 `requestForceAmbient(0)`；
 * 2. 无条件拦截 `setChargerAnimationView` / `setChargeStopAnimationView` / `setChargingStopBackground`；
 * 3. 无条件拦截 `checkAodCharging(true)` 与 `createAodChargingView` —— 彻底禁止 `Window{ChargingAod}`（KEYGUARD_DIALOG）弹出，仍放行 `checkAodCharging(false)` 清理；
 * 4. 无条件拦截 `checkUpdateAodInfo`（当 `mAodChargingView == null`）—— 杜绝息屏拉起充电 AOD 与满电保护 `goToSleep`；
 * 5. `checkDisconnectTA` / `onChargerAnimationEnd` 兜底清理残留动画层与状态位（绝不调用 `goToSleep` / `requestForceAmbient` 强制切入充电 AOD）。
 */
object ChargingAnimHook {

    private const val TAG = "WatchBetter/ChargingAnim"
    const val SYSTEMUI_PKG = "com.google.android.apps.wearable.systemui"
    private const val WATCH_POWER_UI_CLS = "com.google.android.clockwork.systemui.watchpower.WatchPowerUI"

    @Volatile private var cacheTs = 0L
    @Volatile private var cachedSuppress = true
    private val loggedMessages = java.util.concurrent.ConcurrentHashMap.newKeySet<String>()

    private fun shouldSuppressChargingUi(): Boolean {
        val now = SystemClock.uptimeMillis()
        if (now - cacheTs < 2500L) return cachedSuppress
        cacheTs = now
        cachedSuppress = WatchBetterPrefs.isEnabledHook(
            WatchBetterPrefs.KEY_NO_CHARGING_ANIM_INTERACTIVE,
            true
        )
        return cachedSuppress
    }

    private fun logThrottled(msg: String) {
        if (loggedMessages.add(msg)) {
            XposedBridge.log("$TAG $msg")
        }
    }

    private fun removeChargingViews(target: Any, fieldNames: List<String>) {
        val wm = runCatching {
            XposedHelpers.getObjectField(target, "mWindowManager") as? WindowManager
        }.getOrNull()
        for (fieldName in fieldNames) {
            runCatching {
                val v = XposedHelpers.getObjectField(target, fieldName) as? View
                if (v != null) {
                    wm?.removeView(v)
                    XposedHelpers.setObjectField(target, fieldName, null)
                }
            }
        }
    }

    fun handleSystemUi(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        val cls = XposedHelpers.findClassIfExists(WATCH_POWER_UI_CLS, cl)
        if (cls == null) {
            XposedBridge.log("$TAG WatchPowerUI not found in ${lpparam.packageName}")
            return
        }

        val armed = mutableListOf<String>()

        // 1) 无条件拦截接电动画与 requestForceAmbient(0)（亮屏 & 息屏均关闭）
        run {
            val hooks = XposedBridge.hookAllMethods(cls, "checkChargerConnectionVI", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (shouldSuppressChargingUi()) {
                        runCatching { XposedHelpers.setBooleanField(param.thisObject, "mIsChargerAnimationPlaying", false) }
                        runCatching { XposedHelpers.setObjectField(param.thisObject, "mChargerAnimationWindowLp", null) }
                        logThrottled("suppressed checkChargerConnectionVI (all states)")
                        param.result = null
                    }
                }
            })
            if (hooks.isNotEmpty()) armed += "checkChargerConnectionVI(${hooks.size})"
        }

        // 2) 无条件拦截接电/断电动画 View 与背景遮罩
        for (methodName in listOf(
            "setChargerAnimationView",
            "setChargeStopAnimationView",
            "setChargingStopBackground"
        )) {
            val hooks = XposedBridge.hookAllMethods(cls, methodName, object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (shouldSuppressChargingUi()) {
                        logThrottled("suppressed $methodName (all states)")
                        param.result = null
                    }
                }
            })
            if (hooks.isNotEmpty()) armed += "$methodName(${hooks.size})"
        }

        // 3) 断电兜底清理状态机（亮屏 & 息屏），避免 mIsChargerAnimationPlaying 卡死
        run {
            val hooks = XposedBridge.hookAllMethods(cls, "checkDisconnectTA", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    if (!shouldSuppressChargingUi()) return
                    val target = param.thisObject ?: return
                    removeChargingViews(
                        target,
                        listOf("mChargerNowBarAnimationView", "mChargerStopAnimationView", "mAodChargingStopBackground")
                    )
                    runCatching { XposedHelpers.setBooleanField(target, "mIsChargerAnimationPlaying", false) }
                    runCatching { XposedHelpers.setObjectField(target, "mChargerAnimationWindowLp", null) }
                    val aodView = runCatching { XposedHelpers.getObjectField(target, "mAodChargingView") }.getOrNull()
                    val ambientStatus = runCatching { XposedHelpers.getIntField(target, "mAmbientStatus") }.getOrDefault(3)
                    if (aodView != null || ambientStatus != 3) {
                        runCatching { XposedHelpers.callMethod(target, "checkAodCharging", false) }
                    }
                    logThrottled("reset charging state after checkDisconnectTA (wasAmbient=$ambientStatus)")
                }
            })
            if (hooks.isNotEmpty()) armed += "checkDisconnectTA(${hooks.size})"
        }

        // 4) 无条件拦截 checkUpdateAodInfo（当无 AOD 视图时），阻止息屏拉起充电 AOD 与满电保护 goToSleep
        run {
            val hooks = XposedBridge.hookAllMethods(cls, "checkUpdateAodInfo", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!shouldSuppressChargingUi()) return
                    val aodView = runCatching {
                        XposedHelpers.getObjectField(param.thisObject, "mAodChargingView")
                    }.getOrNull()
                    if (aodView == null) {
                        param.result = null
                    }
                }
            })
            if (hooks.isNotEmpty()) armed += "checkUpdateAodInfo(${hooks.size})"
        }

        // 5) 无条件拦截 checkAodCharging(true)（亮屏 & 息屏），仍放行 checkAodCharging(false) 正常收尾
        run {
            val hooks = XposedBridge.hookAllMethods(cls, "checkAodCharging", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val show = (param.args.getOrNull(0) as? Boolean) == true
                    if (show && shouldSuppressChargingUi()) {
                        val target = param.thisObject
                        if (target != null) {
                            runCatching { XposedHelpers.callMethod(target, "removeChargerAnimationView") }
                            runCatching { XposedHelpers.setObjectField(target, "mAodChargingView", null) }
                        }
                        logThrottled("suppressed checkAodCharging(true) (ChargingAod disabled)")
                        param.result = null
                    }
                }
            })
            if (hooks.isNotEmpty()) armed += "checkAodCharging(${hooks.size})"
        }

        // 6) 双保险：无条件阻止 createAodChargingView 添加 Window{ChargingAod} KEYGUARD_DIALOG
        run {
            val hooks = XposedBridge.hookAllMethods(cls, "createAodChargingView", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (shouldSuppressChargingUi()) {
                        runCatching { XposedHelpers.setObjectField(param.thisObject, "mAodChargingView", null) }
                        logThrottled("suppressed createAodChargingView (all states)")
                        param.result = null
                    }
                }
            })
            if (hooks.isNotEmpty()) armed += "createAodChargingView(${hooks.size})"
        }

        // 7) 兜底清理 onChargerAnimationEnd（亮屏 & 息屏），绝不触发 goToSleep / requestForceAmbient(1)
        run {
            val hooks = XposedBridge.hookAllMethods(cls, "onChargerAnimationEnd", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!shouldSuppressChargingUi()) return
                    val target = param.thisObject ?: return
                    removeChargingViews(
                        target,
                        listOf("mChargerNowBarAnimationView", "mChargerStopAnimationView", "mAodChargingStopBackground")
                    )
                    runCatching { XposedHelpers.setBooleanField(target, "mIsChargerAnimationPlaying", false) }
                    runCatching { XposedHelpers.setObjectField(target, "mChargerAnimationWindowLp", null) }
                    val ambientStatus = runCatching { XposedHelpers.getIntField(target, "mAmbientStatus") }.getOrDefault(3)
                    if (ambientStatus != 3) {
                        runCatching { XposedHelpers.callMethod(target, "checkAodCharging", false) }
                    }
                    logThrottled("cleaned charging overlay in onChargerAnimationEnd (wasAmbient=$ambientStatus)")
                    param.result = null
                }
            })
            if (hooks.isNotEmpty()) armed += "onChargerAnimationEnd(${hooks.size})"
        }

        XposedBridge.log("$TAG armed on WatchPowerUI [ALL-STATES OFF] (${armed.size}): ${armed.joinToString(", ")}")
    }
}
