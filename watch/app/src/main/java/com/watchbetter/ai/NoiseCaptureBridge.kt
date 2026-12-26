package com.watchbetter.ai

import android.Manifest
import android.annotation.SuppressLint
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.core.content.ContextCompat
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.companion.CompanionLink
import com.watchbetter.companion.CompanionService
import com.watchbetter.tile.NoiseTileService
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import org.json.JSONObject
import java.util.TimeZone
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.math.log10
import kotlin.math.sqrt

data class NoiseSyncUiState(
    val state: String = "idle", // idle | sending | synced | queued_phone | offline | error
    val message: String = "等待采集并同步至手机三星健康",
    val timestamp: Long = 0L
)

/**
 * 手表端后台环境噪音采样与蓝牙双向确认同步中枢：
 * - 响应三星健康页内「环境噪音」弹窗的 START / STOP / SYNC_NOW 广播，留在三星健康页内不跳转 App；
 * - 实时用 AudioRecord (16kHz PCM) 采集分贝并每 220ms 回播给三星健康页内仪表盘；
 * - 采样结束（或每 15 秒 / 点立即同步）自动封包发送 FRAME_NOISE_SYNC 到手机伴侣，
 *   并在收到手机端三星健康原生 `com.samsung.health.sound_level` 写入回执 (FRAME_NOISE_SYNC_ACK) 后实时更新双向同步状态！
 */
class NoiseCaptureReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val appCtx = context.applicationContext
        when (intent.action) {
            NoiseCaptureEngine.ACTION_START -> {
                val threshold = intent.getIntExtra("threshold_db", WatchBetterPrefs.getNoiseAlertThresholdApp(appCtx))
                WatchBetterPrefs.setNoiseAlertThreshold(appCtx, threshold)
                NoiseCaptureEngine.start(appCtx, threshold)
            }
            NoiseCaptureEngine.ACTION_STOP -> {
                NoiseCaptureEngine.stop(appCtx)
            }
            NoiseCaptureEngine.ACTION_SET_THRESHOLD -> {
                val threshold = intent.getIntExtra("threshold_db", 85).coerceIn(75, 100)
                WatchBetterPrefs.setNoiseAlertThreshold(appCtx, threshold)
                NoiseCaptureEngine.updateThreshold(threshold)
            }
            NoiseCaptureEngine.ACTION_SYNC_NOW -> {
                NoiseCaptureEngine.syncLatestNow(appCtx)
            }
            NoiseCaptureEngine.ACTION_NOISE_FROM_SHEALTH -> {
                val now = System.currentTimeMillis()
                val startMs = intent.getLongExtra("start_ms", now - 12_000L)
                val endMs = intent.getLongExtra("end_ms", now)
                val avgDb = intent.getFloatExtra("avg_db", 0f)
                val minDb = intent.getFloatExtra("min_db", avgDb)
                val maxDb = intent.getFloatExtra("max_db", avgDb)
                val over80Ms = intent.getLongExtra("over80_ms", 0L)
                val threshold = intent.getIntExtra("threshold_db", WatchBetterPrefs.getNoiseAlertThresholdApp(appCtx))
                if (avgDb > 15f) {
                    WatchBetterPrefs.saveNoiseReading(appCtx, avgDb, avgDb, maxDb.coerceAtLeast(avgDb), threshold)
                    NoiseCaptureEngine.pushNoiseSessionToPhone(
                        ctx = appCtx,
                        startMs = startMs.coerceAtLeast(1L),
                        endMs = endMs.coerceAtLeast(startMs + 1000L),
                        avgDb = avgDb,
                        minDb = minDb.coerceIn(20f, avgDb),
                        maxDb = maxDb.coerceAtLeast(avgDb),
                        over80Ms = over80Ms.coerceAtLeast(0L)
                    )
                }
            }
        }
    }
}

