package com.watchbetter.ui

import android.content.Context
import android.os.Build
import com.watchbetter.health.CheckupMetric
import com.watchbetter.health.CheckupSnapshot
import com.watchbetter.health.HealthDataReader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * 协程化无竞态体检采集引擎：
 * 全链路纳入实时心率、红外皮温、血管负荷、抗氧化指数、AGEs 指数、能量分、完整 BIA 体成分、血氧、呼吸率、睡眠与压力。
 */
object CheckupRunner {

    suspend fun runFullCheckup(
        context: Context,
        onProgress: (status: String, collected: List<CheckupMetric>) -> Unit
    ): CheckupSnapshot {
        val reader = HealthDataReader(context.applicationContext)
        val collected = mutableListOf<CheckupMetric>()

        withContext(Dispatchers.Main) {
            onProgress("读取三星健康（含血管负荷/抗氧化/皮温/AGEs）...", collected.toList())
        }
        val shealthMetrics = reader.readFromSamsungHealth()
        collected.addAll(shealthMetrics)
        withContext(Dispatchers.Main) {
            onProgress(
                if (shealthMetrics.isNotEmpty()) "已读三星健康 ${shealthMetrics.size} 项，正在实测心率与皮温..."
                else "正在调用手表传感器实测心率与皮温...",
                collected.toList()
            )
        }

        val liveHr = reader.measureLiveHeartRate(timeoutMs = 10_000L)
        if (liveHr != null) {
            collected.add(0, liveHr)
            withContext(Dispatchers.Main) {
                onProgress("实测心率 ${liveHr.value} bpm，检测皮温与 Health Connect...", collected.toList())
            }
        }

        val liveSkinTemp = reader.measureLiveSkinTemperature(timeoutMs = 3_000L)
        if (liveSkinTemp != null) {
            collected.add(if (liveHr != null) 1 else 0, liveSkinTemp)
            withContext(Dispatchers.Main) {
                onProgress("实测皮温 ${liveSkinTemp.value}°C，补齐 Health Connect...", collected.toList())
            }
        } else if (liveHr == null) {
            withContext(Dispatchers.Main) {
                onProgress("正在补齐 Health Connect 数据...", collected.toList())
            }
        }

        val existingKeys = collected.map { it.key }.toSet()
        val hcMetrics = reader.readFromHealthConnect(existingKeys)
        collected.addAll(hcMetrics)

        // 把已解锁但暂无历史记录的高阶 Watch 8/Ultra 指标透明呈现，便于用户直达三星健康补测
        val afterKeys = collected.map { it.key }.toSet()
        val pendingUnlocked = reader.buildUnlockedPendingPlaceholders(afterKeys)
        collected.addAll(pendingUnlocked)

        val measuredCount = collected.count { it.status != "pending_measure" }
        if (measuredCount == 0 && collected.isEmpty()) {
            collected += CheckupMetric(
                key = "notice",
                label = "数据提示",
                value = "未读到指标",
                unit = "",
                source = "请授予传感器权限并在 LSPosed 勾选三星健康",
                status = "warn"
            )
        }

        val snapshot = CheckupSnapshot(
            type = "watch_checkup",
            device = "${Build.MODEL} (Galaxy Watch)",
            time = System.currentTimeMillis(),
            items = collected.toList()
        )
        withContext(Dispatchers.Main) {
            onProgress("采集完毕：实测 $measuredCount 项（共 ${snapshot.items.size} 项）", snapshot.items)
        }
        return snapshot
    }
}
