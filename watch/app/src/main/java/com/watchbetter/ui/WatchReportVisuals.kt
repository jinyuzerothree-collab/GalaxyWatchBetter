package com.watchbetter.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.view.View
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.unit.dp
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.min
import kotlin.math.sin

/**
 * 手表端全身体检「图文并茂」视觉分析与图表引擎（与手机端 PhoneVisualAssets 100% 同源算法）：
 * - 同时服务于：
 *   1) 三星健康页内原生报告弹窗 (`InAppCheckupUi.showReportDialog`) — 原生 Android Canvas View
 *   2) WatchBetter App 内置报告页 (`ReportReaderScreen`) — Wear Compose Canvas
 * - 提供：五维健康雷达图、指标区间分布进度条、结构化图文分段解析、文内引用指标自动匹配。
 */
object WatchReportVisuals {

    const val COLOR_CHECKUP_MINT = SoftFlatIcons.COLOR_CHECKUP_MINT // #12CB7A
    const val COLOR_XIAOMI_CYAN = 0xFF00EAD5.toInt()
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
    const val COLOR_NOISE = 0xFF33B5FF.toInt()
    const val COLOR_BP_ECG = 0xFFEF4444.toInt()

    data class MetricInfo(
        val key: String,
        val label: String,
        val value: String,
        val unit: String = "",
        val source: String = "",
        val status: String = "normal"
    )

    data class DimensionScore(
        val name: String,
        val score: Int,
        val color: Int
    )

    data class RangeBand(
        val position: Float,
        val idealStart: Float,
        val idealEnd: Float,
        val lowLabel: String,
        val highLabel: String,
        val statusLabel: String,
        val isNormal: Boolean
    )

