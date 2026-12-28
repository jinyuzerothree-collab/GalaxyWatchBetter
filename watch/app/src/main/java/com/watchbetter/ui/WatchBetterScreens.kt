package com.watchbetter.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Info
import androidx.compose.material.icons.filled.Phone
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Star
import androidx.compose.material.icons.filled.Warning
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.AppCard
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.material3.EdgeButton
import androidx.wear.compose.material3.EdgeButtonSize
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.MaterialTheme
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.confirmationDialogCurvedText
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.airbnb.lottie.LottieAnimationView
import com.airbnb.lottie.LottieDrawable
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.WatchBetterStatus
import com.watchbetter.ai.AIReportRouter
import com.watchbetter.companion.CompanionLink
import com.watchbetter.companion.CompanionService
import com.watchbetter.health.CheckupMetric
import com.watchbetter.health.CheckupSnapshot
import com.watchbetter.ui.layout.rememberWearListPadding
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun WatchBetterHomeScreen(
    onStartCheckup: () -> Unit,
    onOpenReport: () -> Unit,
    onOpenNoise: () -> Unit,
    onOpenAiConfig: () -> Unit,
    onOpenUnlocks: () -> Unit,
    onOpenRegionRouting: () -> Unit = {},
    onOpenPermissions: () -> Unit,
    onOpenAbout: () -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = true)

    val moduleActive = WatchBetterStatus.isModuleActive()
    val linkState by CompanionLink.state.collectAsState()
    LaunchedEffect(Unit) { CompanionLink.refreshHostLinkState(ctx) }
    val latestReport by AIReportRouter.latestReport.collectAsState()
    val liveStatus by AIReportRouter.liveStatus.collectAsState()
    val sp = remember(ctx) { WatchBetterPrefs.prefs(ctx) }
    val lastNoiseTs = sp.getLong(WatchBetterPrefs.KEY_NOISE_LAST_TS, 0L)
    val lastNoiseDb = sp.getFloat(WatchBetterPrefs.KEY_NOISE_LAST_DB, 0f)

    val linkLabel = when (linkState) {
        is CompanionLink.State.Connected -> "手机已直连"
        is CompanionLink.State.WatchManagerConnected -> "手机已连"
        CompanionLink.State.Connecting -> "待机监听"
        CompanionLink.State.NoPermission -> "缺权限"
        CompanionLink.State.Disconnected -> "未连手机"
    }

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding,
        edgeButton = {
            EdgeButton(
                onClick = onStartCheckup,
                buttonSize = EdgeButtonSize.Small
            ) {
                Icon(
                    imageVector = Icons.Default.PlayArrow,
                    contentDescription = "开始一键体检",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("Galaxy WatchBetter")
                }
            }

            item {
                AppCard(
                    onClick = onOpenPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    appImage = {
                        Icon(
                            imageVector = if (moduleActive) Icons.Default.CheckCircle else Icons.Default.Warning,
                            contentDescription = null,
                            modifier = Modifier.size(18.dp)
                        )
                    },
                    appName = { Text(if (moduleActive) "已激活" else "未激活") },
                    time = { Text(linkLabel) },
                    title = {
                        Text(
                            text = "健康增强与 AI 链路",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                ) {
                    Text(
                        text = liveStatus?.message?.take(22) ?: if (moduleActive) {
                            "三星健康 Hook 已就绪"
                        } else {
                            "请在 LSPosed 勾选三星健康"
                        },
                        maxLines = 1,
                        overflow = TextOverflow.Ellipsis
                    )
                }
            }

            item {
                ListSubHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("全身体检")
                }
            }

            item {
                val rpt = latestReport
                // 全身体检仅显示上次体检时间，不显示分数（分数在报告页展示）
                val checkupSub = if (rpt != null && rpt.timestamp > 0L) {
                    val t = WatchBetterPrefs.formatShortCheckupTime(rpt.timestamp)
                    if (t.isNotBlank()) "上次 $t" else "一键测量"
                } else {
                    "一键测量"
                }
                Button(
                    onClick = onStartCheckup,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Favorite, contentDescription = null) },
                    label = { Text("全身体检") },
                    secondaryLabel = { Text(checkupSub) }
                )
            }

            item {
                val rpt = latestReport
                val isBusy = liveStatus?.state == "analyzing" || liveStatus?.state == "sent"
                val elapsed = WatchBetterPrefs.formatElapsedSec(rpt?.durationMs ?: 0L)
                val reportSub = when {
                    isBusy -> "报告生成中…"
                    rpt != null && elapsed.isNotBlank() -> "报告已生成 · 耗时 $elapsed"
                    rpt != null && rpt.score >= 0 -> "报告已生成 · ${rpt.score}分"
                    rpt != null -> "报告已生成"
                    else -> "暂无报告"
                }
                FilledTonalButton(
                    onClick = onOpenReport,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Star, contentDescription = null) },
                    label = { Text("查看报告") },
                    secondaryLabel = { Text(reportSub) }
                )
            }

            item {
                val noiseSub = if (lastNoiseTs > 0L && lastNoiseDb > 0f) {
                    val t = WatchBetterPrefs.formatShortCheckupTime(lastNoiseTs)
                    if (t.isNotBlank()) "${lastNoiseDb.toInt()} dB · $t" else "${lastNoiseDb.toInt()} dB"
                } else {
                    "实时分贝 · 听力保护"
                }
                FilledTonalButton(
                    onClick = onOpenNoise,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Warning, contentDescription = null) },
                    label = { Text("环境噪音") },
                    secondaryLabel = { Text(noiseSub) }
                )
            }

            item {
                ListSubHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("三星健康增强")
                }
            }

            item {
                FilledTonalButton(
                    onClick = onOpenUnlocks,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("独占解锁与系统桥") },
                    secondaryLabel = { Text("W8/Ultra · SHM · 日程 · 文件器") }
                )
            }

            item {
                val regionSummary = remember(ctx) { WatchBetterPrefs.buildRegionSummaryApp(ctx) }
                FilledTonalButton(
                    onClick = onOpenRegionRouting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("应用分区分流") },
                    secondaryLabel = {
                        Text(
                            text = regionSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }

            item {
                var enhanceOn by remember { mutableStateOf(com.watchbetter.service.PowerSaveController.isUltraEnhanceEnabled(ctx)) }
                val ultraActive by com.watchbetter.service.PowerSaveController.ultraActive.collectAsState()
                val frozenCnt by com.watchbetter.service.PowerSaveController.frozenCount.collectAsState()
                val sysLowPower = remember(ultraActive, enhanceOn) {
                    (ctx.getSystemService(android.content.Context.POWER_SERVICE) as? android.os.PowerManager)?.isPowerSaveMode == true
                }
                SwitchButton(
                    checked = enhanceOn,
                    onCheckedChange = { next ->
                        enhanceOn = next
                        com.watchbetter.service.PowerSaveController.setUltraEnhanceEnabled(ctx, next) { _, msg ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                enhanceOn = com.watchbetter.service.PowerSaveController.isUltraEnhanceEnabled(ctx)
                                android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = {
                        Text(
                            text = "让你的使用更省电",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp
                        )
                    },
                    secondaryLabel = {
                        Text(
                            when {
                                ultraActive -> "系统省电已开 · 增强生效中（休眠 $frozenCnt 个，保留相册/互传）"
                                enhanceOn && !sysLowPower -> "已就绪 · 打开系统省电模式后自动生效（保留相册/互传）"
                                else -> "增强系统省电模式：纯黑数字表盘 + 非必要三方休眠（保留相册/互传）"
                            }
                        )
                    }
                )
            }

            item {
                var otaBlocked by remember { mutableStateOf(com.watchbetter.service.OtaBlockController.isOtaBlockedCached(ctx)) }
                var otaBusy by remember { mutableStateOf(false) }
                LaunchedEffect(Unit) {
                    val live = kotlinx.coroutines.withContext(kotlinx.coroutines.Dispatchers.IO) {
                        com.watchbetter.service.OtaBlockController.isOtaBlocked(ctx)
                    }
                    otaBlocked = live
                }
                SwitchButton(
                    checked = otaBlocked,
                    enabled = !otaBusy,
                    onCheckedChange = { next ->
                        otaBusy = true
                        com.watchbetter.service.OtaBlockController.setOtaBlocked(ctx, next) { _, msg ->
                            otaBusy = false
                            otaBlocked = com.watchbetter.service.OtaBlockController.isOtaBlockedCached(ctx)
                            android.widget.Toast.makeText(ctx, msg, android.widget.Toast.LENGTH_SHORT).show()
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = {
                        Text(
                            text = "屏蔽系统更新",
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            fontSize = 13.sp
                        )
                    },
                    secondaryLabel = {
                        Text(
                            if (otaBlocked) "已屏蔽 FOTA 更新 · 防止 Root 升级变砖"
                            else "点击停用三星系统更新服务，防自动升级变砖"
                        )
                    }
                )
            }

            item {
                FilledTonalButton(
                    onClick = { WatchFilePickerActivity.launchTestBrowser(ctx) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = { Text("手表文件管理器") },
                    secondaryLabel = { Text("SAF 默认选择器 · 支持浏览/装包/删建") }
                )
            }

            item {
                val aiCfg by AIReportRouter.syncedConfig.collectAsState()
                FilledTonalButton(
                    onClick = onOpenAiConfig,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Star, contentDescription = null) },
                    label = { Text("手表内置 AI 接口") },
                    secondaryLabel = {
                        Text(
                            if (aiCfg.isReady()) "${aiCfg.providerId} · ${aiCfg.model} · 有网直连"
                            else "配置 API Key · 有网无需连手机"
                        )
                    }
                )
            }

            item {
                FilledTonalButton(
                    onClick = onOpenPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Phone, contentDescription = null) },
                    label = { Text("权限与手机直连") },
                    secondaryLabel = { Text(linkLabel) }
                )
            }

            item {
                FilledTonalButton(
                    onClick = onOpenAbout,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Info, contentDescription = null) },
                    label = { Text("开发者详情") },
                    secondaryLabel = { Text("酷安 @雪糕Ovo · 版本与声明") }
                )
            }
        }
    }
}

