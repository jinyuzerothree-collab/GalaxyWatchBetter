package com.watchbetter.hook

import android.app.AppOpsManager
import android.content.Intent
import android.content.pm.ResolveInfo
import com.watchbetter.WatchBetterPrefs
import de.robv.android.xposed.XC_MethodHook
import de.robv.android.xposed.XposedBridge
import de.robv.android.xposed.XposedHelpers
import de.robv.android.xposed.callbacks.XC_LoadPackage.LoadPackageParam

/**
 * Wear OS 全局文件管理器与全部文件访问放行 Hook（`system_server` / `android` 进程，归属 WatchBetter）：
 * 1. AppsFilter 包可见性放行：让任意三方 App 都能发现 WatchBetter 与 MT 管理器；
 * 2. AppOps + StorageManagerService FUSE 放行：为 WatchBetter / MT 管理器在 Zygote fork 时直接挂载
 *    `MOUNT_EXTERNAL_FULL`，彻底根治运行时 `su appops` 无法重挂 FUSE 导致 `/sdcard` 为空或无权限；
 * 3. ComputerEngine / PMS 过滤 Wear OS 残废桩 `com.google.android.wearable.frameworkpackagestubs`，
 *    避免三方 App 调用 SAF (OPEN_DOCUMENT / GET_CONTENT / OPEN_DOCUMENT_TREE / CREATE_DOCUMENT) 时被系统桩拦截报错。
 */
object FilePickerHook {

    private const val TAG = "WatchBetter/FilePickerHook"
    private const val WEAR_STUB_PKG = "com.google.android.wearable.frameworkpackagestubs"

    private val ALWAYS_VISIBLE_PACKAGES = setOf(
        WatchBetterPrefs.MODULE_PKG,
        "bin.mt.plus",
        "bin.mt.plus.canary"
    )

    private val SAF_ACTIONS = setOf(
        Intent.ACTION_OPEN_DOCUMENT,
        Intent.ACTION_GET_CONTENT,
        Intent.ACTION_OPEN_DOCUMENT_TREE,
        Intent.ACTION_CREATE_DOCUMENT
    )

    fun handleSystemServer(lpparam: LoadPackageParam) {
        val cl = lpparam.classLoader
        var hookedCount = 0

        // 1) AppsFilter 包可见性放行
        for (clsName in listOf(
            "com.android.server.pm.AppsFilterBase",
            "com.android.server.pm.AppsFilterImpl",
            "com.android.server.pm.AppsFilter"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            hookedCount += XposedBridge.hookAllMethods(cls, "shouldFilterApplication", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val targetPkg = extractTargetPackageName(param.args) ?: return
                    if (targetPkg in ALWAYS_VISIBLE_PACKAGES) {
                        param.result = false
                    }
                }
            }).size
        }

        for (clsName in listOf(
            "com.android.server.pm.AppsFilterBase",
            "com.android.server.pm.AppsFilterImpl"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            hookedCount += XposedBridge.hookAllMethods(cls, "shouldFilterApplicationInternal", object : XC_MethodHook() {
                override fun beforeHookedMethod(param: MethodHookParam) {
                    val targetPkg = extractTargetPackageName(param.args) ?: return
                    if (targetPkg in ALWAYS_VISIBLE_PACKAGES) {
                        param.result = false
                    }
                }
            }).size
        }

        // 2) AppOpsService: 自动放行 OP_MANAGE_EXTERNAL_STORAGE (android:manage_external_storage)
        //    同时让 StorageManagerService 与 Environment.isExternalStorageManager() 遵循系统原版枚举升级为 FULL 挂载
        val opManageExt: Int = runCatching {
            XposedHelpers.callStaticMethod(
                AppOpsManager::class.java,
                "strOpToOp",
                "android:manage_external_storage"
            ) as? Int ?: 92
        }.getOrDefault(92)

        for (clsName in listOf(
            "com.android.server.appop.AppOpsService",
            "com.android.server.appop.AppOpsCheckingServiceImpl"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            for (methodName in listOf("checkOperation", "checkOperationRaw", "noteOperation", "checkOperationImpl")) {
                hookedCount += XposedBridge.hookAllMethods(cls, methodName, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val args = param.args
                        if (args.size < 3) return
                        val opCode = args[0] as? Int ?: return
                        if (opCode != opManageExt) return
                        val pkg = args.firstOrNull { it is String && it in ALWAYS_VISIBLE_PACKAGES } as? String
                            ?: return
                        if (pkg in ALWAYS_VISIBLE_PACKAGES) {
                            param.result = AppOpsManager.MODE_ALLOWED
                        }
                    }
                }).size
            }
        }

