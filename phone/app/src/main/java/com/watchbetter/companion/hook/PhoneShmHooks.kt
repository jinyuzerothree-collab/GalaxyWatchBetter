package com.watchbetter.companion.hook

import android.app.Activity
import android.app.KeyguardManager
import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import android.util.Base64
import dalvik.system.DexFile
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XC_MethodReplacement
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam
import java.io.File
import java.io.IOException
import java.lang.reflect.Modifier
import java.security.SecureRandom
import javax.crypto.KeyGenerator

/**
 * 手机端官方原版 Samsung Health Monitor (`com.samsung.android.shealthmonitor`) 跨版本全门禁通杀补丁 v1.2：
 * 1. 全套三星旗舰设备属性与 VerifiedBoot 伪装（仅限 SHM 进程，不污染系统其他 App）；
 * 2. 零混淆依赖的 `CommonConstants$SupportedType.ordinal() -> 0` 枚举通杀（100% 复现 OpenSHM enumOrdinalsZero）；
 * 3. DEX 动态扫描定位任意版本中的 `SHealthMonitorMainActivity`、`SHealthMonitorSetupActivity`、
 *    `AppVersionCheckResponse`、混淆版 `PackageValidator`（含 `[[B` 指纹字段）及国家码白名单类；
 * 4. 隐藏 Root/su 路径、放行锁屏校验、强更拦截、BP 全球放行、国行升级 ECG2+IHRN、睡眠呼吸暂停 SA1/SA2、
 *    最低年龄 22->16 岁、首页 Tabs 兜底（BP + ECG2 + Sleep）。
 */
object PhoneShmHooks {

    private const val TAG = "WBCompanion/PhoneSHM"
    private const val BP_CTRL = "com.samsung.android.shealthmonitor.bp.control.BloodPressureController"
    private const val ECG_CTRL = "com.samsung.android.shealthmonitor.ecg.control.EcgController"
    private const val ECG2_CTRL = "com.samsung.android.shealthmonitor.ecg2.control.Ecg2Controller"
    private const val IHRN_CTRL = "com.samsung.android.shealthmonitor.ihrn.control.ECGIhrnController"
    private const val SLEEP_CTRL = "com.samsung.android.shealthmonitor.sleep.control.SleepController"

    private val ROOT_PATH_TOKENS = listOf(
        "/su", "/magisk", "/ksu", "/apatch", "superuser.apk", "busybox", "lsposed"
    )

    private val ROOT_PKG_TOKENS = listOf(
        "kernelsu", "me.weishu", "magisk", "topjohnwu", "lsposed", "apatch",
        "superuser", "supersu", "chainfire", "kingroot", "xposed", "rootcloak",
        "substrate", "koush", "devadvance", "ramdroid", "noshufou", "zachspong", "koushikdutta"
    )

    fun handle(lpparam: LoadPackageParam) {
        if (!PhoneHookPrefs.isEnabledHook(PhoneHookPrefs.KEY_SHM_UNLOCK, true)) {
            XposedBridge.log("$TAG disabled by user pref")
            return
        }
        val cl = lpparam.classLoader
        val armed = mutableListOf<String>()

        if (spoofSamsungDeviceProps(cl)) armed += "samsungBrand+CSC+VB"
        if (hookRootAndKeyguardGuards(cl)) armed += "noRoot+pmHide+keyguard"
        if (hookKeyStoreSelfHeal(cl)) armed += "keyStoreHeal"
        if (hookShm127DirectGates(cl)) armed += "shm127Gates"
        if (hookVendorSdk(cl)) armed += "SsdkVendor"
        if (hookForceUpdatePrefs(cl)) armed += "spNoUpdate"
        if (hookSupportedTypeEnumUniversal(cl)) armed += "SupportedType=0"
        if (hookDynamicActivities(cl)) armed += "activityGates"

        // DEX 动态扫描（一次枚举全包，兼容 1.2 / 1.3 / 1.4 / 1.5 及未来所有混淆版本）
        val scannedCount = scanAndHookShmDex(lpparam)
        armed += "dexScan($scannedCount)"

        XposedBridge.log("$TAG armed (${armed.size}): ${armed.joinToString(", ")}")
    }

