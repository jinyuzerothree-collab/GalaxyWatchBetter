package com.watchbetter.companion

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.SystemBarStyle
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.rounded.DateRange
import androidx.compose.material.icons.rounded.Home
import androidx.compose.material.icons.rounded.Star
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.core.view.WindowCompat
import com.watchbetter.companion.hook.CompanionHookStatus
import com.watchbetter.companion.hook.PhoneHookEntry
import com.watchbetter.companion.hook.PhoneHookPrefs
import com.watchbetter.companion.ui.AiSettingsScreen
import com.watchbetter.companion.ui.OverviewScreen
import com.watchbetter.companion.ui.ReportDetailScreen
import com.watchbetter.companion.ui.ReportsListScreen
import com.watchbetter.companion.ui.theme.CompanionTheme
import kotlinx.coroutines.launch
import org.json.JSONArray
import org.json.JSONObject

class MainActivity : ComponentActivity() {

    private var hasBtPermState = mutableStateOf(false)
    private var hasNotifPermState = mutableStateOf(true)
    private var hasCalendarPermState = mutableStateOf(false)
    private var openReportIdState = mutableStateOf<String?>(null)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissions()
        if (hasBtPermState.value) {
            CompanionLinkService.startSafely(this)
        }
        if (hasCalendarPermState.value) {
            val res = PhoneCalendarReminderSync.flushPendingIfPermitted(this)
            if (res != null && res.message.isNotBlank()) {
                android.widget.Toast.makeText(this, res.message, android.widget.Toast.LENGTH_SHORT).show()
            }
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        enableEdgeToEdge(
            statusBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT),
            navigationBarStyle = SystemBarStyle.auto(android.graphics.Color.TRANSPARENT, android.graphics.Color.TRANSPARENT)
        )
        WindowCompat.setDecorFitsSystemWindows(window, false)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            window.isNavigationBarContrastEnforced = false
            window.isStatusBarContrastEnforced = false
        }
        @Suppress("DEPRECATION")
        run {
            window.statusBarColor = android.graphics.Color.TRANSPARENT
            window.navigationBarColor = android.graphics.Color.TRANSPARENT
        }
        super.onCreate(savedInstanceState)

        AiConfigStore.init(this)
        ReportRepository.init(this)
        refreshPermissions()
        openReportIdState.value = intent?.getStringExtra(EXTRA_OPEN_REPORT_ID)

        if (hasBtPermState.value) {
            CompanionLinkService.startSafely(this)
        }

        setContent {
            CompanionTheme {
                CompanionAppRoot(
                    activity = this,
                    hasBtPermission = hasBtPermState.value,
                    hasNotifPermission = hasNotifPermState.value,
                    hasCalendarPermission = hasCalendarPermState.value,
                    pendingOpenReportId = openReportIdState.value,
                    onConsumeOpenReportId = { openReportIdState.value = null },
                    onRequestPermissions = { requestMissingPermissions() }
                )
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        val id = intent.getStringExtra(EXTRA_OPEN_REPORT_ID)
        if (!id.isNullOrBlank()) {
            openReportIdState.value = id
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
        if (hasCalendarPermState.value) {
            PhoneCalendarReminderSync.flushPendingIfPermitted(this)
        }
    }

    private fun refreshPermissions() {
        hasBtPermState.value = CompanionLinkService.hasBluetoothConnectPermission(this)
        hasNotifPermState.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else {
            true
        }
        hasCalendarPermState.value = PhoneCalendarReminderSync.hasCalendarPermission(this)
    }

    private fun requestMissingPermissions() {
        val req = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBtPermState.value) {
            req += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPermState.value) {
            req += Manifest.permission.POST_NOTIFICATIONS
        }
        if (!hasCalendarPermState.value) {
            req += Manifest.permission.READ_CALENDAR
            req += Manifest.permission.WRITE_CALENDAR
        }
        if (req.isNotEmpty()) {
            permLauncher.launch(req.toTypedArray())
        }
    }

    companion object {
        const val EXTRA_OPEN_REPORT_ID = "open_report_id"
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun CompanionAppRoot(
    activity: MainActivity,
    hasBtPermission: Boolean,
    hasNotifPermission: Boolean,
    hasCalendarPermission: Boolean,
    pendingOpenReportId: String?,
    onConsumeOpenReportId: () -> Unit,
    onRequestPermissions: () -> Unit
) {
    val linkState by LinkHub.state.collectAsState()
    val aiConfig by AiConfigStore.config.collectAsState()
    val reports by ReportRepository.reports.collectAsState()

    var selectedTab by remember { mutableIntStateOf(0) }
    var activeReportId by remember { mutableStateOf<String?>(null) }
    var testing by remember { mutableStateOf(false) }
    var testResult by remember { mutableStateOf<AiEngine.TestResult?>(null) }
    var reanalyzing by remember { mutableStateOf(false) }

    val snackbar = remember { SnackbarHostState() }
    val scope = rememberCoroutineScope()

    if (!pendingOpenReportId.isNullOrBlank()) {
        activeReportId = pendingOpenReportId
        onConsumeOpenReportId()
    }

    val activeReport = activeReportId?.let { id -> reports.firstOrNull { it.id == id } }

    if (activeReport != null) {
        Box(
            modifier = Modifier
                .fillMaxSize()
                .background(MaterialTheme.colorScheme.background)
        ) {
            ReportDetailScreen(
                report = activeReport,
                allReports = reports,
                isReanalyzing = reanalyzing,
                onBack = { activeReportId = null },
                onReanalyze = {
                    if (!aiConfig.isReady()) {
                        scope.launch { snackbar.showSnackbar("请先在「模型」页填写 API Key") }
                        return@ReportDetailScreen
                    }
                    reanalyzing = true
                    scope.launch {
                        try {
                            val t0 = System.currentTimeMillis()
                            val res = AiEngine.analyzeCheckup(activeReport.rawCheckupJson, aiConfig)
                            val elapsedMs = (System.currentTimeMillis() - t0).coerceAtLeast(100L)
                            val updated = activeReport.copy(
                                providerName = aiConfig.preset().displayName,
                                model = res.modelUsed,
                                score = res.score,
                                watchSummary = res.watchSummary,
                                fullReport = res.fullReport,
                                status = "done",
                                errorMessage = "",
                                durationMs = elapsedMs
                            )
                            ReportRepository.upsert(activity, updated)
                            LinkHub.sendReport(
                                WatchReportPayload(
                                    id = updated.id,
                                    timestamp = updated.timestamp,
                                    model = "${updated.providerName} · ${updated.model}",
                                    score = updated.score,
                                    watchSummary = updated.watchSummary,
                                    fullReport = updated.fullReport,
                                    durationMs = elapsedMs
                                )
                            )
                            snackbar.showSnackbar("已用 ${res.modelUsed} 重新生成并推送至手表")
                        } catch (t: Throwable) {
                            snackbar.showSnackbar("分析失败：${t.message ?: t}")
                        } finally {
                            reanalyzing = false
                        }
                    }
                },
                onPushToWatch = {
                    LinkHub.sendReport(
                        WatchReportPayload(
                            id = activeReport.id,
                            timestamp = activeReport.timestamp,
                            model = "${activeReport.providerName} · ${activeReport.model}",
                            score = activeReport.score,
                            watchSummary = activeReport.watchSummary.ifBlank { activeReport.fullReport.take(360) },
                            fullReport = activeReport.fullReport,
                            durationMs = activeReport.durationMs
                        )
                    )
                    scope.launch {
                        snackbar.showSnackbar(
                            if (LinkHub.isConnected()) "已推送报告到手表" else "已加入待发队列，手表连上后送达"
                        )
                    }
                },
                onShareExternal = {
                    val shareText = if (activeReport.fullReport.isNotBlank()) {
                        activeReport.fullReport
                    } else {
                        AiEngine.buildPrompt(activeReport.rawCheckupJson, aiConfig)
                    }
                    val send = Intent(Intent.ACTION_SEND).apply {
                        type = "text/plain"
                        putExtra(Intent.EXTRA_TEXT, shareText)
                    }
                    activity.startActivity(Intent.createChooser(send, "分享健康数据 / 报告"))
                },
                onDelete = {
                    ReportRepository.delete(activity, activeReport.id)
                    activeReportId = null
                }
            )
            SnackbarHost(
                hostState = snackbar,
                modifier = Modifier
                    .align(Alignment.BottomCenter)
                    .navigationBarsPadding()
                    .padding(bottom = 16.dp)
            )
        }
        return
    }

    val tabTitle = when (selectedTab) {
        0 -> "Galaxy WatchBetter"
        1 -> "体检报告"
        else -> "模型引擎"
    }

    // 100% 沉浸全面屏：画布延伸至状态栏与底部小白条之后，底部悬浮胶囊导航绝不截断小白条！
    Box(
        modifier = Modifier
            .fillMaxSize()
            .background(MaterialTheme.colorScheme.background)
    ) {
        androidx.compose.foundation.layout.Column(modifier = Modifier.fillMaxSize()) {
            // One UI 7/8 简洁轻盈顶栏
            Row(
                modifier = Modifier
                    .fillMaxWidth()
                    .statusBarsPadding()
                    .padding(horizontal = 20.dp, vertical = 14.dp),
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween
            ) {
                Text(
                    text = tabTitle,
                    style = MaterialTheme.typography.headlineSmall,
                    fontWeight = FontWeight.Bold,
                    color = MaterialTheme.colorScheme.onBackground
                )
                val connected = linkState is LinkHub.LinkState.Connected || linkState is LinkHub.LinkState.WatchManagerOnline
                val statusLabel = when (linkState) {
                    is LinkHub.LinkState.Connected -> "手表直连"
                    is LinkHub.LinkState.WatchManagerOnline -> "手表在线"
                    else -> "等待连接"
                }
                Surface(
                    shape = RoundedCornerShape(999.dp),
                    color = MaterialTheme.colorScheme.surface,
                    shadowElevation = 2.dp
                ) {
                    Row(
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 6.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Box(
                            modifier = Modifier
                                .size(8.dp)
                                .clip(androidx.compose.foundation.shape.CircleShape)
                                .background(if (connected) Color(0xFF4CC718) else Color(0xFF9CA3AF))
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = statusLabel,
                            style = MaterialTheme.typography.labelMedium,
                            fontWeight = FontWeight.Medium,
                            color = MaterialTheme.colorScheme.onSurface
                        )
                    }
                }
            }

            Box(
                modifier = Modifier
                    .fillMaxWidth()
                    .weight(1f)
            ) {
                when (selectedTab) {
                0 -> {
                    var shmUnlock by remember {
                        mutableStateOf(PhoneHookPrefs.isEnabledApp(activity, PhoneHookPrefs.KEY_SHM_UNLOCK, true))
                    }
                    var shReport by remember {
                        mutableStateOf(
                            PhoneHookPrefs.isEnabledApp(activity, PhoneHookPrefs.KEY_SHEALTH_REPORT_OVERLAY, true)
                        )
                    }
                    var shCap by remember {
                        mutableStateOf(
                            PhoneHookPrefs.isEnabledApp(activity, PhoneHookPrefs.KEY_SHEALTH_CAPABILITY_UNLOCK, true)
                        )
                    }
                    var regionProfiles by remember {
                        mutableStateOf(
                            PhoneHookPrefs.PhoneRegionSection.entries.associateWith { sec ->
                                PhoneHookPrefs.getRegionProfileApp(activity, sec)
                            }
                        )
                    }
                    val patchState = com.watchbetter.companion.ui.PhonePatchUiState(
                        moduleActive = CompanionHookStatus.isModuleActive(),
                        shmInstalled = isPackageInstalled(activity, PhoneHookEntry.SHM_PHONE_PKG),
                        shealthInstalled = isPackageInstalled(activity, PhoneHookEntry.SHEALTH_PHONE_PKG),
                        shmUnlockEnabled = shmUnlock,
                        shealthReportEnabled = shReport,
                        shealthCapabilityEnabled = shCap
                    )
                    OverviewScreen(
                        linkState = linkState,
                        aiConfig = aiConfig,
                        latestReport = reports.firstOrNull(),
                        hasBtPermission = hasBtPermission,
                        hasNotifPermission = hasNotifPermission,
                        hasCalendarPermission = hasCalendarPermission,
                        patchState = patchState,
                        onToggleShmUnlock = { enabled ->
                            shmUnlock = enabled
                            PhoneHookPrefs.setEnabled(activity, PhoneHookPrefs.KEY_SHM_UNLOCK, enabled)
                            scope.launch { snackbar.showSnackbar("已保存，强行停止并重开手机端 SHM 生效") }
                        },
                        onToggleSHealthReport = { enabled ->
                            shReport = enabled
                            PhoneHookPrefs.setEnabled(activity, PhoneHookPrefs.KEY_SHEALTH_REPORT_OVERLAY, enabled)
                            scope.launch { snackbar.showSnackbar("已保存，切回手机端三星健康即时生效") }
                        },
                        onToggleSHealthCapability = { enabled ->
                            shCap = enabled
                            PhoneHookPrefs.setEnabled(activity, PhoneHookPrefs.KEY_SHEALTH_CAPABILITY_UNLOCK, enabled)
                            scope.launch { snackbar.showSnackbar("已保存，强行停止并重开手机端三星健康生效") }
                        },
                        onLaunchShm = {
                            if (!launchApp(activity, PhoneHookEntry.SHM_PHONE_PKG)) {
                                scope.launch { snackbar.showSnackbar("未安装原版手机端 Samsung Health Monitor") }
                            }
                        },
                        onLaunchSHealth = {
                            if (!launchApp(activity, PhoneHookEntry.SHEALTH_PHONE_PKG)) {
                                scope.launch { snackbar.showSnackbar("未安装手机端三星健康") }
                            }
                        },
                        onExportPlainDb = {
                            if (!isPackageInstalled(activity, PhoneHookEntry.SHEALTH_PHONE_PKG)) {
                                scope.launch { snackbar.showSnackbar("未安装手机端三星健康") }
                            } else {
                                val intent = Intent(com.watchbetter.companion.hook.PhoneSHealthHooks.ACTION_DECRYPT_SHEALTH_DB).apply {
                                    `package` = PhoneHookEntry.SHEALTH_PHONE_PKG
                                }
                                activity.sendBroadcast(intent)
                                scope.launch {
                                    snackbar.showSnackbar("已发送解密指令（请先打开一次手机三星健康，明文库将输出到 Download/WatchBetter_SHealth_Plain）")
                                }
                            }
                        },
                        onRequestPermissions = onRequestPermissions,
                        onStartService = {
                            if (!CompanionLinkService.startSafely(activity)) {
                                onRequestPermissions()
                            } else {
                                scope.launch { snackbar.showSnackbar("同步服务已启动，正在等待手表连入") }
                            }
                        },
                        onStopService = {
                            CompanionLinkService.stopSafely(activity)
                            scope.launch { snackbar.showSnackbar("同步服务已停止") }
                        },
                        onOpenReport = { rec -> activeReportId = rec.id },
                        onOpenAiSettings = { selectedTab = 2 },
                        regionProfiles = regionProfiles,
                        onSetRegionProfile = { section, profile ->
                            PhoneHookPrefs.setRegionProfile(activity, section, profile)
                            regionProfiles = regionProfiles + (section to profile)
                            scope.launch { snackbar.showSnackbar("${section.title} 已设为 ${profile.shortLabel}，强停重开对应应用生效") }
                        },
                        onResetRegionProfiles = {
                            PhoneHookPrefs.resetAllRegionProfilesToOptimal(activity)
                            regionProfiles = PhoneHookPrefs.PhoneRegionSection.entries.associateWith { it.optimalDefault }
                            scope.launch { snackbar.showSnackbar("已恢复全部最优默认分区，强停重开对应应用生效") }
                        },
                        onRunDemoCheckup = {
                            scope.launch {
                                val demo = buildDemoCheckupJson()
                                val (dev, metrics) = AiEngine.parseCheckupSnapshot(demo)
                                val pending = HealthReportRecord(
                                    device = dev,
                                    rawCheckupJson = demo,
                                    metrics = metrics,
                                    providerName = aiConfig.preset().displayName,
                                    model = aiConfig.model,
                                    status = "analyzing"
                                )
                                ReportRepository.upsert(activity, pending)
                                activeReportId = pending.id
                                try {
                                    val res = AiEngine.analyzeCheckup(demo, aiConfig)
                                    val done = pending.copy(
                                        score = res.score,
                                        watchSummary = res.watchSummary,
                                        fullReport = res.fullReport,
                                        status = "done"
                                    )
                                    ReportRepository.upsert(activity, done)
                                    if (LinkHub.isConnected()) {
                                        LinkHub.sendReport(
                                            WatchReportPayload(
                                                id = done.id,
                                                timestamp = done.timestamp,
                                                model = "${done.providerName} · ${done.model}",
                                                score = done.score,
                                                watchSummary = done.watchSummary,
                                                fullReport = done.fullReport
                                            )
                                        )
                                    }
                                } catch (t: Throwable) {
                                    ReportRepository.upsert(
                                        activity,
                                        pending.copy(status = "error", errorMessage = t.message ?: t.toString())
                                    )
                                }
                            }
                        }
                    )
                }
                1 -> ReportsListScreen(
                    reports = reports,
                    onSelect = { rec -> activeReportId = rec.id }
                )
                else -> AiSettingsScreen(
                    config = aiConfig,
                    testing = testing,
                    testResult = testResult,
                    onSave = { draft ->
                        AiConfigStore.save(activity, draft)
                        scope.launch { snackbar.showSnackbar("模型配置已保存") }
                    },
                    onTestConnection = { draft ->
                        testing = true
                        testResult = null
                        scope.launch {
                            testResult = AiEngine.testConnection(draft)
                            testing = false
                        }
                    },
                    onSyncToWatch = { draft ->
                        LinkHub.sendAiConfigSync(draft)
                        scope.launch {
                            snackbar.showSnackbar(
                                if (LinkHub.isConnected()) "已同步模型配置到手表" else "已入队，手表连上后自动同步"
                            )
                        }
                    }
                )
                }
            }
        }

        // 悬浮 One UI 磨砂白胶囊导航栏（留出透明小白条全屏延伸，彻底无底栏白条截断）
        Surface(
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(horizontal = 24.dp, vertical = 12.dp),
            shape = RoundedCornerShape(999.dp),
            color = MaterialTheme.colorScheme.surface.copy(alpha = 0.96f),
            shadowElevation = 8.dp
        ) {
            Row(
                modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp),
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                verticalAlignment = Alignment.CenterVertically
            ) {
                val tabs = listOf(
                    Triple(0, "概览", Icons.Rounded.Home),
                    Triple(1, "报告", Icons.Rounded.DateRange),
                    Triple(2, "模型", Icons.Rounded.Star)
                )
                tabs.forEach { (idx, label, icon) ->
                    val sel = selectedTab == idx
                    Row(
                        modifier = Modifier
                            .clip(RoundedCornerShape(999.dp))
                            .background(
                                if (sel) MaterialTheme.colorScheme.primary.copy(alpha = 0.14f)
                                else Color.Transparent
                            )
                            .clickable { selectedTab = idx }
                            .padding(horizontal = 18.dp, vertical = 10.dp),
                        verticalAlignment = Alignment.CenterVertically
                    ) {
                        Icon(
                            imageVector = icon,
                            contentDescription = label,
                            tint = if (sel) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.onSurfaceVariant,
                            modifier = Modifier.size(20.dp)
                        )
                        if (sel) {
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = label,
                                style = MaterialTheme.typography.labelLarge,
                                fontWeight = FontWeight.Bold,
                                color = MaterialTheme.colorScheme.primary
                            )
                        }
                    }
                }
            }
        }

        SnackbarHost(
            hostState = snackbar,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .navigationBarsPadding()
                .padding(bottom = 84.dp)
        )
    }
}

