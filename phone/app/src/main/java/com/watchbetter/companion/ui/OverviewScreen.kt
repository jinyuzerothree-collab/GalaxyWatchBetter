package com.watchbetter.companion.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.Build
import androidx.compose.material.icons.rounded.CheckCircle
import androidx.compose.material.icons.rounded.Close
import androidx.compose.material.icons.rounded.Favorite
import androidx.compose.material.icons.rounded.Phone
import androidx.compose.material.icons.rounded.PlayArrow
import androidx.compose.material.icons.rounded.Settings
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.ElevatedCard
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.RadioButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.watchbetter.companion.AiConfig
import com.watchbetter.companion.HealthReportRecord
import com.watchbetter.companion.LinkHub
import com.watchbetter.companion.MetricItem
import com.watchbetter.companion.hook.PhoneHookPrefs
import com.watchbetter.companion.hook.PhoneHookPrefs.PhoneRegionProfile
import com.watchbetter.companion.hook.PhoneHookPrefs.PhoneRegionSection
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

data class PhonePatchUiState(
    val moduleActive: Boolean,
    val shmInstalled: Boolean,
    val shealthInstalled: Boolean,
    val shmUnlockEnabled: Boolean,
    val shealthReportEnabled: Boolean,
    val shealthCapabilityEnabled: Boolean
)

@Composable
fun OverviewScreen(
    linkState: LinkHub.LinkState,
    aiConfig: AiConfig,
    latestReport: HealthReportRecord?,
    hasBtPermission: Boolean,
    hasNotifPermission: Boolean,
    hasCalendarPermission: Boolean = true,
    patchState: PhonePatchUiState,
    onToggleShmUnlock: (Boolean) -> Unit,
    onToggleSHealthReport: (Boolean) -> Unit,
    onToggleSHealthCapability: (Boolean) -> Unit,
    onLaunchShm: () -> Unit,
    onLaunchSHealth: () -> Unit,
    onExportPlainDb: () -> Unit,
    onRequestPermissions: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit,
    onOpenReport: (HealthReportRecord) -> Unit,
    onOpenAiSettings: () -> Unit,
    onRunDemoCheckup: () -> Unit,
    regionProfiles: Map<PhoneRegionSection, PhoneRegionProfile> = emptyMap(),
    onSetRegionProfile: (PhoneRegionSection, PhoneRegionProfile) -> Unit = { _, _ -> },
    onResetRegionProfiles: () -> Unit = {}
) {
    var showDevDialog by remember { mutableStateOf(false) }
    val ctx = androidx.compose.ui.platform.LocalContext.current
    val versionName = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty().ifBlank { "2.0.0" }
    }
    LazyColumn(
        modifier = Modifier.fillMaxSize(),
        contentPadding = PaddingValues(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 108.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp)
    ) {
        item {
            WatchConnectionHeroCard(
                linkState = linkState,
                hasBtPermission = hasBtPermission,
                hasNotifPermission = hasNotifPermission,
                hasCalendarPermission = hasCalendarPermission,
                onRequestPermissions = onRequestPermissions,
                onStartService = onStartService,
                onStopService = onStopService
            )
        }

        item {
            PhonePatchControlCard(
                state = patchState,
                onToggleShmUnlock = onToggleShmUnlock,
                onToggleSHealthReport = onToggleSHealthReport,
                onToggleSHealthCapability = onToggleSHealthCapability,
                onLaunchShm = onLaunchShm,
                onLaunchSHealth = onLaunchSHealth,
                onExportPlainDb = onExportPlainDb
            )
        }

        item {
            PhoneRegionRoutingCard(
                regionProfiles = regionProfiles,
                onSetRegionProfile = onSetRegionProfile,
                onResetRegionProfiles = onResetRegionProfiles
            )
        }

        item {
            AiEngineQuickCard(
                aiConfig = aiConfig,
                onOpenAiSettings = onOpenAiSettings
            )
        }

        if (latestReport != null) {
            item {
                LatestReportPreviewCard(
                    report = latestReport,
                    onClick = { onOpenReport(latestReport) }
                )
            }

            if (latestReport.metrics.isNotEmpty()) {
                item {
                    Text(
                        text = "最近一次体检指标",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.SemiBold,
                        modifier = Modifier.padding(top = 4.dp, start = 4.dp)
                    )
                }
                item {
                    MetricsTwoColumnGrid(metrics = latestReport.metrics)
                }
            }
        } else {
            item {
                EmptyCheckupCard(
                    aiConfigured = aiConfig.isReady(),
                    onOpenAiSettings = onOpenAiSettings,
                    onRunDemoCheckup = onRunDemoCheckup
                )
            }
        }

        item {
            ElevatedCard(
                shape = RoundedCornerShape(20.dp),
                modifier = Modifier
                    .fillMaxWidth()
                    .clickable { showDevDialog = true }
            ) {
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(16.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Box(
                        modifier = Modifier
                            .size(42.dp)
                            .clip(RoundedCornerShape(12.dp))
                            .background(Color(0xFF10B981).copy(alpha = 0.14f)),
                        contentAlignment = Alignment.Center
                    ) {
                        Icon(
                            imageVector = Icons.Rounded.Star,
                            contentDescription = null,
                            tint = Color(0xFF059669)
                        )
                    }
                    Spacer(Modifier.width(12.dp))
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = "开发者详情",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = "Galaxy WatchBetter · v$versionName · 酷安 @雪糕Ovo",
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant
                        )
                    }
                }
            }
        }
    }

    if (showDevDialog) {
        AlertDialog(
            onDismissRequest = { showDevDialog = false },
            title = { Text("Galaxy WatchBetter") },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("版本：v$versionName", style = MaterialTheme.typography.bodyMedium, fontWeight = FontWeight.SemiBold)
                    Text("开发者：酷安 @雪糕Ovo", style = MaterialTheme.typography.bodyMedium)
                    Text("声明：仅学习交流，请在下载后 24 小时删除。", style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            },
            confirmButton = {
                TextButton(onClick = { showDevDialog = false }) { Text("知道了") }
            }
        )
    }
}

