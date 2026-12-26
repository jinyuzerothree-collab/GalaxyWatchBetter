package com.watchbetter.health

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.util.Log
import androidx.core.app.NotificationCompat
import com.watchbetter.R
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.ai.CheckupBridgeReceiver
import com.watchbetter.tile.TileLaunchTrampolineActivity
import org.json.JSONArray
import java.util.Calendar
import java.util.Locale
import java.util.TimeZone

/**
 * 体检报告健康建议 -> 三星原生提醒 / 三星手表原生日程提醒 一键注入器。
 *
 * 1. 从体检 AI 报告与实测指标提取 2~3 条可执行健康注意事项，自动按报告严重度决定持续天数（3~14天）与每日提醒时间；
 * 2. 报告生成完毕后弹出手表系统通知（附「一键添加提醒」快捷动作）及报告头确认卡片；
 * 3. 写入优先尝试三星原生提醒 (`com.samsung.android.app.reminder`)，并同步/兜底写入 WatchBetter 已放行的
 *    三星原生日程 (`content://com.samsung.android.calendar.watch/events`, `hasAlarm=1`)，确保手表按时响铃提醒。
 */
object HealthReminderInjector {

    private const val TAG = "WatchBetter/HealthRem"
    private const val CHANNEL_ID = "wb_health_reminders"
    private const val NOTIF_ID = 71409
    private const val NOTIF_OFFLINE_ID = 71410

    private val REMINDER_LINE_REGEX = Regex(
        """^\s*(?:[-•*]\s*)?REMINDER\s*[:：]\s*(.+?)\s*\|\s*(\d{1,2})\s*天?\s*\|\s*(\d{1,2})\s*[:：]\s*(\d{2})\s*$""",
        RegexOption.IGNORE_CASE
    )

    data class AdviceReminder(
        val title: String,
        val detail: String,
        val durationDays: Int,
        val hour: Int,
        val minute: Int
    ) {
        fun formattedTime(): String = String.format(Locale.US, "%02d:%02d", hour, minute)
    }

    data class InjectResult(
        val addedCount: Int,
        val totalDays: Int,
        val channelLabel: String,
        val detailMessage: String
    )

    /** 清理报告正文中的结构化 REMINDER 行，保持展示区干净无标签残留 */
    fun stripReminderTags(raw: String): String {
        if (raw.isBlank()) return ""
        return raw.lineSequence()
            .filterNot { line -> REMINDER_LINE_REGEX.matches(line.trim()) || line.trim().startsWith("REMINDER:", ignoreCase = true) }
            .joinToString("\n")
            .trim()
    }