@Composable
fun CheckupLiveScreen(
    onFinishedOpenReport: () -> Unit,
    onCancel: () -> Unit
) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = true)

    var phase by remember { mutableStateOf("scanning") } // scanning | routing | done
    var progressText by remember { mutableStateOf("正在读取三星健康与实时传感器...") }
    var collected by remember { mutableStateOf<List<CheckupMetric>>(emptyList()) }
    var routeSummary by remember { mutableStateOf("") }
    var lottieRef by remember { mutableStateOf<LottieAnimationView?>(null) }

    DisposableEffect(Unit) {
        onDispose { lottieRef?.cancelAnimation() }
    }

    LaunchedEffect(Unit) {
        val snapshot: CheckupSnapshot = CheckupRunner.runFullCheckup(
            context = ctx,
            onProgress = { status, items ->
                progressText = status
                collected = items
            }
        )
        phase = "routing"
        progressText = "采集完成（${snapshot.items.size} 项），正在生成健康解读..."
        val res = AIReportRouter.submitAuto(ctx, snapshot)
        routeSummary = when (res) {
            AIReportRouter.RouteResult.COMPANION -> "已发送至手机顶级大模型分析，结果稍后回推"
            AIReportRouter.RouteResult.CLOUD -> "手表 Wi-Fi 直连模型分析已完成"
            AIReportRouter.RouteResult.CACHED -> "已保存体检快照，连接手机伴侣后自动分析"
        }
        phase = "done"
        progressText = routeSummary
    }

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding,
        edgeButton = {
            EdgeButton(
                onClick = {
                    if (phase == "done") onFinishedOpenReport() else onCancel()
                },
                buttonSize = EdgeButtonSize.Small
            ) {
                Icon(
                    imageVector = if (phase == "done") Icons.Default.CheckCircle else Icons.Default.Refresh,
                    contentDescription = if (phase == "done") "查看报告" else "返回",
                    modifier = Modifier.size(18.dp)
                )
            }
        }
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                Box(
                    modifier = Modifier
                        .fillMaxWidth()
                        .height(104.dp),
                    contentAlignment = Alignment.Center
                ) {
                    val assetPath = if (phase == "done") "lottie/training_finish.json" else "lottie/scanning.json"
                    AndroidView(
                        modifier = Modifier.size(96.dp),
                        factory = { viewCtx ->
                            LottieAnimationView(viewCtx).apply {
                                setFailureListener { /* 防止缺资源崩溃 */ }
                                repeatCount = if (phase == "done") 0 else LottieDrawable.INFINITE
                                setAnimation(assetPath)
                                playAnimation()
                                lottieRef = this
                            }
                        },
                        update = { view ->
                            val wantLoop = phase != "done"
                            if (view.tag != assetPath) {
                                view.tag = assetPath
                                view.cancelAnimation()
                                view.repeatCount = if (wantLoop) LottieDrawable.INFINITE else 0
                                view.setAnimation(assetPath)
                                view.playAnimation()
                            }
                        }
                    )
                }
            }

            item {
                Text(
                    text = progressText,
                    style = MaterialTheme.typography.bodySmall,
                    textAlign = TextAlign.Center,
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(horizontal = 8.dp, vertical = 4.dp)
                )
            }

            if (phase == "done") {
                item {
                    Button(
                        onClick = onFinishedOpenReport,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Star, contentDescription = null) },
                        label = { Text("查看报告") }
                    )
                }
            }

            items(collected) { metric ->
                val deepLink = deepLinkForMetric(metric.key)
                val clickable = metric.status == "pending_measure" && deepLink != null
                TitleCard(
                    onClick = { if (clickable && deepLink != null) openSHealthDeepLink(ctx, deepLink) },
                    enabled = clickable,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("${metric.label}  ${metric.value}${if (metric.unit.isNotBlank()) " ${metric.unit}" else ""}") },
                    subtitle = { Text(metric.source.ifBlank { "三星健康" }) }
                )
            }
        }
    }
}

