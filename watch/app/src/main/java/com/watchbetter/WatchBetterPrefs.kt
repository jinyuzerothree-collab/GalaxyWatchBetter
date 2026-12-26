package com.watchbetter

import android.content.Context
import android.content.SharedPreferences
import com.watchbetter.health.CheckupSnapshot
import com.watchbetter.health.WatchAiReport
import de.robv.android.xposed.XSharedPreferences

/**
 * 供手表端 UI 自检 LSPosed 模块是否真正激活（由 WatchBetterHookEntry 在 com.watchbetter 进程改写为 true）。
 */
object WatchBetterStatus {
    fun isModuleActive(): Boolean = false
}

/** 跨进程镜像给手表端三星健康首页原生卡片 & 页内报告弹窗展示的最新体检报告 */
data class CachedWatchReport(
    val score: Int,
    val model: String,
    val timestamp: Long,
    val metricsBrief: String,
    val metricsDetail: String,
    val metricsJson: String,
    val summary: String,
    val fullReport: String,
    val durationMs: Long = 0L,
    val state: String = "idle",
    val prevScore: Int = -1,
    val pendingSnapshotTs: Long = 0L
) {
    fun hasContent(): Boolean = summary.isNotBlank() || fullReport.isNotBlank() || metricsJson.isNotBlank()
}

/** 跨进程镜像给手表端三星健康首页「环境噪音」原生卡片的实时/最近声级状态与手机同步确认 */
data class CachedNoiseStatus(
    val lastDb: Float,
    val avgDb: Float,
    val peakDb: Float,
    val timestamp: Long,
    val alertThresholdDb: Int,
    val syncState: String = "",
    val syncMsg: String = "",
    val syncTs: Long = 0L
)

/**
 * WatchBetter 跨进程配置中心（App 侧 MODE_WORLD_READABLE + commit()，Hook 侧 XSharedPreferences 热重载）。
 */
object WatchBetterPrefs {

    const val MODULE_PKG = "com.watchbetter"
    const val PREFS_NAME = "watchbetter_features"

    // 1) 三星健康主页「一键体检 / 查看报告」原生卡片注入
    const val KEY_SHEALTH_AI_TILE = "shealth_ai_tile_enabled"
    // 1b) 三星健康主页「环境噪音 / 听力保护」原生卡片注入（对齐三星健康 6.31+ 听力健康）
    const val KEY_SHEALTH_NOISE_CARD = "shealth_noise_card_enabled"
    // 2) 三星健康加密库直读桥
    const val KEY_SHEALTH_DATA_BRIDGE = "shealth_data_bridge_enabled"
    // 3) Watch 8 / Ultra / 国行受限功能实机门禁解锁
    const val KEY_UNLOCK_ANTIOXIDANT = "unlock_antioxidant"
    const val KEY_UNLOCK_VASCULAR = "unlock_vascular_load"
    const val KEY_UNLOCK_AGES = "unlock_ages_index"
    const val KEY_UNLOCK_RUNNING_COACH = "unlock_running_coach"
    const val KEY_UNLOCK_MULTI_SPORT = "unlock_multi_sport"
    const val KEY_UNLOCK_GPX_ROUTE = "unlock_gpx_route"
    const val KEY_UNLOCK_ENERGY_SCORE = "unlock_energy_score"
    const val KEY_UNLOCK_SKIN_TEMP = "unlock_skin_temp"
    const val KEY_UNLOCK_MEDICATION = "unlock_medication"
    const val KEY_UNLOCK_DEV_FEATURE_MGR = "unlock_feature_manager"

    // 3b) 已从 WatchTweaks 迁入的系统增强开关（SHM 血压心电 / 三星日程写入放行 / 默认文件选择器优先 MT）
    const val KEY_SHM_UNLOCK = "shm_unlock_enabled"
    const val KEY_SAMSUNG_CALENDAR_BRIDGE = "samsung_calendar_bridge_enabled"
    const val KEY_FILE_PICKER_PREFER_MT = "file_picker_prefer_mt"