    /** 1) 全量三星机型 + VerifiedBoot + 韩国 CSC 伪装 */
    private fun spoofSamsungDeviceProps(cl: ClassLoader): Boolean = runHook("deviceProps") {
        XposedHelpers.setStaticObjectField(Build::class.java, "MANUFACTURER", "samsung")
        XposedHelpers.setStaticObjectField(Build::class.java, "BRAND", "samsung")
        XposedHelpers.setStaticObjectField(Build::class.java, "MODEL", "SM-S9280")
        XposedHelpers.setStaticObjectField(Build::class.java, "DEVICE", "e3q")
        XposedHelpers.setStaticObjectField(Build::class.java, "PRODUCT", "e3qzhx")
        XposedHelpers.setStaticObjectField(Build::class.java, "TAGS", "release-keys")
        XposedHelpers.setStaticObjectField(
            Build::class.java,
            "FINGERPRINT",
            "samsung/e3qzhx/e3q:15/AP3A.240905.015.A2/S9280ZCU4AYB1:user/release-keys"
        )

        val sysProps = XposedHelpers.findClassIfExists("android.os.SystemProperties", cl) ?: return@runHook
        val propHook = object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val key = param.args.firstOrNull() as? String ?: return
                when (key) {
                    "ro.product.manufacturer",
                    "ro.product.system.manufacturer",
                    "ro.product.vendor.manufacturer",
                    "ro.product.odm.manufacturer",
                    "ro.product.brand",
                    "ro.product.system.brand",
                    "ro.product.vendor.brand" -> param.result = "samsung"
                    "ro.product.model",
                    "ro.product.system.model" -> param.result = "SM-S9280"
                    "ro.product.device",
                    "ro.product.name" -> param.result = "e3q"
                    "ro.build.tags" -> param.result = "release-keys"
                    "ro.build.type" -> param.result = "user"
                    "ro.debuggable" -> param.result = "0"
                    "ro.secure" -> param.result = "1"
                    "ro.boot.verifiedbootstate" -> param.result = "green"
                    "ro.boot.flash.locked" -> param.result = "1"
                    "ro.boot.vbmeta.device_state" -> param.result = "locked"
                    "ro.csc.country_code" -> {
                        val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHM)
                        if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.countryName.isNotBlank()) {
                            param.result = p.countryName
                        }
                    }
                    "ro.csc.countryiso_code",
                    "gsm.operator.iso-country",
                    "gsm.sim.operator.iso-country" -> {
                        val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHM)
                        if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.iso.isNotBlank()) {
                            param.result = p.iso
                        }
                    }
                    "ro.csc.sales_code",
                    "persist.omc.sales_code" -> {
                        val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHM)
                        if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.salesCode.isNotBlank()) {
                            param.result = p.salesCode
                        }
                    }
                }
            }
        }
        XposedBridge.hookAllMethods(sysProps, "get", propHook)
    }

    /** 2) 隐藏 su/Magisk/KSU 路径、隐藏 Root 包名、拦截 which su，并放行 KeyguardManager 锁屏安全校验 */
    private fun hookRootAndKeyguardGuards(cl: ClassLoader): Boolean = runHook("rootAndKeyguard") {
        XposedHelpers.findAndHookMethod(File::class.java, "exists", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val path = (param.thisObject as? File)?.path?.lowercase() ?: return
                if (ROOT_PATH_TOKENS.any { path.endsWith(it) || path.contains("$it/") || path.contains(it) }) {
                    param.result = false
                }
            }
        })
        // 拦截 SHM 内部对 KernelSU / Magisk / LSPosed 等管理器的包查询（仅限 SHM 自身进程）
        val apmCls = XposedHelpers.findClassIfExists("android.app.ApplicationPackageManager", cl)
        if (apmCls != null) {
            val hidePkgHook = object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val pkg = (param.args.firstOrNull() as? String)?.lowercase() ?: return
                    if (ROOT_PKG_TOKENS.any { pkg.contains(it) }) {
                        param.throwable = PackageManager.NameNotFoundException(pkg)
                    }
                }
            }
            XposedBridge.hookAllMethods(apmCls, "getPackageInfo", hidePkgHook)
            XposedBridge.hookAllMethods(apmCls, "getApplicationInfo", hidePkgHook)
        }
        // 拦截 Runtime.exec(["/system/xbin/which", "su"]) 检测
        XposedBridge.hookAllMethods(Runtime::class.java, "exec", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val first = param.args.firstOrNull() ?: return
                val cmdJoined = when (first) {
                    is Array<*> -> first.joinToString(" ") { it?.toString().orEmpty() }
                    is String -> first
                    else -> return
                }.lowercase()
                if (cmdJoined.contains("which") && cmdJoined.contains("su")) {
                    param.throwable = IOException("su not found")
                }
            }
        })
        XposedBridge.hookAllMethods(KeyguardManager::class.java, "isDeviceSecure", XC_MethodReplacement.returnConstant(true))
        XposedBridge.hookAllMethods(KeyguardManager::class.java, "isKeyguardSecure", XC_MethodReplacement.returnConstant(true))
    }

    /**
     * 2.5) 自动自愈因旧设备备份/刷机迁移导致的 AndroidKeyStore (-30 MAC校验失败) 启动闪退：
     * 仅在 `KeyUtil.getSecureKey()` (`v8.a.b()`) 真正抛出 KeyStore/GCM 异常时介入，
     * 健康设备零干预；异常时先将旧加密库移至 `files/legacy_db_backup_*` 备份，清理失效密文键，
     * 并用当前设备 KeyStore 重新生成 256-bit SQLCipher 密钥，避免 Application.onCreate() 闪退。
     */
    private fun hookKeyStoreSelfHeal(cl: ClassLoader): Boolean {
        val keyUtilCls = XposedHelpers.findClassIfExists("v8.a", cl) ?: return false
        val method = runCatching { keyUtilCls.getDeclaredMethod("b") }.getOrNull() ?: return false
        if (method.returnType != ByteArray::class.java || !Modifier.isStatic(method.modifiers)) return false
        return runHook("v8.a.b.keyStoreHeal") {
            XposedBridge.hookMethod(method, object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val err = param.throwable ?: return
                    XposedBridge.log("$TAG KeyUtil.b() threw $err — auto-healing stale migrated KeyStore data")
                    val helperA = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.helper.a", cl)
                    val utilE = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.util.e", cl)
                    val helperF = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.helper.f", cl)
                    val ctx = helperA?.let {
                        runCatching { XposedHelpers.getStaticObjectField(it, "f8480a") as? Context }.getOrNull()
                    }
                    if (ctx != null) {
                        backupAndClearUnopenableDbs(ctx)
                        if (utilE != null) {
                            purgeCorruptEncryptedPrefs(ctx, utilE)
                        }
                    }
                    val kg = KeyGenerator.getInstance("AES")
                    kg.init(256, SecureRandom())
                    val freshKey = kg.generateKey().encoded
                    val b64 = Base64.encodeToString(freshKey, Base64.NO_WRAP)
                    if (utilE != null && helperF != null) {
                        runCatching {
                            val enc = XposedHelpers.callStaticMethod(utilE, "b", b64) as String
                            XposedHelpers.callStaticMethod(helperF, "o", enc)
                        }.onFailure { XposedBridge.log("$TAG save fresh DB key warn: $it") }
                    }
                    param.result = freshKey
                    param.throwable = null
                    XposedBridge.log("$TAG KeyStore auto-heal complete; fresh 256-bit SQLCipher key issued")
                }
            })
        }
    }

    private fun backupAndClearUnopenableDbs(ctx: Context) {
        runCatching {
            val dbDir = ctx.getDatabasePath("RoomSHealthMonitor.db").parentFile ?: return
            val files = dbDir.listFiles { f -> f.name.startsWith("RoomSHealthMonitor") } ?: return
            if (files.isEmpty()) return
            val backupDir = File(ctx.filesDir, "legacy_db_backup_${System.currentTimeMillis()}").apply { mkdirs() }
            for (f in files) {
                val dst = File(backupDir, f.name)
                if (!f.renameTo(dst)) {
                    runCatching {
                        f.copyTo(dst, overwrite = true)
                        f.delete()
                    }
                }
            }
            XposedBridge.log("$TAG backed up ${files.size} legacy encrypted DB files to ${backupDir.name}")
        }
    }

    @Suppress("DEPRECATION")
    private fun purgeCorruptEncryptedPrefs(ctx: Context, utilE: Class<*>) {
        val prefNames = listOf(
            "permanent_shared_preferences_main",
            "permanent_shared_preferences_bp",
            "permanent_shared_preferences_ecg",
            "S HealthMonitor - HomeSharedPreferenceManager",
            "S HealthMonitor - IhrnSharedPreferenceManager",
            "S HealthMonitor - SleepSharedPreferenceManager"
        )
        var purged = 0
        for (name in prefNames) {
            runCatching {
                val sp = ctx.getSharedPreferences(name, Context.MODE_MULTI_PROCESS)
                val ed = sp.edit()
                var changed = false
                for ((k, v) in sp.all) {
                    if (k == "shealth_monitor_base_database_password") {
                        ed.remove(k)
                        changed = true
                        purged++
                        continue
                    }
                    if (v is String && v.contains('#')) {
                        val decryptOk = runCatching {
                            XposedHelpers.callStaticMethod(utilE, "a", v)
                        }.isSuccess
                        if (!decryptOk) {
                            ed.remove(k)
                            changed = true
                            purged++
                        }
                    }
                }
                if (changed) ed.commit()
            }
        }
        XposedBridge.log("$TAG purged $purged undecryptable stale KeyStore pref entries")
    }

    /**
     * 2.6) SHM 1.2.7.004 实证核心 R8 门禁精准直挂：
     * - `qg.a`（R8 合并后的 RootingCheckUtil + PackageValidator）：`f()` / `b(String)` 恒返 false；
     * - `o8.e`（ControlManager）：`g()` 兜底放行 BP + ECG/IHRN + SleepController；
     * - `util.r`：`c()` / `f(Context)` 空值兜底返回 `"KR"`；
     * - `util.t`：`F()` 最低年龄限制恒返 false；`util.c.f8922f` 降为 16。
     */
    private fun hookShm127DirectGates(cl: ClassLoader): Boolean {
        var any = false

        // A) qg.a: RootingCheckUtil + PackageValidator (MainActivity line 65: if (new qg.a(1).f()))
        val qgA = XposedHelpers.findClassIfExists("qg.a", cl)
        if (qgA != null) {
            val mF = runCatching { qgA.getDeclaredMethod("f") }.getOrNull()
            if (mF != null && mF.returnType == Boolean::class.javaPrimitiveType) {
                any = runHook("qg.a.f") {
                    XposedBridge.hookMethod(mF, XC_MethodReplacement.returnConstant(false))
                } || any
            }
            val mB = runCatching { qgA.getDeclaredMethod("b", String::class.java) }.getOrNull()
            if (mB != null && mB.returnType == Boolean::class.javaPrimitiveType) {
                any = runHook("qg.a.b") {
                    XposedBridge.hookMethod(mB, XC_MethodReplacement.returnConstant(false))
                } || any
            }
        }

        // B) o8.e: ControlManager.g() 首页卡片控制器列表
        val o8E = XposedHelpers.findClassIfExists("o8.e", cl)
        if (o8E != null && hookControllerListClass(o8E, cl) > 0) {
            any = true
        }

        // C) util.r: CSC / SIM 国家码兜底
        val utilR = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.util.r", cl)
        if (utilR != null) {
            runHook("util.r.countryFallback") {
                val mC = runCatching { utilR.getDeclaredMethod("c") }.getOrNull()
                if (mC != null && mC.returnType == String::class.java && Modifier.isStatic(mC.modifiers)) {
                    XposedBridge.hookMethod(mC, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if ((param.result as? String).isNullOrBlank()) {
                                val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHM)
                                if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.iso.isNotBlank()) {
                                    param.result = p.iso
                                }
                            }
                        }
                    })
                }
                val mF = runCatching { utilR.getDeclaredMethod("f", Context::class.java) }.getOrNull()
                if (mF != null && mF.returnType == String::class.java && Modifier.isStatic(mF.modifiers)) {
                    XposedBridge.hookMethod(mF, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            if ((param.result as? String).isNullOrBlank()) {
                                val p = PhoneHookPrefs.getRegionProfileHook(PhoneHookPrefs.PhoneRegionSection.PHONE_SHM)
                                if (p != PhoneHookPrefs.PhoneRegionProfile.SYSTEM && p.iso.isNotBlank()) {
                                    param.result = p.iso
                                }
                            }
                        }
                    })
                }
            }
            any = true
        }

        // D) util.t.F() 最低年龄拦截恒返 false + util.c.f8922f 降为 16
        val utilT = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.util.t", cl)
        if (utilT != null) {
            val mAge = runCatching { utilT.getDeclaredMethod("F") }.getOrNull()
            if (mAge != null && mAge.returnType == Boolean::class.javaPrimitiveType && Modifier.isStatic(mAge.modifiers)) {
                any = runHook("util.t.F.age") {
                    XposedBridge.hookMethod(mAge, XC_MethodReplacement.returnConstant(false))
                } || any
            }
        }
        val utilC = XposedHelpers.findClassIfExists("com.samsung.android.shealthmonitor.util.c", cl)
        if (utilC != null) {
            runCatching {
                val ageField = utilC.getDeclaredField("f8922f")
                ageField.isAccessible = true
                if (ageField.type == Int::class.javaPrimitiveType && ageField.getInt(null) == 22) {
                    ageField.setInt(null, 16)
                }
            }
        }

        return any
    }

    /** 3) 三星 SDK 厂商检查 (SsdkVendorCheck) */
    private fun hookVendorSdk(cl: ClassLoader): Boolean {
        val cls = XposedHelpers.findClassIfExists("com.samsung.android.sdk.SsdkVendorCheck", cl) ?: return false
        return runHook("SsdkVendorCheck") {
            XposedBridge.hookAllMethods(cls, "isSamsungDevice", XC_MethodReplacement.returnConstant(true))
        }
    }

    /** 4) 拦截 SharedPreferences 强制更新版本键（零混淆依赖） */
    private fun hookForceUpdatePrefs(cl: ClassLoader): Boolean {
        val spImpl = XposedHelpers.findClassIfExists("android.app.SharedPreferencesImpl", cl) ?: return false
        return runHook("spForceUpdateKey") {
            val key = "shealth_monitor_base_app_update_latest_version_code"
            XposedBridge.hookAllMethods(spImpl, "getInt", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.firstOrNull() == key) param.result = 0
                }
            })
            XposedBridge.hookAllMethods(spImpl, "getLong", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.firstOrNull() == key) param.result = 0L
                }
            })
            XposedBridge.hookAllMethods(spImpl, "getString", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (param.args.firstOrNull() == key) param.result = "0"
                }
            })
        }
    }

    /** 5) 通杀 CommonConstants$SupportedType：ordinal() 恒返 0（即 SUPPORTED） */
    private fun hookSupportedTypeEnumUniversal(cl: ClassLoader): Boolean {
        val supportedTypeCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.shealthmonitor.util.CommonConstants\$SupportedType", cl
        ) ?: return false
        return runHook("SupportedType.ordinal") {
            XposedHelpers.findAndHookMethod(Enum::class.java, "ordinal", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    if (supportedTypeCls.isInstance(param.thisObject)) {
                        param.result = 0
                    }
                }
            })
        }
    }

    /** 6) 动态捕捉 SHealthMonitorMainActivity / SetupActivity（无论它位于哪个子包，首次加载即挂钩） */
    private fun hookDynamicActivities(cl: ClassLoader): Boolean = runHook("activityOnCreate") {
        val hookedClasses = HashSet<String>()
        XposedBridge.hookAllMethods(Activity::class.java, "onCreate", object : XC_MethodHook() {
            override fun beforeHookedMethod(param: MethodHookParam) {
                val cls = param.thisObject?.javaClass ?: return
                val name = cls.name
                if (name in hookedClasses) return
                when (cls.simpleName) {
                    "SHealthMonitorMainActivity" -> {
                        hookedClasses += name
                        hookMainActivityClass(cls)
                    }
                    "SHealthMonitorSetupActivity" -> {
                        hookedClasses += name
                        runHook("$name.noNet+noErr") {
                            XposedBridge.hookAllMethods(cls, "checkNoNetworkError", XC_MethodReplacement.returnConstant(null))
                            XposedBridge.hookAllMethods(cls, "showErrorDialog", XC_MethodReplacement.returnConstant(null))
                        }
                    }
                }
            }
        })
    }

    private fun hookMainActivityClass(cls: Class<*>) {
        runHook("${cls.name}.gates") {
            XposedBridge.hookAllMethods(cls, "checkSystem", XC_MethodReplacement.returnConstant(null))
            XposedBridge.hookAllMethods(cls, "updateVersionCheck", XC_MethodReplacement.returnConstant(null))
            for (m in cls.declaredMethods) {
                if (m.name == "isScreenLockEnabled") {
                    val retType = m.returnType
                    val rep = when {
                        retType == Boolean::class.javaPrimitiveType || retType == Boolean::class.java -> true
                        retType.isEnum -> retType.enumConstants?.firstOrNull()
                        else -> runCatching { XposedHelpers.getStaticObjectField(retType, "a") }.getOrNull()
                    }
                    if (rep != null) {
                        XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(rep))
                    }
                }
            }
            XposedBridge.log("$TAG hooked MainActivity gates on ${cls.name}")
        }
    }

    /**
     * 7) 扫描 SHM 安装包 DEX，自动命中并 Hook：
     *    - SHealthMonitorMainActivity / SHealthMonitorSetupActivity / AppVersionCheckResponse
     *    - 混淆版 PackageValidator（静态/实例字段含 byte[][] 的证书/Root校验类）
     *    - util.* 下所有返回 SupportedType 的方法、大型国家列表检查方法、最低年龄 22->16 方法
     *    - ra.* / home.* 首页 Controller 列表方法（兜底挂载 BP + ECG2 + Sleep）
     */
    @Suppress("DEPRECATION")
    private fun scanAndHookShmDex(lpparam: LoadPackageParam): Int {
        val cl = lpparam.classLoader
        val apkPath = lpparam.appInfo?.sourceDir ?: return 0
        val supportedTypeCls = XposedHelpers.findClassIfExists(
            "com.samsung.android.shealthmonitor.util.CommonConstants\$SupportedType", cl
        )
        val supportedFirst = supportedTypeCls?.enumConstants?.firstOrNull()
            ?: supportedTypeCls?.let { runCatching { XposedHelpers.getStaticObjectField(it, "a") }.getOrNull() }

        var hooked = 0
        try {
            val dex = DexFile(apkPath)
            try {
                val entries = dex.entries()
                while (entries.hasMoreElements()) {
                    val clsName = entries.nextElement()
                    val isShmPkg = clsName.startsWith("com.samsung.android.shealthmonitor.")
                    val isShortHelper = clsName.startsWith("ra.") || clsName.startsWith("cj.")
                    if (!isShmPkg && !isShortHelper) continue
                    if (clsName.contains("$") && !clsName.endsWith("SupportedType")) continue

                    // 按类名精准快速过滤，避免加载无关 UI/ViewModel 类导致启动变慢
                    val interesting = clsName.endsWith("SHealthMonitorMainActivity") ||
                        clsName.endsWith("SHealthMonitorSetupActivity") ||
                        clsName.endsWith("AppVersionCheckResponse") ||
                        clsName.startsWith("com.samsung.android.shealthmonitor.util.") ||
                        clsName.contains("PackageValidator", ignoreCase = true) ||
                        clsName.contains("RootCheck", ignoreCase = true) ||
                        clsName.contains("SleepApnea", ignoreCase = true) ||
                        clsName == "ra.b" ||
                        clsName == "cj.n"
                    if (!interesting) continue

                    val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue

                    when {
                        cls.simpleName == "SHealthMonitorMainActivity" -> {
                            hookMainActivityClass(cls); hooked++
                        }
                        cls.simpleName == "SHealthMonitorSetupActivity" -> {
                            if (runHook("$clsName.noNet+noErr") {
                                    XposedBridge.hookAllMethods(cls, "checkNoNetworkError", XC_MethodReplacement.returnConstant(null))
                                    XposedBridge.hookAllMethods(cls, "showErrorDialog", XC_MethodReplacement.returnConstant(null))
                                }) hooked++
                        }
                        cls.simpleName == "AppVersionCheckResponse" -> {
                            if (hookVersionResponse(cls)) hooked++
                        }
                        clsName == "ra.b" -> {
                            hooked += hookControllerListClass(cls, cl)
                        }
                        clsName == "cj.n" -> {
                            // 呼吸暂停最低年龄 (22/18 -> 16)
                            runHook("cj.n.age") {
                                for (m in cls.declaredMethods) {
                                    if (m.parameterCount == 0 && m.returnType == Int::class.javaPrimitiveType) {
                                        XposedBridge.hookMethod(m, object : XC_MethodHook() {
                                            override fun afterHookedMethod(param: MethodHookParam) {
                                                val v = param.result as? Int ?: return
                                                if (v == 22 || v == 18) param.result = 16
                                            }
                                        })
                                        hooked++
                                    }
                                }
                            }
                        }
                        else -> {
                            hooked += inspectUtilOrValidatorClass(cls, supportedTypeCls, supportedFirst)
                        }
                    }
                }
            } finally {
                runCatching { dex.close() }
            }
        } catch (t: Throwable) {
            XposedBridge.log("$TAG dex scan error: $t")
        }
        return hooked
    }

    private fun hookVersionResponse(cls: Class<*>): Boolean = runHook("${cls.name}.ver") {
        XposedBridge.hookAllMethods(cls, "isResponseFailed", XC_MethodReplacement.returnConstant(false))
        XposedBridge.hookAllMethods(cls, "isUpdateNeeded", XC_MethodReplacement.returnConstant(false))
        XposedBridge.hookAllMethods(cls, "getVersionName", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if ((param.result as? String).isNullOrBlank()) param.result = "1.5.2.009"
            }
        })
        XposedBridge.hookAllMethods(cls, "getVersionCode", object : XC_MethodHook() {
            override fun afterHookedMethod(param: MethodHookParam) {
                if ((param.result as? String).isNullOrBlank()) param.result = "1502009"
            }
        })
    }

    private fun inspectUtilOrValidatorClass(
        cls: Class<*>,
        supportedTypeCls: Class<*>?,
        supportedFirst: Any?
    ): Int {
        var count = 0
        val clsName = cls.name

        // A) 检测混淆版 PackageValidator（拥有 byte[][] 字段或名称含 PackageValidator/RootCheck）
        val hasByte2DField = cls.declaredFields.any { f ->
            f.type == Array<ByteArray>::class.java
        }
        if (hasByte2DField || clsName.contains("PackageValidator", ignoreCase = true) || clsName.contains("RootCheck", ignoreCase = true)) {
            runHook("pkgValidator.$clsName") {
                for (m in cls.declaredMethods) {
                    if (m.returnType == Boolean::class.javaPrimitiveType || m.returnType == Boolean::class.java) {
                        XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(false))
                        count++
                    }
                }
                XposedBridge.log("$TAG bypassed PackageValidator/Root class: $clsName (byte[][]=$hasByte2DField)")
            }
            return count
        }

        // B) 返回 SupportedType 的全部地区/MCC/CSC 检查方法 -> SUPPORTED (.a)
        if (supportedTypeCls != null && supportedFirst != null) {
            for (m in cls.declaredMethods) {
                if (m.returnType == supportedTypeCls && m.name != "valueOf" && m.name != "values") {
                    if (runHook("$clsName.${m.name}->SupportedType") {
                            XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(supportedFirst))
                        }) count++
                }
            }
        }

        // C) 精准匹配 SHM 1.5.3.011 util.o 及跨版本国家白名单类（静态 String[] 含 "KR"/"BH"/"DE" 等）
        var isCountryUtilClass = clsName == "com.samsung.android.shealthmonitor.util.o"
        val ecgOnlyFields = mutableListOf<java.lang.reflect.Field>()
        for (f in cls.declaredFields) {
            if (!Modifier.isStatic(f.modifiers) || f.type != Array<String>::class.java) continue
            runCatching {
                f.isAccessible = true
                @Suppress("UNCHECKED_CAST")
                val arr = f.get(null) as? Array<String> ?: return@runCatching
                if (arr.size >= 15 && ("BH" in arr || "KR" in arr) && ("DE" in arr || "GB" in arr)) {
                    isCountryUtilClass = true
                }
                // 仅 ECG1（无 IHRN）的 4-8 国限制列表：含 CN + RS/TR/LI
                if (arr.size in 3..10 && "CN" in arr && ("RS" in arr || "TR" in arr || "LI" in arr)) {
                    ecgOnlyFields += f
                }
            }
        }

        if (isCountryUtilClass) {
            // 清空 ECG1-only 限制数组，使 CN 直接走 ECG2 + IHRN
            for (f in ecgOnlyFields) {
                runCatching {
                    f.isAccessible = true
                    f.set(null, emptyArray<String>())
                    count++
                    XposedBridge.log("$TAG cleared ECG1-only array ${clsName}.${f.name}")
                }
            }

            // 1.5.3.011 实证核心方法：BP(Q) / ECG2+IHRN(Y) / Apnea(g0, i0) / Age(c0)
            if (clsName == "com.samsung.android.shealthmonitor.util.o") {
                for (mn in listOf("Q", "Y", "g0", "i0")) {
                    runCatching {
                        val m = cls.getDeclaredMethod(mn)
                        if (m.returnType == Boolean::class.javaPrimitiveType && Modifier.isStatic(m.modifiers)) {
                            XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(true))
                            count++
                        }
                    }
                }
                runCatching {
                    val c0 = cls.getDeclaredMethod("c0", Int::class.javaPrimitiveType)
                    if (c0.returnType == Boolean::class.javaPrimitiveType) {
                        XposedBridge.hookMethod(c0, object : XC_MethodHook() {
                            override fun beforeHookedMethod(param: MethodHookParam) {
                                val age = param.args[0] as? Int ?: return
                                if (age > 16) param.args[0] = 16
                            }
                        })
                        count++
                    }
                }
            }
            // 同时对任意版本中按单 String 国家码校验支持的方法：例如 util.U(country, list) 或 countryCheck(String)
            for (m in cls.declaredMethods) {
                if (!Modifier.isStatic(m.modifiers) || m.returnType != Boolean::class.javaPrimitiveType) continue
                val n = m.name.lowercase()
                if (n.contains("supportedcountry") || n.contains("supportbp") || n.contains("supportecg") ||
                    n.contains("supportsleep") || n.contains("sleepapnea")
                ) {
                    if (runHook("$clsName.${m.name}->true") {
                            XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(true))
                        }) count++
                }
            }
        }

        // D) 任何类中的 isPhoneSupportSleepApnea -> true
        for (m in cls.declaredMethods) {
            if (m.returnType == Boolean::class.javaPrimitiveType &&
                m.name.contains("isPhoneSupportSleepApnea", ignoreCase = true)
            ) {
                if (runHook("$clsName.${m.name}") {
                        XposedBridge.hookMethod(m, XC_MethodReplacement.returnConstant(true))
                    }) count++
            }
        }

        return count
    }

    private fun hookControllerListClass(cls: Class<*>, cl: ClassLoader): Int {
        var count = 0
        val hasSleepCtrl = XposedHelpers.findClassIfExists(SLEEP_CTRL, cl) != null
        val hasEcg2Ctrl = XposedHelpers.findClassIfExists(ECG2_CTRL, cl) != null
        runHook("homeTabs.${cls.name}") {
            for (m in cls.declaredMethods) {
                if (m.parameterCount == 0 && Modifier.isStatic(m.modifiers) &&
                    ArrayList::class.java.isAssignableFrom(m.returnType)
                ) {
                    XposedBridge.hookMethod(m, object : XC_MethodHook() {
                        override fun afterHookedMethod(param: MethodHookParam) {
                            @Suppress("UNCHECKED_CAST")
                            val list = param.result as? ArrayList<Any?> ?: return
                            val isCtrlList = list.isEmpty() || list.any {
                                (it as? String)?.startsWith("com.samsung.android.shealthmonitor.") == true
                            }
                            if (!isCtrlList) return
                            if (!list.contains(BP_CTRL)) list.add(0, BP_CTRL)
                            if (hasEcg2Ctrl && list.contains(ECG_CTRL) && !list.contains(ECG2_CTRL)) list.remove(ECG_CTRL)
                            if (!list.contains(ECG_CTRL) && !list.contains(IHRN_CTRL) && !list.contains(ECG2_CTRL)) {
                                list.add(if (hasEcg2Ctrl) ECG2_CTRL else IHRN_CTRL)
                            }
                            if (hasSleepCtrl && !list.contains(SLEEP_CTRL)) list.add(SLEEP_CTRL)
                        }
                    })
                    count++
                }
            }
        }
        return count
    }

    private inline fun runHook(name: String, block: () -> Unit): Boolean = try {
        block()
        true
    } catch (t: Throwable) {
        XposedBridge.log("$TAG hook $name failed: $t")
        false
    }
}
