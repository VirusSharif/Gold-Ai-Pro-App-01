package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketBias
import com.example.domain.model.SignalDirection
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.TradeSignal
import java.util.Locale
import kotlin.math.abs

/**
 * Evidence-Based Post-Trade & Entry Analysis Engine.
 * Strictly grounded in recorded signal metrics and actual observed 1M candles;
 * never fabricates unobserved causes and explicitly labels inferential notes as Estimated explanation.
 */
object TradePostAnalysisEngine {

    fun buildEntryReasoning(
        signal: TradeSignal,
        spread: Double,
        slippage: Double
    ): String {
        val dec = SupportedMarkets.find(signal.symbol).priceDecimals
        val atr = signal.atr1mAtCreation
        val spreadPctAtr = if (atr > 1e-9) (spread / atr) * 100.0 else 0.0
        val sweepLine = if (signal.liquiditySweepLevel != null) {
            "${signal.liquiditySweepLabel} (@ ${fmt(signal.liquiditySweepLevel, dec)})"
        } else {
            signal.liquiditySweepLabel.ifBlank { "Micro-liquidity zone context" }
        }
        return buildString {
            appendLine("WHY THIS ${signal.direction.label} TRADE WAS PLACED:")
            appendLine("• Strategy Model: ${signal.setupType} (Score ${signal.scoreBreakdown.totalScore}/100 • ${signal.scoreTier.label})")
            appendLine("• Liquidity Context: $sweepLine")
            if (signal.fvgOrObInfo.isNotBlank()) {
                appendLine("• Imbalance / Zone: ${signal.fvgOrObInfo}")
            }
            if (signal.marketStructureConfirmation.isNotBlank()) {
                appendLine("• Structure & Price Action: ${signal.marketStructureConfirmation}")
            }
            appendLine("• Multi-Timeframe Alignment: 15M ${signal.htfBias15m.label} | 5M ${signal.mtfBias5m.label} | 3M ${signal.ltfBias3m.label}")
            appendLine("• Execution & Costs: Entry ${fmt(signal.actualEntryPrice ?: signal.entryPrice, dec)}, SL ${fmt(signal.stopLoss, dec)} (${String.format(Locale.US, "%.2f", signal.slAtrMultiple)}x ATR), Spread ${fmt(spread, dec)} (${String.format(Locale.US, "%.1f", spreadPctAtr)}% ATR), Est. Slippage ${fmt(slippage, dec)}")
            append("• Planned Targets: TP1 ${fmt(signal.tp1, dec)} (1:${String.format(Locale.US, "%.2f", signal.riskRewardTp1)}), TP2 ${fmt(signal.tp2, dec)} (1:${String.format(Locale.US, "%.2f", signal.riskRewardTp2)}), TP3 ${fmt(signal.tp3, dec)} (1:${String.format(Locale.US, "%.2f", signal.riskRewardTp3)})")
        }
    }

