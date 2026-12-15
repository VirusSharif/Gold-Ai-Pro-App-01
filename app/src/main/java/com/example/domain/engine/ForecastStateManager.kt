package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.ConfidenceLevel
import com.example.domain.model.ForecastRecordStatus
import com.example.domain.model.MarketBias
import com.example.domain.model.MarketForecast
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max

/**
 * Manages continuous MarketForecast updates while preserving immutable historical records.
 *
 * Key invariants:
 * - Never randomly flickers or rewrites historical forecast predictions on minor price noise.
 * - Preserves original targets, SL, direction, and calibrated probabilities in archived records.
 * - Creates a traceable new revision (`revisionNumber + 1`, `previousForecastId`, `revisionReason`)
 *   ONLY when genuine liquidity sweeps, structure shifts (BOS/CHoCH/MSS), volatility/regime shifts,
 *   directional probability shifts, or target/invalidation events occur.
 */
class ForecastStateManager {

    data class ReconciliationResult(
        val activeForecast: MarketForecast,
        val history: List<MarketForecast>,
        val changedRecords: List<MarketForecast>
    )

    private val activeBySymbol = mutableMapOf<String, MarketForecast>()
    private val historyBySymbol = mutableMapOf<String, MutableList<MarketForecast>>()

    fun getActiveForecast(symbol: String): MarketForecast? = activeBySymbol[symbol]

    fun getHistory(symbol: String): List<MarketForecast> = historyBySymbol[symbol]?.toList().orEmpty()

    fun restoreHistory(symbol: String, forecasts: List<MarketForecast>) {
        if (forecasts.isEmpty()) return
        val sorted = forecasts.sortedWith(compareByDescending<MarketForecast> { it.createdAtMs }.thenByDescending { it.revisionNumber })
        val existing = historyBySymbol.getOrPut(symbol) { mutableListOf() }
        sorted.forEach { item ->
            if (existing.none { it.id == item.id }) {
                existing.add(item)
            }
        }
        existing.sortWith(compareByDescending<MarketForecast> { it.createdAtMs }.thenByDescending { it.revisionNumber })
        if (existing.size > MAX_HISTORY_PER_SYMBOL) {
            historyBySymbol[symbol] = existing.take(MAX_HISTORY_PER_SYMBOL).toMutableList()
        }
        if (activeBySymbol[symbol] == null) {
            val activeCandidate = existing.firstOrNull { !it.status.isTerminal } ?: existing.firstOrNull()
            if (activeCandidate != null) {
                activeBySymbol[symbol] = activeCandidate
            }
        }
    }

    fun reconcile(
        symbol: String,
        candidate: MarketForecast,
        latestExecCandle: Candle?,
        nowMs: Long = candidate.createdAtMs
    ): ReconciliationResult {
        val history = historyBySymbol.getOrPut(symbol) { mutableListOf() }
        val prev = activeBySymbol[symbol]

        if (prev == null) {
            activeBySymbol[symbol] = candidate
            prependToHistory(history, candidate)
            return ReconciliationResult(
                activeForecast = candidate,
                history = history.toList(),
                changedRecords = listOf(candidate)
            )
        }

        val evaluatedPrev = evaluateForecastLifecycleOnCandle(prev, latestExecCandle, nowMs)
        val triggerReason = detectRevisionTrigger(evaluatedPrev, candidate, nowMs)

        if (triggerReason == null) {
            // Preserve original prediction without flickering; only keep target/exhaustion monitoring current
            val refreshedRevZone = if (evaluatedPrev.reversalZone != null && candidate.reversalZone != null) {
                val liveDeveloping = candidate.reversalZone.isDevelopingReversal
                if (liveDeveloping != evaluatedPrev.reversalZone.isDevelopingReversal) {
                    evaluatedPrev.reversalZone.copy(
                        isDevelopingReversal = liveDeveloping,
                        developingNote = candidate.reversalZone.developingNote
                    )
                } else {
                    evaluatedPrev.reversalZone
                }
            } else evaluatedPrev.reversalZone

            val kept = evaluatedPrev.copy(
                updatedAtMs = nowMs,
                reversalZone = refreshedRevZone
            )
            activeBySymbol[symbol] = kept
            replaceInHistory(history, kept)
            val changed = if (kept != prev) listOf(kept) else emptyList()
            return ReconciliationResult(
                activeForecast = kept,
                history = history.toList(),
                changedRecords = changed
            )
        }

        // Genuine trigger occurred -> archive previous forecast immutably and create next revision
        val archivedPrev = if (evaluatedPrev.status == ForecastRecordStatus.ACTIVE) {
            evaluatedPrev.copy(
                status = ForecastRecordStatus.REVISED,
                updatedAtMs = nowMs
            )
        } else {
            evaluatedPrev.copy(updatedAtMs = nowMs)
        }
        replaceInHistory(history, archivedPrev)

        val nextRevision = candidate.copy(
            revisionNumber = prev.revisionNumber + 1,
            previousForecastId = prev.id,
            revisionReason = triggerReason
        )
        activeBySymbol[symbol] = nextRevision
        prependToHistory(history, nextRevision)

        return ReconciliationResult(
            activeForecast = nextRevision,
            history = history.toList(),
            changedRecords = listOf(archivedPrev, nextRevision)
        )
    }

