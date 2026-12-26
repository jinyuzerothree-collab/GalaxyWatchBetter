package com.watchbetter.companion

import android.Manifest
import android.app.NotificationManager
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.pm.PackageManager
import android.os.Build
import android.os.IBinder
import android.util.Log
import androidx.core.content.ContextCompat
import com.watchbetter.companion.hook.PhoneHookEntry
import com.watchbetter.companion.hook.PhoneHookPrefs
import com.watchbetter.companion.hook.PhoneSHealthHooks
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.json.JSONObject
import java.util.concurrent.atomic.AtomicLong

/**
 * 后台常驻服务：维护与手表的 RFCOMM 链路，并在后台全自动完成
 * 「接收手表体检 JSON → 调用顶级大模型 API → 持久化档案 → 回推手表 + 发通知」闭环，
 * 彻底消除旧版依赖前台 MainActivity 弹分享导致的后台静默丢单问题。
 */
class CompanionLinkService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val lastNoiseAckTs = AtomicLong(0L)
    private var noiseResultReceiver: BroadcastReceiver? = null
    private var btAclReceiver: BroadcastReceiver? = null
    private var remoteMeasureReceiver: BroadcastReceiver? = null
    @Volatile private var lastNotifText: String = ""

    override fun onCreate() {
        super.onCreate()
        AiConfigStore.init(this)
        ReportRepository.init(this)

        if (!hasBluetoothConnectPermission(this)) {
            Log.e(TAG, "BLUETOOTH_CONNECT missing, stopping service safely")
            stopSelf()
            return
        }

        try {
            startForeground(NOTIF_ID, Notifications.foreground(this))
        } catch (t: Throwable) {
            Log.e(TAG, "startForeground failed", t)
            stopSelf()
            return
        }

        registerNoiseResultReceiver()
        registerBtAclReceiver()
        registerRemoteMeasureReceiver()

        LinkHub.onCheckupRequest = { rawJson ->
            scope.launch { handleIncomingCheckup(rawJson) }
        }
        LinkHub.onWatchReportPush = { rawJson ->
            scope.launch { handleIncomingWatchReportPush(rawJson) }
        }
        LinkHub.onNoiseSync = { rawJson ->
            scope.launch { handleIncomingNoiseSync(rawJson) }
        }
        LinkHub.onReminderSync = { rawJson ->
            scope.launch { handleIncomingReminderSync(rawJson) }
        }
        LinkHub.onOpenOnPhone = { rawJson ->
            runCatching {
                val markOnly = runCatching {
                    JSONObject(rawJson).optBoolean("mark_only", false)
                }.getOrDefault(false)
                val reqTs = PhoneHookPrefs.markPendingOpenReport(this@CompanionLinkService)
                fun sendOpenBroadcast() {
                    runCatching {
                        val bc = Intent(PhoneSHealthHooks.ACTION_OPEN_INAPP_REPORT).apply {
                            `package` = PhoneHookEntry.SHEALTH_PHONE_PKG
                            addFlags(Intent.FLAG_RECEIVER_FOREGROUND)
                            putExtra("req_ts", reqTs)
                        }
                        sendBroadcast(bc)
                    }
                }
                // 当手表已成功走三星原生 Wear DataLayer (zf2.a) 拉起手机三星健康时，此处仅落标记+发广播，不再重复抢跑 startActivity 造成闪跳竞态！
                if (markOnly) {
                    sendOpenBroadcast()
                    return@runCatching
                }
                // 兜底直拉手机端「三星健康」并携带直开体检报告参数
                val shealthIntent = packageManager.getLaunchIntentForPackage(PhoneHookEntry.SHEALTH_PHONE_PKG)?.apply {
                    addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or
                            Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                            Intent.FLAG_ACTIVITY_SINGLE_TOP
                    )
                    putExtra("wb_open_checkup_report", true)
                    putExtra("wb_open_req_ts", reqTs)
                }
                if (shealthIntent != null) {
                    val launchedDirect = runCatching {
                        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                            val opts = android.app.ActivityOptions.makeBasic()
                                .setPendingIntentBackgroundActivityStartMode(
                                    android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                )
                            val pi = android.app.PendingIntent.getActivity(
                                this@CompanionLinkService,
                                2998,
                                shealthIntent,
                                android.app.PendingIntent.FLAG_UPDATE_CURRENT or android.app.PendingIntent.FLAG_IMMUTABLE
                            )
                            pi.send(this@CompanionLinkService, 0, null, null, null, null, opts.toBundle())
                        } else {
                            startActivity(shealthIntent)
                        }
                        true
                    }.getOrDefault(false)
                    if (!launchedDirect) {
                        runCatching { startActivity(shealthIntent) }
                    }
                    Notifications.notifyOpenReportOnPhone(this@CompanionLinkService, shealthIntent)
                    sendOpenBroadcast()
                    scope.launch {
                        delay(600L)
                        sendOpenBroadcast()
                    }
                } else {
                    val latestId = ReportRepository.reports.value.firstOrNull()?.id
                    val intent = Intent(this@CompanionLinkService, MainActivity::class.java).apply {
                        addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                        if (!latestId.isNullOrBlank()) putExtra(MainActivity.EXTRA_OPEN_REPORT_ID, latestId)
                    }
                    runCatching { startActivity(intent) }
                    Notifications.notifyOpenReportOnPhone(this@CompanionLinkService, intent)
                }
            }
        }
        LinkHub.start(this)

        scope.launch {
            LinkHub.state.collect { st ->
                val text = when (st) {
                    is LinkHub.LinkState.Connected -> "已直连 ${st.watchName} · 通道就绪"
                    is LinkHub.LinkState.WatchManagerOnline -> "手表已连（${st.watchName} · Galaxy Wearable 在线）"
                    LinkHub.LinkState.Listening -> "待连接 Galaxy Watch（手表零轮询省电）"
                    LinkHub.LinkState.BluetoothDisabled -> "蓝牙未开启"
                    LinkHub.LinkState.NoPermission -> "缺少蓝牙连接权限"
                    is LinkHub.LinkState.Error -> st.reason
                    LinkHub.LinkState.Stopped -> "服务已停止"
                }
                if (text == lastNotifText) return@collect
                lastNotifText = text
                try {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_ID, Notifications.foreground(this@CompanionLinkService, text))
                } catch (_: Throwable) {
                }
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            LinkHub.stop()
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        if (hasBluetoothConnectPermission(this)) {
            LinkHub.start(this)
        }
        return START_STICKY
    }

    override fun onDestroy() {
        LinkHub.onCheckupRequest = null
        LinkHub.onNoiseSync = null
        LinkHub.onOpenOnPhone = null
        LinkHub.onReminderSync = null
        noiseResultReceiver?.let { runCatching { unregisterReceiver(it) } }
        noiseResultReceiver = null
        btAclReceiver?.let { runCatching { unregisterReceiver(it) } }
        btAclReceiver = null
        remoteMeasureReceiver?.let { runCatching { unregisterReceiver(it) } }
        remoteMeasureReceiver = null
        LinkHub.stop()
        scope.cancel()
        super.onDestroy()
    }

    private fun registerRemoteMeasureReceiver() {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != ACTION_REMOTE_START_CHECKUP) return
                val sent = LinkHub.sendRemoteStartCheckup()
                if (!sent) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        android.widget.Toast.makeText(this@CompanionLinkService, "手表蓝牙未连接，请点亮手表后重试", android.widget.Toast.LENGTH_SHORT).show()
                    }
                }
            }
        }
        remoteMeasureReceiver = rx
        val filter = IntentFilter(ACTION_REMOTE_START_CHECKUP)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(rx, filter)
            }
        }
    }

    private fun registerNoiseResultReceiver() {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != PhoneSHealthHooks.ACTION_NOISE_SYNC_RESULT) return
                val ok = intent.getBooleanExtra("ok", false)
                val written = intent.getBooleanExtra("written", ok)
                val msg = intent.getStringExtra("message").orEmpty()
                val ts = System.currentTimeMillis()
                lastNoiseAckTs.set(ts)
                val ack = JSONObject().apply {
                    put("ok", ok)
                    put("writtenToSHealth", written)
                    put("message", msg.ifBlank { if (written) "已写入手机三星健康噪音库" else "手机三星健康写入失败" })
                    put("timestamp", ts)
                }.toString()
                LinkHub.sendNoiseSyncAck(ack)
                Log.i(TAG, "Forwarded phone SHealth noise ACK to watch: written=$written msg=$msg")
            }
        }
        noiseResultReceiver = rx
        val filter = IntentFilter(PhoneSHealthHooks.ACTION_NOISE_SYNC_RESULT)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(rx, filter)
            }
        }
    }

    /** 监听系统蓝牙 ACL 连接事件：手表连上三星原生通道时立刻主动发起连接，不依赖手表后台轮询 */
    private fun registerBtAclReceiver() {
        val rx = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action != android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED) return
                val dev = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    intent.getParcelableExtra(
                        android.bluetooth.BluetoothDevice.EXTRA_DEVICE,
                        android.bluetooth.BluetoothDevice::class.java
                    )
                } else {
                    @Suppress("DEPRECATION")
                    intent.getParcelableExtra(android.bluetooth.BluetoothDevice.EXTRA_DEVICE)
                }
                val name = runCatching { dev?.name.orEmpty() }.getOrDefault("")
                if (!name.contains("Buds", true) && !name.contains("AirPods", true) && !name.contains("Headset", true)) {
                    Log.i(TAG, "BT ACL connected for $name -> waking LinkHub immediately")
                    LinkHub.wakeAndConnectNow()
                }
            }
        }
        btAclReceiver = rx
        val filter = IntentFilter(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
        runCatching {
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(rx, filter)
            }
        }
    }

    private fun handleIncomingReminderSync(rawJson: String) {
        val res = PhoneCalendarReminderSync.syncFromJson(this, rawJson)
        val ack = JSONObject().apply {
            put("ok", res.ok)
            put("added", res.added)
            put("needPermission", res.needPermission)
            put("message", res.message)
            put("timestamp", System.currentTimeMillis())
        }.toString()
        LinkHub.sendReminderSyncAck(ack)
        val title = when {
            res.ok -> "健康提醒已同步至手机日程"
            res.needPermission -> "需要授予日历权限以写入提醒"
            else -> "健康提醒同步手机日程未完成"
        }
        Notifications.notifyCalendarSync(this, title, res.message)
        Log.i(TAG, "handleIncomingReminderSync ok=${res.ok} added=${res.added} needPerm=${res.needPermission}")
    }

    private suspend fun handleIncomingNoiseSync(rawJson: String) {
        val sendTs = System.currentTimeMillis()
        PhoneHookPrefs.savePendingWatchNoise(this, rawJson)
        runCatching {
            val intent = Intent(PhoneSHealthHooks.ACTION_SYNC_NOISE_TO_SHEALTH).apply {
                `package` = PhoneHookEntry.SHEALTH_PHONE_PKG
                putExtra("noise_json", rawJson)
            }
            sendBroadcast(intent)
        }
        // 等待 2.5 秒看手机端三星健康是否在线并完成入库；若离线则回报「已达手机、打开三星健康自动入库」
        delay(2500L)
        if (lastNoiseAckTs.get() < sendTs) {
            val queuedAck = JSONObject().apply {
                put("ok", true)
                put("writtenToSHealth", false)
                put("message", "蓝牙已送达手机 · 打开三星健康后自动入库")
                put("timestamp", System.currentTimeMillis())
            }.toString()
            LinkHub.sendNoiseSyncAck(queuedAck)
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun handleIncomingWatchReportPush(rawJson: String) {
        runCatching {
            val obj = JSONObject(rawJson)
            val id = obj.optString("id").ifBlank { java.util.UUID.randomUUID().toString() }
            val ts = obj.optLong("timestamp", System.currentTimeMillis()).takeIf { it > 0L } ?: System.currentTimeMillis()
            val model = obj.optString("model", "手表直连")
            val score = obj.optInt("score", -1)
            val watchSummary = obj.optString("watchSummary", "")
            val fullReport = obj.optString("fullReport", "")
            val durationMs = obj.optLong("durationMs", 0L)
            val metricsRaw = obj.optString("metricsJson", "")
            val metricsList = ArrayList<MetricItem>()
            if (metricsRaw.isNotBlank()) {
                runCatching {
                    val arr = org.json.JSONArray(metricsRaw)
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        metricsList.add(
                            MetricItem(
                                key = o.optString("key"),
                                label = o.optString("label"),
                                value = o.optString("value"),
                                unit = o.optString("unit"),
                                source = o.optString("source"),
                                status = o.optString("status", "normal"),
                                time = o.optLong("time", ts)
                            )
                        )
                    }
                }
            }
            val record = HealthReportRecord(
                id = id,
                timestamp = ts,
                device = "Galaxy Watch",
                rawCheckupJson = metricsRaw,
                metrics = metricsList,
                providerName = "手表直连",
                model = model,
                score = score,
                watchSummary = watchSummary,
                fullReport = fullReport,
                status = "done",
                durationMs = durationMs
            )
            ReportRepository.upsert(this, record)
            Notifications.notifyReportReady(this, record)
            Log.i(TAG, "Saved watch-pushed report to phone (score=$score, ts=$ts, metrics=${metricsList.size})")
        }.onFailure {
            Log.w(TAG, "handleIncomingWatchReportPush failed: ${it.message}")
        }
    }

    private suspend fun handleIncomingCheckup(rawJson: String) {
        val (device, metrics) = AiEngine.parseCheckupSnapshot(rawJson)
        val config = AiConfigStore.load(this)
        val baseRecord = HealthReportRecord(
            device = device,
            rawCheckupJson = rawJson,
            metrics = metrics,
            providerName = config.preset().displayName,
            model = config.model,
            status = if (config.isReady() && config.autoAnalyzeOnReceive) "analyzing" else "pending"
        )
        ReportRepository.upsert(this, baseRecord)

        if (!config.isReady()) {
            val msg = "手机端尚未配置 API Key，已保存体检数据，可在手机端一键分析或分享到任意 AI App"
            val saved = baseRecord.copy(status = "pending", errorMessage = msg)
            ReportRepository.upsert(this, saved)
            LinkHub.sendStatus("need_config", msg)
            Notifications.notifyReportReady(this, saved)
            return
        }

        if (!config.autoAnalyzeOnReceive) {
            LinkHub.sendStatus("saved", "体检数据已同步到手机端，待手动触发分析")
            Notifications.notifyReportReady(this, baseRecord)
            return
        }

        LinkHub.sendStatus("analyzing", "手机端正在调用 ${config.preset().displayName} (${config.model}) 分析...")

        try {
            val t0 = System.currentTimeMillis()
            val res = AiEngine.analyzeCheckup(rawJson, config)
            val elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(100L)
            val completed = baseRecord.copy(
                score = res.score,
                watchSummary = res.watchSummary,
                fullReport = res.fullReport,
                model = res.modelUsed,
                status = "done",
                errorMessage = "",
                durationMs = elapsedMs
            )
            ReportRepository.upsert(this, completed)
            LinkHub.sendReport(
                WatchReportPayload(
                    id = completed.id,
                    timestamp = completed.timestamp,
                    model = "${completed.providerName} · ${completed.model}",
                    score = completed.score,
                    watchSummary = completed.watchSummary,
                    fullReport = completed.fullReport,
                    durationMs = elapsedMs
                )
            )
            Notifications.notifyReportReady(this, completed)
        } catch (t: Throwable) {
            val err = t.message ?: t.toString()
            Log.e(TAG, "AI analysis failed: $err", t)
            val failed = baseRecord.copy(status = "error", errorMessage = err)
            ReportRepository.upsert(this, failed)
            LinkHub.sendStatus("error", "解读生成失败：${err.take(90)}")
            Notifications.notifyReportReady(this, failed)
        }
    }

    companion object {
        private const val TAG = "WBCompanion/Svc"
        private const val NOTIF_ID = 1001
        const val ACTION_STOP = "com.watchbetter.companion.ACTION_STOP"
        const val ACTION_REMOTE_START_CHECKUP = "com.watchbetter.companion.ACTION_REMOTE_START_CHECKUP"

        fun hasBluetoothConnectPermission(context: Context): Boolean {
            return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                ContextCompat.checkSelfPermission(
                    context, Manifest.permission.BLUETOOTH_CONNECT
                ) == PackageManager.PERMISSION_GRANTED
            } else {
                true
            }
        }

        fun startSafely(context: Context): Boolean {
            if (!hasBluetoothConnectPermission(context)) return false
            return try {
                context.startForegroundService(Intent(context, CompanionLinkService::class.java))
                true
            } catch (t: Throwable) {
                Log.e(TAG, "startSafely failed", t)
                false
            }
        }

        fun stopSafely(context: Context) {
            LinkHub.stop()
            try {
                context.stopService(Intent(context, CompanionLinkService::class.java))
            } catch (_: Throwable) {
            }
        }
    }
}

