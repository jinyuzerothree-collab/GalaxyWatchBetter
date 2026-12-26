package com.watchbetter.ui

import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.drawable.Drawable
import kotlin.math.min

/**
 * 100% 对齐三星健康 6.30 原生「扁平柔化风（Soft-Flat Silhouette）」图标规范：
 * - 无圆形底托、无 3D 高光、无拟物阴影、无描边；
 * - 单一纯色高饱和柔和填充 + 饱满圆角轮廓 + 至多 1~2 处干净透明负空间镂空；
 * - 手表三星健康首页列表、全屏测量引导页、结果列表及双小组件全链路完全统一。
 */
object SoftFlatIcons {

    // 与三星健康原生色板精确协调：体脂 #12CB6B / 心率 #FA5918 / 睡眠 #5D6DFF / 抗氧化 #3C94FF / 血管 #FC864D
    const val COLOR_CHECKUP_MINT = 0xFF12CB7A.toInt()
    const val COLOR_REPORT_TEAL = 0xFF14C6A4.toInt()
    const val COLOR_NOISE_BLUE = 0xFF33B5FF.toInt()
    const val COLOR_NOISE_SAFE = 0xFF12CB7A.toInt()
    const val COLOR_NOISE_WARN = 0xFFF5A623.toInt()
    const val COLOR_NOISE_LOUD = 0xFFFF5A36.toInt()

    const val COLOR_HR = 0xFFFA5918.toInt()
    const val COLOR_SPO2 = 0xFF2E9BFF.toInt()
    const val COLOR_VASCULAR = 0xFFFC864D.toInt()
    const val COLOR_ANTIOXIDANT = 0xFF3C94FF.toInt()
    const val COLOR_SKIN_TEMP = 0xFFFF7849.toInt()
    const val COLOR_AGES = 0xFF9B6BFF.toInt()
    const val COLOR_ENERGY = 0xFF3A82F6.toInt()
    const val COLOR_SLEEP = 0xFF5D6DFF.toInt()
    const val COLOR_STRESS = 0xFFF5A623.toInt()
    const val COLOR_BIA = 0xFF12CB6B.toInt()
    const val COLOR_STEPS = 0xFF18C964.toInt()
    const val COLOR_WATER = 0xFF38BDF8.toInt()
    const val COLOR_BP_ECG = 0xFFEF4444.toInt()

    fun fullBodyCheckupDrawable(color: Int = COLOR_CHECKUP_MINT): Drawable =
        FullBodyCheckupDrawable(color)

    fun checkupReportDrawable(color: Int = COLOR_REPORT_TEAL): Drawable =
        CheckupReportDrawable(color)

    fun noiseMonitorDrawable(color: Int = COLOR_NOISE_BLUE): Drawable =
        NoiseMonitorDrawable(color)

    fun colorForNoiseDb(db: Float): Int = when {
        db >= 85f -> COLOR_NOISE_LOUD
        db >= 70f -> COLOR_NOISE_WARN
        db >= 55f -> COLOR_NOISE_SAFE
        else -> COLOR_NOISE_BLUE
    }

    fun metricFlatDrawable(key: String): Drawable = MetricFlatDrawable(key)

