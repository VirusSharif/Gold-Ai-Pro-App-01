package com.example.ui.screens

import androidx.compose.animation.AnimatedVisibility
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Analytics
import androidx.compose.material.icons.filled.ExpandLess
import androidx.compose.material.icons.filled.ExpandMore
import androidx.compose.material.icons.filled.History
import androidx.compose.material.icons.filled.TrendingDown
import androidx.compose.material.icons.filled.TrendingFlat
import androidx.compose.material.icons.filled.TrendingUp
import androidx.compose.material.icons.filled.Warning
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Icon
import androidx.compose.material3.LinearProgressIndicator
import androidx.compose.material3.MaterialTheme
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
import com.example.domain.engine.WalkForwardForecastReport
import com.example.domain.model.ConfidenceLevel
import com.example.domain.model.ForecastRecordStatus
import com.example.domain.model.ForecastValidationSummary
import com.example.domain.model.MarketBias
import com.example.domain.model.MarketForecast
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
fun PredictionDashboardCard(
    forecast: MarketForecast,
    forecastHistory: List<MarketForecast>,
    livePrice: Double?,
    dec: Int,
    dtFmt: SimpleDateFormat,
    modifier: Modifier = Modifier
) {
    var showQuantitativeDetails by remember(forecast.symbol) { mutableStateOf(false) }
    var showAlternativeTargets by remember(forecast.symbol) { mutableStateOf(false) }
    var showRevisionHistory by remember(forecast.symbol) { mutableStateOf(false) }

    val dirColor = when (forecast.predictedDirection) {
        MarketBias.BULLISH -> BullishGreen
        MarketBias.BEARISH -> BearishRed
        MarketBias.NEUTRAL -> AmberWarning
    }
    val dirBg = when (forecast.predictedDirection) {
        MarketBias.BULLISH -> BullishGreenDim
        MarketBias.BEARISH -> BearishRedDim
        MarketBias.NEUTRAL -> HighSurface
    }
    val dirIcon = when (forecast.predictedDirection) {
        MarketBias.BULLISH -> Icons.Default.TrendingUp
        MarketBias.BEARISH -> Icons.Default.TrendingDown
        MarketBias.NEUTRAL -> Icons.Default.TrendingFlat
    }
    val (confColor, confBg) = when (forecast.confidenceLevel) {
        ConfidenceLevel.HIGH -> BullishGreen to BullishGreenDim
        ConfidenceLevel.MODERATE -> CyanAccent to ElevatedSurface
        ConfidenceLevel.LOW -> AmberWarning to HighSurface
        ConfidenceLevel.INSUFFICIENT_EVIDENCE -> TextSecondary to ElevatedSurface
    }

    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, InstitutionalGold.copy(alpha = 0.55f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("prediction_dashboard_card")
    ) {
        Column(
            modifier = Modifier.padding(14.dp),
            verticalArrangement = Arrangement.spacedBy(10.dp)
        ) {
            // Section Identity Banner (Distinct from confirmed TradeSignal)
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(6.dp),
                    modifier = Modifier.weight(1f)
                ) {
                    Icon(
                        imageVector = Icons.Default.Analytics,
                        contentDescription = "Prediction Engine",
                        tint = InstitutionalGold,
                        modifier = Modifier.size(18.dp)
                    )
                    Column {
                        Text(
                            text = "AI Market Direction & Target Forecast",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = InstitutionalGold
                        )
                        Text(
                            text = "Rev #${forecast.revisionNumber} • ${forecast.executionTimeframe.label} • ${forecast.status.label}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
                Surface(color = confBg, shape = RoundedCornerShape(6.dp)) {
                    Text(
                        text = forecast.confidenceLevel.label,
                        style = MaterialTheme.typography.labelSmall,
                        fontWeight = FontWeight.Bold,
                        color = confColor,
                        modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                    )
                }
            }

            // Direction + Behavior + Live/Snapshot Price
            Surface(
                color = ElevatedSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, dirColor.copy(alpha = 0.45f)),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(
                    modifier = Modifier.padding(12.dp),
                    verticalArrangement = Arrangement.spacedBy(6.dp)
                ) {
                    Row(
                        verticalAlignment = Alignment.CenterVertically,
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        Surface(color = dirBg, shape = RoundedCornerShape(6.dp)) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp),
                                modifier = Modifier.padding(horizontal = 8.dp, vertical = 4.dp)
                            ) {
                                Icon(dirIcon, contentDescription = null, tint = dirColor, modifier = Modifier.size(16.dp))
                                Text(
                                    text = "EXPECTED: ${forecast.predictedDirection.label}",
                                    style = MaterialTheme.typography.labelLarge,
                                    fontWeight = FontWeight.Bold,
                                    color = dirColor
                                )
                            }
                        }
                        val shownPrice = livePrice ?: forecast.currentPrice
                        Text(
                            text = "${forecast.symbol} ${formatPrice(shownPrice, dec)}",
                            style = MaterialTheme.typography.titleSmall,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                    }
                    Text(
                        text = forecast.predictedBehavior.label,
                        style = MaterialTheme.typography.titleSmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Regime: ${forecast.mathMetrics.marketRegime.label} • ${forecast.confidenceReason}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    forecast.revisionReason?.let { reason ->
                        Text(
                            text = "Last Revision Trigger: $reason",
                            style = MaterialTheme.typography.labelSmall,
                            color = CyanAccent
                        )
                    }
                }
            }

            // Expected Movement Distance + Time Horizon + Primary Liquidity Target
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                ForecastMetricTile(
                    label = "EXPECTED MOVE",
                    value = if (forecast.expectedMovePoints > 0.0) {
                        "${formatPrice(forecast.expectedMovePoints, dec)} pts"
                    } else "--",
                    subValue = if (forecast.expectedMovePoints > 0.0) {
                        "${formatPrice(forecast.expectedMoveMinPoints, dec)}–${formatPrice(forecast.expectedMoveMaxPoints, dec)} (${fmt1(forecast.expectedMoveAtr)}x ATR)"
                    } else "Warming",
                    valueColor = dirColor,
                    modifier = Modifier.weight(1f)
                )
                ForecastMetricTile(
                    label = "TIME HORIZON",
                    value = forecast.expectedTimeHorizonLabel,
                    subValue = "${forecast.mathMetrics.historicalSimilaritySamples} hist. matches",
                    valueColor = CyanAccent,
                    modifier = Modifier.weight(1f)
                )
            }

            // Probability Distribution Bars (Bullish / Bearish / Reversal)
            Surface(
                color = ElevatedSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text(
                        text = "Probabilistic Path Calibration",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = InstitutionalGold
                    )
                    ForecastProbBar("Bullish Continuation", forecast.bullishContinuationProb, BullishGreen)
                    ForecastProbBar("Bearish Continuation", forecast.bearishContinuationProb, BearishRed)
                    ForecastProbBar("Reversal / Counter-Reaction Risk", forecast.reversalProb, AmberWarning)
                    Spacer(Modifier.height(2.dp))
                    Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                        SmallProbPill("TP1", forecast.tp1Prob, BullishGreen, Modifier.weight(1f))
                        SmallProbPill("TP2", forecast.tp2Prob, BullishGreen, Modifier.weight(1f))
                        SmallProbPill("TP3", forecast.tp3Prob, CyanAccent, Modifier.weight(1f))
                        SmallProbPill("SL<TP", forecast.slBeforeTpProb, BearishRed, Modifier.weight(1f))
                    }
                }
            }

            // Liquidity Target Ladder & Planned Scenario Levels (Clearly distinct from confirmed signal)
            forecast.mostProbableTarget?.let { primary ->
                Surface(
                    color = ElevatedSurface,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        Row(
                            horizontalArrangement = Arrangement.SpaceBetween,
                            verticalAlignment = Alignment.CenterVertically,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Text(
                                text = "Most Probable Target",
                                style = MaterialTheme.typography.labelMedium,
                                fontWeight = FontWeight.Bold,
                                color = InstitutionalGold
                            )
                            Text(
                                text = "${fmt0(primary.reachProbability * 100)}% reach prob",
                                style = MaterialTheme.typography.labelSmall,
                                fontWeight = FontWeight.Bold,
                                color = BullishGreen
                            )
                        }
                        Text(
                            text = "${primary.label} (${if (primary.isExternal) "Major External" else "Internal"} • ${formatPrice(primary.distancePoints, dec)} pts / ${fmt2(primary.distanceAtr)}x ATR)",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.SemiBold,
                            color = TextPrimary
                        )

                        if (forecast.plannedEntry != null && forecast.plannedStopLoss != null && forecast.target1 != null) {
                            Spacer(Modifier.height(2.dp))
                            Text(
                                text = "Forecast Execution Blueprint (Pre-Signal Plan)",
                                style = MaterialTheme.typography.labelSmall,
                                color = CyanAccent
                            )
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                ForecastMetricTile("PLAN ENTRY", formatPrice(forecast.plannedEntry, dec), null, InstitutionalGold, Modifier.weight(1f))
                                ForecastMetricTile(
                                    "PLAN SL",
                                    formatPrice(forecast.plannedStopLoss, dec),
                                    forecast.structuralInvalidationLevel?.let { "Inv ${formatPrice(it, dec)}" },
                                    BearishRed,
                                    Modifier.weight(1f)
                                )
                            }
                            Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                                ForecastMetricTile(
                                    "TP1 (${forecast.riskRewardTp1?.let { fmt1(it) } ?: "--"}R)",
                                    formatPrice(forecast.target1, dec),
                                    "${fmt0(forecast.tp1Prob * 100)}%",
                                    BullishGreen,
                                    Modifier.weight(1f)
                                )
                                ForecastMetricTile(
                                    "TP2 (${forecast.riskRewardTp2?.let { fmt1(it) } ?: "--"}R)",
                                    forecast.target2?.let { formatPrice(it, dec) } ?: "--",
                                    if (forecast.target2 != null) "${fmt0(forecast.tp2Prob * 100)}%" else null,
                                    BullishGreen,
                                    Modifier.weight(1f)
                                )
                                ForecastMetricTile(
                                    "TP3 (${forecast.riskRewardTp3?.let { fmt1(it) } ?: "--"}R)",
                                    forecast.target3?.let { formatPrice(it, dec) } ?: "--",
                                    if (forecast.target3 != null) "${fmt0(forecast.tp3Prob * 100)}%" else null,
                                    CyanAccent,
                                    Modifier.weight(1f)
                                )
                            }
                        }
                    }
                }
            }

            // Potential Reversal Zone & Live Exhaustion Warning
            forecast.reversalZone?.let { rz ->
                val rzBorder = if (rz.isDevelopingReversal) AmberWarning else BorderHairline
                val rzBg = if (rz.isDevelopingReversal) HighSurface else ElevatedSurface
                Surface(
                    color = rzBg,
                    shape = RoundedCornerShape(10.dp),
                    border = BorderStroke(1.dp, rzBorder),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Row(
                            verticalAlignment = Alignment.CenterVertically,
                            horizontalArrangement = Arrangement.SpaceBetween,
                            modifier = Modifier.fillMaxWidth()
                        ) {
                            Row(
                                verticalAlignment = Alignment.CenterVertically,
                                horizontalArrangement = Arrangement.spacedBy(5.dp)
                            ) {
                                if (rz.isDevelopingReversal) {
                                    Icon(Icons.Default.Warning, contentDescription = "Reversal Warning", tint = AmberWarning, modifier = Modifier.size(16.dp))
                                }
                                Text(
                                    text = "Potential Reversal Zone (${rz.opposingDirection.label})",
                                    style = MaterialTheme.typography.labelMedium,
                                    fontWeight = FontWeight.Bold,
                                    color = if (rz.isDevelopingReversal) AmberWarning else InstitutionalGold
                                )
                            }
                            Text(
                                text = "Strength ${rz.strengthScore}/100",
                                style = MaterialTheme.typography.labelSmall,
                                color = if (rz.isDevelopingReversal) AmberWarning else TextSecondary
                            )
                        }
                        Text(
                            text = "${formatPrice(rz.zoneLow, dec)} – ${formatPrice(rz.zoneHigh, dec)} (Center ${formatPrice(rz.centerPrice, dec)})",
                            style = MaterialTheme.typography.bodySmall,
                            fontWeight = FontWeight.Bold,
                            color = TextPrimary
                        )
                        Text(
                            text = rz.developingNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = if (rz.isDevelopingReversal) AmberWarning else TextSecondary
                        )
                        if (rz.drivers.isNotEmpty()) {
                            Text(
                                text = "Confluence: ${rz.drivers.joinToString(" • ")}",
                                style = MaterialTheme.typography.labelSmall,
                                color = TextSecondary
                            )
                        }
                    }
                }
            }

            // Multi-Timeframe Context Notes & Explanation
            Surface(
                color = ElevatedSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                    Text(
                        text = "Multi-Timeframe Interaction & Analysis",
                        style = MaterialTheme.typography.labelMedium,
                        fontWeight = FontWeight.Bold,
                        color = InstitutionalGold
                    )
                    forecast.multiTimeframeNotes.forEach { note ->
                        Text(note, style = MaterialTheme.typography.labelSmall, color = CyanAccent)
                    }
                    Spacer(Modifier.height(2.dp))
                    Text(
                        text = forecast.detailedExplanation,
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                    Text(
                        text = "Invalidation: ${forecast.invalidationCondition}",
                        style = MaterialTheme.typography.labelSmall,
                        color = BearishRed
                    )
                }
            }

            // Alternative Ranked Liquidity Targets (Collapsible)
            if (forecast.alternativeTargets.isNotEmpty()) {
                TextButton(
                    onClick = { showAlternativeTargets = !showAlternativeTargets },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("toggle_alt_liquidity_targets")
                ) {
                    Text(
                        text = if (showAlternativeTargets) "Hide Ranked Liquidity Targets" else "View Ranked Liquidity Targets (${forecast.alternativeTargets.size})",
                        color = InstitutionalGold,
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(Modifier.size(4.dp))
                    Icon(
                        imageVector = if (showAlternativeTargets) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = InstitutionalGold,
                        modifier = Modifier.size(16.dp)
                    )
                }
                AnimatedVisibility(visible = showAlternativeTargets) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        forecast.alternativeTargets.forEach { tgt ->
                            Surface(
                                color = ElevatedSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, BorderHairline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Row(
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    verticalAlignment = Alignment.CenterVertically,
                                    modifier = Modifier.padding(horizontal = 10.dp, vertical = 7.dp)
                                ) {
                                    Column(modifier = Modifier.weight(1f)) {
                                        Text(
                                            text = "#${tgt.tierRank} ${tgt.label}",
                                            style = MaterialTheme.typography.bodySmall,
                                            fontWeight = FontWeight.SemiBold,
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = "${if (tgt.isExternal) "External" else "Internal"} • ${formatPrice(tgt.distancePoints, dec)} pts (${fmt2(tgt.distanceAtr)}x ATR)",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = TextSecondary
                                        )
                                    }
                                    Text(
                                        text = "${fmt0(tgt.reachProbability * 100)}%",
                                        style = MaterialTheme.typography.labelMedium,
                                        fontWeight = FontWeight.Bold,
                                        color = BullishGreen
                                    )
                                }
                            }
                        }
                    }
                }
            }

            // Mathematical & Statistical Metrics (Collapsible)
            TextButton(
                onClick = { showQuantitativeDetails = !showQuantitativeDetails },
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("toggle_forecast_math_metrics")
            ) {
                Text(
                    text = if (showQuantitativeDetails) "Hide Quantitative Metrics" else "Inspect Mathematical & Similarity Model",
                    color = CyanAccent,
                    style = MaterialTheme.typography.labelMedium
                )
                Spacer(Modifier.size(4.dp))
                Icon(
                    imageVector = if (showQuantitativeDetails) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                    contentDescription = null,
                    tint = CyanAccent,
                    modifier = Modifier.size(16.dp)
                )
            }
            AnimatedVisibility(visible = showQuantitativeDetails) {
                val m = forecast.mathMetrics
                Surface(
                    color = ElevatedSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text("ATR (1M / 5M / 15M): ${formatPrice(m.atr1m, dec)} / ${formatPrice(m.atr5m, dec)} / ${formatPrice(m.atr15m, dec)}", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                        Text("Volatility-Adj Move: ${formatPrice(m.volatilityAdjustedExpectedMovePoints, dec)} pts", style = MaterialTheme.typography.labelSmall, color = TextPrimary)
                        Text("Momentum Velocity: ${fmt2(m.velocityPerBar)} ATR/bar • Accel: ${fmt2(m.accelerationPerBar)}", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text("Regression R²: ${fmt2(m.regressionR2)} • Slope: ${fmt2(m.regressionSlopeAtr)} ATR/bar • Trend: ${fmt0(m.trendStrengthScore)}/100", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text("Return Dist (μ/σ/skew): ${fmt4(m.returnDistributionMean)} / ${fmt4(m.returnDistributionStdDev)} / ${fmt2(m.returnSkewness)}", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
                        Text("Historical Pattern Matches: ${m.historicalSimilaritySamples} (${fmt0(m.historicalMatchedDirectionRate * 100)}% dir • ${fmt0(m.historicalMatchedTargetHitRate * 100)}% target)", style = MaterialTheme.typography.labelSmall, color = InstitutionalGold)
                        Text("Expected Value (net of spread/slip): ${if (m.expectedValueR >= 0) "+" else ""}${fmt2(m.expectedValueR)}R", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = if (m.expectedValueR >= 0) BullishGreen else BearishRed)
                    }
                }
            }

            // Immutable Forecast Revision History (Collapsible)
            if (forecastHistory.size > 1) {
                TextButton(
                    onClick = { showRevisionHistory = !showRevisionHistory },
                    modifier = Modifier
                        .fillMaxWidth()
                        .testTag("toggle_forecast_revision_history")
                ) {
                    Icon(Icons.Default.History, contentDescription = null, tint = TextSecondary, modifier = Modifier.size(16.dp))
                    Spacer(Modifier.size(4.dp))
                    Text(
                        text = if (showRevisionHistory) "Hide Forecast Revision Log" else "Forecast Revision Log (${forecastHistory.size} immutable records)",
                        color = TextSecondary,
                        style = MaterialTheme.typography.labelMedium
                    )
                    Spacer(Modifier.size(4.dp))
                    Icon(
                        imageVector = if (showRevisionHistory) Icons.Default.ExpandLess else Icons.Default.ExpandMore,
                        contentDescription = null,
                        tint = TextSecondary,
                        modifier = Modifier.size(16.dp)
                    )
                }
                AnimatedVisibility(visible = showRevisionHistory) {
                    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                        forecastHistory.take(12).forEach { rec ->
                            val statusColor = when (rec.status) {
                                ForecastRecordStatus.TARGET_1_REACHED,
                                ForecastRecordStatus.TARGET_2_REACHED,
                                ForecastRecordStatus.TARGET_3_REACHED -> BullishGreen
                                ForecastRecordStatus.INVALIDATED -> BearishRed
                                ForecastRecordStatus.ACTIVE -> CyanAccent
                                ForecastRecordStatus.REVISED,
                                ForecastRecordStatus.EXPIRED -> TextSecondary
                            }
                            Surface(
                                color = ElevatedSurface,
                                shape = RoundedCornerShape(8.dp),
                                border = BorderStroke(1.dp, BorderHairline),
                                modifier = Modifier.fillMaxWidth()
                            ) {
                                Column(modifier = Modifier.padding(8.dp), verticalArrangement = Arrangement.spacedBy(2.dp)) {
                                    Row(
                                        horizontalArrangement = Arrangement.SpaceBetween,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        Text(
                                            text = "Rev #${rec.revisionNumber} • ${rec.predictedDirection.label} @ ${formatPrice(rec.currentPrice, dec)}",
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = TextPrimary
                                        )
                                        Text(
                                            text = rec.status.label,
                                            style = MaterialTheme.typography.labelSmall,
                                            fontWeight = FontWeight.Bold,
                                            color = statusColor
                                        )
                                    }
                                    Text(
                                        text = "${dtFmt.format(Date(rec.createdAtMs))} • Move ${formatPrice(rec.expectedMovePoints, dec)} pts" +
                                            (rec.target1?.let { " • TP1 ${formatPrice(it, dec)} (${fmt0(rec.tp1Prob * 100)}%)" } ?: ""),
                                        style = MaterialTheme.typography.labelSmall,
                                        color = TextSecondary
                                    )
                                    rec.revisionReason?.let { r ->
                                        Text(
                                            text = "Trigger: $r",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = InstitutionalGold
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
fun ForecastValidationSection(
    symbol: String,
    report: WalkForwardForecastReport?,
    isRunning: Boolean,
    onRunValidation: () -> Unit,
    modifier: Modifier = Modifier
) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(12.dp),
        border = BorderStroke(1.dp, InstitutionalGold.copy(alpha = 0.5f)),
        modifier = modifier
            .fillMaxWidth()
            .testTag("forecast_validation_card")
    ) {
        Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.SpaceBetween,
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.weight(1f).padding(end = 8.dp)) {
                    Text(
                        text = "Prediction Model Validation ($symbol)",
                        style = MaterialTheme.typography.titleSmall,
                        fontWeight = FontWeight.Bold,
                        color = InstitutionalGold
                    )
                    Text(
                        text = "Zero-lookahead chronological walk-forward audit across regimes & timeframes",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                }
                Button(
                    onClick = onRunValidation,
                    enabled = !isRunning,
                    colors = ButtonDefaults.buttonColors(containerColor = InstitutionalGold, contentColor = ObsidianBg),
                    modifier = Modifier.testTag("run_forecast_validation_button")
                ) {
                    Text(if (isRunning) "Testing..." else "Run Test")
                }
            }

            if (report == null) {
                Text(
                    text = "Run an out-of-sample backtest on live loaded $symbol 1M bars to measure real directional accuracy, TP1/TP2/TP3 hit rates, SL-before-TP rate, forecast distance error, time to target, and probability calibration.",
                    style = MaterialTheme.typography.bodySmall,
                    color = TextSecondary
                )
            } else {
                ValidationSummaryBlock("Out-of-Sample Validation", report.outOfSample)
                ValidationSummaryBlock("In-Sample Baseline", report.inSample)
            }
        }
    }
}

@Composable
private fun ValidationSummaryBlock(
    title: String,
    summary: ForecastValidationSummary
) {
    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = Modifier.fillMaxWidth()
    ) {
        Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
            Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
                Text(title, style = MaterialTheme.typography.labelLarge, color = CyanAccent)
                Text("${summary.forecastsEvaluated} forecasts", style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            }
            if (summary.forecastsEvaluated == 0) {
                Text("Insufficient candle depth for this split.", style = MaterialTheme.typography.bodySmall, color = TextMuted)
            } else {
                Row(horizontalArrangement = Arrangement.spacedBy(6.dp), modifier = Modifier.fillMaxWidth()) {
                    ForecastMetricTile("DIR ACC", "${fmt1(summary.directionalAccuracyPercent)}%", null, BullishGreen, Modifier.weight(1f))
                    ForecastMetricTile("TP1 / SL<TP", "${fmt0(summary.tp1HitRatePercent)}% / ${fmt0(summary.slBeforeTpRatePercent)}%", null, InstitutionalGold, Modifier.weight(1f))
                    ForecastMetricTile("AVG TIME", "${fmt1(summary.avgTimeToTargetMinutes)}m", null, CyanAccent, Modifier.weight(1f))
                }
                Text(
                    text = "TP2: ${fmt1(summary.tp2HitRatePercent)}% • TP3: ${fmt1(summary.tp3HitRatePercent)}% • Pred TP1 Prob: ${fmt1(summary.predictedTp1ProbAvgPercent)}% vs Empirical ${fmt1(summary.empiricalTp1HitRatePercent)}% (Brier ${fmt3(summary.brierCalibrationError)})",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextPrimary
                )
                Text(
                    text = "Mean Forecast Error: ${fmt2(summary.meanForecastErrorPoints)} pts • Mean Target Dist Error: ${fmt2(summary.meanTargetDistanceErrorPoints)} pts • Avg Pred/Realized Move: ${fmt2(summary.meanPredictedMovePoints)} / ${fmt2(summary.meanRealizedMovePoints)} pts",
                    style = MaterialTheme.typography.labelSmall,
                    color = TextSecondary
                )
                if (summary.timeframeBreakdowns.isNotEmpty()) {
                    Text("By Timeframe:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = InstitutionalGold)
                    summary.timeframeBreakdowns.forEach { tf ->
                        Text(
                            text = "${tf.timeframe.label}: ${tf.forecastsEvaluated} fcsts • Dir ${fmt0(tf.directionalAccuracyPercent)}% • TP1 ${fmt0(tf.tp1HitRatePercent)}% • SL ${fmt0(tf.slBeforeTpRatePercent)}% • Err ${fmt2(tf.meanTargetDistanceErrorPoints)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
                if (summary.regimeBreakdowns.isNotEmpty()) {
                    Text("By Market Regime:", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = InstitutionalGold)
                    summary.regimeBreakdowns.forEach { rg ->
                        Text(
                            text = "${rg.regime.label}: ${rg.forecastsEvaluated} • Dir ${fmt0(rg.directionalAccuracyPercent)}% • TP1 ${fmt0(rg.tp1HitRatePercent)}% • Err ${fmt2(rg.meanForecastErrorPoints)}",
                            style = MaterialTheme.typography.labelSmall,
                            color = TextSecondary
                        )
                    }
                }
            }
        }
    }
}

@Composable
private fun ForecastMetricTile(
    label: String,
    value: String,
    subValue: String?,
    valueColor: Color,
    modifier: Modifier = Modifier
) {
    Surface(
        color = ElevatedSurface,
        shape = RoundedCornerShape(8.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(8.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            Spacer(Modifier.height(2.dp))
            Text(value, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = valueColor, maxLines = 1, overflow = TextOverflow.Ellipsis)
            if (subValue != null) {
                Text(subValue, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
private fun ForecastProbBar(label: String, prob: Double, color: Color) {
    val pct = (prob * 100.0).coerceIn(0.0, 100.0)
    Column(verticalArrangement = Arrangement.spacedBy(2.dp)) {
        Row(horizontalArrangement = Arrangement.SpaceBetween, modifier = Modifier.fillMaxWidth()) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextPrimary)
            Text("${fmt0(pct)}%", style = MaterialTheme.typography.labelSmall, fontWeight = FontWeight.Bold, color = color)
        }
        LinearProgressIndicator(
            progress = { prob.toFloat().coerceIn(0f, 1f) },
            color = color,
            trackColor = CharcoalSurface,
            modifier = Modifier
                .fillMaxWidth()
                .height(5.dp)
        )
    }
}

@Composable
private fun SmallProbPill(label: String, prob: Double, color: Color, modifier: Modifier = Modifier) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(6.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier
    ) {
        Column(
            horizontalAlignment = Alignment.CenterHorizontally,
            modifier = Modifier.padding(horizontal = 4.dp, vertical = 5.dp)
        ) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary, maxLines = 1)
            Text("${fmt0(prob * 100)}%", style = MaterialTheme.typography.labelMedium, fontWeight = FontWeight.Bold, color = color)
        }
    }
}

private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
private fun fmt1(v: Double): String = String.format(Locale.US, "%.1f", v)
private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun fmt3(v: Double): String = String.format(Locale.US, "%.3f", v)
private fun fmt4(v: Double): String = String.format(Locale.US, "%.4f", v)