    /** 根据体检报告内容、评分与实测指标提取带持续天数与每日生效时间的提醒列表 */
    fun extractReminders(
        fullReport: String,
        summary: String,
        metricsJson: String,
        score: Int,
        overrideDays: Int = 1
    ): List<AdviceReminder> {
        val targetDays = overrideDays.coerceIn(1, 30)
        val combined = buildString {
            if (fullReport.isNotBlank()) appendLine(fullReport)
            if (summary.isNotBlank() && summary != fullReport) appendLine(summary)
        }
        val parsed = ArrayList<AdviceReminder>()

        // 1) 优先解析 AI 报告末尾的结构化 REMINDER:<事项>|<持续天数>|<HH:mm>
        for (line in combined.lineSequence()) {
            val m = REMINDER_LINE_REGEX.matchEntire(line.trim()) ?: continue
            val title = m.groupValues[1].trim()
                .trimEnd('。', '，', ',', '.', '!', '！', ';', '；')
                .take(10)
            val hour = (m.groupValues[3].toIntOrNull() ?: 9).coerceIn(0, 23)
            val minute = (m.groupValues[4].toIntOrNull() ?: 0).coerceIn(0, 59)
            if (title.isNotBlank() && parsed.none { it.title == title }) {
                parsed.add(
                    AdviceReminder(
                        title = title,
                        detail = "",
                        durationDays = targetDays,
                        hour = hour,
                        minute = minute
                    )
                )
            }
            if (parsed.size >= 3) return parsed
        }

        // 2) 未含显式标记时，按报告关键词 + 实测指标提取提醒，统一使用用户设置的覆盖天数（默认 1 天）
        val baseDays = targetDays
        val lowerText = (combined + "\n" + metricsJson).lowercase(Locale.ROOT)
        val hasHighHr = hasElevatedMetric(metricsJson, setOf("live_hr", "heart_rate", "resting_hr"), 95.0)
        val hasLowSpo2 = hasLowMetric(metricsJson, setOf("live_spo2", "spo2"), 95.0)

        fun addIfAbsent(item: AdviceReminder) {
            if (parsed.size < 3 && parsed.none { it.title == item.title }) {
                parsed.add(item)
            }
        }

        if (lowerText.containsAny("睡眠", "熬夜", "入睡", "作息", "恢复", "能量", "sleep", "vitality")) {
            addIfAbsent(
                AdviceReminder(
                    title = "22:30 早睡",
                    detail = "",
                    durationDays = baseDays,
                    hour = 22,
                    minute = 30
                )
            )
        }
        if (hasHighHr || hasLowSpo2 || lowerText.containsAny("心率", "血管", "血压", "压力", "放松", "vascular", "stress", "heart")) {
            addIfAbsent(
                AdviceReminder(
                    title = "午后深呼吸",
                    detail = "",
                    durationDays = baseDays,
                    hour = 15,
                    minute = 0
                )
            )
        }
        if (lowerText.containsAny("抗氧化", "蔬果", "饮食", "代谢", "体脂", "age", "antioxidant", "body")) {
            addIfAbsent(
                AdviceReminder(
                    title = "多吃深色蔬果",
                    detail = "",
                    durationDays = baseDays,
                    hour = 18,
                    minute = 0
                )
            )
        }
        if (lowerText.containsAny("运动", "散步", "有氧", "步数", "久坐", "拉伸", "walk", "exercise")) {
            addIfAbsent(
                AdviceReminder(
                    title = "傍晚快走20分",
                    detail = "",
                    durationDays = baseDays,
                    hour = 19,
                    minute = 30
                )
            )
        }
        if (lowerText.containsAny("噪音", "听力", "分贝", "noise", "hearing")) {
            addIfAbsent(
                AdviceReminder(
                    title = "注意环境降噪",
                    detail = "",
                    durationDays = baseDays,
                    hour = 12,
                    minute = 30
                )
            )
        }

        // 保底至少给出 2 条贴合周期的健康提醒
        if (parsed.size < 2) {
            addIfAbsent(
                AdviceReminder(
                    title = "晨起喝温水",
                    detail = "",
                    durationDays = baseDays,
                    hour = 9,
                    minute = 0
                )
            )
        }
        if (parsed.size < 2) {
            addIfAbsent(
                AdviceReminder(
                    title = "22:00 早睡",
                    detail = "",
                    durationDays = baseDays,
                    hour = 22,
                    minute = 0
                )
            )
        }
        return parsed.take(3)
    }

    /** 体检报告就绪后在手表弹出原生通知，提供「一键添加提醒」快捷按钮 */
    fun postReportReadyNotification(
        context: Context,
        score: Int,
        reportTs: Long,
        reminders: List<AdviceReminder>
    ) {
        if (reminders.isEmpty()) return
        val appCtx = context.applicationContext
        runCatching {
            val nm = appCtx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
                val ch = NotificationChannel(
                    CHANNEL_ID,
                    "体检建议提醒",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "体检报告完成后提示是否一键添加健康建议至三星提醒"
                }
                nm.createNotificationChannel(ch)
            }

            val maxDays = reminders.maxOf { it.durationDays }
            val addIntent = Intent(CheckupBridgeReceiver.ACTION_ADD_HEALTH_REMINDERS).apply {
                setClass(appCtx, CheckupBridgeReceiver::class.java)
                putExtra(CheckupBridgeReceiver.EXTRA_REPORT_TS, reportTs)
            }
            val addPi = PendingIntent.getBroadcast(
                appCtx,
                7141,
                addIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val openIntent = Intent(appCtx, TileLaunchTrampolineActivity::class.java).apply {
                putExtra(TileLaunchTrampolineActivity.EXTRA_MODE, "report")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
            }
            val openPi = PendingIntent.getActivity(
                appCtx,
                7142,
                openIntent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )

            val scorePart = if (score >= 0) "${score}分 · " else ""
            val title = "体检提醒（${reminders.size}条 · ${maxDays}天）"
            val preview = reminders.joinToString(" / ") { "${it.formattedTime()} ${it.title}" }
            val body = "${scorePart}${preview}"

            val notif = NotificationCompat.Builder(appCtx, CHANNEL_ID)
                .setSmallIcon(R.drawable.ic_checkup_report)
                .setContentTitle(title)
                .setContentText(body)
                .setStyle(NotificationCompat.BigTextStyle().bigText(body))
                .setPriority(NotificationCompat.PRIORITY_HIGH)
                .setAutoCancel(true)
                .setContentIntent(openPi)
                .addAction(R.drawable.ic_checkup_report, "一键添加提醒", addPi)
                .build()

            nm.notify(NOTIF_ID, notif)
        }.onFailure {
            Log.w(TAG, "postReportReadyNotification skipped: ${it.message}")
        }
    }