@Composable
private fun WatchConnectionHeroCard(
    linkState: LinkHub.LinkState,
    hasBtPermission: Boolean,
    hasNotifPermission: Boolean,
    hasCalendarPermission: Boolean,
    onRequestPermissions: () -> Unit,
    onStartService: () -> Unit,
    onStopService: () -> Unit
) {
    val (badgeColor, badgeIcon, title, subtitle) = when (linkState) {
        is LinkHub.LinkState.Connected -> Quad(
            Color(0xFF16A34A),
            Icons.Rounded.CheckCircle,
            "已直连 · ${linkState.watchName}",
            "专属健康通道在线，手表体检完自动回传分析"
        )
        is LinkHub.LinkState.WatchManagerOnline -> Quad(
            Color(0xFF2563EB),
            Icons.Rounded.CheckCircle,
            "手表在线 · ${linkState.watchName}",
            "三星手表管理器蓝牙已连通，正在按需握手专属健康通道"
        )
        LinkHub.LinkState.Listening -> Quad(
            MaterialTheme.colorScheme.primary,
            Icons.Rounded.Phone,
            "等待手表连入蓝牙",
            "检测到 Galaxy Wearable 连接手表后将自动建立通道"
        )
        LinkHub.LinkState.BluetoothDisabled -> Quad(
            MaterialTheme.colorScheme.error,
            Icons.Rounded.Warning,
            "蓝牙未开启",
            "请开启手机蓝牙以接收手表体检数据"
        )
        LinkHub.LinkState.NoPermission -> Quad(
            MaterialTheme.colorScheme.error,
            Icons.Rounded.Warning,
            "缺少蓝牙连接权限",
            "Android 12+ 需要授予「附近设备」权限才能建立通道"
        )
        is LinkHub.LinkState.Error -> Quad(
            MaterialTheme.colorScheme.error,
            Icons.Rounded.Warning,
            "链路异常",
            linkState.reason
        )
        LinkHub.LinkState.Stopped -> Quad(
            MaterialTheme.colorScheme.outline,
            Icons.Rounded.Phone,
            "同步服务未启动",
            "启动后台服务以接收手表全身体检并自动生成图文报告"
        )
    }

    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(48.dp)
                        .clip(CircleShape)
                        .background(badgeColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = badgeIcon,
                        contentDescription = null,
                        tint = badgeColor,
                        modifier = Modifier.size(26.dp)
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = title,
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = subtitle,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(14.dp))

            Row(
                modifier = Modifier.horizontalScroll(rememberScrollState()),
                horizontalArrangement = Arrangement.spacedBy(8.dp)
            ) {
                PermissionChip(label = "蓝牙连接", granted = hasBtPermission)
                PermissionChip(label = "通知提醒", granted = hasNotifPermission)
                PermissionChip(label = "手机日程", granted = hasCalendarPermission)
            }

            Spacer(Modifier.height(16.dp))

            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                if (!hasBtPermission || !hasNotifPermission || !hasCalendarPermission) {
                    Button(
                        onClick = onRequestPermissions,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.CheckCircle, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("一键授权")
                    }
                }
                val isRunning = linkState !is LinkHub.LinkState.Stopped
                if (!isRunning) {
                    Button(
                        onClick = onStartService,
                        enabled = hasBtPermission,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.PlayArrow, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("启动同步服务")
                    }
                } else {
                    OutlinedButton(
                        onClick = onStopService,
                        modifier = Modifier.weight(1f),
                        shape = RoundedCornerShape(14.dp)
                    ) {
                        Icon(Icons.Rounded.Close, null, modifier = Modifier.size(18.dp))
                        Spacer(Modifier.width(6.dp))
                        Text("停止服务")
                    }
                }
            }
        }
    }
}

