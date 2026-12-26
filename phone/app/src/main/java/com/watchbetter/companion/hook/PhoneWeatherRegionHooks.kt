package com.watchbetter.companion.hook

import com.watchbetter.companion.hook.PhoneHookPrefs.PhoneRegionProfile
import com.watchbetter.companion.hook.PhoneHookPrefs.PhoneRegionSection
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * 手机端 Galaxy Watch7 Manager (`com.samsung.wearable.watch7plugin`) 动态区域天气数据源 Hook：
 *
 * 读取 [PhoneRegionSection.WATCH7_WEATHER] 配置（默认国行 CN / CHC / HUA 华风爱科国内源），
 * 选择 `SYSTEM` 时完全不干预。
 */
object PhoneWeatherRegionHooks {

    private const val TAG = "WBCompanion/WeatherRegion"
    const val WATCH7_PLUGIN_PKG = "com.samsung.wearable.watch7plugin"

    private fun activeProfile(): PhoneRegionProfile? {
        val p = PhoneHookPrefs.getRegionProfileHook(PhoneRegionSection.WATCH7_WEATHER)
        return if (p == PhoneRegionProfile.SYSTEM) null else p
    }

    fun handle(lpparam: LoadPackageParam) {
        if (lpparam.packageName != WATCH7_PLUGIN_PKG) return
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        val isoHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile() ?: return
                if (p.iso.isNotBlank()) param.result = p.iso
            }
        }
        val salesHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile() ?: return
                if (p.salesCode.isNotBlank()) param.result = p.salesCode
            }
        }
        val cpHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile() ?: return
                if (p.weatherCp.isNotBlank()) param.result = p.weatherCp
            }
        }

        // 1) GetCountryCode.invoke(Continuation)
        XposedHelpers.findClassIfExists(
            "com.samsung.android.companionapps.weather.usecase.GetCountryCode",
            cl
        )?.let { cls ->
            runCatching {
                val n = XposedBridge.hookAllMethods(cls, "invoke", isoHook).size
                if (n > 0) armed += "GetCountryCode(dyn,$n)"
            }
        }

        // 2) GetSalesCode.invoke(Continuation)
        XposedHelpers.findClassIfExists(
            "com.samsung.android.companionapps.weather.usecase.GetSalesCode",
            cl
        )?.let { cls ->
            runCatching {
                val n = XposedBridge.hookAllMethods(cls, "invoke", salesHook).size
                if (n > 0) armed += "GetSalesCode(dyn,$n)"
            }
        }

        // 3) GetActiveCp.invoke(Continuation)
        XposedHelpers.findClassIfExists(
            "com.samsung.android.companionapps.weather.usecase.GetActiveCp",
            cl
        )?.let { cls ->
            runCatching {
                val n = XposedBridge.hookAllMethods(cls, "invoke", cpHook).size
                if (n > 0) armed += "GetActiveCp(dyn,$n)"
            }
        }

        // 4) WeatherApiRepo.getActiveCp()
        XposedHelpers.findClassIfExists(
            "com.samsung.android.companionapps.weather.data.repo.WeatherApiRepo",
            cl
        )?.let { cls ->
            runCatching {
                val n = XposedBridge.hookAllMethods(cls, "getActiveCp", cpHook).size
                if (n > 0) armed += "WeatherApiRepo(dyn,$n)"
            }
        }

        // 5) WeatherRegion (weather-common)
        XposedHelpers.findClassIfExists("com.samsung.android.weather.domain.WeatherRegion", cl)?.let { cls ->
            runCatching {
                var n = 0
                n += XposedBridge.hookAllMethods(cls, "getActiveCp", cpHook).size
                n += XposedBridge.hookAllMethods(cls, "isChina", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val p = activeProfile() ?: return
                        param.result = (p == PhoneRegionProfile.CN)
                    }
                }).size
                n += XposedBridge.hookAllMethods(cls, "isGlobal", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val p = activeProfile() ?: return
                        param.result = (p in setOf(PhoneRegionProfile.US, PhoneRegionProfile.HK, PhoneRegionProfile.EU))
                    }
                }).size
                n += XposedBridge.hookAllMethods(cls, "isChinaProvider", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val p = activeProfile() ?: return
                        val cp = param.args.firstOrNull() as? String ?: return
                        val isCnCp = cp.equals("HUA", true) || cp.equals("BW", true) || cp.equals("CMA", true)
                        param.result = (p == PhoneRegionProfile.CN && isCnCp)
                    }
                }).size
                if (n > 0) armed += "WeatherRegion(dyn,$n)"
            }
        }

        // 6) ForecastProvider.dispatchByCountryCode(countryCode)
        XposedHelpers.findClassIfExists(
            "com.samsung.android.companionapps.weather.domain.entity.forecast.ForecastProvider",
            cl
        )?.let { cls ->
            runCatching {
                val n = XposedBridge.hookAllMethods(cls, "dispatchByCountryCode", cpHook).size
                if (n > 0) armed += "ForecastProvider(dyn,$n)"
            }
        }

        XposedBridge.log("$TAG armed (${armed.size}): ${armed.joinToString(", ")}")
    }
}
