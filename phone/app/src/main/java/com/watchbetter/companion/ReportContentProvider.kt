package com.watchbetter.companion

import android.content.ContentProvider
import android.content.ContentValues
import android.database.Cursor
import android.net.Uri
import android.os.Bundle
import org.json.JSONArray
import org.json.JSONObject

/**
 * 只读体检报告跨进程提供器（供手机端三星健康 Hook 实时拉取手表端体检报告）。
 * 严格只暴露体检报告摘要与实测指标，绝不暴露 API Key 或任何模型凭据。
 */
class ReportContentProvider : ContentProvider() {

    override fun onCreate(): Boolean = true

    override fun call(method: String, arg: String?, extras: Bundle?): Bundle {
        val out = Bundle()
        val ctx = context ?: return out
        ReportRepository.init(ctx)
        val records = ReportRepository.reports.value
            .filter { it.fullReport.isNotBlank() || it.watchSummary.isNotBlank() || it.metrics.isNotEmpty() }

        when (method) {
            "get_latest" -> {
                if (CompanionLinkService.hasBluetoothConnectPermission(ctx)) {
                    runCatching {
                        CompanionLinkService.startSafely(ctx)
                        LinkHub.start(ctx)
                        LinkHub.wakeAndConnectNow()
                    }
                }
                val first = records.firstOrNull()
                if (first != null) {
                    out.putString("data", recordToJson(first).toString())
                }
            }
            "get_all" -> {
                if (CompanionLinkService.hasBluetoothConnectPermission(ctx)) {
                    runCatching {
                        CompanionLinkService.startSafely(ctx)
                        LinkHub.start(ctx)
                        LinkHub.wakeAndConnectNow()
                    }
                }
                val arr = JSONArray()
                records.take(15).forEach { arr.put(recordToJson(it)) }
                out.putString("data", arr.toString())
            }
            "remote_start_checkup" -> {
                if (CompanionLinkService.hasBluetoothConnectPermission(ctx)) {
                    runCatching {
                        CompanionLinkService.startSafely(ctx)
                        LinkHub.start(ctx)
                    }
                }
                val connectedNow = LinkHub.sendRemoteStartCheckup()
                android.util.Log.i("WBCompanion/Provider", "remote_start_checkup -> connected_now=$connectedNow")
                out.putBoolean("ok", true)
                out.putBoolean("connected_now", connectedNow)
            }
        }
        return out
    }

    private fun recordToJson(r: HealthReportRecord): JSONObject {
        val mArr = JSONArray()
        for (m in r.metrics) {
            mArr.put(JSONObject().apply {
                put("key", m.key)
                put("label", m.label)
                put("value", m.value)
                put("unit", m.unit)
                put("source", m.source)
                put("status", m.status)
            })
        }
        val modelLabel = listOf(r.providerName, r.model).filter { it.isNotBlank() }.joinToString(" · ")
        return JSONObject().apply {
            put("id", r.id)
            put("timestamp", r.timestamp)
            put("device", r.device)
            put("model", modelLabel)
            put("score", r.score)
            put("watchSummary", r.watchSummary)
            put("fullReport", r.fullReport)
            put("status", r.status)
            put("metrics", mArr)
        }
    }

    override fun query(
        uri: Uri,
        projection: Array<out String>?,
        selection: String?,
        selectionArgs: Array<out String>?,
        sortOrder: String?
    ): Cursor? = null

    override fun getType(uri: Uri): String? = null
    override fun insert(uri: Uri, values: ContentValues?): Uri? = null
    override fun delete(uri: Uri, selection: String?, selectionArgs: Array<out String>?): Int = 0
    override fun update(uri: Uri, values: ContentValues?, selection: String?, selectionArgs: Array<out String>?): Int = 0
}