object NoiseCaptureEngine {
    const val ACTION_START = "com.watchbetter.ACTION_NOISE_START"
    const val ACTION_STOP = "com.watchbetter.ACTION_NOISE_STOP"
    const val ACTION_SET_THRESHOLD = "com.watchbetter.ACTION_NOISE_SET_THRESHOLD"
    const val ACTION_SYNC_NOW = "com.watchbetter.ACTION_NOISE_SYNC_NOW"
    const val ACTION_NOISE_FROM_SHEALTH = "com.watchbetter.ACTION_NOISE_FROM_SHEALTH"
    const val ACTION_SAMPLE = "com.watchbetter.ACTION_NOISE_SAMPLE"
    const val ACTION_SYNC_STATUS = "com.watchbetter.ACTION_NOISE_SYNC_STATUS"
    private const val SHEALTH_PKG = "com.samsung.android.wear.shealth"

    private val _syncState = MutableStateFlow(NoiseSyncUiState())
    val syncState: StateFlow<NoiseSyncUiState> = _syncState.asStateFlow()

    private val running = AtomicBoolean(false)
    @Volatile private var alertThresholdDb = 85
    @Volatile private var workerThread: Thread? = null

    fun loadSavedSyncState(ctx: Context): NoiseSyncUiState {
        val sp = WatchBetterPrefs.prefs(ctx)
        val st = sp.getString(WatchBetterPrefs.KEY_NOISE_SYNC_STATE, "").orEmpty()
        val msg = sp.getString(WatchBetterPrefs.KEY_NOISE_SYNC_MSG, "").orEmpty()
        val ts = sp.getLong(WatchBetterPrefs.KEY_NOISE_SYNC_TS, 0L)
        if (st.isNotBlank()) {
            val loaded = NoiseSyncUiState(st, msg.ifBlank { "同步状态未知" }, ts)
            _syncState.value = loaded
            return loaded
        }
        return _syncState.value
    }

    fun updateThreshold(db: Int) {
        alertThresholdDb = db.coerceIn(75, 100)
    }