    data class ReportSection(
        val title: String,
        val body: String,
        val iconKey: String
    )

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
            k.contains("noise") || k.contains("hearing") || k.contains("噪音") -> COLOR_NOISE
            else -> COLOR_CHECKUP_MINT
        }
    }

    fun computeRangeBand(key: String, label: String, rawValue: String, status: String): RangeBand? {
        if (status == "pending_measure") return null
        val num = Regex("""-?\d+(\.\d+)?""").find(rawValue)?.value?.toFloatOrNull() ?: return null
        val k = "$key $label".lowercase()
        return when {
            k.contains("heart") || k.contains("hr") || k.contains("心率") -> {
                val pos = ((num - 40f) / 80f).coerceIn(0.05f, 0.95f)
                val ok = num in 52f..95f
                RangeBand(pos, 0.18f, 0.68f, "40", "120", if (ok) "正常" else if (num < 52f) "偏缓" else "偏快", ok)
            }
            k.contains("spo2") || k.contains("oxygen") || k.contains("血氧") -> {
                val pos = ((num - 88f) / 12f).coerceIn(0.05f, 0.98f)
                val ok = num >= 95f
                RangeBand(pos, 0.58f, 1.0f, "88%", "100%", if (ok) "理想" else "偏低", ok)
            }
            k.contains("temp") || k.contains("皮温") || k.contains("体温") -> {
                val pos = ((num - 33f) / 6f).coerceIn(0.05f, 0.95f)
                val ok = num in 34.5f..37.2f
                RangeBand(pos, 0.25f, 0.70f, "33°", "39°", if (ok) "稳定" else "波动", ok)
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
                RangeBand(pos, 0.50f, 1.0f, "0", "1.2w", if (ok) "达标" else "偏少", ok)
            }
            k.contains("noise") || k.contains("噪音") -> {
                val pos = ((num - 25f) / 85f).coerceIn(0.05f, 0.98f)
                val ok = num < 80f
                RangeBand(pos, 0.0f, 0.65f, "安静", "过吵", if (ok) "安全" else "偏吵", ok)
            }
            else -> {
                val ok = status == "normal"
                RangeBand(if (ok) 0.72f else 0.36f, 0.45f, 0.90f, "偏低", "良好", if (ok) "正常" else "关注", ok)
            }
        }
    }

    fun computeFiveDimensions(overallScore: Int, metrics: List<MetricInfo>): List<DimensionScore> {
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

        // 100% 复用三星健康 7.1.4 原厂 colors.xml 报告色板（不再自配荧光青/自定义色）
        val samsungBlue = 0xFF4B9EFF.toInt()     // sleep_score_factor_progress_excellent_color
        val samsungLavender = 0xFF8791FF.toInt() // sleep_score_multiple_view_color
        val samsungGreen = 0xFF4EDF53.toInt()    // vitality_good_text_color
        val samsungYellow = 0xFFFFE257.toInt()   // vitality_fair_text_color
        val samsungCoral = 0xFFFF6B31.toInt()    // sleep_score_factor_progress_attention_color
        return listOf(
            DimensionScore("心肺", dimScore({ it.contains("heart") || it.contains("hr") || it.contains("spo2") || it.contains("resp") || it.contains("心率") || it.contains("血氧") || it.contains("呼吸") }, 3), samsungBlue),
            DimensionScore("血管", dimScore({ it.contains("vascular") || it.contains("bp") || it.contains("antioxidant") || it.contains("ages") || it.contains("血管") || it.contains("抗氧化") || it.contains("糖化") }, -1), samsungLavender),
            DimensionScore("体成分", dimScore({ it.contains("body") || it.contains("fat") || it.contains("muscle") || it.contains("weight") || it.contains("bmr") || it.contains("bia") || it.contains("体脂") || it.contains("体重") || it.contains("骨骼肌") || it.contains("体水分") }, 0), samsungGreen),
            DimensionScore("睡眠", dimScore({ it.contains("sleep") || it.contains("temp") || it.contains("睡眠") || it.contains("皮温") }, 1), samsungYellow),
            DimensionScore("能量", dimScore({ it.contains("energy") || it.contains("vital") || it.contains("stress") || it.contains("step") || it.contains("activity") || it.contains("能量") || it.contains("压力") || it.contains("步") || it.contains("运动") }, 2), samsungCoral)
        )
    }

    fun parseReportSections(raw: String): List<ReportSection> {
        val clean = raw.replace("**", "").replace("### ", "").replace("## ", "").replace("# ", "").trim()
        if (clean.isBlank()) return emptyList()
        val lines = clean.lines()
        val sections = ArrayList<ReportSection>()
        var curTitle = "综合健康解读"
        val curBody = StringBuilder()
        val headingRegex = Regex("""^(?:[1-6][.、)]\s*|【([^】]+)】)(.+)?$""")

        fun flush() {
            val txt = curBody.toString().trim()
            if (txt.isNotBlank()) {
                val iconKey = when {
                    curTitle.contains("心肺") || curTitle.contains("血管") || curTitle.contains("心率") -> "vascular_load"
                    curTitle.contains("抗氧化") || curTitle.contains("AGE") || curTitle.contains("体成分") || curTitle.contains("代谢") -> "antioxidant"
                    curTitle.contains("睡眠") || curTitle.contains("恢复") || curTitle.contains("皮温") || curTitle.contains("风险") -> "sleep"
                    curTitle.contains("行动") || curTitle.contains("建议") || curTitle.contains("运动") -> "steps"
                    else -> "checkup"
                }
                sections.add(ReportSection(curTitle, txt, iconKey))
            }
            curBody.clear()
        }

        for (line in lines) {
            val trimmed = line.trim()
            val m = headingRegex.matchEntire(trimmed)
            if (m != null && trimmed.length <= 30) {
                flush()
                curTitle = (m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { trimmed }).trim()
            } else if (trimmed.isNotEmpty()) {
                if (curBody.isNotEmpty()) curBody.append('\n')
                curBody.append(trimmed)
            }
        }
        flush()
        return if (sections.isEmpty()) listOf(ReportSection("综合健康解读", clean, "checkup")) else sections
    }

    fun matchCitedMetrics(sectionText: String, metrics: List<MetricInfo>): List<MetricInfo> {
        val t = sectionText.lowercase()
        val out = ArrayList<MetricInfo>()
        val seen = HashSet<String>()
        for (m in metrics) {
            if (m.status == "pending_measure") continue
            val k = "${m.key} ${m.label}".lowercase()
            val hit = when {
                (k.contains("heart") || k.contains("hr") || k.contains("心率")) && (t.contains("心率") || t.contains("bpm") || t.contains("心肺")) -> true
                (k.contains("spo2") || k.contains("血氧")) && (t.contains("血氧") || t.contains("spo2")) -> true
                (k.contains("vascular") || k.contains("血管")) && (t.contains("血管") || t.contains("动脉")) -> true
                (k.contains("antioxidant") || k.contains("抗氧化")) && (t.contains("抗氧化") || t.contains("抗衰")) -> true
                (k.contains("ages") || k.contains("糖化")) && (t.contains("age") || t.contains("糖化")) -> true
                (k.contains("temp") || k.contains("皮温")) && (t.contains("皮温") || t.contains("体温")) -> true
                (k.contains("sleep") || k.contains("睡眠")) && (t.contains("睡眠") || t.contains("恢复")) -> true
                (k.contains("stress") || k.contains("压力")) && (t.contains("压力") || t.contains("放松")) -> true
                (k.contains("energy") || k.contains("能量")) && (t.contains("能量") || t.contains("活力")) -> true
                (k.contains("body") || k.contains("fat") || k.contains("weight") || k.contains("体脂") || k.contains("体重")) && (t.contains("体脂") || t.contains("体成分") || t.contains("代谢")) -> true
                (k.contains("step") || k.contains("步")) && (t.contains("步数") || t.contains("运动")) -> true
                else -> false
            }
            if (hit && seen.add(m.key.ifBlank { m.label })) {
                out.add(m)
                if (out.size >= 3) break
            }
        }
        return out
    }

    // ==================== 原生 View（用于三星健康页内全屏报告弹窗） ====================

    class WatchRadarChartView(ctx: Context, private val dims: List<DimensionScore>) : View(ctx) {
        private val gridPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(48, 255, 255, 255)
        }
        private val axisPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            color = Color.argb(38, 255, 255, 255)
        }
        private val fillPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.FILL
            color = Color.argb(72, 18, 203, 122)
        }
        private val strokePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
            strokeJoin = Paint.Join.ROUND
            color = COLOR_XIAOMI_CYAN
        }
        private val dotPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { style = Paint.Style.FILL }
        private val labelPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(225, 232, 240)
            typeface = Typeface.DEFAULT_BOLD
        }
        private val scorePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(139, 238, 192)
        }
        private val polyPath = Path()

        override fun onDraw(canvas: Canvas) {
            if (dims.size < 3) return
            val dp = resources.displayMetrics.density
            val cx = width * 0.5f
            val cy = height * 0.52f
            val r = min(width, height) * 0.30f
            val n = dims.size

            gridPaint.strokeWidth = 1f * dp
            axisPaint.strokeWidth = 0.8f * dp
            strokePaint.strokeWidth = 2f * dp
            labelPaint.textSize = 10f * dp
            scorePaint.textSize = 9f * dp

            for (lvl in 1..3) {
                val lr = r * (lvl / 3f)
                polyPath.reset()
                for (i in 0 until n) {
                    val ang = -PI / 2.0 + i * (2.0 * PI / n)
                    val x = cx + (cos(ang) * lr).toFloat()
                    val y = cy + (sin(ang) * lr).toFloat()
                    if (i == 0) polyPath.moveTo(x, y) else polyPath.lineTo(x, y)
                }
                polyPath.close()
                canvas.drawPath(polyPath, gridPaint)
            }

            for (i in 0 until n) {
                val ang = -PI / 2.0 + i * (2.0 * PI / n)
                val ex = cx + (cos(ang) * r).toFloat()
                val ey = cy + (sin(ang) * r).toFloat()
                canvas.drawLine(cx, cy, ex, ey, axisPaint)
            }

            polyPath.reset()
            for (i in 0 until n) {
                val ang = -PI / 2.0 + i * (2.0 * PI / n)
                val frac = (dims[i].score.coerceIn(20, 100) / 100f)
                val x = cx + (cos(ang) * r * frac).toFloat()
                val y = cy + (sin(ang) * r * frac).toFloat()
                if (i == 0) polyPath.moveTo(x, y) else polyPath.lineTo(x, y)
            }
            polyPath.close()
            canvas.drawPath(polyPath, fillPaint)
            canvas.drawPath(polyPath, strokePaint)

            for (i in 0 until n) {
                val ang = -PI / 2.0 + i * (2.0 * PI / n)
                val frac = (dims[i].score.coerceIn(20, 100) / 100f)
                val vx = cx + (cos(ang) * r * frac).toFloat()
                val vy = cy + (sin(ang) * r * frac).toFloat()
                dotPaint.color = dims[i].color
                canvas.drawCircle(vx, vy, 3.2f * dp, dotPaint)

                val lx = cx + (cos(ang) * (r + 18f * dp)).toFloat()
                val ly = cy + (sin(ang) * (r + 16f * dp)).toFloat()
                canvas.drawText(dims[i].name, lx, ly, labelPaint)
                canvas.drawText("${dims[i].score}", lx, ly + 10.5f * dp, scorePaint)
            }
        }
    }

    class WatchMetricRangeBarView(
        ctx: Context,
        private val band: RangeBand,
        private val accent: Int
    ) : View(ctx) {
        private val trackPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.rgb(52, 56, 66) }
        private val idealPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.argb(120, 18, 203, 122) }
        private val markerPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Color.WHITE }
        private val rect = RectF()

        override fun onDraw(canvas: Canvas) {
            val dp = resources.displayMetrics.density
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 4f) return
            val barH = 4.2f * dp
            val top = (h - barH) * 0.5f
            val r = barH * 0.5f

            rect.set(0f, top, w, top + barH)
            canvas.drawRoundRect(rect, r, r, trackPaint)

            val il = (w * band.idealStart).coerceIn(0f, w)
            val ir = (w * band.idealEnd).coerceIn(il, w)
            rect.set(il, top, ir, top + barH)
            canvas.drawRoundRect(rect, r, r, idealPaint)

            val mx = (w * band.position).coerceIn(5f * dp, w - 5f * dp)
            val cy = h * 0.5f
            canvas.drawCircle(mx, cy, 4.8f * dp, haloPaint)
            markerPaint.color = if (band.isNormal) COLOR_CHECKUP_MINT else accent
            canvas.drawCircle(mx, cy, 3.1f * dp, markerPaint)
        }
    }
}

