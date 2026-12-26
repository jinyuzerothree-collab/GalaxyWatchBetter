package com.watchbetter.companion

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast

/**
 * 外部 AI App 分享发射台（ChatGPT / 豆包 / DeepSeek App 等 → 分享 → 推送健康报告到手表）。
 * 修复冷启动丢报告与 Activity 泄漏问题：立即持久化到 ReportRepository，并在有蓝牙权限时拉起服务投递。
 */
class ShareInletActivity : Activity() {

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val text = intent?.takeIf { it.action == Intent.ACTION_SEND }
            ?.getStringExtra(Intent.EXTRA_TEXT)
            ?.trim()
            .orEmpty()

        if (text.isNotEmpty()) {
            ReportRepository.init(this)
            val record = HealthReportRecord(
                providerName = "外部分享",
                model = "外部 AI App",
                score = extractScore(text),
                watchSummary = text.take(360),
                fullReport = text,
                status = "shared"
            )
            ReportRepository.upsert(this, record)
            CompanionLinkService.startSafely(this)
            LinkHub.sendReport(
                WatchReportPayload(
                    id = record.id,
                    timestamp = record.timestamp,
                    model = "外部 AI 分享",
                    score = record.score,
                    watchSummary = record.watchSummary,
                    fullReport = record.fullReport
                )
            )
            Toast.makeText(
                this,
                if (LinkHub.isConnected()) "已推送健康报告到手表" else "已保存报告，手表连上后自动送达",
                Toast.LENGTH_SHORT
            ).show()
        }
        finish()
    }

    private fun extractScore(text: String): Int {
        val m = Regex("""(?:SCORE|健康评分|综合评分)\s*[:：]\s*(\d{1,3})""", RegexOption.IGNORE_CASE).find(text)
        return m?.groupValues?.getOrNull(1)?.toIntOrNull()?.coerceIn(0, 100) ?: -1
    }
}
