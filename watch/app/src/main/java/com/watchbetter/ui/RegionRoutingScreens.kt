package com.watchbetter.ui

import android.widget.Toast
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Build
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.style.TextOverflow
import androidx.wear.compose.foundation.lazy.TransformingLazyColumn
import androidx.wear.compose.foundation.lazy.items
import androidx.wear.compose.foundation.lazy.rememberTransformingLazyColumnState
import androidx.wear.compose.material3.FilledTonalButton
import androidx.wear.compose.material3.Icon
import androidx.wear.compose.material3.ListHeader
import androidx.wear.compose.material3.ListSubHeader
import androidx.wear.compose.material3.RadioButton
import androidx.wear.compose.material3.ScreenScaffold
import androidx.wear.compose.material3.SurfaceTransformation
import androidx.wear.compose.material3.Text
import androidx.wear.compose.material3.TitleCard
import androidx.wear.compose.material3.lazy.rememberTransformationSpec
import androidx.wear.compose.material3.lazy.transformedHeight
import com.watchbetter.RegionProfile
import com.watchbetter.RegionSection
import com.watchbetter.WatchBetterPrefs
import com.watchbetter.describeOption
import com.watchbetter.ui.layout.rememberWearListPadding

/**
 * 手表端「应用分区分流」总览页：按大板块列出当前区域预设，点击进入独立单选子页。
 */
@Composable
fun RegionRoutingScreen(
    onSelectSection: (RegionSection) -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)
    var refreshTick by remember { mutableIntStateOf(0) }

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
                    Text("应用分区分流")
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
                    title = { Text("按板块独立伪装区域") },
                    subtitle = { Text("互不干扰，默认即为实测最优组合；修改后强停重开对应应用生效。") }
                )
            }
            item {
                ListSubHeader(
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec)
                ) {
                    Text("大板块设置")
                }
            }
            items(RegionSection.entries) { section ->
                val cur = remember(refreshTick, section) {
                    WatchBetterPrefs.getRegionProfileApp(ctx, section)
                }
                val sub = if (cur == section.optimalDefault) {
                    "当前：${cur.shortLabel}（最优默认）"
                } else {
                    "当前：${cur.shortLabel}（推荐：${section.optimalDefault.shortLabel}）"
                }
                FilledTonalButton(
                    onClick = { onSelectSection(section) },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Build, contentDescription = null) },
                    label = {
                        Text(
                            text = section.title,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    secondaryLabel = {
                        Text(
                            text = sub,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
            item {
                FilledTonalButton(
                    onClick = {
                        WatchBetterPrefs.resetAllRegionProfilesToOptimal(ctx)
                        refreshTick++
                        Toast.makeText(ctx, "已恢复最优默认分区 · 重开应用生效", Toast.LENGTH_SHORT).show()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    icon = { Icon(Icons.Default.Refresh, contentDescription = null) },
                    label = { Text("恢复全部最优默认") },
                    secondaryLabel = { Text("天气/地图国行 · 健康美版 · SHM韩版") }
                )
            }
        }
    }
}

/**
 * 单个大板块的区域单选子页（Wear M3 RadioButton，点选即保存并返回）。
 */
@Composable
fun RegionSectionPickerScreen(
    section: RegionSection,
    onPicked: () -> Unit
) {
    val ctx = LocalContext.current
    val listState = rememberTransformingLazyColumnState()
    val transformationSpec = rememberTransformationSpec()
    val basePadding = rememberWearListPadding(hasEdgeButton = false)
    val current = remember(section) {
        WatchBetterPrefs.getRegionProfileApp(ctx, section)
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
                    Text(section.title)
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
                    title = { Text("推荐：${section.optimalDefault.shortLabel}") },
                    subtitle = { Text(section.summaryDesc) }
                )
            }
            items(RegionProfile.entries) { profile ->
                val isRec = profile == section.optimalDefault
                RadioButton(
                    selected = current == profile,
                    onSelect = {
                        WatchBetterPrefs.setRegionProfile(ctx, section, profile)
                        Toast.makeText(
                            ctx,
                            "${section.shortTitle}已设为 ${profile.shortLabel} · 重开生效",
                            Toast.LENGTH_SHORT
                        ).show()
                        onPicked()
                    },
                    modifier = Modifier
                        .fillMaxWidth()
                        .transformedHeight(this, transformationSpec),
                    transformation = SurfaceTransformation(transformationSpec),
                    label = {
                        Text(
                            text = if (isRec) "${profile.displayName} · 推荐" else profile.displayName,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                    },
                    secondaryLabel = {
                        Text(
                            text = section.describeOption(profile),
                            maxLines = 2,
                            overflow = TextOverflow.Ellipsis
                        )
                    }
                )
            }
        }
    }
}
