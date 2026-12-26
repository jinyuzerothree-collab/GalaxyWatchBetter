package com.watchbetter.ai

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.util.Log
import com.watchbetter.companion.CompanionService
import com.watchbetter.health.CheckupSnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

/**
 * 接收三星健康页内「一键体检」采集完成的全量健康快照广播，
 * 完全在后台静默提交至手机伴侣大模型（或手表 Wi-Fi 兜底），绝不打断或跳出三星健康界面；
 * 分析完毕后自动广播结果回三星健康并刷新表盘绿色小组件。
 */
class CheckupBridgeReceiver : BroadcastReceiver() {

    companion object {
        const val ACTION_SUBMIT_CHECKUP = "com.watchbetter.ACTION_SUBMIT_CHECKUP"
        const val ACTION_RETRY_PENDING_CHECKUP = "com.watchbetter.ACTION_RETRY_PENDING_CHECKUP"
        const val ACTION_REPORT_READY = "com.watchbetter.ACTION_REPORT_READY"
        const val ACTION_ADD_HEALTH_REMINDERS = "com.watchbetter.ACTION_ADD_HEALTH_REMINDERS"
        const val ACTION_OPEN_ON_PHONE = "com.watchbetter.ACTION_OPEN_ON_PHONE"
        const val ACTION_SET_AUTO_CHECKUP_MODE = "com.watchbetter.ACTION_SET_AUTO_CHECKUP_MODE"
        const val ACTION_SET_REMINDER_DAYS = "com.watchbetter.ACTION_SET_REMINDER_DAYS"
        const val EXTRA_SNAPSHOT_JSON = "snapshot_json"
        const val EXTRA_REPORT_TS = "report_ts"
        const val EXTRA_AUTO_CHECKUP_MODE = "auto_checkup_mode"
        const val EXTRA_REMINDER_DAYS = "reminder_days"
        private const val TAG = "WatchBetter/BridgeRx"
        private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    }