    fun monitorWithLiveTick(
        symbol: String,
        livePrice: Double,
        nowMs: Long = System.currentTimeMillis()
    ): MarketForecast? {
        val current = activeBySymbol[symbol] ?: return null
        if (livePrice <= 0.0 || current.status.isTerminal || nowMs <= current.createdAtMs) {
            return current
        }

        var nextStatus = current.status
        var tp1Ts = current.target1ReachedAtMs
        var tp2Ts = current.target2ReachedAtMs
        var tp3Ts = current.target3ReachedAtMs
        var invTs = current.invalidatedAtMs

        val isBuy = current.predictedDirection == MarketBias.BULLISH
        val isSell = current.predictedDirection == MarketBias.BEARISH

        if (isBuy || isSell) {
            val invLevel = current.plannedStopLoss ?: current.structuralInvalidationLevel
            val invalidated = invLevel != null && if (isBuy) livePrice <= invLevel else livePrice >= invLevel
            if (invalidated && tp1Ts == null) {
                nextStatus = ForecastRecordStatus.INVALIDATED
                invTs = nowMs
            } else {
                val tp1 = current.target1
                val tp2 = current.target2
                val tp3 = current.target3
                if (tp1 != null && tp1Ts == null && (if (isBuy) livePrice >= tp1 else livePrice <= tp1)) {
                    tp1Ts = nowMs
                    if (nextStatus == ForecastRecordStatus.ACTIVE) nextStatus = ForecastRecordStatus.TARGET_1_REACHED
                }
                if (tp2 != null && tp2Ts == null && (if (isBuy) livePrice >= tp2 else livePrice <= tp2)) {
                    tp2Ts = nowMs
                    nextStatus = ForecastRecordStatus.TARGET_2_REACHED
                }
                if (tp3 != null && tp3Ts == null && (if (isBuy) livePrice >= tp3 else livePrice <= tp3)) {
                    tp3Ts = nowMs
                    nextStatus = ForecastRecordStatus.TARGET_3_REACHED
                }
            }
        }

        val rz = current.reversalZone
        val updatedRz = if (rz != null) {
            val atr = current.mathMetrics.atr1m.coerceAtLeast(1e-8)
            val insideZone = livePrice in (rz.zoneLow - atr * 0.25)..(rz.zoneHigh + atr * 0.25)
            if (insideZone && !rz.isDevelopingReversal) {
                rz.copy(
                    developingNote = "LIVE: Price reached potential reversal zone (${formatPrice(rz.zoneLow, symbol)}–${formatPrice(rz.zoneHigh, symbol)}); watch for rejection or continuation absorption."
                )
            } else rz
        } else null

        if (nextStatus == current.status && tp1Ts == current.target1ReachedAtMs &&
            tp2Ts == current.target2ReachedAtMs && tp3Ts == current.target3ReachedAtMs &&
            invTs == current.invalidatedAtMs && updatedRz == current.reversalZone
        ) {
            return current
        }

        val updated = current.copy(
            status = nextStatus,
            updatedAtMs = nowMs,
            target1ReachedAtMs = tp1Ts,
            target2ReachedAtMs = tp2Ts,
            target3ReachedAtMs = tp3Ts,
            invalidatedAtMs = invTs,
            reversalZone = updatedRz
        )
        activeBySymbol[symbol] = updated
        historyBySymbol[symbol]?.let { replaceInHistory(it, updated) }
        return updated
    }

    private fun evaluateForecastLifecycleOnCandle(
        forecast: MarketForecast,
        candle: Candle?,
        nowMs: Long
    ): MarketForecast {
        if (forecast.status.isTerminal || candle == null) return forecast
        if (candle.closeTimeMs <= forecast.createdAtMs) return forecast

        var status = forecast.status
        var tp1Ts = forecast.target1ReachedAtMs
        var tp2Ts = forecast.target2ReachedAtMs
        var tp3Ts = forecast.target3ReachedAtMs
        var invTs = forecast.invalidatedAtMs

        val isBuy = forecast.predictedDirection == MarketBias.BULLISH
        val isSell = forecast.predictedDirection == MarketBias.BEARISH

        if (isBuy || isSell) {
            val sl = forecast.plannedStopLoss ?: forecast.structuralInvalidationLevel
            val slHit = sl != null && if (isBuy) candle.low <= sl else candle.high >= sl
            if (slHit && tp1Ts == null) {
                return forecast.copy(
                    status = ForecastRecordStatus.INVALIDATED,
                    updatedAtMs = nowMs,
                    invalidatedAtMs = candle.closeTimeMs
                )
            }
            forecast.target1?.let { tp1 ->
                if (tp1Ts == null && (if (isBuy) candle.high >= tp1 else candle.low <= tp1)) {
                    tp1Ts = candle.closeTimeMs
                    if (status == ForecastRecordStatus.ACTIVE) status = ForecastRecordStatus.TARGET_1_REACHED
                }
            }
            forecast.target2?.let { tp2 ->
                if (tp2Ts == null && (if (isBuy) candle.high >= tp2 else candle.low <= tp2)) {
                    tp2Ts = candle.closeTimeMs
                    status = ForecastRecordStatus.TARGET_2_REACHED
                }
            }
            forecast.target3?.let { tp3 ->
                if (tp3Ts == null && (if (isBuy) candle.high >= tp3 else candle.low <= tp3)) {
                    tp3Ts = candle.closeTimeMs
                    status = ForecastRecordStatus.TARGET_3_REACHED
                }
            }
        }

        val maxHorizonMs = max(forecast.expectedHorizonMaxMinutes, 20) * 60_000L
        if (status == ForecastRecordStatus.ACTIVE && (nowMs - forecast.createdAtMs) >= maxHorizonMs) {
            status = ForecastRecordStatus.EXPIRED
        }

        return forecast.copy(
            status = status,
            updatedAtMs = nowMs,
            target1ReachedAtMs = tp1Ts,
            target2ReachedAtMs = tp2Ts,
            target3ReachedAtMs = tp3Ts,
            invalidatedAtMs = invTs
        )
    }

