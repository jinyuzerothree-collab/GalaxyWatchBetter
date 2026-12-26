package com.watchbetter.companion.ui

import android.content.Context
import android.content.Intent
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PorterDuff
import android.graphics.PorterDuffXfermode
import android.graphics.RectF
import android.graphics.Typeface
import android.net.Uri
import android.view.View
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 手机端与手表端 100% 视觉一致的三星健康「扁平柔化风」图标、图表与深链引擎：
 * 1. 纯扁平柔化「全身体检」无圆框全身人形剪影 & 全指标原生色板图标；
 * 2. 五维健康雷达图（心肺 / 血管代谢 / 抗衰免疫 / 睡眠节律 / 活力压力）；
 * 3. 生理指标健康参考区间可视化条形图；
 * 4. 经过三星健康 6.30 / 7.1 实包核验的 `samsunghealth://shealth.samsung.com/deepLink?...` 原位跳转路由表。
 */
object PhoneVisualAssets {

    const val COLOR_CHECKUP_MINT = 0xFF12CB7A.toInt()
    const val COLOR_REPORT_TEAL = 0xFF14C6A4.toInt()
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

    const val SHEALTH_PHONE_PKG = "com.sec.android.app.shealth"
    const val SHM_PHONE_PKG = "com.samsung.android.shealthmonitor"

    data class MetricDisplayInfo(
        val key: String,
        val label: String,
        val value: String,
        val unit: String = "",
        val status: String = "normal"
    )

    data class DimensionScore(
        val name: String,
        val score: Int, // 0..100
        val color: Int
    )

    data class RangeBand(
        val position: Float, // 0f..1f
        val idealStart: Float,
        val idealEnd: Float,
        val lowLabel: String,
        val highLabel: String,
        val statusLabel: String,
        val isNormal: Boolean
    )

    /**
     * 经三星健康原包实测核验的手机端原位 Deep-Link 路由表：
     * 点按报告中任意数据卡片或文内引用胶囊，直接跳转到三星健康对应原数据曲线页。
     */
    fun phoneDeepLinkForMetric(key: String, label: String = ""): String? {
        val k = "$key $label".lowercase()
        return when {
            k.contains("heart") || k.contains("hr") || k.contains("心率") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.heartrate&action=view&destination=track"
            k.contains("spo2") || k.contains("oxygen") || k.contains("血氧") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.spo2&action=view&destination=track"
            k.contains("vascular") || k.contains("血管") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.vascular_load&action=view&destination=main&v_s=6.30"
            k.contains("antioxidant") || k.contains("抗氧化") || k.contains("类胡萝卜素") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.antioxidant&action=view&destination=main"
            k.contains("ages") || k.contains("糖化") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.age&action=view&destination=main&v_s=6.27"
            k.contains("energy") || k.contains("vital") || k.contains("能量") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.vitality&action=view&destination=main"
            k.contains("sleep") || k.contains("睡眠") || k.contains("skin_temp") || k.contains("皮温") || k.contains("体温") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.sleep&action=view&destination=track"
            k.contains("stress") || k.contains("压力") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.stress&action=view&destination=track"
            k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("bmr") || k.contains("bia") || k.contains("体脂") || k.contains("体重") || k.contains("骨骼肌") || k.contains("成分") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.weight&action=view&destination=track"
            k.contains("step") || k.contains("步数") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.pedometer&action=view&destination=track"
            k.contains("activity") || k.contains("活动") || k.contains("卡路里") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.daily_activity&action=view&destination=today"
            k.contains("exercise") || k.contains("运动") || k.contains("锻炼") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.exercise&action=view&destination=trend&caller=watch"
            k.contains("water") || k.contains("饮水") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.water&action=view&destination=track"
            k.contains("bp") || k.contains("血压") ->
                "samsunghealth://shealth.samsung.com/deepLink?sc_id=tracker.bloodpressure&action=view&destination=track"
            k.contains("ecg") || k.contains("心电") ->
                "shm://launch"
            else -> null
        }
    }

