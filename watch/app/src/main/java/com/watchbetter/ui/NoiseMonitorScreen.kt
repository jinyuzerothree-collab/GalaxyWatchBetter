package com.watchbetter.ui

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.content.ContextCompat
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.ai.NoiseCaptureEngine
import com.watchbetter.tile.NoiseTileService
import com.watchbetter.ui.layout.rememberWearListPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.isActive
import kotlinx.coroutines.withContext
import kotlin.math.log10
import kotlin.math.roundToInt
import kotlin.math.sqrt

private val ALERT_THRESHOLDS = listOf(75, 80, 85, 90, 95, 100)

/**
 * 环境噪音与听力保护实时监测页（对齐三星健康 7.x 听力健康 / 蓝→绿→琥珀→珊瑚红分贝仪风格）。
 * - 实时调用手表麦克风 AudioRecord (16kHz PCM 16-bit) 计算环境分贝（dB SPL 近似校准）；
 * - 展示弧形声级仪、实时分贝、平均/峰值、WHO 听力安全暴露建议与超限震动提醒；
 * - 实时将读数镜像写入 WatchBetterPrefs，供三星健康首页「环境噪音」原生卡片同步展示。
 */
@Composable
fun NoiseMonitorScreen(
    hasMicPerm: Boolean,
    onRequestMicPermission: () -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)

    val granted = hasMicPerm || ContextCompat.checkSelfPermission(
        ctx, Manifest.permission.RECORD_AUDIO
    ) == PackageManager.PERMISSION_GRANTED

    var monitoring by remember(granted) { mutableStateOf(granted) }
    var currentDb by remember { mutableFloatStateOf(0f) }
    var avgDb by remember { mutableFloatStateOf(0f) }
    var minDb by remember { mutableFloatStateOf(999f) }
    var peakDb by remember { mutableFloatStateOf(0f) }
    var sampleCount by remember { mutableIntStateOf(0) }
    var sessionStartMs by remember { mutableStateOf(System.currentTimeMillis()) }
    var over80Ms by remember { mutableStateOf(0L) }
    var errorMsg by remember { mutableStateOf<String?>(null) }
    var alertThresholdDb by remember {
        mutableIntStateOf(WatchBetterPrefs.getNoiseAlertThresholdApp(ctx))
    }
    var lastAlertTs by remember { mutableStateOf(0L) }
    val syncUi by NoiseCaptureEngine.syncState.collectAsState()

    LaunchedEffect(Unit) {
        NoiseCaptureEngine.loadSavedSyncState(ctx)
    }

    LaunchedEffect(granted, monitoring, alertThresholdDb) {
        if (!granted || !monitoring) return@LaunchedEffect
        errorMsg = null
        sessionStartMs = System.currentTimeMillis()
        minDb = 999f
        over80Ms = 0L
        withContext(Dispatchers.IO) {
            runMicCaptureLoop(
                context = ctx,
                alertThresholdDb = alertThresholdDb,
                isStillActive = { isActive && monitoring },
                onError = { msg -> errorMsg = msg },
                onSample = { smoothDb, avg, minVal, peak, over80, count, nowMs ->
                    currentDb = smoothDb
                    avgDb = avg
                    minDb = minVal
                    peakDb = peak
                    over80Ms = over80
                    sampleCount = count
                    if (smoothDb >= alertThresholdDb && nowMs - lastAlertTs >= 15_000L) {
                        lastAlertTs = nowMs
                        vibrateAlert(ctx)
                    }
                }
            )
        }
    }

    DisposableEffect(Unit) {
        onDispose {
            if (sampleCount > 0 && currentDb > 0f) {
                val endMs = System.currentTimeMillis()
                val safeAvg = if (avgDb > 0f) avgDb else currentDb
                val safePeak = if (peakDb > 0f) peakDb else currentDb
                val safeMin = if (minDb < 900f) minDb else currentDb
                WatchBetterPrefs.saveNoiseReading(
                    context = ctx,
                    lastDb = currentDb,
                    avgDb = safeAvg,
                    peakDb = safePeak,
                    alertThresholdDb = alertThresholdDb
                )
                NoiseCaptureEngine.pushNoiseSessionToPhone(
                    ctx = ctx,
                    startMs = sessionStartMs,
                    endMs = endMs,
                    avgDb = safeAvg,
                    minDb = safeMin,
                    maxDb = safePeak,
                    over80Ms = over80Ms
                )
                NoiseTileService.requestRefresh(ctx)
            }
        }
    }

    val accentColor = remember(currentDb) { Color(SoftFlatIcons.colorForNoiseDb(currentDb)) }
    val levelLabel = when {
        !granted -> "需要麦克风权限"
        errorMsg != null -> "麦克风占用中"
        sampleCount == 0 -> "正在采样…"
        currentDb >= alertThresholdDb -> "超过 ${alertThresholdDb} dB 警戒"
        currentDb >= 85f -> "过吵预警 · 伤耳风险"
        currentDb >= 70f -> "偏吵 · 建议控制时长"
        currentDb >= 55f -> "适中 · 正常环境"
        else -> "安静 · 听力安全"
    }
    val adviceText = when {
        !granted -> "授权麦克风权限后可实时监测环境分贝并在超限时震动提醒。"
        errorMsg != null -> errorMsg.orEmpty()
        currentDb >= 95f -> "高危噪音！持续超过 15 分钟即可能损伤听力，请尽快远离或佩戴降噪耳塞。"
        currentDb >= 85f -> "WHO 警戒线以上：建议暴露时长不超过 1 小时，保护内耳毛细胞。"
        currentDb >= 70f -> "环境偏吵（类似交通/餐厅）：长期停留易听觉疲劳，注意适当休息。"
        else -> "当前声压安全，长时间停留不会对听力造成负担。"
    }

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("环境噪音")
                }
            }

            // 1) 圆弧声级仪核心视觉区
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(148.dp)
                        .padding(horizontal = 8.dp),
                    contentAlignment = Alignment.Center
                ) {
                    NoiseArcGauge(
                        db = if (sampleCount > 0) currentDb else 30f,
                        accent = accentColor,
                        modifier = Modifier.size(144.dp)
                    )
                    Column(
                        horizontalAlignment = Alignment.CenterHorizontally,
                        verticalArrangement = Arrangement.Center
                    ) {
                        Text(
                            text = if (sampleCount > 0) "${currentDb.roundToInt()}" else "--",
                            fontSize = 36.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        Text(
                            text = "dB",
                            fontSize = 12.sp,
                            color = accentColor,
                            fontWeight = FontWeight.SemiBold
                        )
                        Spacer(Modifier.height(2.dp))
                        Text(
                            text = levelLabel,
                            fontSize = 11.sp,
                            color = accentColor,
                            textAlign = TextAlign.Center,
                            maxLines = 1
                        )
                    }
                }
            }

            if (!granted) {
                item {
                    Button(
                        onClick = onRequestMicPermission,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                        label = { Text("授予麦克风权限") },
                        secondaryLabel = { Text("仅用于本地实时计算分贝，不录音不上传") }
                    )
                }
            } else {
                // 2) 平均 / 峰值一行精炼统计
                item {
                    Row(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 8.dp, vertical = 2.dp),
                        horizontalArrangement = Arrangement.SpaceEvenly
                    ) {
                        StatChip(label = "平均", value = if (sampleCount > 0) "${avgDb.roundToInt()} dB" else "--")
                        StatChip(label = "峰值", value = if (sampleCount > 0) "${peakDb.roundToInt()} dB" else "--")
                        StatChip(label = "警戒", value = "$alertThresholdDb dB")
                    }
                }

                // 3) 暂停 / 继续 与 复位峰值
                item {
                    FilledTonalButton(
                        onClick = { monitoring = !monitoring },
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = {
                            Icon(
                                imageVector = if (monitoring) Icons.Default.Refresh else Icons.Default.PlayArrow,
                                contentDescription = null
                            )
                        },
                        label = { Text(if (monitoring) "暂停实时采样" else "继续实时采样") },
                        secondaryLabel = {
                            Text(if (monitoring) "麦克风实时监测中 · 已同步首页卡片" else "已暂停 · 点此恢复")
                        }
                    )
                }

                // 4) 超限提醒阈值切换（75~100 dB，对齐三星健康 80~100 dB）
                item {
                    FilledTonalButton(
                        onClick = {
                            val idx = ALERT_THRESHOLDS.indexOfFirst { it >= alertThresholdDb }.coerceAtLeast(0)
                            val next = ALERT_THRESHOLDS[(idx + 1) % ALERT_THRESHOLDS.size]
                            alertThresholdDb = next
                            WatchBetterPrefs.setNoiseAlertThreshold(ctx, next)
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Warning, contentDescription = null) },
                        label = { Text("噪音预警阈值：$alertThresholdDb dB") },
                        secondaryLabel = { Text("超过阈值自动震动提醒 · 点按切换") }
                    )
                }
            }

            // 5) 手机三星健康噪音库双向同步状态与手动同步按钮
            item {
                val syncTime = WatchBetterPrefs.formatShortCheckupTime(syncUi.timestamp)
                val syncTitle = when (syncUi.state) {
                    "synced" -> "已同步手机三星健康"
                    "sending" -> "正在同步手机…"
                    "queued_phone" -> "已传手机 · 待入库"
                    "error" -> "同步失败 · 点此重试"
                    "offline" -> "未连手机 · 点此同步"
                    else -> "同步至手机三星健康"
                }
                val syncSub = buildString {
                    append(syncUi.message)
                    if (syncTime.isNotBlank()) append(" · $syncTime")
                }
                TitleCard(
                    onClick = {
                        if (sampleCount > 0 && currentDb > 0f) {
                            val now = System.currentTimeMillis()
                            NoiseCaptureEngine.pushNoiseSessionToPhone(
                                ctx = ctx,
                                startMs = sessionStartMs,
                                endMs = now,
                                avgDb = if (avgDb > 0f) avgDb else currentDb,
                                minDb = if (minDb < 900f) minDb else currentDb,
                                maxDb = if (peakDb > 0f) peakDb else currentDb,
                                over80Ms = over80Ms
                            )
                        } else {
                            NoiseCaptureEngine.syncLatestNow(ctx)
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text(syncTitle) },
                    subtitle = { Text(syncSub) }
                )
            }

            // 6) WHO 听力暴露建议卡
            item {
                TitleCard(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("听力保护建议") },
                    subtitle = { Text(adviceText) }
                )
            }
        }
    }
}

