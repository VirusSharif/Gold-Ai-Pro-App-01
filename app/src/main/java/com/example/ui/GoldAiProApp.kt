package com.example.ui

import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ShowChart
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.Assessment
import androidx.compose.material.icons.filled.Book
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material3.Icon
import androidx.compose.material3.NavigationBar
import androidx.compose.material3.NavigationBarItem
import androidx.compose.material3.NavigationBarItemDefaults
import androidx.compose.material3.NavigationRail
import androidx.compose.material3.NavigationRailItem
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewmodel.compose.viewModel
import androidx.navigation.NavGraph.Companion.findStartDestination
import androidx.navigation.compose.NavHost
import androidx.navigation.compose.composable
import androidx.navigation.compose.currentBackStackEntryAsState
import androidx.navigation.compose.rememberNavController
import com.example.ui.screens.JournalScreen
import com.example.ui.screens.PerformanceScreen
import com.example.ui.screens.SettingsScreen
import com.example.ui.screens.SignalAnalysisScreen
import com.example.ui.screens.TerminalScreen
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.InstitutionalGoldDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextSecondary

object AppRoutes {
    const val ROUTE_TERMINAL = "terminal"
    const val ROUTE_ANALYSIS = "analysis"
    const val ROUTE_JOURNAL = "journal"
    const val ROUTE_PERFORMANCE = "performance"
    const val ROUTE_SETTINGS = "settings"
}

private data class NavTab(
    val route: String,
    val label: String,
    val icon: ImageVector
)

private val MAIN_TABS = listOf(
    NavTab(AppRoutes.ROUTE_TERMINAL, "Terminal", Icons.AutoMirrored.Filled.ShowChart),
    NavTab(AppRoutes.ROUTE_ANALYSIS, "Signal AI", Icons.Default.Analytics),
    NavTab(AppRoutes.ROUTE_JOURNAL, "Journal", Icons.Default.Book),
    NavTab(AppRoutes.ROUTE_PERFORMANCE, "Stats", Icons.Default.Assessment),
    NavTab(AppRoutes.ROUTE_SETTINGS, "Settings", Icons.Default.Settings)
)

