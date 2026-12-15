package com.example.domain.engine

import com.example.domain.model.JournalEntry
import com.example.domain.model.PerformanceStats
import com.example.domain.model.PeriodBreakdownRow
import com.example.domain.model.ReportPeriod
import com.example.domain.model.SignalDirection
import com.example.domain.model.TradeOutcome
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

object JournalAnalyticsCalculator {

    fun calculateRealizedRMultiple(
        direction: SignalDirection,
        entryPrice: Double,
        stopLoss: Double,
        exitPrice: Double
    ): Double {
        val risk = abs(entryPrice - stopLoss)
        if (risk <= 1e-9) return 0.0
        val pnl = if (direction == SignalDirection.BUY) {
            exitPrice - entryPrice
        } else {
            entryPrice - exitPrice
        }
        return pnl / risk
    }

    /**
     * Strictly separates generated signals, activated trades, completed verified outcomes,
     * and unverified/ambiguous outcomes.
     * Win rate, profit factor, R-multiple, and drawdown are computed ONLY on verified completed trades.
     */
    fun computeStats(
        allEntries: List<JournalEntry>,
        period: ReportPeriod = ReportPeriod.ALL
    ): PerformanceStats {
        val uniqueEntries = allEntries.distinctBy { it.signalId ?: it.id }
        val totalSignals = uniqueEntries.size

        val activatedTrades = uniqueEntries
            .filter {
                it.wasExecuted &&
                    it.outcome != TradeOutcome.CONDITIONAL &&
                    it.outcome != TradeOutcome.ENTRY_TRIGGERED &&
                    it.outcome != TradeOutcome.INVALIDATED &&
                    it.outcome != TradeOutcome.EXPIRED
            }
            .sortedBy { it.createdAtMs }

        val openExecuted = activatedTrades.count { it.outcome == TradeOutcome.PENDING }
        val partialOpenTrades = activatedTrades.filter { it.isPartiallyClosedOpen }
        val unverifiedCount = uniqueEntries.count {
            it.outcome == TradeOutcome.AMBIGUOUS || it.outcome == TradeOutcome.UNVERIFIED
        }

        val completedExecuted = activatedTrades.filter {
            !it.isPartiallyClosedOpen && (
                it.outcome == TradeOutcome.TP1_HIT ||
                    it.outcome == TradeOutcome.TP2_HIT ||
                    it.outcome == TradeOutcome.TP3_HIT ||
                    it.outcome == TradeOutcome.SL_HIT ||
                    it.outcome == TradeOutcome.BREAKEVEN ||
                    it.outcome == TradeOutcome.MANUALLY_CLOSED
                )
        }

        val wins = completedExecuted.count { isWin(it) }
        val losses = completedExecuted.count { isLoss(it) }
        val breakevens = completedExecuted.count { isBreakeven(it) }
        val totalCompleted = completedExecuted.size

        val winRate = if (totalCompleted > 0) (wins.toDouble() / totalCompleted) * 100.0 else 0.0
        val lossRate = if (totalCompleted > 0) (losses.toDouble() / totalCompleted) * 100.0 else 0.0

        val hitDenominatorTrades = completedExecuted + partialOpenTrades
        val hitDenominator = hitDenominatorTrades.size
        val tp1Count = hitDenominatorTrades.count {
            it.tp1Hit || it.outcome == TradeOutcome.TP1_HIT || it.outcome == TradeOutcome.TP2_HIT || it.outcome == TradeOutcome.TP3_HIT
        }
        val tp2Count = hitDenominatorTrades.count {
            it.tp2Hit || it.outcome == TradeOutcome.TP2_HIT || it.outcome == TradeOutcome.TP3_HIT
        }
        val tp3Count = hitDenominatorTrades.count {
            it.tp3Hit || it.outcome == TradeOutcome.TP3_HIT
        }
        val slCount = completedExecuted.count {
            it.slHit || it.outcome == TradeOutcome.SL_HIT
        }

        val tp1Rate = if (hitDenominator > 0) (tp1Count.toDouble() / hitDenominator) * 100.0 else 0.0
        val tp2Rate = if (hitDenominator > 0) (tp2Count.toDouble() / hitDenominator) * 100.0 else 0.0
        val tp3Rate = if (hitDenominator > 0) (tp3Count.toDouble() / hitDenominator) * 100.0 else 0.0
        val slRate = if (totalCompleted > 0) (slCount.toDouble() / totalCompleted) * 100.0 else 0.0

        val avgPlannedRR = if (activatedTrades.isNotEmpty()) activatedTrades.map { it.riskRewardPlanned }.average() else 0.0
        val avgRealizedRR = if (totalCompleted > 0) completedExecuted.map { it.realizedRMultiple }.average() else 0.0
        val netR = completedExecuted.sumOf { it.realizedRMultiple }
        val netUsd = completedExecuted.sumOf { it.realizedPnlUsd }

        val durationsMinutes = completedExecuted.mapNotNull { it.holdingDurationMs?.let { ms -> ms / 60_000.0 } }
        val avgHoldMinutes = if (durationsMinutes.isNotEmpty()) durationsMinutes.average() else 0.0

        val grossProfitR = completedExecuted.filter { it.realizedRMultiple > 0.0 }.sumOf { it.realizedRMultiple }
        val grossLossR = abs(completedExecuted.filter { it.realizedRMultiple < 0.0 }.sumOf { it.realizedRMultiple })
        val profitFactor = when {
            grossLossR > 1e-9 -> grossProfitR / grossLossR
            grossProfitR > 0.0 -> grossProfitR
            else -> 0.0
        }

        // Equity curve & Max Drawdown in R
        val curve = mutableListOf(0.0)
        var runningR = 0.0
        var peakR = 0.0
        var maxDdR = 0.0
        for (trade in completedExecuted.sortedBy { it.closedAtMs ?: it.createdAtMs }) {
            runningR += trade.realizedRMultiple
            curve.add(runningR)
            if (runningR > peakR) peakR = runningR
            val dd = peakR - runningR
            if (dd > maxDdR) maxDdR = dd
        }

        // Symbol breakdown (completed verified trades)
        val bySymbol = completedExecuted.groupBy { it.symbol }
            .mapValues { (_, list) -> list.sumOf { it.realizedRMultiple } }
        val bestSymbol = bySymbol.maxByOrNull { it.value }?.key
        val worstSymbol = bySymbol.minByOrNull { it.value }?.key

        val symbolRows = activatedTrades.groupBy { it.symbol }.entries.map { (sym, list) ->
            val comp = list.filter { it in completedExecuted }
            val w = comp.count { isWin(it) }
            val l = comp.count { isLoss(it) }
            val wr = if (comp.isNotEmpty()) (w.toDouble() / comp.size) * 100.0 else 0.0
            com.example.domain.model.SymbolPerformanceRow(
                symbol = sym,
                totalTrades = list.size,
                completedTrades = comp.size,
                wins = w,
                losses = l,
                winRatePercent = wr,
                netR = comp.sumOf { it.realizedRMultiple },
                netPnlUsd = comp.sumOf { it.realizedPnlUsd }
            )
        }.sortedByDescending { it.netR }

        val strategyRows = activatedTrades.groupBy { it.strategy.ifBlank { "SMC Scalp" } }.entries.map { (strat, list) ->
            val comp = list.filter { it in completedExecuted }
            val w = comp.count { isWin(it) }
            val l = comp.count { isLoss(it) }
            val wr = if (comp.isNotEmpty()) (w.toDouble() / comp.size) * 100.0 else 0.0
            com.example.domain.model.StrategyPerformanceRow(
                strategy = strat,
                totalTrades = list.size,
                completedTrades = comp.size,
                wins = w,
                losses = l,
                winRatePercent = wr,
                netR = comp.sumOf { it.realizedRMultiple },
                netPnlUsd = comp.sumOf { it.realizedPnlUsd }
            )
        }.sortedByDescending { it.netR }

        val breakdowns = buildPeriodBreakdown(completedExecuted, period)

        return PerformanceStats(
            totalSignalsGenerated = totalSignals,
            totalExecutedTrades = activatedTrades.size,
            openExecutedTrades = openExecuted,
            completedTrades = totalCompleted,
            unverifiedOutcomes = unverifiedCount,
            winningTrades = wins,
            losingTrades = losses,
            breakevenTrades = breakevens,
            winRatePercent = winRate,
            lossRatePercent = lossRate,
            tp1HitRatePercent = tp1Rate,
            tp2HitRatePercent = tp2Rate,
            tp3HitRatePercent = tp3Rate,
            slHitRatePercent = slRate,
            averagePlannedRR = avgPlannedRR,
            netRMultiple = netR,
            profitFactor = profitFactor,
            maxDrawdownR = maxDdR,
            bestPerformingSymbol = bestSymbol,
            worstPerformingSymbol = worstSymbol,
            equityCurveR = curve,
            periodBreakdowns = breakdowns,
            partiallyCompletedTrades = partialOpenTrades.size,
            averageRealizedRR = avgRealizedRR,
            netPnlUsd = netUsd,
            avgHoldingMinutes = avgHoldMinutes,
            symbolBreakdowns = symbolRows,
            strategyBreakdowns = strategyRows
        )
    }

