package com.watchbetter.companion

import android.Manifest
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.provider.CalendarContract
import android.util.Log
import androidx.core.content.ContextCompat
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar
import java.util.TimeZone

/**
 * 将手表一键添加的健康建议同步写入手机系统日历（小米日程 / 三星日历实时可见）。
 *
 * - 使用 `[WB_HEALTH_REMINDER]` 标记描述末尾，覆盖重复项时绝不误删用户个人日程；
 * - 缺少日历权限时自动落盘暂存，待用户在 Galaxy WatchBetter 一键授权后自动补写。
 */
object PhoneCalendarReminderSync {

    private const val TAG = "WBCompanion/CalSync"
    private const val PREFS_NAME = "wb_calendar_sync"
    private const val KEY_PENDING_JSON = "pending_reminders_json"
    private const val MARKER_TAG = "[WB_HEALTH_REMINDER]"

    private val REMINDER_LINE_REGEX = Regex(
        """^\s*(?:[-•*]\s*)?REMINDER\s*[:：]\s*(.+?)\s*\|\s*(\d{1,2})\s*天?\s*\|\s*(\d{1,2})\s*[:：]\s*(\d{2})\s*$""",
        RegexOption.IGNORE_CASE
    )

    data class SyncResult(
        val ok: Boolean,
        val added: Int = 0,
        val needPermission: Boolean = false,
        val message: String = ""
    )

