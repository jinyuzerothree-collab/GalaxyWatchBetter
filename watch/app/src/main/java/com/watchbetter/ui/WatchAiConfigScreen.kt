package com.watchbetter.ui

import android.app.AlertDialog
import android.content.Context
import android.text.InputType
import android.widget.EditText
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Star
import androidx.compose.runtime.Composable
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.Button
import androidx.wear.compose.material3.ConfirmationDialogDefaults
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SuccessConfirmationDialog
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.SwitchButton
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.confirmationDialogCurvedText
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.ai.AIReportGenerator
import com.watchbetter.ai.AIReportRouter
import com.watchbetter.health.WatchAiConfig
import com.watchbetter.ui.layout.rememberWearListPadding
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

private data class WatchAiPreset(
    val id: String,
    val name: String,
    val baseUrl: String,
    val defaultModel: String
)

private val WATCH_AI_PRESETS = listOf(
    WatchAiPreset("deepseek", "DeepSeek", "https://api.deepseek.com/v1/chat/completions", "deepseek-chat"),
    WatchAiPreset("openai", "OpenAI", "https://api.openai.com/v1/chat/completions", "gpt-4o-mini"),
    WatchAiPreset("gemini", "Gemini", "https://generativelanguage.googleapis.com/v1beta/openai/chat/completions", "gemini-2.5-flash"),
    WatchAiPreset("claude", "Claude", "https://api.anthropic.com/v1/messages", "claude-sonnet-4-20250514"),
    WatchAiPreset("qwen", "通义千问", "https://dashscope.aliyuncs.com/compatible-mode/v1/chat/completions", "qwen-max"),
    WatchAiPreset("doubao", "豆包火山", "https://ark.cn-beijing.volces.com/api/v3/chat/completions", "doubao-1-5-pro-32k-250115"),
    WatchAiPreset("openrouter", "OpenRouter", "https://openrouter.ai/api/v1/chat/completions", "google/gemini-2.5-flash"),
    WatchAiPreset("custom", "自定义中转", "https://api.openai.com/v1/chat/completions", "gpt-4o")
)

/**
 * 手表端内置 AI 接口独立配置页：
 * 只要手表有网（Wi-Fi / LTE / 蓝牙共享网络），无需依赖手机伴侣即可直接请求 AI 大模型生成图文报告！
 * 同时也完全兼容从手机伴侣「模型」页一键同步 API Key。
 */
