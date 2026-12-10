package com.adshield.pro

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.PackageManager
import android.net.VpnService
import android.os.Build
import android.os.Bundle
import android.provider.Settings
import androidx.core.content.ContextCompat
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.compose.BackHandler
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.slideInHorizontally
import androidx.compose.animation.slideOutHorizontally
import androidx.compose.animation.togetherWith
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.Spring
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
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
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Bolt
import androidx.compose.material.icons.filled.Home
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Shield
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.Surface
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import com.adshield.pro.domain.model.RuleMatchType
import com.adshield.pro.ui.components.AuroraBackground
import com.adshield.pro.domain.model.VpnStatus
import com.adshield.pro.ui.screens.ActivityScreen
import com.adshield.pro.ui.screens.AdBlockerHubScreen
import com.adshield.pro.ui.screens.HomeScreen
import com.adshield.pro.ui.screens.IntelligenceScreen
import com.adshield.pro.ui.screens.OptimizerScreen
import com.adshield.pro.ui.screens.SettingsScreen
import com.adshield.pro.ui.theme.AdShieldProTheme
import com.adshield.pro.ui.viewmodel.AdShieldViewModel
import dagger.hilt.android.AndroidEntryPoint

enum class MainNavDestination(val label: String, val icon: ImageVector) {
    HOME("Home", Icons.Default.Home),
    AD_BLOCKER("Ad Blocker", Icons.Default.Shield),
    OPTIMIZER("Optimizer", Icons.Default.Bolt),
    STATISTICS("Statistics", Icons.Default.Analytics),
    SETTINGS("Settings", Icons.Default.Settings),

    /**
     * Intelligence is reachable from Home and declared here so the existing navigation state
     * machine can hold it. It is NOT added to the bottom bar, which keeps the five-tab layout
     * exactly as it was.
     */
    INTELLIGENCE("Intelligence", Icons.Default.Security)
}

@AndroidEntryPoint
class MainActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            val viewModel: AdShieldViewModel = hiltViewModel()
            val settings by viewModel.settingsState.collectAsStateWithLifecycle()

            AdShieldProTheme(themePreference = settings.darkThemeMode) {
                AdShieldMainApp(viewModel = viewModel)
            }
        }
    }
}

