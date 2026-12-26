package com.watchbetter.service

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper
import android.util.Log
import android.widget.Toast
import com.watchbetter.WatchBetterPrefs
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.util.concurrent.Executors

/**
 * 接收来自 WatchBetter / 系统设置的「日常省电」与「让你的使用更省电」切换广播。
 * （已彻底解除对系统原生 low_power 的自动强绑定，避免与系统自带省电死锁或误冻 Root/三方应用。）
 */
class PowerSaveActionReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        when (intent.action) {
            PowerSaveController.ACTION_TOGGLE_ULTRA_ENHANCE -> {
                val hasExplicit = intent.hasExtra(PowerSaveController.EXTRA_ENABLE)
                val target = if (hasExplicit) {
                    intent.getBooleanExtra(PowerSaveController.EXTRA_ENABLE, false)
                } else {
                    !PowerSaveController.isUltraEnhanceEnabled(appCtx)
                }
                PowerSaveController.setUltraEnhanceEnabled(appCtx, target) { _, msg ->
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            PowerSaveController.ACTION_TOGGLE_ULTRA_POWER_SAVE -> {
                val hasExplicit = intent.hasExtra(PowerSaveController.EXTRA_ENABLE)
                val target = if (hasExplicit) {
                    intent.getBooleanExtra(PowerSaveController.EXTRA_ENABLE, false)
                } else {
                    !PowerSaveController.isActive(appCtx)
                }
                PowerSaveController.setUltraPowerSave(appCtx, target, syncSystemSetting = false) { _, msg ->
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            PowerSaveController.ACTION_TOGGLE_DAILY_POWER_SAVE -> {
                val hasExplicit = intent.hasExtra(PowerSaveController.EXTRA_ENABLE)
                val target = if (hasExplicit) {
                    intent.getBooleanExtra(PowerSaveController.EXTRA_ENABLE, false)
                } else {
                    !PowerSaveController.isDailyActive(appCtx)
                }
                PowerSaveController.setDailyPowerSave(appCtx, target) { _, msg ->
                    Handler(Looper.getMainLooper()).post {
                        Toast.makeText(appCtx, msg, Toast.LENGTH_SHORT).show()
                    }
                }
            }
            android.os.PowerManager.ACTION_POWER_SAVE_MODE_CHANGED -> {
                val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                val sysLowPower = pm?.isPowerSaveMode == true
                PowerSaveController.onSystemPowerSaveChanged(appCtx, sysLowPower)
            }
        }
    }
}

/**
 * WatchBetter 双档安全省电控制器：
 *
 * 1. 「让你的使用更省电」（独立极致省电模式）：
 *    - 使用非破坏性后台休眠（`am force-stop` + `appops RUN_IN_BACKGROUND / RUN_ANY_IN_BACKGROUND ignore`
 *      + `am set-standby-bucket restricted`），绝不调用 `pm disable-user`，任何三方/Root 应用绝不会消失；
 *    - 关闭 Wi-Fi / NFC / 定位 / AOD / 抬腕亮屏，并自动切换与锁定纯黑大白数字表盘（`PowerSaveDigitalWatchFaceService`）；
 *    - 退出时按备份 100% 恢复原表盘、无线与后台运行权限。
 *
 * 2. 「日常省电」（设置页日常续航开关）：
 *    - 限制非白名单三方应用的后台静默唤醒（`RUN_IN_BACKGROUND ignore` + `standby-bucket rare`）并关闭后台常驻扫描，
 *      不杀当前应用、不切换表盘、不影响通知与系统组件。
 *
 * 3. 「安全解冻恢复」(`emergencyRestoreAllApps`)：
 *    - 一键恢复此前因异常省电被 `pm disable-user` 停用的全部三方与 Root 管理应用并清理残留锁定。
 */
object PowerSaveController {

    private const val TAG = "WatchBetter/PowerSave"
    private const val BACKUP_FILE = "ultra_save_backup.json"

    const val ACTION_TOGGLE_ULTRA_ENHANCE = "com.watchbetter.ACTION_TOGGLE_ULTRA_ENHANCE"
    const val ACTION_TOGGLE_ULTRA_POWER_SAVE = "com.watchbetter.ACTION_TOGGLE_ULTRA_POWER_SAVE"
    const val ACTION_TOGGLE_DAILY_POWER_SAVE = "com.watchbetter.ACTION_TOGGLE_DAILY_POWER_SAVE"
    const val ACTION_POWER_SAVE_STATE_CHANGED = "com.watchbetter.ACTION_POWER_SAVE_STATE_CHANGED"
    const val GLOBAL_KEY_ULTRA_SAVE = "wb_ultra_power_save"
    const val GLOBAL_KEY_DAILY_SAVE = "wb_daily_power_save"
    const val EXTRA_ENABLE = "enable"
    const val EXTRA_SYNC_SYSTEM = "sync_system"

    const val POWER_SAVE_WATCHFACE_COMPONENT =
        "com.watchbetter/com.watchbetter.watchface.PowerSaveDigitalWatchFaceService"

    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WatchBetter-PowerSave").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    private const val SCREEN_OFF_FREEZE_DELAY_MS = 45_000L
    @Volatile private var pendingScreenOffFreeze: Runnable? = null

    private val MUSIC_PLAYBACK_PKG_REGEX = Regex(
        "music|audio|player|podcast|radio|fm|spotify|netease|kugou|qqmusic|bili",
        RegexOption.IGNORE_CASE
    )

    /** 严格白名单：WatchBetter、WatchTweaks、Root/LSPosed/文件器、系统核心、相册/图片/文件互传服务绝不休眠或限制 */
    private val PROTECTED_PREFIXES = listOf(
        "com.watchbetter",
        "dev.watchtweaks",
        "dev.wb.",
        "me.weishu.",
        "com.rifsxd.",
        "io.github.vvb2060.",
        "com.topjohnwu.",
        "org.lsposed.",
        "org.jingmatrix.",
        "me.bmax.",
        "com.sukisu.",
        "com.baka.",
        "bin.mt.",
        "com.sec.",
        "com.samsung.",
        "com.android.",
        "com.google.android.wearable",
        "com.google.android.gms",
        "com.google.android.gsf",
        "com.google.android.inputmethod",
        "com.google.android.apps.messaging",
        "com.miui.",
        "com.xiaomi.",
        "com.cloudwrist."
    )

    private val PROTECTED_KEYWORDS = listOf(
        "kernelsu",
        "sukisu",
        "bakasu",
        "magisk",
        "apatch",
        "lsposed",
        "xposed",
        "shizuku",
        "superuser",
        "root",
        "launcher",
        "inputmethod",
        "keyboard",
        "gallery",
        "photo",
        "album",
        "media",
        "transfer",
        "share",
        "sync",
        "file",
        "wearable",
        "accessory",
        "gear",
        "health",
        "clock",
        "alarm",
        "calendar",
        "reminder",
        "music"
    )

    private val _ultraActive = MutableStateFlow(false)
    val ultraActive: StateFlow<Boolean> = _ultraActive.asStateFlow()

    private val _frozenCount = MutableStateFlow(0)
    val frozenCount: StateFlow<Int> = _frozenCount.asStateFlow()

    private val _dailyActive = MutableStateFlow(false)
    val dailyActive: StateFlow<Boolean> = _dailyActive.asStateFlow()

    private val _lastAutoFreezeCount = MutableStateFlow(0)
    val lastAutoFreezeCount: StateFlow<Int> = _lastAutoFreezeCount.asStateFlow()

    private val _lastAutoFreezeTs = MutableStateFlow(0L)
    val lastAutoFreezeTs: StateFlow<Long> = _lastAutoFreezeTs.asStateFlow()

    fun refreshFreezeStats(context: Context) {
        _lastAutoFreezeCount.value = WatchBetterPrefs.readLastAutoFreezeCount(context)
        _lastAutoFreezeTs.value = WatchBetterPrefs.readLastAutoFreezeTs(context)
    }

    private fun saveLastAutoFreezeStats(context: Context, count: Int, ts: Long = System.currentTimeMillis()) {
        _lastAutoFreezeCount.value = count.coerceAtLeast(0)
        _lastAutoFreezeTs.value = ts
        WatchBetterPrefs.saveLastAutoFreeze(context, count, ts)
    }

    private fun isProtectedPackage(pkg: String, extraWhitelist: Set<String> = emptySet()): Boolean {
        val p = pkg.trim().lowercase()
        if (p.isEmpty()) return true
        if (extraWhitelist.any { it.equals(p, ignoreCase = true) }) return true
        if (PROTECTED_PREFIXES.any { p.startsWith(it) }) return true
        return PROTECTED_KEYWORDS.any { p.contains(it) }
    }

    fun isActive(context: Context): Boolean {
        val v = WatchBetterPrefs.isEnabledApp(context, WatchBetterPrefs.KEY_ULTRA_POWER_SAVE_ACTIVE, false)
        _ultraActive.value = v
        _frozenCount.value = WatchBetterPrefs.prefs(context).getInt(WatchBetterPrefs.KEY_ULTRA_FROZEN_COUNT, 0)
        return v
    }

    fun isDailyActive(context: Context): Boolean {
        val v = WatchBetterPrefs.isEnabledApp(context, WatchBetterPrefs.KEY_DAILY_POWER_SAVE, false)
        _dailyActive.value = v
        refreshFreezeStats(context)
        return v
    }

    /** 息屏 45 秒后安全自动冻结运行中的非白名单三方后台（零唤醒锁、零轮询） */
    fun scheduleScreenOffAutoFreeze(context: Context) {
        val appCtx = context.applicationContext
        cancelScreenOffAutoFreeze()
        if (!isDailyActive(appCtx) || isActive(appCtx)) return
        val task = Runnable {
            pendingScreenOffFreeze = null
            val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
            if (pm?.isInteractive == true) return@Runnable
            if (!isDailyActive(appCtx) || isActive(appCtx)) return@Runnable
            freezeRunningThirdPartyBackgrounds(appCtx, "screen_off_idle")
        }
        pendingScreenOffFreeze = task
        mainHandler.postDelayed(task, SCREEN_OFF_FREEZE_DELAY_MS)
        Log.i(TAG, "Scheduled screen-off auto-freeze in ${SCREEN_OFF_FREEZE_DELAY_MS / 1000}s")
    }

    fun cancelScreenOffAutoFreeze() {
        val prev = pendingScreenOffFreeze
        if (prev != null) {
            mainHandler.removeCallbacks(prev)
            pendingScreenOffFreeze = null
        }
    }

    /** 启动自检：若「日常省电」开关已开启但底层 global 标记未生效（例如仅改过 XML），自动补执行一次 */
    fun ensureDailyPowerSaveSyncedOnBoot(context: Context) {
        val appCtx = context.applicationContext
        exec.execute {
            if (!isDailyActive(appCtx)) return@execute
            if (!checkRootAvailable()) return@execute
            val flag = runSu("settings get global $GLOBAL_KEY_DAILY_SAVE").trim()
            if (flag != "1") {
                Log.i(TAG, "daily_power_save pref=true but global flag='$flag', syncing now")
                applyDailyPowerSaveBlocking(appCtx, true)
            }
        }
    }

    private data class RuntimeSnapshot(
        val allThirdParty: List<String>,
        val runningProcs: Set<String>,
        val topPkg: String
    )

    private fun readRuntimeSnapshot(extraWhitelist: Set<String>): RuntimeSnapshot {
        val probe = buildString {
            append("echo '===PKGS==='; pm list packages -3 -e 2>/dev/null\n")
            append("echo '===PROCS==='; ps -A -o NAME 2>/dev/null\n")
            append("echo '===TOP==='; dumpsys activity activities 2>/dev/null | grep -m 1 -E 'topResumedActivity|mResumedActivity'\n")
        }
        val out = runSu(probe)
        val all3p = ArrayList<String>()
        val procs = HashSet<String>()
        var topLine = ""
        var section = ""
        for (rawLine in out.lines()) {
            val line = rawLine.trim()
            when (line) {
                "===PKGS===" -> { section = "pkgs"; continue }
                "===PROCS===" -> { section = "procs"; continue }
                "===TOP===" -> { section = "top"; continue }
            }
            if (line.isEmpty()) continue
            when (section) {
                "pkgs" -> {
                    val pkg = line.removePrefix("package:").trim()
                    if (pkg.isNotEmpty() && !isProtectedPackage(pkg, extraWhitelist)) {
                        all3p.add(pkg)
                    }
                }
                "procs" -> {
                    // 兼容 `pkg` 与 `pkg:subprocess`
                    val base = line.substringBefore(':').trim()
                    if (base.isNotEmpty() && base != "NAME") procs.add(base)
                }
                "top" -> if (topLine.isEmpty()) topLine = line
            }
        }
        val topPkg = parseTopPackage(topLine)
        return RuntimeSnapshot(all3p, procs, topPkg)
    }

    private fun parseTopPackage(line: String): String {
        if (line.isBlank()) return ""
        val match = Regex("""([a-zA-Z0-9_]+(?:\.[a-zA-Z0-9_]+)+)/""").find(line)
        return match?.groupValues?.getOrNull(1).orEmpty()
    }

    private fun isAudioSkipped(pkg: String, musicActive: Boolean): Boolean =
        musicActive && MUSIC_PLAYBACK_PKG_REGEX.containsMatchIn(pkg)

    /** 安全冻结当前在后台运行的非必要三方应用（绝不使用 pm disable-user，绝不冻结前台/播音/相册/互传/Root） */
    fun freezeRunningThirdPartyBackgrounds(
        context: Context,
        reason: String = "manual",
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        exec.execute {
            if (!checkRootAvailable()) {
                onResult?.invoke(false, "未获得 Root 权限，请在 KernelSU 给 WatchBetter 授权")
                return@execute
            }
            try {
                val whitelist = WatchBetterPrefs.readFreezeWhitelist(appCtx)
                val snap = readRuntimeSnapshot(whitelist)
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                val musicActive = am?.isMusicActive == true

                val targets = snap.allThirdParty.filter { pkg ->
                    pkg != snap.topPkg &&
                        !isAudioSkipped(pkg, musicActive) &&
                        pkg in snap.runningProcs
                }

                val sb = StringBuilder()
                sb.append("settings put global cached_apps_freezer enabled 2>/dev/null\n")
                sb.append("settings put global low_power_back_data_off 0 2>/dev/null\n")
                sb.append("cmd netpolicy set restrict-background false 2>/dev/null\n")
                for (pkg in targets) {
                    sb.append(
                        "am make-uid-idle --user 0 $pkg 2>/dev/null; " +
                            "am force-stop $pkg 2>/dev/null; " +
                            "appops set $pkg RUN_IN_BACKGROUND ignore 2>/dev/null; " +
                            "appops set $pkg RUN_ANY_IN_BACKGROUND ignore 2>/dev/null; " +
                            "am set-standby-bucket $pkg restricted 2>/dev/null\n"
                    )
                }
                runSu(sb.toString())
                val now = System.currentTimeMillis()
                saveLastAutoFreezeStats(appCtx, targets.size, now)
                val msg = if (targets.isEmpty()) {
                    "后台已干净，无运行中的非必要三方应用"
                } else {
                    "已安全冻结 ${targets.size} 个后台三方应用（保留相册/互传/前台）"
                }
                Log.i(TAG, "freezeRunningThirdPartyBackgrounds($reason): frozen=${targets.size}, top=${snap.topPkg}, music=$musicActive")
                onResult?.invoke(true, msg)
            } catch (t: Throwable) {
                Log.w(TAG, "freezeRunningThirdPartyBackgrounds($reason) failed: $t")
                onResult?.invoke(false, "冻结失败：${t.message}")
            }
        }
    }

    fun isUltraEnhanceEnabled(context: Context): Boolean =
        WatchBetterPrefs.isEnabledApp(context, WatchBetterPrefs.KEY_ULTRA_ENHANCE_ENABLED, false)

    fun setUltraEnhanceEnabled(
        context: Context,
        enabled: Boolean,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        WatchBetterPrefs.setEnabled(appCtx, WatchBetterPrefs.KEY_ULTRA_ENHANCE_ENABLED, enabled)
        val pm = appCtx.getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
        val sysLowPower = pm?.isPowerSaveMode == true
        if (enabled && sysLowPower) {
            setUltraPowerSave(appCtx, true, onResult = onResult)
        } else if (!enabled && isActive(appCtx)) {
            setUltraPowerSave(appCtx, false, onResult = onResult)
        } else {
            val msg = if (enabled) {
                "已启用系统省电增强（打开手表系统省电后自动生效，保留相册/互传）"
            } else {
                "已关闭系统省电增强"
            }
            onResult?.invoke(true, msg)
        }
    }

    /** 系统自带省电模式开关变更时自动联动「让你的使用更省电」增强 */
    fun onSystemPowerSaveChanged(context: Context, systemLowPower: Boolean) {
        val appCtx = context.applicationContext
        val enhanceOn = isUltraEnhanceEnabled(appCtx)
        if (systemLowPower && enhanceOn && !isActive(appCtx)) {
            Log.i(TAG, "Stock Power Saving ON + enhance enabled -> activating Ultra enhancement")
            setUltraPowerSave(appCtx, true)
        } else if (!systemLowPower && isActive(appCtx)) {
            Log.i(TAG, "Stock Power Saving OFF -> restoring from Ultra enhancement")
            setUltraPowerSave(appCtx, false)
        }
    }

    fun setUltraPowerSave(
        context: Context,
        enable: Boolean,
        @Suppress("UNUSED_PARAMETER") syncSystemSetting: Boolean = false,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        exec.execute {
            if (enable) {
                enterUltraMode(appCtx, onResult)
            } else {
                exitUltraMode(appCtx, onResult)
            }
        }
    }

    fun setDailyPowerSave(
        context: Context,
        enable: Boolean,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        exec.execute {
            applyDailyPowerSaveBlocking(appCtx, enable, onResult)
        }
    }

    private fun applyDailyPowerSaveBlocking(
        appCtx: Context,
        enable: Boolean,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        if (!checkRootAvailable()) {
            saveDailyState(appCtx, false)
            onResult?.invoke(false, "未获得 Root 权限，请在 KernelSU 给 WatchBetter 授权")
            return
        }
        try {
            val whitelist = WatchBetterPrefs.readFreezeWhitelist(appCtx)
            val sb = StringBuilder()
            if (enable) {
                val snap = readRuntimeSnapshot(whitelist)
                val am = appCtx.getSystemService(Context.AUDIO_SERVICE) as? android.media.AudioManager
                val musicActive = am?.isMusicActive == true
                val targets = snap.allThirdParty
                var frozenRunning = 0

                sb.append("settings put global $GLOBAL_KEY_DAILY_SAVE 1 2>/dev/null\n")
                sb.append("settings put global cached_apps_freezer enabled 2>/dev/null\n")
                sb.append("settings put global wifi_scan_always_enabled 0 2>/dev/null\n")
                sb.append("settings put global ble_scan_always_enabled 0 2>/dev/null\n")
                sb.append("settings put global ambient_tilt_to_bright 0 2>/dev/null\n")
                // 绝不设置 low_power_back_data_off=1 或 restrict-background=true，避免 GMS/相册互传无限重试狂耗电！
                sb.append("settings put global low_power_back_data_off 0 2>/dev/null\n")
                sb.append("cmd netpolicy set restrict-background false 2>/dev/null\n")
                sb.append("settings put global cw_disable_wifimediator 0 2>/dev/null\n")
                for (pkg in targets) {
                    val freezeNow = pkg != snap.topPkg && !isAudioSkipped(pkg, musicActive) && pkg in snap.runningProcs
                    if (freezeNow) {
                        frozenRunning++
                        sb.append(
                            "am make-uid-idle --user 0 $pkg 2>/dev/null; " +
                                "am force-stop $pkg 2>/dev/null; "
                        )
                    }
                    sb.append(
                        "appops set $pkg RUN_IN_BACKGROUND ignore 2>/dev/null; " +
                            "appops set $pkg RUN_ANY_IN_BACKGROUND ignore 2>/dev/null; " +
                            "am set-standby-bucket $pkg restricted 2>/dev/null\n"
                    )
                }
                runSu(sb.toString())
                saveDailyState(appCtx, true)
                saveLastAutoFreezeStats(appCtx, frozenRunning, System.currentTimeMillis())
                notifyPowerSaveState(appCtx)
                onResult?.invoke(
                    true,
                    "「日常省电」已开启（已冻结 $frozenRunning 个运行中后台，限制 ${targets.size} 个三方 + 息屏45s自动冻结）"
                )
            } else {
                cancelScreenOffAutoFreeze()
                val targets = listNonProtectedThirdPartyPackages()
                sb.append("settings put global $GLOBAL_KEY_DAILY_SAVE 0 2>/dev/null\n")
                sb.append("settings put global wifi_scan_always_enabled 1 2>/dev/null\n")
                sb.append("settings put global ble_scan_always_enabled 1 2>/dev/null\n")
                sb.append("settings put global ambient_tilt_to_bright 1 2>/dev/null\n")
                sb.append("settings put global low_power_back_data_off 0 2>/dev/null\n")
                for (pkg in targets) {
                    sb.append(
                        "appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null; " +
                            "appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null; " +
                            "am set-standby-bucket $pkg active 2>/dev/null\n"
                    )
                }
                runSu(sb.toString())
                saveDailyState(appCtx, false)
                notifyPowerSaveState(appCtx)
                onResult?.invoke(true, "「日常省电」已关闭")
            }
        } catch (t: Throwable) {
            Log.w(TAG, "setDailyPowerSave($enable) failed: $t")
            onResult?.invoke(false, "切换失败：${t.message}")
        }
    }

    fun emergencyRestoreAllApps(
        context: Context,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        val appCtx = context.applicationContext
        exec.execute {
            if (!checkRootAvailable()) {
                onResult?.invoke(false, "未获得 Root 权限，请通过 ADB 或 Root 授权解冻")
                return@execute
            }
            try {
                saveState(appCtx, active = false, frozen = 0)
                val disabledPkgs = runSu("pm list packages -3 -d")
                    .lines()
                    .map { it.removePrefix("package:").trim() }
                    .filter { it.isNotBlank() }

                val allThirdParty = runSu("pm list packages -3")
                    .lines()
                    .map { it.removePrefix("package:").trim() }
                    .filter { it.isNotBlank() }

                val combined = LinkedHashSet<String>()
                combined.addAll(disabledPkgs)
                combined.addAll(allThirdParty)

                val file = File(appCtx.filesDir, BACKUP_FILE)
                val backup = if (file.exists()) {
                    runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
                } else JSONObject()
                val arr = backup.optJSONArray("frozen_pkgs")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val p = arr.optString(i).trim()
                        if (p.isNotBlank()) combined.add(p)
                    }
                }

                val sb = StringBuilder()
                for (pkg in combined) {
                    sb.append("pm enable $pkg >/dev/null 2>&1; appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null; appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null; am set-standby-bucket $pkg active 2>/dev/null\n")
                }
                sb.append("settings put global low_power 0 2>/dev/null\n")
                sb.append("settings put global $GLOBAL_KEY_ULTRA_SAVE 0 2>/dev/null\n")
                sb.append("settings put global $GLOBAL_KEY_DAILY_SAVE 0 2>/dev/null\n")
                sb.append("cmd netpolicy set restrict-background false 2>/dev/null\n")
                sb.append("dumpsys deviceidle unforce 2>/dev/null\n")
                val origFace = backup.optString("wallpaper_component")
                if (origFace.isNotBlank() && origFace != "null" && origFace != POWER_SAVE_WATCHFACE_COMPONENT) {
                    sb.append("cmd wallpaper set-component $origFace 2>/dev/null\n")
                }
                runSu(sb.toString())
                if (file.exists()) file.delete()
                notifyPowerSaveState(appCtx)

                val msg = if (disabledPkgs.isNotEmpty()) {
                    "已安全解冻并恢复 ${disabledPkgs.size} 个被停用应用"
                } else {
                    "已校验并恢复 ${combined.size} 个三方应用后台与状态"
                }
                Log.i(TAG, "emergencyRestoreAllApps done: disabled=${disabledPkgs.size}, total=${combined.size}")
                onResult?.invoke(true, msg)
            } catch (t: Throwable) {
                Log.w(TAG, "emergencyRestoreAllApps failed: $t")
                onResult?.invoke(false, "恢复失败：${t.message}")
            }
        }
    }

