package com.watchbetter.hook

import com.watchbetter.RegionSection
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.IXposedHookLoadPackage
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * WatchBetter LSPosed 总入口：
 * 统一承载除「侧边栏 / 按键手势 / 桌面图标布局」外的全部手表增强能力：
 * 1. `com.samsung.android.wear.shealth`：全身体检 / 报告 / 环境噪音页内体验 + Watch 8/Ultra 独占功能全解锁 + 加密库直读；
 * 2. `com.samsung.android.shealthmonitor`：SHM 血压 / 心电 / 呼吸暂停免三星手机/免地区/免过期全解锁；
 * 3. `com.samsung.android.calendar`：三星原生日程 WatchCalendarProvider 第三方课程表写入放行；
 * 4. `android` (`system_server`)：全局默认文件选择器包可见性放行 + 三星日程 Binder 放行（绝不挂钩按键与桌面，与 WatchTweaks 零冲突）。
 */
class WatchBetterHookEntry : IXposedHookLoadPackage {

    override fun handleLoadPackage(lpparam: LoadPackageParam) {
        when (lpparam.packageName) {
            WatchBetterPrefs.MODULE_PKG -> hookSelfStatus(lpparam)
            SHEALTH_PKG -> runSafe("SHealthHooks") { SHealthHooks.handle(lpparam) }
            ShmUnlockHook.TARGET_PACKAGE -> runSafe("ShmUnlockHook") { ShmUnlockHook.handle(lpparam) }
            SamsungCalendarHook.TARGET_PACKAGE -> {
                runSafe("SamsungCalendarHook") { SamsungCalendarHook.handle(lpparam) }
                runSafe("RegionSpoofHook(cal)") { RegionSpoofHook.handleGenericSection(lpparam, RegionSection.CALENDAR_REMINDER) }
            }
            SamsungCalendarHook.REMINDER_PACKAGE -> {
                runSafe("SamsungReminderHook") { SamsungCalendarHook.handleReminder(lpparam) }
                runSafe("RegionSpoofHook(rem)") { RegionSpoofHook.handleGenericSection(lpparam, RegionSection.CALENDAR_REMINDER) }
            }
            TimetableWatchHook.TARGET_PKG -> runSafe("TimetableWatchHook") { TimetableWatchHook.handle(lpparam) }
            RegionSpoofHook.WEATHER_PKG, RegionSpoofHook.WEATHER_WF_PKG -> runSafe("RegionSpoofHook") { RegionSpoofHook.handleWeather(lpparam) }
            "android" -> {
                runSafe("FilePickerHook") { FilePickerHook.handleSystemServer(lpparam) }
                runSafe("SamsungCalendarHook(sys)") { SamsungCalendarHook.handleSystemServer(lpparam) }
                runSafe("NoAutoFlipHook(sys)") { NoAutoFlipHook.handleSystemServer(lpparam) }
            }
            NoAutoFlipHook.SYSUI_PKG, NoAutoFlipHook.SYSUI_PKG_ALT -> {
                runSafe("NoAutoFlipHook(sysui)") { NoAutoFlipHook.handleSysUi(lpparam) }
                runSafe("PowerSaveHook(sysui)") { PowerSaveHook.handleSysUi(lpparam) }
            }
            ChargingAnimHook.SYSTEMUI_PKG -> {
                runSafe("ChargingAnimHook") { ChargingAnimHook.handleSystemUi(lpparam) }
            }
            PowerSaveHook.PKG_BATTERY_SAVING,
            PowerSaveHook.PKG_WEAR_SETTINGS,
            PowerSaveHook.PKG_ANDROID_SETTINGS -> {
                runSafe("PowerSaveHook(settings)") { PowerSaveHook.handleSettings(lpparam) }
            }
        }
    }

    private inline fun runSafe(name: String, block: () -> Unit) {
        try {
            block()
        } catch (t: Throwable) {
            XposedBridge.log("$TAG $name failed: $t")
        }
    }

    private fun hookSelfStatus(lpparam: LoadPackageParam) {
        runSafe("hookSelfStatus") {
            val cls = XposedHelpers.findClass("com.watchbetter.WatchBetterStatus", lpparam.classLoader)
            XposedHelpers.findAndHookMethod(
                cls,
                "isModuleActive",
                XC_MethodReplacement.returnConstant(true)
            )
        }
    }

    companion object {
        private const val TAG = "WatchBetter/Entry"
        const val SHEALTH_PKG = "com.samsung.android.wear.shealth"
    }
}
