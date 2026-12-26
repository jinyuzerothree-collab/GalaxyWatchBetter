package com.watchbetter.hook

import android.telephony.TelephonyManager
import com.watchbetter.RegionProfile
import com.watchbetter.RegionSection
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * 分应用自定义区域 Hook（支持按板块热切换 RegionProfile）：
 *
 * 1. `com.samsung.android.watch.weather` / `com.samsung.android.watch.watchface.weather`：
 *    - 动态读取 [RegionSection.WEATHER] 配置（默认国行 `CHC` / `CN` / `HUA` 华风爱科国内源），
 *      不影响其他 App。若选 `SYSTEM` 则完全跳过覆写。
 * 2. `com.samsung.android.calendar` / `com.samsung.android.app.reminder`：
 *    - 动态读取 [RegionSection.CALENDAR_REMINDER] 配置（默认 `SYSTEM` 跟随系统）。
 * 3. 配合 [SHealthHooks] 中 `nv1.a/b/c/d` 与 `BC.b` 动态分流，以及 [ShmUnlockHook] 的 SHM 分区。
 */
object RegionSpoofHook {

    private const val TAG = "WatchBetter/Region"
    const val WEATHER_PKG = "com.samsung.android.watch.weather"
    const val WEATHER_WF_PKG = "com.samsung.android.watch.watchface.weather"

    private val SALES_CODE_PROPS = setOf(
        "ro.csc.sales_code",
        "persist.omc.sales_code",
        "mdc.matched_code",
        "ril.sales_code",
        "ro.boot.carrierid"
    )

    private val ISO_PROPS = setOf(
        "ro.csc.countryiso_code",
        "ro.csc.country_code_iso",
        "gsm.sim.operator.iso-country",
        "gsm.operator.iso-country"
    )

    private val COUNTRY_PROPS = setOf(
        "ro.csc.country_code"
    )

    private val GLOBAL_WEATHER_PROFILES = setOf(RegionProfile.US, RegionProfile.HK, RegionProfile.EU)

    private val profileCache = java.util.concurrent.ConcurrentHashMap<RegionSection, Pair<Long, RegionProfile>>()

    private fun activeProfile(section: RegionSection): RegionProfile? {
        val now = android.os.SystemClock.uptimeMillis()
        val cached = profileCache[section]
        val p = if (cached != null && now - cached.first < 3_000L) {
            cached.second
        } else {
            WatchBetterPrefs.getRegionProfileHook(section).also {
                profileCache[section] = now to it
            }
        }
        return if (p == RegionProfile.SYSTEM) null else p
    }