    /**
     * 在给定矩形区域内绘制三星健康风格「全身体检」扁平柔化人形图标（透明底、无圆框、圆润全身轮廓 + 胸口柔和脉搏负空间镂空）。
     */
    fun drawFullBodySilhouette(
        canvas: Canvas,
        left: Float,
        top: Float,
        size: Float,
        color: Int = COLOR_CHECKUP_MINT,
        withChestCutout: Boolean = true
    ) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        val s = size / 48f
        canvas.translate(left, top)
        canvas.scale(s, s)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }

        // 1) 圆润悬浮头部
        canvas.drawCircle(24f, 9.2f, 5.1f, fillPaint)

        // 2) 柔和饱满全身剪影（一体流线肩臂 + 躯干 + 微收圆润双腿，复刻三星柔化几何比例）
        val body = Path().apply {
            // 颈肩顶弧
            moveTo(15.6f, 16.4f)
            quadTo(24f, 15.0f, 32.4f, 16.4f)
            // 右肩与微微自然外展的圆润右臂
            cubicTo(36.2f, 17.1f, 38.9f, 19.6f, 40.0f, 23.6f)
            cubicTo(40.7f, 26.2f, 39.2f, 28.4f, 36.8f, 28.4f)
            cubicTo(35.0f, 28.4f, 33.8f, 27.2f, 33.1f, 25.0f)
            lineTo(31.8f, 22.0f)
            // 右侧躯干与圆润右腿
            lineTo(31.3f, 30.8f)
            lineTo(32.0f, 40.6f)
            cubicTo(32.1f, 42.9f, 30.3f, 44.6f, 28.0f, 44.6f)
            cubicTo(25.9f, 44.6f, 24.7f, 43.1f, 24.7f, 40.8f)
            // 腿间简洁柔化圆角负空间缺口（致敬三星 ic_bc_new 底部胶囊缺口语言）
            lineTo(24.7f, 33.6f)
            cubicTo(24.7f, 32.8f, 23.3f, 32.8f, 23.3f, 33.6f)
            lineTo(23.3f, 40.8f)
            // 左腿圆底
            cubicTo(23.3f, 43.1f, 22.1f, 44.6f, 20.0f, 44.6f)
            cubicTo(17.7f, 44.6f, 15.9f, 42.9f, 16.0f, 40.6f)
            lineTo(16.7f, 30.8f)
            lineTo(16.2f, 22.0f)
            // 左臂圆端
            lineTo(14.9f, 25.0f)
            cubicTo(14.2f, 27.2f, 13.0f, 28.4f, 11.2f, 28.4f)
            cubicTo(8.8f, 28.4f, 7.3f, 26.2f, 8.0f, 23.6f)
            cubicTo(9.1f, 19.6f, 11.8f, 17.1f, 15.6f, 16.4f)
            close()
        }
        canvas.drawPath(body, fillPaint)

        // 3) 胸口一笔简洁透明负空间心电柔波（让图标与普通体脂/能量一眼区分，保持纯扁平无描边）
        if (withChestCutout) {
            val cutPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
                style = Paint.Style.STROKE
                strokeWidth = 2.45f
                strokeCap = Paint.Cap.ROUND
                strokeJoin = Paint.Join.ROUND
                xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
            }
            val wave = Path().apply {
                moveTo(18.0f, 24.6f)
                lineTo(20.6f, 24.6f)
                lineTo(22.3f, 21.1f)
                lineTo(24.7f, 27.8f)
                lineTo(26.7f, 23.2f)
                lineTo(28.0f, 24.6f)
                lineTo(30.0f, 24.6f)
            }
            canvas.drawPath(wave, cutPaint)
        }

        canvas.restoreToCount(save)
    }

    /**
     * 三星健康风格「查看报告」扁平柔化文档图标（纯单色圆润卡片剪影 + 透明负空间勾选与摘要条）。
     */
    fun drawReportSilhouette(
        canvas: Canvas,
        left: Float,
        top: Float,
        size: Float,
        color: Int = COLOR_REPORT_TEAL
    ) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        val s = size / 48f
        canvas.translate(left, top)
        canvas.scale(s, s)

        val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        // 顶部柔和夹头 + 饱满圆角报告卡
        canvas.drawRoundRect(RectF(17.5f, 5.2f, 30.5f, 11.2f), 3.0f, 3.0f, fillPaint)
        canvas.drawRoundRect(RectF(9.5f, 8.2f, 38.5f, 43.0f), 8.2f, 8.2f, fillPaint)

        val cutStroke = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.0f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        // 上部清晰圆角勾选（代表体检评估完成）
        val check = Path().apply {
            moveTo(17.4f, 20.8f)
            lineTo(22.0f, 25.4f)
            lineTo(30.8f, 16.6f)
        }
        canvas.drawPath(check, cutStroke)

        // 下部两条柔化圆角摘要横杠
        val cutBar = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawRoundRect(RectF(16.0f, 30.2f, 32.0f, 33.1f), 1.5f, 1.5f, cutBar)
        canvas.drawRoundRect(RectF(16.0f, 35.4f, 26.8f, 38.3f), 1.5f, 1.5f, cutBar)

        canvas.restoreToCount(save)
    }

    /**
     * 各项生理指标的三星健康扁平柔化兜底图标（当某指标如皮温/血压/ECG在当前进程无独立原生资源时自动接管，风格完全一致）。
     */
    fun drawMetricFlatIcon(canvas: Canvas, left: Float, top: Float, size: Float, key: String) {
        val k = key.lowercase()
        when {
            k.contains("temp") -> drawThermometerFlat(canvas, left, top, size, COLOR_SKIN_TEMP)
            k.contains("heart") || k.contains("hr") -> drawHeartFlat(canvas, left, top, size, COLOR_HR)
            k.contains("spo2") || k.contains("oxygen") -> drawDropletFlat(canvas, left, top, size, COLOR_SPO2)
            k.contains("vascular") || k.contains("bp") || k.contains("ecg") -> drawPulseShieldFlat(canvas, left, top, size, COLOR_VASCULAR)
            k.contains("antioxidant") -> drawMetaballFlat(canvas, left, top, size, COLOR_ANTIOXIDANT)
            k.contains("sleep") -> drawMoonFlat(canvas, left, top, size, COLOR_SLEEP)
            k.contains("stress") -> drawWaveFlat(canvas, left, top, size, COLOR_STRESS)
            k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("bia") || k.contains("bmr") ->
                drawScaleDialFlat(canvas, left, top, size, COLOR_BIA)
            k.contains("step") || k.contains("activity") || k.contains("exercise") ->
                drawStepsFlat(canvas, left, top, size, COLOR_STEPS)
            k.contains("ages") -> drawSparkFlat(canvas, left, top, size, COLOR_AGES)
            k.contains("water") -> drawDropletFlat(canvas, left, top, size, COLOR_WATER)
            else -> drawFullBodySilhouette(canvas, left, top, size, COLOR_CHECKUP_MINT, withChestCutout = false)
        }
    }

    fun accentColorForMetric(key: String): Int {
        val k = key.lowercase()
        return when {
            k.contains("heart") || k.contains("hr") -> COLOR_HR
            k.contains("spo2") || k.contains("oxygen") -> COLOR_SPO2
            k.contains("vascular") -> COLOR_VASCULAR
            k.contains("bp") || k.contains("ecg") -> COLOR_BP_ECG
            k.contains("antioxidant") -> COLOR_ANTIOXIDANT
            k.contains("temp") -> COLOR_SKIN_TEMP
            k.contains("ages") -> COLOR_AGES
            k.contains("energy") || k.contains("vital") -> COLOR_ENERGY
            k.contains("sleep") -> COLOR_SLEEP
            k.contains("stress") -> COLOR_STRESS
            k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("bia") || k.contains("bmr") -> COLOR_BIA
            k.contains("step") || k.contains("activity") || k.contains("exercise") -> COLOR_STEPS
            k.contains("water") -> COLOR_WATER
            else -> COLOR_CHECKUP_MINT
        }
    }

    private fun drawThermometerFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawRoundRect(RectF(18.5f, 6.5f, 29.5f, 32f), 5.5f, 5.5f, p)
        canvas.drawCircle(24f, 33.5f, 8.8f, p)
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawRoundRect(RectF(22.2f, 12.2f, 25.8f, 29.5f), 1.8f, 1.8f, cut)
        canvas.drawCircle(24f, 33.5f, 3.3f, cut)
        canvas.restoreToCount(save)
    }

    private fun drawHeartFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val heart = Path().apply {
            moveTo(24f, 40.2f)
            cubicTo(12.2f, 32.6f, 6.8f, 25.0f, 6.8f, 17.8f)
            cubicTo(6.8f, 11.4f, 11.8f, 7.2f, 17.4f, 7.2f)
            cubicTo(20.6f, 7.2f, 22.9f, 8.8f, 24f, 10.8f)
            cubicTo(25.1f, 8.8f, 27.4f, 7.2f, 30.6f, 7.2f)
            cubicTo(36.2f, 7.2f, 41.2f, 11.4f, 41.2f, 17.8f)
            cubicTo(41.2f, 25.0f, 35.8f, 32.6f, 24f, 40.2f)
            close()
        }
        canvas.drawPath(heart, p)
        canvas.restore()
    }

    private fun drawDropletFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val drop = Path().apply {
            moveTo(24f, 6.5f)
            cubicTo(24f, 6.5f, 37.5f, 21.0f, 37.5f, 29.2f)
            cubicTo(37.5f, 36.8f, 31.5f, 42.0f, 24f, 42.0f)
            cubicTo(16.5f, 42.0f, 10.5f, 36.8f, 10.5f, 29.2f)
            cubicTo(10.5f, 21.0f, 24f, 6.5f, 24f, 6.5f)
            close()
        }
        canvas.drawPath(drop, p)
        canvas.restore()
    }

    private fun drawPulseShieldFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val shield = Path().apply {
            moveTo(24f, 6.5f)
            cubicTo(31f, 6.5f, 37.5f, 9.2f, 39.2f, 11.6f)
            lineTo(39.2f, 24.4f)
            cubicTo(39.2f, 33.4f, 32.2f, 39.5f, 24f, 42.2f)
            cubicTo(15.8f, 39.5f, 8.8f, 33.4f, 8.8f, 24.4f)
            lineTo(8.8f, 11.6f)
            cubicTo(10.5f, 9.2f, 17f, 6.5f, 24f, 6.5f)
            close()
        }
        canvas.drawPath(shield, p)
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 3.0f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        val wave = Path().apply {
            moveTo(14.5f, 24.5f)
            lineTo(18.5f, 24.5f)
            lineTo(21.2f, 17.5f)
            lineTo(25.2f, 30.2f)
            lineTo(28.5f, 21.8f)
            lineTo(30.4f, 24.5f)
            lineTo(33.8f, 24.5f)
        }
        canvas.drawPath(wave, cut)
        canvas.restoreToCount(save)
    }

    private fun drawMetaballFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(18.8f, 29.2f, 11.2f, p)
        canvas.drawCircle(31.5f, 16.5f, 7.6f, p)
        canvas.drawCircle(25.4f, 22.6f, 6.4f, p)
        canvas.restore()
    }

    private fun drawMoonFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(24f, 24.5f, 15.8f, p)
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawCircle(31.2f, 17.2f, 12.6f, cut)
        canvas.restoreToCount(save)
    }

    private fun drawWaveFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            this.color = color
            style = Paint.Style.STROKE
            strokeWidth = 5.4f
            strokeCap = Paint.Cap.ROUND
            strokeJoin = Paint.Join.ROUND
        }
        val path = Path().apply {
            moveTo(9f, 27f)
            cubicTo(14f, 13f, 20f, 13f, 24f, 24f)
            cubicTo(28f, 35f, 34f, 35f, 39f, 21f)
        }
        canvas.drawPath(path, p)
        canvas.restore()
    }

    private fun drawScaleDialFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val dial = Path().apply {
            moveTo(9.0f, 15.5f)
            quadTo(24f, 6.2f, 39.0f, 15.5f)
            quadTo(41.5f, 17.2f, 40.5f, 20.5f)
            lineTo(35.0f, 37.5f)
            quadTo(34.0f, 40.5f, 30.5f, 40.5f)
            lineTo(17.5f, 40.5f)
            quadTo(14.0f, 40.5f, 13.0f, 37.5f)
            lineTo(7.5f, 20.5f)
            quadTo(6.5f, 17.2f, 9.0f, 15.5f)
            close()
        }
        canvas.drawPath(dial, p)
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR)
        }
        canvas.drawRoundRect(RectF(22.2f, 25.0f, 25.8f, 42.0f), 1.8f, 1.8f, cut)
        canvas.restoreToCount(save)
    }

    private fun drawStepsFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawRoundRect(RectF(11.5f, 10f, 21.5f, 26.5f), 5.2f, 5.2f, p)
        canvas.drawCircle(16.5f, 32.0f, 4.4f, p)
        canvas.drawRoundRect(RectF(26.5f, 16.5f, 36.5f, 33.0f), 5.2f, 5.2f, p)
        canvas.drawCircle(31.5f, 38.2f, 4.4f, p)
        canvas.restore()
    }

    private fun drawSparkFlat(canvas: Canvas, left: Float, top: Float, size: Float, color: Int) {
        canvas.save()
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val star = Path().apply {
            moveTo(24f, 7f)
            quadTo(26.2f, 21.8f, 41f, 24f)
            quadTo(26.2f, 26.2f, 24f, 41f)
            quadTo(21.8f, 26.2f, 7f, 24f)
            quadTo(21.8f, 21.8f, 24f, 7f)
            close()
        }
        canvas.drawPath(star, p)
        canvas.restore()
    }

    private class FullBodyCheckupDrawable(private val color: Int) : Drawable() {
        override fun getIntrinsicWidth(): Int = 96
        override fun getIntrinsicHeight(): Int = 96
        override fun draw(canvas: Canvas) {
            val b = bounds
            val sz = min(b.width(), b.height()).toFloat().coerceAtLeast(1f)
            val l = b.left + (b.width() - sz) * 0.5f
            val t = b.top + (b.height() - sz) * 0.5f
            drawFullBodySilhouette(canvas, l, t, sz, color, withChestCutout = true)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class CheckupReportDrawable(private val color: Int) : Drawable() {
        override fun getIntrinsicWidth(): Int = 96
        override fun getIntrinsicHeight(): Int = 96
        override fun draw(canvas: Canvas) {
            val b = bounds
            val sz = min(b.width(), b.height()).toFloat().coerceAtLeast(1f)
            val l = b.left + (b.width() - sz) * 0.5f
            val t = b.top + (b.height() - sz) * 0.5f
            drawReportSilhouette(canvas, l, t, sz, color)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    /**
     * 三星健康 2026 听力健康风格「环境噪音」扁平柔化声波图标（纯单色圆润耳朵/声波剪影 + 两条柔化分贝波纹，零圆框）。
     */
    fun drawNoiseMonitorSilhouette(
        canvas: Canvas,
        left: Float,
        top: Float,
        size: Float,
        color: Int = COLOR_NOISE_BLUE
    ) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        val s = size / 48f
        canvas.translate(left, top)
        canvas.scale(s, s)

        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            this.color = color
        }
        // 五根对称柔化律动音频柱（高度渐变，纯扁平圆胶囊，与三星听力健康卡片风格一致）
        canvas.drawRoundRect(RectF(6.5f, 18.5f, 11.7f, 29.5f), 2.6f, 2.6f, p)
        canvas.drawRoundRect(RectF(14.0f, 11.5f, 19.2f, 36.5f), 2.6f, 2.6f, p)
        canvas.drawRoundRect(RectF(21.4f, 6.5f, 26.6f, 41.5f), 2.6f, 2.6f, p)
        canvas.drawRoundRect(RectF(28.8f, 13.5f, 34.0f, 34.5f), 2.6f, 2.6f, p)
        canvas.drawRoundRect(RectF(36.3f, 19.5f, 41.5f, 28.5f), 2.6f, 2.6f, p)

        canvas.restoreToCount(save)
    }

    private class NoiseMonitorDrawable(private val color: Int) : Drawable() {
        override fun draw(canvas: Canvas) {
            val b = bounds
            val sz = min(b.width(), b.height()).toFloat().coerceAtLeast(1f)
            val l = b.left + (b.width() - sz) * 0.5f
            val t = b.top + (b.height() - sz) * 0.5f
            drawNoiseMonitorSilhouette(canvas, l, t, sz, color)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }

    private class MetricFlatDrawable(private val key: String) : Drawable() {
        override fun draw(canvas: Canvas) {
            val b = bounds
            val sz = min(b.width(), b.height()).toFloat().coerceAtLeast(1f)
            val l = b.left + (b.width() - sz) * 0.5f
            val t = b.top + (b.height() - sz) * 0.5f
            drawMetricFlatIcon(canvas, l, t, sz, key)
        }
        override fun setAlpha(alpha: Int) = Unit
        override fun setColorFilter(colorFilter: ColorFilter?) = Unit
        @Deprecated("Deprecated in Java")
        override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
    }
}