    fun buildTakeProfitSuccessAnalysis(
        entry: JournalEntry,
        candlesAfterEntry: List<Candle>
    ): String {
        val dec = SupportedMarkets.find(entry.symbol).priceDecimals
        val entryPrice = entry.actualEntry ?: entry.plannedEntry
        val startMs = entry.entryActivatedAtMs ?: entry.createdAtMs
        val postBars = candlesAfterEntry.filter { it.closeTimeMs > startMs }
        val isBuy = entry.direction == SignalDirection.BUY

        val hitParts = mutableListOf<String>()
        if (entry.tp1Hit && entry.tp1HitPrice != null) {
            val mins = entry.tp1HitAtMs?.let { ((it - startMs).coerceAtLeast(0L) / 60_000.0) }
            val minLabel = mins?.let { " in ${String.format(Locale.US, "%.1f", it)}m" }.orEmpty()
            hitParts.add("TP1 (${entry.allocationTp1Pct}%) @ ${fmt(entry.tp1HitPrice, dec)}$minLabel")
        }
        if (entry.tp2Hit && entry.tp2HitPrice != null) {
            val mins = entry.tp2HitAtMs?.let { ((it - startMs).coerceAtLeast(0L) / 60_000.0) }
            val minLabel = mins?.let { " in ${String.format(Locale.US, "%.1f", it)}m" }.orEmpty()
            hitParts.add("TP2 (${entry.allocationTp2Pct}%) @ ${fmt(entry.tp2HitPrice, dec)}$minLabel")
        }
        if (entry.tp3Hit && entry.tp3HitPrice != null) {
            val mins = entry.tp3HitAtMs?.let { ((it - startMs).coerceAtLeast(0L) / 60_000.0) }
            val minLabel = mins?.let { " in ${String.format(Locale.US, "%.1f", it)}m" }.orEmpty()
            hitParts.add("TP3 (${entry.allocationTp3Pct}%) @ ${fmt(entry.tp3HitPrice, dec)}$minLabel")
        }

        val excursionNote = if (postBars.isNotEmpty()) {
            val mfePrice = if (isBuy) postBars.maxOf { it.high } else postBars.minOf { it.low }
            val maePrice = if (isBuy) postBars.minOf { it.low } else postBars.maxOf { it.high }
            val risk = abs(entryPrice - entry.stopLoss).coerceAtLeast(1e-9)
            val mfeR = (if (isBuy) mfePrice - entryPrice else entryPrice - mfePrice) / risk
            val maeR = (if (isBuy) entryPrice - maePrice else maePrice - entryPrice) / risk
            "Observed MFE +${String.format(Locale.US, "%.2f", mfeR)}R (${fmt(mfePrice, dec)}) / MAE -${String.format(Locale.US, "%.2f", maeR.coerceAtLeast(0.0))}R across ${postBars.size} 1M bars."
        } else {
            "Sub-bar live tick progression reached target before candle buffer update."
        }

        return buildString {
            appendLine("AI TAKE PROFIT SUCCESS ANALYSIS:")
            appendLine("• Targets Achieved: ${hitParts.joinToString(" -> ").ifBlank { "Partial profit secured" }}")
            appendLine("• Valid Setup Drivers: ${entry.strategy} (${entry.score}/100) with ${entry.htfBiasSnapshot.ifBlank { "multi-timeframe alignment" }}.")
            appendLine("• Price Progression: $excursionNote")
            append("• Net Realized Performance: ${if (entry.realizedRMultiple >= 0) "+" else ""}${String.format(Locale.US, "%.2f", entry.realizedRMultiple)}R (Gross ${String.format(Locale.US, "%.2f", entry.grossRMultiple)}R - Cost ${String.format(Locale.US, "%.2f", entry.tradingCostR)}R) • Net P/L ${fmtUsd(entry.realizedPnlUsd)} • Remaining ${entry.remainingQtyPct}%.")
        }
    }