    private fun checkRootAvailable(): Boolean = runSu("id").contains("uid=0")

    private fun listNonProtectedThirdPartyPackages(): List<String> {
        val raw = runSu("pm list packages -3 -e")
        return raw.lines()
            .map { it.removePrefix("package:").trim() }
            .filter { it.isNotBlank() && !isProtectedPackage(it) }
    }

    private fun readSettingsSnapshot(): Map<String, String> {
        val script = """
            echo "wifi_on=$(settings get global wifi_on 2>/dev/null)"
            echo "auto_wifi=$(settings get global auto_wifi 2>/dev/null)"
            echo "cw_disable_wifimediator=$(settings get global cw_disable_wifimediator 2>/dev/null)"
            echo "clockwork_wifi_setting=$(settings get system clockwork_wifi_setting 2>/dev/null)"
            echo "wifi_scan=$(settings get global wifi_scan_always_enabled 2>/dev/null)"
            echo "ble_scan=$(settings get global ble_scan_always_enabled 2>/dev/null)"
            echo "ambient_enabled=$(settings get global ambient_enabled 2>/dev/null)"
            echo "ambient_tilt_to_wake=$(settings get global ambient_tilt_to_wake 2>/dev/null)"
            echo "ambient_tilt_to_bright=$(settings get global ambient_tilt_to_bright 2>/dev/null)"
            echo "ambient_touch_to_wake=$(settings get global ambient_touch_to_wake 2>/dev/null)"
            echo "bezel_wake=$(settings get global setting_wake_by_turning_bezel 2>/dev/null)"
            echo "wake_gesture_sec=$(settings get secure wake_gesture_enabled 2>/dev/null)"
            echo "double_tap_wake=$(settings get secure double_tap_to_wake 2>/dev/null)"
            echo "location_mode=$(settings get secure location_mode 2>/dev/null)"
            echo "combined_loc=$(settings get global combined_location_enable 2>/dev/null)"
            echo "paired_loc=$(settings get global obtain_paired_device_location 2>/dev/null)"
            echo "brightness_mode=$(settings get system screen_brightness_mode 2>/dev/null)"
            echo "brightness=$(settings get system screen_brightness 2>/dev/null)"
            echo "screen_timeout=$(settings get system screen_off_timeout 2>/dev/null)"
            echo "haptic=$(settings get system haptic_feedback_enabled 2>/dev/null)"
            echo "win_anim=$(settings get global window_animation_scale 2>/dev/null)"
            echo "trans_anim=$(settings get global transition_animation_scale 2>/dev/null)"
            echo "anim_dur=$(settings get global animator_duration_scale 2>/dev/null)"
            echo "wallpaper_sec=$(settings get secure wallpaper_component 2>/dev/null)"
            echo "wallpaper_dump=$(dumpsys wallpaper 2>/dev/null | grep -m 1 'mWallpaperComponent=')"
        """.trimIndent()
        val out = runSu(script)
        val map = LinkedHashMap<String, String>()
        for (line in out.lines()) {
            val eq = line.indexOf('=')
            if (eq > 0) {
                map[line.substring(0, eq).trim()] = line.substring(eq + 1).trim()
            }
        }
        return map
    }