@Composable
fun ReportReaderScreen(onStartNewCheckup: () -> Unit) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = true)

    val report by AIReportRouter.latestReport.collectAsState()
    val snapshot by AIReportRouter.latestSnapshot.collectAsState()
    val liveStatus by AIReportRouter.liveStatus.collectAsState()

    val itemsList = snapshot?.items.orEmpty()
    val visualMetrics = remember(itemsList) {
        itemsList.map {
            WatchReportVisuals.MetricInfo(
                key = it.key,
                label = it.label,
                value = it.value,
                unit = it.unit,
                source = it.source,
                status = it.status
            )
        }
    }
    val dims = remember(report?.score, visualMetrics) {
        WatchReportVisuals.computeFiveDimensions(report?.score ?: -1, visualMetrics)
    }
    val sections = remember(report?.fullReport, report?.watchSummary) {
        val raw = report?.fullReport?.ifBlank { report?.watchSummary.orEmpty() }.orEmpty()
        WatchReportVisuals.parseReportSections(raw)
    }

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding,
        edgeButton = {
            EdgeButton(
                onClick = onStartNewCheckup,
                buttonSize = EdgeButtonSize.Small
            ) {
                Icon(Icons.Default.Favorite, contentDescription = "再测一次", modifier = Modifier.size(18.dp))
            }
        }
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("体检图文报告")
                }
            }

            if (liveStatus != null && liveStatus!!.state != "done") {
                item {
                    TitleCard(
                        onClick = {},
                        enabled = false,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        title = { Text("分析状态") },
                        subtitle = { Text(liveStatus!!.message) }
                    )
                }
            }

            if (report != null || visualMetrics.isNotEmpty()) {
                // 1) 顶部综合评分圆环 + 等级与时间
                item {
                    val sc = report?.score ?: -1
                    val tier = when {
                        sc >= 85 -> "状态优秀"
                        sc >= 70 -> "状态良好"
                        sc >= 0 -> "建议关注"
                        else -> "评分计算中"
                    }
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(vertical = 4.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        ComposeWatchScoreRing(score = sc)
                        Spacer(Modifier.height(4.dp))
                        Text(
                            text = tier,
                            fontSize = 14.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color.White
                        )
                        if (report != null) {
                            Text(
                                text = formatShortTime(report!!.timestamp),
                                fontSize = 10.sp,
                                color = Color(0xFFA2A8B0),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                        }
                    }
                }

                // 2) 五维健康能力雷达图卡片
                item {
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(22.dp))
                            .background(Color(0xFF252528))
                            .padding(horizontal = 8.dp, vertical = 10.dp),
                        horizontalAlignment = Alignment.CenterHorizontally
                    ) {
                        Text(
                            text = "五维健康图谱",
                            fontSize = 12.sp,
                            fontWeight = FontWeight.Bold,
                            color = Color(0xFF8BEEC0)
                        )
                        ComposeWatchRadarChart(
                            dims = dims,
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(152.dp)
                        )
                    }
                }

                // 3) 图文分段解读卡片（结构化卡片 + 彩色指标徽标，拒绝纯文字堆砌）
                if (sections.isNotEmpty()) {
                    item {
                        ListSubHeader(
                            modifier = Modifier
                                .fillMaxWidth()
                                .transformedHeight(this, transformationSpec),
                            transformation = SurfaceTransformation(transformationSpec)
                        ) { Text("健康解读 (${sections.size})") }
                    }
                    items(sections) { sec ->
                        val secColor = Color(WatchReportVisuals.accentColorForMetric(sec.iconKey, sec.title))
                        val cited = WatchReportVisuals.matchCitedMetrics("${sec.title}\n${sec.body}", visualMetrics)
                        Column(
                            modifier = Modifier
                                .fillMaxWidth()
                                .clip(RoundedCornerShape(20.dp))
                                .background(Color(0xFF12231B))
                                .padding(12.dp)
                        ) {
                            Row(verticalAlignment = Alignment.CenterVertically) {
                                Box(
                                    modifier = Modifier
                                        .size(10.dp)
                                        .clip(CircleShape)
                                        .background(secColor)
                                )
                                Spacer(Modifier.width(6.dp))
                                Text(
                                    text = sec.title,
                                    fontSize = 12.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = Color(0xFF8BEEC0),
                                    maxLines = 1,
                                    overflow = TextOverflow.Ellipsis
                                )
                            }
                            Spacer(Modifier.height(5.dp))
                            Text(
                                text = sec.body,
                                fontSize = 12.sp,
                                color = Color.White,
                                lineHeight = 16.sp
                            )
                            if (cited.isNotEmpty()) {
                                Spacer(Modifier.height(6.dp))
                                Row(horizontalArrangement = Arrangement.spacedBy(5.dp)) {
                                    cited.take(2).forEach { cm ->
                                        val cCol = Color(WatchReportVisuals.accentColorForMetric(cm.key, cm.label))
                                        Text(
                                            text = "${cm.label} ${cm.value}${cm.unit}",
                                            fontSize = 10.sp,
                                            fontWeight = FontWeight.Bold,
                                            color = cCol,
                                            modifier = Modifier
                                                .clip(RoundedCornerShape(10.dp))
                                                .background(cCol.copy(alpha = 0.18f))
                                                .padding(horizontal = 7.dp, vertical = 3.dp)
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            } else {
                item {
                    TitleCard(
                        onClick = onStartNewCheckup,
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        title = { Text("暂无体检报告") },
                        subtitle = { Text("点击开始全身体检，采集数据并生成图文图表报告") }
                    )
                }
            }

            // 4) 全量实测指标区间卡片列表（彩色圆徽 + 实测值 + 区间分布进度条 + 点按跳原位）
            if (visualMetrics.isNotEmpty()) {
                item {
                    ListSubHeader(
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec)
                    ) {
                        Text("实测数据与区间 (${visualMetrics.size})")
                    }
                }
                items(visualMetrics) { m ->
                    val deepLink = deepLinkForMetric(m.key)
                    val accent = WatchReportVisuals.accentColorForMetric(m.key, m.label)
                    val band = WatchReportVisuals.computeRangeBand(m.key, m.label, m.value, m.status)
                    Column(
                        modifier = Modifier
                            .fillMaxWidth()
                            .clip(RoundedCornerShape(20.dp))
                            .background(Color(0xFF252528))
                            .clickable(enabled = deepLink != null) {
                                if (deepLink != null) openSHealthDeepLink(ctx, deepLink)
                            }
                            .padding(horizontal = 12.dp, vertical = 10.dp)
                    ) {
                        Row(
                            modifier = Modifier.fillMaxWidth(),
                            verticalAlignment = Alignment.CenterVertically
                        ) {
                            Box(
                                modifier = Modifier
                                    .size(9.dp)
                                    .clip(CircleShape)
                                    .background(Color(accent))
                            )
                            Spacer(Modifier.width(7.dp))
                            Text(
                                text = m.label,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = Color.White,
                                modifier = Modifier.weight(1f),
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis
                            )
                            Text(
                                text = if (m.unit.isNotBlank()) "${m.value} ${m.unit}" else m.value,
                                fontSize = 12.sp,
                                fontWeight = FontWeight.Bold,
                                color = if (band != null && !band.isNormal) Color(0xFFFBBF24) else Color.White,
                                maxLines = 1
                            )
                        }
                        if (band != null) {
                            Spacer(Modifier.height(4.dp))
                            ComposeMetricRangeBar(
                                band = band,
                                accentColor = accent,
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .height(13.dp)
                            )
                            Row(modifier = Modifier.fillMaxWidth()) {
                                Text(
                                    text = band.lowLabel,
                                    fontSize = 9.5.sp,
                                    color = Color(0xFFA2A8B0),
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = band.statusLabel,
                                    fontSize = 9.5.sp,
                                    fontWeight = FontWeight.Bold,
                                    color = if (band.isNormal) Color(0xFF12CB7A) else Color(accent),
                                    textAlign = TextAlign.Center,
                                    modifier = Modifier.weight(1f)
                                )
                                Text(
                                    text = band.highLabel,
                                    fontSize = 9.5.sp,
                                    color = Color(0xFFA2A8B0),
                                    textAlign = TextAlign.End,
                                    modifier = Modifier.weight(1f)
                                )
                            }
                        } else if (m.source.isNotBlank()) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = m.source,
                                fontSize = 10.sp,
                                color = Color(0xFFA2A8B0),
                                maxLines = 1
                            )
                        }
                    }
                }
                item {
                    FilledTonalButton(
                        onClick = {
                            val snap = snapshot ?: return@FilledTonalButton
                            scope.launch { AIReportRouter.submitAuto(ctx, snap) }
                        },
                        modifier = Modifier
                            .fillMaxWidth()
                            .transformedHeight(this, transformationSpec),
                        transformation = SurfaceTransformation(transformationSpec),
                        icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                        label = { Text("重新生成健康报告") },
                        secondaryLabel = { Text("手表有网直连优先 · 无网自动走手机伴侣") }
                    )
                }
            }
        }
    }
}

