package com.watchbetter.companion.hook

import android.content.Context
import android.content.SharedPreferences
import com.watchbetter.companion.HealthReportRecord
import de.robv.android.xposed.XSharedPreferences

/**
 * 供手机端 UI 自检 LSPosed 模块是否真正激活（由 PhoneHookEntry 在本进程 Hook 为 true）。
 */
object CompanionHookStatus {
    fun isModuleActive(): Boolean = false
}

data class CachedPhoneReport(
    val id: String,
    val score: Int,
    val model: String,
    val device: String,
    val timestamp: Long,
    val metricsLine: String,
    val watchSummary: String,
    val fullReport: String
) {
    fun hasContent(): Boolean = fullReport.isNotBlank() || watchSummary.isNotBlank()
}

/**
 * 手机端伴侣跨进程配置（App 写 MODE_WORLD_READABLE + commit，Hook 侧 XSharedPreferences 热重载）。
 * 绝不保存任何 API Key，仅存放补丁开关与最近一次脱敏体检报告摘要。
 */
object PhoneHookPrefs {
    const val MODULE_PKG = "com.watchbetter.companion"
    const val PREFS_NAME = "wb_phone_hooks"

    const val KEY_SHM_UNLOCK = "phone_shm_unlock_enabled"
    const val KEY_SHEALTH_REPORT_OVERLAY = "phone_shealth_report_overlay"
    const val KEY_SHEALTH_CAPABILITY_UNLOCK = "phone_shealth_capability_unlock"

    enum class PhoneRegionProfile(
        val code: String,
        val displayName: String,
        val shortLabel: String,
        val iso: String,
        val salesCode: String,
        val countryName: String,
        val weatherCp: String
    ) {
        CN("CN", "中国大陆 (国行)", "国行 CN", "CN", "CHC", "China", "HUA"),
        US("US", "美国 (国际全功能)", "美版 US", "US", "XAA", "United States", "TWC"),
        KR("KR", "韩国 (原厂首发)", "韩版 KR", "KR", "KOO", "KOREA", "KOR"),
        HK("HK", "中国香港 (港版)", "港版 HK", "HK", "TGY", "Hong Kong", "TWC"),
        JP("JP", "日本 (日版)", "日版 JP", "JP", "XJP", "Japan", "JPN"),
        EU("EU", "欧洲 (欧版)", "欧版 EU", "DE", "EUX", "Germany", "TWC"),
        SYSTEM("SYSTEM", "跟随系统原版", "跟随系统", "", "", "", "");

        companion object {
            fun fromCode(code: String?, fallback: PhoneRegionProfile): PhoneRegionProfile {
                if (code.isNullOrBlank()) return fallback
                return entries.firstOrNull { it.code.equals(code.trim(), ignoreCase = true) } ?: fallback
            }
        }
    }

    enum class PhoneRegionSection(
        val id: String,
        val prefKey: String,
        val title: String,
        val desc: String,
        val optimalDefault: PhoneRegionProfile
    ) {
        WATCH7_WEATHER(
            id = "watch7_weather",
            prefKey = "phone_region_watch7_weather",
            title = "手表天气同步源 (Watch7 Manager)",
            desc = "决定蓝牙同步给手表的天气服务商（默认国行 HUA 华风爱科）",
            optimalDefault = PhoneRegionProfile.CN
        ),
        PHONE_SHEALTH(
            id = "phone_shealth",
            prefKey = "phone_region_shealth",
            title = "手机端三星健康",
            desc = "控制用药提醒、能量分与高阶功能地区校验（默认美版 XAA）",
            optimalDefault = PhoneRegionProfile.US
        ),
        PHONE_SHM(
            id = "phone_shm",
            prefKey = "phone_region_shm",
            title = "手机端健康监测器 (SHM)",
            desc = "控制血压 / 心电 ECG2 / 呼吸暂停地区策略（默认韩版 KOO）",
            optimalDefault = PhoneRegionProfile.KR
        )
    }

    private const val KEY_RPT_ID = "latest_rpt_id"
    private const val KEY_RPT_SCORE = "latest_rpt_score"
    private const val KEY_RPT_MODEL = "latest_rpt_model"
    private const val KEY_RPT_DEVICE = "latest_rpt_device"
    private const val KEY_RPT_TIME = "latest_rpt_time"
    private const val KEY_RPT_METRICS = "latest_rpt_metrics"
    private const val KEY_RPT_SUMMARY = "latest_rpt_summary"
    private const val KEY_RPT_FULL = "latest_rpt_full"
    private const val KEY_REPORTS_JSON = "recent_reports_json_v1"
    private const val KEY_PENDING_WATCH_NOISE = "pending_watch_noise_json_v1"
    private const val KEY_PENDING_OPEN_REPORT_TS = "pending_open_report_ts_v1"

    @Volatile private var xPrefs: XSharedPreferences? = null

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

    fun getRegionProfileApp(context: Context, section: PhoneRegionSection): PhoneRegionProfile {
        val raw = prefs(context).getString(section.prefKey, null)
        return PhoneRegionProfile.fromCode(raw, section.optimalDefault)
    }

    fun setRegionProfile(context: Context, section: PhoneRegionSection, profile: PhoneRegionProfile) {
        prefs(context).edit().putString(section.prefKey, profile.code).commit()
    }

    fun resetAllRegionProfilesToOptimal(context: Context) {
        val ed = prefs(context).edit()
        for (section in PhoneRegionSection.entries) {
            ed.putString(section.prefKey, section.optimalDefault.code)
        }
        ed.commit()
    }