    fun openPhoneMetricDeepLink(ctx: Context, key: String, label: String = ""): Boolean {
        val uri = phoneDeepLinkForMetric(key, label) ?: return false
        return runCatching {
            if (uri == "shm://launch") {
                val launch = ctx.packageManager.getLaunchIntentForPackage(SHM_PHONE_PKG) ?: return false
                launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(launch)
                true
            } else {
                val intent = Intent(Intent.ACTION_VIEW, Uri.parse(uri)).apply {
                    `package` = SHEALTH_PHONE_PKG
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                ctx.startActivity(intent)
                true
            }
        }.getOrDefault(false)
    }

    fun accentColorForMetric(key: String, label: String = ""): Int {
        val k = "$key $label".lowercase()
        return when {
            k.contains("heart") || k.contains("hr") || k.contains("心率") -> COLOR_HR
            k.contains("spo2") || k.contains("oxygen") || k.contains("血氧") -> COLOR_SPO2
            k.contains("vascular") || k.contains("血管") -> COLOR_VASCULAR
            k.contains("bp") || k.contains("ecg") || k.contains("血压") || k.contains("心电") -> COLOR_BP_ECG
            k.contains("antioxidant") || k.contains("抗氧化") -> COLOR_ANTIOXIDANT
            k.contains("temp") || k.contains("皮温") || k.contains("体温") -> COLOR_SKIN_TEMP
            k.contains("ages") || k.contains("糖化") -> COLOR_AGES
            k.contains("energy") || k.contains("vital") || k.contains("能量") -> COLOR_ENERGY
            k.contains("sleep") || k.contains("睡眠") -> COLOR_SLEEP
            k.contains("stress") || k.contains("压力") -> COLOR_STRESS
            k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("bia") || k.contains("bmr") || k.contains("体脂") || k.contains("骨骼肌") || k.contains("体重") -> COLOR_BIA
            k.contains("step") || k.contains("activity") || k.contains("exercise") || k.contains("步") || k.contains("运动") -> COLOR_STEPS
            k.contains("water") || k.contains("水") -> COLOR_WATER
            else -> COLOR_CHECKUP_MINT
        }
    }

    /** 根据实测数值计算该指标在健康参考带中的归一化位置（用于手机报告可视化条形图） */
    fun computeRangeBand(key: String, label: String, rawValue: String, status: String): RangeBand? {
        if (status == "pending_measure") return null
        val num = Regex("""-?\d+(\.\d+)?""").find(rawValue)?.value?.toFloatOrNull() ?: return null
        val k = "$key $label".lowercase()
        return when {
            k.contains("heart") || k.contains("hr") || k.contains("心率") -> {
                val pos = ((num - 40f) / 80f).coerceIn(0.05f, 0.95f)
                val ok = num in 52f..95f
                RangeBand(pos, 0.18f, 0.68f, "40", "120 bpm", if (ok) "正常" else if (num < 52f) "偏缓" else "偏快", ok)
            }
            k.contains("spo2") || k.contains("oxygen") || k.contains("血氧") -> {
                val pos = ((num - 88f) / 12f).coerceIn(0.05f, 0.98f)
                val ok = num >= 95f
                RangeBand(pos, 0.58f, 1.0f, "88%", "100%", if (ok) "理想" else "偏低", ok)
            }
            k.contains("temp") || k.contains("皮温") || k.contains("体温") -> {
                val pos = ((num - 33f) / 6f).coerceIn(0.05f, 0.95f)
                val ok = num in 34.5f..37.2f
                RangeBand(pos, 0.25f, 0.70f, "33°C", "39°C", if (ok) "稳定" else "波动", ok)
            }
            k.contains("stress") || k.contains("压力") -> {
                val pos = (num / 100f).coerceIn(0.05f, 0.95f)
                val ok = num <= 55f
                RangeBand(pos, 0.0f, 0.55f, "放松", "高压", if (ok) "平稳" else "偏高", ok)
            }
            k.contains("antioxidant") || k.contains("抗氧化") -> {
                val pos = (num / 100f).coerceIn(0.05f, 0.95f)
                val ok = num >= 60f
                RangeBand(pos, 0.60f, 1.0f, "偏低", "充沛", if (ok) "充足" else "待提升", ok)
            }
            k.contains("energy") || k.contains("vital") || k.contains("能量") -> {
                val pos = (num / 100f).coerceIn(0.05f, 0.95f)
                val ok = num >= 70f
                RangeBand(pos, 0.70f, 1.0f, "疲惫", "充沛", if (ok) "良好" else "需恢复", ok)
            }
            k.contains("body_fat") || k.contains("体脂") -> {
                val pos = ((num - 8f) / 30f).coerceIn(0.05f, 0.95f)
                val ok = num in 12f..24f
                RangeBand(pos, 0.14f, 0.54f, "8%", "38%", if (ok) "标准" else if (num < 12f) "偏低" else "偏高", ok)
            }
            k.contains("sleep") || k.contains("睡眠") -> {
                val hours = if (num > 24f) num / 60f else num
                val pos = ((hours - 3f) / 7f).coerceIn(0.05f, 0.95f)
                val ok = hours in 6.5f..9.0f
                RangeBand(pos, 0.50f, 0.86f, "3h", "10h", if (ok) "充足" else "偏短", ok)
            }
            k.contains("step") || k.contains("步") -> {
                val pos = (num / 12000f).coerceIn(0.05f, 0.98f)
                val ok = num >= 6000f
                RangeBand(pos, 0.50f, 1.0f, "0", "1.2万步", if (ok) "达标" else "偏少", ok)
            }
            else -> {
                val ok = status == "normal"
                RangeBand(if (ok) 0.72f else 0.36f, 0.45f, 0.90f, "偏低", "良好", if (ok) "正常" else "关注", ok)
            }
        }
    }

    /** 根据实测列表与总分自动生成五维健康雷达图数据 */
    fun computeFiveDimensions(overallScore: Int, metrics: List<MetricDisplayInfo>): List<DimensionScore> {
        val base = if (overallScore in 30..100) overallScore else 82
        fun dimScore(matcher: (String) -> Boolean, fallbackDelta: Int): Int {
            val matched = metrics.filter { it.status != "pending_measure" && matcher("${it.key} ${it.label}".lowercase()) }
            if (matched.isEmpty()) return (base + fallbackDelta).coerceIn(48, 96)
            var sum = 0
            for (m in matched) {
                val band = computeRangeBand(m.key, m.label, m.value, m.status)
                sum += when {
                    m.status == "alert" -> 54
                    m.status == "warn" -> 68
                    band != null && !band.isNormal -> 72
                    else -> (base + 4).coerceIn(76, 96)
                }
            }
            return (sum / matched.size).coerceIn(42, 98)
        }

        return listOf(
            DimensionScore("心肺功能", dimScore({ it.contains("heart") || it.contains("hr") || it.contains("spo2") || it.contains("resp") || it.contains("心率") || it.contains("血氧") || it.contains("呼吸") }, 3), COLOR_HR),
            DimensionScore("血管抗衰", dimScore({ it.contains("vascular") || it.contains("bp") || it.contains("antioxidant") || it.contains("ages") || it.contains("血管") || it.contains("抗氧化") || it.contains("糖化") }, -1), COLOR_VASCULAR),
            DimensionScore("身体成分", dimScore({ it.contains("body") || it.contains("fat") || it.contains("muscle") || it.contains("weight") || it.contains("bmr") || it.contains("bia") || it.contains("体脂") || it.contains("体重") || it.contains("骨骼肌") || it.contains("体水分") }, 0), COLOR_BIA),
            DimensionScore("睡眠恢复", dimScore({ it.contains("sleep") || it.contains("temp") || it.contains("睡眠") || it.contains("皮温") }, 1), COLOR_SLEEP),
            DimensionScore("能量活力", dimScore({ it.contains("energy") || it.contains("vital") || it.contains("stress") || it.contains("step") || it.contains("activity") || it.contains("能量") || it.contains("压力") || it.contains("步") || it.contains("运动") }, 2), COLOR_ENERGY)
        )
    }

    /** 扫描某段报告正文提及到的实测指标，生成文内可点击跳转原位的数据引用标签 */
    fun matchCitedMetrics(sectionText: String, metrics: List<MetricDisplayInfo>): List<MetricDisplayInfo> {
        val t = sectionText.lowercase()
        val matched = ArrayList<MetricDisplayInfo>()
        val seenKeys = HashSet<String>()
        for (m in metrics) {
            if (phoneDeepLinkForMetric(m.key, m.label) == null) continue
            val k = "${m.key} ${m.label}".lowercase()
            val hit = when {
                (k.contains("heart") || k.contains("hr") || k.contains("心率")) && (t.contains("心率") || t.contains("bpm") || t.contains("心肺")) -> true
                (k.contains("spo2") || k.contains("血氧")) && (t.contains("血氧") || t.contains("spo2") || t.contains("氧饱和")) -> true
                (k.contains("vascular") || k.contains("血管")) && (t.contains("血管") || t.contains("动脉") || t.contains("心肺")) -> true
                (k.contains("antioxidant") || k.contains("抗氧化")) && (t.contains("抗氧化") || t.contains("类胡萝卜素") || t.contains("抗衰")) -> true
                (k.contains("ages") || k.contains("糖化")) && (t.contains("age") || t.contains("糖化")) -> true
                (k.contains("temp") || k.contains("皮温")) && (t.contains("皮温") || t.contains("体温") || t.contains("温度")) -> true
                (k.contains("sleep") || k.contains("睡眠")) && (t.contains("睡眠") || t.contains("作息") || t.contains("恢复")) -> true
                (k.contains("stress") || k.contains("压力")) && (t.contains("压力") || t.contains("放松") || t.contains("焦虑")) -> true
                (k.contains("energy") || k.contains("能量")) && (t.contains("能量") || t.contains("hrv") || t.contains("恢复")) -> true
                (k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("体脂") || k.contains("体重") || k.contains("骨骼肌")) && (t.contains("体成分") || t.contains("体脂") || t.contains("体重") || t.contains("骨骼肌") || t.contains("代谢")) -> true
                (k.contains("step") || k.contains("步")) && (t.contains("步数") || t.contains("运动") || t.contains("活动")) -> true
                (k.contains("bp") || k.contains("血压")) && t.contains("血压") -> true
                else -> false
            }
            if (hit && seenKeys.add(m.key.ifBlank { m.label })) {
                matched.add(m)
                if (matched.size >= 4) break
            }
        }
        return matched
    }

    // ---------- 纯扁平柔化矢量绘制（与手表 SoftFlatIcons 像素级同源） ----------

    fun drawFullBodySilhouette(canvas: Canvas, left: Float, top: Float, size: Float, color: Int = COLOR_CHECKUP_MINT) {
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)

        val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        canvas.drawCircle(24f, 9.2f, 5.1f, fill)
        val body = Path().apply {
            moveTo(15.6f, 16.4f)
            quadTo(24f, 15.0f, 32.4f, 16.4f)
            cubicTo(36.2f, 17.1f, 38.9f, 19.6f, 40.0f, 23.6f)
            cubicTo(40.7f, 26.2f, 39.2f, 28.4f, 36.8f, 28.4f)
            cubicTo(35.0f, 28.4f, 33.8f, 27.2f, 33.1f, 25.0f)
            lineTo(31.8f, 22.0f)
            lineTo(31.3f, 30.8f)
            lineTo(32.0f, 40.6f)
            cubicTo(32.1f, 42.9f, 30.3f, 44.6f, 28.0f, 44.6f)
            cubicTo(25.9f, 44.6f, 24.7f, 43.1f, 24.7f, 40.8f)
            lineTo(24.7f, 33.6f)
            cubicTo(24.7f, 32.8f, 23.3f, 32.8f, 23.3f, 33.6f)
            lineTo(23.3f, 40.8f)
            cubicTo(23.3f, 43.1f, 22.1f, 44.6f, 20.0f, 44.6f)
            cubicTo(17.7f, 44.6f, 15.9f, 42.9f, 16.0f, 40.6f)
            lineTo(16.7f, 30.8f)
            lineTo(16.2f, 22.0f)
            lineTo(14.9f, 25.0f)
            cubicTo(14.2f, 27.2f, 13.0f, 28.4f, 11.2f, 28.4f)
            cubicTo(8.8f, 28.4f, 7.3f, 26.2f, 8.0f, 23.6f)
            cubicTo(9.1f, 19.6f, 11.8f, 17.1f, 15.6f, 16.4f)
            close()
        }
        canvas.drawPath(body, fill)

        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply {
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
        canvas.drawPath(wave, cut)
        canvas.restoreToCount(save)
    }

    fun drawMetricFlatIcon(canvas: Canvas, left: Float, top: Float, size: Float, key: String, label: String = "") {
        val k = "$key $label".lowercase()
        val color = accentColorForMetric(key, label)
        val save = canvas.saveLayer(left, top, left + size, top + size, null)
        canvas.translate(left, top)
        canvas.scale(size / 48f, size / 48f)
        val p = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color }
        val cut = Paint(Paint.ANTI_ALIAS_FLAG).apply { xfermode = PorterDuffXfermode(PorterDuff.Mode.CLEAR) }

        when {
            k.contains("heart") || k.contains("hr") || k.contains("心率") -> {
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
            }
            k.contains("spo2") || k.contains("oxygen") || k.contains("血氧") || k.contains("water") || k.contains("水") -> {
                val drop = Path().apply {
                    moveTo(24f, 6.5f)
                    cubicTo(24f, 6.5f, 37.5f, 21.0f, 37.5f, 29.2f)
                    cubicTo(37.5f, 36.8f, 31.5f, 42.0f, 24f, 42.0f)
                    cubicTo(16.5f, 42.0f, 10.5f, 36.8f, 10.5f, 29.2f)
                    cubicTo(10.5f, 21.0f, 24f, 6.5f, 24f, 6.5f)
                    close()
                }
                canvas.drawPath(drop, p)
            }
            k.contains("temp") || k.contains("皮温") || k.contains("体温") -> {
                canvas.drawRoundRect(RectF(18.5f, 6.5f, 29.5f, 32f), 5.5f, 5.5f, p)
                canvas.drawCircle(24f, 33.5f, 8.8f, p)
                canvas.drawRoundRect(RectF(22.2f, 12.2f, 25.8f, 29.5f), 1.8f, 1.8f, cut)
                canvas.drawCircle(24f, 33.5f, 3.3f, cut)
            }
            k.contains("sleep") || k.contains("睡眠") -> {
                canvas.drawCircle(24f, 24.5f, 15.8f, p)
                canvas.drawCircle(31.2f, 17.2f, 12.6f, cut)
            }
            k.contains("antioxidant") || k.contains("抗氧化") -> {
                canvas.drawCircle(18.8f, 29.2f, 11.2f, p)
                canvas.drawCircle(31.5f, 16.5f, 7.6f, p)
                canvas.drawCircle(25.4f, 22.6f, 6.4f, p)
            }
            k.contains("body") || k.contains("fat") || k.contains("muscle") || k.contains("weight") || k.contains("bia") || k.contains("bmr") || k.contains("体脂") || k.contains("体重") || k.contains("骨骼肌") -> {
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
                canvas.drawRoundRect(RectF(22.2f, 25.0f, 25.8f, 42.0f), 1.8f, 1.8f, cut)
            }
            k.contains("stress") || k.contains("压力") -> {
                p.style = Paint.Style.STROKE
                p.strokeWidth = 5.4f
                p.strokeCap = Paint.Cap.ROUND
                val wave = Path().apply {
                    moveTo(9f, 27f)
                    cubicTo(14f, 13f, 20f, 13f, 24f, 24f)
                    cubicTo(28f, 35f, 34f, 35f, 39f, 21f)
                }
                canvas.drawPath(wave, p)
            }
            k.contains("step") || k.contains("activity") || k.contains("exercise") || k.contains("步") || k.contains("运动") -> {
                canvas.drawRoundRect(RectF(11.5f, 10f, 21.5f, 26.5f), 5.2f, 5.2f, p)
                canvas.drawCircle(16.5f, 32.0f, 4.4f, p)
                canvas.drawRoundRect(RectF(26.5f, 16.5f, 36.5f, 33.0f), 5.2f, 5.2f, p)
                canvas.drawCircle(31.5f, 38.2f, 4.4f, p)
            }
            k.contains("vascular") || k.contains("血管") || k.contains("bp") || k.contains("ecg") || k.contains("血压") || k.contains("心电") -> {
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
                cut.style = Paint.Style.STROKE
                cut.strokeWidth = 3.0f
                cut.strokeCap = Paint.Cap.ROUND
                cut.strokeJoin = Paint.Join.ROUND
                val w = Path().apply {
                    moveTo(14.5f, 24.5f)
                    lineTo(18.5f, 24.5f)
                    lineTo(21.2f, 17.5f)
                    lineTo(25.2f, 30.2f)
                    lineTo(28.5f, 21.8f)
                    lineTo(30.4f, 24.5f)
                    lineTo(33.8f, 24.5f)
                }
                canvas.drawPath(w, cut)
            }
            else -> {
                canvas.restoreToCount(save)
                drawFullBodySilhouette(canvas, left, top, size, color)
                return
            }
        }
        canvas.restoreToCount(save)
    }

