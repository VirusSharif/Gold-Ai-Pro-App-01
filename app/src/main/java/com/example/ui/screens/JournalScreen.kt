package com.example.ui.screens

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Checkbox
import androidx.compose.material3.FilterChip
import androidx.compose.material3.FloatingActionButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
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
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.JournalEntry
import com.example.domain.model.SignalDirection
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.TradeOutcome
import com.example.ui.chart.formatPrice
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

private enum class JournalFilterMode(val label: String) {
    ALL("All"),
    EXECUTED("Executed Trades"),
    SIGNALS_ONLY("Signal Snapshots")
}

@Composable
fun JournalScreen(
    entries: List<JournalEntry>,
    defaultSymbol: String,
    onUpdateEntry: (JournalEntry) -> Unit,
    onAddManualTrade: (
        symbol: String,
        direction: SignalDirection,
        entry: Double,
        sl: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        exit: Double?,
        outcome: TradeOutcome,
        strategy: String,
        notes: String
    ) -> Unit,
    onDeleteEntry: (String) -> Unit,
    modifier: Modifier = Modifier,
    isLoading: Boolean = false,
    storageError: String? = null,
    onRetryLoad: () -> Unit = {},
    onDismissStorageError: () -> Unit = {}
) {
    var filterMode by remember { mutableStateOf(JournalFilterMode.ALL) }
    var symbolFilter by remember { mutableStateOf("ALL") }
    var outcomeFilter by remember { mutableStateOf<TradeOutcome?>(null) }
    var detailEntry by remember { mutableStateOf<JournalEntry?>(null) }
    var editingEntry by remember { mutableStateOf<JournalEntry?>(null) }
    var showAddDialog by remember { mutableStateOf(false) }

    val dtFmt = remember { SimpleDateFormat("MM/dd HH:mm", Locale.US) }

    val filtered = entries.filter { e ->
        val modeOk = when (filterMode) {
            JournalFilterMode.ALL -> true
            JournalFilterMode.EXECUTED -> e.wasExecuted
            JournalFilterMode.SIGNALS_ONLY -> !e.wasExecuted
        }
        val symOk = symbolFilter == "ALL" || e.symbol == symbolFilter
        val outOk = outcomeFilter == null || e.outcome == outcomeFilter
        modeOk && symOk && outOk
    }

    val distinctSymbols = remember(entries) { listOf("ALL") + entries.map { it.symbol }.distinct() }

    Scaffold(
        containerColor = ObsidianBg,
        floatingActionButton = {
            FloatingActionButton(
                onClick = { showAddDialog = true },
                containerColor = InstitutionalGold,
                contentColor = ObsidianBg,
                modifier = Modifier.testTag("add_manual_trade_fab")
            ) {
                Icon(Icons.Default.Add, contentDescription = "Log manual trade")
            }
        },
        modifier = modifier
    ) { innerPadding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(innerPadding)
                .padding(horizontal = 14.dp, vertical = 10.dp)
        ) {
            Text("Paper Trade Journal", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
            Text(
                text = "One unified record per trade tracking Entry, TP1/TP2/TP3, SL, screenshots, and AI post-trade review.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
            Spacer(Modifier.height(8.dp))

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                items(JournalFilterMode.entries) { mode ->
                    FilterChip(
                        selected = filterMode == mode,
                        onClick = { filterMode = mode },
                        label = { Text(mode.label, style = MaterialTheme.typography.labelMedium) }
                    )
                }
                items(distinctSymbols) { sym ->
                    FilterChip(
                        selected = symbolFilter == sym,
                        onClick = { symbolFilter = sym },
                        label = { Text(sym, style = MaterialTheme.typography.labelMedium) }
                    )
                }
            }

            LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                item {
                    FilterChip(
                        selected = outcomeFilter == null,
                        onClick = { outcomeFilter = null },
                        label = { Text("All Outcomes", style = MaterialTheme.typography.labelSmall) }
                    )
                }
                items(TradeOutcome.entries) { out ->
                    FilterChip(
                        selected = outcomeFilter == out,
                        onClick = { outcomeFilter = out },
                        label = { Text(out.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }

            Spacer(Modifier.height(8.dp))

            if (!storageError.isNullOrBlank()) {
                Surface(
                    color = BearishRedDim,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, BearishRed.copy(alpha = 0.6f)),
                    modifier = Modifier
                        .fillMaxWidth()
                        .padding(bottom = 8.dp)
                        .testTag("journal_storage_error_banner")
                ) {
                    Column(modifier = Modifier.padding(10.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
                        Text(
                            text = storageError,
                            style = MaterialTheme.typography.bodySmall,
                            color = TextPrimary
                        )
                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            TextButton(onClick = onRetryLoad) {
                                Text("Retry", color = InstitutionalGold)
                            }
                            TextButton(onClick = onDismissStorageError) {
                                Text("Dismiss", color = TextSecondary)
                            }
                        }
                    }
                }
            }

            if (isLoading && entries.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "Loading saved journal trades...",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            } else if (filtered.isEmpty()) {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    Text(
                        text = "No journal records match your filters yet.",
                        style = MaterialTheme.typography.bodyMedium,
                        color = TextSecondary
                    )
                }
            } else {
                LazyColumn(
                    verticalArrangement = Arrangement.spacedBy(10.dp),
                    contentPadding = PaddingValues(bottom = 84.dp)
                ) {
                    items(filtered, key = { it.id }) { entry ->
                        val dec = SupportedMarkets.find(entry.symbol).priceDecimals
                        val isBuy = entry.direction == SignalDirection.BUY
                        val dirCol = if (isBuy) BullishGreen else BearishRed
                        Surface(
                            onClick = { detailEntry = entry },
                            color = CharcoalSurface,
                            shape = RoundedCornerShape(10.dp),
                            border = BorderStroke(1.dp, BorderHairline),
                            modifier = Modifier
                                .fillMaxWidth()
                                .testTag("journal_entry_${entry.id}")
                        ) {
                            Column(modifier = Modifier.padding(12.dp)) {
                                Row(
                                    verticalAlignment = Alignment.CenterVertically,
                                    horizontalArrangement = Arrangement.SpaceBetween,
                                    modifier = Modifier.fillMaxWidth()
                                ) {
                                    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                                        Text(entry.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = TextPrimary)
                                        Surface(color = if (isBuy) BullishGreenDim else BearishRedDim, shape = RoundedCornerShape(4.dp)) {
                                            Text(entry.direction.label, style = MaterialTheme.typography.labelSmall, color = dirCol, modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp))
                                        }
                                        Surface(
                                            color = resultBadgeBg(entry.finalResult),
                                            shape = RoundedCornerShape(4.dp)
                                        ) {
                                            Text(
                                                text = when {
                                                    entry.outcome == TradeOutcome.ENTRY_TRIGGERED -> "TRIGGERED"
                                                    !entry.wasExecuted && entry.outcome != TradeOutcome.CONDITIONAL -> "SIGNAL ONLY"
                                                    else -> entry.finalResult.label
                                                },
                                                style = MaterialTheme.typography.labelSmall,
                                                fontWeight = FontWeight.Bold,
                                                color = when {
                                                    entry.outcome == TradeOutcome.ENTRY_TRIGGERED -> CyanAccent
                                                    !entry.wasExecuted && entry.outcome != TradeOutcome.CONDITIONAL -> TextSecondary
                                                    else -> resultBadgeText(entry.finalResult)
                                                },
                                                modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
                                            )
                                        }
                                    }
                                    Row(verticalAlignment = Alignment.CenterVertically) {
                                        Text(
                                            text = entry.outcome.label,
                                            style = MaterialTheme.typography.labelMedium,
                                            color = when (entry.outcome) {
                                                TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT, TradeOutcome.TP3_HIT -> BullishGreen
                                                TradeOutcome.SL_HIT -> BearishRed
                                                TradeOutcome.ENTRY_TRIGGERED -> CyanAccent
                                                TradeOutcome.CONDITIONAL, TradeOutcome.BREAKEVEN -> InstitutionalGold
                                                TradeOutcome.AMBIGUOUS, TradeOutcome.UNVERIFIED -> com.example.ui.theme.AmberWarning
                                                else -> TextSecondary
                                            }
                                        )
                                        IconButton(onClick = { onDeleteEntry(entry.id) }, modifier = Modifier.padding(start = 4.dp)) {
                                            Icon(Icons.Default.Delete, contentDescription = "Delete journal entry", tint = TextSecondary)
                                        }
                                    }
                                }
                                val holdTxt = entry.holdingDurationMs?.let { " • Hold ${formatDurationShort(it)}" }.orEmpty()
                                Text(
                                    text = "${entry.id} • ${dtFmt.format(Date(entry.createdAtMs))} • ${entry.timeframe.uppercase(Locale.US)}$holdTxt",
                                    style = MaterialTheme.typography.labelSmall,
                                    color = TextSecondary
                                )
                                Text(
                                    text = entry.strategy,
                                    style = MaterialTheme.typography.bodySmall,
                                    color = TextSecondary
                                )
                                Spacer(Modifier.height(6.dp))
                                Text(
                                    text = "E:${formatPrice(entry.actualEntry ?: entry.plannedEntry, dec)} | SL:${formatPrice(entry.stopLoss, dec)} | TP1:${formatPrice(entry.tp1, dec)} | TP2:${formatPrice(entry.tp2, dec)} | TP3:${formatPrice(entry.tp3, dec)}",
                                    style = MaterialTheme.typography.labelMedium,
                                    color = TextPrimary
                                )
                                if (entry.wasExecuted) {
                                    Spacer(Modifier.height(6.dp))
                                    Row(
                                        horizontalArrangement = Arrangement.spacedBy(6.dp),
                                        verticalAlignment = Alignment.CenterVertically,
                                        modifier = Modifier.fillMaxWidth()
                                    ) {
                                        MilestoneChip("TRIG", true, InstitutionalGold)
                                        MilestoneChip("TP1", entry.tp1Hit, BullishGreen)
                                        MilestoneChip("TP2", entry.tp2Hit, BullishGreen)
                                        MilestoneChip("TP3", entry.tp3Hit, BullishGreen)
                                        if (entry.slHit || entry.outcome == TradeOutcome.SL_HIT) {
                                            MilestoneChip("SL", true, BearishRed)
                                        }
                                        Spacer(Modifier.weight(1f))
                                        Text(
                                            text = "Rem ${entry.remainingQtyPct}%",
                                            style = MaterialTheme.typography.labelSmall,
                                            color = if (entry.remainingQtyPct > 0) InstitutionalGold else TextSecondary
                                        )
                                    }
                                }
                                if (entry.wasExecuted &&
                                    (entry.tp1Hit || entry.slHit || (
                                        entry.outcome != TradeOutcome.PENDING &&
                                            entry.outcome != TradeOutcome.CONDITIONAL &&
                                            entry.outcome != TradeOutcome.AMBIGUOUS &&
                                            entry.outcome != TradeOutcome.UNVERIFIED
                                        ))
                                ) {
                                    val rCol = if (entry.realizedRMultiple >= 0) BullishGreen else BearishRed
                                    val usdSign = if (entry.realizedPnlUsd >= 0.0) "+" else "-"
                                    val shotCountTxt = if (entry.screenshots.isNotEmpty()) " • ${entry.screenshots.size} charts" else ""
                                    Text(
                                        text = "Net: ${if (entry.realizedRMultiple >= 0) "+" else ""}${String.format(Locale.US, "%.2f", entry.realizedRMultiple)}R (${usdSign}$${String.format(Locale.US, "%.2f", kotlin.math.abs(entry.realizedPnlUsd))}) • R:R 1:${String.format(Locale.US, "%.2f", entry.riskRewardPlanned)}$shotCountTxt",
                                        style = MaterialTheme.typography.labelMedium,
                                        color = rCol,
                                        modifier = Modifier.padding(top = 4.dp)
                                    )
                                } else if (entry.screenshots.isNotEmpty()) {
                                    Text(
                                        text = "${entry.screenshots.size} chart screenshot(s) attached • Tap for AI details",
                                        style = MaterialTheme.typography.labelSmall,
                                        color = InstitutionalGold,
                                        modifier = Modifier.padding(top = 3.dp)
                                    )
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    detailEntry?.let { current ->
        val latest = entries.firstOrNull { it.id == current.id } ?: current
        TradeJournalDetailDialog(
            entry = latest,
            onDismiss = { detailEntry = null },
            onRequestEdit = { target ->
                detailEntry = null
                editingEntry = target
            }
        )
    }

    editingEntry?.let { current ->
        EditJournalEntryDialog(
            entry = current,
            onDismiss = { editingEntry = null },
            onSave = { updated ->
                onUpdateEntry(updated)
                editingEntry = null
            }
        )
    }

    if (showAddDialog) {
        AddManualTradeDialog(
            defaultSymbol = defaultSymbol,
            onDismiss = { showAddDialog = false },
            onAdd = { sym, dir, ent, sl, tp1, tp2, tp3, exit, out, strat, notes ->
                onAddManualTrade(sym, dir, ent, sl, tp1, tp2, tp3, exit, out, strat, notes)
                showAddDialog = false
            }
        )
    }
}

@Composable
private fun MilestoneChip(label: String, hit: Boolean, activeColor: androidx.compose.ui.graphics.Color) {
    Surface(
        color = if (hit) activeColor.copy(alpha = 0.2f) else ElevatedSurface,
        shape = RoundedCornerShape(4.dp),
        border = BorderStroke(1.dp, if (hit) activeColor else BorderHairline)
    ) {
        Text(
            text = if (hit) "$label✓" else label,
            style = MaterialTheme.typography.labelSmall,
            fontWeight = if (hit) FontWeight.Bold else FontWeight.Normal,
            color = if (hit) activeColor else TextSecondary,
            modifier = Modifier.padding(horizontal = 5.dp, vertical = 2.dp)
        )
    }
}

@Composable
private fun EditJournalEntryDialog(
    entry: JournalEntry,
    onDismiss: () -> Unit,
    onSave: (JournalEntry) -> Unit
) {
    var executed by remember { mutableStateOf(entry.wasExecuted) }
    var actualEntryTxt by remember { mutableStateOf((entry.actualEntry ?: entry.plannedEntry).toString()) }
    var actualExitTxt by remember { mutableStateOf(entry.actualExitPrice?.toString() ?: "") }
    var outcome by remember { mutableStateOf(entry.outcome) }
    var notes by remember { mutableStateOf(entry.notes) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CharcoalSurface,
        title = { Text("Update ${entry.symbol} Trade", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = executed, onCheckedChange = { executed = it })
                    Text("I executed this trade", style = MaterialTheme.typography.bodyMedium, color = TextPrimary)
                }
                OutlinedTextField(
                    value = actualEntryTxt,
                    onValueChange = { actualEntryTxt = it },
                    label = { Text("Actual Entry Price") },
                    singleLine = true
                )
                OutlinedTextField(
                    value = actualExitTxt,
                    onValueChange = { actualExitTxt = it },
                    label = { Text("Actual Exit Price (optional)") },
                    singleLine = true
                )
                Text("Outcome:", style = MaterialTheme.typography.labelMedium, color = InstitutionalGold)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                    items(TradeOutcome.entries) { item ->
                        FilterChip(
                            selected = outcome == item,
                            onClick = { outcome = item },
                            label = { Text(item.label, style = MaterialTheme.typography.labelSmall) }
                        )
                    }
                }
                OutlinedTextField(
                    value = notes,
                    onValueChange = { notes = it },
                    label = { Text("Analysis Notes") }
                )
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val ae = actualEntryTxt.toDoubleOrNull()
                    val ax = actualExitTxt.toDoubleOrNull()
                    onSave(
                        entry.copy(
                            wasExecuted = executed,
                            actualEntry = if (executed) (ae ?: entry.plannedEntry) else ae,
                            actualExitPrice = ax,
                            outcome = outcome,
                            notes = notes
                        )
                    )
                },
                colors = ButtonDefaults.buttonColors(containerColor = InstitutionalGold, contentColor = ObsidianBg)
            ) {
                Text("Save")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}

@Composable
private fun AddManualTradeDialog(
    defaultSymbol: String,
    onDismiss: () -> Unit,
    onAdd: (String, SignalDirection, Double, Double, Double, Double, Double, Double?, TradeOutcome, String, String) -> Unit
) {
    var symbol by remember { mutableStateOf(defaultSymbol) }
    var direction by remember { mutableStateOf(SignalDirection.BUY) }
    var entryTxt by remember { mutableStateOf("") }
    var slTxt by remember { mutableStateOf("") }
    var tp1Txt by remember { mutableStateOf("") }
    var exitTxt by remember { mutableStateOf("") }
    var outcome by remember { mutableStateOf(TradeOutcome.PENDING) }
    var strategy by remember { mutableStateOf("SMC Liquidity Sweep") }
    var notes by remember { mutableStateOf("") }
    var validationError by remember { mutableStateOf<String?>(null) }

    AlertDialog(
        onDismissRequest = onDismiss,
        containerColor = CharcoalSurface,
        title = { Text("Log Executed Trade", color = TextPrimary) },
        text = {
            Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    FilterChip(selected = direction == SignalDirection.BUY, onClick = { direction = SignalDirection.BUY }, label = { Text("BUY") })
                    FilterChip(selected = direction == SignalDirection.SELL, onClick = { direction = SignalDirection.SELL }, label = { Text("SELL") })
                }
                OutlinedTextField(value = symbol, onValueChange = { symbol = it.uppercase(); validationError = null }, label = { Text("Symbol") }, singleLine = true)
                OutlinedTextField(value = entryTxt, onValueChange = { entryTxt = it; validationError = null }, label = { Text("Entry Price") }, singleLine = true)
                OutlinedTextField(value = slTxt, onValueChange = { slTxt = it; validationError = null }, label = { Text("Stop Loss") }, singleLine = true)
                OutlinedTextField(value = tp1Txt, onValueChange = { tp1Txt = it; validationError = null }, label = { Text("Take Profit 1") }, singleLine = true)
                OutlinedTextField(value = exitTxt, onValueChange = { exitTxt = it; validationError = null }, label = { Text("Exit Price (if closed)") }, singleLine = true)
                LazyRow(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    items(TradeOutcome.entries) { out ->
                        FilterChip(selected = outcome == out, onClick = { outcome = out }, label = { Text(out.label, style = MaterialTheme.typography.labelSmall) })
                    }
                }
                OutlinedTextField(value = strategy, onValueChange = { strategy = it }, label = { Text("Strategy") }, singleLine = true)
                OutlinedTextField(value = notes, onValueChange = { notes = it }, label = { Text("Notes") })
                validationError?.let { msg ->
                    Text(msg, style = MaterialTheme.typography.labelSmall, color = BearishRed)
                }
            }
        },
        confirmButton = {
            Button(
                onClick = {
                    val cleanSym = symbol.trim().uppercase()
                    val ent = entryTxt.trim().toDoubleOrNull()
                    val sl = slTxt.trim().toDoubleOrNull()
                    val tp1 = tp1Txt.trim().toDoubleOrNull()
                    val exit = exitTxt.trim().takeIf { it.isNotEmpty() }?.toDoubleOrNull()
                    when {
                        cleanSym.isBlank() -> {
                            validationError = "Please enter a trading symbol."
                            return@Button
                        }
                        ent == null || !ent.isFinite() || ent <= 0.0 -> {
                            validationError = "Enter a valid positive Entry Price."
                            return@Button
                        }
                        sl == null || !sl.isFinite() || sl <= 0.0 -> {
                            validationError = "Enter a valid positive Stop Loss."
                            return@Button
                        }
                        tp1 == null || !tp1.isFinite() || tp1 <= 0.0 -> {
                            validationError = "Enter a valid positive Take Profit 1."
                            return@Button
                        }
                        exitTxt.trim().isNotEmpty() && (exit == null || !exit.isFinite() || exit <= 0.0) -> {
                            validationError = "Exit Price must be a valid positive number."
                            return@Button
                        }
                    }
                    val diff = kotlin.math.abs(tp1 - ent)
                    val tp2 = if (direction == SignalDirection.BUY) tp1 + diff else tp1 - diff
                    val tp3 = if (direction == SignalDirection.BUY) tp1 + diff * 2 else tp1 - diff * 2
                    onAdd(cleanSym, direction, ent, sl, tp1, tp2, tp3, exit, outcome, strategy, notes)
                },
                colors = ButtonDefaults.buttonColors(containerColor = InstitutionalGold, contentColor = ObsidianBg)
            ) {
                Text("Log Trade")
            }
        },
        dismissButton = {
            TextButton(onClick = onDismiss) { Text("Cancel") }
        }
    )
}
