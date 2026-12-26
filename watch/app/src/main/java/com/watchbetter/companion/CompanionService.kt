package com.watchbetter.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.IBinder
import android.util.Log
import com.watchbetter.ai.AIReportRouter
import com.watchbetter.ui.MainActivity
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch

/**
 * 手表侧前台服务：维持与手机端 WatchBetter 伴侣的专属 RFCOMM 健康通道，
 * 接收 AI 报告、实时分析状态与 Wi-Fi 兜底配置，并在重连时自动补发离线体检。
 */
class CompanionService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    @Volatile private var lastNotifText: String = ""
    @Volatile private var lastAutoProbeAt: Long = 0L
    @Volatile private var isInForeground: Boolean = false
    private var btAclReceiver: android.content.BroadcastReceiver? = null
    private var screenPowerReceiver: android.content.BroadcastReceiver? = null

    private val frameListener: (Int, ByteArray) -> Unit = { type, payload ->
        when (type) {
            CompanionLink.FRAME_AI_REPORT -> {
                // 统一由 AIReportRouter.persistReport 发送三星原生风单条通知（含一键加入提醒），避免重复弹窗
                AIReportRouter.onReportArrived(this, String(payload, Charsets.UTF_8))
            }
            CompanionLink.FRAME_AI_STATUS -> {
                AIReportRouter.onStatusArrived(String(payload, Charsets.UTF_8))
            }
            CompanionLink.FRAME_AI_CONFIG_SYNC -> {
                AIReportRouter.onConfigSynced(this, String(payload, Charsets.UTF_8))
            }
            CompanionLink.FRAME_ICON_PACK_INSTALL -> {
                scope.launch { handleIconPackInstall(payload) }
            }
            CompanionLink.FRAME_LAUNCHER_CONFIG -> {
                val jsonText = String(payload, Charsets.UTF_8)
                scope.launch { handleLauncherConfigSync(jsonText) }
            }
            CompanionLink.FRAME_NOISE_SYNC_ACK -> {
                com.watchbetter.ai.NoiseCaptureEngine.onSyncAckFromPhone(this, String(payload, Charsets.UTF_8))
            }
            CompanionLink.FRAME_REMINDER_SYNC_ACK -> {
                val msg = String(payload, Charsets.UTF_8)
                Log.i(TAG, "Phone reminder sync ACK: $msg")
                val ok = runCatching { org.json.JSONObject(msg).optBoolean("ok", false) }.getOrDefault(false)
                if (ok) {
                    com.watchbetter.WatchBetterPrefs.clearPendingPhoneReminders(this)
                }
            }
            CompanionLink.FRAME_REMOTE_START_CHECKUP -> {
                val triggerTs = com.watchbetter.WatchBetterPrefs.setPendingSHealthAction(this, "measure")
                Log.i(TAG, "Remote start checkup (measure) requested from phone (ts=$triggerTs)")
                runCatching {
                    val pm = getSystemService(Context.POWER_SERVICE) as? android.os.PowerManager
                    @Suppress("DEPRECATION")
                    val wl = pm?.newWakeLock(
                        android.os.PowerManager.SCREEN_BRIGHT_WAKE_LOCK or
                            android.os.PowerManager.ACQUIRE_CAUSES_WAKEUP or
                            android.os.PowerManager.ON_AFTER_RELEASE,
                        "watchbetter:remote_checkup"
                    )
                    wl?.acquire(10_000L)
                }
                scope.launch(Dispatchers.IO) {
                    val suOk = runCatching {
                        val cmd = "input keyevent KEYCODE_WAKEUP; am start -f 0x34000000 -n com.samsung.android.wear.shealth/.app.home.HomeActivity --es wb_tile_mode measure --el wb_tile_ts $triggerTs"
                        val proc = Runtime.getRuntime().exec(arrayOf("su", "-c", cmd))
                        proc.waitFor() == 0
                    }.getOrDefault(false)

                    if (!suOk) {
                        android.os.Handler(android.os.Looper.getMainLooper()).post {
                            val launchIntent = packageManager.getLaunchIntentForPackage("com.samsung.android.wear.shealth")?.apply {
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                putExtra(com.watchbetter.tile.TileLaunchTrampolineActivity.EXTRA_MODE, "measure")
                                putExtra("wb_tile_ts", triggerTs)
                            }
                            val launched = launchIntent != null && runCatching {
                                if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.UPSIDE_DOWN_CAKE) {
                                    val opts = android.app.ActivityOptions.makeBasic()
                                        .setPendingIntentBackgroundActivityStartMode(
                                            android.app.ActivityOptions.MODE_BACKGROUND_ACTIVITY_START_ALLOWED
                                        )
                                    val pi = PendingIntent.getActivity(
                                        this@CompanionService,
                                        3099,
                                        launchIntent,
                                        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
                                    )
                                    pi.send(this@CompanionService, 0, null, null, null, null, opts.toBundle())
                                } else {
                                    startActivity(launchIntent)
                                }
                                true
                            }.getOrDefault(false)
                            if (!launched) {
                                runCatching {
                                    startActivity(
                                        Intent(this@CompanionService, MainActivity::class.java).apply {
                                            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                                            putExtra(MainActivity.EXTRA_ROUTE, "checkup")
                                        }
                                    )
                                }
                            }
                        }
                    }

                    kotlinx.coroutines.delay(700L)
                    val bc = Intent(com.watchbetter.tile.TileLaunchTrampolineActivity.ACTION_SHEALTH_INAPP).apply {
                        `package` = "com.samsung.android.wear.shealth"
                        putExtra(com.watchbetter.tile.TileLaunchTrampolineActivity.EXTRA_MODE, "measure")
                        putExtra("wb_tile_ts", triggerTs)
                    }
                    runCatching { sendBroadcast(bc) }
                    Log.i(TAG, "Remote checkup dispatched: suOk=$suOk ts=$triggerTs")
                }
            }
        }
    }

    /** 接收手机伴侣解析打包的自定义 ZIP 图标包，流式写入 WatchTweaks 并激活生效 */
    private fun handleIconPackInstall(payload: ByteArray) {
        try {
            if (payload.size < 8) {
                sendIconPackAck(false, "", "", 0, "数据包不完整")
                return
            }
            val metaLen = (payload[0].toInt() and 0xFF) or
                ((payload[1].toInt() and 0xFF) shl 8) or
                ((payload[2].toInt() and 0xFF) shl 16) or
                ((payload[3].toInt() and 0xFF) shl 24)
            if (metaLen <= 0 || 4 + metaLen >= payload.size) {
                sendIconPackAck(false, "", "", 0, "元数据长度异常")
                return
            }
            val meta = org.json.JSONObject(String(payload, 4, metaLen, Charsets.UTF_8))
            val rawId = meta.optString("packId", "phone_pack").trim()
            val packId = rawId.replace(Regex("[^a-zA-Z0-9._-]"), "_").take(48).trim('_').ifEmpty { "phone_pack" }
            val packName = meta.optString("packName", packId).ifBlank { packId }
            val activate = meta.optBoolean("activate", true)
            val zipOffset = 4 + metaLen
            val zipLen = payload.size - zipOffset

            val importUri = android.net.Uri.parse("content://dev.watchtweaks.config/import/$packId")
            val os = contentResolver.openOutputStream(importUri, "w")
            if (os == null) {
                sendIconPackAck(false, packId, packName, 0, "请先在手表安装新版 WatchTweaks (v2.0+)")
                return
            }
            os.use { out ->
                out.write(payload, zipOffset, zipLen)
                out.flush()
            }

            val extras = android.os.Bundle().apply {
                putString("pack_id", packId)
                putString("pack_name", packName)
                putBoolean("activate", activate)
            }
            val res = contentResolver.call(
                android.net.Uri.parse("content://dev.watchtweaks.config"),
                "apply_imported_pack",
                packId,
                extras
            )
            val ok = res?.getBoolean("ok", false) ?: false
            val count = res?.getInt("icon_count", 0) ?: 0
            val msg = res?.getString("message") ?: if (ok) "已安装「$packName」" else "WatchTweaks 未返回结果"
            sendIconPackAck(ok, packId, packName, count, msg)
            Log.i(TAG, "Icon pack install forwarded to WatchTweaks: ok=$ok id=$packId count=$count msg=$msg")
        } catch (t: Throwable) {
            Log.e(TAG, "handleIconPackInstall failed", t)
            sendIconPackAck(false, "", "", 0, "安装失败：${t.message ?: t}")
        }
    }

    /** 接收手机伴侣遥控指令：一键切换手表图标主题、5 种桌面布局或表圈震动档位 */
    private fun handleLauncherConfigSync(jsonText: String) {
        try {
            val obj = org.json.JSONObject(jsonText)
            val extras = android.os.Bundle()
            if (obj.has("activePackId")) {
                extras.putString("harmony_active_icon_pack", obj.optString("activePackId"))
            }
            if (obj.has("layoutMode")) {
                extras.putString("harmony_launcher_layout", obj.optString("layoutMode"))
            }
            if (obj.has("rotaryHaptic")) {
                extras.putString("harmony_rotary_haptic", obj.optString("rotaryHaptic"))
            }
            val res = contentResolver.call(
                android.net.Uri.parse("content://dev.watchtweaks.config"),
                "update_launcher_pref",
                null,
                extras
            )
            if (res != null) {
                sendIconPackAck(true, obj.optString("activePackId", ""), "", 0, "手表桌面设置已实时生效")
            } else {
                sendIconPackAck(false, "", "", 0, "未找到 WatchTweaks v2.0 配置桥")
            }
        } catch (t: Throwable) {
            Log.e(TAG, "handleLauncherConfigSync failed", t)
            sendIconPackAck(false, "", "", 0, "同步失败：${t.message ?: t}")
        }
    }

    private fun sendIconPackAck(ok: Boolean, packId: String, packName: String, iconCount: Int, message: String) {
        val ack = org.json.JSONObject().apply {
            put("ok", ok)
            put("packId", packId)
            put("packName", packName)
            put("iconCount", iconCount)
            put("message", message)
        }
        CompanionLink.sendFrameAsync(CompanionLink.FRAME_ICON_PACK_ACK, ack.toString().toByteArray(Charsets.UTF_8))
    }

    override fun onCreate() {
        super.onCreate()
        if (!CompanionLink.hasBluetoothPermission(this)) {
            Log.w(TAG, "BLUETOOTH_CONNECT not granted yet, stopSelf safely")
            stopSelf()
            return
        }
        ensureChannels()
        try {
            lastNotifText = "被动等待手机端连接（零轮询省电）"
            startForeground(NOTIF_SERVICE_ID, buildServiceNotification(lastNotifText))
            isInForeground = true
        } catch (t: Throwable) {
            isInForeground = false
            Log.w(TAG, "startForeground deferred (running in whitelisted bg): ${t.message}")
        }

        CompanionLink.addFrameListener(frameListener)
        CompanionLink.start(this) {
            scope.launch {
                AIReportRouter.flushPending(this@CompanionService)
                AIReportRouter.flushPendingWatchReportToPhone(this@CompanionService)
                flushPendingReminders()
                maybeTriggerScheduledAutoCheckup()
            }
        }
        registerAclReceiver()
        registerScreenPowerReceiver()
        com.watchbetter.service.PowerSaveController.ensureDailyPowerSaveSyncedOnBoot(this)
        CompanionLink.refreshHostLinkState(this)

        scope.launch {
            CompanionLink.state.collect { st ->
                val msg = when (st) {
                    is CompanionLink.State.Connected -> "已连接 ${st.phoneName} · 数据通道就绪"
                    is CompanionLink.State.WatchManagerConnected -> "已连手机（${st.phoneName} · 手表管理器在线）"
                    CompanionLink.State.Connecting -> "待机监听手机端（零轮询省电）"
                    CompanionLink.State.NoPermission -> "缺少蓝牙权限"
                    CompanionLink.State.Disconnected -> "未连接手机蓝牙"
                }
                if (msg == lastNotifText) return@collect
                lastNotifText = msg
                try {
                    val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                    nm.notify(NOTIF_SERVICE_ID, buildServiceNotification(msg))
                } catch (_: Throwable) {
                }
            }
        }
    }

    private fun flushPendingReminders() {
        val pending = com.watchbetter.WatchBetterPrefs.readPendingPhoneReminders(this)
        if (pending.isBlank()) return
        if (CompanionLink.sendReminderSync(pending)) {
            Log.i(TAG, "Flushed pending health reminders to phone calendar")
        }
    }

    /** 零唤醒锁被动定时自动体检：仅在连接手机、佩戴手表且白天时段满足间隔时静默采集并提交分析 */
    private fun maybeTriggerScheduledAutoCheckup() {
        val now = System.currentTimeMillis()
        if (now - lastAutoProbeAt < 30 * 60_000L) return
        lastAutoProbeAt = now

        val mode = com.watchbetter.WatchBetterPrefs.getAutoCheckupModeApp(this)
        if (mode == "manual") return
        val intervalMs = com.watchbetter.WatchBetterPrefs.autoCheckupIntervalMs(mode)
        if (intervalMs == Long.MAX_VALUE) return

        val hour = java.util.Calendar.getInstance().get(java.util.Calendar.HOUR_OF_DAY)
        if (hour !in 7..22) return

        if (!CompanionLink.isLinked() && CompanionLink.findConnectedHostPhoneName(this) == null) return

        val lastRptTs = com.watchbetter.WatchBetterPrefs.prefs(this)
            .getLong(com.watchbetter.WatchBetterPrefs.KEY_RPT_TIME, 0L)
        val lastAutoTs = com.watchbetter.WatchBetterPrefs.getAutoCheckupLastTs(this)
        if (now - maxOf(lastRptTs, lastAutoTs) < intervalMs) return

        // 若存在离腕传感器则快速确认当前佩戴状态（非阻塞短超时）
        val offBody = isQuicklyDetectedOffWrist()
        if (offBody) {
            Log.d(TAG, "auto-checkup skipped: watch off-wrist")
            return
        }

        scope.launch {
            runCatching {
                com.watchbetter.WatchBetterPrefs.setAutoCheckupLastTs(this@CompanionService, System.currentTimeMillis())
                AIReportRouter.init(this@CompanionService)
                val reader = com.watchbetter.health.HealthDataReader(this@CompanionService)
                val items = ArrayList<com.watchbetter.health.CheckupMetric>()
                reader.measureLiveHeartRate(5_000L)?.let { items.add(it) }
                reader.measureLiveSkinTemperature(2_500L)?.let { items.add(it) }
                val shealthItems = reader.readFromSamsungHealth()
                items.addAll(shealthItems)
                val keys = items.map { it.key }.toSet()
                items.addAll(reader.readFromHealthConnect(keys))
                if (items.isNotEmpty()) {
                    val snapshot = com.watchbetter.health.CheckupSnapshot(
                        type = "watch_checkup",
                        device = "${android.os.Build.MODEL} (Galaxy Watch)",
                        time = System.currentTimeMillis(),
                        items = items
                    )
                    val route = AIReportRouter.submitAuto(this@CompanionService, snapshot)
                    Log.i(TAG, "Scheduled auto-checkup submitted (mode=$mode, route=$route, items=${items.size})")
                }
            }.onFailure {
                Log.w(TAG, "Scheduled auto-checkup failed: ${it.message}")
            }
        }
    }

    private fun isQuicklyDetectedOffWrist(): Boolean {
        return runCatching {
            val sm = getSystemService(Context.SENSOR_SERVICE) as? android.hardware.SensorManager ?: return false
            val sensor = sm.getDefaultSensor(android.hardware.Sensor.TYPE_LOW_LATENCY_OFFBODY_DETECT) ?: return false
            val latch = java.util.concurrent.CountDownLatch(1)
            val off = java.util.concurrent.atomic.AtomicBoolean(false)
            val listener = object : android.hardware.SensorEventListener {
                override fun onSensorChanged(event: android.hardware.SensorEvent) {
                    val v = event.values.firstOrNull() ?: return
                    off.set(v < 0.5f)
                    latch.countDown()
                }
                override fun onAccuracyChanged(sensor: android.hardware.Sensor?, accuracy: Int) {}
            }
            sm.registerListener(listener, sensor, android.hardware.SensorManager.SENSOR_DELAY_FASTEST)
            try {
                latch.await(250L, java.util.concurrent.TimeUnit.MILLISECONDS)
            } finally {
                sm.unregisterListener(listener)
            }
            off.get()
        }.getOrDefault(false)
    }

    private fun registerAclReceiver() {
        val rx = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                CompanionLink.refreshHostLinkState(this@CompanionService)
                if (intent.action == android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED) {
                    scope.launch {
                        CompanionLink.wakeAndEnsureConnected(this@CompanionService, maxWaitMs = 1500L)
                        AIReportRouter.flushPending(this@CompanionService)
                        AIReportRouter.flushPendingWatchReportToPhone(this@CompanionService)
                        flushPendingReminders()
                        maybeTriggerScheduledAutoCheckup()
                    }
                }
            }
        }
        btAclReceiver = rx
        val filter = android.content.IntentFilter().apply {
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_CONNECTED)
            addAction(android.bluetooth.BluetoothDevice.ACTION_ACL_DISCONNECTED)
            addAction(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED)
        }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(rx, filter, Context.RECEIVER_EXPORTED)
            } else {
                registerReceiver(rx, filter)
            }
        }
    }

    private fun registerScreenPowerReceiver() {
        val rx = object : android.content.BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                when (intent.action) {
                    Intent.ACTION_SCREEN_OFF ->
                        com.watchbetter.service.PowerSaveController.scheduleScreenOffAutoFreeze(this@CompanionService)
                    Intent.ACTION_SCREEN_ON -> {
                        com.watchbetter.service.PowerSaveController.cancelScreenOffAutoFreeze()
                        maybeTriggerScheduledAutoCheckup()
                    }
                }
            }
        }
        screenPowerReceiver = rx
        val filter = android.content.IntentFilter().apply {
            addAction(Intent.ACTION_SCREEN_OFF)
            addAction(Intent.ACTION_SCREEN_ON)
        }
        runCatching {
            if (android.os.Build.VERSION.SDK_INT >= android.os.Build.VERSION_CODES.TIRAMISU) {
                registerReceiver(rx, filter, Context.RECEIVER_NOT_EXPORTED)
            } else {
                registerReceiver(rx, filter)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (com.watchbetter.service.PowerSaveController.isActive(this)) {
            stopSelf()
            return START_NOT_STICKY
        }
        if (!isInForeground) {
            runCatching {
                startForeground(NOTIF_SERVICE_ID, buildServiceNotification(lastNotifText.ifBlank { "被动等待手机端连接（零轮询省电）" }))
                isInForeground = true
            }
        }
        if (CompanionLink.hasBluetoothPermission(this)) {
            CompanionLink.start(this) {
                scope.launch {
                    AIReportRouter.flushPending(this@CompanionService)
                    AIReportRouter.flushPendingWatchReportToPhone(this@CompanionService)
                    flushPendingReminders()
                    maybeTriggerScheduledAutoCheckup()
                }
            }
            CompanionLink.refreshHostLinkState(this)
            scope.launch {
                CompanionLink.wakeAndEnsureConnected(this@CompanionService, maxWaitMs = 1500L)
                AIReportRouter.flushPending(this@CompanionService)
                AIReportRouter.flushPendingWatchReportToPhone(this@CompanionService)
                flushPendingReminders()
                maybeTriggerScheduledAutoCheckup()
            }
        }
        return START_STICKY
    }

    override fun onDestroy() {
        btAclReceiver?.let { runCatching { unregisterReceiver(it) } }
        btAclReceiver = null
        screenPowerReceiver?.let { runCatching { unregisterReceiver(it) } }
        screenPowerReceiver = null
        com.watchbetter.service.PowerSaveController.cancelScreenOffAutoFreeze()
        CompanionLink.removeFrameListener(frameListener)
        CompanionLink.stop()
        scope.cancel()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    private fun ensureChannels() {
        val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_SERVICE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_SERVICE, "健康直连通道", NotificationManager.IMPORTANCE_MIN)
            )
        }
        if (nm.getNotificationChannel(CHANNEL_REPORT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(CHANNEL_REPORT, "全身体检报告", NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
    }

    private fun buildServiceNotification(text: String): Notification {
        val pi = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(this, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Galaxy WatchBetter")
            .setContentText(text)
            .setContentIntent(pi)
            .setOngoing(true)
            .build()
    }

    private fun notifyReportArrived() {
        val report = AIReportRouter.latestReport.value ?: return
        val pi = PendingIntent.getActivity(
            this, 2001,
            Intent(this, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_ROUTE, "report"),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (report.score >= 0) "体检报告 · ${report.score} 分" else "体检报告已送达"
        val preview = report.watchSummary.ifBlank { report.fullReport }.take(90)
        try {
            val nm = getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
            nm.notify(
                NOTIF_REPORT_ID,
                Notification.Builder(this, CHANNEL_REPORT)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(preview)
                    .setContentIntent(pi)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }

    companion object {
        private const val TAG = "WatchBetter/CompSvc"
        private const val CHANNEL_SERVICE = "wb_watch_link"
        private const val CHANNEL_REPORT = "wb_watch_report"
        private const val NOTIF_SERVICE_ID = 3001
        private const val NOTIF_REPORT_ID = 3002

        const val ACTION_ENSURE_COMPANION_LINK = "com.watchbetter.ACTION_ENSURE_COMPANION_LINK"

        fun startSafely(context: Context): Boolean {
            if (!CompanionLink.hasBluetoothPermission(context)) return false
            val intent = Intent(context, CompanionService::class.java)
            return try {
                context.startForegroundService(intent)
                true
            } catch (t: Throwable) {
                Log.w(TAG, "startForegroundService failed, trying startService: ${t.message}")
                try {
                    context.startService(intent)
                    true
                } catch (t2: Throwable) {
                    Log.w(TAG, "startService fallback failed: ${t2.message}")
                    false
                }
            }
        }
    }
}

/**
 * 自启与保活广播接收器：开机、覆盖升级、蓝牙 ACL 重连或显式拉起时恢复被动 RFCOMM 健康监听，
 * 避免系统 LMK 回收后手机端远程「测量」失联（极致省电模式期间自动跳过）。
 */
class CompanionAutoStartReceiver : android.content.BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (runCatching { com.watchbetter.service.PowerSaveController.isActive(context) }.getOrDefault(false)) return
        val ok = CompanionService.startSafely(context)
        Log.i("WatchBetter/AutoStart", "onReceive(${intent.action}) -> startSafely=$ok")
    }
}
