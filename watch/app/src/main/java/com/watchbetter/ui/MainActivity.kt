package com.watchbetter.ui

import android.Manifest
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.mutableStateOf
import androidx.core.content.ContextCompat
import androidx.wear.compose.material3.AppScaffold
import androidx.wear.compose.navigation.SwipeDismissableNavHost
import androidx.wear.compose.navigation.composable
import androidx.wear.compose.navigation.rememberSwipeDismissableNavController
import com.watchbetter.RegionSection
import com.watchbetter.ai.AIReportRouter
import com.watchbetter.companion.CompanionLink
import com.watchbetter.companion.CompanionService
import com.watchbetter.tile.TileLaunchTrampolineActivity
import com.watchbetter.ui.theme.WatchBetterTheme

/**
 * WatchBetter 手表端主入口（Wear OS Compose Material 3 纯黑 OLED 架构）。
 * 支持通过 Intent EXTRA_ROUTE 直达 "checkup"（来自三星健康首页 AI 体检小组件）或 "report"。
 */
class MainActivity : ComponentActivity() {

    private val hasSensorPerm = mutableStateOf(false)
    private val hasMicPerm = mutableStateOf(false)
    private val hasBtPerm = mutableStateOf(false)
    private val hasNotifPerm = mutableStateOf(true)
    private val pendingRoute = mutableStateOf<String?>(null)

    private val permLauncher = registerForActivityResult(
        ActivityResultContracts.RequestMultiplePermissions()
    ) {
        refreshPermissions()
        if (hasBtPerm.value) {
            CompanionService.startSafely(this)
        }
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        AIReportRouter.init(this)
        refreshPermissions()
        pendingRoute.value = intent?.getStringExtra(EXTRA_ROUTE)

        if (hasBtPerm.value) {
            CompanionService.startSafely(this)
        }

        val startDest = when (pendingRoute.value) {
            "checkup", "measure" -> ROUTE_CHECKUP
            "report" -> ROUTE_REPORT
            "noise", "hearing" -> ROUTE_NOISE
            "unlocks" -> ROUTE_UNLOCKS
            else -> ROUTE_HOME
        }
        pendingRoute.value = null

        setContent {
            WatchBetterTheme {
                val nav = rememberSwipeDismissableNavController()
                AppScaffold {
                    SwipeDismissableNavHost(
                        navController = nav,
                        startDestination = startDest
                    ) {
                        composable(ROUTE_HOME) {
                            WatchBetterHomeScreen(
                                onStartCheckup = {
                                    ensureBasePermissionsIfNeeded()
                                    if (!TileLaunchTrampolineActivity.launchDirectIntoSHealth(this@MainActivity, "checkup")) {
                                        nav.navigate(ROUTE_CHECKUP)
                                    }
                                },
                                onOpenReport = {
                                    if (!TileLaunchTrampolineActivity.launchDirectIntoSHealth(this@MainActivity, "report")) {
                                        nav.navigate(ROUTE_REPORT)
                                    }
                                },
                                onOpenNoise = {
                                    if (!TileLaunchTrampolineActivity.launchDirectIntoSHealth(this@MainActivity, "noise")) {
                                        nav.navigate(ROUTE_NOISE)
                                    }
                                },
                                onOpenAiConfig = { nav.navigate(ROUTE_AI_CONFIG) },
                                onOpenUnlocks = { nav.navigate(ROUTE_UNLOCKS) },
                                onOpenRegionRouting = { nav.navigate(ROUTE_REGION_ROUTING) },
                                onOpenPermissions = { nav.navigate(ROUTE_PERMS) },
                                onOpenAbout = { nav.navigate(ROUTE_ABOUT) }
                            )
                        }
                        composable(ROUTE_AI_CONFIG) {
                            WatchAiConfigScreen()
                        }
                        composable(ROUTE_CHECKUP) {
                            CheckupLiveScreen(
                                onFinishedOpenReport = {
                                    nav.navigate(ROUTE_REPORT) {
                                        popUpTo(ROUTE_CHECKUP) { inclusive = true }
                                    }
                                },
                                onCancel = { nav.popBackStack() }
                            )
                        }
                        composable(ROUTE_REPORT) {
                            ReportReaderScreen(
                                onStartNewCheckup = {
                                    ensureBasePermissionsIfNeeded()
                                    nav.navigate(ROUTE_CHECKUP)
                                }
                            )
                        }
                        composable(ROUTE_NOISE) {
                            NoiseMonitorScreen(
                                hasMicPerm = hasMicPerm.value,
                                onRequestMicPermission = { requestMicPermission() }
                            )
                        }
                        composable(ROUTE_UNLOCKS) {
                            SHealthUnlocksScreen(
                                onOpenNoise = {
                                    if (!TileLaunchTrampolineActivity.launchDirectIntoSHealth(this@MainActivity, "noise")) {
                                        nav.navigate(ROUTE_NOISE)
                                    }
                                },
                                onOpenRegionRouting = { nav.navigate(ROUTE_REGION_ROUTING) }
                            )
                        }
                        composable(ROUTE_REGION_ROUTING) {
                            RegionRoutingScreen(
                                onSelectSection = { section ->
                                    nav.navigate("region_picker/${section.id}")
                                }
                            )
                        }
                        composable(ROUTE_REGION_PICKER) { backStack ->
                            val sectionId = backStack.arguments?.getString("sectionId")
                            val section = RegionSection.fromId(sectionId) ?: RegionSection.WEATHER
                            RegionSectionPickerScreen(
                                section = section,
                                onPicked = { nav.popBackStack() }
                            )
                        }
                        composable(ROUTE_ABOUT) {
                            WatchBetterAboutScreen()
                        }
                        composable(ROUTE_PERMS) {
                            PermissionsAndLinkScreen(
                                hasSensorPerm = hasSensorPerm.value,
                                hasBtPerm = hasBtPerm.value,
                                hasNotifPerm = hasNotifPerm.value,
                                onRequestPermissions = { requestAllPermissions() },
                                onReconnectCompanion = {
                                    if (!CompanionService.startSafely(this@MainActivity)) {
                                        requestAllPermissions()
                                    }
                                }
                            )
                        }
                    }
                }
            }
        }
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        val route = intent.getStringExtra(EXTRA_ROUTE)
        if (!route.isNullOrBlank()) {
            recreate()
        }
    }

