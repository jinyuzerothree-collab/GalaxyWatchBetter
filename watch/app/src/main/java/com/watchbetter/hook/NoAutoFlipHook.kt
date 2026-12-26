package com.watchbetter.hook

import android.content.ContentResolver
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * WatchBetter 系统级「页面防自动返回表盘 / 防自动翻转」Hook：
 *
 * 1. [WatchBetterPrefs.KEY_NO_AUTO_RETURN_CLOCK]（默认开启）：
 *    - 拦截 system_server 因熄屏/超时/抬腕放下/Ambient 触发的自动返回表盘 (`startHomeOnDisplay` / `startHomeOnTaskDisplayArea`)，
 *      放行用户主动按 Home 键返回桌面；
 *    - 将 Wear OS / One UI Watch 的 `show_last_app` / `return_to_clock` / `go_to_clock` 超时覆写为最大值，停留当前页面不自动切回表盘。
 * 2. [WatchBetterPrefs.KEY_LOCK_SCREEN_ROTATION]（默认开启）：
 *    - 拦截 `DisplayRotation.rotationForOrientation` 与 `accelerometer_rotation`，彻底锁定当前方向，禁止页面随手腕姿态自动翻转/旋转。
 */
object NoAutoFlipHook {

    private const val TAG = "WatchBetter/NoAutoFlip"
    const val SYSUI_PKG = "com.samsung.android.wearable.sysui"
    const val SYSUI_PKG_ALT = "com.google.android.wearable.sysui"

    // 5s 异步内存缓存：绝不在 system_server / SysUI 主线程做同步 XSharedPreferences stat()/reload()
    @Volatile private var cacheTs = 0L
    @Volatile private var cachedNoAutoReturn = true
    @Volatile private var cachedLockRotation = true
    @Volatile private var cachedUltraSave = false
    private val refreshing = java.util.concurrent.atomic.AtomicBoolean(false)
    private val prefsExec = java.util.concurrent.Executors.newSingleThreadExecutor { r ->
        Thread(r, "WatchBetter-NoAutoFlipPrefs").apply { isDaemon = true }
    }