    // 3c) 防自动返回表盘 / 禁止页面自动翻转 + 手表内置直连 AI 优先 + 分应用自定义区域（天气国内源 / 跑步高德地图）
    const val KEY_NO_AUTO_RETURN_CLOCK = "no_auto_return_clock"
    const val KEY_LOCK_SCREEN_ROTATION = "lock_screen_rotation"
    const val KEY_NO_CHARGING_ANIM_INTERACTIVE = "no_charging_anim_interactive"
    const val KEY_PREFER_WATCH_DIRECT_AI = "prefer_watch_direct_ai"
    const val KEY_WEATHER_REGION_CN = "region_weather_cn"
    const val KEY_SHEALTH_MAP_REGION_CN = "region_shealth_map_cn"

    // 3d) 双省电模式：「让你的使用更省电」(独立纯黑表盘+后台休眠) 与 设置页「日常省电」(不换表盘轻量后台省电)
    const val KEY_ULTRA_POWER_SAVE_ACTIVE = "ultra_power_save_active"
    const val KEY_ULTRA_FROZEN_COUNT = "ultra_power_save_frozen_count"
    const val KEY_ULTRA_ENHANCE_ENABLED = "ultra_power_save_enhance_enabled"
    const val KEY_DAILY_POWER_SAVE = "daily_power_save_enabled"
    const val KEY_OTA_BLOCK_ENABLED = "ota_block_enabled"
    const val KEY_POWER_SAVE_LINK_SYSTEM = "power_save_link_system"
    const val KEY_HEARING_BG_SAMPLING = "hearing_bg_sampling_enabled"
    const val KEY_CHECKUP_SHOW_LIVE_DATA = "checkup_show_live_data"
    const val KEY_REMINDER_DAYS = "health_reminder_days"
    const val KEY_AUTO_CHECKUP_MODE = "auto_checkup_mode"
    const val KEY_AUTO_CHECKUP_LAST_TS = "auto_checkup_last_ts"
    const val KEY_AUTO_FREEZE_LAST_COUNT = "daily_auto_freeze_last_count"
    const val KEY_AUTO_FREEZE_LAST_TS = "daily_auto_freeze_last_ts"
    const val KEY_BG_FREEZE_WHITELIST = "bg_freeze_whitelist_csv"

    // 4) 跨进程最新体检报告镜像（供三星健康首页卡片、页内报告弹窗与表盘绿色小组件共享）
    const val KEY_RPT_SCORE = "shealth_rpt_score"
    const val KEY_RPT_PREV_SCORE = "shealth_rpt_prev_score"
    const val KEY_RPT_MODEL = "shealth_rpt_model"
    const val KEY_RPT_TIME = "shealth_rpt_time"
    const val KEY_RPT_METRICS_BRIEF = "shealth_rpt_metrics_brief"
    const val KEY_RPT_METRICS_DETAIL = "shealth_rpt_metrics_detail"
    const val KEY_RPT_METRICS_JSON = "shealth_rpt_metrics_json"
    const val KEY_RPT_SUMMARY = "shealth_rpt_summary"
    const val KEY_RPT_FULL = "shealth_rpt_full"
    const val KEY_RPT_DURATION_MS = "shealth_rpt_duration_ms"
    const val KEY_RPT_STATE = "shealth_rpt_state"
    const val KEY_RPT_HISTORY_JSON = "shealth_rpt_history_json"
    const val KEY_PENDING_SNAPSHOT_TS = "shealth_pending_snapshot_ts"
    const val KEY_RPT_REMINDER_ADDED_TS = "shealth_rpt_reminder_added_ts"
    const val KEY_INJECTED_REMINDERS_JSON = "shealth_injected_reminders_json"
    const val KEY_PENDING_PHONE_REMINDERS_JSON = "pending_phone_reminders_json"
    const val KEY_PENDING_UPLOAD_REPORT_JSON = "pending_upload_report_json"