// ==================== Wear Compose 图表组件（用于 WatchBetter App 图文报告页） ====================

@Composable
fun ComposeWatchScoreRing(score: Int, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier.size(86.dp)) {
        val stroke = 7.dp.toPx()
        val inset = stroke / 2f + 2.dp.toPx()
        val arcSize = Size(size.width - inset * 2f, size.height - inset * 2f)
        val topLeft = Offset(inset, inset)
        drawArc(
            color = androidx.compose.ui.graphics.Color(0x4012CB7A),
            startAngle = 0f,
            sweepAngle = 360f,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke)
        )
        val endColor = when {
            score >= 80 -> androidx.compose.ui.graphics.Color(0xFF12CB7A)
            score >= 60 -> androidx.compose.ui.graphics.Color(0xFFFACC15)
            score >= 0 -> androidx.compose.ui.graphics.Color(0xFFF87171)
            else -> androidx.compose.ui.graphics.Color(0xFF12CB7A)
        }
        val sweep = if (score >= 0) (score.coerceIn(0, 100) / 100f) * 360f else 260f
        drawArc(
            brush = Brush.horizontalGradient(
                listOf(androidx.compose.ui.graphics.Color(0xFF00EAD5), endColor)
            ),
            startAngle = -90f,
            sweepAngle = sweep,
            useCenter = false,
            topLeft = topLeft,
            size = arcSize,
            style = Stroke(width = stroke, cap = StrokeCap.Round)
        )
        val nc = drawContext.canvas.nativeCanvas
        val cx = size.width * 0.5f
        val cy = size.height * 0.5f
        val numP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.WHITE
            typeface = Typeface.DEFAULT_BOLD
            textSize = 23.dp.toPx()
        }
        val subP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(162, 168, 176)
            textSize = 9.5.dp.toPx()
        }
        nc.drawText(if (score >= 0) "$score" else "--", cx, cy + 5.dp.toPx(), numP)
        nc.drawText(if (score >= 0) "综合分" else "待评分", cx, cy + 18.dp.toPx(), subP)
    }
}

