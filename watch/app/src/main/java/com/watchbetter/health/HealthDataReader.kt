package com.watchbetter.health

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.net.Uri
import android.util.Log
import androidx.health.connect.client.HealthConnectClient
import androidx.health.connect.client.records.BodyFatRecord
import androidx.health.connect.client.records.HeartRateRecord
import androidx.health.connect.client.records.OxygenSaturationRecord
import androidx.health.connect.client.records.RestingHeartRateRecord
import androidx.health.connect.client.records.SleepSessionRecord
import androidx.health.connect.client.records.StepsRecord
import androidx.health.connect.client.request.ReadRecordsRequest
import androidx.health.connect.client.time.TimeRangeFilter
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.time.Duration
import java.time.Instant
import kotlin.coroutines.resume

/**
 * 三通道真实健康数据采集器（彻底告别空壳与假数据）：
 * 1. 手表真实硬件心率传感器（Sensor.TYPE_HEART_RATE）实时测量；
 * 2. 三星健康 HealthDataProvider（content://com.samsung.android.wear.shealth.healthdataprovider）
 *    - 标准 call("heart_rate" / "spo2" / "stress" / "sleep" / "steps" / "vitality" / "antioxidant" / "bia")
 *    - 进程内扩展 call("watchbetter.checkup.all") 直读加密库（AGEs / 血管负荷 / 夜间皮温 / 完整 BIA / 呼吸率 / 能量分）
 * 3. Health Connect 公开接口兜底（心率 / 静息心率 / 血氧 / 体脂 / 步数 / 睡眠）。
 */
class HealthDataReader(private val context: Context) {

    companion object {
        private const val TAG = "WatchBetter/Reader"
        private val SHEALTH_PROVIDER_URI: Uri =
            Uri.parse("content://com.samsung.android.wear.shealth.healthdataprovider")
    }

    /** 1) 真实调用手表光学心率传感器采样（最长等待 timeoutMs，拿到首个有效值 >30bpm 即返回） */
    suspend fun measureLiveHeartRate(timeoutMs: Long = 10_000L): CheckupMetric? {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
        val hrSensor = sm.getDefaultSensor(Sensor.TYPE_HEART_RATE) ?: return null

        val bpm = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Int?> { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent?) {
                        val v = event?.values?.firstOrNull()?.toInt() ?: return
                        if (v in 35..220 && cont.isActive) {
                            sm.unregisterListener(this)
                            cont.resume(v)
                        }
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                val ok = try {
                    sm.registerListener(listener, hrSensor, SensorManager.SENSOR_DELAY_NORMAL)
                } catch (_: SecurityException) {
                    false
                }
                if (!ok && cont.isActive) {
                    cont.resume(null)
                }
                cont.invokeOnCancellation {
                    runCatching { sm.unregisterListener(listener) }
                }
            }
        } ?: return null