@Composable
private fun PermissionChip(label: String, granted: Boolean) {
    val bg = if (granted) Color(0xFF16A34A).copy(alpha = 0.12f)
    else MaterialTheme.colorScheme.errorContainer
    val fg = if (granted) Color(0xFF15803D) else MaterialTheme.colorScheme.onErrorContainer
    Surface(
        color = bg,
        shape = RoundedCornerShape(999.dp)
    ) {
        Row(
            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Icon(
                imageVector = if (granted) Icons.Rounded.CheckCircle else Icons.Rounded.Warning,
                contentDescription = null,
                tint = fg,
                modifier = Modifier.size(14.dp)
            )
            Spacer(Modifier.width(4.dp))
            Text(
                text = if (granted) "$label 已就绪" else "需授权 $label",
                style = MaterialTheme.typography.labelSmall,
                color = fg,
                fontWeight = FontWeight.Medium
            )
        }
    }
}

@Composable
private fun AiEngineQuickCard(
    aiConfig: AiConfig,
    onOpenAiSettings: () -> Unit
) {
    val preset = aiConfig.preset()
    ElevatedCard(
        shape = RoundedCornerShape(20.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onOpenAiSettings)
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(16.dp),
            verticalAlignment = Alignment.CenterVertically
        ) {
            Box(
                modifier = Modifier
                    .size(42.dp)
                    .clip(RoundedCornerShape(12.dp))
                    .background(MaterialTheme.colorScheme.primaryContainer),
                contentAlignment = Alignment.Center
            ) {
                Icon(
                    imageVector = Icons.Rounded.Star,
                    contentDescription = null,
                    tint = MaterialTheme.colorScheme.onPrimaryContainer
                )
            }
            Spacer(Modifier.width(12.dp))
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = if (aiConfig.isReady()) {
                        "${preset.displayName} · ${aiConfig.model}"
                    } else {
                        "尚未配置 AI 大模型 Key"
                    },
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.SemiBold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                Text(
                    text = if (aiConfig.isReady()) {
                        "收到手表体检自动分析并回推结果"
                    } else {
                        "点击配置 DeepSeek / OpenAI / Gemini / Claude 等顶级模型"
                    },
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant
                )
            }
            Icon(
                imageVector = Icons.Rounded.Settings,
                contentDescription = "配置模型",
                tint = MaterialTheme.colorScheme.primary
            )
        }
    }
}