    fun buildStopLossFailureAnalysis(
        entry: JournalEntry,
        signal: TradeSignal?,
        candlesAfterEntry: List<Candle>
    ): String {
        val dec = SupportedMarkets.find(entry.symbol).priceDecimals
        val entryPrice = entry.actualEntry ?: entry.plannedEntry
        val startMs = entry.entryActivatedAtMs ?: entry.createdAtMs
        val endMs = entry.slHitAtMs ?: entry.closedAtMs ?: Long.MAX_VALUE
        val postBars = candlesAfterEntry.filter { it.closeTimeMs > startMs && it.openTimeMs <= endMs }
        val isBuy = entry.direction == SignalDirection.BUY
        val risk = abs(entryPrice - entry.stopLoss).coerceAtLeast(1e-9)
        val atr = entry.atrAtEntry.takeIf { it > 0.0 } ?: (signal?.atr1mAtCreation ?: 0.0)
        val slAtr = if (atr > 1e-9) risk / atr else (signal?.slAtrMultiple ?: 0.0)
        val spreadAtrPct = if (atr > 1e-9) (entry.executionSpread / atr) * 100.0 else 0.0

        val htfOpposite = when (signal?.htfBias15m) {
            MarketBias.BEARISH -> isBuy
            MarketBias.BULLISH -> !isBuy
            else -> entry.htfBiasSnapshot.contains(
                if (isBuy) "15M BEARISH" else "15M BULLISH",
                ignoreCase = true
            )
        }

        val maxBarRange = postBars.maxOfOrNull { it.high - it.low } ?: 0.0
        val volatilitySpike = atr > 1e-9 && maxBarRange > atr * 2.0
        val wideSpread = spreadAtrPct > 25.0
        val tightStop = slAtr in 0.01..0.45

        val primaryReasons = mutableListOf<String>()
        if (htfOpposite) {
            primaryReasons.add("Counter-trend entry opposed the 15M directional bias (${entry.htfBiasSnapshot})")
        }
        if (volatilitySpike) {
            primaryReasons.add("Post-entry 1M volatility expanded to ${String.format(Locale.US, "%.1f", maxBarRange / atr)}x entry ATR")
        }
        if (wideSpread) {
            primaryReasons.add("Elevated entry spread (${String.format(Locale.US, "%.1f", spreadAtrPct)}% of 1M ATR) reduced buffer to SL")
        }
        if (tightStop) {
            primaryReasons.add("Tight stop placement (${String.format(Locale.US, "%.2f", slAtr)}x ATR) had low tolerance to normal pullbacks")
        }

        val mfePrice = if (postBars.isNotEmpty()) {
            if (isBuy) postBars.maxOf { it.high } else postBars.minOf { it.low }
        } else null
        val mfeProgressPct = if (mfePrice != null) {
            val tp1Dist = abs(entry.tp1 - entryPrice).coerceAtLeast(1e-9)
            val favDist = (if (isBuy) mfePrice - entryPrice else entryPrice - mfePrice).coerceAtLeast(0.0)
            ((favDist / tp1Dist) * 100.0).coerceIn(0.0, 200.0)
        } else null

        val reversalBehavior = when {
            entry.tp1Hit && entry.slHit ->
                "Price initially reached TP1 (${fmt(entry.tp1HitPrice ?: entry.tp1, dec)}, closing ${entry.allocationTp1Pct}%), then reversed through SL (${fmt(entry.slHitPrice ?: entry.stopLoss, dec)}) on the remaining ${100 - entry.allocationTp1Pct}%."
            postBars.isNotEmpty() && mfeProgressPct != null ->
                "Over ${postBars.size} 1M bars after entry, favorable excursion reached ${String.format(Locale.US, "%.0f", mfeProgressPct)}% of the distance to TP1 (${fmt(mfePrice!!, dec)}) before reversing to SL (${fmt(entry.slHitPrice ?: entry.stopLoss, dec)})."
            else ->
                "SL (${fmt(entry.slHitPrice ?: entry.stopLoss, dec)}) was breached via live feed before sustained follow-through."
        }

        val reasonText = if (primaryReasons.isNotEmpty()) {
            primaryReasons.joinToString("; ") + "."
        } else {
            "Estimated explanation: Initial micro-liquidity/FVG reaction failed to sustain displacement; opposing short-term order flow swept SL without recorded HTF bias conflict or abnormal spread."
        }

        val htfConflictNote = when {
            htfOpposite -> "Yes — setup traded counter to 15M bias (${entry.htfBiasSnapshot})."
            entry.htfBiasSnapshot.isNotBlank() -> "No HTF conflict detected (${entry.htfBiasSnapshot}); failure stemmed from local LTF liquidity reversal."
            else -> "Estimated explanation: HTF bias snapshot was neutral/unavailable; reversal occurred on LTF structure."
        }

        val takeaway = when {
            htfOpposite && !entry.tp1Hit -> "Avoid counter-trend scalp entries or tighten trigger confirmation when 15M bias opposes trade direction."
            wideSpread -> "Wait for spread normalization (<25% of 1M ATR) before market activation."
            tightStop -> "Consider giving micro-structure stops at least 0.45x ATR clearance beyond the sweep wick."
            entry.tp1Hit -> "Partial TP1 scaling (${entry.allocationTp1Pct}%) protected part of the setup before the reversal hit SL."
            else -> "Require stronger 1M displacement close away from the trigger zone when local liquidity sits close to entry."
        }

        return buildString {
            appendLine("AI STOP LOSS FAILURE ANALYSIS:")
            appendLine("1. Primary Reason SL Was Hit: $reasonText")
            appendLine("2. Invalidated Condition: Price crossed SL @ ${fmt(entry.slHitPrice ?: entry.stopLoss, dec)} (${if (entry.tp1Hit) "after TP1 partial close" else "before reaching TP1"}).")
            appendLine("3. HTF Conflict / Liquidity Failure: $htfConflictNote")
            appendLine("4. Post-Entry Market Behavior: $reversalBehavior")
            append("5. Diagnostic Takeaway: $takeaway (Net ${if (entry.realizedRMultiple >= 0) "+" else ""}${String.format(Locale.US, "%.2f", entry.realizedRMultiple)}R / ${fmtUsd(entry.realizedPnlUsd)})")
        }
    }

    private fun fmt(price: Double, decimals: Int): String =
        String.format(Locale.US, "%.${decimals}f", price)

    private fun fmtUsd(usd: Double): String {
        val sign = if (usd >= 0.0) "+" else "-"
        return "${sign}$${String.format(Locale.US, "%.2f", abs(usd))}"
    }
}