/**
 * 静态远程测量广播兜底接收器：当 Provider 调用受阻或伴侣进程冷启动时，
 * 也能直接启动 LinkHub 并在后台线程向手表下发 FRAME_REMOTE_START_CHECKUP。
 */
class RemoteMeasureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != CompanionLinkService.ACTION_REMOTE_START_CHECKUP) return
        val appCtx = context.applicationContext
        val pending = goAsync()
        Thread({
            try {
                runCatching { CompanionLinkService.startSafely(appCtx) }
                if (CompanionLinkService.hasBluetoothConnectPermission(appCtx)) {
                    runCatching { LinkHub.start(appCtx) }
                }
                val sent = LinkHub.sendRemoteStartCheckup()
                Log.i("WBCompanion/RemoteRx", "ACTION_REMOTE_START_CHECKUP sent=$sent")
                if (!sent) {
                    android.os.Handler(android.os.Looper.getMainLooper()).post {
                        runCatching {
                            android.widget.Toast.makeText(
                                appCtx,
                                "手表蓝牙未连接，请点亮手表后重试",
                                android.widget.Toast.LENGTH_SHORT
                            ).show()
                        }
                    }
                }
            } finally {
                runCatching { pending.finish() }
            }
        }, "WBCompanion-RemoteRx").start()
    }
}
