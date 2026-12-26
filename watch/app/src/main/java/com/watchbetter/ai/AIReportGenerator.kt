package com.watchbetter.ai

import com.watchbetter.health.WatchAiConfig
import com.watchbetter.health.WatchAiReport
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.UUID
import java.util.concurrent.TimeUnit

/**
 * 手表端 Wi-Fi 直连顶级大模型兜底引擎（当手机伴侣离线且手表连 Wi-Fi 时自动接管）。
 * 单例 OkHttpClient + 强制 .use {} 关闭响应体，支持 OpenAI / DeepSeek / Gemini / Claude / 通义千问 / 豆包 / OpenRouter。
 */
object AIReportGenerator {

    private val JSON_MEDIA = "application/json; charset=utf-8".toMediaType()
    private val client: OkHttpClient by lazy {
        OkHttpClient.Builder()
            .connectTimeout(25, TimeUnit.SECONDS)
            .readTimeout(120, TimeUnit.SECONDS)
            .build()
    }

    fun generateHealthReport(reportJson: String, config: WatchAiConfig): WatchAiReport {
        val prompt = buildString {
            appendLine("你是专业健康管理与心血管/代谢顾问。以下是 Galaxy Watch 7 一键体检 JSON（已整合三星健康加密库与实时传感器）：")
            appendLine(reportJson)
            appendLine()
            appendLine("分析重点：请将实测全部核心项目纳入综合评分与多维评估，务必重点计入【压力指数(Stress)】【身体成分(体重/体脂率/骨骼肌/体水分/基础代谢)】【睡眠评分与睡眠时长】【能量得分(Energy Score)】，并结合心率/血氧/血管负荷(MAP)/抗氧化指数/夜间皮温(与基线差)/AGEs指数/环境噪音全面分析；对标记为 pending_measure（已解锁待首测）的项目切勿编造数值，可提醒用户补测。")
            if (config.customInstruction.isNotBlank()) {
                appendLine("用户备注：${config.customInstruction}")
            }
            appendLine("请用${config.language}按以下清晰结构返回（不要用 Markdown 粗体符号 **，每节 2~3 句简明易读，适合手表与图文卡片展示）：")
            appendLine("第一行：SCORE:<0-100整数>")
            appendLine("1. 心肺与血管状态")
            appendLine("2. 抗衰与代谢体成分")
            appendLine("3. 睡眠、压力与恢复评估（务必结合压力指数与睡眠/皮温分析恢复状态）")
            appendLine("4. 今日行动建议（2~3 条可执行建议，末尾一句仅供参考）")
            val remDays = config.reminderDays.coerceIn(1, 7)
            appendLine("最后另起 2~3 行输出手表极简提醒（每条必须 4~8 字，一眼看清，严禁写长句），严格按格式：REMINDER:<4-8字短事项>|${remDays}|<HH:mm>")
        }

        val url = normalizeUrl(config)
        val useAnthropic = config.providerId == "claude" ||
            url.contains("api.anthropic.com", ignoreCase = true) ||
            url.endsWith("/v1/messages", ignoreCase = true)

        val bodyJson = if (useAnthropic) {
            JSONObject().apply {
                put("model", config.model.trim())
                put("max_tokens", 1200)
                put("system", "你是专业健康分析助手。")
                put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", prompt)))
            }.toString()
        } else {
            JSONObject().apply {
                put("model", config.model.trim())
                put("max_tokens", 1200)
                put("messages", JSONArray().apply {
                    put(JSONObject().put("role", "system").put("content", "你是专业健康分析助手。"))
                    put(JSONObject().put("role", "user").put("content", prompt))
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
        }

        client.newCall(reqBuilder.build()).execute().use { resp ->
            val raw = resp.body?.string().orEmpty()
            if (!resp.isSuccessful) {
                throw IllegalStateException("API HTTP ${resp.code}: ${raw.take(120)}")
            }
            val text = extractText(raw, useAnthropic)
            val score = Regex("""(?:SCORE|健康评分|综合评分)\s*[:：]\s*(\d{1,3})""", RegexOption.IGNORE_CASE)
                .find(text)?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100) ?: -1
            val clean = text.replaceFirst(Regex("""^SCORE\s*[:：]\s*\d{1,3}\s*\r?\n?""", RegexOption.IGNORE_CASE), "").trim()
            return WatchAiReport(
                id = UUID.randomUUID().toString(),
                timestamp = System.currentTimeMillis(),
                model = "${config.providerId} · ${config.model} (手表直连)",
                score = score,
                watchSummary = clean.take(480),
                fullReport = clean
            )
        }
    }

    fun testConnection(config: WatchAiConfig): Pair<Boolean, String> {
        return try {
            val url = normalizeUrl(config)
            val useAnthropic = config.providerId == "claude" ||
                url.contains("api.anthropic.com", ignoreCase = true) ||
                url.endsWith("/v1/messages", ignoreCase = true)
            val bodyJson = if (useAnthropic) {
                JSONObject().apply {
                    put("model", config.model.trim())
                    put("max_tokens", 16)
                    put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "回复OK")))
                }.toString()
            } else {
                JSONObject().apply {
                    put("model", config.model.trim())
                    put("max_tokens", 16)
                    put("messages", JSONArray().put(JSONObject().put("role", "user").put("content", "回复OK")))
                }.toString()
            }
            val reqBuilder = Request.Builder()
                .url(url)
                .post(bodyJson.toRequestBody(JSON_MEDIA))
                .header("Content-Type", "application/json")
            if (useAnthropic) {
                reqBuilder.header("x-api-key", config.apiKey.trim()).header("anthropic-version", "2023-06-01")
            } else {
                reqBuilder.header("Authorization", "Bearer ${config.apiKey.trim()}")
            }
            val t0 = System.currentTimeMillis()
            client.newCall(reqBuilder.build()).execute().use { resp ->
                val raw = resp.body?.string().orEmpty()
                val ms = System.currentTimeMillis() - t0
                if (resp.isSuccessful) {
                    true to "直连成功 (${ms}ms)"
                } else {
                    false to "HTTP ${resp.code}: ${raw.take(48)}"
                }
            }
        } catch (t: Throwable) {
            false to "异常：${t.message?.take(48) ?: t.javaClass.simpleName}"
        }
    }

    private fun normalizeUrl(config: WatchAiConfig): String {
        val u = config.baseUrl.trim().trimEnd('/')
        if (config.providerId == "claude" || u.contains("api.anthropic.com", ignoreCase = true)) {
            return if (u.endsWith("/messages")) u else "$u/v1/messages"
        }
        return when {
            u.endsWith("/chat/completions") -> u
            u.endsWith("/v1") || u.endsWith("/v3") || u.endsWith("/openai") || u.endsWith("/compatible-mode/v1") ->
                "$u/chat/completions"
            else -> u
        }
    }

    private fun extractText(raw: String, isAnthropic: Boolean): String {
        val obj = JSONObject(raw)
        if (isAnthropic) {
            val arr = obj.optJSONArray("content")
            if (arr != null) {
                val sb = StringBuilder()
                for (i in 0 until arr.length()) {
                    val o = arr.optJSONObject(i) ?: continue
                    if (o.optString("type") == "text") sb.append(o.optString("text"))
                }
                if (sb.isNotBlank()) return sb.toString().trim()
            }
        }
        val choices = obj.optJSONArray("choices")
        val msg = choices?.optJSONObject(0)?.optJSONObject("message")
        return msg?.optString("content").orEmpty().ifBlank { msg?.optString("reasoning_content").orEmpty() }.trim()
    }
}