    fun start(ctx: Context, thresholdDb: Int) {
        alertThresholdDb = thresholdDb.coerceIn(75, 100)
        loadSavedSyncState(ctx)
        broadcastSyncStatus(ctx, _syncState.value)
        runCatching { CompanionService.startSafely(ctx) }
        val granted = ContextCompat.checkSelfPermission(
            ctx, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        if (!granted) {
            broadcastSample(ctx, db = 0f, avg = 0f, min = 0f, max = 0f, over80Ms = 0L, error = "NO_MIC_PERM")
            return
        }
        if (!running.compareAndSet(false, true)) return
        val appCtx = ctx.applicationContext
        workerThread = Thread({ captureLoop(appCtx) }, "WatchBetter-NoiseCapture").apply {
            isDaemon = true
            start()
        }
    }

    fun stop(ctx: Context) {
        running.set(false)
        workerThread?.interrupt()
        workerThread = null
        NoiseTileService.requestRefresh(ctx)
    }

    /** 手动立刻把最近一次手表噪音读数发往手机三星健康并等待回执 */
    fun syncLatestNow(ctx: Context) {
        val sp = WatchBetterPrefs.prefs(ctx)
        val db = sp.getFloat(WatchBetterPrefs.KEY_NOISE_LAST_DB, 0f)
        val avg = sp.getFloat(WatchBetterPrefs.KEY_NOISE_AVG_DB, db)
        val peak = sp.getFloat(WatchBetterPrefs.KEY_NOISE_PEAK_DB, db)
        val ts = sp.getLong(WatchBetterPrefs.KEY_NOISE_LAST_TS, 0L).takeIf { it > 0L } ?: System.currentTimeMillis()
        if (db <= 0f) {
            publishSyncStatus(ctx, "offline", "尚无噪音样本，请先采样几秒")
            return
        }
        pushNoiseSessionToPhone(
            ctx = ctx,
            startMs = (ts - 15_000L).coerceAtLeast(1L),
            endMs = ts,
            avgDb = if (avg > 0f) avg else db,
            minDb = (db - 3f).coerceAtLeast(25f),
            maxDb = peak.coerceAtLeast(db),
            over80Ms = if (db >= 80f) 5_000L else 0L
        )
    }

    /** 收到手机端三星健康 sound_level 写入确认回执 */
    fun onSyncAckFromPhone(ctx: Context, rawJson: String) {
        runCatching {
            val o = JSONObject(rawJson)
            val ok = o.optBoolean("ok", false)
            val written = o.optBoolean("writtenToSHealth", false)
            val ts = o.optLong("timestamp", System.currentTimeMillis())
            val msg = o.optString("message", "").ifBlank {
                when {
                    written -> "已写入手机三星健康噪音库"
                    ok -> "蓝牙已送达手机 · 打开三星健康后自动入库"
                    else -> "手机三星健康入库失败"
                }
            }
            val state = when {
                written -> "synced"
                ok -> "queued_phone"
                else -> "error"
            }
            publishSyncStatus(ctx, state, msg, ts)
        }
    }

    private fun publishSyncStatus(ctx: Context, state: String, msg: String, ts: Long = System.currentTimeMillis()) {
        WatchBetterPrefs.saveNoiseSyncStatus(ctx, state, msg, ts)
        val ui = NoiseSyncUiState(state, msg, ts)
        _syncState.value = ui
        broadcastSyncStatus(ctx, ui)
        NoiseTileService.requestRefresh(ctx)
    }

    private fun broadcastSyncStatus(ctx: Context, ui: NoiseSyncUiState) {
        val intent = Intent(ACTION_SYNC_STATUS).apply {
            `package` = SHEALTH_PKG
            putExtra("sync_state", ui.state)
            putExtra("sync_msg", ui.message)
            putExtra("sync_ts", ui.timestamp)
        }
        runCatching { ctx.sendBroadcast(intent) }
    }

    /** 由 NoiseMonitorScreen 或页内弹窗统一调用：把一次完整噪音会话同步给手机端三星健康 sound_level 表 */
    fun pushNoiseSessionToPhone(
        ctx: Context,
        startMs: Long,
        endMs: Long,
        avgDb: Float,
        minDb: Float,
        maxDb: Float,
        over80Ms: Long
    ) {
        val durationMs = (endMs - startMs).coerceAtLeast(1000L)
        val safeAvg = avgDb.coerceIn(20f, 130f)
        val safeMin = minDb.coerceIn(20f, safeAvg)
        val safeMax = maxDb.coerceIn(safeAvg, 135f)
        val payload = JSONObject().apply {
            put("type", "watch_noise_session")
            put("device", "${Build.MODEL} (Galaxy Watch)")
            put("start_time", startMs)
            put("end_time", endMs)
            put("time_offset", TimeZone.getDefault().getOffset(endMs).toLong())
            put("average", safeAvg.toDouble())
            put("min", safeMin.toDouble())
            put("max", safeMax.toDouble())
            put("duration", durationMs)
            put("over_80db", over80Ms.coerceIn(0L, durationMs))
            put("source_type", 1) // 1 = Environmental Noise
        }.toString()
        // 零轮询省电：不在离线状态下反复拉起 CompanionService，仅在手机已连入时实时推送
        if (CompanionLink.isLinked()) {
            publishSyncStatus(ctx, "sending", "已发往手机，等待三星健康入库确认…", endMs)
            CompanionLink.sendNoiseSync(payload)
        } else {
            publishSyncStatus(ctx, "offline", "未连手机伴侣 · 仅保存手表本地", endMs)
        }
    }

    @SuppressLint("MissingPermission")
    private fun captureLoop(ctx: Context) {
        val sampleRate = 16000
        val minBuf = AudioRecord.getMinBufferSize(
            sampleRate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT
        )
        val bufBytes = minBuf.coerceAtLeast(3200) * 2
        var recorder: AudioRecord? = null
        val sessionStartMs = System.currentTimeMillis()
        var sum = 0.0
        var count = 0
        var smooth = 0f
        var minDb = 999f
        var maxDb = 0f
        var over80Ms = 0L
        var lastTickMs = sessionStartMs
        var lastBroadcastMs = 0L
        var lastPersistMs = 0L
        var lastSyncMs = sessionStartMs
        var lastAlertMs = 0L

        try {
            recorder = AudioRecord(
                MediaRecorder.AudioSource.MIC,
                sampleRate,
                AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT,
                bufBytes
            )
            if (recorder.state != AudioRecord.STATE_INITIALIZED) {
                broadcastSample(ctx, 0f, 0f, 0f, 0f, 0L, "MIC_BUSY")
                return
            }
            recorder.startRecording()
            val shortBuf = ShortArray(1600) // ~100ms

            while (running.get()) {
                val read = recorder.read(shortBuf, 0, shortBuf.size)
                if (read <= 0) continue
                var sq = 0.0
                for (i in 0 until read) {
                    val v = shortBuf[i].toDouble()
                    sq += v * v
                }
                val rms = sqrt(sq / read.toDouble()).coerceAtLeast(1.0)
                val dbfs = 20.0 * log10(rms / 32767.0)
                val rawDb = (dbfs + 98.0).toFloat().coerceIn(28f, 114f)

                smooth = if (count == 0) rawDb else (smooth * 0.72f + rawDb * 0.28f)
                count++
                sum += smooth.toDouble()
                if (smooth < minDb) minDb = smooth
                if (smooth > maxDb) maxDb = smooth
                val avg = (sum / count.toDouble()).toFloat()

                val now = System.currentTimeMillis()
                val dt = (now - lastTickMs).coerceIn(10L, 1000L)
                lastTickMs = now
                if (smooth >= 80f) over80Ms += dt

                if (smooth >= alertThresholdDb && now - lastAlertMs >= 15_000L) {
                    lastAlertMs = now
                    vibrateAlert(ctx)
                }

                if (now - lastBroadcastMs >= 220L) {
                    lastBroadcastMs = now
                    broadcastSample(ctx, smooth, avg, minDb, maxDb, over80Ms, null)
                }

                if (now - lastPersistMs >= 3_000L) {
                    lastPersistMs = now
                    WatchBetterPrefs.saveNoiseReading(ctx, smooth, avg, maxDb, alertThresholdDb)
                }

                if (now - lastSyncMs >= 15_000L && count >= 10) {
                    pushNoiseSessionToPhone(ctx, lastSyncMs, now, avg, minDb, maxDb, over80Ms)
                    lastSyncMs = now
                }
            }
        } catch (t: Throwable) {
            broadcastSample(ctx, 0f, 0f, 0f, 0f, 0L, t.message ?: "MIC_ERR")
        } finally {
            running.set(false)
            runCatching { recorder?.stop() }
            runCatching { recorder?.release() }
            if (count > 0 && smooth > 0f) {
                val endMs = System.currentTimeMillis()
                val avg = (sum / count.toDouble()).toFloat()
                WatchBetterPrefs.saveNoiseReading(ctx, smooth, avg, maxDb, alertThresholdDb)
                pushNoiseSessionToPhone(ctx, sessionStartMs, endMs, avg, if (minDb < 900f) minDb else smooth, maxDb, over80Ms)
                NoiseTileService.requestRefresh(ctx)
            }
        }
    }

    private fun broadcastSample(
        ctx: Context,
        db: Float,
        avg: Float,
        min: Float,
        max: Float,
        over80Ms: Long,
        error: String?
    ) {
        val intent = Intent(ACTION_SAMPLE).apply {
            `package` = SHEALTH_PKG
            putExtra("db", db)
            putExtra("avg", avg)
            putExtra("min", min)
            putExtra("max", max)
            putExtra("over80_ms", over80Ms)
            putExtra("threshold_db", alertThresholdDb)
            if (error != null) putExtra("error", error)
        }
        runCatching { ctx.sendBroadcast(intent) }
    }

    private fun vibrateAlert(ctx: Context) {
        runCatching {
            val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                (ctx.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
            } else {
                @Suppress("DEPRECATION")
                ctx.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
            }
            vib?.vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
        }
    }
}
