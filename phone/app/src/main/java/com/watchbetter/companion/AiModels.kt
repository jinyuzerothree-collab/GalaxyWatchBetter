package com.watchbetter.companion

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.serialization.Serializable
import kotlinx.serialization.encodeToString
import kotlinx.serialization.json.Json
import java.util.UUID

enum class AiProviderPreset(
    val id: String,
    val displayName: String,
    val subtitle: String,
    val defaultBaseUrl: String,
    val defaultModel: String,
    val recommendedModels: List<String>,
    val isAnthropicNative: Boolean = false
) {
    DEEPSEEK(
        id = "deepseek",
        displayName = "DeepSeek",
        subtitle = "深度求索 · 性价比旗舰",
        defaultBaseUrl = "https://api.deepseek.com/v1/chat/completions",
        defaultModel = "deepseek-chat",
        recommendedModels = listOf("deepseek-chat", "deepseek-reasoner")
    ),
    OPENAI(
        id = "openai",
        displayName = "OpenAI",
        subtitle = "GPT-4o / o3 系列",
        defaultBaseUrl = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o",
        recommendedModels = listOf("gpt-4o", "gpt-4o-mini", "o3-mini")
    ),
    GEMINI(
        id = "gemini",
        displayName = "Gemini",
        subtitle = "Google 2.5 Pro / Flash",
        defaultBaseUrl = "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions",
        defaultModel = "gemini-2.5-pro",
        recommendedModels = listOf("gemini-2.5-pro", "gemini-2.5-flash")
    ),
    CLAUDE(
        id = "claude",
        displayName = "Claude",
        subtitle = "Anthropic 原生 Messages API",
        defaultBaseUrl = "https://api.anthropic.com/v1/messages",
        defaultModel = "claude-sonnet-4-20250514",
        recommendedModels = listOf("claude-sonnet-4-20250514", "claude-3-7-sonnet-20250219", "claude-3-5-haiku-20241022"),
        isAnthropicNative = true
    ),
    QWEN(
        id = "qwen",
        displayName = "通义千问",
        subtitle = "阿里云百炼兼容模式",
        defaultBaseUrl = "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions",
        defaultModel = "qwen-max",
        recommendedModels = listOf("qwen-max", "qwen-plus", "qwq-plus")
    ),
    DOUBAO(
        id = "doubao",
        displayName = "豆包 / 火山",
        subtitle = "火山方舟 Ark API",
        defaultBaseUrl = "https://ark.cn-beijing.volces.com/api/v3/chat/completions",
        defaultModel = "doubao-1-5-pro-32k-250115",
        recommendedModels = listOf("doubao-1-5-pro-32k-250115", "deepseek-r1-250120")
    ),
    OPENROUTER(
        id = "openrouter",
        displayName = "OpenRouter",
        subtitle = "一站式聚合全球顶级模型",
        defaultBaseUrl = "https://openrouter.ai/api/v1/chat/completions",
        defaultModel = "anthropic/claude-sonnet-4",
        recommendedModels = listOf("anthropic/claude-sonnet-4", "google/gemini-2.5-pro", "openai/gpt-4o", "deepseek/deepseek-r1")
    ),
    CUSTOM(
        id = "custom",
        displayName = "自定义兼容",
        subtitle = "任意 OpenAI 兼容 / 中转 / Ollama",
        defaultBaseUrl = "https://api.openai.com/v1/chat/completions",
        defaultModel = "gpt-4o",
        recommendedModels = emptyList()
    );

    companion object {
        fun byId(id: String): AiProviderPreset = entries.firstOrNull { it.id == id } ?: DEEPSEEK
    }
}

@Serializable
data class AiConfig(
    val providerId: String = AiProviderPreset.DEEPSEEK.id,
    val baseUrl: String = AiProviderPreset.DEEPSEEK.defaultBaseUrl,
    val model: String = AiProviderPreset.DEEPSEEK.defaultModel,
    val apiKey: String = "",
    val language: String = "中文",
    val autoAnalyzeOnReceive: Boolean = true,
    val customInstruction: String = "",
    val reminderDays: Int = 1,
    val autoCheckupMode: String = "daily_2"
) {
    fun preset(): AiProviderPreset = AiProviderPreset.byId(providerId)
    fun isReady(): Boolean = apiKey.isNotBlank() && baseUrl.isNotBlank() && model.isNotBlank()
}

