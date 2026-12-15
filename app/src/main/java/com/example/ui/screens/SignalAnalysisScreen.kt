package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.CheckCircle
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.RadioButtonUnchecked
import androidx.compose.material.icons.filled.Refresh
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import com.example.domain.model.MarketBias
import com.example.domain.model.ProactiveScenario
import com.example.domain.model.ProactiveSetupState
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.TradeSignal
import com.example.ui.TerminalUiState
import com.example.ui.chart.formatPrice
import com.example.ui.theme.AmberWarning
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BearishRedDim
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.BorderStrong
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.BullishGreenDim
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.HighSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.InstitutionalGoldDim
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextMuted
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

@Composable
fun SignalAnalysisScreen(
    uiState: TerminalUiState,
    onAnalyzeRefresh: () -> Unit,
    onLogExecutedTrade: (TradeSignal) -> Unit,
    onDismissSignal: () -> Unit,
    modifier: Modifier = Modifier
) {
    val result = uiState.signalResult
    val active = result?.activeSignal
    val bullScenario = result?.bullishScenario
    val bearScenario = result?.bearishScenario
    val developing = result?.developingSetup
    val dec = uiState.selectedSymbol.priceDecimals
    val dtFmt = remember { SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US) }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(16.dp)
    ) {
        // 1. Header + Proactive Scanner Bar
        item {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                        Text(
                            text = "Proactive Liquidity Scalper",
                            style = MaterialTheme.typography.headlineSmall,
                            color = TextPrimary,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis
                        )
                        Text(
                            text = "${uiState.selectedSymbol.symbol} • Auto-scans each closed 1M bar",
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                    }
                    Button(
                        onClick = onAnalyzeRefresh,
                        enabled = !uiState.isAnalyzing,
                        colors = ButtonDefaults.buttonColors(containerColor = InstitutionalGold, contentColor = ObsidianBg),
                        modifier = Modifier.testTag("analysis_screen_refresh_button")
                    ) {
                        Icon(
                            imageVector = Icons.Default.Refresh,
                            contentDescription = "Rescan",
                            modifier = Modifier.size(16.dp)
                        )
                        Spacer(Modifier.size(6.dp))
                        Text(if (uiState.isAnalyzing) "Scanning..." else "Analyze")
                    }
                }

                // Live Proactive Status Strip
                val scannerState = result?.scannerState ?: ProactiveSetupState.SCANNING
                val (badgeColor, badgeBg) = stateColors(scannerState)
                Surface(
                    color = CharcoalSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(horizontal = 12.dp, vertical = 8.dp)
                    ) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.spacedBy(8.dp)
                        ) {
                            Surface(color = badgeBg, shape = RoundedCornerShape(4.dp)) {
                                Text(
                                    text = if (uiState.isProactiveScanning) "RESCANNING 1M..." else scannerState.label,
                                    style = MaterialTheme.typography.labelSmall,
                                    fontWeight = FontWeight.Bold,
                                    color = badgeColor,
                                    modifier = Modifier.padding(horizontal = 6.dp, vertical = 3.dp)
                                )
                            }
                            uiState.ticker?.lastPrice?.let { px ->
                                Text(
                                    text = "Live: ${formatPrice(px, dec)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.SemiBold,
                                    color = TextPrimary
                                )
                            }
                        }
                        val scanTimeTxt = uiState.lastAnalysisCompletedMs?.let { dtFmt.format(Date(it)) } ?: "Warming..."
                        Text(
                            text = scanTimeTxt,
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        // 2. AI Market Direction & Price Target Prediction Dashboard (distinct from executable TradeSignal)
        val forecast = result?.marketForecast
        if (forecast != null) {
            item {
                PredictionDashboardCard(
                    forecast = forecast,
                    forecastHistory = result.forecastHistory,
                    livePrice = uiState.ticker?.lastPrice,
                    dec = dec,
                    dtFmt = dtFmt
                )
            }
        }

        // 3. Confirmed / Active Trade Signal Card (only when strict >= 70/80 & all execution gates pass)
        if (active != null) {
            item {
                ActiveTradeSignalCard(
                    active = active,
                    dec = dec,
                    dtFmt = dtFmt,
                    onLogExecutedTrade = onLogExecutedTrade,
                    onDismissSignal = onDismissSignal
                )
            }
        }

        // 3. Simultaneous Dual-Scenario Cards (BULLISH + BEARISH independently)
        if (bullScenario != null || bearScenario != null) {
            item {
                Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    Text(
                        text = "Dual-Scenario Liquidity Watch",
                        style = MaterialTheme.typography.titleMedium,
                        color = TextPrimary
                    )
                    BoxWithConstraints(modifier = Modifier.fillMaxWidth()) {
                        if (maxWidth >= 720.dp && bullScenario != null && bearScenario != null) {
                            Row(
                                horizontalArrangement = Arrangement.spacedBy(12.dp),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                ProactiveOpportunityCard(
                                    scenario = bullScenario,
                                    dec = dec,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("bullish_opportunity_card")
                                )
                                ProactiveOpportunityCard(
                                    scenario = bearScenario,
                                    dec = dec,
                                    modifier = Modifier
                                        .weight(1f)
                                        .testTag("bearish_opportunity_card")
                                )
                            }
                        } else {
                            Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                                bullScenario?.let {
                                    ProactiveOpportunityCard(
                                        scenario = it,
                                        dec = dec,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("bullish_opportunity_card")
                                    )
                                }
                                bearScenario?.let {
                                    ProactiveOpportunityCard(
                                        scenario = it,
                                        dec = dec,
                                        modifier = Modifier
                                            .fillMaxWidth()
                                            .testTag("bearish_opportunity_card")
                                    )
                                }
                            }
                        }
                    }
                }
            }
        } else if (developing != null) {
            item {
                Surface(
                    color = CharcoalSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, InstitutionalGold.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Text(
                            text = "${developing.scannerState} • ${developing.htfBias15m.label} 15M",
                            style = MaterialTheme.typography.labelLarge,
                            color = InstitutionalGold
                        )
                        Text(
                            text = developing.reasonNoConfirmedSignal,
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextPrimary
                        )
                        DetailRow("Nearest Liquidity Pool", developing.nearestLiquidityTarget)
                        DetailRow("Entry Trigger", developing.entryTriggerDescription)
                    }
                }
            }
        } else {
            item {
                Surface(
                    color = CharcoalSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Box(Modifier.padding(24.dp), contentAlignment = Alignment.Center) {
                        Text(
                            text = "Initializing multi-timeframe 1M/3M/5M/15M proactive liquidity scanner...",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        // 4. Multi-Timeframe Context Matrix
        if (result != null) {
            item {
                Text(
                    text = "Multi-Timeframe Context Matrix",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
            val list = listOfNotNull(
                result.m30Analysis,
                result.m15Analysis,
                result.m5Analysis,
                result.m3Analysis,
                result.m1Analysis
            )
            items(list.size) { idx ->
                TimeframeMatrixCard(list[idx], dec)
            }
        }
    }
}

@Composable
private fun ActiveTradeSignalCard(
    active: TradeSignal,
    dec: Int,
    dtFmt: SimpleDateFormat,
    onLogExecutedTrade: (TradeSignal) -> Unit,
    onDismissSignal: () -> Unit
) {
    val isBuy = active.direction == SignalDirection.BUY
    val accent = when (active.status) {
        SignalStatus.STOP_LOSS_HIT, SignalStatus.INVALIDATED -> BearishRed
        SignalStatus.ENTRY_TRIGGERED -> CyanAccent
        SignalStatus.CONDITIONAL, SignalStatus.BREAKEVEN -> InstitutionalGold
        SignalStatus.AMBIGUOUS, SignalStatus.UNVERIFIED -> AmberWarning
        else -> if (isBuy) BullishGreen else BearishRed
    }
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, accent.copy(alpha = 0.7f)),
        modifier = Modifier
            .fillMaxWidth()
            .testTag("active_trade_signal_card")
    ) {
        Column(modifier = Modifier.padding(14.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    Surface(
                        color = if (isBuy) BullishGreenDim else BearishRedDim,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = active.classification.label,
                            style = MaterialTheme.typography.labelLarge,
                            color = if (isBuy) BullishGreen else BearishRed,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                    Surface(
                        color = InstitutionalGoldDim,
                        shape = RoundedCornerShape(6.dp)
                    ) {
                        Text(
                            text = "${active.executionTimeframe.label} • ${active.status.label}",
                            style = MaterialTheme.typography.labelMedium,
                            color = accent,
                            modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                        )
                    }
                }
                Text(
                    text = "${active.scoreBreakdown.totalScore}/100 • ${active.scoreTier.label}",
                    style = MaterialTheme.typography.titleSmall,
                    fontWeight = FontWeight.Bold,
                    color = if (active.scoreBreakdown.totalScore >= 80) BullishGreen else InstitutionalGold
                )
            }

            Spacer(Modifier.height(8.dp))
            Text(
                text = "${active.setupType} • ID: ${active.id}",
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            Text(
                text = "Market @ Creation: ${formatPrice(active.marketPriceAtCreation, dec)} • Entry Zone: ${formatPrice(active.entryZoneLow, dec)}–${formatPrice(active.entryZoneHigh, dec)}",
                style = MaterialTheme.typography.labelSmall,
                color = CyanAccent
            )
            Text(
                text = "Created: ${dtFmt.format(Date(active.createdAtMs))}" +
                    (active.entryActivatedAtMs?.let { " • Executed: ${dtFmt.format(Date(it))}" }
                        ?: active.entryTriggeredAtMs?.let { " • Triggered: ${dtFmt.format(Date(it))}" }
                        ?: " • Awaiting Entry Trigger"),
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Text(
                text = "Trigger Rule: ${active.triggerMethod.label} (${active.entryDirectionMode.label})",
                style = MaterialTheme.typography.labelSmall,
                color = TextSecondary
            )
            if (active.statusExplanation.isNotBlank()) {
                Surface(
                    color = ElevatedSurface,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(
                        1.dp,
                        (if (active.isFeedStaleOrDisconnected) AmberWarning else accent).copy(alpha = 0.45f)
                    ),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(top = 6.dp)
                        .testTag("signal_status_explanation")
                ) {
                    Text(
                        text = "${active.status.label}: ${active.statusExplanation}",
                        style = MaterialTheme.typography.bodySmall,
                        color = if (active.isFeedStaleOrDisconnected) AmberWarning else TextPrimary,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 6.dp)
                    )
                }
            }
            active.outcomeSourceNote?.takeIf { it.isNotBlank() }?.let { note ->
                Text(
                    text = "Execution Proof: $note",
                    style = MaterialTheme.typography.labelSmall,
                    color = InstitutionalGold,
                    modifier = Modifier.padding(top = 4.dp)
                )
            }

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PriceBox("ENTRY", formatPrice(active.entryPrice, dec), InstitutionalGold, Modifier.weight(1f))
                PriceBox("STOP LOSS", formatPrice(active.stopLoss, dec), BearishRed, Modifier.weight(1f))
            }
            Spacer(Modifier.height(8.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PriceBox("TP1 (${String.format(Locale.US, "%.2f", active.riskRewardTp1)}R)", formatPrice(active.tp1, dec), BullishGreen, Modifier.weight(1f))
                PriceBox("TP2 (${String.format(Locale.US, "%.2f", active.riskRewardTp2)}R)", formatPrice(active.tp2, dec), BullishGreen, Modifier.weight(1f))
                PriceBox("TP3 (${String.format(Locale.US, "%.2f", active.riskRewardTp3)}R)", formatPrice(active.tp3, dec), BullishGreen, Modifier.weight(1f))
            }

            Spacer(Modifier.height(10.dp))
            DetailRow("Setup Rationale", active.rationaleSummary)
            DetailRow("Expected Holding Time", "${active.expectedHoldLabel} (${active.executionTimeframe.label} Scalp)")
            DetailRow("HTF Bias (15M / 5M / 3M)", "${active.htfBias15m.label} / ${active.mtfBias5m.label} / ${active.ltfBias3m.label}")
            DetailRow("Liquidity Event / Context", active.liquiditySweepLabel)
            DetailRow("Market Structure", active.marketStructureConfirmation)
            DetailRow("FVG / Order Block", active.fvgOrObInfo)
            DetailRow("Risk & Spread Profile", active.fibConfluenceInfo)
            DetailRow("Invalidation Rule", active.invalidationConditions)

            Spacer(Modifier.height(12.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                val isAwaitingExecution = active.status.isAwaitingExecution
                Button(
                    onClick = { onLogExecutedTrade(active) },
                    colors = ButtonDefaults.buttonColors(
                        containerColor = if (isAwaitingExecution) InstitutionalGold else BullishGreen,
                        contentColor = ObsidianBg
                    ),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("log_executed_trade_button")
                ) {
                    Text(
                        text = when (active.status) {
                            SignalStatus.ENTRY_TRIGGERED -> "Save Trigger Snapshot"
                            SignalStatus.CONDITIONAL -> "Save Conditional Snapshot"
                            else -> "Log Executed Trade"
                        },
                        fontWeight = FontWeight.Bold
                    )
                }
                OutlinedButton(
                    onClick = onDismissSignal,
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.testTag("dismiss_locked_signal_button")
                ) {
                    Text("Unlock", color = TextSecondary)
                }
            }
        }
    }
}

@Composable
private fun ProactiveOpportunityCard(
    scenario: ProactiveScenario,
    dec: Int,
    modifier: Modifier = Modifier
) {
    val isBuy = scenario.direction == SignalDirection.BUY
    val dirColor = if (isBuy) BullishGreen else BearishRed
    val dirBg = if (isBuy) BullishGreenDim else BearishRedDim
    val (stateCol, stateBg) = stateColors(scenario.state)
    var showAudit by remember(scenario.direction) { mutableStateOf(false) }
    var auditPreparationMode by remember(scenario.direction) { mutableStateOf(false) }

    val borderCol = when (scenario.state) {
        ProactiveSetupState.ACTIVE_SIGNAL -> dirColor.copy(alpha = 0.85f)
        ProactiveSetupState.WAITING_FOR_TRIGGER -> CyanAccent.copy(alpha = 0.65f)
        ProactiveSetupState.SETUP_PREPARED -> dirColor.copy(alpha = 0.38f)
        ProactiveSetupState.INVALIDATED, ProactiveSetupState.EXPIRED -> BorderStrong
        ProactiveSetupState.SCANNING -> BorderHairline
    }

    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, borderCol),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            // Card Top Header: Direction + State Badge
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Surface(color = dirBg, shape = RoundedCornerShape(6.dp)) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(4.dp),
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    ) {
                        Icon(
                            imageVector = if (isBuy) Icons.Default.TrendingUp else Icons.Default.TrendingDown,
                            contentDescription = null,
                            tint = dirColor,
                            modifier = Modifier.size(15.dp)
                        )
                        Text(
                            text = if (isBuy) "BULLISH OPPORTUNITY" else "BEARISH OPPORTUNITY",
                            style = MaterialTheme.typography.labelLarge,
                            fontWeight = FontWeight.Bold,
                            color = dirColor
                        )
                    }
                }
                Surface(color = stateBg, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = scenario.state.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = stateCol,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Status Headline & Model Tag
            Text(
                text = scenario.statusHeadline,
                style = MaterialTheme.typography.titleSmall,
                color = TextPrimary
            )
            scenario.setupModel?.let { m ->
                Text(
                    text = "Model ${m.code}: ${m.label} • ${scenario.confirmationTier.label}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanAccent
                )
            }

            // Dual Scores: Preparation vs Confirmation
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                PriceBox(
                    label = "PREPARATION",
                    value = "${scenario.preparationScore}/100",
                    color = if (scenario.preparationScore >= 60) CyanAccent else TextPrimary,
                    modifier = Modifier.weight(1f)
                )
                PriceBox(
                    label = "CONFIRMATION (70+)",
                    value = "${scenario.confirmationScore}/100",
                    color = when {
                        scenario.confirmationScore >= 80 -> BullishGreen
                        scenario.confirmationScore >= 70 -> CyanAccent
                        scenario.confirmationScore >= 60 -> InstitutionalGold
                        else -> TextSecondary
                    },
                    modifier = Modifier.weight(1f)
                )
                scenario.distanceToTriggerAtr?.let { d ->
                    PriceBox(
                        label = "DIST TO TRIGGER",
                        value = "${String.format(Locale.US, "%.2f", d)}x ATR",
                        color = if (d <= 1.25) CyanAccent else TextSecondary,
                        modifier = Modifier.weight(1f)
                    )
                }
            }

            // Liquidity Zone & Entry Zone Info
            DetailRow("Target Liquidity Pool", scenario.targetLiquidityLabel)
            if (scenario.expectedSweepZoneLow != null && scenario.expectedSweepZoneHigh != null) {
                DetailRow(
                    "Expected Sweep Zone",
                    "${formatPrice(scenario.expectedSweepZoneLow, dec)} – ${formatPrice(scenario.expectedSweepZoneHigh, dec)}"
                )
            }
            if (scenario.entryZoneLow != null && scenario.entryZoneHigh != null) {
                DetailRow(
                    "Conditional Entry Zone",
                    "${formatPrice(scenario.entryZoneLow, dec)} – ${formatPrice(scenario.entryZoneHigh, dec)}"
                )
            }

            // Planned Risk & Target Grid (if computed & valid)
            if (scenario.plannedEntryPrice != null && scenario.stopLoss != null) {
                val slLabel = scenario.slAtrMultiple?.let {
                    "PLANNED SL (${String.format(Locale.US, "%.2f", it)}x)"
                } ?: "PLANNED SL"
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                    PriceBox(
                        label = if (scenario.state.isExecutableOrLive) "ENTRY" else "COND. ENTRY",
                        value = formatPrice(scenario.plannedEntryPrice, dec),
                        color = InstitutionalGold,
                        modifier = Modifier.weight(1f)
                    )
                    PriceBox(
                        label = slLabel,
                        value = formatPrice(scenario.stopLoss, dec),
                        color = BearishRed,
                        modifier = Modifier.weight(1f)
                    )
                }
                if (scenario.tp1 != null && scenario.tp2 != null && scenario.tp3 != null) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        PriceBox(
                            label = "TP1 (${String.format(Locale.US, "%.2f", scenario.riskRewardTp1 ?: 0.0)}R)",
                            value = formatPrice(scenario.tp1, dec),
                            color = BullishGreen,
                            modifier = Modifier.weight(1f)
                        )
                        PriceBox(
                            label = "TP2 (${String.format(Locale.US, "%.2f", scenario.riskRewardTp2 ?: 0.0)}R)",
                            value = formatPrice(scenario.tp2, dec),
                            color = BullishGreen,
                            modifier = Modifier.weight(1f)
                        )
                        PriceBox(
                            label = "TP3 (${String.format(Locale.US, "%.2f", scenario.riskRewardTp3 ?: 0.0)}R)",
                            value = formatPrice(scenario.tp3, dec),
                            color = BullishGreen,
                            modifier = Modifier.weight(1f)
                        )
                    }
                }
            }

            // Required Candle Behavior + Checklist
            DetailRow("Required Candle Behavior", scenario.requiredCandleBehavior)
            Column(verticalArrangement = Arrangement.spacedBy(3.dp)) {
                Text("Confirmation Checklist", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                scenario.confirmationChecklist.forEach { step ->
                    val done = step.startsWith("[OK]")
                    val clean = step.removePrefix("[OK] ").removePrefix("[..] ")
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.spacedBy(6.dp)
                    ) {
                        Icon(
                            imageVector = if (done) Icons.Default.CheckCircle else Icons.Default.RadioButtonUnchecked,
                            contentDescription = null,
                            tint = if (done) BullishGreen else TextMuted,
                            modifier = Modifier.size(14.dp)
                        )
                        Text(
                            text = clean,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (done) TextPrimary else TextSecondary
                        )
                    }
                }
            }

            DetailRow("Expiration / Invalidation Rule", scenario.expirationCondition)

            scenario.invalidationReason?.takeIf { it.isNotBlank() }?.let { reason ->
                Surface(
                    color = HighSurface,
                    shape = RoundedCornerShape(6.dp),
                    border = BorderStroke(1.dp, AmberWarning.copy(alpha = 0.5f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Text(
                        text = "Filter Audit: $reason",
                        style = MaterialTheme.typography.bodySmall,
                        color = AmberWarning,
                        modifier = Modifier.padding(8.dp)
                    )
                }
            }

            // Collapsible 7-Component Confluence Breakdown Audit (100% component sum verified)
            TextButton(
                onClick = { showAudit = !showAudit },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("toggle_score_audit_${scenario.direction.name.lowercase()}")
            ) {
                Text(
                    text = if (showAudit) "Hide Score Breakdown" else "Inspect Score Breakdown (Conf ${scenario.confirmationScore} / Prep ${scenario.preparationScore})",
                    color = InstitutionalGold,
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(Modifier.size(4.dp))
                Icon(
                    imageVector = if (showAudit) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = InstitutionalGold,
                    modifier = Modifier.size(16.dp)
                )
            }

            AnimatedVisibility(visible = showAudit) {
                Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        OutlinedButton(
                            onClick = { auditPreparationMode = false },
                            border = BorderStroke(1.dp, if (!auditPreparationMode) InstitutionalGold else BorderHairline),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Confirmation (${scenario.confirmationScore})",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (!auditPreparationMode) InstitutionalGold else TextSecondary
                            )
                        }
                        OutlinedButton(
                            onClick = { auditPreparationMode = true },
                            border = BorderStroke(1.dp, if (auditPreparationMode) CyanAccent else BorderHairline),
                            modifier = Modifier.weight(1f)
                        ) {
                            Text(
                                text = "Preparation (${scenario.preparationScore})",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (auditPreparationMode) CyanAccent else TextSecondary
                            )
                        }
                    }
                    val shownScore = if (auditPreparationMode) scenario.preparationBreakdown else scenario.scoreBreakdown
                    ScoreBreakdownCard(
                        score = shownScore,
                        title = if (auditPreparationMode) "Preparation Score (${shownScore.totalScore}/100)"
                        else "Confirmation Score (${shownScore.totalScore}/100 • ${shownScore.tier.label})"
                    )
                }
            }
        }
    }
}