@Composable
fun GoldAiProApp(
    viewModel: GoldAiViewModel = viewModel()
) {
    val navController = rememberNavController()
    val backStackEntry by navController.currentBackStackEntryAsState()
    val currentRoute = backStackEntry?.destination?.route ?: AppRoutes.ROUTE_TERMINAL

    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    val settings by viewModel.settings.collectAsStateWithLifecycle()
    val drawings by viewModel.activeDrawings.collectAsStateWithLifecycle()
    val journalEntries by viewModel.journalEntries.collectAsStateWithLifecycle()
    val isJournalLoaded by viewModel.isJournalLoaded.collectAsStateWithLifecycle()
    val journalStorageError by viewModel.journalStorageError.collectAsStateWithLifecycle()
    val performanceStats by viewModel.performanceStats.collectAsStateWithLifecycle()
    val reportPeriod by viewModel.reportPeriod.collectAsStateWithLifecycle()

    fun navigateTo(route: String) {
        navController.navigate(route) {
            popUpTo(navController.graph.findStartDestination().id) { saveState = true }
            launchSingleTop = true
            restoreState = true
        }
    }

    val hideNavChrome = uiState.isFullScreenChart && currentRoute == AppRoutes.ROUTE_TERMINAL

    BoxWithConstraints(modifier = Modifier.fillMaxSize()) {
        val useRail = maxWidth >= 600.dp

        Scaffold(
            containerColor = ObsidianBg,
            contentWindowInsets = WindowInsets(0, 0, 0, 0),
            bottomBar = {
                if (!useRail && !hideNavChrome) {
                    NavigationBar(
                        containerColor = CharcoalSurface,
                        tonalElevation = 0.dp
                    ) {
                        MAIN_TABS.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationBarItem(
                                selected = selected,
                                onClick = { navigateTo(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                colors = NavigationBarItemDefaults.colors(
                                    selectedIconColor = InstitutionalGold,
                                    selectedTextColor = InstitutionalGold,
                                    indicatorColor = InstitutionalGoldDim,
                                    unselectedIconColor = TextSecondary,
                                    unselectedTextColor = TextSecondary
                                ),
                                modifier = Modifier.testTag("nav_tab_${tab.route}")
                            )
                        }
                    }
                }
            }
        ) { innerPadding ->
            Row(
                modifier = Modifier
                    .fillMaxSize()
                    .padding(innerPadding)
            ) {
                if (useRail && !hideNavChrome) {
                    NavigationRail(containerColor = CharcoalSurface) {
                        MAIN_TABS.forEach { tab ->
                            val selected = currentRoute == tab.route
                            NavigationRailItem(
                                selected = selected,
                                onClick = { navigateTo(tab.route) },
                                icon = { Icon(tab.icon, contentDescription = tab.label) },
                                label = { Text(tab.label) },
                                modifier = Modifier.testTag("nav_rail_${tab.route}")
                            )
                        }
                    }
                }

                NavHost(
                    navController = navController,
                    startDestination = AppRoutes.ROUTE_TERMINAL,
                    modifier = Modifier.weight(1f)
                ) {
                    composable(AppRoutes.ROUTE_TERMINAL) {
                        TerminalScreen(
                            uiState = uiState,
                            drawings = drawings,
                            settings = settings,
                            onSelectSymbol = viewModel::selectSymbol,
                            onSelectTimeframe = viewModel::selectTimeframe,
                            onAnalyzeRefresh = viewModel::analyzeAndRefresh,
                            onToggleFullScreen = viewModel::toggleFullScreenChart,
                            onToggleSignalBox = viewModel::toggleSignalBoxOnChart,
                            onDismissError = viewModel::dismissError,
                            onSelectTool = viewModel::selectDrawingTool,
                            onSelectDrawing = viewModel::selectDrawing,
                            onCommitDrawing = viewModel::upsertDrawing,
                            onSelectPositionBox = viewModel::selectPositionBox,
                            onUpdatePositionBoxPresentation = viewModel::updatePositionBoxPresentation,
                            onToggleManualDrawings = viewModel::toggleManualDrawingsVisibility,
                            onDeleteSelectedDrawing = viewModel::deleteSelectedDrawing,
                            onClearAllDrawings = viewModel::clearAllDrawings,
                            onOpenSignalAnalysis = { navigateTo(AppRoutes.ROUTE_ANALYSIS) },
                            onOpenSettings = { navigateTo(AppRoutes.ROUTE_SETTINGS) }
                        )
                    }
                    composable(AppRoutes.ROUTE_ANALYSIS) {
                        SignalAnalysisScreen(
                            uiState = uiState,
                            onAnalyzeRefresh = viewModel::analyzeAndRefresh,
                            onLogExecutedTrade = { sig ->
                                viewModel.logActiveSignalAsExecuted(sig)
                                navigateTo(AppRoutes.ROUTE_JOURNAL)
                            },
                            onDismissSignal = viewModel::dismissLockedSignal
                        )
                    }
                    composable(AppRoutes.ROUTE_JOURNAL) {
                        JournalScreen(
                            entries = journalEntries,
                            defaultSymbol = uiState.selectedSymbol.symbol,
                            isLoading = !isJournalLoaded,
                            storageError = journalStorageError,
                            onRetryLoad = viewModel::retryJournalInitialization,
                            onDismissStorageError = viewModel::dismissJournalStorageError,
                            onUpdateEntry = viewModel::updateJournalEntry,
                            onAddManualTrade = viewModel::addManualJournalTrade,
                            onDeleteEntry = viewModel::deleteJournalEntry
                        )
                    }
                    composable(AppRoutes.ROUTE_PERFORMANCE) {
                        PerformanceScreen(
                            stats = performanceStats,
                            selectedPeriod = reportPeriod,
                            symbol = uiState.selectedSymbol.symbol,
                            forecastValidationReport = uiState.forecastValidationReport,
                            isRunningForecastValidation = uiState.isRunningForecastValidation,
                            onRunForecastValidation = viewModel::runForecastValidation,
                            onSelectPeriod = viewModel::setReportPeriod,
                            onBuildCsv = viewModel::buildCsvExport,
                            onBuildJsonBackup = viewModel::buildJsonBackup,
                            onRestoreJsonBackup = viewModel::restoreJsonBackup
                        )
                    }
                    composable(AppRoutes.ROUTE_SETTINGS) {
                        SettingsScreen(
                            settings = settings,
                            currentFeedMeta = uiState.feedMeta,
                            diagnostics = uiState.historicalDiagnostics,
                            onSaveTwelveDataKey = viewModel::saveTwelveDataKey,
                            onSaveStrategyParams = viewModel::saveStrategyParams,
                            onSaveOverlayToggles = viewModel::saveOverlayToggles,
                            onSaveScalpingLimits = viewModel::saveScalpingLimits,
                            onSavePaperTradingSettings = viewModel::savePaperTradingSettings,
                            onSaveConditionalTriggerMethod = viewModel::saveConditionalTriggerMethod
                        )
                    }
                }
            }
        }
    }
}
