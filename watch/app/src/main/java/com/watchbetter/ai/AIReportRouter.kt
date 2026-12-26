package com.watchbetter.ai

import android.content.Context
import android.net.ConnectivityManager
import android.net.NetworkCapabilities
import android.util.Log
import com.watchbetter.companion.CompanionLink
import com.watchbetter.health.CheckupSnapshot
import com.watchbetter.health.WatchAiConfig
import com.watchbetter.health.WatchAiReport
import com.watchbetter.health.WatchStatusNotice
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

/**
 * 体检数据 → AI 报告三级自动路由（蓝牙伴侣优先 → 手表 Wi-Fi 直连兜底 → 离线缓存重连补发）。
 */
object AIReportRouter {

    private const val TAG = "WatchBetter/AIRoute"
    private const val PREFS = "wb_ai_route"
    private const val KEY_PENDING = "pending_snapshot_json"
    private const val KEY_LAST_REPORT = "last_report_v2"
    private const val KEY_LAST_SNAPSHOT = "last_snapshot_v2"
    private const val KEY_SYNCED_CONFIG = "synced_ai_config_v2"

    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }

    private val _latestReport = MutableStateFlow<WatchAiReport?>(null)
    val latestReport: StateFlow<WatchAiReport?> = _latestReport.asStateFlow()

    private val _latestSnapshot = MutableStateFlow<CheckupSnapshot?>(null)
    val latestSnapshot: StateFlow<CheckupSnapshot?> = _latestSnapshot.asStateFlow()

    private val _liveStatus = MutableStateFlow<WatchStatusNotice?>(null)
    val liveStatus: StateFlow<WatchStatusNotice?> = _liveStatus.asStateFlow()

    private val _syncedConfig = MutableStateFlow(WatchAiConfig())
    val syncedConfig: StateFlow<WatchAiConfig> = _syncedConfig.asStateFlow()

    @Volatile private var appContext: Context? = null
    @Volatile private var lastSubmittedAtMs: Long = 0L

    enum class RouteResult { COMPANION, CLOUD, CACHED }

    fun init(context: Context) {
        val ctx = context.applicationContext
        appContext = ctx
        val sp = ctx.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        if (_latestReport.value == null) {
            sp.getString(KEY_LAST_REPORT, null)?.let { raw ->
                runCatching { _latestReport.value = json.decodeFromString<WatchAiReport>(raw) }
            }
        }
        if (_latestSnapshot.value == null) {
            sp.getString(KEY_LAST_SNAPSHOT, null)?.let { raw ->
                runCatching { _latestSnapshot.value = json.decodeFromString<CheckupSnapshot>(raw) }
            }
        }
        sp.getString(KEY_SYNCED_CONFIG, null)?.let { raw ->
            runCatching { _syncedConfig.value = json.decodeFromString<WatchAiConfig>(raw) }
        }
    }

    fun saveSnapshot(context: Context, snapshot: CheckupSnapshot): String {
        val raw = json.encodeToString(snapshot)
        _latestSnapshot.value = snapshot
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_SNAPSHOT, raw).apply()
        // 仅镜像新采集指标，绝不把旧缓存报告重新标记为 done 覆盖离线新测状态！
        com.watchbetter.WatchBetterPrefs.saveLatestReportForSHealth(context, null, snapshot)
        com.watchbetter.tile.CheckupTileService.requestRefresh(context)
        com.watchbetter.tile.ReportTileService.requestRefresh(context)
        return raw
    }

    fun isWatchOnline(context: Context): Boolean = hasNetwork(context)

    fun saveLocalConfig(context: Context, cfg: WatchAiConfig) {
        _syncedConfig.value = cfg
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_SYNCED_CONFIG, json.encodeToString(cfg)).apply()
    }

    suspend fun submitAuto(context: Context, snapshot: CheckupSnapshot): RouteResult {
        init(context)
        val reportJson = saveSnapshot(context, snapshot)
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val preferDirect = com.watchbetter.WatchBetterPrefs.isEnabledApp(
            context, com.watchbetter.WatchBetterPrefs.KEY_PREFER_WATCH_DIRECT_AI, true
        )
        val cfg = _syncedConfig.value

        // 先尝试轻量唤醒并检测手机伴侣直连通道，同时重置旧状态避免 UI 仍停在上一轮旧分数
        withContext(Dispatchers.IO) {
            CompanionLink.wakeAndEnsureConnected(context, maxWaitMs = 1200L)
        }
        com.watchbetter.WatchBetterPrefs.setReportState(context, "analyzing")

        // 策略 A：开启「手表有网直连 AI」且已配好 Key 且手表有网 -> 直接由手表请求 AI 接口，无需依赖手机伴侣！
        if (preferDirect && cfg.isReady() && hasNetwork(context)) {
            val directRes = runWatchDirectAi(context, reportJson, cfg, sp)
            if (directRes != null) return directRes
        }

        // 策略 B：通过手机伴侣蓝牙通道提交（手机端大模型兜底）
        if (CompanionLink.isLinked()) {
            lastSubmittedAtMs = System.currentTimeMillis()
            val ok = withContext(Dispatchers.IO) { CompanionLink.sendReportRequest(reportJson) }
            if (ok) {
                com.watchbetter.WatchBetterPrefs.setReportState(context, "analyzing")
                com.watchbetter.tile.ReportTileService.requestRefresh(context)
                _liveStatus.value = WatchStatusNotice("sent", "已发往手机伴侣，正在等待顶级模型分析...")
                sp.edit().remove(KEY_PENDING).apply()
                Log.i(TAG, "submitted via companion bluetooth")
                return RouteResult.COMPANION
            }
        }

        // 策略 C：若未开优先直连但手机未连且手表有网+有 Key，依然走手表直连云端
        if (!preferDirect && cfg.isReady() && hasNetwork(context)) {
            val directRes = runWatchDirectAi(context, reportJson, cfg, sp)
            if (directRes != null) return directRes
        }

        // 策略 D：离线缓存，等手表连网或连手机伴侣后自动补发（静默等待，不再弹廉价离线等待通知）
        val snapTs = snapshot.time.takeIf { it > 0L } ?: System.currentTimeMillis()
        sp.edit().putString(KEY_PENDING, reportJson).apply()
        com.watchbetter.WatchBetterPrefs.markOfflineSnapshotPending(context, snapTs)
        com.watchbetter.tile.CheckupTileService.requestRefresh(context)
        com.watchbetter.tile.ReportTileService.requestRefresh(context)
        com.watchbetter.health.HealthReminderInjector.cancelOfflineNotification(context)
        _liveStatus.value = WatchStatusNotice("waiting_phone", "请连接至手机以查看您的得分。")
        return RouteResult.CACHED
    }

    private suspend fun runWatchDirectAi(
        context: Context,
        reportJson: String,
        cfg: WatchAiConfig,
        sp: android.content.SharedPreferences
    ): RouteResult? {
        val t0 = System.currentTimeMillis()
        lastSubmittedAtMs = t0
        com.watchbetter.WatchBetterPrefs.setReportState(context, "analyzing")
        com.watchbetter.tile.ReportTileService.requestRefresh(context)
        _liveStatus.value = WatchStatusNotice("analyzing", "手表联网直连 ${cfg.model} 生成报告中...")
        return try {
            val report = withContext(Dispatchers.IO) {
                AIReportGenerator.generateHealthReport(reportJson, cfg)
            }
            val elapsed = (System.currentTimeMillis() - t0).coerceAtLeast(100L)
            val finalReport = report.copy(durationMs = elapsed)
            persistReport(context, finalReport)
            pushWatchReportToPhoneOrQueue(context, finalReport)
            _liveStatus.value = WatchStatusNotice("done", "手表直连生成完成")
            sp.edit().remove(KEY_PENDING).apply()
            RouteResult.CLOUD
        } catch (t: Throwable) {
            Log.w(TAG, "direct cloud failed: ${t.message}")
            com.watchbetter.WatchBetterPrefs.setReportState(context, "error")
            _liveStatus.value = WatchStatusNotice("error", "手表直连失败：${t.message?.take(40) ?: "网络错误"}")
            null
        }
    }

    suspend fun flushPending(context: Context) {
        init(context)
        val sp = context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val pending = sp.getString(KEY_PENDING, null) ?: return
        val cfg = _syncedConfig.value
        val preferDirect = com.watchbetter.WatchBetterPrefs.isEnabledApp(
            context, com.watchbetter.WatchBetterPrefs.KEY_PREFER_WATCH_DIRECT_AI, true
        )
        if (preferDirect && cfg.isReady() && hasNetwork(context)) {
            if (runWatchDirectAi(context, pending, cfg, sp) != null) return
        }
        if (CompanionLink.isLinked()) {
            lastSubmittedAtMs = System.currentTimeMillis()
            val ok = withContext(Dispatchers.IO) { CompanionLink.sendReportRequest(pending) }
            if (ok) {
                com.watchbetter.WatchBetterPrefs.setReportState(context, "analyzing")
                com.watchbetter.tile.ReportTileService.requestRefresh(context)
                sp.edit().remove(KEY_PENDING).apply()
                _liveStatus.value = WatchStatusNotice("sent", "已补发离线体检至手机伴侣分析")
                Log.i(TAG, "flushed pending checkup to companion")
            }
        }
    }

    fun onReportArrived(context: Context, payloadText: String) {
        val parsed = runCatching {
            json.decodeFromString<WatchAiReport>(payloadText)
        }.getOrElse {
            WatchAiReport(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                model = "手机伴侣",
                score = -1,
                watchSummary = payloadText.take(360),
                fullReport = payloadText
            )
        }
        val finalDuration = when {
            parsed.durationMs > 0L -> parsed.durationMs
            lastSubmittedAtMs > 0L -> (System.currentTimeMillis() - lastSubmittedAtMs).coerceIn(300L, 180_000L)
            else -> 0L
        }
        val report = parsed.copy(durationMs = finalDuration)
        persistReport(context, report)
        _liveStatus.value = WatchStatusNotice("done", "报告已生成")
    }

    fun onStatusArrived(payloadText: String) {
        val notice = runCatching {
            json.decodeFromString<WatchStatusNotice>(payloadText)
        }.getOrElse {
            WatchStatusNotice("info", payloadText)
        }
        _liveStatus.value = notice
        val ctx = appContext
        if (ctx != null) {
            when (notice.state) {
                "analyzing", "sent" -> {
                    com.watchbetter.WatchBetterPrefs.setReportState(ctx, "analyzing")
                    com.watchbetter.tile.ReportTileService.requestRefresh(ctx)
                }
                "error" -> {
                    com.watchbetter.WatchBetterPrefs.setReportState(ctx, "error")
                    com.watchbetter.tile.ReportTileService.requestRefresh(ctx)
                }
            }
        }
    }

    fun onConfigSynced(context: Context, payloadText: String) {
        runCatching {
            val cfg = json.decodeFromString<WatchAiConfig>(payloadText)
            _syncedConfig.value = cfg
            com.watchbetter.WatchBetterPrefs.setReminderDays(context, cfg.reminderDays)
            com.watchbetter.WatchBetterPrefs.setAutoCheckupMode(context, cfg.autoCheckupMode)
            context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .edit().putString(KEY_SYNCED_CONFIG, payloadText).apply()
            _liveStatus.value = WatchStatusNotice("synced", "已同步手机模型与提醒配置 (${cfg.model})")
            Log.i(TAG, "Synced AI config from phone: ${cfg.providerId}/${cfg.model} remDays=${cfg.reminderDays} auto=${cfg.autoCheckupMode}")
        }
    }

    private fun persistReport(context: Context, report: WatchAiReport) {
        _latestReport.value = report
        context.applicationContext.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit().putString(KEY_LAST_REPORT, json.encodeToString(report)).apply()
        com.watchbetter.WatchBetterPrefs.saveLatestReportForSHealth(context, report, _latestSnapshot.value)
        com.watchbetter.health.HealthReminderInjector.cancelOfflineNotification(context)
        com.watchbetter.tile.CheckupTileService.requestRefresh(context)
        com.watchbetter.tile.ReportTileService.requestRefresh(context)
        // 报告完成后自动提炼带天数与时间的健康建议，并弹出手表通知询问是否一键加入三星提醒
        runCatching {
            val metricsJson = com.watchbetter.WatchBetterPrefs.prefs(context)
                .getString(com.watchbetter.WatchBetterPrefs.KEY_RPT_METRICS_JSON, "").orEmpty()
            val reminders = com.watchbetter.health.HealthReminderInjector.extractReminders(
                fullReport = report.fullReport,
                summary = report.watchSummary,
                metricsJson = metricsJson,
                score = report.score,
                overrideDays = com.watchbetter.WatchBetterPrefs.getReminderDaysApp(context)
            )
            com.watchbetter.health.HealthReminderInjector.postReportReadyNotification(
                context = context,
                score = report.score,
                reportTs = report.timestamp,
                reminders = reminders
            )
        }
        notifySHealthUpdate(context, state = "done", message = "体检报告已就绪")
    }

    /** 将手表 Wi-Fi 直连生成的报告同步推送至手机伴侣（离线则暂存，重连自动补传） */
    private fun pushWatchReportToPhoneOrQueue(context: Context, report: WatchAiReport) {
        runCatching {
            val metricsJson = com.watchbetter.WatchBetterPrefs.prefs(context)
                .getString(com.watchbetter.WatchBetterPrefs.KEY_RPT_METRICS_JSON, "").orEmpty()
            val payload = org.json.JSONObject().apply {
                put("id", report.id.ifBlank { UUID.randomUUID().toString() })
                put("timestamp", report.timestamp)
                put("model", report.model)
                put("score", report.score)
                put("watchSummary", report.watchSummary)
                put("fullReport", report.fullReport)
                put("durationMs", report.durationMs)
                put("metricsJson", metricsJson)
            }.toString()
            val bytes = payload.toByteArray(Charsets.UTF_8)
            if (CompanionLink.isLinked()) {
                CompanionLink.sendFrameAsync(CompanionLink.FRAME_AI_REPORT, bytes)
                com.watchbetter.WatchBetterPrefs.clearPendingUploadReport(context)
                Log.i(TAG, "Pushed watch-generated report to phone (score=${report.score})")
            } else {
                com.watchbetter.WatchBetterPrefs.savePendingUploadReport(context, payload)
                Log.i(TAG, "Queued watch-generated report for phone upload (score=${report.score})")
            }
        }.onFailure {
            Log.w(TAG, "pushWatchReportToPhoneOrQueue failed: ${it.message}")
        }
    }

    fun flushPendingWatchReportToPhone(context: Context) {
        val pending = com.watchbetter.WatchBetterPrefs.readPendingUploadReport(context)
        if (pending.isBlank() || !CompanionLink.isLinked()) return
        runCatching {
            CompanionLink.sendFrameAsync(CompanionLink.FRAME_AI_REPORT, pending.toByteArray(Charsets.UTF_8))
            com.watchbetter.WatchBetterPrefs.clearPendingUploadReport(context)
            Log.i(TAG, "Flushed pending watch-generated report to phone")
        }
    }

    fun notifySHealthUpdate(context: Context, state: String, message: String) {
        runCatching {
            val intent = android.content.Intent(CheckupBridgeReceiver.ACTION_REPORT_READY).apply {
                `package` = "com.samsung.android.wear.shealth"
                putExtra("state", state)
                putExtra("message", message)
            }
            context.applicationContext.sendBroadcast(intent)
        }
    }

    private fun hasNetwork(context: Context): Boolean = try {
        val cm = context.getSystemService(Context.CONNECTIVITY_SERVICE) as ConnectivityManager
        val nw = cm.activeNetwork
        val caps = if (nw != null) cm.getNetworkCapabilities(nw) else null
        caps?.hasCapability(NetworkCapabilities.NET_CAPABILITY_INTERNET) == true
    } catch (_: Throwable) {
        false
    }
}