private fun stateColors(state: ProactiveSetupState): Pair<Color, Color> = when (state) {
    ProactiveSetupState.ACTIVE_SIGNAL -> BullishGreen to BullishGreenDim
    ProactiveSetupState.WAITING_FOR_TRIGGER -> CyanAccent to ElevatedSurface
    ProactiveSetupState.SETUP_PREPARED -> InstitutionalGold to InstitutionalGoldDim
    ProactiveSetupState.INVALIDATED -> BearishRed to BearishRedDim
    ProactiveSetupState.EXPIRED -> AmberWarning to HighSurface
    ProactiveSetupState.SCANNING -> TextSecondary to ElevatedSurface
}

@Composable
private fun PriceBox(label: String, value: String, color: Color, modifier: Modifier = Modifier) {
    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 2.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
    }
}

@Composable
private fun ScoreBreakdownCard(score: ScoreBreakdown, title: String) {
    val safe = score.clamped()
    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp), verticalArrangement = Arrangement.spacedBy(7.dp)) {
            Text(
                text = title,
                style = MaterialTheme.typography.labelLarge,
                color = InstitutionalGold
            )
            ScoreBar("Liquidity Event / Context", safe.boundedLiquidityPts, ScoreBreakdown.MAX_LIQUIDITY_PTS)
            ScoreBar("FVG / Order Block Reaction", safe.boundedFvgObPts, ScoreBreakdown.MAX_FVG_OB_PTS)
            ScoreBar("Price Action Confirmation", safe.boundedPriceActionPts, ScoreBreakdown.MAX_PRICE_ACTION_PTS)
            ScoreBar("Micro Market Structure", safe.boundedStructurePts, ScoreBreakdown.MAX_STRUCTURE_PTS)
            ScoreBar("Short-Term Trend Alignment", safe.boundedHtfPts, ScoreBreakdown.MAX_TREND_PTS)
            ScoreBar("Momentum & Volatility", safe.boundedVolatilityPts, ScoreBreakdown.MAX_MOMENTUM_VOL_PTS)
        }
    }
}