private fun isPackageInstalled(activity: MainActivity, pkg: String): Boolean = try {
    activity.packageManager.getPackageInfo(pkg, 0)
    true
} catch (_: Throwable) {
    false
}

private fun launchApp(activity: MainActivity, pkg: String): Boolean {
    return try {
        val intent = activity.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        activity.startActivity(intent)
        true
    } catch (_: Throwable) {
        false
    }
}

private fun buildDemoCheckupJson(): String {
    val now = System.currentTimeMillis()
    val items = JSONArray().apply {
        put(JSONObject().put("key", "live_heart_rate").put("label", "实时心率").put("value", "68").put("unit", "bpm").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "spo2").put("label", "血氧饱和度").put("value", "98").put("unit", "%").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "vascular_load").put("label", "血管负荷").put("value", "+0.4").put("unit", "基线偏离").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "antioxidant").put("label", "抗氧化指数").put("value", "76 (Adequate)").put("unit", "分").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "skin_temp").put("label", "夜间皮温").put("value", "34.7 (基线 34.5)").put("unit", "°C").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "ages").put("label", "AGEs 指数").put("value", "82 (78%)").put("unit", "分").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "energy_score").put("label", "能量分").put("value", "84").put("unit", "分").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "sleep").put("label", "昨晚睡眠").put("value", "7.4h (评分83)").put("unit", "").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "stress").put("label", "压力指数").put("value", "32").put("unit", "分").put("source", "演示数据").put("time", now))
        put(JSONObject().put("key", "body_fat").put("label", "体脂率").put("value", "18.6").put("unit", "%").put("source", "演示数据").put("time", now))
    }
    return JSONObject().apply {
        put("type", "watch_checkup")
        put("device", "SM-L300 (Galaxy Watch 7)")
        put("time", now)
        put("items", items)
    }.toString()
}
