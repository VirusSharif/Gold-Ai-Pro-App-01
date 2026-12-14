package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.MarketBias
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
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.BullishGreenDim
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.CyanAccent
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.InstitutionalGoldDim
import com.example.ui.theme.ObsidianBg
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
    val developing = result?.developingSetup
    val dec = uiState.selectedSymbol.priceDecimals
    val dtFmt = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US)

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(16.dp)
    ) {
        item {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column {
                    Text(
                        text = "AI Liquidity Signal Engine",
                        style = MaterialTheme.typography.headlineSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "${uiState.selectedSymbol.symbol} • MTF SMC (15M / 5M / 3M / 1M)",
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
                    Text(if (uiState.isAnalyzing) "Scanning..." else "Analyze")
                }
            }
        }

        if (active != null) {
            item {
                val isBuy = active.direction == SignalDirection.BUY
                val accent = when (active.status) {
                    SignalStatus.STOP_LOSS_HIT, SignalStatus.INVALIDATED -> BearishRed
                    SignalStatus.CONDITIONAL, SignalStatus.BREAKEVEN -> InstitutionalGold
                    SignalStatus.AMBIGUOUS, SignalStatus.UNVERIFIED -> AmberWarning
                    else -> if (isBuy) BullishGreen else BearishRed
                }
                Surface(
                    color = CharcoalSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, accent.copy(alpha = 0.6f)),
                    modifier = Modifier.fillMaxWidth()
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
                                text = "${active.scoreBreakdown.totalScore}/100",
                                style = MaterialTheme.typography.titleMedium,
                                fontWeight = FontWeight.Bold,
                                color = InstitutionalGold
                            )
                        }

                        Spacer(Modifier.height(8.dp))
                        Text(
                            text = "${active.setupType} • ID: ${active.id}",
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary
                        )
                        Text(
                            text = "Created: ${dtFmt.format(Date(active.createdAtMs))}" +
                                (active.entryActivatedAtMs?.let { " • Activated: ${dtFmt.format(Date(it))}" } ?: " • Awaiting Entry Activation"),
                            style = MaterialTheme.typography.bodySmall,
                            color = TextSecondary
                        )
                        active.outcomeSourceNote?.takeIf { it.isNotBlank() }?.let { note ->
                            Text(
                                text = "Execution Proof: $note",
                                style = MaterialTheme.typography.labelSmall,
                                color = InstitutionalGold,
                                modifier = Modifier.padding(top = 2.dp)
                            )
                        }

                        Spacer(Modifier.height(12.dp))
                        // Entry / SL / TP1 / TP2 / TP3 Grid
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

                        Spacer(Modifier.height(12.dp))
                        DetailRow("HTF Bias (15M / 5M / 3M)", "${active.htfBias15m.label} / ${active.mtfBias5m.label} / ${active.ltfBias3m.label}")
                        DetailRow("Liquidity Sweep", active.liquiditySweepLabel)
                        DetailRow("Market Structure", active.marketStructureConfirmation)
                        DetailRow("FVG / Order Block", active.fvgOrObInfo)
                        DetailRow("EMA Confluence", active.emaConfirmation)
                        DetailRow("RSI Confluence", active.rsiConfirmation)
                        DetailRow("Fibonacci OTE", active.fibConfluenceInfo)
                        DetailRow("Validity Condition", active.validityConditions)
                        DetailRow("Invalidation Rule", active.invalidationConditions)

                        Spacer(Modifier.height(12.dp))
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                            val isConditional = active.status == SignalStatus.CONDITIONAL
                            Button(
                                onClick = { onLogExecutedTrade(active) },
                                colors = ButtonDefaults.buttonColors(
                                    containerColor = if (isConditional) InstitutionalGold else BullishGreen,
                                    contentColor = ObsidianBg
                                ),
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("log_executed_trade_button")
                            ) {
                                Text(
                                    text = if (isConditional) "Save Conditional Snapshot" else "Log Executed Trade",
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

            item {
                ScoreBreakdownCard(active.scoreBreakdown)
            }
        } else if (developing != null) {
            item {
                Surface(
                    color = CharcoalSurface,
                    shape = RoundedCornerShape(12.dp),
                    border = BorderStroke(1.dp, InstitutionalGold.copy(alpha = 0.45f)),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(14.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Surface(color = InstitutionalGoldDim, shape = RoundedCornerShape(6.dp)) {
                                Text(
                                    text = "NO VALID SETUP — WAIT",
                                    style = MaterialTheme.typography.labelLarge,
                                    color = InstitutionalGold,
                                    modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                                )
                            }
                            Text(
                                text = "Score ${developing.scoreBreakdown.totalScore}/100",
                                style = MaterialTheme.typography.labelLarge,
                                color = TextSecondary
                            )
                        }
                        Spacer(Modifier.height(10.dp))
                        Text(
                            text = developing.reasonNoConfirmedSignal,
                            style = MaterialTheme.typography.titleSmall,
                            color = TextPrimary
                        )
                        Spacer(Modifier.height(8.dp))
                        DetailRow("HTF Bias (15M / 5M / 3M)", "${developing.htfBias15m.label} / ${developing.mtfBias5m.label} / ${developing.ltfBias3m.label}")
                        DetailRow("Nearest Liquidity Pool", developing.nearestLiquidityTarget)
                        DetailRow("Entry Trigger", developing.entryTriggerDescription)

                        Spacer(Modifier.height(8.dp))
                        Text("Required Confirmation Steps:", style = MaterialTheme.typography.labelMedium, color = InstitutionalGold)
                        developing.requiredConditions.forEach { cond ->
                            Text("• $cond", style = MaterialTheme.typography.bodySmall, color = TextSecondary, modifier = Modifier.padding(top = 2.dp))
                        }
                    }
                }
            }
            item {
                ScoreBreakdownCard(developing.scoreBreakdown)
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
                            text = "Press Analyze to evaluate 15M, 5M, 3M, and 1M liquidity sweeps & structure.",
                            style = MaterialTheme.typography.bodyMedium,
                            color = TextSecondary
                        )
                    }
                }
            }
        }

        // Multi-Timeframe Context Matrix
        if (result != null) {
            item {
                Text(
                    text = "Multi-Timeframe Context Matrix",
                    style = MaterialTheme.typography.titleMedium,
                    color = TextPrimary
                )
            }
            val list = listOfNotNull(result.m15Analysis, result.m5Analysis, result.m3Analysis, result.m1Analysis)
            items(list.size) { idx ->
                TimeframeMatrixCard(list[idx], dec)
            }
        }
    }
}