@Composable
fun ComposeWatchRadarChart(dims: List<WatchReportVisuals.DimensionScore>, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        if (dims.size < 3) return@Canvas
        val n = dims.size
        val cx = size.width * 0.5f
        val cy = size.height * 0.52f
        val r = min(size.width, size.height) * 0.30f

        for (lvl in 1..3) {
            val lr = r * (lvl / 3f)
            val p = androidx.compose.ui.graphics.Path()
            for (i in 0 until n) {
                val ang = -PI / 2.0 + i * (2.0 * PI / n)
                val x = cx + (cos(ang) * lr).toFloat()
                val y = cy + (sin(ang) * lr).toFloat()
                if (i == 0) p.moveTo(x, y) else p.lineTo(x, y)
            }
            p.close()
            drawPath(p, color = androidx.compose.ui.graphics.Color(0x30FFFFFF), style = Stroke(width = 1.dp.toPx()))
        }

        for (i in 0 until n) {
            val ang = -PI / 2.0 + i * (2.0 * PI / n)
            drawLine(
                color = androidx.compose.ui.graphics.Color(0x26FFFFFF),
                start = Offset(cx, cy),
                end = Offset(cx + (cos(ang) * r).toFloat(), cy + (sin(ang) * r).toFloat()),
                strokeWidth = 0.8.dp.toPx()
            )
        }

        val dataPath = androidx.compose.ui.graphics.Path()
        for (i in 0 until n) {
            val ang = -PI / 2.0 + i * (2.0 * PI / n)
            val frac = dims[i].score.coerceIn(20, 100) / 100f
            val x = cx + (cos(ang) * r * frac).toFloat()
            val y = cy + (sin(ang) * r * frac).toFloat()
            if (i == 0) dataPath.moveTo(x, y) else dataPath.lineTo(x, y)
        }
        dataPath.close()
        drawPath(dataPath, color = androidx.compose.ui.graphics.Color(0x4812CB7A))
        drawPath(dataPath, color = androidx.compose.ui.graphics.Color(0xFF00EAD5), style = Stroke(width = 2.dp.toPx()))

        val nc = drawContext.canvas.nativeCanvas
        val lblP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(225, 232, 240)
            typeface = Typeface.DEFAULT_BOLD
            textSize = 9.5.dp.toPx()
        }
        val valP = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = Paint.Align.CENTER
            color = Color.rgb(139, 238, 192)
            textSize = 8.5.dp.toPx()
        }

        for (i in 0 until n) {
            val ang = -PI / 2.0 + i * (2.0 * PI / n)
            val frac = dims[i].score.coerceIn(20, 100) / 100f
            val vx = cx + (cos(ang) * r * frac).toFloat()
            val vy = cy + (sin(ang) * r * frac).toFloat()
            drawCircle(color = androidx.compose.ui.graphics.Color(dims[i].color), radius = 3.2.dp.toPx(), center = Offset(vx, vy))

            val lx = cx + (cos(ang) * (r + 17.dp.toPx())).toFloat()
            val ly = cy + (sin(ang) * (r + 15.dp.toPx())).toFloat()
            nc.drawText(dims[i].name, lx, ly, lblP)
            nc.drawText("${dims[i].score}", lx, ly + 10.dp.toPx(), valP)
        }
    }
}