        // 3) StorageManagerService: 兜底将 FUSE 挂载模式提升至 Zygote.MOUNT_EXTERNAL_FULL
        val mountExternalFull = runCatching {
            val zygoteCls = XposedHelpers.findClass("com.android.internal.os.Zygote", cl)
            XposedHelpers.getStaticIntField(zygoteCls, "MOUNT_EXTERNAL_FULL")
        }.getOrDefault(6)

        val smsCls = XposedHelpers.findClassIfExists("com.android.server.storage.StorageManagerService", cl)
        if (smsCls != null) {
            for (methodName in listOf("getExternalStorageMountMode", "getMountMode", "getMountModeInternal")) {
                hookedCount += XposedBridge.hookAllMethods(smsCls, methodName, object : XC_MethodHook() {
                    override fun afterHookedMethod(param: MethodHookParam) {
                        val pkg = param.args.firstOrNull { it is String } as? String ?: return
                        if (pkg !in ALWAYS_VISIBLE_PACKAGES) return
                        val cur = param.result as? Int ?: return
                        // 仅当挂载级别低于 MOUNT_EXTERNAL_FULL（如 NONE=0 / DEFAULT=1 / LEGACY=4）时升级，不覆盖 PASS_THROUGH/ANDROID_WRITABLE
                        if (cur in 0 until mountExternalFull) {
                            param.result = mountExternalFull
                        }
                    }
                }).size
            }
            for (methodName in listOf("isExternalStorageManager", "hasExternalStorageAccess")) {
                hookedCount += XposedBridge.hookAllMethods(smsCls, methodName, object : XC_MethodHook() {
                    override fun beforeHookedMethod(param: MethodHookParam) {
                        val pkg = param.args.firstOrNull { it is String } as? String ?: return
                        if (pkg in ALWAYS_VISIBLE_PACKAGES) {
                            param.result = true
                        }
                    }
                }).size
            }
        }

        // 4) ComputerEngine / PMS: 从 SAF Intent 解析结果中剥离 Wear OS 残废桩，避免系统弹窗「无默认文件管理器」
        for (clsName in listOf(
            "com.android.server.pm.ComputerEngine",
            "com.android.server.pm.PackageManagerService"
        )) {
            val cls = XposedHelpers.findClassIfExists(clsName, cl) ?: continue
            hookedCount += XposedBridge.hookAllMethods(cls, "queryIntentActivitiesInternal", object : XC_MethodHook() {
                override fun afterHookedMethod(param: MethodHookParam) {
                    val intent = param.args.firstOrNull { it is Intent } as? Intent ?: return
                    if (intent.action !in SAF_ACTIONS) return
                    val rawList = param.result as? List<*> ?: return
                    if (rawList.isEmpty()) return
                    val infos = rawList.filterIsInstance<ResolveInfo>()
                    if (infos.size != rawList.size) return
                    val hasRealPicker = infos.any { ri ->
                        val p = ri.activityInfo?.packageName
                        p != null && p != WEAR_STUB_PKG
                    }
                    if (!hasRealPicker) return
                    val hasStub = infos.any { it.activityInfo?.packageName == WEAR_STUB_PKG }
                    if (!hasStub) return
                    val filtered = ArrayList<ResolveInfo>(infos.size)
                    val preferMt = WatchBetterPrefs.isEnabledHook(WatchBetterPrefs.KEY_FILE_PICKER_PREFER_MT, false)
                    val prioritized = infos.filter { it.activityInfo?.packageName != WEAR_STUB_PKG }
                        .sortedByDescending { ri ->
                            val p = ri.activityInfo?.packageName.orEmpty()
                            when {
                                preferMt && (p == "bin.mt.plus.canary" || p == "bin.mt.plus") -> 100
                                p == WatchBetterPrefs.MODULE_PKG -> 90
                                p == "bin.mt.plus.canary" || p == "bin.mt.plus" -> 80
                                else -> 10
                            }
                        }
                    filtered.addAll(prioritized)
                    param.result = filtered
                }
            }).size
        }

        XposedBridge.log("$TAG armed in system_server (hookedMethods=$hookedCount, opManageExt=$opManageExt, fullMode=$mountExternalFull)")
    }

    private fun extractTargetPackageName(args: Array<Any?>): String? {
        for (i in args.indices.reversed()) {
            val obj = args[i] ?: continue
            if (obj is Int || obj is Long || obj is Boolean || obj is String) continue
            val clsName = obj.javaClass.name
            if (clsName.contains("PackageSetting") || clsName.contains("PackageState")) {
                val pkg = runCatching {
                    XposedHelpers.callMethod(obj, "getPackageName") as? String
                }.getOrNull()
                if (!pkg.isNullOrBlank()) return pkg
            }
        }
        return null
    }
}