@Composable
fun SHealthUnlocksScreen(
    onOpenNoise: () -> Unit = {},
    onOpenRegionRouting: () -> Unit = {}
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)
    val curvedStyle = ConfirmationDialogDefaults.curvedTextStyle

    var toastMsg by remember { mutableStateOf<String?>(null) }

    val toggles = remember {
        listOf(
            Triple(WatchBetterPrefs.KEY_SHEALTH_AI_TILE, "三星健康全身体检双入口", "在三星健康首页注入「全身体检」与「查看报告」卡片"),
            Triple(WatchBetterPrefs.KEY_SHEALTH_NOISE_CARD, "环境噪音 / 听力保护", "首页注入噪音入口 · 优先直达 7.x 原生活动，6.30 自动接管实时分贝仪"),
            Triple(WatchBetterPrefs.KEY_SHEALTH_DATA_BRIDGE, "三星健康加密库直读桥", "直读心率/血氧/AGEs/血管/体成分/皮温"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_ANTIOXIDANT, "抗氧化指数 (W8/Ultra)", "解除 D7/v12.c 与手机能力阻断"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_VASCULAR, "血管负荷 (W8/Ultra)", "解除 v12.f/HO2 与手机能力阻断"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_AGES, "AGEs 指数", "强制启用糖化终产物入口与处理"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_RUNNING_COACH, "跑步教练 v2 (W8)", "解除 ip.D 机型与手机能力限制"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_MULTI_SPORT, "多项运动 (Ultra)", "解除 ip.C Ultra 专属多项运动"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_GPX_ROUTE, "GPX 路线与返航 (Ultra)", "解除 FU0.a 机型限制（双频 GPS 实测可用）"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_ENERGY_SCORE, "能量分 (Energy Score)", "解除 si2.z 与地区能力限制"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_SKIN_TEMP, "皮肤温度 / 生理周期皮温", "解除国行 CN 白名单与睡眠血氧限制"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_MEDICATION, "药物提醒追踪 (国行解锁)", "解除国行 CN 政策屏蔽"),
            Triple(WatchBetterPrefs.KEY_SHM_UNLOCK, "SHM 血压 / 心电 / 呼吸暂停解锁", "解锁三星健康监测器地区与非三星手机限制（已自 WatchTweaks 迁入）"),
            Triple(WatchBetterPrefs.KEY_SAMSUNG_CALENDAR_BRIDGE, "三星日程第三方写入放行", "允许唤醒课表等第三方 App 同步写入手表三星日历"),
            Triple(WatchBetterPrefs.KEY_NO_AUTO_RETURN_CLOCK, "熄屏不自动返回表盘（常驻当前页）", "禁止超时/熄屏后自动跳回表盘，手动按主页键不受影响"),
            Triple(WatchBetterPrefs.KEY_LOCK_SCREEN_ROTATION, "禁止页面自动翻转（锁定方向）", "锁定手表屏幕显示方向，防止手腕姿态触发页面自动旋转"),
            Triple(WatchBetterPrefs.KEY_NO_CHARGING_ANIM_INTERACTIVE, "彻底关闭充电动画与充电 AOD", "亮屏与息屏插拔电源均不弹充电动画与充电 AOD，不打断操作、不强行熄屏"),
            Triple(WatchBetterPrefs.KEY_FILE_PICKER_PREFER_MT, "文件选择器优先转交 MT 管理器", "开启后调用 SAF 时自动优先使用 MT 管理器，否则使用内置浏览"),
            Triple(WatchBetterPrefs.KEY_DAILY_POWER_SAVE, "日常省电", "开启立即限制并冻结后台三方 + 息屏45秒自动冻结（不换表盘、保留相册/互传）"),
            Triple(WatchBetterPrefs.KEY_HEARING_BG_SAMPLING, "后台环境噪音定时采样", "默认关闭以省电；前台打开噪音页与体检时仍实时测量"),
            Triple(WatchBetterPrefs.KEY_CHECKUP_SHOW_LIVE_DATA, "测量动画显示实时健康数据", "默认仅显示测量进度，开启后同步显示心率等实时数值"),
            Triple(WatchBetterPrefs.KEY_UNLOCK_DEV_FEATURE_MGR, "隐藏特征菜单 (开发者)", "解锁 FeatureManager 隐藏配置页")
        )
    }

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("三星健康解锁")
                }
            }
            item {
                TitleCard(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("生效方式") },
                    subtitle = { Text("强停并重开三星健康后，抗氧化指数与血管负荷会自动出现在首页列表，也可直接点下方快捷直达") }
                )
            }
            item {
                ListSubHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("直达三星健康隐藏入口")
                }
            }
            item {
                FilledTonalButton(
                    onClick = { openSHealthAction(ctx, "com.samsung.android.wear.shealth.intent.action.VIEW_ANTIOXIDANT_MAIN") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                    label = { Text("打开抗氧化指数") },
                    secondaryLabel = { Text("直达三星健康 AntioxidantActivity") }
                )
            }
            item {
                FilledTonalButton(
                    onClick = { openSHealthAction(ctx, "com.samsung.android.wear.shealth.intent.action.VIEW_VASCULAR_LOAD_MAIN") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                    label = { Text("打开血管负荷") },
                    secondaryLabel = { Text("已修复 Labs 闪退 · 直达主页面") }
                )
            }
            item {
                FilledTonalButton(
                    onClick = { openSHealthAction(ctx, "com.samsung.android.wear.shealth.intent.action.VIEW_AGE_MAIN") },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                    label = { Text("打开 AGEs 指数") },
                    secondaryLabel = { Text("直达三星健康糖化终产物页") }
                )
            }
            item {
                FilledTonalButton(
                    onClick = onOpenNoise,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                    label = { Text("打开环境噪音监测") },
                    secondaryLabel = { Text("实时麦克风分贝仪与听力保护预警") }
                )
            }
            item {
                val regionSummary = remember(ctx) { WatchBetterPrefs.buildRegionSummaryApp(ctx) }
                FilledTonalButton(
                    onClick = onOpenRegionRouting,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("应用分区分流（按板块自定义）") },
                    secondaryLabel = {
                        Text(
                            text = regionSummary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
            item {
                ListSubHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("解锁开关")
                }
            }
            items(toggles) { (key, title, desc) ->
                val defaultVal = key != WatchBetterPrefs.KEY_UNLOCK_DEV_FEATURE_MGR &&
                    key != WatchBetterPrefs.KEY_FILE_PICKER_PREFER_MT &&
                    key != WatchBetterPrefs.KEY_DAILY_POWER_SAVE &&
                    key != WatchBetterPrefs.KEY_HEARING_BG_SAMPLING &&
                    key != WatchBetterPrefs.KEY_CHECKUP_SHOW_LIVE_DATA
                var checked by remember(key) { mutableStateOf(WatchBetterPrefs.isEnabledApp(ctx, key, defaultVal)) }
                SwitchButton(
                    checked = checked,
                    onCheckedChange = { v ->
                        checked = v
                        if (key == WatchBetterPrefs.KEY_DAILY_POWER_SAVE) {
                            com.watchbetter.service.PowerSaveController.setDailyPowerSave(ctx, v) { _, msg ->
                                android.os.Handler(android.os.Looper.getMainLooper()).post {
                                    checked = com.watchbetter.service.PowerSaveController.isDailyActive(ctx)
                                    toastMsg = msg
                                }
                            }
                        } else {
                            WatchBetterPrefs.setEnabled(ctx, key, v)
                            toastMsg = "已保存 · 重开对应应用生效"
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = { Text(title) },
                    secondaryLabel = { Text(desc) }
                )
            }
            item {
                val dayOptions = listOf(1, 2, 3, 5, 7)
                var remDays by remember { mutableStateOf(WatchBetterPrefs.getReminderDaysApp(ctx)) }
                FilledTonalButton(
                    onClick = {
                        val idx = dayOptions.indexOf(remDays).let { if (it < 0) 0 else it }
                        val next = dayOptions[(idx + 1) % dayOptions.size]
                        remDays = next
                        WatchBetterPrefs.setReminderDays(ctx, next)
                        toastMsg = "体检建议提醒已设为覆盖 ${next} 天"
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = { Text("体检建议提醒天数") },
                    secondaryLabel = { Text("当前：${remDays} 天（默认 1 天，点击切换）") }
                )
            }
            item {
                val modeOptions = listOf("daily_2", "daily_1", "daily_3", "every_4h", "manual")
                var autoMode by remember { mutableStateOf(WatchBetterPrefs.getAutoCheckupModeApp(ctx)) }
                FilledTonalButton(
                    onClick = {
                        val idx = modeOptions.indexOf(autoMode).let { if (it < 0) 0 else it }
                        val next = modeOptions[(idx + 1) % modeOptions.size]
                        autoMode = next
                        WatchBetterPrefs.setAutoCheckupMode(ctx, next)
                        toastMsg = "自动体检：${WatchBetterPrefs.autoCheckupModeLabel(next)}"
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = { Text("自动体检测量频率") },
                    secondaryLabel = { Text("${WatchBetterPrefs.autoCheckupModeLabel(autoMode)}（与三星健康设置同步）") }
                )
            }
            item {
                val lastFrozenCnt by com.watchbetter.service.PowerSaveController.lastAutoFreezeCount.collectAsState()
                val lastFrozenTs by com.watchbetter.service.PowerSaveController.lastAutoFreezeTs.collectAsState()
                LaunchedEffect(Unit) {
                    com.watchbetter.service.PowerSaveController.refreshFreezeStats(ctx)
                }
                FilledTonalButton(
                    onClick = {
                        com.watchbetter.service.PowerSaveController.freezeRunningThirdPartyBackgrounds(ctx, "manual") { _, msg ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                toastMsg = msg
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = { Text("立即冻结后台三方应用") },
                    secondaryLabel = {
                        Text(
                            if (lastFrozenTs > 0L) {
                                "上次已冻结 $lastFrozenCnt 个 · ${WatchBetterPrefs.formatShortCheckupTime(lastFrozenTs)}（息屏45s自动执行）"
                            } else {
                                "安全休眠运行中的非必要三方后台（绝不停用图标）"
                            }
                        )
                    }
                )
            }
            item {
                FilledTonalButton(
                    onClick = {
                        com.watchbetter.service.PowerSaveController.emergencyRestoreAllApps(ctx) { _, msg ->
                            android.os.Handler(android.os.Looper.getMainLooper()).post {
                                toastMsg = msg
                            }
                        }
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                    label = { Text("恢复被停用应用（安全解冻）") },
                    secondaryLabel = { Text("一键恢复误冻的 Root 与三方应用") }
                )
            }
        }
    }

    SuccessConfirmationDialog(
        visible = toastMsg != null,
        onDismissRequest = { toastMsg = null },
        curvedText = { confirmationDialogCurvedText(toastMsg.orEmpty(), curvedStyle) }
    )
}

@Composable
fun PermissionsAndLinkScreen(
    hasSensorPerm: Boolean,
    hasBtPerm: Boolean,
    hasNotifPerm: Boolean,
    onRequestPermissions: () -> Unit,
    onReconnectCompanion: () -> Unit
) {
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)
    val linkState by CompanionLink.state.collectAsState()
    val syncedCfg by AIReportRouter.syncedConfig.collectAsState()

    ScreenScaffold(
        scrollState = listState,
        contentPadding = basePadding
    ) { contentPadding ->
        TransformingLazyColumn(
            state = listState,
            contentPadding = contentPadding
        ) {
            item {
                ListHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("权限与伴侣")
                }
            }
            item {
                TitleCard(
                    onClick = onReconnectCompanion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("手机伴侣蓝牙状态") },
                    subtitle = {
                        Text(
                            when (linkState) {
                                is CompanionLink.State.Connected -> "已直连 ${(linkState as CompanionLink.State.Connected).phoneName} · 数据通道就绪"
                                is CompanionLink.State.WatchManagerConnected -> "手机已连（${(linkState as CompanionLink.State.WatchManagerConnected).phoneName} · 手表管理器在线，按需传输）"
                                CompanionLink.State.Connecting -> "被动监听中 · 请在手机端打开 Galaxy WatchBetter 一次"
                                CompanionLink.State.NoPermission -> "请先授予蓝牙连接权限"
                                CompanionLink.State.Disconnected -> "未连手机蓝牙 · 点此开启被动监听"
                            }
                        )
                    }
                )
            }
            item {
                TitleCard(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("手表 Wi-Fi 兜底模型") },
                    subtitle = {
                        Text(
                            if (syncedCfg.isReady()) "已同步：${syncedCfg.providerId} · ${syncedCfg.model}"
                            else "未同步 · 可在手机伴侣「模型」页一键同步"
                        )
                    }
                )
            }
            item {
                Button(
                    onClick = onRequestPermissions,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.CheckCircle, contentDescription = null) },
                    label = { Text("授予传感器与蓝牙权限") },
                    secondaryLabel = {
                        Text(
                            "传感器:${if (hasSensorPerm) "✓" else "✗"} 蓝牙:${if (hasBtPerm) "✓" else "✗"} 通知:${if (hasNotifPerm) "✓" else "✗"}"
                        )
                    }
                )
            }
            item {
                FilledTonalButton(
                    onClick = onReconnectCompanion,
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                    label = { Text("启动 / 重连手机直连服务") }
                )
            }
        }
    }
}

/**
 * 开发者详情页（手表端 Galaxy WatchBetter）
 */
@Composable
fun WatchBetterAboutScreen() {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)
    val versionName = remember {
        runCatching { ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName }.getOrNull().orEmpty().ifBlank { "1.9.0" }
    }
    ScreenScaffold(scrollState = listState, contentPadding = basePadding) { contentPadding ->
        TransformingLazyColumn(state = listState, contentPadding = contentPadding) {
            item {
                ListHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) { Text("开发者详情") }
            }
            item {
                TitleCard(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("Galaxy WatchBetter") },
                    subtitle = { Text("版本 v$versionName") }
                ) {
                    Text("开发者：酷安 @雪糕Ovo")
                }
            }
            item {
                TitleCard(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text("使用声明") }
                ) {
                    Text("仅学习交流，请在下载后 24 小时删除。")
                }
            }
        }
    }
}