@Composable
fun AdShieldMainApp(viewModel: AdShieldViewModel) {
    val context = LocalContext.current
    var currentTab by rememberSaveable { mutableStateOf(MainNavDestination.HOME) }
    var showAboutScreen by rememberSaveable { mutableStateOf(false) }
    val snackbarHostState = remember { SnackbarHostState() }

    // About is a full-screen overlay; Intelligence is a sub-surface of Home (no bottom-bar tab),
    // so system back must unwind them one level at a time instead of exiting the app.
    BackHandler(enabled = showAboutScreen || currentTab == MainNavDestination.INTELLIGENCE) {
        when {
            showAboutScreen -> showAboutScreen = false
            currentTab == MainNavDestination.INTELLIGENCE -> currentTab = MainNavDestination.HOME
        }
    }

    val vpnState by viewModel.vpnState.collectAsStateWithLifecycle()
    val settings by viewModel.settingsState.collectAsStateWithLifecycle()
    val intelligenceState by viewModel.intelligenceState.collectAsStateWithLifecycle()
    val recentLogs by viewModel.recentLogs.collectAsStateWithLifecycle()
    val liveTopApps by viewModel.liveTopApps.collectAsStateWithLifecycle()
    val topBlockedDomains by viewModel.topBlockedDomains.collectAsStateWithLifecycle()
    val sourceEffectiveness by viewModel.sourceEffectiveness.collectAsStateWithLifecycle()
    val allTimeTotal by viewModel.allTimeTotalQueries.collectAsStateWithLifecycle()
    val allTimeBlocked by viewModel.allTimeBlockedQueries.collectAsStateWithLifecycle()
    val allTimeAllowed by viewModel.allTimeAllowedQueries.collectAsStateWithLifecycle()
    val chartBuckets by viewModel.chartBuckets.collectAsStateWithLifecycle()
    val selectedChartRange by viewModel.selectedChartRange.collectAsStateWithLifecycle()
    val customRules by viewModel.customRules.collectAsStateWithLifecycle()
    val ruleConflicts by viewModel.ruleConflicts.collectAsStateWithLifecycle()
    val filterSources by viewModel.filterSources.collectAsStateWithLifecycle()
    val isUpdatingFilters by viewModel.isUpdatingFilters.collectAsStateWithLifecycle()
    val installedApps by viewModel.installedApps.collectAsStateWithLifecycle()
    val sandboxResult by viewModel.sandboxTestResult.collectAsStateWithLifecycle()
    val uiFeedback by viewModel.uiFeedbackMessage.collectAsStateWithLifecycle()
    val isCheckingForUpdates by viewModel.isCheckingForUpdates.collectAsStateWithLifecycle()

    // Phone Optimizer & AI Smart Boost states
    val ramSnapshot by viewModel.ramSnapshot.collectAsStateWithLifecycle()
    val ramUsageTrend by viewModel.ramUsageTrend.collectAsStateWithLifecycle()
    val storageMetrics by viewModel.storageMetrics.collectAsStateWithLifecycle()
    val batterySnapshot by viewModel.batterySnapshot.collectAsStateWithLifecycle()
    val temperatureTrend by viewModel.temperatureTrend.collectAsStateWithLifecycle()
    val healthAssessment by viewModel.healthAssessment.collectAsStateWithLifecycle()
    val smartBoostResult by viewModel.smartBoostResult.collectAsStateWithLifecycle()
    val isRunningSmartBoost by viewModel.isRunningSmartBoost.collectAsStateWithLifecycle()
    val junkScanReport by viewModel.junkScanReport.collectAsStateWithLifecycle()
    val isScanningJunk by viewModel.isScanningJunk.collectAsStateWithLifecycle()
    val ramOptimizationResult by viewModel.ramOptimizationResult.collectAsStateWithLifecycle()
    val installedGames by viewModel.installedGames.collectAsStateWithLifecycle()
    val isDndPolicyGranted by viewModel.isDndPolicyGranted.collectAsStateWithLifecycle()

    var showVpnConsentHelp by remember { mutableStateOf(false) }

    // Optional Android 13+ notification permission launcher (requested AFTER VPN consent,
    // so the two system dialogs never race each other). Service starts regardless of result.
    val notificationPermissionLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.RequestPermission()
    ) { _ ->
        viewModel.startVpnService()
    }

    val startAfterConsent: () -> Unit = {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            ContextCompat.checkSelfPermission(context, Manifest.permission.POST_NOTIFICATIONS) !=
            PackageManager.PERMISSION_GRANTED
        ) {
            notificationPermissionLauncher.launch(Manifest.permission.POST_NOTIFICATIONS)
        } else {
            viewModel.startVpnService()
        }
    }

    // Explicit Android VpnService consent dialog launcher
    val vpnConsentLauncher = rememberLauncherForActivityResult(
        contract = ActivityResultContracts.StartActivityForResult()
    ) { result ->
        // Some OEM ROMs return RESULT_CANCELED even after granting; re-verify with prepare().
        val consentGranted = result.resultCode == Activity.RESULT_OK ||
            runCatching { VpnService.prepare(context) == null }.getOrDefault(false)
        if (consentGranted) {
            startAfterConsent()
        } else {
            showVpnConsentHelp = true
        }
    }

    val launchVpnConsent: () -> Unit = {
        val prepareIntent = try {
            VpnService.prepare(context)
        } catch (e: Exception) {
            null.also { showVpnConsentHelp = true }
        }
        if (prepareIntent != null) {
            try {
                vpnConsentLauncher.launch(prepareIntent)
            } catch (e: Exception) {
                showVpnConsentHelp = true
            }
        } else if (!showVpnConsentHelp) {
            startAfterConsent()
        }
    }

    val handleToggleVpn: (Boolean) -> Unit = { enable ->
        if (enable) {
            launchVpnConsent()
        } else {
            viewModel.stopVpnService()
        }
    }

    if (showVpnConsentHelp) {
        AlertDialog(
            onDismissRequest = { showVpnConsentHelp = false },
            title = { Text("VPN permission needed") },
            text = {
                Text(
                    "AdShield Pro filters ads through a local, on-device VPN. Android didn't grant " +
                        "the VPN permission. This usually happens when:\n\n" +
                        "• \"Cancel\" was tapped on the connection request, or\n" +
                        "• Another VPN app is set as \"Always-on VPN\" (often with \"Block connections " +
                        "without VPN\" enabled).\n\n" +
                        "Tap Try Again and choose OK. If no dialog appears, open VPN settings, turn off " +
                        "Always-on for the other VPN app, then try again."
                )
            },
            confirmButton = {
                TextButton(onClick = {
                    showVpnConsentHelp = false
                    launchVpnConsent()
                }) { Text("Try Again") }
            },
            dismissButton = {
                TextButton(onClick = {
                    showVpnConsentHelp = false
                    try {
                        context.startActivity(
                            Intent(Settings.ACTION_VPN_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    } catch (e: Exception) {
                        context.startActivity(
                            Intent(Settings.ACTION_WIRELESS_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                        )
                    }
                }) { Text("Open VPN Settings") }
            }
        )
    }

    LaunchedEffect(uiFeedback) {
        val msg = uiFeedback
        if (!msg.isNullOrBlank()) {
            snackbarHostState.showSnackbar(msg)
            viewModel.clearFeedback()
        }
    }

    Box(modifier = Modifier.fillMaxSize()) {
        AuroraBackground(modifier = Modifier.fillMaxSize())
        Scaffold(
            modifier = Modifier.fillMaxSize(),
            containerColor = Color.Transparent,
            snackbarHost = { SnackbarHost(hostState = snackbarHostState) },
            bottomBar = {
                if (!showAboutScreen) {
                    Box(
                        modifier = Modifier
                            .fillMaxWidth()
                            .padding(horizontal = 16.dp, vertical = 10.dp)
                            .shadow(12.dp, RoundedCornerShape(26.dp))
                            .clip(RoundedCornerShape(26.dp))
                            .background(
                                Brush.horizontalGradient(
                                    listOf(
                                        MaterialTheme.colorScheme.surface,
                                        MaterialTheme.colorScheme.surfaceVariant.copy(alpha = 0.82f),
                                        MaterialTheme.colorScheme.surface
                                    )
                                )
                            )
                    ) {
                        Surface(
                            modifier = Modifier.fillMaxWidth(),
                            color = Color.Transparent,
                            shape = RoundedCornerShape(26.dp)
                        ) {
                            Row(
                                modifier = Modifier
                                    .fillMaxWidth()
                                    .padding(6.dp),
                                horizontalArrangement = Arrangement.SpaceBetween,
                                verticalAlignment = Alignment.CenterVertically
                            ) {
                                MainNavDestination.entries
                                    .filter { it != MainNavDestination.INTELLIGENCE }
                                    .forEach { dest ->
                                        val selected = currentTab == dest
                                        val iconScale by animateFloatAsState(
                                            targetValue = if (selected) 1.12f else 1f,
                                            animationSpec = spring(
                                                dampingRatio = Spring.DampingRatioMediumBouncy,
                                                stiffness = Spring.StiffnessMediumLow
                                            ),
                                            label = "nav_icon_scale_${dest.name}"
                                        )
                                        Column(
                                            modifier = Modifier
                                                .weight(1f)
                                                .clip(RoundedCornerShape(20.dp))
                                                .clickable { currentTab = dest }
                                                .padding(vertical = 5.dp),
                                            horizontalAlignment = Alignment.CenterHorizontally
                                        ) {
                                            Box(
                                                modifier = Modifier
                                                    .size(34.dp)
                                                    .clip(RoundedCornerShape(12.dp))
                                                    .background(
                                                        if (selected) {
                                                            MaterialTheme.colorScheme.primary.copy(alpha = 0.20f)
                                                        } else {
                                                            Color.Transparent
                                                        }
                                                    ),
                                                contentAlignment = Alignment.Center
                                            ) {
                                                Icon(
                                                    imageVector = dest.icon,
                                                    contentDescription = dest.label,
                                                    tint = if (selected) {
                                                        MaterialTheme.colorScheme.primary
                                                    } else {
                                                        MaterialTheme.colorScheme.onSurfaceVariant
                                                    },
                                                    modifier = Modifier
                                                        .size(20.dp)
                                                        .graphicsLayer {
                                                            scaleX = iconScale
                                                            scaleY = iconScale
                                                        }
                                                )
                                            }
                                            Spacer(modifier = Modifier.height(2.dp))
                                            Text(
                                                text = dest.label,
                                                fontSize = 10.sp,
                                                maxLines = 1,
                                                overflow = TextOverflow.Ellipsis,
                                                color = if (selected) {
                                                    MaterialTheme.colorScheme.primary
                                                } else {
                                                    MaterialTheme.colorScheme.onSurfaceVariant
                                                },
                                                fontWeight = if (selected) FontWeight.Bold else FontWeight.Normal
                                            )
                                        }
                                    }
                            }
                        }
                    }
                }
            }
    ) { innerPadding ->
        Box(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
        ) {
            AnimatedContent(
                targetState = currentTab,
                modifier = Modifier.fillMaxSize(),
                transitionSpec = {
                    val forward = targetState.ordinal > initialState.ordinal
                    val direction = if (forward) 1 else -1
                    (fadeIn(tween(280, delayMillis = 50)) +
                        slideInHorizontally(tween(340, easing = FastOutSlowInEasing)) { width ->
                            width / 12 * direction
                        }) togetherWith
                        (fadeOut(tween(150)) +
                            slideOutHorizontally(tween(340, easing = FastOutSlowInEasing)) { width ->
                                -width / 12 * direction
                            })
                },
                label = "tab_transition"
            ) { tab ->
            when (tab) {
                MainNavDestination.HOME -> HomeScreen(
                    vpnState = vpnState,
                    settings = settings,
                    allTimeTotal = allTimeTotal,
                    allTimeBlocked = allTimeBlocked,
                    allTimeAllowed = allTimeAllowed,
                    chartBuckets = chartBuckets,
                    isUpdatingFilters = isUpdatingFilters,
                    ramSnapshot = ramSnapshot,
                    storageMetrics = storageMetrics,
                    batterySnapshot = batterySnapshot,
                    healthAssessment = healthAssessment,
                    smartBoostResult = smartBoostResult,
                    isRunningSmartBoost = isRunningSmartBoost,
                    isCheckingForUpdates = isCheckingForUpdates,
                    onCheckForUpdates = viewModel::checkForUpdates,
                    onToggleVpn = handleToggleVpn,
                    onPauseResumeVpn = {
                        if (vpnState.status == VpnStatus.PAUSED) {
                            viewModel.resumeVpnService()
                        } else {
                            viewModel.pauseVpnService()
                        }
                    },
                    onSelectProtectionMode = viewModel::setProtectionMode,
                    onTriggerFilterSync = viewModel::triggerManualFilterUpdate,
                    onRunOptimizeNow = viewModel::runOneTapSmartBoost,
                    onOpenOptimizerTab = { currentTab = MainNavDestination.OPTIMIZER },
                    onOpenIntelligence = { currentTab = MainNavDestination.INTELLIGENCE }
                )

                MainNavDestination.AD_BLOCKER -> AdBlockerHubScreen(
                    sources = filterSources,
                    rules = customRules,
                    conflicts = ruleConflicts,
                    sandboxResult = sandboxResult,
                    settings = settings,
                    isUpdatingFilters = isUpdatingFilters,
                    browserContentBlocker = viewModel.browserContentBlocker,
                    onToggleSource = viewModel::toggleFilterSource,
                    onSyncAllNow = viewModel::triggerManualFilterUpdate,
                    onAddCustomSource = viewModel::addCustomFilterSource,
                    onDeleteCustomSource = viewModel::deleteCustomFilterSource,
                    onUpdateAutoSyncSchedule = viewModel::updateAutoSyncSchedule,
                    onAddRule = viewModel::addCustomRule,
                    onUpdateRule = viewModel::updateCustomRule,
                    onToggleRule = viewModel::toggleCustomRule,
                    onDeleteRule = viewModel::deleteCustomRule,
                    onDeduplicateRules = viewModel::deduplicateCustomRules,
                    onImportRulesText = viewModel::importRulesText,
                    onExportRulesText = viewModel::exportRulesText,
                    onTestDomainSandbox = viewModel::testDomainInSandbox,
                    onToggleSiteException = viewModel::toggleBrowserSiteException,
                    onUpdateBrowserPrivacy = viewModel::updateBrowserPrivacySettings,
                    onAddCustomCosmeticSelector = viewModel::addCustomCosmeticSelector,
                    onShowFeedback = viewModel::showFeedback
                )

                MainNavDestination.OPTIMIZER -> OptimizerScreen(
                    settings = settings,
                    ramSnapshot = ramSnapshot,
                    ramUsageTrend = ramUsageTrend,
                    storageMetrics = storageMetrics,
                    batterySnapshot = batterySnapshot,
                    temperatureTrend = temperatureTrend,
                    healthAssessment = healthAssessment,
                    smartBoostResult = smartBoostResult,
                    isRunningSmartBoost = isRunningSmartBoost,
                    junkScanReport = junkScanReport,
                    isScanningJunk = isScanningJunk,
                    ramOptimizationResult = ramOptimizationResult,
                    installedGames = installedGames,
                    isDndPolicyGranted = isDndPolicyGranted,
                    onRunSmartBoost = viewModel::runOneTapSmartBoost,
                    onScanJunk = viewModel::scanJunk,
                    onToggleJunkCandidate = viewModel::toggleJunkCandidateSelection,
                    onCleanSelectedJunk = viewModel::cleanSelectedJunk,
                    onAddExcludedJunkPath = viewModel::addExcludedJunkPath,
                    onRemoveExcludedJunkPath = viewModel::removeExcludedJunkPath,
                    onUpdateSmartAutoSchedule = viewModel::updateSmartAutoOptimizeSchedule,
                    onRunSmartRamOptimize = viewModel::runSmartRamOptimize,
                    onToggleFavoriteGame = viewModel::toggleFavoriteGame,
                    onUpdateGamingSettings = viewModel::updateGamingBoosterSettings,
                    onTriggerGameBoost = viewModel::triggerGameBoost,
                    onSelectBatteryMode = viewModel::selectAndApplyBatteryMode
                )

                MainNavDestination.STATISTICS -> ActivityScreen(
                    logs = recentLogs,
                    liveTopApps = liveTopApps,
                    topBlockedDomains = topBlockedDomains,
                    sourceEffectiveness = sourceEffectiveness,
                    chartBuckets = chartBuckets,
                    selectedRange = selectedChartRange,
                    allTimeTotal = allTimeTotal,
                    allTimeBlocked = allTimeBlocked,
                    allTimeAllowed = allTimeAllowed,
                    settings = settings,
                    onSelectRange = viewModel::selectChartRange,
                    onToggleDetailedLogging = viewModel::setDetailedLogging,
                    onChangeRetentionDays = viewModel::setLogRetentionDays,
                    onClearHistory = viewModel::clearAllHistory,
                    onQuickRuleFromLog = { domain, ruleType ->
                        viewModel.addCustomRule(
                            rawPattern = domain,
                            ruleType = ruleType,
                            matchType = RuleMatchType.SUBDOMAIN,
                            comment = "Added from Activity Log"
                        )
                    }
                )

                MainNavDestination.SETTINGS -> SettingsScreen(
                    showAboutScreen = showAboutScreen,
                    onOpenAbout = { showAboutScreen = true },
                    onCloseAbout = { showAboutScreen = false },
                    settings = settings,
                    installedApps = installedApps,
                    onUpdateResolverConfig = viewModel::updateDnsResolverConfig,
                    onLoadInstalledApps = viewModel::loadInstalledApps,
                    onToggleAppExclusion = viewModel::toggleAppExclusion,
                    onToggleAutoStartBoot = viewModel::setAutoStartOnBoot,
                    onChangeThemePreference = viewModel::setDarkThemePreference,
                    onExportBackupJson = viewModel::exportFullBackupJson,
                    onRestoreBackupJson = viewModel::restoreFullBackupJson,
                    adaptiveRules = viewModel.adaptiveRules.collectAsStateWithLifecycle().value,
                    appSummaries = viewModel.appPrivacySummaries.collectAsStateWithLifecycle().value,
                    bypassStatus = viewModel.bypassStatus.collectAsStateWithLifecycle().value,
                    onToggleAdaptiveRules = viewModel::setAdaptiveRulesEnabled,
                    onToggleBypassVisibility = viewModel::setBypassVisibilityEnabled,
                    onAdaptiveConsent = viewModel::setAdaptiveRuleConsent,
                    onAdaptiveBreakage = viewModel::reportAdaptiveRuleBreakage,
                    dnsDiagnostic = viewModel.dnsDiagnostic.collectAsStateWithLifecycle().value
                )

                MainNavDestination.INTELLIGENCE -> IntelligenceScreen(
                    state = intelligenceState,
                    onToggleValidation = viewModel::setAnswerValidationEnabled,
                    onToggleQnameCase = viewModel::setQnameCaseRandomisationEnabled,
                    onRunAnalysis = viewModel::runIntelligenceAnalysis,
                    onExportReceipts = {
                        viewModel.exportEvidenceReceipts { json ->
                            // Actually hand the receipts to the user: a share sheet the user can
                            // save to files, send to themselves, or verify offline. Previously the
                            // JSON was built and then dropped on the floor with only a length toast.
                            val sendIntent = Intent(Intent.ACTION_SEND).apply {
                                type = "text/plain"
                                putExtra(Intent.EXTRA_SUBJECT, "AdShield Pro evidence receipts")
                                putExtra(Intent.EXTRA_TEXT, json)
                                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                            }
                            val launched = runCatching {
                                context.startActivity(
                                    Intent.createChooser(sendIntent, "Export evidence receipts")
                                        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                                )
                            }.isSuccess
                            viewModel.showFeedback(
                                if (launched) {
                                    "Receipts ready to export (${json.length} chars) - hash-chained and verifiable offline"
                                } else {
                                    "No app available to receive the receipts export."
                                }
                            )
                        }
                    },
                    onAdoptProposal = viewModel::adoptProposal
                )
            }
            }
        }
    }
    }
}