    fun hasCalendarPermission(context: Context): Boolean {
        val r = ContextCompat.checkSelfPermission(context, Manifest.permission.READ_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        val w = ContextCompat.checkSelfPermission(context, Manifest.permission.WRITE_CALENDAR) ==
            PackageManager.PERMISSION_GRANTED
        return r && w
    }

    fun savePending(context: Context, rawJson: String) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_PENDING_JSON, rawJson.take(12_000))
            .apply()
    }

    fun readPending(context: Context): String =
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .getString(KEY_PENDING_JSON, "")
            .orEmpty()

    fun clearPending(context: Context) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .remove(KEY_PENDING_JSON)
            .apply()
    }

    fun flushPendingIfPermitted(context: Context): SyncResult? {
        if (!hasCalendarPermission(context)) return null
        val pending = readPending(context)
        if (pending.isBlank()) return null
        val res = syncFromJson(context, pending)
        if (res.ok) clearPending(context)
        return res
    }

    fun syncFromJson(context: Context, rawJson: String): SyncResult {
        val appCtx = context.applicationContext
        if (!hasCalendarPermission(appCtx)) {
            savePending(appCtx, rawJson)
            return SyncResult(
                ok = false,
                needPermission = true,
                message = "缺少手机日历权限，请在 Galaxy WatchBetter 授予日历权限后自动写入"
            )
        }

        val items = runCatching {
            JSONObject(rawJson).optJSONArray("items")
        }.getOrNull()
        if (items == null || items.length() == 0) {
            return SyncResult(ok = false, message = "没有可写入的健康提醒项")
        }

        val calId = findBestWritableCalendarId(appCtx)
        if (calId == null) {
            return SyncResult(ok = false, message = "未找到可写入的手机系统日历账户")
        }

        val tzId = TimeZone.getDefault().id
        val defaultDays = AiConfigStore.load(appCtx).reminderDays.coerceIn(1, 30)
        val cr = appCtx.contentResolver
        var added = 0

        for (i in 0 until items.length()) {
            val obj = items.optJSONObject(i) ?: continue
            val title = obj.optString("title").trim()
            if (title.isBlank()) continue
            val detail = obj.optString("detail").trim()
            val durationDays = obj.optInt("durationDays", defaultDays).coerceIn(1, 30)
            val hour = obj.optInt("hour", 9).coerceIn(0, 23)
            val minute = obj.optInt("minute", 0).coerceIn(0, 59)
            val rawTrigger = obj.optLong("triggerMs", 0L)
            val startMs = if (rawTrigger > System.currentTimeMillis() - 60_000L) {
                rawTrigger
            } else {
                computeNextTriggerMs(hour, minute)
            }

            runCatching {
                // 覆盖同名且带本模块标记的旧健康提醒，绝不影响用户个人日程
                cr.delete(
                    CalendarContract.Events.CONTENT_URI,
                    "${CalendarContract.Events.CALENDAR_ID}=? AND ${CalendarContract.Events.TITLE}=? AND ${CalendarContract.Events.DESCRIPTION} LIKE ?",
                    arrayOf(calId.toString(), title, "%$MARKER_TAG%")
                )

                val desc = buildString {
                    if (detail.isNotBlank()) {
                        append(detail)
                        append('\n')
                    }
                    append("来自 Galaxy WatchBetter 体检建议（覆盖 ")
                    append(durationDays)
                    append(" 天） ")
                    append(MARKER_TAG)
                }

                val cv = ContentValues().apply {
                    put(CalendarContract.Events.CALENDAR_ID, calId)
                    put(CalendarContract.Events.TITLE, title)
                    put(CalendarContract.Events.DESCRIPTION, desc)
                    put(CalendarContract.Events.EVENT_TIMEZONE, tzId)
                    put(CalendarContract.Events.HAS_ALARM, 1)
                    put(CalendarContract.Events.DTSTART, startMs)
                    if (durationDays > 1) {
                        // 重复事件使用 DURATION + RRULE，绝不设置 DTEND
                        put(CalendarContract.Events.DURATION, "P15M")
                        put(CalendarContract.Events.RRULE, "FREQ=DAILY;COUNT=$durationDays")
                    } else {
                        put(CalendarContract.Events.DTEND, startMs + 15 * 60_000L)
                    }
                }
                val insertedUri = cr.insert(CalendarContract.Events.CONTENT_URI, cv)
                val eventId = insertedUri?.lastPathSegment?.toLongOrNull()
                if (eventId != null && eventId > 0L) {
                    val remCv = ContentValues().apply {
                        put(CalendarContract.Reminders.EVENT_ID, eventId)
                        put(CalendarContract.Reminders.MINUTES, 0)
                        put(CalendarContract.Reminders.METHOD, CalendarContract.Reminders.METHOD_ALERT)
                    }
                    cr.insert(CalendarContract.Reminders.CONTENT_URI, remCv)
                    added++
                }
            }.onFailure { t ->
                Log.w(TAG, "insert calendar event failed ($title): ${t.message}")
            }
        }

        if (added > 0) {
            clearPending(appCtx)
            return SyncResult(ok = true, added = added, message = "已写入手机日程（${added} 条）")
        }
        return SyncResult(ok = false, message = "写入手机日程失败，请检查日历权限")
    }

    /** 供手机端报告详情页「添加到手机日程」菜单直接调用 */
    fun buildSyncJsonFromReport(report: HealthReportRecord, defaultDays: Int = 1): String {
        val targetDays = defaultDays.coerceIn(1, 30)
        val combined = buildString {
            if (report.fullReport.isNotBlank()) appendLine(report.fullReport)
            if (report.watchSummary.isNotBlank() && report.watchSummary != report.fullReport) {
                appendLine(report.watchSummary)
            }
        }
        val itemsArr = JSONArray()
        val seen = HashSet<String>()

        for (line in combined.lineSequence()) {
            val m = REMINDER_LINE_REGEX.matchEntire(line.trim()) ?: continue
            val title = m.groupValues[1].trim()
                .trimEnd('。', '，', ',', '.', '!', '！', ';', '；')
                .take(10)
            val hour = (m.groupValues[3].toIntOrNull() ?: 9).coerceIn(0, 23)
            val minute = (m.groupValues[4].toIntOrNull() ?: 0).coerceIn(0, 59)
            if (title.isNotBlank() && seen.add(title)) {
                itemsArr.put(JSONObject().apply {
                    put("title", title)
                    put("detail", "")
                    put("durationDays", targetDays)
                    put("hour", hour)
                    put("minute", minute)
                    put("triggerMs", computeNextTriggerMs(hour, minute))
                })
            }
            if (itemsArr.length() >= 3) break
        }

        if (itemsArr.length() == 0) {
            val baseDays = targetDays
            val defaults = listOf(
                Triple("晨起喝温水", 9, 0),
                Triple("22:30 早睡", 22, 30)
            )
            for ((t, h, min) in defaults) {
                itemsArr.put(JSONObject().apply {
                    put("title", t)
                    put("detail", "")
                    put("durationDays", baseDays)
                    put("hour", h)
                    put("minute", min)
                    put("triggerMs", computeNextTriggerMs(h, min))
                })
            }
        }

        return JSONObject().apply {
            put("reportTs", report.timestamp)
            put("items", itemsArr)
        }.toString()
    }

    private fun findBestWritableCalendarId(context: Context): Long? {
        val projection = arrayOf(
            CalendarContract.Calendars._ID,
            CalendarContract.Calendars.CALENDAR_DISPLAY_NAME,
            CalendarContract.Calendars.ACCOUNT_NAME,
            CalendarContract.Calendars.VISIBLE,
            CalendarContract.Calendars.IS_PRIMARY,
            CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL
        )
        var bestId: Long? = null
        var bestScore = Int.MIN_VALUE
        runCatching {
            context.contentResolver.query(
                CalendarContract.Calendars.CONTENT_URI,
                projection,
                "${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL} >= ?",
                arrayOf(CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR.toString()),
                null
            )?.use { c ->
                while (c.moveToNext()) {
                    val id = c.getLong(0)
                    val name = c.getString(1).orEmpty().lowercase()
                    val account = c.getString(2).orEmpty().lowercase()
                    val visible = c.getInt(3)
                    val primary = c.getInt(4)
                    if (name.contains("holiday") || name.contains("节假日") ||
                        name.contains("birthday") || name.contains("生日") ||
                        account.contains("holiday")
                    ) continue
                    var sc = 0
                    if (visible == 1) sc += 20
                    if (primary == 1) sc += 30
                    if (name.contains("我的") || name.contains("my ") || name.contains("local") || name.contains("本地")) sc += 10
                    if (account.contains("xiaomi") || account.contains("miui") || account.contains("local")) sc += 12
                    if (sc > bestScore) {
                        bestScore = sc
                        bestId = id
                    }
                }
            }
        }.onFailure { t ->
            Log.w(TAG, "query calendars failed: ${t.message}")
        }
        return bestId
    }

    private fun computeNextTriggerMs(hour: Int, minute: Int): Long {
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
}
