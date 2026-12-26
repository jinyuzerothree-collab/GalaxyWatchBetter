package com.watchbetter.companion.ui

import android.widget.Toast
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.rounded.ArrowBack
import androidx.compose.material.icons.automirrored.rounded.Send
import androidx.compose.material.icons.rounded.Delete
import androidx.compose.material.icons.rounded.Info
import androidx.compose.material.icons.rounded.MoreVert
import androidx.compose.material.icons.rounded.Refresh
import androidx.compose.material.icons.rounded.Share
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.nativeCanvas
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import android.text.format.DateUtils
import com.watchbetter.companion.HealthReportRecord
import com.watchbetter.companion.R
import com.watchbetter.companion.ui.theme.SamsungHealthTokens
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

@Composable
fun ReportsListScreen(
    reports: List<HealthReportRecord>,
    onSelect: (HealthReportRecord) -> Unit
) {
    if (reports.isEmpty()) {
        Box(modifier = Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
            Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.padding(32.dp)) {
                Icon(
                    imageVector = Icons.Rounded.Info,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.outline,
                    modifier = Modifier.size(44.dp)
                )
                Spacer(Modifier.height(12.dp))
                Text("暂无全身体检档案", style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Spacer(Modifier.height(4.dp))
                Text(
                    "手表每次全身体检后会自动归档于此，生成三星健康原生风格图文图表报告。",
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
        }
        return
    }

    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(12.dp)
    ) {
        items(reports, key = { it.id }) { item ->
            ReportListItemCard(item = item, onClick = { onSelect(item) })
        }
    }
}

@Composable
private fun ReportListItemCard(
    item: HealthReportRecord,
    onClick: () -> Unit
) {
    val scoreColor = when {
        item.score >= 85 -> SamsungHealthTokens.Green
        item.score >= 70 -> SamsungHealthTokens.SkyBlue
        item.score >= 0 -> SamsungHealthTokens.Orange
        item.status == "error" -> MaterialTheme.colorScheme.error
        else -> MaterialTheme.colorScheme.onSurfaceVariant
    }
    Surface(
        shape = RoundedCornerShape(26.dp),
        color = MaterialTheme.colorScheme.surface,
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(18.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(52.dp)
                    .clip(CircleShape)
                    .background(scoreColor.copy(alpha = 0.13f)),
                contentAlignment = Alignment.Center
            ) {
                if (item.status == "analyzing") {
                    CircularProgressIndicator(modifier = Modifier.size(22.dp), strokeWidth = 2.5.dp, color = scoreColor)
                } else {
                    Text(
                        text = if (item.score >= 0) "${item.score}" else "—",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = scoreColor
                    )
                }
            }
            Spacer(Modifier.width(14.dp))
            Column(modifier = Modifier.weight(1f)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(
                        text = formatDateHeading(item.timestamp),
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = MaterialTheme.colorScheme.onSurface
                    )
                    Spacer(Modifier.width(8.dp))
                    StatusPill(status = item.status)
                }
                Spacer(Modifier.height(3.dp))
                Text(
                    text = "${item.metrics.size} 项实测指标 · ${item.model.ifBlank { "待分析" }}",
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                val preview = stripReminderTags(item.watchSummary.ifBlank { item.fullReport }).ifBlank { item.errorMessage }
                if (preview.isNotBlank()) {
                    Spacer(Modifier.height(4.dp))
                    Text(
                        text = preview,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 2,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
        }
    }
}

@Composable
private fun StatusPill(status: String) {
    val (label, color) = when (status) {
        "done" -> "已完成" to SamsungHealthTokens.Emerald
        "analyzing" -> "分析中" to SamsungHealthTokens.SkyBlue
        "error" -> "失败" to SamsungHealthTokens.Coral
        "shared" -> "外部分享" to SamsungHealthTokens.Purple
        else -> "待分析" to SamsungHealthTokens.Amber
    }
    Surface(
        color = color.copy(alpha = 0.14f),
        shape = RoundedCornerShape(999.dp)
    ) {
        Text(
            text = label,
            color = color,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = FontWeight.SemiBold,
            modifier = Modifier.padding(horizontal = 8.dp, vertical = 2.dp)
        )
    }
}

private data class ParsedComposeSection(
    val title: String,
    val body: String,
    val accent: Color
)

private fun stripReminderTags(raw: String): String =
    raw.lineSequence()
        .filterNot { it.trim().startsWith("REMINDER:", ignoreCase = true) }
        .joinToString("\n")
        .trim()

private fun splitComposeSections(raw: String): List<ParsedComposeSection> {
    val clean = stripReminderTags(raw).replace("**", "").replace("### ", "").replace("## ", "").trim()
    val headingRegex = Regex("""^(?:[1-6][.、)]\s*|【([^】]+)】)(.+)?$""")
    val out = ArrayList<ParsedComposeSection>()
    var curTitle = "深度健康解读"
    val sb = StringBuilder()

    fun flush() {
        val text = sb.toString().trim()
        if (text.isNotBlank()) {
            val accent = when {
                curTitle.contains("心肺") || curTitle.contains("血管") -> SamsungHealthTokens.Coral
                curTitle.contains("抗氧化") || curTitle.contains("AGE") || curTitle.contains("体成分") -> SamsungHealthTokens.Orange
                curTitle.contains("睡眠") || curTitle.contains("恢复") -> SamsungHealthTokens.Purple
                curTitle.contains("行动") || curTitle.contains("建议") -> SamsungHealthTokens.Green
                else -> SamsungHealthTokens.SkyBlue
            }
            out += ParsedComposeSection(curTitle, text, accent)
        }
        sb.clear()
    }

    for (line in clean.lines()) {
        val t = line.trim()
        val m = headingRegex.matchEntire(t)
        if (m != null && t.length <= 34) {
            flush()
            curTitle = (m.groupValues[1].ifBlank { m.groupValues[2] }.ifBlank { t }).trim()
        } else if (t.isNotEmpty()) {
            if (sb.isNotEmpty()) sb.append('\n')
            sb.append(t)
        }
    }
    flush()
    return if (out.isEmpty() && clean.isNotBlank()) listOf(ParsedComposeSection("深度健康解读", clean, SamsungHealthTokens.SkyBlue)) else out
}

/**
 * 1:1 复刻手机端三星健康「能量得分」详情页（独立清透翡翠薄荷主题色，与黄橙能量得分一眼区分）：
 * - `< 体检得分` + 右上极简 `⋮` 下拉菜单（重新解读 / 推送手表 / 分享 / 删除）
 * - `< [ 今天 / 日期 ] >` 胶囊切换历史报告
 * - 柔和薄荷渐变 Hero + 54sp 超大粗体得分 + 等级 + 毛绒薄荷吉祥物 + 标题摘要（零「AI」字样）+ 👍/👎
 * - `体检得分因素 >` 2×2 描边子卡 + 柔和状态胶囊
 * - 极简堆叠指标详情卡（粗标题 + ⓘ + 灰色摘要/「没有数据」+ 轻盈区间条）
 * - `过去 7 天的体检得分 >` 折线图（浅灰折线 + 彩点 + 顶部数值 + 虚线均值线 + 右侧描边「平均值 XX」胶囊）
 * - 纯净 `健康解读` 卡片
 */
@Composable
fun ReportDetailScreen(
    report: HealthReportRecord,
    allReports: List<HealthReportRecord> = listOf(report),
    isReanalyzing: Boolean,
    onBack: () -> Unit,
    onReanalyze: () -> Unit,
    onPushToWatch: () -> Unit,
    onShareExternal: () -> Unit,
    onDelete: () -> Unit
) {
    val ctx = LocalContext.current
    val initialIdx = remember(report.id, allReports) {
        allReports.indexOfFirst { it.id == report.id }.coerceAtLeast(0)
    }
    var selectedIdx by remember(report.id) { mutableIntStateOf(initialIdx) }
    var menuExpanded by remember { mutableStateOf(false) }

    val orderedReports = if (allReports.isNotEmpty()) allReports else listOf(report)
    val active = orderedReports[selectedIdx.coerceIn(0, orderedReports.lastIndex)]
    val isDark = androidx.compose.foundation.isSystemInDarkTheme()

    val pageBg = if (isDark) Color(0xFF010102) else Color(0xFFF5F6F8)
    val heroTop = if (isDark) Color(0xFF102820) else Color(0xFFE4F9EF)
    val heroMid = if (isDark) Color(0xFF0E1815) else Color(0xFFF2FBF7)
    val cardBg = if (isDark) Color(0xFF17171A) else Color.White
    val outlineStroke = if (isDark) Color(0xFF32363E) else Color(0xFFE4E7EC)
    val textPrimary = if (isDark) Color(0xFFFAFAFF) else Color(0xFF111316)
    val textSecondary = if (isDark) Color(0xFF9EA4B0) else Color(0xFF707680)
    val mintAccent = if (isDark) Color(0xFF34D399) else Color(0xFF0D9476)

    val displayMetrics = remember(active.metrics) {
        active.metrics.map { m ->
            PhoneVisualAssets.MetricDisplayInfo(
                key = m.key.ifBlank { m.label },
                label = m.label,
                value = m.value,
                unit = m.unit,
                status = m.status
            )
        }
    }
    val dimensions = remember(active.score, displayMetrics) {
        PhoneVisualAssets.computeFiveDimensions(active.score, displayMetrics)
    }
    val sections = remember(active.fullReport, active.watchSummary) {
        val text = active.fullReport.ifBlank { active.watchSummary }
        if (text.isBlank()) emptyList() else splitComposeSections(text)
    }
    val sevenDayPoints = remember(orderedReports) {
        buildComposeSevenDayScores(orderedReports)
    }

    val tierWord = when {
        active.score >= 85 -> "优秀"
        active.score >= 75 -> "良好"
        active.score >= 60 -> "一般"
        active.score >= 0 -> "注意"
        else -> "待测量"
    }
    val tierColor = when {
        active.score >= 85 -> if (isDark) Color(0xFF34D399) else Color(0xFF0D9488)
        active.score >= 75 -> if (isDark) Color(0xFF4ADE80) else Color(0xFF16A34A)
        active.score >= 60 -> if (isDark) Color(0xFFFBBF24) else Color(0xFFC2820A)
        active.score >= 0 -> if (isDark) Color(0xFFFB923C) else Color(0xFFEA580C)
        else -> textSecondary
    }
    val dayFmt = remember { SimpleDateFormat("yyyyMMdd", Locale.CHINA) }
    val sameDayCounts = remember(orderedReports) {
        orderedReports.mapNotNull { rep ->
            if (rep.timestamp > 0L) dayFmt.format(Date(rep.timestamp)) else null
        }.groupingBy { it }.eachCount()
    }
    val dateLabel = remember(active.timestamp, sameDayCounts) {
        val hasMulti = active.timestamp > 0L && (sameDayCounts[dayFmt.format(Date(active.timestamp))] ?: 0) > 1
        val timeSuffix = if (hasMulti && active.timestamp > 0L) {
            " · " + SimpleDateFormat("HH:mm", Locale.CHINA).format(Date(active.timestamp))
        } else ""
        if (active.timestamp > 0L && DateUtils.isToday(active.timestamp)) {
            "今天$timeSuffix"
        } else if (active.timestamp > 0L) {
            SimpleDateFormat("M月d日", Locale.CHINA).format(Date(active.timestamp)) + timeSuffix
        } else "今天"
    }
    val cleanSummary = remember(active.watchSummary, active.fullReport) {
        stripReminderTags(active.watchSummary.ifBlank { active.fullReport })
            .replace("**", "")
            .replace(Regex("""AI\s*"""), "")
            .replace("\n", " ")
            .trim()
    }
    val headlineText = when {
        active.score >= 85 -> "状态出色，继续保持"
        active.score >= 75 -> "整体稳健，节奏良好"
        active.score >= 60 -> "放轻松，多留出恢复时间"
        active.score >= 0 -> "今天更适合放慢节奏休息"
        else -> "完成测量后查看综合状态"
    }

    fun jumpMetric(key: String, label: String) {
        val ok = PhoneVisualAssets.openPhoneMetricDeepLink(ctx, key, label)
        if (!ok) {
            Toast.makeText(ctx, "请先安装三星健康以查看「$label」原位数据", Toast.LENGTH_SHORT).show()
        }
    }

    Column(
        modifier = Modifier
            .fillMaxSize()
            .background(pageBg)
    ) {
        // 顶栏：< 体检得分 + ⋮ 更多菜单
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .background(heroTop)
                .statusBarsPadding()
                .padding(horizontal = 8.dp, vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            IconButton(onClick = onBack) {
                Icon(
                    Icons.AutoMirrored.Rounded.ArrowBack,
                    contentDescription = "返回",
                    tint = textPrimary
                )
            }
            Text(
                text = "体检得分",
                fontSize = 20.sp,
                fontWeight = FontWeight.Bold,
                color = textPrimary,
                modifier = Modifier.weight(1f)
            )
            if (isReanalyzing) {
                CircularProgressIndicator(
                    modifier = Modifier.size(18.dp).padding(end = 6.dp),
                    strokeWidth = 2.dp,
                    color = mintAccent
                )
            }
            Box {
                IconButton(onClick = { menuExpanded = true }) {
                    Icon(Icons.Rounded.MoreVert, contentDescription = "更多", tint = textPrimary)
                }
                DropdownMenu(expanded = menuExpanded, onDismissRequest = { menuExpanded = false }) {
                    DropdownMenuItem(
                        text = { Text("添加到手机日程") },
                        leadingIcon = { Icon(Icons.Rounded.Info, contentDescription = null) },
                        onClick = {
                            menuExpanded = false
                            val remDays = com.watchbetter.companion.AiConfigStore.load(ctx).reminderDays
                            val json = com.watchbetter.companion.PhoneCalendarReminderSync.buildSyncJsonFromReport(active, remDays)
                            val res = com.watchbetter.companion.PhoneCalendarReminderSync.syncFromJson(ctx, json)
                            Toast.makeText(ctx, res.message, Toast.LENGTH_SHORT).show()
                        }
                    )
                    DropdownMenuItem(
                        text = { Text("重新解读并推送手表") },
                        leadingIcon = { Icon(Icons.Rounded.Refresh, contentDescription = null) },
                        enabled = !isReanalyzing && active.rawCheckupJson.length > 2,
                        onClick = { menuExpanded = false; onReanalyze() }
                    )
                    DropdownMenuItem(
                        text = { Text("推送至手表") },
                        leadingIcon = { Icon(Icons.AutoMirrored.Rounded.Send, contentDescription = null) },
                        onClick = { menuExpanded = false; onPushToWatch() }
                    )
                    DropdownMenuItem(
                        text = { Text("分享报告") },
                        leadingIcon = { Icon(Icons.Rounded.Share, contentDescription = null) },
                        onClick = { menuExpanded = false; onShareExternal() }
                    )
                    DropdownMenuItem(
                        text = { Text("删除此报告") },
                        leadingIcon = { Icon(Icons.Rounded.Delete, contentDescription = null) },
                        onClick = { menuExpanded = false; onDelete() }
                    )
                }
            }
        }

        LazyColumn(
            modifier = Modifier.fillMaxSize(),
            contentPadding = PaddingValues(bottom = 44.dp)
        ) {
            // 1) 翡翠薄荷渐变 Hero 区域
            item {
                Column(
                    modifier = Modifier
                        .fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(heroTop, heroMid, pageBg)))
                        .padding(horizontal = 20.dp, vertical = 6.dp)
                ) {
                    // < [ 今天 ] > 日期胶囊
                    val canOlder = selectedIdx < orderedReports.lastIndex
                    val canNewer = selectedIdx > 0
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(width = 40.dp, height = 36.dp)
                                .clip(CircleShape)
                                .clickable(enabled = canOlder) { selectedIdx = (selectedIdx + 1).coerceAtMost(orderedReports.lastIndex) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "‹",
                                fontSize = 24.sp,
                                color = if (canOlder) textPrimary else textSecondary.copy(alpha = 0.3f)
                            )
                        }
                        Box(
                            modifier = Modifier
                                .weight(1f)
                                .padding(horizontal = 10.dp)
                                .clip(RoundedCornerShape(22.dp))
                                .background(if (isDark) Color(0x80303836) else Color(0xCCE0E4E8))
                                .padding(vertical = 8.dp),
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = dateLabel,
                                fontSize = 15.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                        }
                        Box(
                            modifier = Modifier
                                .size(width = 40.dp, height = 36.dp)
                                .clip(CircleShape)
                                .clickable(enabled = canNewer) { selectedIdx = (selectedIdx - 1).coerceAtLeast(0) },
                            contentAlignment = Alignment.Center
                        ) {
                            Text(
                                text = "›",
                                fontSize = 24.sp,
                                color = if (canNewer) textPrimary else textSecondary.copy(alpha = 0.3f)
                            )
                        }
                    }

                    Spacer(Modifier.height(18.dp))

                    // 超大粗体得分 + 等级 + 毛绒薄荷吉祥物
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Row(
                            modifier = Modifier.weight(1f),
                            verticalAlignment = Alignment.Bottom
                        ) {
                            Text(
                                text = if (active.score >= 0) "${active.score}" else "--",
                                fontSize = 54.sp,
                                fontWeight = FontWeight.ExtraBold,
                                color = textPrimary,
                                lineHeight = 56.sp
                            )
                            Spacer(Modifier.width(10.dp))
                            Text(
                                text = tierWord,
                                fontSize = 18.sp,
                                fontWeight = FontWeight.Bold,
                                color = tierColor,
                                modifier = Modifier.padding(bottom = 8.dp)
                            )
                        }
                        Image(
                            painter = painterResource(id = mascotDrawableForScore(active.score)),
                            contentDescription = "健康得分公仔",
                            contentScale = ContentScale.Fit,
                            modifier = Modifier.size(84.dp)
                        )
                    }

                    Spacer(Modifier.height(14.dp))

                    Text(
                        text = headlineText,
                        fontSize = 16.5.sp,
                        fontWeight = FontWeight.Bold,
                        color = textPrimary
                    )
                    Spacer(Modifier.height(6.dp))
                    Text(
                        text = cleanSummary.ifBlank {
                            "综合心率、睡眠恢复、体成分与日常活动指标生成的今日健康摘要，可结合下方因素了解细节。"
                        }.take(120),
                        fontSize = 14.sp,
                        lineHeight = 21.sp,
                        color = if (isDark) Color(0xFFD0D6D4) else Color(0xFF4A5056)
                    )

                    Spacer(Modifier.height(16.dp))
                    HorizontalDivider(color = if (isDark) Color(0x28FFFFFF) else Color(0x1A000000))
                    Spacer(Modifier.height(12.dp))

                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Text(
                            text = "此健康分析有用吗？",
                            fontSize = 12.5.sp,
                            color = textSecondary,
                            modifier = Modifier.weight(1f)
                        )
                        var feedbackChoice by remember(active.id) { mutableIntStateOf(0) }
                        val idleThumbTint = if (isDark) Color(0xFFB8BEC6) else Color(0xFF585C64)
                        Row(
                            modifier = Modifier
                                .clip(RoundedCornerShape(18.dp))
                                .background(if (isDark) Color(0x80303438) else Color(0xFFEBEDEF))
                                .padding(horizontal = 6.dp, vertical = 4.dp),
                            horizontalArrangement = Arrangement.spacedBy(2.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        feedbackChoice = if (feedbackChoice == 1) 0 else 1
                                        if (feedbackChoice == 1) {
                                            Toast.makeText(ctx, "感谢反馈，已记录", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_shealth_thumb_up),
                                    contentDescription = "有用",
                                    tint = if (feedbackChoice == 1) mintAccent else idleThumbTint,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                            Box(
                                modifier = Modifier
                                    .clip(CircleShape)
                                    .clickable {
                                        feedbackChoice = if (feedbackChoice == -1) 0 else -1
                                        if (feedbackChoice == -1) {
                                            Toast.makeText(ctx, "收到，将持续优化解读内容", Toast.LENGTH_SHORT).show()
                                        }
                                    }
                                    .padding(horizontal = 8.dp, vertical = 4.dp),
                                contentAlignment = Alignment.Center
                            ) {
                                Icon(
                                    painter = painterResource(id = R.drawable.ic_shealth_thumb_down),
                                    contentDescription = "无用",
                                    tint = if (feedbackChoice == -1) mintAccent else idleThumbTint,
                                    modifier = Modifier.size(20.dp)
                                )
                            }
                        }
                    }
                    Spacer(Modifier.height(14.dp))
                }
            }

            // 2) 「体检得分因素 >」白色 26dp 卡片 + 2×2 描边圆角子卡 + 柔和状态胶囊
            item {
                val factorItems = dimensions.take(4).ifEmpty {
                    listOf(
                        PhoneVisualAssets.DimensionScore("心肺循环", active.score.coerceAtLeast(60), android.graphics.Color.rgb(16, 185, 129)),
                        PhoneVisualAssets.DimensionScore("睡眠恢复", active.score.coerceAtLeast(60), android.graphics.Color.rgb(16, 185, 129)),
                        PhoneVisualAssets.DimensionScore("代谢负荷", active.score.coerceAtLeast(60), android.graphics.Color.rgb(16, 185, 129)),
                        PhoneVisualAssets.DimensionScore("身体成分", active.score.coerceAtLeast(60), android.graphics.Color.rgb(16, 185, 129))
                    )
                }
                val linkKeys = listOf("heart_rate", "sleep", "stress", "body_fat")
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = cardBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "体检得分因素",
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(text = "›", fontSize = 20.sp, color = textSecondary)
                        }
                        Spacer(Modifier.height(12.dp))
                        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            for (rowIdx in 0..1) {
                                Row(
                                    modifier = Modifier.fillMaxWidth(),
                                    horizontalArrangement = Arrangement.spacedBy(10.dp)
                                ) {
                                    for (colIdx in 0..1) {
                                        val idx = rowIdx * 2 + colIdx
                                        val d = factorItems.getOrNull(idx)
                                        if (d != null) {
                                            val (pillTxt, pillBg, pillFg) = factorPillColors(d.score, isDark)
                                            Column(
                                                modifier = Modifier
                                                    .weight(1f)
                                                    .clip(RoundedCornerShape(16.dp))
                                                    .border(1.dp, outlineStroke, RoundedCornerShape(16.dp))
                                                    .clickable { jumpMetric(linkKeys.getOrElse(idx) { "heart_rate" }, d.name) }
                                                    .padding(horizontal = 14.dp, vertical = 13.dp)
                                            ) {
                                                Text(
                                                    text = d.name,
                                                    fontSize = 14.sp,
                                                    fontWeight = FontWeight.Bold,
                                                    color = textPrimary,
                                                    maxLines = 1,
                                                    overflow = TextOverflow.Ellipsis
                                                )
                                                Spacer(Modifier.height(18.dp))
                                                Box(
                                                    modifier = Modifier
                                                        .clip(RoundedCornerShape(8.dp))
                                                        .background(pillBg)
                                                        .padding(horizontal = 9.dp, vertical = 3.dp)
                                                ) {
                                                    Text(
                                                        text = pillTxt,
                                                        fontSize = 12.sp,
                                                        fontWeight = FontWeight.Bold,
                                                        color = pillFg
                                                    )
                                                }
                                            }
                                        } else {
                                            Spacer(Modifier.weight(1f))
                                        }
                                    }
                                }
                            }
                        }
                    }
                }
            }

            // 3) 极简堆叠指标详情卡（粗标题 + ⓘ + 灰色摘要/「没有数据」+ 轻盈区间条）
            if (displayMetrics.isNotEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Column(modifier = Modifier.padding(18.dp)) {
                            displayMetrics.forEachIndexed { idx, m ->
                                val band = remember(m) {
                                    PhoneVisualAssets.computeRangeBand(m.key, m.label, m.value, m.status)
                                }
                                val valTxt = if (m.unit.isNotBlank()) "${m.value} ${m.unit}" else m.value
                                Column(
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .clickable { jumpMetric(m.key, m.label) }
                                        .padding(vertical = if (idx == 0) 0.dp else 12.dp)
                                ) {
                                    Row(
                                        modifier = Modifier.fillMaxWidth(),
                                        verticalAlignment = Alignment.CenterVertically
                                    ) {
                                        Text(
                                            text = m.label,
                                            fontSize = 15.5.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = textPrimary,
                                            modifier = Modifier.weight(1f)
                                        )
                                        Box(
                                            modifier = Modifier
                                                .size(20.dp)
                                                .clip(CircleShape)
                                                .border(1.dp, textSecondary, CircleShape)
                                                .clickable {
                                                    val tip = if (band != null) "${m.label} · ${band.statusLabel}" else "${m.label}：来自本次同步记录"
                                                    Toast.makeText(ctx, tip, Toast.LENGTH_SHORT).show()
                                                },
                                            contentAlignment = Alignment.Center
                                        ) {
                                            Text("i", fontSize = 11.sp, fontWeight = FontWeight.Bold, color = textSecondary)
                                        }
                                    }
                                    Spacer(Modifier.height(3.dp))
                                    Text(
                                        text = if (m.value.isBlank() || m.value == "--") "没有数据"
                                        else "本次：$valTxt" + (band?.let { " · ${it.statusLabel}" } ?: ""),
                                        fontSize = 13.sp,
                                        color = textSecondary
                                    )
                                    if (band != null) {
                                        Spacer(Modifier.height(8.dp))
                                        Canvas(
                                            modifier = Modifier
                                                .fillMaxWidth()
                                                .height(8.dp)
                                        ) {
                                            val h = 4.dp.toPx()
                                            val y = (size.height - h) * 0.5f
                                            drawRoundRect(
                                                color = outlineStroke,
                                                topLeft = Offset(0f, y),
                                                size = Size(size.width, h),
                                                cornerRadius = CornerRadius(h * 0.5f, h * 0.5f)
                                            )
                                            val lo = band.idealStart.coerceIn(0f, 1f)
                                            val hi = band.idealEnd.coerceIn(lo, 1f)
                                            drawRoundRect(
                                                color = mintAccent.copy(alpha = 0.28f),
                                                topLeft = Offset(size.width * lo, y),
                                                size = Size(size.width * (hi - lo), h),
                                                cornerRadius = CornerRadius(h * 0.5f, h * 0.5f)
                                            )
                                            val cx = (size.width * band.position.coerceIn(0f, 1f))
                                            drawCircle(
                                                color = if (band.isNormal) mintAccent else Color(0xFFEA580C),
                                                radius = 4.dp.toPx(),
                                                center = Offset(cx, size.height * 0.5f)
                                            )
                                        }
                                    }
                                }
                                if (idx < displayMetrics.lastIndex) {
                                    HorizontalDivider(color = outlineStroke, thickness = 0.6.dp)
                                }
                            }
                        }
                    }
                }
            }

            // 4) 「过去 7 天的体检得分 >」折线图（浅灰折线 + 彩点 + 数值 + 虚线均值线 + 右侧描边「平均值 XX」胶囊）
            item {
                Surface(
                    shape = RoundedCornerShape(26.dp),
                    color = cardBg,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 14.dp, vertical = 6.dp)
                ) {
                    Column(modifier = Modifier.padding(18.dp)) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Text(
                                text = "过去 7 天的体检得分",
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary,
                                modifier = Modifier.weight(1f)
                            )
                            Text(text = "›", fontSize = 20.sp, color = textSecondary)
                        }
                        Spacer(Modifier.height(10.dp))
                        ComposeEnergySevenDayTrend(
                            days = sevenDayPoints,
                            isDark = isDark,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(142.dp)
                        )
                    }
                }
            }

            // 5) 纯净分段健康解读卡片（彻底不含「AI」字样）
            if (sections.isNotEmpty()) {
                item {
                    Surface(
                        shape = RoundedCornerShape(26.dp),
                        color = cardBg,
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 14.dp, vertical = 6.dp)
                    ) {
                        Column(
                            modifier = Modifier
                                .padding(18.dp)
                                .navigationBarsPadding(),
                            verticalArrangement = Arrangement.spacedBy(12.dp)
                        ) {
                            Text(
                                text = "健康解读",
                                fontSize = 16.5.sp,
                                fontWeight = FontWeight.Bold,
                                color = textPrimary
                            )
                            sections.forEachIndexed { idx, sec ->
                                Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                                    Text(
                                        text = sec.title.replace(Regex("""AI\s*"""), ""),
                                        fontSize = 14.5.sp,
                                        fontWeight = FontWeight.Bold,
                                        color = mintAccent
                                    )
                                    Text(
                                        text = sec.body.replace(Regex("""AI\s*"""), ""),
                                        fontSize = 13.8.sp,
                                        lineHeight = 22.sp,
                                        color = textPrimary
                                    )
                                }
                                if (idx < sections.lastIndex) {
                                    HorizontalDivider(color = outlineStroke, thickness = 0.6.dp)
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

private fun factorPillColors(sc: Int, isDark: Boolean): Triple<String, Color, Color> = when {
    sc >= 85 -> Triple("优秀", if (isDark) Color(0xFF123830) else Color(0xFFDCFCE7), if (isDark) Color(0xFF5EEAD4) else Color(0xFF0D9488))
    sc >= 75 -> Triple("良好", if (isDark) Color(0xFF163622) else Color(0xFFE2F8DC), if (isDark) Color(0xFF86EFAC) else Color(0xFF1C8A3E))
    sc >= 60 -> Triple("一般", if (isDark) Color(0xFF3E3012) else Color(0xFFFEF3C7), if (isDark) Color(0xFFFDE047) else Color(0xFFB46E08))
    else -> Triple("注意", if (isDark) Color(0xFF442012) else Color(0xFFFFEDD5), if (isDark) Color(0xFFFDBA74) else Color(0xFFC2410C))
}

private fun buildComposeSevenDayScores(reports: List<HealthReportRecord>): List<Pair<Int, Int?>> {
    val fmt = SimpleDateFormat("yyyy-MM-dd", Locale.US)
    val byDay = HashMap<String, Int>()
    for (r in reports) {
        if (r.score < 0 || r.timestamp <= 0L) continue
        val k = fmt.format(Date(r.timestamp))
        if (!byDay.containsKey(k)) byDay[k] = r.score
    }
    val cal = Calendar.getInstance()
    return (-6..0).map { offset ->
        val c = (cal.clone() as Calendar).apply { add(Calendar.DAY_OF_YEAR, offset) }
        c.get(Calendar.DAY_OF_MONTH) to byDay[fmt.format(c.time)]
    }
}

private fun mascotDrawableForScore(score: Int): Int = when {
    score >= 85 -> R.drawable.ic_vitality_char_excellent
    score >= 70 || score < 0 -> R.drawable.ic_vitality_char_good
    score >= 55 -> R.drawable.ic_vitality_char_fair
    else -> R.drawable.ic_vitality_char_need_attention
}

@Composable
private fun ComposeMintMascot(score: Int, isDark: Boolean, modifier: Modifier = Modifier) {
    Canvas(modifier = modifier) {
        val w = size.width
        val h = size.height
        val cx = w * 0.5f
        val baseCol = when {
            score >= 85 -> Color(0xFF2DD4A8)
            score >= 70 -> Color(0xFF34D399)
            score >= 0 -> Color(0xFF6EE0B4)
            else -> Color(0xFF9CAEA8)
        }
        val hiCol = Color(
            red = (baseCol.red + 0.18f).coerceAtMost(1f),
            green = (baseCol.green + 0.13f).coerceAtMost(1f),
            blue = (baseCol.blue + 0.14f).coerceAtMost(1f)
        )
        val lowCol = Color(
            red = (baseCol.red - 0.10f).coerceAtLeast(0f),
            green = (baseCol.green - 0.15f).coerceAtLeast(0f),
            blue = (baseCol.blue - 0.11f).coerceAtLeast(0f)
        )
        val faceCol = if (isDark) Color(0xFF122A22) else Color(0xFF1C4234)
        // Shadow
        drawOval(
            color = Color(0xFF0C5C44).copy(alpha = if (isDark) 0.28f else 0.11f),
            topLeft = Offset(cx - w * 0.28f, h * 0.84f),
            size = Size(w * 0.56f, h * 0.10f)
        )
        // Body
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(hiCol, baseCol, lowCol),
                center = Offset(cx - w * 0.08f, h * 0.58f),
                radius = w * 0.42f
            ),
            topLeft = Offset(cx - w * 0.34f, h * 0.40f),
            size = Size(w * 0.68f, h * 0.48f),
            cornerRadius = CornerRadius(w * 0.28f, w * 0.24f)
        )
        // Head
        drawRoundRect(
            brush = Brush.radialGradient(
                colors = listOf(hiCol, baseCol, lowCol),
                center = Offset(cx - w * 0.08f, h * 0.28f),
                radius = w * 0.36f
            ),
            topLeft = Offset(cx - w * 0.30f, h * 0.14f),
            size = Size(w * 0.60f, h * 0.40f),
            cornerRadius = CornerRadius(w * 0.26f, w * 0.22f)
        )
        // Cheeks
        drawCircle(Color.White.copy(alpha = 0.34f), radius = w * 0.036f, center = Offset(cx - w * 0.14f, h * 0.36f))
        drawCircle(Color.White.copy(alpha = 0.34f), radius = w * 0.036f, center = Offset(cx + w * 0.14f, h * 0.36f))
        // Eyes
        drawCircle(faceCol, radius = w * 0.025f, center = Offset(cx - w * 0.095f, h * 0.31f))
        drawCircle(faceCol, radius = w * 0.025f, center = Offset(cx + w * 0.095f, h * 0.31f))
        // Smile
        drawArc(
            color = faceCol,
            startAngle = 18f,
            sweepAngle = 144f,
            useCenter = false,
            topLeft = Offset(cx - w * 0.055f, h * 0.32f),
            size = Size(w * 0.11f, h * 0.07f),
            style = Stroke(width = w * 0.024f, cap = StrokeCap.Round)
        )
    }
}

@Composable
private fun ComposeEnergySevenDayTrend(
    days: List<Pair<Int, Int?>>,
    isDark: Boolean,
    modifier: Modifier = Modifier
) {
    Canvas(modifier = modifier) {
        if (days.isEmpty()) return@Canvas
        val w = size.width
        val h = size.height
        val rightPillW = 68.dp.toPx()
        val chartW = (w - rightPillW - 6.dp.toPx()).coerceAtLeast(80.dp.toPx())
        val topPad = 24.dp.toPx()
        val botPad = 26.dp.toPx()
        val chartH = (h - topPad - botPad).coerceAtLeast(36.dp.toPx())

        val scored = days.mapNotNull { it.second }
        val avg = if (scored.isNotEmpty()) scored.average().toInt() else 0
        val minV = ((scored.minOrNull() ?: 50) - 10).coerceIn(0, 80)
        val maxV = ((scored.maxOrNull() ?: 90) + 10).coerceIn(minV + 20, 100)
        fun yFor(v: Int): Float = topPad + chartH * (1f - ((v - minV).toFloat() / (maxV - minV).coerceAtLeast(1)))

        val txtPaint = android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG).apply {
            textAlign = android.graphics.Paint.Align.CENTER
        }
        val lineColor = if (isDark) Color(0xFF565C66) else Color(0xFFD6DAE0)
        val pillStroke = if (isDark) Color(0xFF4E545C) else Color(0xFFDADEE4)

        if (scored.isNotEmpty()) {
            val ay = yFor(avg)
            drawLine(
                color = pillStroke,
                start = Offset(0f, ay),
                end = Offset(chartW + 2.dp.toPx(), ay),
                strokeWidth = 1.1.dp.toPx(),
                pathEffect = PathEffect.dashPathEffect(floatArrayOf(3.dp.toPx(), 5.dp.toPx()), 0f)
            )
            val pillLeft = chartW + 6.dp.toPx()
            val pillH = 22.dp.toPx()
            drawRoundRect(
                color = pillStroke,
                topLeft = Offset(pillLeft, ay - pillH * 0.5f),
                size = Size(w - pillLeft - 1.dp.toPx(), pillH),
                cornerRadius = CornerRadius(6.dp.toPx(), 6.dp.toPx()),
                style = Stroke(width = 1.dp.toPx())
            )
            txtPaint.textSize = 10.5.dp.toPx()
            txtPaint.typeface = android.graphics.Typeface.DEFAULT
            txtPaint.color = if (isDark) android.graphics.Color.rgb(174, 180, 188) else android.graphics.Color.rgb(112, 118, 126)
            drawContext.canvas.nativeCanvas.drawText("平均值 $avg", (pillLeft + w - 1.dp.toPx()) * 0.5f, ay + 3.8.dp.toPx(), txtPaint)
        }

        val colW = chartW / days.size
        val pts = ArrayList<Triple<Float, Float, Int>>()
        days.forEachIndexed { idx, (dom, sc) ->
            val cx = colW * (idx + 0.5f)
            if (sc != null) pts.add(Triple(cx, yFor(sc), sc))
            val isToday = idx == days.lastIndex
            txtPaint.textSize = 11.5.dp.toPx()
            txtPaint.typeface = if (isToday) android.graphics.Typeface.DEFAULT_BOLD else android.graphics.Typeface.DEFAULT
            txtPaint.color = if (isToday) {
                if (isDark) android.graphics.Color.rgb(250, 250, 255) else android.graphics.Color.rgb(20, 24, 28)
            } else {
                if (isDark) android.graphics.Color.rgb(142, 148, 156) else android.graphics.Color.rgb(118, 124, 132)
            }
            drawContext.canvas.nativeCanvas.drawText(dom.toString(), cx, h - 4.dp.toPx(), txtPaint)
        }

        for (i in 0 until pts.size - 1) {
            drawLine(
                color = lineColor,
                start = Offset(pts[i].first, pts[i].second),
                end = Offset(pts[i + 1].first, pts[i + 1].second),
                strokeWidth = 2.8.dp.toPx(),
                cap = StrokeCap.Round
            )
        }
        pts.forEach { (px, py, sc) ->
            val cInt = when {
                sc >= 85 -> android.graphics.Color.rgb(13, 148, 136)
                sc >= 75 -> android.graphics.Color.rgb(16, 185, 129)
                sc >= 60 -> android.graphics.Color.rgb(217, 155, 24)
                else -> android.graphics.Color.rgb(234, 98, 42)
            }
            drawCircle(color = Color(cInt), radius = 4.4.dp.toPx(), center = Offset(px, py))
            txtPaint.textSize = 13.dp.toPx()
            txtPaint.typeface = android.graphics.Typeface.DEFAULT_BOLD
            txtPaint.color = cInt
            drawContext.canvas.nativeCanvas.drawText("$sc", px, py - 9.dp.toPx(), txtPaint)
        }
    }
}

private fun formatDateHeading(ts: Long): String =
    SimpleDateFormat("M月d日 EEEE HH:mm", Locale.CHINA).format(Date(ts))