    override fun onResume() {
        super.onResume()
        refreshPermissions()
    }

    private fun refreshPermissions() {
        hasSensorPerm.value = ContextCompat.checkSelfPermission(
            this, Manifest.permission.BODY_SENSORS
        ) == PackageManager.PERMISSION_GRANTED
        hasMicPerm.value = ContextCompat.checkSelfPermission(
            this, Manifest.permission.RECORD_AUDIO
        ) == PackageManager.PERMISSION_GRANTED
        hasBtPerm.value = CompanionLink.hasBluetoothPermission(this)
        hasNotifPerm.value = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            ContextCompat.checkSelfPermission(
                this, Manifest.permission.POST_NOTIFICATIONS
            ) == PackageManager.PERMISSION_GRANTED
        } else true
    }

    private fun requestMicPermission() {
        if (!hasMicPerm.value) {
            permLauncher.launch(arrayOf(Manifest.permission.RECORD_AUDIO))
        }
    }

    private fun ensureBasePermissionsIfNeeded() {
        if (!hasSensorPerm.value || !hasBtPerm.value) {
            requestAllPermissions()
        }
    }

    private fun requestAllPermissions() {
        val list = mutableListOf<String>()
        if (!hasSensorPerm.value) list += Manifest.permission.BODY_SENSORS
        if (!hasMicPerm.value) list += Manifest.permission.RECORD_AUDIO
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S && !hasBtPerm.value) {
            list += Manifest.permission.BLUETOOTH_CONNECT
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU && !hasNotifPerm.value) {
            list += Manifest.permission.POST_NOTIFICATIONS
        }
        if (list.isNotEmpty()) {
            permLauncher.launch(list.toTypedArray())
        }
    }

    companion object {
        const val EXTRA_ROUTE = "route"
        private const val ROUTE_HOME = "home"
        private const val ROUTE_CHECKUP = "checkup"
        private const val ROUTE_REPORT = "report"
        private const val ROUTE_NOISE = "noise"
        private const val ROUTE_AI_CONFIG = "ai_config"
        private const val ROUTE_UNLOCKS = "unlocks"
        private const val ROUTE_REGION_ROUTING = "region_routing"
        private const val ROUTE_REGION_PICKER = "region_picker/{sectionId}"
        private const val ROUTE_PERMS = "perms"
        private const val ROUTE_ABOUT = "about"
    }
}