private fun deepLinkForMetric(key: String): String? = when (key) {
    "vascular_load" -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_VASCULAR_LOAD_MAIN"
    "antioxidant" -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_ANTIOXIDANT_MAIN"
    "ages" -> "action:com.samsung.android.wear.shealth.intent.action.VIEW_AGE_MAIN"
    "energy_score" -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.vitality&destination=main"
    "skin_temp" -> "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=tracker.sleep&destination=main"
    else -> null
}

private fun openSHealthAction(ctx: android.content.Context, action: String) {
    runCatching {
        val actIntent = android.content.Intent(action).apply {
            `package` = "com.samsung.android.wear.shealth"
            putExtra("where_from", "Health Home")
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(actIntent)
    }.onFailure {
        openSHealthDeepLink(ctx, "samsunghealth://shealth.samsung.com/wear/deepLink?sc_id=app.dashboard&destination=main")
    }
}

private fun openSHealthDeepLink(ctx: android.content.Context, target: String) {
    if (target.startsWith("action:")) {
        openSHealthAction(ctx, target.removePrefix("action:"))
        return
    }
    runCatching {
        val intent = android.content.Intent(android.content.Intent.ACTION_VIEW, android.net.Uri.parse(target)).apply {
            `package` = "com.samsung.android.wear.shealth"
            addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        ctx.startActivity(intent)
    }.onFailure {
        runCatching {
            val fallback = ctx.packageManager.getLaunchIntentForPackage("com.samsung.android.wear.shealth")
            if (fallback != null) {
                fallback.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)
                ctx.startActivity(fallback)
            }
        }
    }
}

private fun formatShortTime(ts: Long): String {
    if (ts <= 0L) return ""
    return SimpleDateFormat("MM-dd HH:mm", Locale.getDefault()).format(Date(ts))
}