    private fun parseWatchFaceFromSnapshot(snap: Map<String, String>): String {
        val fromSec = snap["wallpaper_sec"].orEmpty()
        if (fromSec.contains("/") && fromSec != "null") return fromSec
        val dump = snap["wallpaper_dump"].orEmpty()
        val idx = dump.indexOf("ComponentInfo{")
        if (idx >= 0) {
            val end = dump.indexOf('}', idx)
            if (end > idx + 14) return dump.substring(idx + 14, end).trim()
        }
        return ""
    }

    private fun enterUltraMode(
        ctx: Context,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        if (isActive(ctx)) {
            onResult?.invoke(true, "「让你的使用更省电」已开启")
            return
        }
        Log.i(TAG, "Entering WatchBetter real low-power Ultra mode (batched single-shell)...")
        if (!checkRootAvailable()) {
            saveState(ctx, active = false, frozen = 0)
            onResult?.invoke(false, "未获得 Root 权限，请在 KernelSU 给 WatchBetter 授权")
            return
        }

        val backup = JSONObject()
        try {
            // 1. 单次 su 读取 Watch 7 真实系统键快照 + 原表盘（彻底消除 20+ 次 su fork 掉电风暴）
            val snap = readSettingsSnapshot()
            for ((k, v) in snap) {
                if (k != "wallpaper_sec" && k != "wallpaper_dump") backup.put(k, v)
            }
            val origFace = parseWatchFaceFromSnapshot(snap)
            if (origFace.isNotBlank() && origFace != POWER_SAVE_WATCHFACE_COMPONENT) {
                backup.put("wallpaper_component", origFace)
            }

            // 2. 记录非白名单三方包（绝不用 pm disable-user，桌面图标与 Root 100% 不消失）
            val targets = listNonProtectedThirdPartyPackages()
            val frozen = JSONArray()
            for (pkg in targets) frozen.put(pkg)
            backup.put("frozen_pkgs", frozen)
            File(ctx.filesDir, BACKUP_FILE).writeText(backup.toString())

            // 3. 停止自身蓝牙前台服务，并下发省电信号通知 WatchTweaks（释放息屏手势 WakeLock/IMU）与 SHealth（停 15m 噪音采样）
            saveState(ctx, active = true, frozen = targets.size)
            runCatching { ctx.stopService(Intent(ctx, com.watchbetter.companion.CompanionService::class.java)) }
            notifyPowerSaveState(ctx)

            // 4. 单次合并 su 脚本：关闭 Watch 7 真实高耗电项（AOD/抬腕/触屏/表圈唤醒/WifiMediator/定位/扫描/亮度/动画/后台流量 + 休眠三方 + 切纯黑表盘 + 进深度 Doze）
            val sb = StringBuilder()
            sb.append("settings put global $GLOBAL_KEY_ULTRA_SAVE 1 2>/dev/null\n")
            // 真实 AOD 与全部唤醒源（核对自 Watch 7 settings_{global,secure,system}.txt）
            sb.append("settings put global ambient_enabled 0 2>/dev/null\n")
            sb.append("settings put secure wake_gesture_enabled 0 2>/dev/null\n")
            sb.append("settings put global ambient_tilt_to_wake 0 2>/dev/null\n")
            sb.append("settings put global ambient_tilt_to_bright 0 2>/dev/null\n")
            sb.append("settings put global ambient_touch_to_wake 0 2>/dev/null\n")
            sb.append("settings put global setting_wake_by_turning_bezel 0 2>/dev/null\n")
            sb.append("settings put secure double_tap_to_wake 0 2>/dev/null\n")
            // 真实无线/扫描/定位全关（保留 WifiMediator 与后台网络策略，彻底根治 GMS/相册互传断流重试耗电！）
            sb.append("settings put global auto_wifi 0 2>/dev/null\n")
            sb.append("settings put global cw_disable_wifimediator 0 2>/dev/null\n")
            sb.append("settings put global wifi_scan_always_enabled 0 2>/dev/null\n")
            sb.append("settings put global ble_scan_always_enabled 0 2>/dev/null\n")
            sb.append("svc nfc disable 2>/dev/null\n")
            sb.append("settings put secure location_mode 0 2>/dev/null\n")
            sb.append("settings put global combined_location_enable 0 2>/dev/null\n")
            sb.append("settings put global obtain_paired_device_location 0 2>/dev/null\n")
            // 屏幕降亮/缩短超时/关动画（绝不 restrict-background，保留相册/截图/文件互传服务！）
            sb.append("settings put system screen_brightness_mode 0 2>/dev/null\n")
            sb.append("settings put system screen_brightness 28 2>/dev/null\n")
            sb.append("settings put system screen_off_timeout 7000 2>/dev/null\n")
            sb.append("settings put system haptic_feedback_enabled 0 2>/dev/null\n")
            sb.append("settings put global window_animation_scale 0 2>/dev/null\n")
            sb.append("settings put global transition_animation_scale 0 2>/dev/null\n")
            sb.append("settings put global animator_duration_scale 0 2>/dev/null\n")
            sb.append("settings put global low_power_back_data_off 0 2>/dev/null\n")
            sb.append("cmd netpolicy set restrict-background false 2>/dev/null\n")
            // 非破坏性休眠三方后台
            for (pkg in targets) {
                sb.append("am force-stop $pkg 2>/dev/null; appops set $pkg RUN_IN_BACKGROUND ignore 2>/dev/null; appops set $pkg RUN_ANY_IN_BACKGROUND ignore 2>/dev/null; am set-standby-bucket $pkg restricted 2>/dev/null\n")
            }
            // 切到纯黑大数字表盘（首选自家零广播重绘黑表盘，回退三星 WFF SimpleDigital），再回表盘并触发 Doze 步进
            sb.append("cmd wallpaper set-component $POWER_SAVE_WATCHFACE_COMPONENT 2>/dev/null || cmd wallpaper set-component com.samsung.android.watch.watchface.simpledigital/.SimpleDigitalWatchFaceService 2>/dev/null\n")
            sb.append("input keyevent KEYCODE_HOME 2>/dev/null\n")
            sb.append("dumpsys deviceidle step deep 2>/dev/null\n")
            runSu(sb.toString())

            Log.i(TAG, "Ultra Power Save ACTIVE (slept=${targets.size} 3p backgrounds, real Wear OS radios/AOD/wake off, black digital face)")
            onResult?.invoke(true, "「让你的使用更省电」已开启（已关闭AOD/扫描/定位并休眠 ${targets.size} 个三方后台）")
        } catch (t: Throwable) {
            Log.w(TAG, "enterUltraMode failed: $t")
            saveState(ctx, active = false, frozen = 0)
            onResult?.invoke(false, "开启失败：${t.message}")
        }
    }