    private fun isWin(entry: JournalEntry): Boolean = when (entry.outcome) {
        TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT, TradeOutcome.TP3_HIT -> true
        TradeOutcome.SL_HIT -> (entry.tp1Hit || entry.tp2Hit) && entry.realizedRMultiple > 0.05
        TradeOutcome.BREAKEVEN -> entry.realizedRMultiple > 0.05
        TradeOutcome.MANUALLY_CLOSED -> entry.realizedRMultiple > 0.05
        else -> false
    }

    private fun isLoss(entry: JournalEntry): Boolean = when (entry.outcome) {
        TradeOutcome.SL_HIT -> !(entry.tp1Hit || entry.tp2Hit) || entry.realizedRMultiple < -0.05
        TradeOutcome.MANUALLY_CLOSED -> entry.realizedRMultiple < -0.05
        else -> false
    }

    private fun isBreakeven(entry: JournalEntry): Boolean = when (entry.outcome) {
        TradeOutcome.BREAKEVEN -> entry.realizedRMultiple in -0.05..0.05
        TradeOutcome.SL_HIT -> (entry.tp1Hit || entry.tp2Hit) && entry.realizedRMultiple in -0.05..0.05
        TradeOutcome.MANUALLY_CLOSED -> entry.realizedRMultiple in -0.05..0.05
        else -> false
    }

