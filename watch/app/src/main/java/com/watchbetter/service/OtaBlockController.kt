package com.watchbetter.service

import android.content.Context
import android.content.pm.PackageManager
import android.os.Handler
import android.os.Looper
import com.watchbetter.WatchBetterPrefs
import java.io.BufferedReader
import java.io.InputStreamReader
import java.util.concurrent.Executors

/**
 * 屏蔽三星手表系统自动更新（FOTA）控制器：
 * - 目标包（实机 SM-L300 已验证）：com.wssyncmldm、com.sec.android.soagent、com.samsung.android.wearable.setupwizard.fota
 * - 开启时同时置 settings global ota_disable_automatic_update = 1，防止 Root 手表自动升级变砖。
 */
object OtaBlockController {

    val OTA_PACKAGES = listOf(
        "com.wssyncmldm",
        "com.sec.android.soagent",
        "com.samsung.android.wearable.setupwizard.fota"
    )

    private val exec = Executors.newSingleThreadExecutor { r ->
        Thread(r, "WatchBetter-OtaBlock").apply { isDaemon = true }
    }
    private val mainHandler = Handler(Looper.getMainLooper())
    @Volatile private var cachedBlocked: Boolean? = null

    fun isOtaBlockedCached(ctx: Context): Boolean =
        cachedBlocked ?: WatchBetterPrefs.prefs(ctx).getBoolean(WatchBetterPrefs.KEY_OTA_BLOCK_ENABLED, false)

    fun isOtaBlocked(ctx: Context): Boolean {
        val pm = ctx.packageManager
        var checked = 0
        var disabled = 0
        for (pkg in listOf("com.wssyncmldm", "com.sec.android.soagent")) {
            val state = runCatching { pm.getApplicationEnabledSetting(pkg) }.getOrNull() ?: continue
            checked++
            if (state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_USER ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED ||
                state == PackageManager.COMPONENT_ENABLED_STATE_DISABLED_UNTIL_USED
            ) {
                disabled++
            }
        }
        val res = if (checked > 0) {
            disabled == checked
        } else {
            WatchBetterPrefs.prefs(ctx).getBoolean(WatchBetterPrefs.KEY_OTA_BLOCK_ENABLED, false)
        }
        cachedBlocked = res
        return res
    }

    fun setOtaBlocked(ctx: Context, enable: Boolean, onDone: (ok: Boolean, message: String) -> Unit) {
        val appCtx = ctx.applicationContext
        exec.execute {
            val installed = OTA_PACKAGES.filter { pkg ->
                runCatching { appCtx.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)
            }
            val cmd = buildString {
                if (enable) {
                    for (pkg in installed) {
                        append("pm disable-user --user 0 ").append(pkg).append(" 2>/dev/null; ")
                        append("am force-stop ").append(pkg).append(" 2>/dev/null; ")
                    }
                    append("settings put global ota_disable_automatic_update 1")
                } else {
                    for (pkg in installed) {
                        append("pm enable ").append(pkg).append(" 2>/dev/null; ")
                    }
                    append("settings put global ota_disable_automatic_update 0")
                }
            }
            val (code, out) = runSuWithCode(cmd)
            val ok = code == 0
            if (ok) {
                WatchBetterPrefs.setEnabled(appCtx, WatchBetterPrefs.KEY_OTA_BLOCK_ENABLED, enable)
            }
            isOtaBlocked(appCtx)
            val msg = when {
                ok && enable -> "已屏蔽系统更新（停用 ${installed.size} 项更新服务）"
                ok && !enable -> "已恢复系统更新服务"
                else -> "操作失败（需要 Root 权限）：${out.take(40)}"
            }
            mainHandler.post { onDone(ok, msg) }
        }
    }

    private fun runSuWithCode(command: String): Pair<Int, String> {
        return try {
            val proc = ProcessBuilder("su", "-c", command).redirectErrorStream(true).start()
            val text = BufferedReader(InputStreamReader(proc.inputStream)).use { it.readText() }
            val code = proc.waitFor()
            code to text.trim()
        } catch (t: Throwable) {
            -1 to (t.message ?: t.toString())
        }
    }
}