@Composable
private fun LatestReportPreviewCard(
    report: HealthReportRecord,
    onClick: () -> Unit
) {
    val scoreColor = when {
        report.score >= 85 -> Color(0xFF16A34A)
        report.score >= 70 -> Color(0xFF0A66C2)
        report.score >= 0 -> Color(0xFFD97706)
        else -> MaterialTheme.colorScheme.outline
    }

    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier
            .fillMaxWidth()
            .clickable(onClick = onClick)
    ) {
        Column(modifier = Modifier.padding(18.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(
                    modifier = Modifier
                        .size(56.dp)
                        .clip(CircleShape)
                        .background(scoreColor.copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Text(
                        text = if (report.score >= 0) "${report.score}" else "—",
                        style = MaterialTheme.typography.titleLarge,
                        fontWeight = FontWeight.ExtraBold,
                        color = scoreColor
                    )
                }
                Spacer(Modifier.width(14.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "最新全身体检解读",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "${formatTime(report.timestamp)} · ${report.model.ifBlank { report.providerName }}",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }
            Spacer(Modifier.height(12.dp))
            Text(
                text = when {
                    report.watchSummary.isNotBlank() -> report.watchSummary
                    report.fullReport.isNotBlank() -> report.fullReport.take(160)
                    report.errorMessage.isNotBlank() -> report.errorMessage
                    else -> "等待分析..."
                },
                style = MaterialTheme.typography.bodyMedium,
                maxLines = 4,
                overflow = TextOverflow.Ellipsis,
                color = MaterialTheme.colorScheme.onSurface
            )
        }
    }
}

@Composable
fun MetricsTwoColumnGrid(metrics: List<MetricItem>) {
    Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
        metrics.chunked(2).forEach { rowItems ->
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                rowItems.forEach { item ->
                    MetricCard(item = item, modifier = Modifier.weight(1f))
                }
                if (rowItems.size == 1) {
                    Spacer(modifier = Modifier.weight(1f))
                }
            }
        }
    }
}

@Composable
private fun MetricCard(item: MetricItem, modifier: Modifier = Modifier) {
    val accent = when (item.status.lowercase()) {
        "high", "warn", "warning" -> Color(0xFFD97706)
        "low", "alert", "error" -> Color(0xFFDC2626)
        else -> MaterialTheme.colorScheme.primary
    }
    Surface(
        modifier = modifier,
        shape = RoundedCornerShape(18.dp),
        color = MaterialTheme.colorScheme.surface,
        tonalElevation = 2.dp
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Icon(
                    imageVector = Icons.Rounded.Favorite,
                    contentDescription = null,
                    tint = accent,
                    modifier = Modifier.size(14.dp)
                )
                Spacer(Modifier.width(6.dp))
                Text(
                    text = item.label,
                    style = MaterialTheme.typography.labelMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
            Spacer(Modifier.height(8.dp))
            Row(verticalAlignment = Alignment.Bottom) {
                Text(
                    text = item.value,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
                if (item.unit.isNotBlank()) {
                    Spacer(Modifier.width(4.dp))
                    Text(
                        text = item.unit,
                        style = MaterialTheme.typography.labelSmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 3.dp)
                    )
                }
            }
            if (item.source.isNotBlank()) {
                Spacer(Modifier.height(4.dp))
                Text(
                    text = item.source,
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant.copy(alpha = 0.75f),
                    maxLines = 1,
                    overflow = TextOverflow.Ellipsis
                )
            }
        }
    }
}