    fun handleWeather(lpparam: LoadPackageParam) {
        if (lpparam.packageName != WEATHER_PKG && lpparam.packageName != WEATHER_WF_PKG) return
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()
        val section = RegionSection.WEATHER

        // 1) SystemProperties & SemSystemProperties.get(key) / get(key, def)
        val propHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val key = param.args.firstOrNull() as? String ?: return
                val isSales = key in SALES_CODE_PROPS
                val isIso = !isSales && key in ISO_PROPS
                val isCountry = !isSales && !isIso && key in COUNTRY_PROPS
                val isWeatherCp = !isSales && !isIso && !isCountry &&
                    key.contains("weather", ignoreCase = true) && key.contains("cp", ignoreCase = true)
                if (!isSales && !isIso && !isCountry && !isWeatherCp) return
                val p = activeProfile(section) ?: return
                when {
                    isSales && p.salesCode.isNotBlank() -> param.result = p.salesCode
                    isIso && p.iso.isNotBlank() -> param.result = p.iso
                    isCountry && p.countryName.isNotBlank() -> param.result = p.countryName
                    isWeatherCp && p.weatherCp.isNotBlank() -> param.result = p.weatherCp
                }
            }
        }
        for (spName in listOf("android.os.SystemProperties", "android.os.SemSystemProperties")) {
            XposedHelpers.findClassIfExists(spName, cl)?.let { spCls ->
                runCatching {
                    XposedBridge.hookAllMethods(spCls, "get", propHook)
                    armed += "${spCls.simpleName}(dyn)"
                }
            }
        }

        // 2) SemCscFeature / SemFloatingFeature
        for (featClsName in listOf(
            "com.samsung.android.feature.SemCscFeature",
            "com.samsung.android.feature.SemFloatingFeature"
        )) {
            val featCls = XposedHelpers.findClassIfExists(featClsName, cl) ?: continue
            runCatching {
                XposedBridge.hookAllMethods(featCls, "getString", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull() as? String ?: return
                        val lower = key.lowercase()
                        val isCp = lower.contains("weather") && (lower.contains("cptype") || lower.contains("cp_type") || lower.contains("configcp"))
                        val isPrompt = !isCp && lower.contains("weather") && lower.contains("supportpromptforlocation")
                        val isSales = !isCp && !isPrompt && (lower.contains("salescode") || lower.contains("sales_code"))
                        if (!isCp && !isPrompt && !isSales) return
                        val p = activeProfile(section) ?: return
                        when {
                            isCp && p.weatherCp.isNotBlank() -> param.result = p.weatherCp
                            isPrompt && p == RegionProfile.CN -> param.result = "TRUE"
                            isSales && p.salesCode.isNotBlank() -> param.result = p.salesCode
                        }
                    }
                })
                XposedBridge.hookAllMethods(featCls, "getBoolean", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull() as? String ?: return
                        val lower = key.lowercase()
                        if (!(lower.contains("weather") && (lower.contains("china") || lower.contains("cma") || lower.contains("hua")))) return
                        val p = activeProfile(section) ?: return
                        param.result = (p == RegionProfile.CN)
                    }
                })
                armed += featCls.simpleName
            }
        }

        // 2.5) One UI 8 Watch Weather 动态拦截
        val isoHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                if (p.iso.isNotBlank()) param.result = p.iso
            }
        }
        val salesHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                if (p.salesCode.isNotBlank()) param.result = p.salesCode
            }
        }
        val cpHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                if (p.weatherCp.isNotBlank()) param.result = p.weatherCp
            }
        }
        val isChinaHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                param.result = (p == RegionProfile.CN)
            }
        }
        val isGlobalHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                param.result = (p in GLOBAL_WEATHER_PROFILES)
            }
        }
        val isKoreaHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                param.result = (p == RegionProfile.KR)
            }
        }
        val isJapanHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val p = activeProfile(section) ?: return
                param.result = (p == RegionProfile.JP)
            }
        }

        XposedHelpers.findClassIfExists("com.samsung.android.weather.domain.WeatherRegion", cl)?.let { wrCls ->
            runCatching {
                XposedBridge.hookAllMethods(wrCls, "getActiveCp", cpHook)
                XposedBridge.hookAllMethods(wrCls, "isChina", isChinaHook)
                XposedBridge.hookAllMethods(wrCls, "isChinaProvider", isChinaHook)
                XposedBridge.hookAllMethods(wrCls, "isGlobal", isGlobalHook)
                XposedBridge.hookAllMethods(wrCls, "isGlobalProvider", isGlobalHook)
                XposedBridge.hookAllMethods(wrCls, "isKorea", isKoreaHook)
                XposedBridge.hookAllMethods(wrCls, "isKoreaProvider", isKoreaHook)
                XposedBridge.hookAllMethods(wrCls, "isJapan", isJapanHook)
                XposedBridge.hookAllMethods(wrCls, "isJapanProvider", isJapanHook)
                armed += "WeatherRegion(dyn)"
            }
        }

        XposedHelpers.findClassIfExists("com.samsung.android.weather.domain.WeatherRegionProvider", cl)?.let { wrpCls ->
            runCatching {
                XposedBridge.hookAllMethods(wrpCls, "isChina", isChinaHook)
                XposedBridge.hookAllMethods(wrpCls, "isGlobal", isGlobalHook)
                XposedBridge.hookAllMethods(wrpCls, "isKorea", isKoreaHook)
                XposedBridge.hookAllMethods(wrpCls, "isJapan", isJapanHook)
                armed += "WeatherRegionProvider(dyn)"
            }
        }

        XposedHelpers.findClassIfExists(
            "com.samsung.android.weather.system.service.sepw.impl.SepwDeviceService",
            cl
        )?.let { devCls ->
            runCatching {
                XposedBridge.hookAllMethods(devCls, "getCountryCode", isoHook)
                XposedBridge.hookAllMethods(devCls, "getSalesCode", salesHook)
                XposedBridge.hookAllMethods(devCls, "getMcc", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val p = activeProfile(section) ?: return
                        if (p.mcc.isNotBlank()) param.result = p.mcc
                    }
                })
                armed += "SepwDeviceService(dyn)"
            }
        }

        XposedHelpers.findClassIfExists("com.samsung.android.weather.data.repo.ProfileRepoImpl", cl)?.let { prCls ->
            runCatching {
                XposedBridge.hookAllMethods(prCls, "getCountryCode", isoHook)
                XposedBridge.hookAllMethods(prCls, "getSalesCode", salesHook)
                XposedBridge.hookAllMethods(prCls, "getHomeCpType", cpHook)
                armed += "ProfileRepo(dyn)"
            }
        }

        XposedHelpers.findClassIfExists(
            "com.samsung.android.weather.data.model.forecast.ForecastProviderManagerImpl",
            cl
        )?.let { fpmCls ->
            runCatching {
                val resolveCpInfo = { mgr: Any, p: RegionProfile ->
                    if (p.weatherCp.isBlank()) null
                    else runCatching {
                        val info = XposedHelpers.callMethod(mgr, "getInfo", p.weatherCp) ?: return@runCatching null
                        if (p.weatherCp == "HUA") {
                            val ok = (XposedHelpers.callMethod(info, "isHuafengAccu") as? Boolean) == true
                            if (ok) info else null
                        } else {
                            info
                        }
                    }.getOrNull()
                }
                val forceCpAfter = object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val p = activeProfile(section) ?: return
                        val mgr = param.thisObject ?: return
                        resolveCpInfo(mgr, p)?.let { param.result = it }
                    }
                }
                XposedBridge.hookAllMethods(fpmCls, "getActive", forceCpAfter)
                XposedBridge.hookAllMethods(fpmCls, "getDeviceCpType", forceCpAfter)
                XposedBridge.hookAllMethods(fpmCls, "getNetworkCpType", forceCpAfter)
                XposedBridge.hookAllMethods(fpmCls, "setActive", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val p = activeProfile(section) ?: return
                        val mgr = param.thisObject ?: return
                        resolveCpInfo(mgr, p)?.let { param.args[0] = it }
                    }
                })
                armed += "ForecastProviderManager(dyn)"
            }
        }

        // 3) TelephonyManager: 补齐 ISO / MCC
        hookTelephony(section, armed)

        XposedBridge.log("$TAG ${lpparam.packageName} armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    /**
     * 通用板块区域分流（如三星日历 / 提醒）：当用户选择 SYSTEM 时零干预。
     */
    fun handleGenericSection(lpparam: LoadPackageParam, section: RegionSection) {
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        val propHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val key = param.args.firstOrNull() as? String ?: return
                val isSales = key in SALES_CODE_PROPS
                val isIso = !isSales && key in ISO_PROPS
                val isCountry = !isSales && !isIso && key in COUNTRY_PROPS
                if (!isSales && !isIso && !isCountry) return
                val p = activeProfile(section) ?: return
                when {
                    isSales && p.salesCode.isNotBlank() -> param.result = p.salesCode
                    isIso && p.iso.isNotBlank() -> param.result = p.iso
                    isCountry && p.countryName.isNotBlank() -> param.result = p.countryName
                }
            }
        }
        for (spName in listOf("android.os.SystemProperties", "android.os.SemSystemProperties")) {
            XposedHelpers.findClassIfExists(spName, cl)?.let { spCls ->
                runCatching {
                    XposedBridge.hookAllMethods(spCls, "get", propHook)
                    armed += spCls.simpleName
                }
            }
        }

        for (featClsName in listOf(
            "com.samsung.android.feature.SemCscFeature",
            "com.samsung.android.feature.SemFloatingFeature"
        )) {
            val featCls = XposedHelpers.findClassIfExists(featClsName, cl) ?: continue
            runCatching {
                XposedBridge.hookAllMethods(featCls, "getString", object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val key = param.args.firstOrNull() as? String ?: return
                        val lower = key.lowercase()
                        if (!(lower.contains("salescode") || lower.contains("sales_code"))) return
                        val p = activeProfile(section) ?: return
                        if (p.salesCode.isNotBlank()) {
                            param.result = p.salesCode
                        }
                    }
                })
                armed += featCls.simpleName
            }
        }

        hookTelephony(section, armed)
        XposedBridge.log("$TAG [${section.id}] ${lpparam.packageName} armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    private fun hookTelephony(section: RegionSection, armed: MutableList<String>) {
        runCatching {
            val isoHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val p = activeProfile(section) ?: return
                    if (p.iso.isNotBlank()) param.result = p.iso.lowercase()
                }
            }
            val opHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val p = activeProfile(section) ?: return
                    if (p.mcc.isNotBlank()) param.result = "${p.mcc}00"
                }
            }
            XposedBridge.hookAllMethods(TelephonyManager::class.java, "getSimCountryIso", isoHook)
            XposedBridge.hookAllMethods(TelephonyManager::class.java, "getNetworkCountryIso", isoHook)
            XposedBridge.hookAllMethods(TelephonyManager::class.java, "getSimOperator", opHook)
            XposedBridge.hookAllMethods(TelephonyManager::class.java, "getNetworkOperator", opHook)
            armed += "Telephony(dyn)"
        }
    }
}
