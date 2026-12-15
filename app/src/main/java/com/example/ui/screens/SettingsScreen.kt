package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Slider
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableDoubleStateOf
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.data.local.TerminalSettings
import com.example.domain.model.EntryTriggerMethod
import com.example.domain.model.HistoricalDiagnostics
import com.example.domain.model.MarketFeedMeta
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone

@Composable
fun SettingsScreen(
    settings: TerminalSettings,
    currentFeedMeta: MarketFeedMeta,
    diagnostics: HistoricalDiagnostics,
    onSaveTwelveDataKey: (String) -> Unit,
    onSaveStrategyParams: (Double, Double) -> Unit,
    onSaveOverlayToggles: (Boolean, Boolean, Boolean) -> Unit,
    modifier: Modifier = Modifier,
    onSaveScalpingLimits: (Int, Double) -> Unit = { _, _ -> },
    onSavePaperTradingSettings: (Int, Int, Int, Double, Double, Boolean) -> Unit = { _, _, _, _, _, _ -> },
    onSaveConditionalTriggerMethod: (EntryTriggerMethod) -> Unit = {}
) {
    var apiKey by remember(settings.twelveDataApiKey) { mutableStateOf(settings.twelveDataApiKey) }
    var minRr by remember(settings.minRiskReward) { mutableDoubleStateOf(settings.minRiskReward) }
    var atrBuffer by remember(settings.atrStopBufferMultiplier) { mutableDoubleStateOf(settings.atrStopBufferMultiplier) }
    var minScore by remember(settings.minScoreThreshold) { mutableIntStateOf(settings.minScoreThreshold) }
    var maxSlAtr by remember(settings.maxSlAtrMultiple) { mutableDoubleStateOf(settings.maxSlAtrMultiple) }
    var tp1Pct by remember(settings.paperTp1AllocationPct) { mutableIntStateOf(settings.paperTp1AllocationPct) }
    var tp2Pct by remember(settings.paperTp2AllocationPct) { mutableIntStateOf(settings.paperTp2AllocationPct) }
    val tp3Pct = (100 - tp1Pct - tp2Pct).coerceIn(0, 100)
    var riskPct by remember(settings.paperRiskPerTradePct) { mutableDoubleStateOf(settings.paperRiskPerTradePct) }
    var keySavedBanner by remember { mutableStateOf(false) }

    val utcFmt = remember {
        SimpleDateFormat("yyyy-MM-dd HH:mm:ss 'UTC'", Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(12.dp),
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(14.dp)
    ) {
        item {
            Text("Terminal Settings", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
            Text(
                text = "100% local storage • No login, no Firebase, no paid subscriptions.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        // Historical Data Diagnostics Card
        item {
            Surface(
                color = CharcoalSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier
                    .fillMaxWidth()
                    .testTag("historical_diagnostics_card")
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(5.dp)) {
                    Text("Historical Data Diagnostics", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                    val symTf = if (diagnostics.symbol.isNotBlank()) "${diagnostics.symbol} • ${diagnostics.timeframeCode}" else "--"
                    val src = if (diagnostics.sourceName.isNotBlank()) {
                        "${diagnostics.sourceName}${if (diagnostics.instrumentCode.isNotBlank()) " [${diagnostics.instrumentCode}]" else ""}"
                    } else currentFeedMeta.sourceName
                    val latestStr = if (diagnostics.latestCandleMs > 0L) utcFmt.format(Date(diagnostics.latestCandleMs)) else "--"
                    val earliestStr = if (diagnostics.earliestCandleMs > 0L) utcFmt.format(Date(diagnostics.earliestCandleMs)) else "--"
                    DiagnosticRow("Symbol / Timeframe", symTf)
                    DiagnosticRow("Provider / Instrument", src)
                    DiagnosticRow("Historical Bars Loaded", "${diagnostics.validCount} valid (${diagnostics.rawCount} raw)")
                    DiagnosticRow("Validation Filtered", "${diagnostics.rejectedInvalidOhlc} invalid OHLC • ${diagnostics.removedDuplicates} duplicates")
                    DiagnosticRow("Earliest Candle", earliestStr)
                    DiagnosticRow("Latest Candle", latestStr)
                    DiagnosticRow("Update Mode", diagnostics.updateMode.ifBlank { currentFeedMeta.freshness.label })
                    if (!diagnostics.diagnosticError.isNullOrBlank()) {
                        Text(
                            text = "Diagnostic Error: ${diagnostics.diagnosticError}",
                            style = MaterialTheme.typography.bodySmall,
                            color = BearishRed
                        )
                    }
                }
            }
        }

        // Market Data Provider Transparency & Optional Free Key
        item {
            Surface(
                color = CharcoalSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Market Data Providers", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                    val instLabel = if (currentFeedMeta.instrumentCode.isNotBlank()) " [${currentFeedMeta.instrumentCode}]" else ""
                    Text(
                        text = "Active Feed: ${currentFeedMeta.sourceName}$instLabel (${currentFeedMeta.freshness.label})",
                        style = MaterialTheme.typography.labelMedium,
                        color = BullishGreen
                    )
                    if (!currentFeedMeta.statusNote.isNullOrBlank()) {
                        Text(
                            text = currentFeedMeta.statusNote,
                            style = MaterialTheme.typography.bodySmall,
                            color = InstitutionalGold
                        )
                    }
                    Text(
                        text = "• Crypto (BTCUSDT, ETHUSDT, BNBUSDT, SOLUSDT, XRPUSDT): Single-exchange Binance Vision / Binance Global / Bybit / OKX Spot historical OHLC (300–1000 bars) + live WebSocket.\n" +
                            "• Spot Metals (XAUUSD, XAGUSD): Uses genuine Biquote Spot (300–500 historical OHLC bars + live Bid/Ask) and Yahoo Spot Cross (`XAUUSD=X` / `XAGUSD=X`) by default; single-candle snapshots and COMEX futures (`GC=F`/`SI=F`) are strictly blocked.\n" +
                            "• Forex (EURUSD, GBPUSD, USDJPY, AUDUSD, USDCAD): Uses Biquote FX Spot / Yahoo Spot FX cross by default, or Twelve Data Spot when optional API key is configured.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    OutlinedTextField(
                        value = apiKey,
                        onValueChange = {
                            apiKey = it
                            keySavedBanner = false
                        },
                        label = { Text("Optional Twelve Data Free API Key") },
                        singleLine = true,
                        modifier = Modifier
                            .fillMaxWidth()
                            .testTag("twelve_data_key_input")
                    )
                    Button(
                        onClick = {
                            onSaveTwelveDataKey(apiKey)
                            keySavedBanner = true
                        },
                        colors = ButtonDefaults.buttonColors(containerColor = InstitutionalGold, contentColor = ObsidianBg),
                        modifier = Modifier.testTag("save_api_key_button")
                    ) {
                        Text("Save Provider Key", fontWeight = FontWeight.Bold)
                    }
                    if (keySavedBanner) {
                        Text("Provider key saved locally.", style = MaterialTheme.typography.bodySmall, color = BullishGreen)
                    }
                }
            }
        }
        // SMC Signal Risk Parameters
        item {
            Surface(
                color = CharcoalSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Micro-Liquidity Scalping Risk Parameters", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                    Text("Minimum TP1 Risk-to-Reward: 1:${String.format(Locale.US, "%.2f", minRr)}", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    Slider(
                        value = minRr.toFloat(),
                        onValueChange = { minRr = it.toDouble() },
                        onValueChangeFinished = { onSaveStrategyParams(minRr, atrBuffer) },
                        valueRange = 1.0f..4.0f
                    )
                    Text("ATR Stop Loss Buffer: ${String.format(Locale.US, "%.2f", atrBuffer)}x Execution ATR", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    Slider(
                        value = atrBuffer.toFloat(),
                        onValueChange = { atrBuffer = it.toDouble() },
                        onValueChangeFinished = { onSaveStrategyParams(minRr, atrBuffer) },
                        valueRange = 0.05f..0.5f
                    )
                    Text("Maximum Stop Loss Cap: ${String.format(Locale.US, "%.2f", maxSlAtr)}x ATR(14)", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    Slider(
                        value = maxSlAtr.toFloat(),
                        onValueChange = { maxSlAtr = it.toDouble() },
                        onValueChangeFinished = { onSaveScalpingLimits(minScore, maxSlAtr) },
                        valueRange = 1.0f..2.5f
                    )
                    Text("Minimum Scalp Score (60+ Watch / 70+ Valid / 80+ High): $minScore / 100", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    Slider(
                        value = minScore.toFloat(),
                        onValueChange = { minScore = it.toInt() },
                        onValueChangeFinished = { onSaveScalpingLimits(minScore, maxSlAtr) },
                        valueRange = 60f..90f
                    )
                    Text(
                        text = "Conditional Entry Trigger: ${settings.conditionalTriggerMethod.label}",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                    Row(
                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                        modifier = Modifier.fillMaxWidth()
                    ) {
                        EntryTriggerMethod.entries.forEach { method ->
                            FilterChip(
                                selected = settings.conditionalTriggerMethod == method,
                                onClick = { onSaveConditionalTriggerMethod(method) },
                                label = {
                                    Text(
                                        text = method.shortLabel,
                                        style = MaterialTheme.typography.labelSmall
                                    )
                                },
                                modifier = Modifier
                                    .weight(1f)
                                    .testTag("trigger_method_chip_${method.name}")
                            )
                        }
                    }
                }
            }
        }

        // Clean Chart Display & Signal Persistence
        item {
            Surface(
                color = CharcoalSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
                    Text("Chart Display & Signal Persistence", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                    Text(
                        text = "Main chart remains uncluttered (candlesticks + active signal box only). EMA (9/20/50/200), RSI, ATR, Fibonacci, Liquidity, FVG, Order Blocks, and BOS/CHoCH continue running internally for Signal AI.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    ToggleRow("Volume Bars on Chart (Off by Default)", settings.showVolumeBars) {
                        onSaveOverlayToggles(it, settings.showSignalPositionBox, settings.autoSaveSignalsToJournal)
                    }
                    ToggleRow("Active Signal Position Box", settings.showSignalPositionBox) {
                        onSaveOverlayToggles(settings.showVolumeBars, it, settings.autoSaveSignalsToJournal)
                    }
                    ToggleRow("Auto-Save Signal Snapshots to Journal", settings.autoSaveSignalsToJournal) {
                        onSaveOverlayToggles(settings.showVolumeBars, settings.showSignalPositionBox, it)
                    }
                }
            }
        }

        // Paper Trading & Partial TP Allocation
        item {
            Surface(
                color = CharcoalSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    Text("Automatic Paper Trading & Partial TP Allocation", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                    Text(
                        text = "Simulated paper trades open automatically on signal activation. Allocation across TP1/TP2/TP3 sums to 100%.",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextSecondary
                    )
                    Text("TP1 Close: $tp1Pct% • TP2 Close: $tp2Pct% • TP3 Close: $tp3Pct%", style = MaterialTheme.typography.labelMedium, color = TextPrimary)
                    Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                        androidx.compose.material3.OutlinedButton(
                            onClick = {
                                tp1Pct = 50; tp2Pct = 30
                                onSavePaperTradingSettings(50, 30, 20, settings.paperAccountBalanceUsd, riskPct, settings.moveSlToBeAfterTp1)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("50/30/20", style = MaterialTheme.typography.labelSmall, color = TextPrimary) }
                        androidx.compose.material3.OutlinedButton(
                            onClick = {
                                tp1Pct = 40; tp2Pct = 40
                                onSavePaperTradingSettings(40, 40, 20, settings.paperAccountBalanceUsd, riskPct, settings.moveSlToBeAfterTp1)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("40/40/20", style = MaterialTheme.typography.labelSmall, color = TextPrimary) }
                        androidx.compose.material3.OutlinedButton(
                            onClick = {
                                tp1Pct = 100; tp2Pct = 0
                                onSavePaperTradingSettings(100, 0, 0, settings.paperAccountBalanceUsd, riskPct, settings.moveSlToBeAfterTp1)
                            },
                            modifier = Modifier.weight(1f)
                        ) { Text("100% TP1", style = MaterialTheme.typography.labelSmall, color = TextPrimary) }
                    }
                    Text("TP1 Allocation: $tp1Pct%", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    Slider(
                        value = tp1Pct.toFloat(),
                        onValueChange = { next ->
                            val v = next.toInt().coerceIn(0, 100)
                            tp1Pct = v
                            if (tp2Pct > 100 - v) tp2Pct = 100 - v
                        },
                        onValueChangeFinished = {
                            val t3 = (100 - tp1Pct - tp2Pct).coerceIn(0, 100)
                            onSavePaperTradingSettings(tp1Pct, tp2Pct, t3, settings.paperAccountBalanceUsd, riskPct, settings.moveSlToBeAfterTp1)
                        },
                        valueRange = 0f..100f
                    )
                    Text("TP2 Allocation: $tp2Pct% (TP3 auto-balanced to $tp3Pct%)", style = MaterialTheme.typography.bodySmall, color = TextPrimary)
                    Slider(
                        value = tp2Pct.toFloat(),
                        onValueChange = { next ->
                            tp2Pct = next.toInt().coerceIn(0, 100 - tp1Pct)
                        },
                        onValueChangeFinished = {
                            val t3 = (100 - tp1Pct - tp2Pct).coerceIn(0, 100)
                            onSavePaperTradingSettings(tp1Pct, tp2Pct, t3, settings.paperAccountBalanceUsd, riskPct, settings.moveSlToBeAfterTp1)
                        },
                        valueRange = 0f..(100 - tp1Pct).coerceAtLeast(0).toFloat()
                    )
                    Text(
                        text = "Risk per Paper Trade: ${String.format(Locale.US, "%.1f", riskPct)}% of $${String.format(Locale.US, "%.0f", settings.paperAccountBalanceUsd)} ($${String.format(Locale.US, "%.0f", settings.paperAccountBalanceUsd * riskPct / 100.0)})",
                        style = MaterialTheme.typography.bodySmall,
                        color = TextPrimary
                    )
                    Slider(
                        value = riskPct.toFloat(),
                        onValueChange = { riskPct = it.toDouble() },
                        onValueChangeFinished = {
                            onSavePaperTradingSettings(tp1Pct, tp2Pct, tp3Pct, settings.paperAccountBalanceUsd, riskPct, settings.moveSlToBeAfterTp1)
                        },
                        valueRange = 0.5f..5.0f
                    )
                    ToggleRow("Move SL to Breakeven after TP1 Hit", settings.moveSlToBeAfterTp1) { enabled ->
                        onSavePaperTradingSettings(tp1Pct, tp2Pct, tp3Pct, settings.paperAccountBalanceUsd, riskPct, enabled)
                    }
                }
            }
        }
    }
}

@Composable
private fun ToggleRow(label: String, checked: Boolean, onCheckedChange: (Boolean) -> Unit) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextPrimary, modifier = Modifier.weight(1f))
        Switch(checked = checked, onCheckedChange = onCheckedChange)
    }
}

@Composable
private fun DiagnosticRow(label: String, value: String) {
    Row(
        verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.SpaceBetween,
        modifier = Modifier.fillMaxWidth()
    ) {
        Text(label, style = MaterialTheme.typography.bodySmall, color = TextSecondary)
        Text(value, style = MaterialTheme.typography.labelMedium, color = TextPrimary, fontWeight = FontWeight.Medium)
    }
}