@Composable
private fun StatChip(label: String, value: String) {
    Column(horizontalAlignment = Alignment.CenterHorizontally) {
        Text(
            text = label,
            fontSize = 10.sp,
            color = MaterialTheme.colorScheme.onSurfaceVariant
        )
        Text(
            text = value,
            fontSize = 13.sp,
            fontWeight = FontWeight.SemiBold,
            color = Color.White
        )
    }
}

@Composable
private fun NoiseArcGauge(
    db: Float,
    accent: Color,
    modifier: Modifier = Modifier
) {
    val norm = ((db - 25f) / 85f).coerceIn(0.03f, 1f)
    Canvas(modifier = modifier) {
        val strokeW = 10.dp.toPx()
        val inset = strokeW / 2f + 4.dp.toPx()
        val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
        val topLeft = Offset(inset, inset)
        val startAngle = 140f
        val maxSweep = 260f

        // 暗色底层轨道
        drawArc(
            color = Color(0xFF232830),
            startAngle = startAngle,
            sweepAngle = maxSweep,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeW, cap = StrokeCap.Round)
        )

        // 三星听力健康蓝→绿→琥珀→珊瑚红渐变指示弧
        val brush = Brush.sweepGradient(
            0.0f to Color(0xFF33B5FF),
            0.35f to Color(0xFF12CB7A),
            0.65f to Color(0xFFF5A623),
            0.90f to Color(0xFFFF5A36),
            1.0f to accent
        )
        drawArc(
            brush = brush,
            startAngle = startAngle,
            sweepAngle = maxSweep * norm,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = strokeW, cap = StrokeCap.Round)
        )
    }
}