    // 4b) 跨进程环境噪音/听力监测镜像（含手机三星健康入库确认状态）
    const val KEY_NOISE_LAST_DB = "noise_last_db"
    const val KEY_NOISE_AVG_DB = "noise_avg_db"
    const val KEY_NOISE_PEAK_DB = "noise_peak_db"
    const val KEY_NOISE_LAST_TS = "noise_last_ts"
    const val KEY_NOISE_ALERT_DB = "noise_alert_threshold_db"
    const val KEY_NOISE_SYNC_STATE = "noise_sync_state"
    const val KEY_NOISE_SYNC_MSG = "noise_sync_msg"
    const val KEY_NOISE_SYNC_TS = "noise_sync_ts"

    // 5) 绿色表盘小组件直达三星健康页内体检/报告的短生命周期指令（10s TTL，兼容冷启动）
    private const val KEY_PENDING_ACTION = "shealth_pending_action"
    private const val KEY_PENDING_ACTION_TS = "shealth_pending_action_ts"

    @Volatile private var xPrefs: XSharedPreferences? = null
    @Volatile private var lastXPrefsStatMs: Long = 0L
    @Volatile private var lastConsumedPendingTs: Long = 0L

    @Suppress("DEPRECATION")
    fun prefs(context: Context): SharedPreferences = try {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_WORLD_READABLE)
    } catch (_: SecurityException) {
        context.applicationContext.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
    }

    fun isEnabledApp(context: Context, key: String, defaultValue: Boolean = true): Boolean =
        prefs(context).getBoolean(key, defaultValue)

    fun setEnabled(context: Context, key: String, enabled: Boolean) {
        prefs(context).edit().putBoolean(key, enabled).commit()
    }

    fun getRegionProfileApp(context: Context, section: RegionSection): RegionProfile {
        val sp = prefs(context)
        val raw = sp.getString(section.prefKey, null)
        if (!raw.isNullOrBlank()) {
            return RegionProfile.fromCode(raw, section.optimalDefault)
        }
        val legacy = section.legacyBoolKey
        if (legacy != null && sp.contains(legacy) && !sp.getBoolean(legacy, true)) {
            return RegionProfile.SYSTEM
        }
        return section.optimalDefault
    }

    fun setRegionProfile(context: Context, section: RegionSection, profile: RegionProfile) {
        val ed = prefs(context).edit().putString(section.prefKey, profile.code)
        section.legacyBoolKey?.let { legacy ->
            ed.putBoolean(legacy, profile == RegionProfile.CN)
        }
        ed.commit()
    }

    fun resetAllRegionProfilesToOptimal(context: Context) {
        val ed = prefs(context).edit()
        for (section in RegionSection.entries) {
            ed.putString(section.prefKey, section.optimalDefault.code)
            section.legacyBoolKey?.let { legacy ->
                ed.putBoolean(legacy, section.optimalDefault == RegionProfile.CN)
            }
        }
        ed.commit()
    }

    fun buildRegionSummaryApp(context: Context): String {
        val parts = listOf(
            RegionSection.WEATHER,
            RegionSection.SHEALTH_MAP,
            RegionSection.SHEALTH_HEALTH,
            RegionSection.SHM
        ).map { s ->
            val p = getRegionProfileApp(context, s)
            val short = if (p == RegionProfile.SYSTEM) "系统" else p.shortLabel.substringBefore(' ')
            "${s.shortTitle}:$short"
        }
        return parts.joinToString(" · ")
    }

    fun setPendingSHealthAction(context: Context, action: String, ts: Long = System.currentTimeMillis()): Long {
        prefs(context).edit()
            .putString(KEY_PENDING_ACTION, action)
            .putLong(KEY_PENDING_ACTION_TS, ts)
            .commit()
        return ts
    }

    fun saveLatestReportForSHealth(
        context: Context,
        report: WatchAiReport?,
        snapshot: CheckupSnapshot?
    ) {
        val items = snapshot?.items.orEmpty()
        val measured = items.filter { it.status != "pending_measure" }
        val brief = measured.take(4).joinToString(" · ") { m ->
            "${m.label}${m.value}${m.unit}"
        }
        val detail = items.joinToString("\n") { m ->
            val u = if (m.unit.isNotBlank()) " ${m.unit}" else ""
            "• ${m.label}：${m.value}$u"
        }
        val itemsJson = if (items.isNotEmpty()) {
            val arr = org.json.JSONArray()
            for (m in items) {
                arr.put(org.json.JSONObject().apply {
                    put("key", m.key)
                    put("label", m.label)
                    put("value", m.value)
                    put("unit", m.unit)
                    put("source", m.source)
                    put("status", m.status)
                })
            }
            arr.toString()
        } else ""

        val sp = prefs(context)
        val ed = sp.edit()
        if (brief.isNotBlank()) ed.putString(KEY_RPT_METRICS_BRIEF, brief)
        if (detail.isNotBlank()) ed.putString(KEY_RPT_METRICS_DETAIL, detail.take(1800))
        if (itemsJson.isNotBlank()) ed.putString(KEY_RPT_METRICS_JSON, itemsJson.take(4000))
        if (report != null) {
            val oldScore = sp.getInt(KEY_RPT_SCORE, -1)
            val oldTime = sp.getLong(KEY_RPT_TIME, 0L)
            if (oldScore >= 0 && report.score >= 0 && report.timestamp > 0L && oldTime > 0L && oldTime != report.timestamp) {
                ed.putInt(KEY_RPT_PREV_SCORE, oldScore)
            }
            ed.putInt(KEY_RPT_SCORE, report.score)
                .putString(KEY_RPT_MODEL, report.model.take(80))
                .putLong(KEY_RPT_TIME, report.timestamp)
                .putString(KEY_RPT_SUMMARY, report.watchSummary.take(800))
                .putString(KEY_RPT_FULL, report.fullReport.take(4000))
                .putLong(KEY_RPT_DURATION_MS, report.durationMs)
                .putString(KEY_RPT_STATE, "done")
                .putLong(KEY_PENDING_SNAPSHOT_TS, 0L)
            if (report.score >= 0 && report.timestamp > 0L) {
                val histRaw = sp.getString(KEY_RPT_HISTORY_JSON, "[]").orEmpty()
                val histArr = runCatching { org.json.JSONArray(histRaw) }.getOrDefault(org.json.JSONArray())
                val merged = mutableListOf<Pair<Long, Int>>()
                for (i in 0 until histArr.length()) {
                    val o = histArr.optJSONObject(i) ?: continue
                    val t = o.optLong("ts", 0L)
                    val s = o.optInt("score", -1)
                    if (t > 0L && s >= 0 && t != report.timestamp) {
                        merged.add(t to s)
                    }
                }
                merged.add(report.timestamp to report.score)
                val trimmed = merged.sortedBy { it.first }.takeLast(14)
                val outArr = org.json.JSONArray()
                for ((t, s) in trimmed) {
                    outArr.put(org.json.JSONObject().put("ts", t).put("score", s))
                }
                ed.putString(KEY_RPT_HISTORY_JSON, outArr.toString())
            }
        }
        ed.commit()
    }

    fun markOfflineSnapshotPending(context: Context, snapshotTs: Long) {
        prefs(context).edit()
            .putString(KEY_RPT_STATE, "waiting_phone")
            .putLong(KEY_PENDING_SNAPSHOT_TS, if (snapshotTs > 0L) snapshotTs else System.currentTimeMillis())
            .commit()
    }

    fun setReportState(context: Context, state: String) {
        prefs(context).edit().putString(KEY_RPT_STATE, state).commit()
    }

    fun markReportRemindersAdded(context: Context, reportTs: Long) {
        val ts = if (reportTs > 0L) reportTs else System.currentTimeMillis()
        prefs(context).edit().putLong(KEY_RPT_REMINDER_ADDED_TS, ts).commit()
    }

    fun isReportRemindersAddedHook(reportTs: Long): Boolean {
        if (reportTs <= 0L) return false
        val addedTs = getXPrefs()?.getLong(KEY_RPT_REMINDER_ADDED_TS, 0L) ?: 0L
        return addedTs == reportTs
    }

    fun readInjectedRemindersJson(context: Context): String =
        prefs(context).getString(KEY_INJECTED_REMINDERS_JSON, "").orEmpty()

    fun saveInjectedRemindersJson(context: Context, json: String) {
        prefs(context).edit().putString(KEY_INJECTED_REMINDERS_JSON, json.take(6000)).commit()
    }

    fun savePendingPhoneReminders(context: Context, json: String) {
        prefs(context).edit().putString(KEY_PENDING_PHONE_REMINDERS_JSON, json.take(6000)).commit()
    }

    fun readPendingPhoneReminders(context: Context): String =
        prefs(context).getString(KEY_PENDING_PHONE_REMINDERS_JSON, "").orEmpty()

    fun clearPendingPhoneReminders(context: Context) {
        prefs(context).edit().remove(KEY_PENDING_PHONE_REMINDERS_JSON).commit()
    }

    fun savePendingUploadReport(context: Context, json: String) {
        prefs(context).edit().putString(KEY_PENDING_UPLOAD_REPORT_JSON, json.take(12_000)).commit()
    }

    fun readPendingUploadReport(context: Context): String =
        prefs(context).getString(KEY_PENDING_UPLOAD_REPORT_JSON, "").orEmpty()

    fun clearPendingUploadReport(context: Context) {
        prefs(context).edit().remove(KEY_PENDING_UPLOAD_REPORT_JSON).commit()
    }

    fun getNoiseAlertThresholdApp(context: Context): Int =
        prefs(context).getInt(KEY_NOISE_ALERT_DB, 85).coerceIn(75, 100)

    fun setNoiseAlertThreshold(context: Context, thresholdDb: Int) {
        prefs(context).edit().putInt(KEY_NOISE_ALERT_DB, thresholdDb.coerceIn(75, 100)).commit()
    }

    fun saveNoiseReading(
        context: Context,
        lastDb: Float,
        avgDb: Float,
        peakDb: Float,
        alertThresholdDb: Int
    ) {
        prefs(context).edit()
            .putFloat(KEY_NOISE_LAST_DB, lastDb)
            .putFloat(KEY_NOISE_AVG_DB, avgDb)
            .putFloat(KEY_NOISE_PEAK_DB, peakDb)
            .putLong(KEY_NOISE_LAST_TS, System.currentTimeMillis())
            .putInt(KEY_NOISE_ALERT_DB, alertThresholdDb.coerceIn(75, 100))
            .commit()
    }

    fun saveNoiseSyncStatus(context: Context, state: String, msg: String, ts: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putString(KEY_NOISE_SYNC_STATE, state)
            .putString(KEY_NOISE_SYNC_MSG, msg.take(120))
            .putLong(KEY_NOISE_SYNC_TS, ts)
            .commit()
    }

    fun saveLastAutoFreeze(context: Context, count: Int, ts: Long = System.currentTimeMillis()) {
        prefs(context).edit()
            .putInt(KEY_AUTO_FREEZE_LAST_COUNT, count.coerceAtLeast(0))
            .putLong(KEY_AUTO_FREEZE_LAST_TS, ts)
            .commit()
    }

    fun readLastAutoFreezeCount(context: Context): Int =
        prefs(context).getInt(KEY_AUTO_FREEZE_LAST_COUNT, 0).coerceAtLeast(0)

    fun readLastAutoFreezeTs(context: Context): Long =
        prefs(context).getLong(KEY_AUTO_FREEZE_LAST_TS, 0L).coerceAtLeast(0L)

    fun readFreezeWhitelist(context: Context): Set<String> =
        prefs(context).getString(KEY_BG_FREEZE_WHITELIST, "").orEmpty()
            .split(',')
            .map { it.trim() }
            .filter { it.isNotEmpty() }
            .toSet()

    fun getReminderDaysApp(context: Context): Int =
        prefs(context).getInt(KEY_REMINDER_DAYS, 1).coerceIn(1, 7)

    fun setReminderDays(context: Context, days: Int) {
        prefs(context).edit().putInt(KEY_REMINDER_DAYS, days.coerceIn(1, 7)).commit()
    }

    fun getReminderDaysHook(): Int =
        (getXPrefs()?.getInt(KEY_REMINDER_DAYS, 1) ?: 1).coerceIn(1, 7)

    fun getAutoCheckupModeApp(context: Context): String =
        normalizeAutoCheckupMode(prefs(context).getString(KEY_AUTO_CHECKUP_MODE, "daily_2"))

    fun setAutoCheckupMode(context: Context, mode: String) {
        prefs(context).edit().putString(KEY_AUTO_CHECKUP_MODE, normalizeAutoCheckupMode(mode)).commit()
    }

    fun getAutoCheckupModeHook(): String =
        normalizeAutoCheckupMode(getXPrefs()?.getString(KEY_AUTO_CHECKUP_MODE, "daily_2"))

    fun normalizeAutoCheckupMode(raw: String?): String = when (raw) {
        "daily_1", "daily_2", "daily_3", "every_4h", "manual" -> raw
        else -> "daily_2"
    }

    fun autoCheckupModeLabel(mode: String): String = when (normalizeAutoCheckupMode(mode)) {
        "daily_1" -> "每天 1 次"
        "daily_2" -> "每天 2 次"
        "daily_3" -> "每天 3 次"
        "every_4h" -> "每 4 小时"
        else -> "仅手动测量"
    }

    fun autoCheckupIntervalMs(mode: String): Long = when (normalizeAutoCheckupMode(mode)) {
        "daily_1" -> 20 * 3600_000L
        "daily_2" -> 10 * 3600_000L
        "daily_3" -> 7 * 3600_000L
        "every_4h" -> 4 * 3600_000L
        else -> Long.MAX_VALUE
    }

    fun getAutoCheckupLastTs(context: Context): Long =
        prefs(context).getLong(KEY_AUTO_CHECKUP_LAST_TS, 0L).coerceAtLeast(0L)

    fun setAutoCheckupLastTs(context: Context, ts: Long = System.currentTimeMillis()) {
        prefs(context).edit().putLong(KEY_AUTO_CHECKUP_LAST_TS, ts).commit()
    }

    fun formatElapsedSec(durationMs: Long): String {
        if (durationMs <= 0L) return ""
        val sec = durationMs / 1000.0
        return if (sec < 10.0) {
            String.format(java.util.Locale.US, "%.1f秒", sec.coerceAtLeast(0.1))
        } else {
            "${kotlin.math.round(sec).toInt()}秒"
        }
    }

    fun formatShortCheckupTime(ts: Long): String {
        if (ts <= 0L) return ""
        val calNow = java.util.Calendar.getInstance()
        val calTs = java.util.Calendar.getInstance().apply { timeInMillis = ts }
        val sameDay = calNow.get(java.util.Calendar.YEAR) == calTs.get(java.util.Calendar.YEAR) &&
            calNow.get(java.util.Calendar.DAY_OF_YEAR) == calTs.get(java.util.Calendar.DAY_OF_YEAR)
        val pattern = if (sameDay) "HH:mm" else "MM-dd HH:mm"
        return java.text.SimpleDateFormat(pattern, java.util.Locale.getDefault()).format(java.util.Date(ts))
    }

    private fun getXPrefs(forceReload: Boolean = false): XSharedPreferences? {
        return try {
            var cached = xPrefs
            val now = android.os.SystemClock.uptimeMillis()
            if (cached != null && !forceReload && (now - lastXPrefsStatMs) < 3_000L) {
                return cached
            }
            if (cached == null || !cached.file.canRead()) {
                cached = XSharedPreferences(MODULE_PKG, PREFS_NAME)
                xPrefs = cached
            }
            lastXPrefsStatMs = now
            if (cached.file.canRead()) {
                if (forceReload || cached.hasFileChanged()) cached.reload()
                cached
            } else {
                null
            }
        } catch (_: Throwable) {
            null
        }
    }

    fun isEnabledHook(key: String, defaultValue: Boolean = true): Boolean =
        getXPrefs()?.getBoolean(key, defaultValue) ?: defaultValue

    fun getRegionProfileHook(section: RegionSection): RegionProfile {
        val xp = getXPrefs() ?: return section.optimalDefault
        val raw = xp.getString(section.prefKey, null)
        if (!raw.isNullOrBlank()) {
            return RegionProfile.fromCode(raw, section.optimalDefault)
        }
        val legacy = section.legacyBoolKey
        if (legacy != null && xp.contains(legacy) && !xp.getBoolean(legacy, true)) {
            return RegionProfile.SYSTEM
        }
        return section.optimalDefault
    }

    fun consumePendingSHealthActionHook(): String? {
        val xp = getXPrefs(forceReload = true) ?: return null
        val ts = xp.getLong(KEY_PENDING_ACTION_TS, 0L)
        if (ts <= 0L || ts == lastConsumedPendingTs) return null
        if (System.currentTimeMillis() - ts > 45_000L) return null
        val action = xp.getString(KEY_PENDING_ACTION, null)?.takeIf { it.isNotBlank() } ?: return null
        lastConsumedPendingTs = ts
        return action
    }

    fun readLatestReportHook(forceReload: Boolean = false): CachedWatchReport? {
        val xp = getXPrefs(forceReload) ?: return null
        val summary = xp.getString(KEY_RPT_SUMMARY, "").orEmpty()
        val full = xp.getString(KEY_RPT_FULL, "").orEmpty()
        val metricsJson = xp.getString(KEY_RPT_METRICS_JSON, "").orEmpty()
        val state = xp.getString(KEY_RPT_STATE, "idle").orEmpty()
        val pendingTs = xp.getLong(KEY_PENDING_SNAPSHOT_TS, 0L)
        if (summary.isBlank() && full.isBlank() && metricsJson.isBlank() &&
            state != "analyzing" && state != "waiting_phone" && state != "cached"
        ) return null
        return CachedWatchReport(
            score = xp.getInt(KEY_RPT_SCORE, -1),
            model = xp.getString(KEY_RPT_MODEL, "").orEmpty(),
            timestamp = xp.getLong(KEY_RPT_TIME, 0L),
            metricsBrief = xp.getString(KEY_RPT_METRICS_BRIEF, "").orEmpty(),
            metricsDetail = xp.getString(KEY_RPT_METRICS_DETAIL, "").orEmpty(),
            metricsJson = metricsJson,
            summary = summary,
            fullReport = full,
            durationMs = xp.getLong(KEY_RPT_DURATION_MS, 0L),
            state = state,
            prevScore = xp.getInt(KEY_RPT_PREV_SCORE, -1),
            pendingSnapshotTs = pendingTs
        )
    }

    fun readReportHistoryHook(): List<Pair<Long, Int>> {
        val xp = getXPrefs() ?: return emptyList()
        val raw = xp.getString(KEY_RPT_HISTORY_JSON, "").orEmpty()
        if (raw.isBlank()) return emptyList()
        return runCatching {
            val arr = org.json.JSONArray(raw)
            val list = ArrayList<Pair<Long, Int>>(arr.length())
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                val t = o.optLong("ts", 0L)
                val s = o.optInt("score", -1)
                if (t > 0L && s >= 0) list.add(t to s)
            }
            list.sortedBy { it.first }
        }.getOrDefault(emptyList())
    }

    fun readNoiseStatusHook(): CachedNoiseStatus? {
        val xp = getXPrefs() ?: return null
        val ts = xp.getLong(KEY_NOISE_LAST_TS, 0L)
        val syncState = xp.getString(KEY_NOISE_SYNC_STATE, "").orEmpty()
        val syncMsg = xp.getString(KEY_NOISE_SYNC_MSG, "").orEmpty()
        val syncTs = xp.getLong(KEY_NOISE_SYNC_TS, 0L)
        if (ts <= 0L && syncState.isBlank()) return null
        return CachedNoiseStatus(
            lastDb = xp.getFloat(KEY_NOISE_LAST_DB, 0f),
            avgDb = xp.getFloat(KEY_NOISE_AVG_DB, 0f),
            peakDb = xp.getFloat(KEY_NOISE_PEAK_DB, 0f),
            timestamp = ts,
            alertThresholdDb = xp.getInt(KEY_NOISE_ALERT_DB, 85),
            syncState = syncState,
            syncMsg = syncMsg,
            syncTs = syncTs
        )
    }
}