@Serializable
data class MetricItem(
    val key: String = "",
    val label: String = "",
    val value: String = "—",
    val unit: String = "",
    val source: String = "",
    val status: String = "normal",
    val time: Long = 0L
)

@Serializable
data class HealthReportRecord(
    val id: String = UUID.randomUUID().toString(),
    val timestamp: Long = System.currentTimeMillis(),
    val device: String = "Galaxy Watch 7",
    val rawCheckupJson: String = "{}",
    val metrics: List<MetricItem> = emptyList(),
    val providerName: String = "",
    val model: String = "",
    val score: Int = -1,
    val watchSummary: String = "",
    val fullReport: String = "",
    val status: String = "pending", // pending | analyzing | done | error | shared
    val errorMessage: String = "",
    val durationMs: Long = 0L
)

@Serializable
data class WatchReportPayload(
    val id: String,
    val timestamp: Long,
    val model: String,
    val score: Int,
    val watchSummary: String,
    val fullReport: String,
    val durationMs: Long = 0L
)

@Serializable
data class WatchStatusPayload(
    val state: String,
    val message: String,
    val timestamp: Long = System.currentTimeMillis()
)

object CompanionJson {
    val json = Json {
        ignoreUnknownKeys = true
        encodeDefaults = true
        isLenient = true
    }
}

object AiConfigStore {
    private const val PREFS = "wb_companion_ai_config"
    private const val KEY_CONFIG = "config_json"

    private val _config = MutableStateFlow(AiConfig())
    val config: StateFlow<AiConfig> = _config.asStateFlow()

    fun init(context: Context) {
        val raw = context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .getString(KEY_CONFIG, null)
        if (!raw.isNullOrBlank()) {
            runCatching {
                _config.value = CompanionJson.json.decodeFromString<AiConfig>(raw)
            }
        }
    }

    fun load(context: Context): AiConfig {
        init(context)
        return _config.value
    }

    fun save(context: Context, newConfig: AiConfig) {
        _config.value = newConfig
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_CONFIG, CompanionJson.json.encodeToString(newConfig))
            .apply()
    }
}

object ReportRepository {
    private const val PREFS = "wb_companion_reports"
    private const val KEY_LIST = "reports_v1"
    private const val MAX_RECORDS = 50

    private val lock = Any()
    private val _reports = MutableStateFlow<List<HealthReportRecord>>(emptyList())
    val reports: StateFlow<List<HealthReportRecord>> = _reports.asStateFlow()

    fun init(context: Context) {
        synchronized(lock) {
            if (_reports.value.isNotEmpty()) return
            val raw = context.applicationContext
                .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString(KEY_LIST, null) ?: return
            runCatching {
                val loaded = CompanionJson.json.decodeFromString<List<HealthReportRecord>>(raw)
                    .sortedByDescending { it.timestamp }
                _reports.value = loaded
                if (loaded.isNotEmpty()) {
                    com.watchbetter.companion.hook.PhoneHookPrefs.saveReportsMirror(context, loaded)
                }
            }
        }
    }

    fun upsert(context: Context, record: HealthReportRecord) {
        synchronized(lock) {
            init(context)
            val next = _reports.value
                .filterNot { it.id == record.id }
                .toMutableList()
                .apply { add(0, record) }
                .sortedByDescending { it.timestamp }
                .take(MAX_RECORDS)
            _reports.value = next
            persistLocked(context, next)
        }
    }

    fun delete(context: Context, id: String) {
        synchronized(lock) {
            init(context)
            val next = _reports.value.filterNot { it.id == id }
            _reports.value = next
            persistLocked(context, next)
        }
    }

    fun findById(id: String): HealthReportRecord? = _reports.value.firstOrNull { it.id == id }

    private fun persistLocked(context: Context, list: List<HealthReportRecord>) {
        context.applicationContext
            .getSharedPreferences(PREFS, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_LIST, CompanionJson.json.encodeToString(list))
            .apply()
        val mirror = list.firstOrNull { it.fullReport.isNotBlank() || it.watchSummary.isNotBlank() }
        com.watchbetter.companion.hook.PhoneHookPrefs.saveLatestReportMirror(context, mirror)
        com.watchbetter.companion.hook.PhoneHookPrefs.saveReportsMirror(context, list)
    }
}