@SuppressLint("MissingPermission")
private fun runMicCaptureLoop(
    context: Context,
    alertThresholdDb: Int,
    isStillActive: () -> Boolean,
    onError: (String) -> Unit,
    onSample: (smoothDb: Float, avgDb: Float, minDb: Float, peakDb: Float, over80Ms: Long, count: Int, nowMs: Long) -> Unit
) {
    val sampleRate = 16000
    val minBuf = AudioRecord.getMinBufferSize(
        sampleRate,
        AudioFormat.CHANNEL_IN_MONO,
        AudioFormat.ENCODING_PCM_16BIT
    )
    val bufBytes = (minBuf.coerceAtLeast(3200) * 2)
    var recorder: AudioRecord? = null
    try {
        recorder = AudioRecord(
            MediaRecorder.AudioSource.MIC,
            sampleRate,
            AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT,
            bufBytes
        )
        if (recorder.state != AudioRecord.STATE_INITIALIZED) {
            onError("无法初始化手表麦克风，请确认未被其他应用占用")
            return
        }
        recorder.startRecording()
        val shortBuf = ShortArray(1600) // 100ms 窗口
        var smooth = 0f
        var sum = 0.0
        var count = 0
        var minVal = 999f
        var peak = 0f
        var over80Ms = 0L
        var lastTickMs = System.currentTimeMillis()
        var lastPersistMs = 0L
        var lastSyncMs = lastTickMs

        while (isStillActive()) {
            val read = recorder.read(shortBuf, 0, shortBuf.size)
            if (read <= 0) continue
            var sq = 0.0
            for (i in 0 until read) {
                val v = shortBuf[i].toDouble()
                sq += v * v
            }
            val rms = sqrt(sq / read.toDouble()).coerceAtLeast(1.0)
            // 16-bit PCM full scale = 32767；消费级 MEMS 麦克风典型 0 dBFS ≈ 96~100 dB SPL
            val dbfs = 20.0 * log10(rms / 32767.0)
            val rawDb = (dbfs + 98.0).toFloat().coerceIn(28f, 112f)

            smooth = if (count == 0) rawDb else (smooth * 0.72f + rawDb * 0.28f)
            count++
            sum += smooth.toDouble()
            if (smooth < minVal) minVal = smooth
            if (smooth > peak) peak = smooth
            val avg = (sum / count.toDouble()).toFloat()
            val now = System.currentTimeMillis()
            val dt = (now - lastTickMs).coerceIn(10L, 1000L)
            lastTickMs = now
            if (smooth >= 80f) over80Ms += dt
            onSample(smooth, avg, minVal, peak, over80Ms, count, now)

            if (now - lastPersistMs >= 3_000L) {
                lastPersistMs = now
                WatchBetterPrefs.saveNoiseReading(context, smooth, avg, peak, alertThresholdDb)
            }
            if (now - lastSyncMs >= 15_000L && count >= 10) {
                NoiseCaptureEngine.pushNoiseSessionToPhone(context, lastSyncMs, now, avg, minVal, peak, over80Ms)
                lastSyncMs = now
            }
        }
    } catch (t: Throwable) {
        onError("麦克风采样异常：${t.message ?: "未知错误"}")
    } finally {
        try { recorder?.stop() } catch (_: Throwable) {}
        try { recorder?.release() } catch (_: Throwable) {}
    }
}

private fun vibrateAlert(context: Context) {
    runCatching {
        val vib = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            (context.getSystemService(Context.VIBRATOR_MANAGER_SERVICE) as? VibratorManager)?.defaultVibrator
        } else {
            @Suppress("DEPRECATION")
            context.getSystemService(Context.VIBRATOR_SERVICE) as? Vibrator
        }
        vib?.vibrate(VibrationEffect.createOneShot(180L, VibrationEffect.DEFAULT_AMPLITUDE))
    }
}
