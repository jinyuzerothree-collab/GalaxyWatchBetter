package com.watchbetter.watchface

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Typeface
import android.os.BatteryManager
import android.os.PowerManager
import android.service.wallpaper.WallpaperService
import android.view.SurfaceHolder
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Locale

/**
 * 极致省电专属纯黑大数字表盘：
 * - 纯正 OLED #000000 黑底（零像素点亮背光），居中超大纯白无衬线时间数字 (HH:mm)；
 * - 下方极简暗灰日期与剩余电量，仅在亮屏可见时按 ACTION_TIME_TICK（每分钟一次）重绘；
 * - 彻底移除 ACTION_BATTERY_CHANGED 高频重绘，缓存 Calendar/DateFormat，熄屏期间零绘制零唤醒。
 */
class PowerSaveDigitalWatchFaceService : WallpaperService() {

    override fun onCreateEngine(): Engine = PowerSaveEngine()

    inner class PowerSaveEngine : Engine() {

        private var receiverRegistered = false
        private var batteryPct = -1
        private var lastFrameKey = ""
        private val cal = Calendar.getInstance()
        private val dateFmt = SimpleDateFormat("M月d日 E", Locale.CHINA)

        private val timePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.WHITE
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.BOLD)
            fontFeatureSettings = "tnum"
        }

        private val subPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#8E96A0")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif", Typeface.NORMAL)
        }

        private val badgePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = Color.parseColor("#4ADE80")
            textAlign = Paint.Align.CENTER
            typeface = Typeface.create("sans-serif-medium", Typeface.NORMAL)
        }

        private val tickReceiver = object : BroadcastReceiver() {
            override fun onReceive(context: Context, intent: Intent) {
                if (intent.action == Intent.ACTION_SCREEN_OFF) return
                if (!isVisible) return
                readBatteryOnce()
                drawFrame(force = intent.action == Intent.ACTION_SCREEN_ON)
            }
        }

        override fun onVisibilityChanged(visible: Boolean) {
            super.onVisibilityChanged(visible)
            if (visible) {
                registerReceivers()
                readBatteryOnce()
                drawFrame(force = true)
            } else {
                unregisterReceivers()
            }
        }

        override fun onSurfaceChanged(holder: SurfaceHolder, format: Int, width: Int, height: Int) {
            super.onSurfaceChanged(holder, format, width, height)
            if (isVisible) drawFrame(force = true)
        }

        override fun onSurfaceRedrawNeeded(holder: SurfaceHolder) {
            super.onSurfaceRedrawNeeded(holder)
            if (isVisible) drawFrame(force = true)
        }

        override fun onDestroy() {
            unregisterReceivers()
            super.onDestroy()
        }

        private fun registerReceivers() {
            if (receiverRegistered) return
            val filter = IntentFilter().apply {
                addAction(Intent.ACTION_TIME_TICK)
                addAction(Intent.ACTION_TIME_CHANGED)
                addAction(Intent.ACTION_TIMEZONE_CHANGED)
                addAction(Intent.ACTION_SCREEN_ON)
                addAction(Intent.ACTION_SCREEN_OFF)
            }
            runCatching {
                registerReceiver(tickReceiver, filter)
                receiverRegistered = true
            }
        }

        private fun unregisterReceivers() {
            if (!receiverRegistered) return
            runCatching { unregisterReceiver(tickReceiver) }
            receiverRegistered = false
        }

        private fun readBatteryOnce() {
            runCatching {
                val bm = getSystemService(Context.BATTERY_SERVICE) as? BatteryManager
                val pct = bm?.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY) ?: -1
                if (pct in 0..100) batteryPct = pct
            }
        }

        private fun drawFrame(force: Boolean = false) {
            if (!isVisible) return
            val pm = getSystemService(Context.POWER_SERVICE) as? PowerManager
            if (pm != null && !pm.isInteractive && !force) return

            cal.timeInMillis = System.currentTimeMillis()
            val timeStr = String.format(
                Locale.US,
                "%02d:%02d",
                cal.get(Calendar.HOUR_OF_DAY),
                cal.get(Calendar.MINUTE)
            )
            val dateStr = dateFmt.format(cal.time)
            val subText = if (batteryPct in 0..100) "$dateStr · $batteryPct%" else dateStr
            val key = "$timeStr|$subText"
            if (!force && key == lastFrameKey) return

            val holder = surfaceHolder ?: return
            var canvas: Canvas? = null
            try {
                canvas = holder.lockCanvas()
                if (canvas != null) {
                    render(canvas, timeStr, subText)
                    lastFrameKey = key
                }
            } catch (_: Throwable) {
            } finally {
                if (canvas != null) {
                    runCatching { holder.unlockCanvasAndPost(canvas) }
                }
            }
        }

        private fun render(canvas: Canvas, timeStr: String, subText: String) {
            val w = canvas.width.toFloat().coerceAtLeast(1f)
            val h = canvas.height.toFloat().coerceAtLeast(1f)
            val cx = w / 2f
            val cy = h / 2f
            val minDim = minOf(w, h)

            // 1. 纯正 OLED 全黑背景
            canvas.drawColor(Color.BLACK)

            // 2. 顶部微弱省电标识
            badgePaint.textSize = minDim * 0.048f
            canvas.drawText("让你的使用更省电", cx, cy - minDim * 0.23f, badgePaint)

            // 3. 居中超大纯白时间数字 (HH:mm)
            timePaint.textSize = minDim * 0.285f
            val fm = timePaint.fontMetrics
            val timeBaseline = cy - (fm.ascent + fm.descent) * 0.5f
            canvas.drawText(timeStr, cx, timeBaseline, timePaint)

            // 4. 底部极简暗灰日期 + 电量
            subPaint.textSize = minDim * 0.064f
            canvas.drawText(subText, cx, cy + minDim * 0.25f, subPaint)
        }
    }
}