@Composable
private fun PriceBox(label: String, value: String, color: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Spacer(Modifier.height(2.dp))
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

@Composable
private fun DetailRow(label: String, value: String) {
    Column(modifier = Modifier.padding(vertical = 3.dp)) {
        Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.bodySmall, color = TextPrimary)
    }
}

@Composable
private fun ScoreBreakdownCard(score: ScoreBreakdown) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Text(
                text = "Confluence Scoring Model (${score.totalScore}/100)",
                style = MaterialTheme.typography.titleSmall,
                color = InstitutionalGold
            )
            ScoreBar("Liquidity Sweep", score.liquiditySweepPts, 30)
            ScoreBar("Market Structure (CHoCH / MSS / BOS)", score.marketStructurePts, 20)
            ScoreBar("Displacement & FVG", score.displacementFvgPts, 15)
            ScoreBar("Order Block", score.orderBlockPts, 10)
            ScoreBar("HTF Alignment (15M / 5M)", score.htfAlignmentPts, 10)
            ScoreBar("EMA Alignment", score.emaConfirmationPts, 5)
            ScoreBar("RSI / Divergence", score.rsiConfirmationPts, 5)
            ScoreBar("Fibonacci OTE (0.500–0.786)", score.fibConfluencePts, 5)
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
            trackColor = ElevatedSurface,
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