@Composable
fun ComposeMetricRangeBar(band: WatchReportVisuals.RangeBand, accentColor: Int, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val barH = 4.dp.toPx()
        val top = (h - barH) * 0.5f
        val rad = CornerRadius(barH * 0.5f, barH * 0.5f)
        drawRoundRect(
            color = androidx.compose.ui.graphics.Color(0xFF343842),
            topLeft = Offset(0f, top),
            size = Size(w, barH),
            cornerRadius = rad
        )
        val il = (w * band.idealStart).coerceIn(0f, w)
        val ir = (w * band.idealEnd).coerceIn(il, w)
        drawRoundRect(
            color = androidx.compose.ui.graphics.Color(0x7812CB7A),
            topLeft = Offset(il, top),
            size = Size((ir - il).coerceAtLeast(2f), barH),
            cornerRadius = rad
        )
        val mx = (w * band.position).coerceIn(5.dp.toPx(), w - 5.dp.toPx())
        val cy = h * 0.5f
        drawCircle(color = androidx.compose.ui.graphics.Color.White, radius = 4.5.dp.toPx(), center = Offset(mx, cy))
        drawCircle(
            color = androidx.compose.ui.graphics.Color(if (band.isNormal) WatchReportVisuals.COLOR_CHECKUP_MINT else accentColor),
            radius = 2.9.dp.toPx(),
            center = Offset(mx, cy)
        )
    }
}