@Composable
private fun ScoreBar(label: String, pts: Int, maxPts: Int) {
    Column {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
            Text("$pts / $maxPts", style = MaterialTheme.typography.labelSmall, color = InstitutionalGold)
        }
        Spacer(Modifier.height(3.dp))
        LinearProgressIndicator(
            progress = { (pts.toFloat() / maxPts.toFloat()).coerceIn(0f, 1f) },
            color = if (pts > 0) BullishGreen else BorderHairline,
            trackColor = CharcoalSurface,
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
        )
    }
}

@Composable
private fun TimeframeMatrixCard(tf: TimeframeAnalysis, dec: Int) {
    val biasColor = when (tf.bias) {
        MarketBias.BULLISH -> BullishGreen
        MarketBias.BEARISH -> BearishRed
        MarketBias.NEUTRAL -> AmberWarning
    }
    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(tf.timeframe.label, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = TextPrimary)
                Text(tf.bias.label, style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = biasColor)
            }
            Spacer(Modifier.height(6.dp))
            val rsiTxt = tf.technicals.rsi14?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
            val atrTxt = formatPrice(tf.technicals.atr14, dec)
            Text(
                text = "Sweeps: ${tf.recentSweeps.size} • FVGs: ${tf.fairValueGaps.size} • OBs: ${tf.orderBlocks.size} • RSI: $rsiTxt • ATR: $atrTxt",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            tf.structureBreaks.lastOrNull()?.let { brk ->
                Text(
                    text = "Last Break: ${brk.type.name.replace("_", " ")} @ ${formatPrice(brk.brokenLevel, dec)}",
                    style = MaterialTheme.typography.labelSmall,
                    color = CyanAccent,
                    modifier = Modifier.padding(top = 3.dp)
                )
            }
        }
    }
}
