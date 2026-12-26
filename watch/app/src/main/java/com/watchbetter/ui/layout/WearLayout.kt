package com.watchbetter.ui.layout

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.unit.dp

@Composable
fun rememberWearListPadding(hasEdgeButton: Boolean = false): PaddingValues {
    val cfg = LocalConfiguration.current
    val horizontal = (cfg.screenWidthDp * 0.052f).dp
    val top = (cfg.screenHeightDp * 0.12f).dp
    val bottom = if (hasEdgeButton) 48.dp else (cfg.screenHeightDp * 0.18f).dp
    return PaddingValues(start = horizontal, top = top, end = horizontal, bottom = bottom)
}