    private fun buildPeriodBreakdown(
        closedExecuted: List<JournalEntry>,
        period: ReportPeriod
    ): List<PeriodBreakdownRow> {
        if (closedExecuted.isEmpty()) return emptyList()
        val pattern = when (period) {
            ReportPeriod.ALL -> "yyyy-MM"
            ReportPeriod.DAILY -> "yyyy-MM-dd"
            ReportPeriod.WEEKLY -> "yyyy-'W'ww"
            ReportPeriod.MONTHLY -> "yyyy-MM"
        }
        val fmt = SimpleDateFormat(pattern, Locale.US).apply {
            timeZone = TimeZone.getTimeZone("UTC")
        }
        return closedExecuted
            .groupBy { fmt.format(Date(it.closedAtMs ?: it.createdAtMs)) }
            .entries
            .sortedByDescending { it.key }
            .map { (label, trades) ->
                val w = trades.count { isWin(it) }
                val l = trades.count { isLoss(it) }
                val b = trades.count { isBreakeven(it) }
                val wr = if (trades.isNotEmpty()) (w.toDouble() / trades.size) * 100.0 else 0.0
                PeriodBreakdownRow(
                    periodLabel = label,
                    executedTrades = trades.size,
                    wins = w,
                    losses = l,
                    breakevens = b,
                    winRatePercent = wr,
                    netR = trades.sumOf { it.realizedRMultiple }
                )
            }
    }

    fun exportCsv(entries: List<JournalEntry>): String {
        val header = "id,signalId,symbol,direction,wasExecuted,plannedEntry,actualEntry,stopLoss,tp1,tp2,tp3,actualExit,outcome,plannedRR,realizedR,strategy,score,timeframe,createdAtMs,entryActivatedAtMs,outcomeTimestampMs,closedAtMs,verificationNote,notes"
        val rows = entries.map { e ->
            val safeNotes = "\"" + e.notes.replace("\"", "\"\"") + "\""
            val safeStrat = "\"" + e.strategy.replace("\"", "\"\"") + "\""
            val safeNoteVer = "\"" + (e.outcomeVerificationNote ?: "").replace("\"", "\"\"") + "\""
            listOf(
                e.id,
                e.signalId.orEmpty(),
                e.symbol,
                e.direction.name,
                e.wasExecuted.toString(),
                e.plannedEntry.toString(),
                e.actualEntry?.toString().orEmpty(),
                e.stopLoss.toString(),
                e.tp1.toString(),
                e.tp2.toString(),
                e.tp3.toString(),
                e.actualExitPrice?.toString().orEmpty(),
                e.outcome.name,
                String.format(Locale.US, "%.2f", e.riskRewardPlanned),
                String.format(Locale.US, "%.2f", e.realizedRMultiple),
                safeStrat,
                e.score.toString(),
                e.timeframe,
                e.createdAtMs.toString(),
                e.entryActivatedAtMs?.toString().orEmpty(),
                e.outcomeTimestampMs?.toString().orEmpty(),
                e.closedAtMs?.toString().orEmpty(),
                safeNoteVer,
                safeNotes
            ).joinToString(",")
        }
        return (listOf(header) + rows).joinToString("\n")
    }
}