@Composable
fun WatchAiConfigScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)
    val curvedStyle = ConfirmationDialogDefaults.curvedTextStyle

    val cfg by AIReportRouter.syncedConfig.collectAsState()
    var preferDirect by remember {
        mutableStateOf(WatchBetterPrefs.isEnabledApp(ctx, WatchBetterPrefs.KEY_PREFER_WATCH_DIRECT_AI, true))
    }
    var testing by remember { mutableStateOf(false) }
    var testSummary by remember { mutableStateOf<String?>(null) }
    var toastMsg by remember { mutableStateOf<String?>(null) }
    val hasNet = remember(cfg, testSummary) { AIReportRouter.isWatchOnline(ctx) }

    fun saveConfig(next: WatchAiConfig, hint: String) {
        AIReportRouter.saveLocalConfig(ctx, next)
        toastMsg = hint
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
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) { Text("手表内置 AI") }
            }

            item {
                val maskedKey = if (cfg.apiKey.length > 8) {
                    "${cfg.apiKey.take(4)}••••${cfg.apiKey.takeLast(4)}"
                } else if (cfg.apiKey.isNotBlank()) "已设置" else "未设置"
                TitleCard(
                    onClick = {},
                    enabled = false,
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    title = { Text(if (cfg.isReady()) "${cfg.providerId} · ${cfg.model}" else "未配置 API Key") },
                    subtitle = {
                        Text(
                            "网络：${if (hasNet) "在线（可直连）" else "离线"} · Key：$maskedKey" +
                                (if (!testSummary.isNullOrBlank()) "\n$testSummary" else "")
                        )
                    }
                )
            }

            item {
                SwitchButton(
                    checked = preferDirect,
                    onCheckedChange = { v ->
                        preferDirect = v
                        WatchBetterPrefs.setEnabled(ctx, WatchBetterPrefs.KEY_PREFER_WATCH_DIRECT_AI, v)
                        toastMsg = if (v) "手表有网优先直连 AI" else "优先通过手机伴侣发送"
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = { Text("有网直连 AI（免连手机）") },
                    secondaryLabel = { Text("开启后手表有网直接调接口，无需依赖手机伴侣") }
                )
            }

            item {
                Button(
                    onClick = {
                        showWatchTextInputDialog(
                            ctx = ctx,
                            title = "输入 API Key",
                            initial = cfg.apiKey,
                            hint = "sk-...",
                            isSecret = false
                        ) { value ->
                            saveConfig(cfg.copy(apiKey = value.trim()), "API Key 已保存")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    label = { Text("设置 API Key") },
                    secondaryLabel = { Text(if (cfg.apiKey.isNotBlank()) "已填写 · 点此修改或语音/键盘输入" else "支持手表键盘输入或手机伴侣一键同步") }
                )
            }

            item {
                FilledTonalButton(
                    onClick = {
                        showWatchTextInputDialog(
                            ctx = ctx,
                            title = "模型名称",
                            initial = cfg.model,
                            hint = "如 deepseek-chat / gpt-4o-mini"
                        ) { value ->
                            if (value.isNotBlank()) saveConfig(cfg.copy(model = value.trim()), "模型已更新")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Star, contentDescription = null) },
                    label = { Text("模型：${cfg.model.ifBlank { "未设" }}") },
                    secondaryLabel = { Text("点此自定义模型名") }
                )
            }

            item {
                FilledTonalButton(
                    onClick = {
                        showWatchTextInputDialog(
                            ctx = ctx,
                            title = "API 接口地址",
                            initial = cfg.baseUrl,
                            hint = "https://.../v1/chat/completions"
                        ) { value ->
                            if (value.isNotBlank()) saveConfig(cfg.copy(baseUrl = value.trim()), "接口地址已更新")
                        }
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Edit, contentDescription = null) },
                    label = { Text("自定义接口地址") },
                    secondaryLabel = { Text(cfg.baseUrl.removePrefix("https://").take(28)) }
                )
            }

            item {
                FilledTonalButton(
                    onClick = {
                        if (testing) return@FilledTonalButton
                        if (!cfg.isReady()) {
                            toastMsg = "请先填写 API Key"
                            return@FilledTonalButton
                        }
                        testing = true
                        testSummary = "正在手表直连测试…"
                        scope.launch {
                            val res = withContext(Dispatchers.IO) {
                                AIReportGenerator.testConnection(cfg)
                            }
                            testing = false
                            testSummary = res.second
                            toastMsg = if (res.first) "直连测试通过" else "测试失败"
                        }
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.PlayArrow, contentDescription = null) },
                    label = { Text(if (testing) "正在测试连通性…" else "测试手表直连 AI") },
                    secondaryLabel = { Text("直接用手表当前网络验证接口可用") }
                )
            }

            item {
                ListSubHeader(
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) { Text("一键选择服务商预设") }
            }

            items(WATCH_AI_PRESETS, key = { it.id }) { preset ->
                val selected = cfg.providerId == preset.id
                FilledTonalButton(
                    onClick = {
                        saveConfig(
                            cfg.copy(
                                providerId = preset.id,
                                baseUrl = preset.baseUrl,
                                model = preset.defaultModel
                            ),
                            "已切换 ${preset.name}"
                        )
                    },
                    modifier = Modifier.fillMaxWidth().transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = if (selected) {
                        { Icon(Icons.Default.CheckCircle, contentDescription = null) }
                    } else null,
                    label = { Text(preset.name) },
                    secondaryLabel = { Text(preset.defaultModel) }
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

private fun showWatchTextInputDialog(
    ctx: Context,
    title: String,
    initial: String,
    hint: String,
    isSecret: Boolean = false,
    onConfirm: (String) -> Unit
) {
    runCatching {
        val input = EditText(ctx).apply {
            setText(initial)
            setHint(hint)
            setSingleLine(true)
            inputType = if (isSecret) {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_PASSWORD
            } else {
                InputType.TYPE_CLASS_TEXT or InputType.TYPE_TEXT_VARIATION_URI
            }
            setSelection(text.length)
        }
        AlertDialog.Builder(ctx)
            .setTitle(title)
            .setView(input)
            .setPositiveButton("保存") { _, _ -> onConfirm(input.text?.toString().orEmpty()) }
            .setNegativeButton("取消", null)
            .show()
    }
}