    fun saveLatestReportMirror(context: Context, record: HealthReportRecord?) {
        val ed = prefs(context).edit()
        if (record == null) {
            ed.remove(KEY_RPT_ID)
                .remove(KEY_RPT_SCORE)
                .remove(KEY_RPT_MODEL)
                .remove(KEY_RPT_DEVICE)
                .remove(KEY_RPT_TIME)
                .remove(KEY_RPT_METRICS)
                .remove(KEY_RPT_SUMMARY)
                .remove(KEY_RPT_FULL)
                .commit()
            return
        }
        val metricsLine = record.metrics
            .filter { it.status != "pending_measure" }
            .take(6)
            .joinToString(" · ") { m ->
                "${m.label} ${m.value}${m.unit}"
            }
        val modelText = listOf(record.providerName, record.model)
            .filter { it.isNotBlank() }
            .joinToString(" · ")
        ed.putString(KEY_RPT_ID, record.id)
            .putInt(KEY_RPT_SCORE, record.score)
            .putString(KEY_RPT_MODEL, modelText)
            .putString(KEY_RPT_DEVICE, record.device)
            .putLong(KEY_RPT_TIME, record.timestamp)
            .putString(KEY_RPT_METRICS, metricsLine)
            .putString(KEY_RPT_SUMMARY, record.watchSummary.take(400))
            .putString(KEY_RPT_FULL, record.fullReport.take(4000))
            .commit()
    }

    /** 镜像最近 10 份完整体检报告 JSON（不含 API Key），避开 Android 11+ ContentProvider 包可见性拦截 */
    fun saveReportsMirror(context: Context, list: List<HealthReportRecord>) {
        val valid = list
            .filter { it.fullReport.isNotBlank() || it.watchSummary.isNotBlank() || it.metrics.isNotEmpty() }
            .take(10)
        val arr = org.json.JSONArray()
        for (r in valid) {
            val mArr = org.json.JSONArray()
            for (m in r.metrics) {
                mArr.put(org.json.JSONObject().apply {
                    put("key", m.key)
                    put("label", m.label)
                    put("value", m.value)
                    put("unit", m.unit)
                    put("source", m.source)
                    put("status", m.status)
                })
            }
            val modelLabel = listOf(r.providerName, r.model).filter { it.isNotBlank() }.joinToString(" · ")
            arr.put(org.json.JSONObject().apply {
                put("id", r.id)
                put("timestamp", r.timestamp)
                put("device", r.device)
                put("model", modelLabel)
                put("score", r.score)
                put("watchSummary", r.watchSummary.take(600))
                put("fullReport", r.fullReport.take(6000))
                put("metrics", mArr)
            })
        }
        prefs(context).edit().putString(KEY_REPORTS_JSON, arr.toString()).commit()
    }

    fun readReportsJsonHook(): String? {
        val xp = getXPrefs() ?: return null
        return xp.getString(KEY_REPORTS_JSON, null)?.takeIf { it.isNotBlank() }
    }

    fun savePendingWatchNoise(context: Context, noiseJson: String) {
        prefs(context).edit().putString(KEY_PENDING_WATCH_NOISE, noiseJson.take(2048)).commit()
    }

    fun readPendingWatchNoiseHook(): String? {
        val xp = getXPrefs() ?: return null
        return xp.getString(KEY_PENDING_WATCH_NOISE, null)?.takeIf { it.isNotBlank() }
    }

    fun markPendingOpenReport(context: Context): Long {
        val ts = System.currentTimeMillis()
        prefs(context).edit().putLong(KEY_PENDING_OPEN_REPORT_TS, ts).commit()
        return ts
    }

    fun readPendingOpenReportTsHook(): Long {
        val xp = getXPrefs() ?: return 0L
        return xp.getLong(KEY_PENDING_OPEN_REPORT_TS, 0L)
    }

    private fun getXPrefs(): XSharedPreferences? {
        return try {
            var cached = xPrefs
            if (cached == null || !cached.file.canRead()) {
                cached = XSharedPreferences(MODULE_PKG, PREFS_NAME)
                xPrefs = cached
            }
            if (cached.file.canRead()) {
                if (cached.hasFileChanged()) cached.reload()
                cached
            } else null
        } catch (_: Throwable) {
            null
        }
    }

    fun isEnabledHook(key: String, defaultValue: Boolean = true): Boolean =
        getXPrefs()?.getBoolean(key, defaultValue) ?: defaultValue

    fun getRegionProfileHook(section: PhoneRegionSection): PhoneRegionProfile {
        val raw = getXPrefs()?.getString(section.prefKey, null)
        return PhoneRegionProfile.fromCode(raw, section.optimalDefault)
    }

    fun readLatestReportHook(): CachedPhoneReport? {
        val xp = getXPrefs() ?: return null
        val full = xp.getString(KEY_RPT_FULL, "").orEmpty()
        val summary = xp.getString(KEY_RPT_SUMMARY, "").orEmpty()
        if (full.isBlank() && summary.isBlank()) return null
        return CachedPhoneReport(
            id = xp.getString(KEY_RPT_ID, "").orEmpty(),
            score = xp.getInt(KEY_RPT_SCORE, -1),
            model = xp.getString(KEY_RPT_MODEL, "").orEmpty(),
            device = xp.getString(KEY_RPT_DEVICE, "Galaxy Watch 7").orEmpty(),
            timestamp = xp.getLong(KEY_RPT_TIME, 0L),
            metricsLine = xp.getString(KEY_RPT_METRICS, "").orEmpty(),
            watchSummary = summary,
            fullReport = full
        )
    }
}
