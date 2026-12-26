package com.watchbetter.companion

import android.util.Log
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/**
 * 手机端多模型 AI 健康分析引擎。
 * - 全局单例 OkHttpClient，所有响应强制 .use {} 关闭，杜绝连接池与流泄漏；
 * - 原生兼容 OpenAI / DeepSeek / Gemini / 通义千问 / 豆包 / OpenRouter 以及 Anthropic Claude Messages API；
 * - 自动解析综合健康评分（0-100）、手表圆屏精炼版摘要（<=320字）与手机端完整 Markdown 长报告。
 */
object AiEngine {

    private const val TAG = "WBCompanion/AiEngine"
    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()

    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .writeTimeout(30, TimeUnit.SECONDS)
            .build()
    }

    data class AnalysisResult(
        val score: Int,
        val watchSummary: String,
        val fullReport: String,
        val modelUsed: String,
        val latencyMs: Long
    )

    data class TestResult(
        val ok: Boolean,
        val latencyMs: Long,
        val message: String
    )

    fun parseCheckupSnapshot(rawJson: String): Pair<String, List<MetricItem>> {
        return try {
            val root = JSONObject(rawJson)
            val device = root.optString("device", "Galaxy Watch 7").ifBlank { "Galaxy Watch 7" }
            val arr = root.optJSONArray("items") ?: JSONArray()
            val out = mutableListOf<MetricItem>()
            for (i in 0 until arr.length()) {
                val o = arr.optJSONObject(i) ?: continue
                out += MetricItem(
                    key = o.optString("key", ""),
                    label = o.optString("label", "指标"),
                    value = o.optString("value", "—"),
                    unit = o.optString("unit", ""),
                    source = o.optString("source", ""),
                    status = o.optString("status", "normal"),
                    time = o.optLong("time", 0L)
                )
            }
            device to out
        } catch (_: Throwable) {
            "Galaxy Watch 7" to emptyList()
        }
    }

    fun buildPrompt(rawCheckupJson: String, config: AiConfig): String {
        val (device, metrics) = parseCheckupSnapshot(rawCheckupJson)
        val measured = metrics.filter { it.status != "pending_measure" }
        val pending = metrics.filter { it.status == "pending_measure" }
        return buildString {
            appendLine("你是一名严谨、亲切的专业健康管理与心血管/代谢运动医学顾问。")
            appendLine("以下是用户从智能手表（$device）三星健康加密库与实时传感器采集的全身体检数据：")
            if (measured.isNotEmpty()) {
                appendLine("【实测数据】")
                for (m in measured) {
                    val src = if (m.source.isNotBlank()) " [${m.source}]" else ""
                    val warn = if (m.status == "warn" || m.status == "alert") " (需关注)" else ""
                    appendLine("- ${m.label}: ${m.value}${if (m.unit.isNotBlank()) " ${m.unit}" else ""}$src$warn")
                }
            } else {
                appendLine(rawCheckupJson)
            }
            if (pending.isNotEmpty()) {
                appendLine()
                appendLine("【已解锁但暂无历史实测记录的高阶指标（切勿编造数值，可在建议中提醒用户按需补测）】")
                for (m in pending) {
                    appendLine("- ${m.label}: ${m.value}")
                }
            }
            appendLine()
            appendLine("重点分析维度（凡有实测数据请务必逐一结合生理意义解读，并计入综合 0-100 评分）：")
            appendLine("1) 心肺与血管：实时/静息心率、血氧、睡眠呼吸率、血管负荷（Vascular Load / MAP 相对基线压力）、心脏健康分；")
            appendLine("2) 身体成分与代谢抗衰：身体成分（体重/体脂率/骨骼肌/体水分/基础代谢 BMR，必计入评分）、抗氧化指数（皮肤类胡萝卜素）、AGEs 糖化终末产物指数；")
            appendLine("3) 睡眠、压力与能量恢复：压力指数（Stress，必分析自律神经与负荷水平）、睡眠评分（Sleep Score，必计入评分）与睡眠时长、能量得分（Energy Score / HRV 恢复度，必计入评分）、夜间皮肤温度（及与基线偏差）、今日步数与环境噪音。")
            appendLine()
            if (config.customInstruction.isNotBlank()) {
                appendLine("用户附加背景/要求：${config.customInstruction.trim()}")
                appendLine()
            }
            appendLine("请严格用${config.language}返回以下结构化格式（不要套代码块）：")
            appendLine("第一行必须为：SCORE:<0-100整数>（例如 SCORE:86，仅依据实测数据客观评分）")
            appendLine("第二部分以 【手表精简摘要】 开头：控制在 180-280 字内，分段简洁概括综合状态、压力指数、重点高阶指标表现（血管负荷/抗氧化/皮温/AGEs/心率血氧等）与 2 条立刻能做的建议，适合手表圆屏快速阅读。")
            appendLine("第三部分以 【深度健康报告】 开头：按「1. 心肺与血管负荷评估」「2. 抗氧化/AGEs/皮温与体成分解读」「3. 睡眠恢复、压力水平与潜在风险提示」「4. 饮食/运动/作息行动清单」展开详细分析（550-950 字），末尾注明本报告仅供参考，不替代医疗诊断。")
            val remDays = config.reminderDays.coerceIn(1, 7)
            appendLine("最后另起 2~3 行输出手表极简提醒（每条必须 4~8 字，一眼看清，严禁写长句），严格按格式：REMINDER:<4-8字短事项>|${remDays}|<HH:mm>")
        }
    }

    suspend fun analyzeCheckup(rawCheckupJson: String, config: AiConfig): AnalysisResult =
        withContext(Dispatchers.IO) {
            require(config.isReady()) { "请先在「模型」页填写 API Key、地址和模型名" }
            val start = System.currentTimeMillis()
            val prompt = buildPrompt(rawCheckupJson, config)
            val text = invokeLlm(
                config = config,
                systemPrompt = "你是一位专业的数字健康分析助手，回答客观、克制、条理清晰。",
                userPrompt = prompt,
                maxTokens = 1600
            )
            val latency = System.currentTimeMillis() - start
            val parsed = parseStructuredOutput(text)
            AnalysisResult(
                score = parsed.first,
                watchSummary = parsed.second,
                fullReport = parsed.third,
                modelUsed = config.model,
                latencyMs = latency
            )
        }

    suspend fun testConnection(config: AiConfig): TestResult = withContext(Dispatchers.IO) {
        if (!config.isReady()) {
            return@withContext TestResult(false, 0L, "请先填写 API Key、接口地址和模型名")
        }
        val start = System.currentTimeMillis()
        try {
            val reply = invokeLlm(
                config = config,
                systemPrompt = "Reply briefly.",
                userPrompt = "请仅回复：连接正常",
                maxTokens = 32
            )
            val latency = System.currentTimeMillis() - start
            TestResult(true, latency, "连通成功（${latency}ms）：${reply.trim().take(36)}")
        } catch (t: Throwable) {
            val latency = System.currentTimeMillis() - start
            Log.w(TAG, "testConnection failed", t)
            TestResult(false, latency, t.message ?: t.toString())
        }
    }

    private fun invokeLlm(
        config: AiConfig,
        systemPrompt: String,
        userPrompt: String,
        maxTokens: Int
    ): String {
        val url = normalizeEndpoint(config)
        val useAnthropic = config.preset().isAnthropicNative ||
            url.contains("api.anthropic.com", ignoreCase = true) ||
            url.endsWith("/v1/messages", ignoreCase = true)

        val bodyJson = if (useAnthropic) {
            JSONObject().apply {
                put("model", config.model.trim())
                put("max_tokens", maxTokens)
                put("system", systemPrompt)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                })
            }.toString()
        } else {
            JSONObject().apply {
                put("model", config.model.trim())
                put("max_tokens", maxTokens)
                put("messages", JSONArray().apply {
                    put(JSONObject().apply {
                        put("role", "system")
                        put("content", systemPrompt)
                    })
                    put(JSONObject().apply {
                        put("role", "user")
                        put("content", userPrompt)
                    })
                })
            }.toString()
        }

        val reqBuilder = Request.Builder()
            .url(url)
            .post(bodyJson.toRequestBody(JSON_MEDIA))
            .header("Content-Type", "application/json")

        if (useAnthropic) {
            reqBuilder
                .header("x-api-key", config.apiKey.trim())
                .header("anthropic-version", "2023-06-01")
        } else {
            reqBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
            if (url.contains("openrouter.ai", ignoreCase = true)) {
                reqBuilder.header("HTTP-Referer", "https://watchbetter.local")
                reqBuilder.header("X-Title", "WatchBetter Companion")
            }
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                val snippet = raw.replace('\n', ' ').take(220)
                throw IllegalStateException("HTTP ${resp.code}: $snippet")
            }
            return extractAssistantText(raw, useAnthropic)
        }
    }

    private fun normalizeEndpoint(config: AiConfig): String {
        val trimmed = config.baseUrl.trim().trimEnd('/')
        if (config.preset().isAnthropicNative || trimmed.contains("api.anthropic.com", ignoreCase = true)) {
            return if (trimmed.endsWith("/messages")) trimmed else "$trimmed/v1/messages"
        }
        return when {
            trimmed.endsWith("/chat/completions") -> trimmed
            trimmed.endsWith("/v1") || trimmed.endsWith("/v3") || trimmed.endsWith("/openai") || trimmed.endsWith("/compatible-mode/v1") ->
                "$trimmed/chat/completions"
            else -> trimmed
        }
    }

    private fun extractAssistantText(raw: String, isAnthropic: Boolean): String {
        val obj = JSONObject(raw)
        if (isAnthropic) {
            val contentArr = obj.optJSONArray("content")
            if (contentArr != null) {
                val sb = StringBuilder()
                for (i in 0 until contentArr.length()) {
                    val item = contentArr.optJSONObject(i) ?: continue
                    if (item.optString("type") == "text") {
                        sb.append(item.optString("text"))
                    }
                }
                if (sb.isNotBlank()) return sb.toString().trim()
            }
        }
        val choices = obj.optJSONArray("choices")
        if (choices != null && choices.length() > 0) {
            val msg = choices.optJSONObject(0)?.optJSONObject("message")
            val content = msg?.optString("content").orEmpty().trim()
            if (content.isNotEmpty()) return content
            val reasoning = msg?.optString("reasoning_content").orEmpty().trim()
            if (reasoning.isNotEmpty()) return reasoning
        }
        throw IllegalStateException("模型返回格式无法解析：${raw.take(180)}")
    }

    private fun parseStructuredOutput(rawText: String): Triple<Int, String, String> {
        val text = rawText.trim()
        val scoreRegex = Regex("""(?:SCORE|健康评分|综合评分)\s*[:：]\s*(\d{1,3})""", RegexOption.IGNORE_CASE)
        val score = scoreRegex.find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100) ?: -1

        val cleaned = text.replaceFirst(Regex("""^SCORE\s*[:：]\s*\d{1,3}\s*\r?\n?""", RegexOption.IGNORE_CASE), "").trim()
        val watchIdx = cleaned.indexOf("【手表精简摘要】")
        val fullIdx = cleaned.indexOf("【深度健康报告】")

        val watchSummary = when {
            watchIdx >= 0 && fullIdx > watchIdx ->
                cleaned.substring(watchIdx + "【手表精简摘要】".length, fullIdx).trim()
            watchIdx >= 0 ->
                cleaned.substring(watchIdx + "【手表精简摘要】".length).trim().take(360)
            else -> cleaned.take(360)
        }
        val fullReport = when {
            fullIdx >= 0 -> cleaned.substring(fullIdx + "【深度健康报告】".length).trim()
            else -> cleaned
        }
        return Triple(score, watchSummary, fullReport)
    }
}