    private fun detectRevisionTrigger(
        prev: MarketForecast,
        candidate: MarketForecast,
        nowMs: Long
    ): String? {
        if (prev.executionTimeframe != candidate.executionTimeframe) {
            return "Execution timeframe switched (${prev.executionTimeframe.label} -> ${candidate.executionTimeframe.label})"
        }
        if (prev.status == ForecastRecordStatus.INVALIDATED) {
            return "Previous forecast invalidated by structural breach"
        }
        if (prev.status == ForecastRecordStatus.EXPIRED) {
            return "Forecast horizon window elapsed — fresh reassessment"
        }
        if (prev.status == ForecastRecordStatus.TARGET_3_REACHED) {
            return "Full TP3 objective completed — projecting next market path"
        }
        if (prev.confidenceLevel == ConfidenceLevel.INSUFFICIENT_EVIDENCE &&
            candidate.confidenceLevel != ConfidenceLevel.INSUFFICIENT_EVIDENCE
        ) {
            return "Sufficient historical market structure collected"
        }

        val prevEv = prev.evidenceSnapshot
        val newEv = candidate.evidenceSnapshot

        if (newEv.lastSweepTimeMs != null && newEv.lastSweepTimeMs != prevEv.lastSweepTimeMs) {
            return "New ${newEv.lastSweepSide?.name ?: "liquidity"} sweep detected"
        }
        if (newEv.lastBreakTimeMs != null && newEv.lastBreakTimeMs != prevEv.lastBreakTimeMs) {
            val label = newEv.lastBreakType?.name?.replace("_", " ") ?: "structure shift"
            return "New $label confirmed"
        }

        val elapsedMs = nowMs - prev.createdAtMs
        if (prev.status == ForecastRecordStatus.TARGET_1_REACHED || prev.status == ForecastRecordStatus.TARGET_2_REACHED) {
            if (prev.predictedDirection != candidate.predictedDirection || elapsedMs >= 180_000L) {
                return "${prev.status.label} & market structure updated"
            }
        }

        val atrChangeRatio = if (prevEv.atrAtForecast > 1e-8) {
            abs(newEv.atrAtForecast - prevEv.atrAtForecast) / prevEv.atrAtForecast
        } else 0.0
        if (atrChangeRatio >= 0.35 && elapsedMs >= 60_000L) {
            return "Significant volatility shift (${String.format(Locale.US, "%.0f", atrChangeRatio * 100)}% ATR change)"
        }

        if (prev.mathMetrics.marketRegime != candidate.mathMetrics.marketRegime && elapsedMs >= 120_000L) {
            return "Market regime shifted (${prev.mathMetrics.marketRegime.label} -> ${candidate.mathMetrics.marketRegime.label})"
        }

        val probShift = abs(candidate.bullishContinuationProb - prev.bullishContinuationProb)
        if ((prev.predictedDirection != candidate.predictedDirection && newEv.directionMarginProb >= 0.14) ||
            (probShift >= 0.14 && elapsedMs >= 60_000L)
        ) {
            return "Material probability & displacement shift (${String.format(Locale.US, "%.0f", probShift * 100)}%)"
        }

        return null
    }

    private fun prependToHistory(history: MutableList<MarketForecast>, item: MarketForecast) {
        history.removeAll { it.id == item.id }
        history.add(0, item)
        while (history.size > MAX_HISTORY_PER_SYMBOL) {
            history.removeAt(history.lastIndex)
        }
    }

    private fun replaceInHistory(history: MutableList<MarketForecast>, updated: MarketForecast) {
        val idx = history.indexOfFirst { it.id == updated.id }
        if (idx >= 0) {
            history[idx] = updated
        } else {
            prependToHistory(history, updated)
        }
    }

    private fun formatPrice(price: Double, symbol: String): String =
        MicroSetupEvaluators.formatPrice(price, symbol)

    companion object {
        private const val MAX_HISTORY_PER_SYMBOL = 50
    }
}
