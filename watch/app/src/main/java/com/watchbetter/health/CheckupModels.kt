package com.watchbetter.health

import kotlinx.serialization.Serializable

@Serializable
data class CheckupMetric(
    val key: String,
    val label: String,
    val value: String,
    val unit: String = "",
    val source: String = "",
    val status: String = "normal", // normal | warn | alert
    val time: Long = System.currentTimeMillis()
)

@Serializable
data class CheckupSnapshot(
    val type: String = "watch_checkup",
    val device: String = android.os.Build.MODEL,
    val time: Long = System.currentTimeMillis(),
    val items: List<CheckupMetric> = emptyList()
)

@Serializable
data class WatchAiReport(
    val id: String = "",
    val timestamp: Long = System.currentTimeMillis(),
    val model: String = "",
    val score: Int = -1,
    val watchSummary: String = "",
    val fullReport: String = "",
    val durationMs: Long = 0L
)

@Serializable
data class WatchStatusNotice(
    val state: String = "",
    val message: String = "",
    val timestamp: Long = System.currentTimeMillis()
)

@Serializable
data class WatchAiConfig(
    val providerId: String = "deepseek",
    val baseUrl: String = "https://api.deepseek.com/v1/chat/completions",
    val model: String = "deepseek-chat",
    val apiKey: String = "",
    val language: String = "中文",
    val autoAnalyzeOnReceive: Boolean = true,
    val customInstruction: String = "",
    val reminderDays: Int = 1,
    val autoCheckupMode: String = "daily_2"
) {
    fun isReady(): Boolean = apiKey.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()
}