        return CheckupMetric(
            key = "live_heart_rate",
            label = "实时心率",
            value = bpm.toString(),
            unit = "bpm",
            source = "手表实时传感",
            status = when {
                bpm > 110 -> "warn"
                bpm < 48 -> "warn"
                else -> "normal"
            }
        )
    }

    /** 1b) 尝试读取手表皮肤温度传感器实时读数（若固件允许直接访问红外皮温通道） */
    suspend fun measureLiveSkinTemperature(timeoutMs: Long = 3_000L): CheckupMetric? {
        val sm = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager ?: return null
        val skinSensor = sm.getSensorList(Sensor.TYPE_ALL).firstOrNull { s ->
            val n = s.name.lowercase()
            val st = s.stringType.orEmpty().lowercase()
            (n.contains("skin") && n.contains("temp")) ||
                (st.contains("skin") && st.contains("temp")) ||
                s.type == 65636 || s.type == 50
        } ?: return null

        val tempC = withTimeoutOrNull(timeoutMs) {
            suspendCancellableCoroutine<Float?> { cont ->
                val listener = object : SensorEventListener {
                    override fun onSensorChanged(event: SensorEvent?) {
                        val v = event?.values?.firstOrNull() ?: return
                        if (v in 24.0f..42.5f && cont.isActive) {
                            sm.unregisterListener(this)
                            cont.resume(v)
                        }
                    }

                    override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
                }
                val ok = try {
                    sm.registerListener(listener, skinSensor, SensorManager.SENSOR_DELAY_NORMAL)
                } catch (_: Throwable) {
                    false
                }
                if (!ok && cont.isActive) cont.resume(null)
                cont.invokeOnCancellation { runCatching { sm.unregisterListener(listener) } }
            }
        } ?: return null

        return CheckupMetric(
            key = "live_skin_temp",
            label = "实时腕部皮温",
            value = "%.1f".format(tempC),
            unit = "°C",
            source = "手表红外皮温",
            status = if (tempC >= 37.5f || tempC <= 31.0f) "warn" else "normal"
        )
    }

    /** 1c) 将已解锁但尚无历史实测记录的 Watch 8/Ultra 核心高阶指标透明列出，点击可直达三星健康对应页面补测 */
    fun buildUnlockedPendingPlaceholders(existingKeys: Set<String>): List<CheckupMetric> {
        val out = mutableListOf<CheckupMetric>()
        val pairs = listOf(
            Triple(com.watchbetter.WatchBetterPrefs.KEY_UNLOCK_VASCULAR, "vascular_load", "血管负荷"),
            Triple(com.watchbetter.WatchBetterPrefs.KEY_UNLOCK_ANTIOXIDANT, "antioxidant", "抗氧化指数"),
            Triple(com.watchbetter.WatchBetterPrefs.KEY_UNLOCK_SKIN_TEMP, "skin_temp", "夜间皮肤温度"),
            Triple(com.watchbetter.WatchBetterPrefs.KEY_UNLOCK_AGES, "ages", "AGEs 指数"),
            Triple(com.watchbetter.WatchBetterPrefs.KEY_UNLOCK_ENERGY_SCORE, "energy_score", "能量得分"),
            Triple(com.watchbetter.WatchBetterPrefs.KEY_SHEALTH_DATA_BRIDGE, "body_fat", "身体成分"),
            Triple(com.watchbetter.WatchBetterPrefs.KEY_SHEALTH_DATA_BRIDGE, "sleep_score", "睡眠评分")
        )
        for ((prefKey, metricKey, label) in pairs) {
            if (!com.watchbetter.WatchBetterPrefs.isEnabledApp(context, prefKey, true)) continue
            val alreadyMeasured = metricKey in existingKeys ||
                (metricKey == "skin_temp" && "live_skin_temp" in existingKeys)
            if (!alreadyMeasured) {
                out += CheckupMetric(
                    key = metricKey,
                    label = label,
                    value = "已解锁·待首测",
                    unit = "",
                    source = "点此直达三星健康测量",
                    status = "pending_measure"
                )
            }
        }
        return out
    }

    /** 2) 通过三星健康 HealthDataProvider + Hook 扩展直读全部三星健康数据 */
    suspend fun readFromSamsungHealth(): List<CheckupMetric> = withContext(Dispatchers.IO) {
        val result = linkedMapOf<String, CheckupMetric>()
        val cr = context.contentResolver

        fun callProvider(method: String): String? = try {
            val bundle = cr.call(SHEALTH_PROVIDER_URI, method, null, null)
            bundle?.getString("data")
        } catch (t: Throwable) {
            Log.d(TAG, "SHealth call($method) failed: ${t.message}")
            null
        }

        // 2a. 标准 HealthDataProvider 公开接口（经 Hook 放行签名）
        callProvider("heart_rate")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val v = o.optDouble("value", -1.0)
                if (v > 20.0) {
                    result["heart_rate"] = CheckupMetric(
                        key = "heart_rate",
                        label = "三星心率",
                        value = "%.0f".format(v),
                        unit = "bpm",
                        source = "三星健康",
                        time = o.optLong("timeInMillis", System.currentTimeMillis())
                    )
                }
            }
        }
        callProvider("heart_rate.today.hourly")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val rhr = o.optDouble("daily_resting_hr", -1.0)
                if (rhr > 20.0) {
                    result["resting_hr"] = CheckupMetric(
                        key = "resting_hr",
                        label = "今日静息心率",
                        value = "%.0f".format(rhr),
                        unit = "bpm",
                        source = "三星健康"
                    )
                }
            }
        }
        callProvider("spo2")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val v = o.optDouble("value", -1.0)
                if (v > 50.0) {
                    result["spo2"] = CheckupMetric(
                        key = "spo2",
                        label = "血氧饱和度",
                        value = "%.0f".format(v),
                        unit = "%",
                        source = "三星健康",
                        status = if (v < 94.0) "warn" else "normal",
                        time = o.optLong("timeInMillis", System.currentTimeMillis())
                    )
                }
            }
        }
        callProvider("stress")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val v = o.optDouble("value", -1.0)
                if (v >= 0.0) {
                    result["stress"] = CheckupMetric(
                        key = "stress",
                        label = "压力指数",
                        value = "%.0f".format(v),
                        unit = "分",
                        source = "三星健康",
                        status = if (v >= 70.0) "warn" else "normal",
                        time = o.optLong("timeInMillis", System.currentTimeMillis())
                    )
                }
            }
        }
        callProvider("vitality")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val score = o.optInt("total_score", -1)
                if (score > 0) {
                    result["energy_score"] = CheckupMetric(
                        key = "energy_score",
                        label = "能量分",
                        value = score.toString(),
                        unit = "分",
                        source = "三星健康"
                    )
                }
            }
        }
        callProvider("antioxidant")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val v = o.optDouble("value", -1.0)
                val grade = o.optString("grade", "")
                if (v > 0.0) {
                    val txt = if (grade.isNotBlank()) "%.0f ($grade)".format(v) else "%.0f".format(v)
                    result["antioxidant"] = CheckupMetric(
                        key = "antioxidant",
                        label = "抗氧化指数",
                        value = txt,
                        unit = "",
                        source = "三星健康",
                        time = o.optLong("timeInMillis", System.currentTimeMillis())
                    )
                }
            }
        }
        callProvider("sleep")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val durMs = o.optLong("value", 0L)
                val score = o.optInt("score", -1)
                if (score > 0) {
                    result["sleep_score"] = CheckupMetric(
                        key = "sleep_score",
                        label = "睡眠评分",
                        value = score.toString(),
                        unit = "分",
                        source = "三星健康",
                        status = if (score < 60) "warn" else "normal"
                    )
                }
                if (durMs > 0L) {
                    val hours = durMs / 3_600_000.0
                    val txt = if (score > 0) "%.1fh (评分%d)".format(hours, score) else "%.1fh".format(hours)
                    result["sleep"] = CheckupMetric(
                        key = "sleep",
                        label = "昨晚睡眠",
                        value = txt,
                        unit = "",
                        source = "三星健康"
                    )
                }
            }
        }
        callProvider("steps")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val v = o.optInt("value", -1)
                if (v >= 0) {
                    result["steps"] = CheckupMetric(
                        key = "steps",
                        label = "今日步数",
                        value = v.toString(),
                        unit = "步",
                        source = "三星健康"
                    )
                }
            }
        }
        callProvider("bia")?.let { raw ->
            runCatching {
                val o = JSONObject(raw)
                val v = o.optDouble("value", -1.0)
                if (v > 0.0) {
                    result["body_fat"] = CheckupMetric(
                        key = "body_fat",
                        label = "体脂率",
                        value = "%.1f".format(v),
                        unit = "%",
                        source = "三星健康"
                    )
                }
            }
        }

        // 2b. Hook 扩展：直读加密库高阶指标（AGEs / 血管负荷 / 夜间皮温 / 完整体成分 / 呼吸率 + 兜底基础项）
        callProvider("watchbetter.checkup.all")?.let { raw ->
            runCatching {
                val arr = JSONObject(raw).optJSONArray("items")
                if (arr != null) {
                    for (i in 0 until arr.length()) {
                        val o = arr.optJSONObject(i) ?: continue
                        val rawKey = o.optString("key")
                        val normalizedKey = rawKey.removePrefix("db_")
                        if (normalizedKey.isBlank() || result.containsKey(normalizedKey)) continue
                        result[normalizedKey] = CheckupMetric(
                            key = normalizedKey,
                            label = o.optString("label", normalizedKey),
                            value = o.optString("value", "—"),
                            unit = o.optString("unit", ""),
                            source = o.optString("source", "三星健康库"),
                            time = o.optLong("time", System.currentTimeMillis())
                        )
                    }
                }
            }
        }

        result.values.toList()
    }

    /** 3) Health Connect 公开接口兜底补齐 */
    suspend fun readFromHealthConnect(existingKeys: Set<String>): List<CheckupMetric> =
        withContext(Dispatchers.IO) {
            val out = mutableListOf<CheckupMetric>()
            val client = try {
                HealthConnectClient.getOrCreate(context)
            } catch (_: Throwable) {
                return@withContext out
            }
            val now = Instant.now()

            if ("heart_rate" !in existingKeys && "live_heart_rate" !in existingKeys) {
                runCatching {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            HeartRateRecord::class,
                            TimeRangeFilter.between(now.minus(Duration.ofHours(24)), now)
                        )
                    )
                    val latest = resp.records.flatMap { it.samples }.maxByOrNull { it.time }
                    if (latest != null) {
                        out += CheckupMetric(
                            key = "heart_rate",
                            label = "最近心率",
                            value = latest.beatsPerMinute.toString(),
                            unit = "bpm",
                            source = "Health Connect",
                            time = latest.time.toEpochMilli()
                        )
                    }
                }
            }

            if ("resting_hr" !in existingKeys) {
                runCatching {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            RestingHeartRateRecord::class,
                            TimeRangeFilter.between(now.minus(Duration.ofDays(3)), now)
                        )
                    )
                    val latest = resp.records.maxByOrNull { it.time }
                    if (latest != null) {
                        out += CheckupMetric(
                            key = "resting_hr",
                            label = "静息心率",
                            value = latest.beatsPerMinute.toString(),
                            unit = "bpm",
                            source = "Health Connect",
                            time = latest.time.toEpochMilli()
                        )
                    }
                }
            }

            if ("spo2" !in existingKeys) {
                runCatching {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            OxygenSaturationRecord::class,
                            TimeRangeFilter.between(now.minus(Duration.ofHours(24)), now)
                        )
                    )
                    val latest = resp.records.maxByOrNull { it.time }
                    if (latest != null) {
                        out += CheckupMetric(
                            key = "spo2",
                            label = "血氧饱和度",
                            value = "%.0f".format(latest.percentage.value),
                            unit = "%",
                            source = "Health Connect",
                            time = latest.time.toEpochMilli()
                        )
                    }
                }
            }

            if ("body_fat" !in existingKeys) {
                runCatching {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            BodyFatRecord::class,
                            TimeRangeFilter.between(now.minus(Duration.ofDays(30)), now)
                        )
                    )
                    val latest = resp.records.maxByOrNull { it.time }
                    if (latest != null) {
                        out += CheckupMetric(
                            key = "body_fat",
                            label = "体脂率",
                            value = "%.1f".format(latest.percentage.value),
                            unit = "%",
                            source = "Health Connect",
                            time = latest.time.toEpochMilli()
                        )
                    }
                }
            }

            if ("steps" !in existingKeys) {
                runCatching {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            StepsRecord::class,
                            TimeRangeFilter.between(now.minus(Duration.ofHours(24)), now)
                        )
                    )
                    val total = resp.records.sumOf { it.count }
                    if (total > 0L) {
                        out += CheckupMetric(
                            key = "steps",
                            label = "近24h步数",
                            value = total.toString(),
                            unit = "步",
                            source = "Health Connect"
                        )
                    }
                }
            }

            if ("sleep" !in existingKeys) {
                runCatching {
                    val resp = client.readRecords(
                        ReadRecordsRequest(
                            SleepSessionRecord::class,
                            TimeRangeFilter.between(now.minus(Duration.ofHours(36)), now)
                        )
                    )
                    val latest = resp.records.maxByOrNull { it.endTime }
                    if (latest != null) {
                        val hrs = Duration.between(latest.startTime, latest.endTime).toMinutes() / 60.0
                        out += CheckupMetric(
                            key = "sleep",
                            label = "最近睡眠",
                            value = "%.1fh".format(hrs),
                            unit = "",
                            source = "Health Connect",
                            time = latest.endTime.toEpochMilli()
                        )
                    }
                }
            }

            out
        }
}