    // ---------- 原生 View 控件（供 PhoneSHealthHooks 页内报告零依赖渲染） ----------

    class FullBodyIconView(ctx: Context, private val tint: Int = COLOR_CHECKUP_MINT) : View(ctx) {
        override fun onDraw(canvas: Canvas) {
            val sz = min(width, height).toFloat().coerceAtLeast(1f)
            drawFullBodySilhouette(canvas, (width - sz) * 0.5f, (height - sz) * 0.5f, sz, tint)
        }
    }

    class MetricIconView(ctx: Context, private val key: String, private val label: String = "") : View(ctx) {
        override fun onDraw(canvas: Canvas) {
            val sz = min(width, height).toFloat().coerceAtLeast(1f)
            drawMetricFlatIcon(canvas, (width - sz) * 0.5f, (height - sz) * 0.5f, sz, key, label)
        }
    }

    /** 五维健康雷达图（纯 Canvas，One UI 明暗自适应） */
    class HealthRadarChartView(
        ctx: Context,
        private val dimensions: List<DimensionScore>,
        private val isDark: Boolean
    ) : View(ctx) {
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 1.2f * resources.displayMetrics.density
            color = if (isDark) Color.argb(46, 255, 255, 255) else Color.argb(26, 20, 30, 40)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = if (isDark) Color.argb(68, 18, 203, 122) else Color.argb(54, 18, 203, 122)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeWidth = 2.4f * resources.displayMetrics.density
            strokeJoin = Paint.Join.ROUND
            color = COLOR_CHECKUP_MINT
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 11.5f * resources.displayMetrics.density
            typeface = Typeface.DEFAULT_BOLD
            color = if (isDark) Color.rgb(232, 236, 240) else Color.rgb(34, 38, 44)
        }
        private val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            textSize = 10.5f * resources.displayMetrics.density
            color = if (isDark) Color.rgb(120, 232, 178) else Color.rgb(16, 150, 92)
        }
        private val path = Path()

        override fun onDraw(canvas: Canvas) {
            if (dimensions.size < 3) return
            val dp = resources.displayMetrics.density
            val cx = width * 0.5f
            val cy = height * 0.52f
            val maxR = min(width * 0.34f, height * 0.36f)
            val n = dimensions.size

            // 1) 四层同心正五边形网格 + 轴线
            for (ring in 1..4) {
                val r = maxR * (ring / 4f)
                path.reset()
                for (i in 0 until n) {
                    val a = -PI / 2.0 + i * (2.0 * PI / n)
                    val x = cx + (r * cos(a)).toFloat()
                    val y = cy + (r * sin(a)).toFloat()
                    if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
                }
                path.close()
                canvas.drawPath(path, gridPaint)
            }
            for (i in 0 until n) {
                val a = -PI / 2.0 + i * (2.0 * PI / n)
                canvas.drawLine(cx, cy, cx + (maxR * cos(a)).toFloat(), cy + (maxR * sin(a)).toFloat(), gridPaint)
            }

            // 2) 数据多边形填充与描边
            path.reset()
            for (i in 0 until n) {
                val frac = (dimensions[i].score.coerceIn(15, 100) / 100f)
                val a = -PI / 2.0 + i * (2.0 * PI / n)
                val x = cx + (maxR * frac * cos(a)).toFloat()
                val y = cy + (maxR * frac * sin(a)).toFloat()
                if (i == 0) path.moveTo(x, y) else path.lineTo(x, y)
            }
            path.close()
            canvas.drawPath(path, fillPaint)
            canvas.drawPath(path, strokePaint)

            // 3) 顶点高亮圆点 + 五维标题与分值
            for (i in 0 until n) {
                val d = dimensions[i]
                val frac = (d.score.coerceIn(15, 100) / 100f)
                val a = -PI / 2.0 + i * (2.0 * PI / n)
                val vx = cx + (maxR * frac * cos(a)).toFloat()
                val vy = cy + (maxR * frac * sin(a)).toFloat()
                dotPaint.color = d.color
                canvas.drawCircle(vx, vy, 3.8f * dp, dotPaint)

                val lx = cx + ((maxR + 24f * dp) * cos(a)).toFloat()
                val ly = cy + ((maxR + 20f * dp) * sin(a)).toFloat()
                canvas.drawText(d.name, lx, ly, labelPaint)
                canvas.drawText("${d.score}分", lx, ly + 13f * dp, scorePaint)
            }
        }
    }

    /** 指标健康参考区间条形图（直观展示实测值位于偏低/理想绿带/偏高位置） */
    class MetricRangeBarView(
        ctx: Context,
        private val band: RangeBand,
        private val accentColor: Int,
        private val isDark: Boolean
    ) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(38, 255, 255, 255) else Color.argb(24, 15, 23, 42)
        }
        private val idealPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.argb(95, 18, 203, 122) else Color.argb(85, 18, 203, 122)
        }
        private val dotBorderPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (isDark) Color.rgb(23, 23, 26) else Color.WHITE
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            color = if (band.isNormal) COLOR_CHECKUP_MINT else accentColor
        }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val dp = resources.displayMetrics.density
            val h = height.toFloat()
            val cy = h * 0.5f
            val barH = 5.5f * dp
            val pad = 5f * dp
            val barW = (width - pad * 2f).coerceAtLeast(10f)

            rect.set(pad, cy - barH * 0.5f, pad + barW, cy + barH * 0.5f)
            canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, trackPaint)

            rect.set(
                pad + barW * band.idealStart.coerceIn(0f, 1f),
                cy - barH * 0.5f,
                pad + barW * band.idealEnd.coerceIn(0f, 1f),
                cy + barH * 0.5f
            )
            canvas.drawRoundRect(rect, barH * 0.5f, barH * 0.5f, idealPaint)

            val mx = pad + barW * band.position.coerceIn(0.03f, 0.97f)
            canvas.drawCircle(mx, cy, 5.4f * dp, dotBorderPaint)
            canvas.drawCircle(mx, cy, 3.8f * dp, dotPaint)
        }
    }
}
