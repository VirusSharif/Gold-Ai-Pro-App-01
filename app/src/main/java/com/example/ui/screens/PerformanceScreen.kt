package com.example.ui.screens

import android.content.Intent
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.Canvas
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
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.FilterChip
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import com.example.domain.model.PerformanceStats
import com.example.domain.model.ReportPeriod
import com.example.ui.theme.BearishRed
import com.example.ui.theme.BorderHairline
import com.example.ui.theme.BullishGreen
import com.example.ui.theme.CharcoalSurface
import com.example.ui.theme.ElevatedSurface
import com.example.ui.theme.InstitutionalGold
import com.example.ui.theme.ObsidianBg
import com.example.ui.theme.TextPrimary
import com.example.ui.theme.TextSecondary
import java.util.Locale

@Composable
fun PerformanceScreen(
    stats: PerformanceStats,
    selectedPeriod: ReportPeriod,
    symbol: String,
    forecastValidationReport: com.example.domain.engine.WalkForwardForecastReport?,
    isRunningForecastValidation: Boolean,
    onRunForecastValidation: () -> Unit,
    onSelectPeriod: (ReportPeriod) -> Unit,
    onBuildCsv: () -> String,
    onBuildJsonBackup: () -> String,
    onRestoreJsonBackup: (String, (Result<Int>) -> Unit) -> Unit,
    modifier: Modifier = Modifier
) {
    val context = LocalContext.current
    var backupStatus by remember { mutableStateOf<String?>(null) }

    val csvLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("text/csv")
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(onBuildCsv().toByteArray(Charsets.UTF_8))
            }
            backupStatus = "CSV exported successfully."
        }
    }

    val jsonExportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.CreateDocument("application/json")
    ) { uri ->
        if (uri != null) {
            context.contentResolver.openOutputStream(uri)?.use { out ->
                out.write(onBuildJsonBackup().toByteArray(Charsets.UTF_8))
            }
            backupStatus = "Journal backup saved."
        }
    }

    val jsonImportLauncher = rememberLauncherForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) {
            val content = context.contentResolver.openInputStream(uri)?.bufferedReader()?.use { it.readText() }
            if (content != null) {
                onRestoreJsonBackup(content) { res ->
                    backupStatus = res.fold(
                        onSuccess = { count -> "Restored $count journal records." },
                        onFailure = { err -> "Restore failed: ${err.message}" }
                    )
                }
            }
        }
    }

    LazyColumn(
        verticalArrangement = Arrangement.spacedBy(10.dp),
        modifier = modifier
            .fillMaxSize()
            .background(ObsidianBg)
            .padding(14.dp)
    ) {
        item {
            Text("Performance Analytics", style = MaterialTheme.typography.headlineSmall, color = TextPrimary)
            Text(
                text = "Closed trades (${stats.completedTrades}) separated from open (${stats.openExecutedTrades}) & partial (${stats.partiallyCompletedTrades}) paper trades • ${stats.unverifiedOutcomes} unverified.",
                style = MaterialTheme.typography.bodySmall,
                color = TextSecondary
            )
        }

        // Key Institutional Metrics Grid
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatCard("Paper Trades", "${stats.totalExecutedTrades} (${stats.openExecutedTrades} open / ${stats.partiallyCompletedTrades} partial)", TextPrimary, Modifier.weight(1f))
                StatCard("Completed / Unverif.", "${stats.completedTrades} / ${stats.unverifiedOutcomes}", InstitutionalGold, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatCard("Win Rate", "${fmt2(stats.winRatePercent)}%", BullishGreen, Modifier.weight(1f))
                StatCard("Loss Rate", "${fmt2(stats.lossRatePercent)}%", BearishRed, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatCard("Wins / Losses / BE", "${stats.winningTrades} / ${stats.losingTrades} / ${stats.breakevenTrades}", TextPrimary, Modifier.weight(1f))
                val netSign = if (stats.netRMultiple >= 0) "+" else ""
                val usdSign = if (stats.netPnlUsd >= 0) "+" else "-"
                StatCard("Net R / P&L", "$netSign${fmt2(stats.netRMultiple)}R ($usdSign$${fmt2(kotlin.math.abs(stats.netPnlUsd))})", if (stats.netRMultiple >= 0) BullishGreen else BearishRed, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatCard("Profit Factor", fmt2(stats.profitFactor), InstitutionalGold, Modifier.weight(1f))
                StatCard("Max Drawdown", "-${fmt2(stats.maxDrawdownR)}R", BearishRed, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatCard("Avg Planned / Realized", "1:${fmt2(stats.averagePlannedRR)} / ${if (stats.averageRealizedRR >= 0) "+" else ""}${fmt2(stats.averageRealizedRR)}R", TextPrimary, Modifier.weight(1f))
                StatCard("Avg Hold Duration", "${fmt2(stats.avgHoldingMinutes)} min", TextPrimary, Modifier.weight(1f))
            }
        }
        item {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                StatCard("TP1 / TP2 / TP3 / SL", "${fmt0(stats.tp1HitRatePercent)}% / ${fmt0(stats.tp2HitRatePercent)}% / ${fmt0(stats.tp3HitRatePercent)}% / ${fmt0(stats.slHitRatePercent)}%", TextPrimary, Modifier.weight(1f))
                StatCard("Best / Worst", "${stats.bestPerformingSymbol ?: "--"} / ${stats.worstPerformingSymbol ?: "--"}", InstitutionalGold, Modifier.weight(1f))
            }
        }

        // Prediction Engine Walk-Forward Validation
        item {
            ForecastValidationSection(
                symbol = symbol,
                report = forecastValidationReport,
                isRunning = isRunningForecastValidation,
                onRunValidation = onRunForecastValidation
            )
        }

        // Equity Curve Canvas
        item {
            Surface(
                color = CharcoalSurface,
                shape = RoundedCornerShape(10.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Column(modifier = Modifier.padding(12.dp)) {
                    Text("Cumulative Equity Curve (R-Multiple)", style = MaterialTheme.typography.titleSmall, color = InstitutionalGold)
                    Spacer(Modifier.height(8.dp))
                    val curve = stats.equityCurveR
                    if (curve.size <= 1) {
                        Text("Close executed trades in your Journal to plot your equity curve.", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    } else {
                        Canvas(
                            modifier = Modifier
                                .fillMaxWidth()
                                .height(130.dp)
                        ) {
                            val minV = curve.minOrNull() ?: 0.0
                            val maxV = curve.maxOrNull() ?: 1.0
                            val span = (maxV - minV).coerceAtLeast(1.0)
                            val zeroY = size.height * (1f - ((0.0 - minV) / span).toFloat())
                            drawLine(BorderHairline, Offset(0f, zeroY), Offset(size.width, zeroY), 1.5f)
                            val path = Path()
                            curve.forEachIndexed { idx, v ->
                                val x = (idx.toFloat() / (curve.size - 1)) * size.width
                                val y = size.height * (1f - ((v - minV) / span).toFloat())
                                if (idx == 0) path.moveTo(x, y) else path.lineTo(x, y)
                            }
                            val lineCol = if (curve.last() >= 0.0) BullishGreen else BearishRed
                            drawPath(path, color = lineCol, style = Stroke(width = 3f))
                        }
                    }
                }
            }
        }

        // Symbol-wise Breakdown
        if (stats.symbolBreakdowns.isNotEmpty()) {
            item {
                Text("Symbol Performance", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            }
            items(stats.symbolBreakdowns) { symRow ->
                Surface(
                    color = ElevatedSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(10.dp)
                    ) {
                        Column {
                            Text(symRow.symbol, style = MaterialTheme.typography.titleSmall, fontWeight = FontWeight.Bold, color = TextPrimary)
                            Text("${symRow.totalTrades} trades (${symRow.wins}W / ${symRow.losses}L)", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text("${fmt2(symRow.winRatePercent)}% WR", style = MaterialTheme.typography.labelMedium, color = InstitutionalGold)
                            val sign = if (symRow.netR >= 0) "+" else ""
                            Text(
                                text = "$sign${fmt2(symRow.netR)}R ($${fmt2(symRow.netPnlUsd)})",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (symRow.netR >= 0) BullishGreen else BearishRed
                            )
                        }
                    }
                }
            }
        }

        // Strategy-wise Breakdown
        if (stats.strategyBreakdowns.isNotEmpty()) {
            item {
                Text("Strategy / Model Performance", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            }
            items(stats.strategyBreakdowns) { stRow ->
                Surface(
                    color = ElevatedSurface,
                    shape = RoundedCornerShape(8.dp),
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.fillMaxWidth()
                ) {
                    Row(
                        horizontalArrangement = Arrangement.SpaceBetween,
                        modifier = Modifier.padding(10.dp)
                    ) {
                        Column(modifier = Modifier.weight(1f)) {
                            Text(stRow.strategy, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                            Text("${stRow.totalTrades} trades (${stRow.wins}W / ${stRow.losses}L)", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                        }
                        Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                            Text("${fmt2(stRow.winRatePercent)}% WR", style = MaterialTheme.typography.labelMedium, color = InstitutionalGold)
                            val sign = if (stRow.netR >= 0) "+" else ""
                            Text(
                                text = "$sign${fmt2(stRow.netR)}R",
                                style = MaterialTheme.typography.labelMedium,
                                color = if (stRow.netR >= 0) BullishGreen else BearishRed
                            )
                        }
                    }
                }
            }
        }

        // Period Report Selector (Daily / Weekly / Monthly)
        item {
            Text("Period Reports", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
                ReportPeriod.entries.forEach { period ->
                    FilterChip(
                        selected = selectedPeriod == period,
                        onClick = { onSelectPeriod(period) },
                        label = { Text(period.label, style = MaterialTheme.typography.labelSmall) }
                    )
                }
            }
        }

        items(stats.periodBreakdowns) { row ->
            Surface(
                color = ElevatedSurface,
                shape = RoundedCornerShape(8.dp),
                border = BorderStroke(1.dp, BorderHairline),
                modifier = Modifier.fillMaxWidth()
            ) {
                Row(
                    horizontalArrangement = Arrangement.SpaceBetween,
                    modifier = Modifier.padding(10.dp)
                ) {
                    Column {
                        Text(row.periodLabel, style = MaterialTheme.typography.titleSmall, color = TextPrimary)
                        Text("${row.executedTrades} trades (${row.wins}W / ${row.losses}L / ${row.breakevens}BE)", style = MaterialTheme.typography.bodySmall, color = TextSecondary)
                    }
                    Column(horizontalAlignment = androidx.compose.ui.Alignment.End) {
                        Text("${fmt2(row.winRatePercent)}% WR", style = MaterialTheme.typography.labelMedium, color = InstitutionalGold)
                        Text(
                            text = "${if (row.netR >= 0) "+" else ""}${fmt2(row.netR)}R",
                            style = MaterialTheme.typography.labelMedium,
                            color = if (row.netR >= 0) BullishGreen else BearishRed
                        )
                    }
                }
            }
        }

        // CSV Export & Journal Backup
        item {
            Spacer(Modifier.height(4.dp))
            Text("Export & Local Backup", style = MaterialTheme.typography.titleMedium, color = TextPrimary)
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                Button(
                    onClick = { csvLauncher.launch("gold_ai_pro_journal.csv") },
                    colors = ButtonDefaults.buttonColors(containerColor = InstitutionalGold, contentColor = ObsidianBg),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("export_csv_button")
                ) {
                    Text("Export CSV")
                }
                OutlinedButton(
                    onClick = { jsonExportLauncher.launch("gold_ai_pro_backup.json") },
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier
                        .weight(1f)
                        .testTag("backup_json_button")
                ) {
                    Text("Backup JSON", color = TextPrimary)
                }
            }
            Spacer(Modifier.height(6.dp))
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp), modifier = Modifier.fillMaxWidth()) {
                OutlinedButton(
                    onClick = { jsonImportLauncher.launch(arrayOf("application/json")) },
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Restore Backup", color = TextPrimary)
                }
                OutlinedButton(
                    onClick = {
                        val send = Intent(Intent.ACTION_SEND).apply {
                            type = "text/csv"
                            putExtra(Intent.EXTRA_TEXT, onBuildCsv())
                        }
                        context.startActivity(Intent.createChooser(send, "Share Journal CSV"))
                    },
                    border = BorderStroke(1.dp, BorderHairline),
                    modifier = Modifier.weight(1f)
                ) {
                    Text("Share CSV", color = TextPrimary)
                }
            }
            backupStatus?.let {
                Text(it, style = MaterialTheme.typography.bodySmall, color = BullishGreen, modifier = Modifier.padding(top = 6.dp))
            }
        }
    }
}

@Composable
private fun StatCard(label: String, value: String, valueColor: androidx.compose.ui.graphics.Color, modifier: Modifier = Modifier) {
    Surface(
        color = CharcoalSurface,
        shape = RoundedCornerShape(10.dp),
        border = BorderStroke(1.dp, BorderHairline),
        modifier = modifier
    ) {
        Column(modifier = Modifier.padding(12.dp)) {
            Text(label, style = MaterialTheme.typography.labelSmall, color = TextSecondary)
            Spacer(Modifier.height(4.dp))
            Text(value, style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold, color = valueColor)
        }
    }
}

private fun fmt2(v: Double): String = String.format(Locale.US, "%.2f", v)
private fun fmt0(v: Double): String = String.format(Locale.US, "%.0f", v)