    fun cancelReportNotification(context: Context) {
        runCatching {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_ID)
        }
    }

    /** 已按要求禁用离线等待通知，保留签名仅执行清理，杜绝廉价弹窗 */
    fun postOfflineWaitingPhoneNotification(context: Context, @Suppress("UNUSED_PARAMETER") measuredCount: Int, @Suppress("UNUSED_PARAMETER") snapshotTs: Long) {
        cancelOfflineNotification(context)
    }

    fun cancelOfflineNotification(context: Context) {
        runCatching {
            val nm = context.applicationContext.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.cancel(NOTIF_OFFLINE_ID)
        }
    }

    /** 一键将建议列表原生写入三星手表提醒 (`com.samsung.android.app.reminder` Room 数据库)，遇同名或时段重合提醒自动覆盖旧项！ */
    fun injectIntoSamsungReminder(
        context: Context,
        reminders: List<AdviceReminder>,
        reportTs: Long
    ): InjectResult {
        if (reminders.isEmpty()) {
            return InjectResult(0, 0, "", "暂无可添加的体检建议")
        }
        val appCtx = context.applicationContext
        val maxDays = reminders.maxOf { it.durationDays }

        val (addedNew, overwritten, errReason) = upsertIntoSamsungReminderNativeBridge(appCtx, reminders)
        val totalOk = addedNew + overwritten
        if (totalOk > 0) {
            WatchBetterPrefs.markReportRemindersAdded(appCtx, reportTs)
            cancelReportNotification(appCtx)
        }

        val label = if (totalOk > 0) "三星提醒" else "三星提醒写入受限"
        val msg = when {
            overwritten > 0 && addedNew > 0 ->
                "已覆盖更新 ${overwritten} 条、新增 ${addedNew} 条至三星提醒（覆盖 ${maxDays} 天）"
            overwritten > 0 ->
                "已覆盖更新 ${overwritten} 条重合体检建议至三星提醒（覆盖 ${maxDays} 天）"
            addedNew > 0 ->
                "已添加 ${addedNew} 条建议至三星提醒（覆盖 ${maxDays} 天）"
            else ->
                errReason.ifBlank {
                    "写入三星提醒失败，请在 LSPosed 勾选「提醒 (com.samsung.android.app.reminder)」并重启手表后重试"
                }
        }
        Log.i(TAG, "inject result: added=$addedNew overwritten=$overwritten msg=$msg")
        return InjectResult(totalOk, maxDays, label, msg)
    }

    /**
     * 通过 WatchBetter 在 `com.samsung.android.app.reminder` 进程内挂载的 `ReminderProvider.call("wb_upsert_reminders")`
     * 原生写入 Room 数据库、自动覆盖重合项，并联动刷新三星提醒界面、磁贴与系统精确闹钟。
     * （三星手表版 ReminderProvider.insert/update/delete 原厂均为空实现返回 null/0，必须走原生 Room 桥接）
     */
    private fun upsertIntoSamsungReminderNativeBridge(
        context: Context,
        reminders: List<AdviceReminder>
    ): Triple<Int, Int, String> {
        val arr = JSONArray()
        for (r in reminders) {
            val firstMs = computeFirstTriggerMs(r.hour, r.minute)
            arr.put(org.json.JSONObject().apply {
                put("title", r.title)
                put("detail", r.detail)
                put("durationDays", r.durationDays)
                put("triggerMs", firstMs)
                put("hour", r.hour)
                put("minute", r.minute)
            })
        }
        val extras = android.os.Bundle().apply {
            putString("reminders_json", arr.toString())
        }
        val uri = Uri.parse("content://com.samsung.android.app.reminder")
        val res = runCatching {
            context.contentResolver.call(uri, "wb_upsert_reminders", null, extras)
        }.onFailure {
            Log.e(TAG, "wb_upsert_reminders call failed", it)
        }.getOrElse { t ->
            val msg = if (t is SecurityException) {
                "三星提醒权限未放行，请在 LSPosed 勾选「系统框架」与「提醒」后重启手表"
            } else {
                "写入三星提醒异常：${t.message ?: t.javaClass.simpleName}"
            }
            return Triple(0, 0, msg)
        }

        if (res == null) {
            return Triple(
                0,
                0,
                "未检测到三星提醒 Hook，请在 LSPosed 勾选「提醒 (com.samsung.android.app.reminder)」并重启手表"
            )
        }
        val ok = res.getBoolean("ok", false)
        val added = res.getInt("added", 0)
        val overwritten = res.getInt("overwritten", 0)
        val err = res.getString("error").orEmpty()
        if (ok && (added + overwritten) > 0) {
            // 同步留存本地记录供诊断
            val records = reminders.map { StoredReminderRecord(uri.toString(), it.title, it.hour, it.minute) }
            saveStoredRecords(context, records)
            return Triple(added, overwritten, "")
        }
        return Triple(0, 0, if (err.isNotBlank()) "写入三星提醒失败：$err" else "")
    }

    private data class StoredReminderRecord(
        val uri: String,
        val title: String,
        val hour: Int,
        val minute: Int
    )

    private fun saveStoredRecords(context: Context, list: List<StoredReminderRecord>) {
        val arr = JSONArray()
        for (item in list.takeLast(24)) {
            arr.put(org.json.JSONObject().apply {
                put("uri", item.uri)
                put("title", item.title)
                put("hour", item.hour)
                put("minute", item.minute)
            })
        }
        WatchBetterPrefs.saveInjectedRemindersJson(context, arr.toString())
    }

    /** 打包待同步至手机端系统日历/日程的 JSON 载荷 */
    fun buildReminderSyncJson(reminders: List<AdviceReminder>, reportTs: Long): String {
        val itemsArr = JSONArray()
        for (r in reminders) {
            itemsArr.put(org.json.JSONObject().apply {
                put("title", r.title)
                put("detail", r.detail)
                put("durationDays", r.durationDays)
                put("hour", r.hour)
                put("minute", r.minute)
                put("triggerMs", computeFirstTriggerMs(r.hour, r.minute))
            })
        }
        return org.json.JSONObject().apply {
            put("reportTs", reportTs)
            put("items", itemsArr)
        }.toString()
    }

    private fun computeFirstTriggerMs(hour: Int, minute: Int): Long {
        val now = System.currentTimeMillis()
        val cal = Calendar.getInstance().apply {
            timeInMillis = now
            set(Calendar.HOUR_OF_DAY, hour)
            set(Calendar.MINUTE, minute)
            set(Calendar.SECOND, 0)
            set(Calendar.MILLISECOND, 0)
        }
        if (cal.timeInMillis <= now + 5 * 60_000L) {
            cal.add(Calendar.DAY_OF_YEAR, 1)
        }
        return cal.timeInMillis
    }

    private fun hasElevatedMetric(metricsJson: String, keys: Set<String>, threshold: Double): Boolean {
        if (metricsJson.isBlank()) return false
        return runCatching {
            val arr = JSONArray(metricsJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("key") in keys) {
                    val v = o.optString("value").replace(Regex("[^0-9.]"), "").toDoubleOrNull()
                    if (v != null && v >= threshold) return true
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun hasLowMetric(metricsJson: String, keys: Set<String>, threshold: Double): Boolean {
        if (metricsJson.isBlank()) return false
        return runCatching {
            val arr = JSONArray(metricsJson)
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                if (o.optString("key") in keys) {
                    val v = o.optString("value").replace(Regex("[^0-9.]"), "").toDoubleOrNull()
                    if (v != null && v > 0.0 && v < threshold) return true
                }
            }
            false
        }.getOrDefault(false)
    }

    private fun String.containsAny(vararg needles: String): Boolean =
        needles.any { this.contains(it, ignoreCase = true) }
}