@Composable
private fun EmptyCheckupCard(
    aiConfigured: Boolean,
    onOpenAiSettings: () -> Unit,
    onRunDemoCheckup: () -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(
            modifier = Modifier
                .fillMaxWidth()
                .padding(22.dp),
            horizontalAlignment = Alignment.CenterHorizontally
        ) {
            Icon(
                imageVector = Icons.Rounded.Build,
                contentDescription = null,
                tint = MaterialTheme.colorScheme.primary,
                modifier = Modifier.size(36.dp)
            )
            Spacer(Modifier.height(10.dp))
            Text(
                text = "还没有体检报告",
                style = MaterialTheme.typography.titleMedium,
                fontWeight = FontWeight.Bold
            )
            Spacer(Modifier.height(6.dp))
            Text(
                text = "在手表端三星健康点「全身体检」或表盘小组件完成扫描后，完整图文图表报告会自动同步至此。",
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
            Spacer(Modifier.height(16.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (!aiConfigured) {
                    Button(onClick = onOpenAiSettings, shape = RoundedCornerShape(14.dp)) {
                        Text("去配置大模型")
                    }
                } else {
                    FilledTonalButton(onClick = onRunDemoCheckup, shape = RoundedCornerShape(14.dp)) {
                        Text("模拟一次体检测试")
                    }
                }
            }
        }
    }
}

@Composable
private fun PhonePatchControlCard(
    state: PhonePatchUiState,
    onToggleShmUnlock: (Boolean) -> Unit,
    onToggleSHealthReport: (Boolean) -> Unit,
    onToggleSHealthCapability: (Boolean) -> Unit,
    onLaunchShm: () -> Unit,
    onLaunchSHealth: () -> Unit,
    onExportPlainDb: () -> Unit
) {
    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(
                            (if (state.moduleActive) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary)
                                .copy(alpha = 0.14f)
                        ),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = if (state.moduleActive) Icons.Rounded.CheckCircle else Icons.Rounded.Build,
                        contentDescription = null,
                        tint = if (state.moduleActive) Color(0xFF16A34A) else MaterialTheme.colorScheme.primary,
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "手机端 SHM & 三星健康补丁",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = if (state.moduleActive) {
                            "手机 LSPosed 模块已激活 · 保持原厂包名直连手表"
                        } else {
                            "在手机 LSPosed 启用本模块并勾选 SHM / 三星健康"
                        },
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                PermissionChip(label = "手机 SHM", granted = state.shmInstalled)
                PermissionChip(label = "手机三星健康", granted = state.shealthInstalled)
            }

            Spacer(Modifier.height(14.dp))
            PatchSwitchRow(
                title = "SHM 手机端全功能解锁",
                subtitle = "免三星机型/地区/Root/强更 · 血压 + ECG2/IHRN + 呼吸暂停",
                checked = state.shmUnlockEnabled,
                onCheckedChange = onToggleShmUnlock
            )
            Spacer(Modifier.height(8.dp))
            PatchSwitchRow(
                title = "三星健康首页平铺全身体检卡片",
                subtitle = "精确匹配原版高度与底色，带转场动画页内打开图文图表报告",
                checked = state.shealthReportEnabled,
                onCheckedChange = onToggleSHealthReport
            )
            Spacer(Modifier.height(8.dp))
            PatchSwitchRow(
                title = "三星健康高阶能力门禁解锁",
                subtitle = "放行 Vitals/训练负荷/能量分/血管负荷/抗氧化与开发者开关",
                checked = state.shealthCapabilityEnabled,
                onCheckedChange = onToggleSHealthCapability
            )

            Spacer(Modifier.height(14.dp))
            Row(
                modifier = Modifier.fillMaxWidth(),
                horizontalArrangement = Arrangement.spacedBy(10.dp)
            ) {
                FilledTonalButton(
                    onClick = onLaunchShm,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(if (state.shmInstalled) "打开手机 SHM" else "SHM 未安装")
                }
                OutlinedButton(
                    onClick = onLaunchSHealth,
                    modifier = Modifier.weight(1f),
                    shape = RoundedCornerShape(14.dp)
                ) {
                    Text(if (state.shealthInstalled) "打开三星健康" else "三星健康未装")
                }
            }
            Spacer(Modifier.height(8.dp))
            OutlinedButton(
                onClick = onExportPlainDb,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("解密导出三星健康全量明文库 (.db)")
            }
        }
    }
}