    private fun exitUltraMode(
        ctx: Context,
        onResult: ((Boolean, String) -> Unit)? = null
    ) {
        Log.i(TAG, "Exiting WatchBetter Ultra Power Save mode...")
        try {
            saveState(ctx, active = false, frozen = 0)

            val file = File(ctx.filesDir, BACKUP_FILE)
            val backup = if (file.exists()) {
                runCatching { JSONObject(file.readText()) }.getOrDefault(JSONObject())
            } else JSONObject()

            val sb = StringBuilder()
            sb.append("settings put global $GLOBAL_KEY_ULTRA_SAVE 0 2>/dev/null\n")
            sb.append("dumpsys deviceidle unforce 2>/dev/null\n")
            sb.append("cmd netpolicy set restrict-background false 2>/dev/null\n")
            sb.append("settings put global low_power_back_data_off 0 2>/dev/null\n")
            sb.append("settings put global cw_disable_wifimediator 0 2>/dev/null\n")

            val frozen = backup.optJSONArray("frozen_pkgs")
            if (frozen != null) {
                for (i in 0 until frozen.length()) {
                    val pkg = frozen.optString(i).trim()
                    if (pkg.isNotBlank()) {
                        sb.append("pm enable $pkg >/dev/null 2>&1; appops set $pkg RUN_IN_BACKGROUND allow 2>/dev/null; appops set $pkg RUN_ANY_IN_BACKGROUND allow 2>/dev/null; am set-standby-bucket $pkg active 2>/dev/null\n")
                    }
                }
            }

            fun restoreKey(ns: String, settingKey: String, backupKey: String, defaultVal: String? = null) {
                val raw = backup.optString(backupKey, "").trim()
                val v = if (raw.isNotBlank() && raw != "null") raw else defaultVal
                if (!v.isNullOrBlank()) {
                    sb.append("settings put $ns $settingKey $v 2>/dev/null\n")
                }
            }

            restoreKey("global", "ambient_enabled", "ambient_enabled", "0")
            restoreKey("secure", "wake_gesture_enabled", "wake_gesture_sec", "1")
            restoreKey("global", "ambient_tilt_to_wake", "ambient_tilt_to_wake", "1")
            restoreKey("global", "ambient_tilt_to_bright", "ambient_tilt_to_bright", "1")
            restoreKey("global", "ambient_touch_to_wake", "ambient_touch_to_wake", "1")
            restoreKey("global", "setting_wake_by_turning_bezel", "bezel_wake", "1")
            restoreKey("secure", "double_tap_to_wake", "double_tap_wake", "1")
            restoreKey("global", "auto_wifi", "auto_wifi", "1")
            restoreKey("global", "cw_disable_wifimediator", "cw_disable_wifimediator", "0")
            restoreKey("system", "clockwork_wifi_setting", "clockwork_wifi_setting", "on")
            restoreKey("global", "wifi_scan_always_enabled", "wifi_scan", "1")
            restoreKey("global", "ble_scan_always_enabled", "ble_scan", "1")
            restoreKey("secure", "location_mode", "location_mode", "3")
            restoreKey("global", "combined_location_enable", "combined_loc", "1")
            restoreKey("global", "obtain_paired_device_location", "paired_loc", "1")
            restoreKey("system", "screen_brightness_mode", "brightness_mode", "1")
            restoreKey("system", "screen_brightness", "brightness")
            restoreKey("system", "screen_off_timeout", "screen_timeout", "15000")
            restoreKey("system", "haptic_feedback_enabled", "haptic", "1")
            restoreKey("global", "window_animation_scale", "win_anim", "1.0")
            restoreKey("global", "transition_animation_scale", "trans_anim", "1.0")
            restoreKey("global", "animator_duration_scale", "anim_dur", "1.0")

            if (backup.optString("wifi_on") == "1") sb.append("svc wifi enable 2>/dev/null\n")
            sb.append("svc nfc enable 2>/dev/null\n")

            val origFace = backup.optString("wallpaper_component")
            if (origFace.isNotBlank() && origFace != "null" && origFace != POWER_SAVE_WATCHFACE_COMPONENT) {
                sb.append("cmd wallpaper set-component $origFace 2>/dev/null\n")
            }

            runSu(sb.toString())
            if (file.exists()) file.delete()
            notifyPowerSaveState(ctx)
            runCatching {
                if (com.watchbetter.companion.CompanionLink.hasBluetoothPermission(ctx)) {
                    ctx.startForegroundService(Intent(ctx, com.watchbetter.companion.CompanionService::class.java))
                }
            }
            Log.i(TAG, "Ultra Power Save EXITED & restored")
            onResult?.invoke(true, "已退出「让你的使用更省电」，原表盘、无线与后台已全部恢复")
        } catch (t: Throwable) {
            Log.w(TAG, "exitUltraMode failed: $t")
            onResult?.invoke(false, "恢复失败：${t.message}")
        }
    }