    private fun refreshCachedFlags() {
        val now = android.os.SystemClock.uptimeMillis()
        if (now - cacheTs < 5000L) return
        cacheTs = now
        if (refreshing.compareAndSet(false, true)) {
            prefsExec.execute {
                try {
                    cachedNoAutoReturn = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_NO_AUTO_RETURN_CLOCK, true)
                    cachedLockRotation = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_LOCK_SCREEN_ROTATION, true)
                    cachedUltraSave = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_ULTRA_POWER_SAVE_ACTIVE, false)
                } catch (_: Throwable) {
                } finally {
                    refreshing.set(false)
                }
            }
        }
    }

    private fun shouldBlockAutoReturn(): Boolean {
        refreshCachedFlags()
        // 极致省电开启期间放行回到纯黑省电表盘，避免后台高耗电 App/动画停留在前台耗电
        return cachedNoAutoReturn && !cachedUltraSave
    }

    private fun shouldLockRotation(): Boolean {
        refreshCachedFlags()
        return cachedLockRotation
    }

    private val AUTO_RETURN_REASONS = listOf(
        "sleep", "screenoff", "screen_off", "ambient", "returntoclock", "return_to_clock",
        "gotoclock", "go_to_clock", "lastapp", "last_app", "timeout", "dream", "palm", "idle",
        "wrist", "cover", "aod", "doze", "clockwork"
    )

    private val CLOCK_TIMEOUT_KEYS = setOf(
        "show_last_app",
        "show_last_app_time",
        "show_last_app_timeout",
        "return_to_clock",
        "return_to_clock_timeout",
        "go_to_clock",
        "go_to_clock_timeout",
        "last_app_timeout",
        "wear_last_app_timeout",
        "ambient_return_to_clock_timeout",
        "screen_auto_return_to_clock"
    )

    fun handleSystemServer(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        // 1) 禁止系统因熄屏 / 超时 / 环境模式自动跳回表盘（绝不拦截用户主动按 Home 键）
        for (clsName in listOf(
            "com.android.server.wm.RootWindowContainer",
            "com.android.server.wm.ActivityTaskManagerService"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            var count = 0
            for (methodName in listOf("startHomeOnDisplay", "startHomeOnTaskDisplayArea", "startHomeOnAllDisplays")) {
                val hooks = XposedBridge.hookAllMethods(cls, methodName, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!shouldBlockAutoReturn()) return
                        val reason = param.args.firstOrNull { it is String } as? String ?: return
                        val lower = reason.lowercase()
                        if (isUserExplicitHomeReason(lower)) return
                        if (AUTO_RETURN_REASONS.any { lower.contains(it) }) {
                            param.result = false
                        }
                    }
                })
                count += hooks.size
            }
            if (count > 0) armed += "${cls.simpleName}($count)"
        }

        // 2) 禁止屏幕自动旋转 / 翻转（DisplayRotation）
        XposedHelpers.findClassIfExists("com.android.server.wm.DisplayRotation", cl)?.let { drCls ->
            var drHooks = 0
            drHooks += XposedBridge.hookAllMethods(drCls, "rotationForOrientation", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!shouldLockRotation()) return
                    val lastRotation = (param.args.getOrNull(1) as? Int) ?: return
                    val userRot = runCatching { XposedHelpers.getIntField(param.thisObject, "mUserRotation") }.getOrDefault(lastRotation)
                    param.result = if (userRot in 0..3) userRot else lastRotation
                }
            }).size
            drHooks += XposedBridge.hookAllMethods(drCls, "isRotationLocked", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (!shouldLockRotation()) return
                    param.result = true
                }
            }).size
            if (drHooks > 0) armed += "DisplayRotation($drHooks)"
        }

        // 3) Hook Settings.System / Secure / Global 读取超时与自动旋转开关
        hookSettingsReaders(cl)?.let { armed += it }

        XposedBridge.log("$TAG system_server armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    fun handleSysUi(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        hookSettingsReaders(cl)?.let { armed += it }

        // 拦截三星 Wear SysUI 内潜在的自动返回表盘计时/触发方法（不动按键、手势与桌面布局，与 WatchTweaks 零冲突）
        for (clsName in listOf(
            "com.samsung.android.wearable.sysui.returnclock.ReturnToClockController",
            "com.samsung.android.wearable.sysui.home.ReturnToClockManager",
            "com.samsung.android.wearable.sysui.ambient.ReturnToClockHelper",
            "com.google.android.clockwork.sysui.returnclock.ReturnToClockManager"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            var hooked = 0
            for (m in listOf("returnToClock", "goToClock", "scheduleReturnToClock", "startReturnToClockTimer", "onScreenOff")) {
                hooked += XposedBridge.hookAllMethods(cls, m, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        if (!shouldBlockAutoReturn()) return
                        param.result = null
                    }
                }).size
            }
            if (hooked > 0) armed += "${cls.simpleName}($hooked)"
        }

        hookSamsungHealthHalfTiles(cl)?.let { armed += it }

        XposedBridge.log("$TAG sysui armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    /**
     * 将 WatchBetter 的「全身体检 (2x2)」与「体检得分 (2x1)」小组件原生归入「三星健康」分组，
     * 完整打通 One UI 8 SysUI Tile Picker 全链路（TilesObjectsHelper + SecTileAddableAdapter + SecTileEditTilesUiImpl）：
     * - CheckupTileService -> 强制注入 `"2x2"` TileVendorMetadata（对齐体脂率 2x2 卡）
     * - ReportTileService  -> 强制注入 `"2x1"` TileVendorMetadata（对齐能量得分 2x1 可堆叠半卡）
     * - NoiseTileService   -> 隐藏重复占位，直接使用三星健康 7.1.4 原生听力健康小组件
     */
    private fun hookSamsungHealthHalfTiles(cl: ClassLoader): String? {
        var hooked = 0
        val wbPkg = WatchBetterPrefs.MODULE_PKG

        // 1) 为 WatchBetter 小组件强制补齐三星原生 `2x2` / `2x1` TileVendorMetadata（避免 Wear SDK 填 null 或空字节导致被丢入其他应用）
        val helperCls = XposedHelpers.findClassIfExists(
            "com.google.android.clockwork.sysui.backend.tiles.v2.TilesObjectsHelper",
            cl
        )
        val tvmCls = XposedHelpers.findClassIfExists("com.google.wear.services.tiles.TileVendorMetadata", cl)
        if (helperCls != null && tvmCls != null) {
            hooked += XposedBridge.hookAllMethods(helperCls, "fromWearSdkToSysUiTileProvider", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val provider = param.result ?: return
                    val cn = runCatching { XposedHelpers.getObjectField(provider, "componentName") as? android.content.ComponentName }.getOrNull() ?: return
                    if (cn.packageName != wbPkg) return
                    val layoutTag = when {
                        cn.className.endsWith("CheckupTileService") -> "2x2"
                        cn.className.endsWith("ReportTileService") -> "2x1"
                        else -> "2x1"
                    }
                    runCatching {
                        val bytes = layoutTag.toByteArray(Charsets.UTF_8)
                        val tvm = XposedHelpers.newInstance(tvmCls, bytes)
                        XposedHelpers.setObjectField(provider, "vendorMetadata", tvm)
                    }
                }
            }).size
        }

        // 2) 将 WatchBetter 的 Checkup(2x2) 与 Report(2x1) 归入三星健康 sHealthTilesMap 的非首项分组（绝不覆盖「三星健康」分组标题！）
        val adapterCls = XposedHelpers.findClassIfExists(
            "com.google.android.clockwork.sysui.mainui.module.sec.tile.view.addable.SecTileAddableAdapter",
            cl
        )
        if (adapterCls != null) {
            hooked += XposedBridge.hookAllMethods(adapterCls, "getStringFromBundle", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cn = param.args.getOrNull(0) as? android.content.ComponentName ?: return
                    val key = param.args.getOrNull(1) as? String ?: return
                    if (cn.packageName != wbPkg) return
                    if (key == "com.samsung.android.wearable.tiles.HEALTH_CATEGORY") {
                        val map = runCatching {
                            XposedHelpers.getObjectField(param.thisObject, "sHealthTilesMap") as? Map<*, *>
                        }.getOrNull()
                        val keys = map?.keys?.mapNotNull { it as? String }?.filter { it.isNotBlank() }.orEmpty()
                        if (keys.isEmpty()) {
                            param.result = null
                            return
                        }
                        // 必须避开 keys[0]，因为 SecTileAddableActivity.java:763 会读 sHealthTilesMap 首键首项的 appLabel 作为「三星健康」大标题！
                        val nonFirst = if (keys.size > 1) keys.drop(1) else emptyList()
                        val preferred = nonFirst.firstOrNull { k ->
                            k.contains("生命体征") || k.equals("Vitals", true) ||
                                k.contains("其他") || k.equals("Other", true) || k.contains("其他健康")
                        } ?: nonFirst.lastOrNull()
                        if (!preferred.isNullOrBlank()) {
                            param.result = preferred
                        } else {
                            // 极端情况下 sHealthTilesMap 只有 1 键：仅当已有原生 SHealth 卡占住首项时才并入，否则放回 multiInfoTilesMap
                            val firstList = runCatching {
                                val pair = map?.get(keys.first())
                                XposedHelpers.callMethod(pair, "getFirst") as? List<*>
                            }.getOrNull()
                            param.result = if (!firstList.isNullOrEmpty()) keys.first() else null
                        }
                    }
                }
            }).size

            hooked += XposedBridge.hookAllMethods(adapterCls, "getBooleanFromBundle", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val cn = param.args.getOrNull(0) as? android.content.ComponentName ?: return
                    val key = param.args.getOrNull(1) as? String ?: return
                    if (cn.packageName != wbPkg) return
                    if (key == "com.samsung.android.wearable.tiles.category.hide_from_picker") {
                        param.result = cn.className.endsWith("NoiseTileService")
                    }
                }
            }).size
        }

        // 3) 多信息页编辑态标题匹配 (SecTileEditTilesUiImpl.getItemCategoryByKey)
        XposedHelpers.findClassIfExists(
            "com.google.android.clockwork.sysui.mainui.module.sec.tile.view.editmode.edittiles.SecTileEditTilesUiImpl",
            cl
        )?.let { editCls ->
            hooked += XposedBridge.hookAllMethods(editCls, "getItemCategoryByKey", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val item = param.args.getOrNull(0) ?: return
                    val key = param.args.getOrNull(1) as? String ?: return
                    val cn = runCatching {
                        XposedHelpers.callMethod(item, "getComponentName") as? android.content.ComponentName
                    }.getOrNull() ?: return
                    if (cn.packageName != wbPkg) return
                    val cat = when (key) {
                        "com.samsung.android.wearable.tiles.category.CATEGORY_A" ->
                            if (cn.className.endsWith("CheckupTileService")) "身体" else "条件"
                        "com.samsung.android.wearable.tiles.category.CATEGORY_B" -> "保健"
                        "com.samsung.android.wearable.tiles.category.CATEGORY_C" -> "健康"
                        else -> null
                    }
                    if (cat != null) param.result = cat
                }
            }).size
        }

        return if (hooked > 0) "sHealthTiles2x2+2x1($hooked)" else null
    }

    private fun hookSettingsReaders(cl: ClassLoader): String? {
        var total = 0
        for (clsName in listOf(
            "android.provider.Settings\$System",
            "android.provider.Settings\$Secure",
            "android.provider.Settings\$Global"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            for (method in listOf("getInt", "getIntForUser", "getLong", "getLongForUser")) {
                total += XposedBridge.hookAllMethods(cls, method, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull { it is String } as? String ?: return
                        val k = key.lowercase()
                        if (k == "accelerometer_rotation" || k == "hide_rotation_lock_toggle_for_accessibility") {
                            if (shouldLockRotation()) {
                                param.result = if (method.contains("Long")) 0L else 0
                            }
                            return
                        }
                        // 三星 One UI Watch 的 setting_show_last_app_within_time 是枚举档位 (0..5)，绝非毫秒数，禁止覆写为 Int.MAX_VALUE
                        if (k == "setting_show_last_app_within_time") return
                        if (k in CLOCK_TIMEOUT_KEYS || (k.contains("last_app") && k.contains("time")) || k.contains("return_to_clock")) {
                            if (shouldBlockAutoReturn()) {
                                param.result = if (method.contains("Long")) 3_600_000L else 3_600_000
                            }
                        }
                    }
                }).size
            }
        }
        return if (total > 0) "Settings($total)" else null
    }

    private fun isUserExplicitHomeReason(lowerReason: String): Boolean {
        return lowerReason.contains("homekey") ||
            lowerReason.contains("home_key") ||
            lowerReason.contains("launchhome") ||
            lowerReason.contains("user") ||
            lowerReason.contains("gesture") ||
            lowerReason.contains("shortcut") ||
            lowerReason.contains("keyevent")
    }
}
