package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Edit
import androidx.compose.material.icons.filled.Fullscreen
import androidx.compose.material.icons.filled.FullscreenExit
import androidx.compose.material.icons.filled.KeyboardArrowDown
import androidx.compose.material.icons.filled.Layers
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Visibility
import androidx.compose.material.icons.filled.VisibilityOff
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberModalBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.data.local.TerminalSettings
import com.example.domain.model.AssetClass
import com.example.domain.model.ChartDrawing
import com.example.domain.model.DrawingToolType
import com.example.domain.model.FeedFreshness
import com.example.domain.model.MarketSymbol
import com.example.domain.model.PositionBoxPresentation
import com.example.domain.model.ProactiveSetupState
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.Timeframe
import com.example.ui.TerminalUiState
import com.example.ui.chart.DrawingToolbar
import com.example.ui.chart.FinancialChartCanvas
import com.example.ui.chart.formatPrice
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BearishRedDim
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.BullishGreenDim
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.InstitutionalGoldDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.UUID

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun TerminalScreen(
    uiState: TerminalUiState,
    drawings: List<ChartDrawing>,
    settings: TerminalSettings,
    onSelectSymbol: (MarketSymbol) -> Unit,
    onSelectTimeframe: (Timeframe) -> Unit,
    onAnalyzeRefresh: () -> Unit,
    onToggleFullScreen: () -> Unit,
    onToggleSignalBox: () -> Unit,
    onDismissError: () -> Unit,
    onSelectTool: (DrawingToolType) -> Unit,
    onSelectDrawing: (String?) -> Unit,
    onCommitDrawing: (ChartDrawing) -> Unit,
    onSelectPositionBox: (String?) -> Unit,
    onUpdatePositionBoxPresentation: (PositionBoxPresentation) -> Unit,
    onToggleManualDrawings: () -> Unit,
    onDeleteSelectedDrawing: () -> Unit,
    onClearAllDrawings: () -> Unit,
    onOpenSignalAnalysis: () -> Unit,
    onOpenSettings: () -> Unit,
    modifier: Modifier = Modifier
) {
    var showMarketSelector by remember { mutableStateOf(false) }
    var showDrawingTools by remember { mutableStateOf(false) }
    var pendingTextLocation by remember { mutableStateOf<Pair<Long, Double>?>(null) }
    var noteInput by remember { mutableStateOf("") }
    var editingDrawing by remember { mutableStateOf<ChartDrawing?>(null) }

    val timeFmt = remember { SimpleDateFormat("HH:mm:ss", Locale.US) }

    Column(
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
    ) {
        // 1. Compact Header Bar: Symbol Selector (Left) + ANALYZE/REFRESH (Upper-Right)
        Surface(
            color = CharcoalSurface,
            border = BorderStroke(1.dp, BorderHairline),
            modifier = Modifier.fillMaxWidth()
        ) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 6.dp)
            ) {
                // Symbol Selector Pill
                Surface(
                    onClick = { showMarketSelector = true },
                    color = ElevatedSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier
                        .weight(1f, fill = false)
                        .testTag("market_selector_button")
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                    ) {
                        Text(
                            text = uiState.selectedSymbol.symbol,
                            style = MaterialTheme.typography.titleMedium,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Spacer(Modifier.width(6.dp))
                        val priceStr = uiState.ticker?.let {
                            formatPrice(it.lastPrice, uiState.selectedSymbol.priceDecimals)
                        } ?: "--"
                        val pct = uiState.ticker?.priceChangePercent ?: 0.0
                        val chgCol = if (pct >= 0.0) BullishGreen else BearishRed
                        Text(
                            text = priceStr,
                            style = MaterialTheme.typography.labelLarge,
                            color = chgCol
                        )
                        Spacer(Modifier.width(5.dp))
                        Text(
                            text = "${if (pct >= 0) "+" else ""}${String.format(Locale.US, "%.2f", pct)}%",
                            style = MaterialTheme.typography.labelSmall,
                            color = chgCol,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Icon(
                            imageVector = Icons.Default.KeyboardArrowDown,
                            contentDescription = "Select market symbol",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }
                }

                Spacer(Modifier.width(6.dp))

                // Compact Action Icons + ANALYZE / REFRESH Button in Upper-Right Corner
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp)
                ) {
                    IconButton(
                        onClick = { showDrawingTools = !showDrawingTools },
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("toggle_drawing_tools_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Edit,
                            contentDescription = "Toggle drawing tools",
                            tint = if (showDrawingTools) InstitutionalGold else TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = onToggleSignalBox,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("toggle_signal_box_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.isSignalBoxVisibleOnChart) Icons.Default.Visibility else Icons.Default.VisibilityOff,
                            contentDescription = "Toggle signal position box",
                            tint = if (uiState.isSignalBoxVisibleOnChart) InstitutionalGold else TextMuted,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    IconButton(
                        onClick = onToggleFullScreen,
                        modifier = Modifier
                            .size(36.dp)
                            .testTag("toggle_fullscreen_button")
                    ) {
                        Icon(
                            imageVector = if (uiState.isFullScreenChart) Icons.Default.FullscreenExit else Icons.Default.Fullscreen,
                            contentDescription = "Toggle fullscreen chart",
                            tint = TextSecondary,
                            modifier = Modifier.size(18.dp)
                        )
                    }

                    Button(
                        onClick = onAnalyzeRefresh,
                        enabled = !uiState.isAnalyzing,
                        colors = ButtonDefaults.buttonColors(
                            containerColor = InstitutionalGold,
                            contentColor = ObsidianBg
                        ),
                        contentPadding = PaddingValues(horizontal = 10.dp, vertical = 6.dp),
                        shape = RoundedCornerShape(7.dp),
                        modifier = Modifier
                            .height(34.dp)
                            .testTag("analyze_refresh_button")
                    ) {
                        if (uiState.isAnalyzing) {
                            CircularProgressIndicator(
                                strokeWidth = 2.dp,
                                color = ObsidianBg,
                                modifier = Modifier.size(14.dp)
                            )
                            Spacer(Modifier.width(5.dp))
                            Text("SCAN", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        } else {
                            Icon(Icons.Default.Refresh, contentDescription = null, modifier = Modifier.size(15.dp))
                            Spacer(Modifier.width(4.dp))
                            Text("ANALYZE", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold)
                        }
                    }
                }
            }
        }

        // 2. Timeframe Strip + Honest Market Data Source & Freshness Status
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(CharcoalSurface.copy(alpha = 0.7f))
                .padding(horizontal = 8.dp, vertical = 4.dp)
        ) {
            LazyRow(
                horizontalArrangement = Arrangement.spacedBy(4.dp),
                modifier = Modifier.weight(1f)
            ) {
                items(Timeframe.entries) { tf ->
                    val selected = tf == uiState.selectedTimeframe
                    Surface(
                        onClick = { onSelectTimeframe(tf) },
                        color = if (selected) InstitutionalGoldDim else ElevatedSurface,
                        shape = RoundedCornerShape(5.dp),
                        border = BorderStroke(1.dp, if (selected) InstitutionalGold else BorderHairline),
                        modifier = Modifier.testTag("tf_chip_${tf.code}")
                    ) {
                        Text(
                            text = tf.label,
                            style = MaterialTheme.typography.labelMedium,
                            color = if (selected) InstitutionalGold else TextSecondary,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
            }

            Spacer(Modifier.width(6.dp))

            // Honest Live / Delayed / Stale / Unavailable Indicator
            val (badgeColor, badgeText) = when (uiState.feedMeta.freshness) {
                FeedFreshness.REALTIME -> BullishGreen to "LIVE"
                FeedFreshness.POLLING -> CyanText() to "POLL"
                FeedFreshness.DELAYED -> AmberWarning to "DELAY"
                FeedFreshness.STALE -> AmberWarning to "STALE"
                FeedFreshness.DISCONNECTED -> BearishRed to "DISCONN"
                FeedFreshness.UNAVAILABLE -> BearishRed to "OFFLINE"
            }
            Row(
                verticalAlignment = Alignment.CenterVertically,
                modifier = Modifier
                    .clip(RoundedCornerShape(4.dp))
                    .clickable { onOpenSettings() }
                    .padding(horizontal = 4.dp, vertical = 2.dp)
            ) {
                Box(
                    modifier = Modifier
                        .size(7.dp)
                        .clip(CircleShape)
                        .background(badgeColor)
                )
                Spacer(Modifier.width(4.dp))
                val updatedTxt = if (uiState.feedMeta.lastUpdatedMs > 0L) {
                    timeFmt.format(Date(uiState.feedMeta.lastUpdatedMs))
                } else "--:--"
                Text(
                    text = "$badgeText • $updatedTxt",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary,
                    maxLines = 1
                )
            }
        }

        // 2b. Ultra-slim Feed Transparency Bar (kept OUTSIDE chart canvas so zero text overlaps candles)
        val decHeader = uiState.selectedSymbol.priceDecimals
        val bidAskInfo = if (uiState.ticker?.bid != null && uiState.ticker.ask != null) {
            " • Bid ${formatPrice(uiState.ticker.bid, decHeader)} / Ask ${formatPrice(uiState.ticker.ask, decHeader)}"
        } else ""
        val barsInfo = if (uiState.candles.isNotEmpty()) " • ${uiState.candles.size} bars" else ""
        Row(
            verticalAlignment = Alignment.CenterVertically,
            modifier = Modifier
                .fillMaxWidth()
                .background(ObsidianBg)
                .padding(horizontal = 8.dp, vertical = 2.dp)
        ) {
            Text(
                text = "${uiState.feedMeta.sourceName}$bidAskInfo$barsInfo",
                style = MaterialTheme.typography.labelSmall,
                color = TextMuted,
                maxLines = 1,
                overflow = TextOverflow.Ellipsis
            )
        }

        // 3. Collapsible Manual Drawing Toolbar
        if (showDrawingTools) {
            DrawingToolbar(
                activeTool = uiState.activeTool,
                hasSelectedDrawing = uiState.selectedDrawingId != null,
                hasAnyDrawings = drawings.isNotEmpty(),
                showManualDrawings = uiState.showManualDrawings,
                onSelectTool = onSelectTool,
                onEditSelected = {
                    editingDrawing = drawings.firstOrNull { it.id == uiState.selectedDrawingId }
                },
                onDeleteSelected = onDeleteSelectedDrawing,
                onToggleShowDrawings = onToggleManualDrawings,
                onClearAll = onClearAllDrawings
            )
        }

        // 4. Error Banner (Only shown on actual technical/data issues)
        if (uiState.errorMessage != null) {
            Surface(
                color = BearishRedDim,
                border = BorderStroke(1.dp, BearishRed),
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 8.dp, vertical = 4.dp)
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 6.dp)
                ) {
                    Text(
                        text = uiState.errorMessage,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary,
                        modifier = Modifier.weight(1f)
                    )
                    if (uiState.selectedSymbol.assetClass != AssetClass.CRYPTO) {
                        TextButton(onClick = onOpenSettings) {
                            Text("Key", color = InstitutionalGold, style = MaterialTheme.typography.labelMedium)
                        }
                    }
                    IconButton(onClick = onDismissError, modifier = Modifier.size(28.dp)) {
                        Icon(Icons.Default.Close, contentDescription = "Dismiss error", tint = TextPrimary, modifier = Modifier.size(16.dp))
                    }
                }
            }
        }

        // 5. PRIMARY FULL-HEIGHT CLEAN TRADINGVIEW-STYLE CHART CANVAS
        Box(
            modifier = Modifier
                .weight(1f)
                .fillMaxWidth()
        ) {
            FinancialChartCanvas(
                symbol = uiState.selectedSymbol.symbol,
                priceDecimals = uiState.selectedSymbol.priceDecimals,
                timeframe = uiState.selectedTimeframe,
                candles = uiState.candles,
                liveMarketPrice = uiState.ticker?.lastPrice,
                activeSignal = uiState.signalResult?.activeSignal,
                positionBoxPresentations = uiState.positionBoxPresentations,
                selectedPositionBoxSignalId = uiState.selectedPositionBoxSignalId,
                drawings = drawings,
                activeTool = uiState.activeTool,
                selectedDrawingId = uiState.selectedDrawingId,
                showManualDrawings = uiState.showManualDrawings,
                settings = settings,
                showSignalBox = uiState.isSignalBoxVisibleOnChart,
                onSelectDrawing = onSelectDrawing,
                onCommitDrawing = onCommitDrawing,
                onSelectPositionBox = onSelectPositionBox,
                onUpdatePositionBoxPresentation = onUpdatePositionBoxPresentation,
                onRequestTextAnnotation = { timeMs, price ->
                    pendingTextLocation = timeMs to price
                    noteInput = ""
                },
                modifier = Modifier
                    .fillMaxSize()
                    .testTag("main_chart_canvas")
            )

            if (uiState.isLoadingChart && uiState.candles.isEmpty()) {
                CircularProgressIndicator(
                    color = InstitutionalGold,
                    modifier = Modifier.align(Alignment.Center)
                )
            }
        }

        // 6. Slim 1-Line Bottom Signal Strip (tap to open full AI Signal Analysis)
        if (!uiState.isFullScreenChart) {
            val sigRes = uiState.signalResult
            val activeSig = sigRes?.activeSignal
            val bullScen = sigRes?.bullishScenario
            val bearScen = sigRes?.bearishScenario
            val developing = sigRes?.developingSetup
            Surface(
                onClick = onOpenSignalAnalysis,
                color = CharcoalSurface,
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("bottom_signal_strip")
            ) {
                Column(modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        if (activeSig != null) {
                            val isBuy = activeSig.direction == SignalDirection.BUY
                            val badgeCol = when (activeSig.status) {
                                SignalStatus.STOP_LOSS_HIT, SignalStatus.INVALIDATED -> BearishRed
                                SignalStatus.ENTRY_TRIGGERED -> CyanAccent
                                SignalStatus.CONDITIONAL, SignalStatus.BREAKEVEN -> InstitutionalGold
                                SignalStatus.AMBIGUOUS, SignalStatus.UNVERIFIED -> AmberWarning
                                SignalStatus.EXPIRED -> TextMuted
                                else -> if (isBuy) BullishGreen else BearishRed
                            }
                            val badgeBg = when (activeSig.status) {
                                SignalStatus.STOP_LOSS_HIT, SignalStatus.INVALIDATED -> BearishRedDim
                                SignalStatus.ENTRY_TRIGGERED -> ElevatedSurface
                                SignalStatus.CONDITIONAL, SignalStatus.BREAKEVEN,
                                SignalStatus.AMBIGUOUS, SignalStatus.UNVERIFIED -> InstitutionalGoldDim
                                SignalStatus.EXPIRED -> ElevatedSurface
                                else -> if (isBuy) BullishGreenDim else BearishRedDim
                            }
                            Surface(
                                color = badgeBg,
                                shape = RoundedCornerShape(4.dp)
                            ) {
                                Text(
                                    text = "[${activeSig.setupModel.code}] ${activeSig.direction.label} • ${activeSig.status.label}",
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeCol,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                            Spacer(Modifier.width(8.dp))
                            val dec = uiState.selectedSymbol.priceDecimals
                            Text(
                                text = "${activeSig.executionTimeframe.label} E:${formatPrice(activeSig.entryPrice, dec)} SL:${formatPrice(activeSig.stopLoss, dec)} TP1:${formatPrice(activeSig.tp1, dec)} (${String.format(Locale.US, "%.1f", activeSig.riskRewardTp1)}R)",
                                style = MaterialTheme.typography.labelMedium,
                                color = TextPrimary,
                                maxLines = 1,
                                overflow = TextOverflow.Ellipsis,
                                modifier = Modifier.weight(1f)
                            )
                            Spacer(Modifier.width(6.dp))
                            Text(
                                text = "${activeSig.scoreBreakdown.totalScore}/100",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = InstitutionalGold
                            )
                    } else if (bullScen != null || bearScen != null) {
                        val bullActive = bullScen?.state == ProactiveSetupState.WAITING_FOR_TRIGGER || bullScen?.state == ProactiveSetupState.SETUP_PREPARED
                        val bearActive = bearScen?.state == ProactiveSetupState.WAITING_FOR_TRIGGER || bearScen?.state == ProactiveSetupState.SETUP_PREPARED
                        val waitingTrigger = bullScen?.state == ProactiveSetupState.WAITING_FOR_TRIGGER || bearScen?.state == ProactiveSetupState.WAITING_FOR_TRIGGER

                        val (stripLabel, stripCol, stripBg) = when {
                            waitingTrigger -> Triple("WAIT TRIGGER", CyanAccent, ElevatedSurface)
                            bullActive && bearActive -> Triple("DUAL WATCH", InstitutionalGold, InstitutionalGoldDim)
                            bullActive -> Triple("BULL PREPARED", BullishGreen, BullishGreenDim)
                            bearActive -> Triple("BEAR PREPARED", BearishRed, BearishRedDim)
                            sigRes.scannerState == ProactiveSetupState.INVALIDATED -> Triple("INVALIDATED", AmberWarning, ElevatedSurface)
                            else -> Triple("SCANNING", TextSecondary, ElevatedSurface)
                        }
                        val leadScenario = listOfNotNull(bullScen, bearScen)
                            .sortedByDescending {
                                (if (it.state == ProactiveSetupState.WAITING_FOR_TRIGGER) 200 else if (it.state == ProactiveSetupState.SETUP_PREPARED) 100 else 0) +
                                    it.preparationScore
                            }
                            .first()

                        Surface(
                            color = stripBg,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = stripLabel,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = stripCol,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        val bullPrep = bullScen?.preparationScore ?: 0
                        val bearPrep = bearScen?.preparationScore ?: 0
                        Text(
                            text = "${leadScenario.direction.label} ${leadScenario.targetLiquidityLabel} • Bull $bullPrep / Bear $bearPrep",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Details",
                            style = MaterialTheme.typography.labelMedium,
                            color = InstitutionalGold
                        )
                    } else if (developing != null) {
                        Surface(
                            color = InstitutionalGoldDim,
                            shape = RoundedCornerShape(4.dp)
                        ) {
                            Text(
                                text = developing.scannerState,
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = InstitutionalGold,
                                modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                            )
                        }
                        Spacer(Modifier.width(8.dp))
                        Text(
                            text = "${developing.htfBias15m.label} 15M • Target: ${developing.nearestLiquidityTarget}",
                            style = MaterialTheme.typography.labelMedium,
                            color = TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.weight(1f)
                        )
                        Text(
                            text = "Details",
                            style = MaterialTheme.typography.labelMedium,
                            color = InstitutionalGold
                        )
                    } else {
                        Icon(Icons.Default.Layers, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(16.dp))
                        Spacer(Modifier.width(6.dp))
                        Text(
                            text = "Proactive 1M Liquidity Scanner initializing...",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary,
                            modifier = Modifier.weight(1f)
                        )
                    }
                    }
                    if (activeSig != null && activeSig.statusExplanation.isNotBlank()) {
                        Spacer(Modifier.height(3.dp))
                        Text(
                            text = activeSig.statusExplanation,
                            style = MaterialTheme.typography.labelSmall,
                            color = if (activeSig.isFeedStaleOrDisconnected) AmberWarning else TextSecondary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                            modifier = Modifier.testTag("bottom_signal_explanation")
                        )
                    }
                }
            }
        }
    }

    // Searchable Market Selector Modal
    if (showMarketSelector) {
        val sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)
        var searchQuery by remember { mutableStateOf("") }
        ModalBottomSheet(
            onDismissRequest = { showMarketSelector = false },
            sheetState = sheetState,
            containerColor = CharcoalSurface
        ) {
            Column(
                modifier = Modifier
                    .fillMaxWidth()
                    .padding(horizontal = 16.dp, vertical = 8.dp)
            ) {
                Text(
                    text = "Select Market Symbol",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
                Spacer(Modifier.height(8.dp))
                OutlinedTextField(
                    value = searchQuery,
                    onValueChange = { searchQuery = it },
                    placeholder = { Text("Search XAUUSD, BTCUSDT, EURUSD...") },
                    leadingIcon = { Icon(Icons.Default.Search, contentDescription = "Search") },
                    singleLine = true,
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("symbol_search_input")
                )
                Spacer(Modifier.height(10.dp))

                val filtered = SupportedMarkets.ALL.filter {
                    searchQuery.isBlank() ||
                        it.symbol.contains(searchQuery, ignoreCase = true) ||
                        it.displayName.contains(searchQuery, ignoreCase = true) ||
                        it.assetClass.label.contains(searchQuery, ignoreCase = true)
                }

                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.height(380.dp)
                ) {
                    AssetClass.entries.forEach { category ->
                        val catItems = filtered.filter { it.assetClass == category }
                        if (catItems.isNotEmpty()) {
                            item(key = "hdr_${category.name}") {
                                Text(
                                    text = category.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    color = InstitutionalGold,
                                    modifier = Modifier.padding(top = 6.dp, bottom = 2.dp)
                                )
                            }
                            items(catItems, key = { it.symbol }) { market ->
                                val isSelected = market.symbol == uiState.selectedSymbol.symbol
                                Surface(
                                    onClick = {
                                        onSelectSymbol(market)
                                        showMarketSelector = false
                                    },
                                    color = if (isSelected) InstitutionalGoldDim else ElevatedSurface,
                                    shape = RoundedCornerShape(8.dp),
                                    border = BorderStroke(1.dp, if (isSelected) InstitutionalGold else BorderHairline),
                                    modifier = Modifier
                                        .fillMaxWidth()
                                        .testTag("symbol_option_${market.symbol}")
                                ) {
                                    Row(
                                        verticalAlignment = Alignment.CenterVertically,
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 10.dp)
                                    ) {
                                        Column {
                                            Text(
                                                text = market.symbol,
                                                style = MaterialTheme.typography.titleSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = TextPrimary
                                            )
                                            Text(
                                                text = market.displayName,
                                                style = MaterialTheme.typography.bodySmall,
                                                color = TextSecondary
                                            )
                                        }
                                        val feedNote = when (market.assetClass) {
                                            AssetClass.CRYPTO -> "Binance / Bybit / OKX"
                                            AssetClass.METALS ->
                                                if (settings.twelveDataApiKey.isNotBlank()) "Twelve Data Spot" else "Biquote / Yahoo Spot"
                                            AssetClass.FOREX ->
                                                if (settings.twelveDataApiKey.isNotBlank()) "Twelve Data FX" else "Biquote / Yahoo Spot"
                                        }
                                        val noteColor = when {
                                            market.assetClass == AssetClass.CRYPTO || settings.twelveDataApiKey.isNotBlank() -> BullishGreen
                                            market.assetClass == AssetClass.METALS -> CyanText()
                                            else -> CyanText()
                                        }
                                        Text(
                                            text = feedNote,
                                            style = MaterialTheme.typography.labelSmall,
                                            color = noteColor
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
                Spacer(Modifier.height(16.dp))
            }
        }
    }

    // Text Annotation Input Dialog
    pendingTextLocation?.let { (timeMs, price) ->
        AlertDialog(
            onDismissRequest = { pendingTextLocation = null },
            containerColor = CharcoalSurface,
            title = { Text("Add Chart Note", color = TextPrimary) },
            text = {
                OutlinedTextField(
                    value = noteInput,
                    onValueChange = { noteInput = it },
                    label = { Text("Annotation text") },
                    singleLine = true
                )
            },
            confirmButton = {
                Button(
                    onClick = {
                        if (noteInput.isNotBlank()) {
                            onCommitDrawing(
                                ChartDrawing(
                                    id = "DRW_${UUID.randomUUID().toString().take(8)}",
                                    symbol = uiState.selectedSymbol.symbol,
                                    timeframe = uiState.selectedTimeframe.code,
                                    toolType = DrawingToolType.TEXT_ANNOTATION,
                                    time1Ms = timeMs,
                                    price1 = price,
                                    time2Ms = timeMs,
                                    price2 = price,
                                    label = noteInput.trim(),
                                    colorHex = 0xFFF0B90B
                                )
                            )
                        }
                        pendingTextLocation = null
                    }
                ) {
                    Text("Place")
                }
            },
            dismissButton = {
                TextButton(onClick = { pendingTextLocation = null }) {
                    Text("Cancel")
                }
            }
        )
    }

    // Edit Selected Manual Drawing Dialog
    editingDrawing?.let { target ->
        val dec = uiState.selectedSymbol.priceDecimals
        var labelText by remember(target.id) { mutableStateOf(target.label) }
        var p1Text by remember(target.id) { mutableStateOf(formatPrice(target.price1, dec)) }
        var p2Text by remember(target.id) { mutableStateOf(formatPrice(target.price2, dec)) }
        var p3Text by remember(target.id) { mutableStateOf(target.price3?.let { formatPrice(it, dec) } ?: "") }
        val isSinglePrice = target.toolType == DrawingToolType.HORIZONTAL_LINE ||
            target.toolType == DrawingToolType.SUPPORT_RESISTANCE ||
            target.toolType == DrawingToolType.PRICE_MARKER ||
            target.toolType == DrawingToolType.TEXT_ANNOTATION

        AlertDialog(
            onDismissRequest = { editingDrawing = null },
            containerColor = CharcoalSurface,
            title = { Text("Edit ${target.toolType.label}", color = TextPrimary) },
            text = {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = labelText,
                        onValueChange = { labelText = it },
                        label = { Text("Label / Note") },
                        singleLine = true
                    )
                    OutlinedTextField(
                        value = p1Text,
                        onValueChange = { p1Text = it },
                        label = { Text(if (isSinglePrice) "Price" else "Anchor 1 Price") },
                        singleLine = true
                    )
                    if (!isSinglePrice) {
                        OutlinedTextField(
                            value = p2Text,
                            onValueChange = { p2Text = it },
                            label = { Text("Anchor 2 / SL Price") },
                            singleLine = true
                        )
                    }
                    if (target.price3 != null) {
                        OutlinedTextField(
                            value = p3Text,
                            onValueChange = { p3Text = it },
                            label = { Text("Target Price") },
                            singleLine = true
                        )
                    }
                }
            },
            confirmButton = {
                Button(
                    onClick = {
                        val np1 = p1Text.toDoubleOrNull() ?: target.price1
                        val np2 = if (isSinglePrice) np1 else (p2Text.toDoubleOrNull() ?: target.price2)
                        val np3 = if (target.price3 != null) (p3Text.toDoubleOrNull() ?: target.price3) else null
                        onCommitDrawing(
                            target.copy(
                                label = labelText.trim(),
                                price1 = np1,
                                price2 = np2,
                                price3 = np3
                            )
                        )
                        editingDrawing = null
                    }
                ) {
                    Text("Save")
                }
            },
            dismissButton = {
                TextButton(onClick = { editingDrawing = null }) {
                    Text("Cancel")
                }
            }
        )
    }
}

@Composable
private fun CyanText() = com.example.ui.theme.CyanAccent