    override fun onReceive(context: Context, intent: Intent) {
        val action = intent.action ?: return
        val appCtx = context.applicationContext
        if (action == ACTION_SET_AUTO_CHECKUP_MODE) {
            val mode = intent.getStringExtra(EXTRA_AUTO_CHECKUP_MODE) ?: return
            com.watchbetter.WatchBetterPrefs.setAutoCheckupMode(appCtx, mode)
            com.watchbetter.tile.CheckupTileService.requestRefresh(appCtx)
            com.watchbetter.tile.ReportTileService.requestRefresh(appCtx)
            Log.i(TAG, "Auto checkup mode updated to $mode")
            return
        }
        if (action == ACTION_SET_REMINDER_DAYS) {
            val days = intent.getIntExtra(EXTRA_REMINDER_DAYS, 1).coerceIn(1, 7)
            com.watchbetter.WatchBetterPrefs.setReminderDays(appCtx, days)
            Log.i(TAG, "Reminder cover days updated to $days")
            return
        }
        if (action == ACTION_OPEN_ON_PHONE) {
            val pending = goAsync()
            val silentIfFailed = intent.getBooleanExtra("silent_if_failed", false)
            val markOnly = intent.getBooleanExtra("mark_only", false)
            scope.launch {
                try {
                    if (!markOnly) {
                        runCatching { CompanionService.startSafely(appCtx) }
                        com.watchbetter.companion.CompanionLink.wakeAndEnsureConnected(appCtx, maxWaitMs = 1500L)
                    }
                    val payload = if (markOnly) "{\"target\":\"report\",\"mark_only\":true}" else "{\"target\":\"report\"}"
                    val sent = com.watchbetter.companion.CompanionLink.sendOpenReportOnPhone(payload)
                    if (!markOnly && (sent || !silentIfFailed)) {
                        val msg = if (sent) "已在手机三星健康中打开体检报告" else "未连接手机伴侣，请确认蓝牙连接"
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            android.widget.Toast.makeText(appCtx, msg, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    }
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (action == ACTION_ADD_HEALTH_REMINDERS) {
            val pending = goAsync()
            scope.launch {
                try {
                    val sp = com.watchbetter.WatchBetterPrefs.prefs(appCtx)
                    val full = sp.getString(com.watchbetter.WatchBetterPrefs.KEY_RPT_FULL, "").orEmpty()
                    val summary = sp.getString(com.watchbetter.WatchBetterPrefs.KEY_RPT_SUMMARY, "").orEmpty()
                    val metricsJson = sp.getString(com.watchbetter.WatchBetterPrefs.KEY_RPT_METRICS_JSON, "").orEmpty()
                    val score = sp.getInt(com.watchbetter.WatchBetterPrefs.KEY_RPT_SCORE, -1)
                    val reportTs = intent.getLongExtra(
                        EXTRA_REPORT_TS,
                        sp.getLong(com.watchbetter.WatchBetterPrefs.KEY_RPT_TIME, System.currentTimeMillis())
                    )
                    val reminders = com.watchbetter.health.HealthReminderInjector.extractReminders(
                        fullReport = full,
                        summary = summary,
                        metricsJson = metricsJson,
                        score = score,
                        overrideDays = com.watchbetter.WatchBetterPrefs.getReminderDaysApp(appCtx)
                    )
                    val res = com.watchbetter.health.HealthReminderInjector.injectIntoSamsungReminder(
                        context = appCtx,
                        reminders = reminders,
                        reportTs = reportTs
                    )
                    // 同步推送至手机端写入系统日历/小米日程（离线则暂存，连上后自动补发）
                    var phoneSyncSuffix = ""
                    if (reminders.isNotEmpty()) {
                        val syncJson = com.watchbetter.health.HealthReminderInjector.buildReminderSyncJson(reminders, reportTs)
                        runCatching { CompanionService.startSafely(appCtx) }
                        val syncedPhone = com.watchbetter.companion.CompanionLink.sendReminderSync(syncJson)
                        if (syncedPhone) {
                            com.watchbetter.WatchBetterPrefs.clearPendingPhoneReminders(appCtx)
                            phoneSyncSuffix = "，已同步手机日程"
                        } else {
                            com.watchbetter.WatchBetterPrefs.savePendingPhoneReminders(appCtx, syncJson)
                            phoneSyncSuffix = "（手机连上后自动写入日程）"
                        }
                    }
                    val fullMsg = res.detailMessage + phoneSyncSuffix
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(appCtx, fullMsg, android.widget.Toast.LENGTH_SHORT).show()
                    }
                    val nextState = if (res.addedCount > 0) "reminder_done" else "reminder_failed"
                    AIReportRouter.notifySHealthUpdate(appCtx, state = nextState, message = fullMsg)
                } catch (t: Throwable) {
                    Log.e(TAG, "add health reminders failed", t)
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (action == ACTION_RETRY_PENDING_CHECKUP) {
            val pending = goAsync()
            scope.launch {
                try {
                    AIReportRouter.init(appCtx)
                    runCatching { CompanionService.startSafely(appCtx) }
                    com.watchbetter.companion.CompanionLink.wakeAndEnsureConnected(appCtx, maxWaitMs = 1500L)
                    AIReportRouter.flushPending(appCtx)
                    val pendRem = com.watchbetter.WatchBetterPrefs.readPendingPhoneReminders(appCtx)
                    if (pendRem.isNotBlank() && com.watchbetter.companion.CompanionLink.sendReminderSync(pendRem)) {
                        com.watchbetter.WatchBetterPrefs.clearPendingPhoneReminders(appCtx)
                    }
                    Log.i(TAG, "Retry pending checkup flushed")
                } catch (t: Throwable) {
                    Log.w(TAG, "retry pending checkup failed: ${t.message}")
                } finally {
                    pending.finish()
                }
            }
            return
        }
        if (action != ACTION_SUBMIT_CHECKUP) return
        val rawJson = intent.getStringExtra(EXTRA_SNAPSHOT_JSON) ?: return
        val pending = goAsync()

        scope.launch {
            try {
                AIReportRouter.init(appCtx)
                runCatching { CompanionService.startSafely(appCtx) }
                com.watchbetter.companion.CompanionLink.wakeAndEnsureConnected(appCtx, maxWaitMs = 1500L)
                val snapshot = AIReportRouter.json.decodeFromString<CheckupSnapshot>(rawJson)
                val route = AIReportRouter.submitAuto(appCtx, snapshot)
                Log.i(TAG, "Background checkup submitted from SHealth, route=$route, items=${snapshot.items.size}")
                // 若走了离线缓存或手机伴侣异步分析，发一条状态回执给三星健康页内弹窗
                val statusState = when (route) {
                    AIReportRouter.RouteResult.COMPANION -> "analyzing"
                    AIReportRouter.RouteResult.CLOUD -> "done"
                    AIReportRouter.RouteResult.CACHED -> "waiting_phone"
                }
                val statusMsg = when (route) {
                    AIReportRouter.RouteResult.COMPANION -> "正在由手机端模型生成完整报告..."
                    AIReportRouter.RouteResult.CLOUD -> "报告已生成"
                    AIReportRouter.RouteResult.CACHED -> "请连接至手机以查看您的得分。"
                }
                AIReportRouter.notifySHealthUpdate(appCtx, state = statusState, message = statusMsg)
            } catch (t: Throwable) {
                Log.e(TAG, "handle background checkup failed", t)
                AIReportRouter.notifySHealthUpdate(appCtx, state = "error", message = "提交失败：${t.message}")
            } finally {
                pending.finish()
            }
        }
    }
}