@Composable
private fun PatchSwitchRow(
    title: String,
    subtitle: String,
    checked: Boolean,
    onCheckedChange: (Boolean) -> Unit
) {
    Row(
        modifier = Modifier
            .fillMaxWidth()
            .clip(RoundedCornerShape(14.dp))
            .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
            .clickable { onCheckedChange(!checked) }
            .padding(horizontal = 14.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically
    ) {
        Column(modifier = Modifier.weight(1f)) {
            Text(
                text = title,
                style = MaterialTheme.typography.bodyMedium,
                fontWeight = FontWeight.SemiBold
            )
            Text(
                text = subtitle,
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant
            )
        }
        Spacer(Modifier.width(10.dp))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun PhoneRegionRoutingCard(
    regionProfiles: Map<PhoneRegionSection, PhoneRegionProfile>,
    onSetRegionProfile: (PhoneRegionSection, PhoneRegionProfile) -> Unit,
    onResetRegionProfiles: () -> Unit
) {
    var editingSection by remember { mutableStateOf<PhoneRegionSection?>(null) }

    ElevatedCard(
        shape = RoundedCornerShape(24.dp),
        colors = CardDefaults.elevatedCardColors(
            containerColor = MaterialTheme.colorScheme.surface
        ),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(20.dp)) {
            Row(
                modifier = Modifier.fillMaxWidth(),
                verticalAlignment = Alignment.CenterVertically
            ) {
                Box(
                    modifier = Modifier
                        .size(40.dp)
                        .clip(CircleShape)
                        .background(Color(0xFF0EA5E9).copy(alpha = 0.14f)),
                    contentAlignment = Alignment.Center
                ) {
                    Icon(
                        imageVector = Icons.Rounded.Settings,
                        contentDescription = null,
                        tint = Color(0xFF0284C7),
                        modifier = Modifier.size(22.dp)
                    )
                }
                Spacer(Modifier.width(12.dp))
                Column(modifier = Modifier.weight(1f)) {
                    Text(
                        text = "应用分区分流（手机端）",
                        style = MaterialTheme.typography.titleMedium,
                        fontWeight = FontWeight.Bold
                    )
                    Text(
                        text = "按板块独立指定地区，默认即为最优组合 · 重开对应应用生效",
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant
                    )
                }
            }

            Spacer(Modifier.height(12.dp))
            PhoneRegionSection.entries.forEachIndexed { idx, section ->
                if (idx > 0) Spacer(Modifier.height(8.dp))
                val cur = regionProfiles[section] ?: section.optimalDefault
                val isOptimal = cur == section.optimalDefault
                Row(
                    modifier = Modifier
                        .fillMaxWidth()
                        .clip(RoundedCornerShape(14.dp))
                        .background(MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.45f))
                        .clickable { editingSection = section }
                        .padding(horizontal = 14.dp, vertical = 12.dp),
                    verticalAlignment = Alignment.CenterVertically
                ) {
                    Column(modifier = Modifier.weight(1f)) {
                        Text(
                            text = section.title,
                            style = MaterialTheme.typography.bodyMedium,
                            fontWeight = FontWeight.SemiBold
                        )
                        Text(
                            text = section.desc,
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                    Spacer(Modifier.width(10.dp))
                    Surface(
                        shape = RoundedCornerShape(999.dp),
                        color = (if (isOptimal) Color(0xFF16A34A) else Color(0xFF0284C7)).copy(alpha = 0.14f)
                    ) {
                        Text(
                            text = if (isOptimal) "${cur.shortLabel}·推荐" else cur.shortLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.SemiBold,
                            color = if (isOptimal) Color(0xFF15803D) else Color(0xFF0369A1),
                            modifier = Modifier.padding(horizontal = 10.dp, vertical = 5.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.height(12.dp))
            OutlinedButton(
                onClick = onResetRegionProfiles,
                modifier = Modifier.fillMaxWidth(),
                shape = RoundedCornerShape(14.dp)
            ) {
                Text("恢复全部最优默认（天气国行 · 健康美版 · SHM韩版）")
            }
        }
    }

    val sec = editingSection
    if (sec != null) {
        val current = regionProfiles[sec] ?: sec.optimalDefault
        AlertDialog(
            onDismissRequest = { editingSection = null },
            title = { Text(sec.title) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
                    Text(
                        text = sec.desc,
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                        modifier = Modifier.padding(bottom = 8.dp)
                    )
                    PhoneRegionProfile.entries.forEach { profile ->
                        val isRec = profile == sec.optimalDefault
                        Row(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(10.dp))
                                .clickable {
                                    onSetRegionProfile(sec, profile)
                                    editingSection = null
                                }
                                .padding(horizontal = 4.dp, vertical = 6.dp),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            RadioButton(
                                selected = current == profile,
                                onClick = {
                                    onSetRegionProfile(sec, profile)
                                    editingSection = null
                                }
                            )
                            Spacer(Modifier.width(6.dp))
                            Column(modifier = Modifier.weight(1f)) {
                                Text(
                                    text = if (isRec) "${profile.displayName} · 推荐" else profile.displayName,
                                    style = MaterialTheme.typography.bodyMedium,
                                    fontWeight = if (current == profile) FontWeight.Bold else FontWeight.Normal
                                )
                                if (profile != PhoneRegionProfile.SYSTEM) {
                                    val extra = if (sec == PhoneRegionSection.WATCH7_WEATHER) " · CP=${profile.weatherCp}" else ""
                                    Text(
                                        text = "ISO=${profile.iso} · CSC=${profile.salesCode}$extra",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                } else {
                                    Text(
                                        text = "不覆写地区，保持系统原本区域",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = MaterialTheme.colorScheme.onSurfaceVariant
                                    )
                                }
                            }
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(onClick = { editingSection = null }) { Text("关闭") }
            }
        )
    }
}

private data class Quad<A, B, C, D>(val first: A, val second: B, val third: C, val fourth: D)

fun formatTime(ts: Long): String {
    if (ts <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
}
