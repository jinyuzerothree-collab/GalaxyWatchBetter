package com.watchbetter.companion

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent

object Notifications {

    private const val CHANNEL_SERVICE = "wb_companion_service"
    private const val CHANNEL_REPORT = "wb_companion_report"
    private const val CHANNEL_OPEN_ON_PHONE = "wb_companion_open_on_phone"
    private const val NOTIF_OPEN_ON_PHONE_ID = 2999

    fun ensureChannels(context: Context) {
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (nm.getNotificationChannel(CHANNEL_SERVICE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_SERVICE,
                    "Galaxy WatchBetter 手表链路",
                    NotificationManager.IMPORTANCE_LOW
                ).apply {
                    description = "保持与 Galaxy Watch 7 的体检报告蓝牙通道"
                }
            )
        }
        if (nm.getNotificationChannel(CHANNEL_REPORT) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_REPORT,
                    "全身体检报告",
                    NotificationManager.IMPORTANCE_DEFAULT
                ).apply {
                    description = "手表体检完成后的健康报告通知"
                }
            )
        }
        if (nm.getNotificationChannel(CHANNEL_OPEN_ON_PHONE) == null) {
            nm.createNotificationChannel(
                NotificationChannel(
                    CHANNEL_OPEN_ON_PHONE,
                    "手表在手机上显示",
                    NotificationManager.IMPORTANCE_HIGH
                ).apply {
                    description = "响应手表「在手机上显示」按钮并直达三星健康体检页"
                }
            )
        }
    }

    /** 兜底高优先级弹窗/横幅通知：当 HyperOS 限制后台静默弹出界面时，自动全屏唤起或顶部一键直达三星健康体检页 */
    fun notifyOpenReportOnPhone(context: Context, targetIntent: Intent) {
        ensureChannels(context)
        val pi = PendingIntent.getActivity(
            context,
            NOTIF_OPEN_ON_PHONE_ID,
            targetIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            val builder = Notification.Builder(context, CHANNEL_OPEN_ON_PHONE)
                .setSmallIcon(android.R.drawable.ic_dialog_info)
                .setContentTitle("在手机三星健康查看体检报告")
                .setContentText("点击立即打开全身体检报告页")
                .setCategory(Notification.CATEGORY_CALL)
                .setContentIntent(pi)
                .setFullScreenIntent(pi, true)
                .setAutoCancel(true)
                .setTimeoutAfter(12_000L)
            nm.notify(NOTIF_OPEN_ON_PHONE_ID, builder.build())
        } catch (_: Throwable) {
        }
    }

    fun foreground(context: Context, subtitle: String = "正在监听 Galaxy Watch 体检连接"): Notification {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context, 0,
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        return Notification.Builder(context, CHANNEL_SERVICE)
            .setSmallIcon(android.R.drawable.stat_sys_data_bluetooth)
            .setContentTitle("Galaxy WatchBetter")
            .setContentText(subtitle)
            .setContentIntent(openIntent)
            .setOngoing(true)
            .build()
    }

    fun notifyCalendarSync(context: Context, title: String, body: String) {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            2888,
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            nm.notify(
                2888,
                Notification.Builder(context, CHANNEL_REPORT)
                    .setSmallIcon(android.R.drawable.ic_menu_my_calendar)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(Notification.BigTextStyle().bigText(body))
                    .setContentIntent(openIntent)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }

    fun notifyReportReady(context: Context, record: HealthReportRecord) {
        ensureChannels(context)
        val openIntent = PendingIntent.getActivity(
            context,
            record.id.hashCode(),
            Intent(context, MainActivity::class.java)
                .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP or Intent.FLAG_ACTIVITY_CLEAR_TOP)
                .putExtra(MainActivity.EXTRA_OPEN_REPORT_ID, record.id),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        val title = if (record.score >= 0) {
            "全身体检报告已生成 · 评分 ${record.score}"
        } else if (record.status == "error") {
            "全身体检分析未完成（点此重试或分享）"
        } else {
            "收到手表体检数据 · 点此查看"
        }
        val body = when {
            record.watchSummary.isNotBlank() -> record.watchSummary.take(120)
            record.errorMessage.isNotBlank() -> record.errorMessage.take(120)
            else -> "点击进入 Galaxy WatchBetter 查看完整指标与报告"
        }
        val nm = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        try {
            nm.notify(
                2000 + (record.id.hashCode() and 0x3FF),
                Notification.Builder(context, CHANNEL_REPORT)
                    .setSmallIcon(android.R.drawable.ic_dialog_info)
                    .setContentTitle(title)
                    .setContentText(body)
                    .setStyle(Notification.BigTextStyle().bigText(body))
                    .setContentIntent(openIntent)
                    .setAutoCancel(true)
                    .build()
            )
        } catch (_: SecurityException) {
        }
    }
}
