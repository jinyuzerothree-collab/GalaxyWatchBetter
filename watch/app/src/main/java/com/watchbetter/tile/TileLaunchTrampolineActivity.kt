package com.watchbetter.tile

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.WatchBetterStatus
import com.watchbetter.companion.CompanionService
import com.watchbetter.ui.MainActivity

/**
 * 透明无感跳板 Activity：
 * 当用户在表盘侧滑绿色「一键体检」小组件上点「开始体检」或「查看报告」时，
 * 优先直接拉起三星健康并触发三星健康页内体检/报告（全程留在三星健康，不进入 WatchBetter 界面）；
 * 若三星健康 Hook 尚未启用，则自动兜底拉起 WatchBetter 内置页面。
 */
class TileLaunchTrampolineActivity : Activity() {

    companion object {
        const val EXTRA_MODE = "wb_tile_mode"
        const val ACTION_SHEALTH_INAPP = "com.watchbetter.SHEALTH_INAPP_ACTION"
        private const val SHEALTH_PKG = "com.samsung.android.wear.shealth"
        private const val HEARING_ACTIVITY = "com.samsung.android.wear.shealth.app.hearing.view.HearingMainActivity"
        private const val ACTION_VIEW_HEARING = "com.samsung.android.wear.shealth.intent.action.VIEW_HEARING_MAIN"

        /**
         * 供 WatchBetter App 主界面与表盘小组件统一调用：
         * - noise/hearing：优先直达三星健康 7.1.4 原生「环境噪音」HearingMainActivity
         * - checkup/measure/report：直达三星健康首页并原位拉起页内全身体检/报告弹窗
         */
        fun launchDirectIntoSHealth(ctx: android.content.Context, mode: String): Boolean {
            if (mode == "noise" || mode == "hearing") {
                if (tryLaunchNativeHearing(ctx)) return true
            }
            if (!WatchBetterStatus.isModuleActive()) return false
            return launchInsideSamsungHealth(ctx, mode)
        }

        fun tryLaunchNativeHearing(ctx: android.content.Context): Boolean {
            return runCatching {
                val actionIntent = Intent(ACTION_VIEW_HEARING).apply {
                    `package` = SHEALTH_PKG
                    putExtra("where_from", "Health Home")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (actionIntent.resolveActivity(ctx.packageManager) != null) {
                    ctx.startActivity(actionIntent)
                    return true
                }
                val direct = Intent().apply {
                    setClassName(SHEALTH_PKG, HEARING_ACTIVITY)
                    putExtra("where_from", "Health Home")
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                if (direct.resolveActivity(ctx.packageManager) != null) {
                    ctx.startActivity(direct)
                    return true
                }
                false
            }.getOrDefault(false)
        }

        fun launchInsideSamsungHealth(ctx: android.content.Context, mode: String): Boolean {
            return try {
                val now = System.currentTimeMillis()
                WatchBetterPrefs.setPendingSHealthAction(ctx, mode)
                val launchIntent = ctx.packageManager.getLaunchIntentForPackage(SHEALTH_PKG) ?: return false
                launchIntent.addFlags(
                    Intent.FLAG_ACTIVITY_NEW_TASK or
                        Intent.FLAG_ACTIVITY_SINGLE_TOP or
                        Intent.FLAG_ACTIVITY_NO_ANIMATION
                )
                launchIntent.putExtra("wb_tile_mode", mode)
                launchIntent.putExtra("wb_tile_ts", now)
                ctx.startActivity(launchIntent)
                if (ctx is Activity) {
                    @Suppress("DEPRECATION")
                    ctx.overridePendingTransition(0, 0)
                }
                val bc = Intent(ACTION_SHEALTH_INAPP).apply {
                    `package` = SHEALTH_PKG
                    putExtra(EXTRA_MODE, mode)
                }
                ctx.sendBroadcast(bc)
                true
            } catch (_: Throwable) {
                false
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val mode = intent?.getStringExtra(EXTRA_MODE)?.ifBlank { "checkup" } ?: "checkup"

        // 后台拉起伴侣蓝牙链路服务（有权限时）确保体检完秒发大模型
        runCatching { CompanionService.startSafely(this) }

        val launchedInSHealth = launchDirectIntoSHealth(this, mode)

        if (!launchedInSHealth) {
            val fallback = Intent(this, MainActivity::class.java).apply {
                putExtra(MainActivity.EXTRA_ROUTE, mode)
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            runCatching { startActivity(fallback) }
        }
        finish()
        overridePendingTransition(0, 0)
    }
}
