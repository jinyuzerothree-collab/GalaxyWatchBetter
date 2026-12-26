package com.watchbetter.companion.hook

import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * WatchBetter 手机伴侣 LSPosed 入口（严格限定 4 个手机端作用域）：
 * 1. com.watchbetter.companion          -> 模块激活状态自检
 * 2. com.samsung.android.shealthmonitor -> 官方原版手机端 SHM 免机型/免地区/免Root/BP+ECG2+IHRN+呼吸暂停全解锁
 * 3. com.sec.android.app.shealth        -> 手机端三星健康：内嵌手表 AI 体检报告查看器 + Watch 8/Ultra 能力门禁解锁
 * 4. com.samsung.wearable.watch7plugin  -> Galaxy Watch7 Manager 天气引擎国行化（TWC -> HUA 华风爱科，解决手表天气加载慢与海外供应商）
 */
class PhoneHookEntry : IXposedHookLoadPackage {

    companion object {
        const val SHM_PHONE_PKG = "com.samsung.android.shealthmonitor"
        const val SHEALTH_PHONE_PKG = "com.sec.android.app.shealth"
        const val WATCH7_PLUGIN_PKG = PhoneWeatherRegionHooks.WATCH7_PLUGIN_PKG
        const val TIMETABLE_PKG = TimetablePhoneHook.TARGET_PKG
    }

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        when (lpparam.packageName) {
            PhoneHookPrefs.MODULE_PKG -> hookSelfCheck(lpparam)
            SHM_PHONE_PKG -> PhoneShmHooks.handle(lpparam)
            SHEALTH_PHONE_PKG -> PhoneSHealthHooks.handle(lpparam)
            WATCH7_PLUGIN_PKG -> PhoneWeatherRegionHooks.handle(lpparam)
            TIMETABLE_PKG -> TimetablePhoneHook.handle(lpparam)
        }
    }

    private fun hookSelfCheck(lpparam: LoadPackageParam) {
        try {
            XposedHelpers.findAndHookMethod(
                "com.watchbetter.companion.hook.CompanionHookStatus",
                lpparam.classLoader,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
        } catch (t: Throwable) {
            XposedBridge.log("WBCompanion/Hook self-check failed: $t")
        }
    }
}
