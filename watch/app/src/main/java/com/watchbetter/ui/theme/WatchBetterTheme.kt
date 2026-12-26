package com.watchbetter.ui.theme

import androidx.compose.runtime.Composable
import androidx.wear.compose.material3.ColorScheme
import androidx.wear.compose.material3.MaterialTheme

/**
 * 与工作区 WatchTweaks / GalaxyWatchContact / WechatSpoof / AimaWatch 统一的
 * Wear OS Compose Material 3 1.5.0 官方默认纯黑 OLED 主题。
 */
@Composable
fun WatchBetterTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = ColorScheme(),
        content = content
    )
}