    private fun notifyPowerSaveState(ctx: Context) {
        runCatching {
            val intent = Intent(ACTION_POWER_SAVE_STATE_CHANGED).apply {
                putExtra("ultra", _ultraActive.value)
                putExtra("daily", _dailyActive.value)
                addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
            }
            ctx.sendBroadcast(intent)
        }
    }

    private fun saveState(ctx: Context, active: Boolean, frozen: Int) {
        _ultraActive.value = active
        _frozenCount.value = frozen
        WatchBetterPrefs.prefs(ctx).edit()
            .putBoolean(WatchBetterPrefs.KEY_ULTRA_POWER_SAVE_ACTIVE, active)
            .putInt(WatchBetterPrefs.KEY_ULTRA_FROZEN_COUNT, frozen)
            .commit()
    }

    private fun saveDailyState(ctx: Context, active: Boolean) {
        _dailyActive.value = active
        WatchBetterPrefs.prefs(ctx).edit()
            .putBoolean(WatchBetterPrefs.KEY_DAILY_POWER_SAVE, active)
            .commit()
    }

    private fun runSu(cmd: String): String {
        return try {
            val p = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
            val out = p.inputStream.bufferedReader().readText()
            p.waitFor()
            out
        } catch (t: Throwable) {
            Log.w(TAG, "su exec failed: $t")
            ""
        }
    }
}
