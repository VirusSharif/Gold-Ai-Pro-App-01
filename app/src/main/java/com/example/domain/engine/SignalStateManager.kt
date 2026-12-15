package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal

data class MarketExecutionTick(
    val timestampMs: Long,
    val price: Double,
    val bid: Double? = null,
    val ask: Double? = null
)

/**
 * Single Canonical Signal & Trade Outcome Controller.
 *
 * Guarantees:
 * - One immutable canonical signal per symbol (ID, Entry, SL, TP1, TP2, TP3 never mutate on chart TF change).
 * - Timeframe-independent execution: ONLY 1-minute candles or validated market ticks drive lifecycle transitions.
 *   Higher timeframes (5M, 15M, 30M, 1H, 4H, 1D) are strictly ignored for SL/TP evaluation.
 * - CONDITIONAL signals NEVER evaluate SL or TP before entry activation.
 * - Post-entry evaluation strictly requires timestamp > entryActivatedAtMs (pre-entry SL/TP touches ignored).
 * - Executable Bid/Ask side: BUY exits use Bid (entry uses Ask); SELL exits use Ask (entry uses Bid).
 * - Ambiguous post-entry candles crossing both SL & TP resolve via sub-bar ticks or mark AMBIGUOUS.
 * - Duplicate event timestamps are rejected; each signal reaches at most one final terminal outcome.
 */
class SignalStateManager(
    private val oppositeDirectionCooldownMs: Long = 180_000L,
    private val sameDirectionCooldownMs: Long = 60_000L,
    var moveSlToBreakevenAfterTp1: Boolean = false
) {

    private val lockedSignalsBySymbol = mutableMapOf<String, TradeSignal>()
    private val seenSignatures = mutableSetOf<String>()
    private val lastTickTimestampBySignalId = mutableMapOf<String, Long>()
    private val finalizedCandleTimeBySignalId = mutableMapOf<String, Long>()

    fun getLockedSignal(symbol: String): TradeSignal? = lockedSignalsBySymbol[symbol]

    fun clearSignal(symbol: String) {
        val removed = lockedSignalsBySymbol.remove(symbol)
        if (removed != null) {
            lastTickTimestampBySignalId.remove(removed.id)
            finalizedCandleTimeBySignalId.remove(removed.id)
        }
    }

    /**
     * Restores open paper-trading signals after app restart without overwriting live signals already in memory.
     */
    fun restoreSignals(signals: List<TradeSignal>) {
        signals.forEach { sig ->
            if (!sig.status.isTerminalOutcome) {
                seenSignatures.add(sig.setupSignature)
                if (!lockedSignalsBySymbol.containsKey(sig.symbol)) {
                    registerSignal(sig)
                }
            }
        }
    }

    /**
     * Registers a canonical signal directly (useful for restoring state or deterministic testing).
     */
    fun registerSignal(signal: TradeSignal): TradeSignal {
        val normalized = if (signal.status == SignalStatus.ACTIVE && signal.entryActivatedAtMs == null) {
            signal.copy(entryActivatedAtMs = signal.createdAtMs, actualEntryPrice = signal.actualEntryPrice ?: signal.entryPrice)
        } else signal
        lockedSignalsBySymbol[normalized.symbol] = normalized
        seenSignatures.add(normalized.setupSignature)
        return normalized
    }

    fun isChartDisplayable(signal: TradeSignal?): Boolean {
        if (signal == null) return false
        return signal.status != SignalStatus.INVALIDATED && signal.status != SignalStatus.EXPIRED
    }

    fun reconcile(
        symbol: String,
        engineResult: SignalEngineResult,
        latestExecutionM1Candle: Candle?,
        nowMs: Long = System.currentTimeMillis()
    ): SignalEngineResult {
        val currentLocked = lockedSignalsBySymbol[symbol]

        val updatedLocked = if (currentLocked != null) {
            evaluateM1CandleLifecycle(currentLocked, latestExecutionM1Candle, emptyList(), nowMs)
        } else null

        if (updatedLocked != null) {
            lockedSignalsBySymbol[symbol] = updatedLocked
        }

        // Preserve any non-terminal signal (CONDITIONAL, ACTIVE, TP1_HIT, TP2_HIT) across all timeframes
        val isStillOpen = updatedLocked != null && !updatedLocked.status.isTerminalOutcome
        if (isStillOpen) {
            val lockedSig = updatedLocked!!
            val bullSynced = if (lockedSig.direction == SignalDirection.BUY) {
                engineResult.bullishScenario?.copy(
                    state = com.example.domain.model.ProactiveSetupState.ACTIVE_SIGNAL,
                    plannedEntryPrice = lockedSig.entryPrice,
                    stopLoss = lockedSig.stopLoss,
                    tp1 = lockedSig.tp1,
                    tp2 = lockedSig.tp2,
                    tp3 = lockedSig.tp3,
                    riskRewardTp1 = lockedSig.riskRewardTp1,
                    riskRewardTp2 = lockedSig.riskRewardTp2,
                    riskRewardTp3 = lockedSig.riskRewardTp3,
                    slAtrMultiple = lockedSig.slAtrMultiple,
                    scoreBreakdown = lockedSig.scoreBreakdown.clamped(),
                    statusHeadline = "BUY ACTIVE (${lockedSig.status.label}) • ${lockedSig.setupType}",
                    isLockedFromActiveSignal = true
                )
            } else engineResult.bullishScenario
            val bearSynced = if (lockedSig.direction == SignalDirection.SELL) {
                engineResult.bearishScenario?.copy(
                    state = com.example.domain.model.ProactiveSetupState.ACTIVE_SIGNAL,
                    plannedEntryPrice = lockedSig.entryPrice,
                    stopLoss = lockedSig.stopLoss,
                    tp1 = lockedSig.tp1,
                    tp2 = lockedSig.tp2,
                    tp3 = lockedSig.tp3,
                    riskRewardTp1 = lockedSig.riskRewardTp1,
                    riskRewardTp2 = lockedSig.riskRewardTp2,
                    riskRewardTp3 = lockedSig.riskRewardTp3,
                    slAtrMultiple = lockedSig.slAtrMultiple,
                    scoreBreakdown = lockedSig.scoreBreakdown.clamped(),
                    statusHeadline = "SELL ACTIVE (${lockedSig.status.label}) • ${lockedSig.setupType}",
                    isLockedFromActiveSignal = true
                )
            } else engineResult.bearishScenario

            return engineResult.copy(
                activeSignal = lockedSig,
                bullishScenario = bullSynced,
                bearishScenario = bearSynced,
                scannerState = com.example.domain.model.ProactiveSetupState.ACTIVE_SIGNAL
            )
        }

        val candidate = engineResult.activeSignal
        if (candidate != null) {
            val isDuplicate = seenSignatures.contains(candidate.setupSignature)
            if (!isDuplicate) {
                val lastTerminalTime = updatedLocked?.invalidatedAtMs ?: updatedLocked?.outcomeTimestampMs
                val cooldownBlocked = lastTerminalTime != null && updatedLocked != null && (
                    (updatedLocked.direction != candidate.direction && (nowMs - lastTerminalTime) < oppositeDirectionCooldownMs) ||
                        (updatedLocked.direction == candidate.direction && (nowMs - lastTerminalTime) < sameDirectionCooldownMs)
                    )

                if (!cooldownBlocked) {
                    val registered = registerSignal(candidate)
                    return engineResult.copy(
                        activeSignal = registered,
                        scannerState = com.example.domain.model.ProactiveSetupState.ACTIVE_SIGNAL
                    )
                }
            }
        }

        return if (updatedLocked != null) {
            engineResult.copy(activeSignal = updatedLocked)
        } else {
            engineResult
        }
    }

    /**
     * Explicit entry activation for a CONDITIONAL signal at a verified post-creation timestamp.
     */
    fun activateConditionalEntry(
        symbol: String,
        activationTimeMs: Long,
        executionPrice: Double? = null
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (current.status != SignalStatus.CONDITIONAL) return current
        if (activationTimeMs < current.createdAtMs) return current
        if (activationTimeMs >= current.expiresAtMs) {
            val expired = current.copy(
                status = SignalStatus.EXPIRED,
                outcomeTimestampMs = activationTimeMs,
                outcomeSourceNote = "Conditional signal expired before activation"
            )
            lockedSignalsBySymbol[symbol] = expired
            return expired
        }
        val execPrice = executionPrice ?: current.entryPrice
        val activated = current.copy(
            status = SignalStatus.ACTIVE,
            entryActivatedAtMs = activationTimeMs,
            actualEntryPrice = execPrice,
            outcomeSourceNote = "Entry activated @ $execPrice"
        )
        lockedSignalsBySymbol[symbol] = activated
        lastTickTimestampBySignalId[activated.id] = activationTimeMs
        return activated
    }

    /**
     * Evaluates a live tick with Bid/Ask execution side awareness.
     * Enforces strictly post-creation (for CONDITIONAL) and post-activation (for ACTIVE) timestamps.
     */
    fun processTick(
        symbol: String,
        tick: MarketExecutionTick
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (current.status.isTerminalOutcome) return current

        // Duplicate / out-of-order tick protection
        val lastTs = lastTickTimestampBySignalId[current.id]
        if (lastTs != null && tick.timestampMs <= lastTs) {
            return current
        }
        lastTickTimestampBySignalId[current.id] = tick.timestampMs

        val isBuy = current.direction == SignalDirection.BUY
        val execEntryPrice = if (isBuy) (tick.ask ?: tick.price) else (tick.bid ?: tick.price)
        val execExitPrice = if (isBuy) (tick.bid ?: tick.price) else (tick.ask ?: tick.price)

        // 1. CONDITIONAL state: check expiration & entry activation ONLY; NEVER trigger SL or TP pre-entry!
        if (current.status == SignalStatus.CONDITIONAL) {
            if (tick.timestampMs <= current.createdAtMs) return current
            if (tick.timestampMs >= current.expiresAtMs) {
                val expired = current.copy(
                    status = SignalStatus.EXPIRED,
                    outcomeTimestampMs = tick.timestampMs,
                    outcomeSourceNote = "Conditional setup expired at ${tick.timestampMs}"
                )
                lockedSignalsBySymbol[symbol] = expired
                return expired
            }

            // Entry only activates if executable entry price reaches entry trigger on the valid side of SL
            val triggersEntry = if (isBuy) {
                execEntryPrice > current.stopLoss && execEntryPrice >= current.entryPrice * (1.0 - 1e-6)
            } else {
                execEntryPrice < current.stopLoss && execEntryPrice <= current.entryPrice * (1.0 + 1e-6)
            }

            if (triggersEntry) {
                val activated = current.copy(
                    status = SignalStatus.ACTIVE,
                    entryActivatedAtMs = tick.timestampMs,
                    actualEntryPrice = execEntryPrice,
                    outcomeSourceNote = "${if (isBuy) "Ask" else "Bid"} entry triggered @ $execEntryPrice"
                )
                lockedSignalsBySymbol[symbol] = activated
                return activated
            }
            return current
        }

        // 2. ACTIVE / TP1_HIT / TP2_HIT: evaluate SL and TP strictly AFTER entryActivatedAtMs
        val activatedAt = current.entryActivatedAtMs ?: return current
        if (tick.timestampMs <= activatedAt) {
            return current
        }

        val effectiveStop = if (moveSlToBreakevenAfterTp1 && current.tp1Hit) {
            current.actualEntryPrice ?: current.entryPrice
        } else {
            current.stopLoss
        }
        val slHit = if (isBuy) execExitPrice <= effectiveStop else execExitPrice >= effectiveStop
        if (slHit) {
            val updated = if (current.tp1Hit && moveSlToBreakevenAfterTp1) {
                current.copy(
                    status = SignalStatus.BREAKEVEN,
                    slHitPrice = effectiveStop,
                    slHitAtMs = tick.timestampMs,
                    outcomePrice = effectiveStop,
                    outcomeTimestampMs = tick.timestampMs,
                    outcomeSourceNote = "Protected breakeven after TP1"
                )
            } else {
                current.copy(
                    status = SignalStatus.STOP_LOSS_HIT,
                    invalidatedAtMs = tick.timestampMs,
                    invalidationReason = if (current.tp1Hit) {
                        "Post-TP1 SL hit on remaining position via ${if (isBuy) "Bid" else "Ask"} @ $execExitPrice"
                    } else {
                        "Post-entry SL hit via ${if (isBuy) "Bid" else "Ask"} @ $execExitPrice"
                    },
                    slHitPrice = execExitPrice,
                    slHitAtMs = tick.timestampMs,
                    outcomePrice = execExitPrice,
                    outcomeTimestampMs = tick.timestampMs,
                    outcomeSourceNote = "${if (isBuy) "Bid" else "Ask"} $execExitPrice hit SL"
                )
            }
            lockedSignalsBySymbol[symbol] = updated
            return updated
        }

        var tp1 = current.tp1Hit
        var tp2 = current.tp2Hit
        var tp3 = current.tp3Hit
        var tp1Price = current.tp1HitPrice
        var tp1Ts = current.tp1HitAtMs
        var tp2Price = current.tp2HitPrice
        var tp2Ts = current.tp2HitAtMs
        var tp3Price = current.tp3HitPrice
        var tp3Ts = current.tp3HitAtMs
        var hitPrice: Double? = current.outcomePrice
        var hitTs: Long? = current.outcomeTimestampMs

        if (isBuy) {
            if (!tp1 && execExitPrice >= current.tp1) {
                tp1 = true; tp1Price = execExitPrice; tp1Ts = tick.timestampMs
                hitPrice = execExitPrice; hitTs = tick.timestampMs
            }
            if (!tp2 && execExitPrice >= current.tp2) {
                tp2 = true; tp2Price = execExitPrice; tp2Ts = tick.timestampMs
                hitPrice = execExitPrice; hitTs = tick.timestampMs
            }
            if (!tp3 && execExitPrice >= current.tp3) {
                tp3 = true; tp3Price = execExitPrice; tp3Ts = tick.timestampMs
                hitPrice = execExitPrice; hitTs = tick.timestampMs
            }
        } else {
            if (!tp1 && execExitPrice <= current.tp1) {
                tp1 = true; tp1Price = execExitPrice; tp1Ts = tick.timestampMs
                hitPrice = execExitPrice; hitTs = tick.timestampMs
            }
            if (!tp2 && execExitPrice <= current.tp2) {
                tp2 = true; tp2Price = execExitPrice; tp2Ts = tick.timestampMs
                hitPrice = execExitPrice; hitTs = tick.timestampMs
            }
            if (!tp3 && execExitPrice <= current.tp3) {
                tp3 = true; tp3Price = execExitPrice; tp3Ts = tick.timestampMs
                hitPrice = execExitPrice; hitTs = tick.timestampMs
            }
        }

        val newStatus = when {
            tp3 -> SignalStatus.TP3_HIT
            tp2 -> SignalStatus.TP2_HIT
            tp1 -> SignalStatus.TP1_HIT
            else -> current.status
        }

        if (newStatus != current.status || tp1 != current.tp1Hit || tp2 != current.tp2Hit || tp3 != current.tp3Hit) {
            val updated = current.copy(
                status = newStatus,
                tp1Hit = tp1,
                tp2Hit = tp2,
                tp3Hit = tp3,
                tp1HitPrice = tp1Price,
                tp1HitAtMs = tp1Ts,
                tp2HitPrice = tp2Price,
                tp2HitAtMs = tp2Ts,
                tp3HitPrice = tp3Price,
                tp3HitAtMs = tp3Ts,
                outcomePrice = hitPrice,
                outcomeTimestampMs = hitTs,
                outcomeSourceNote = "${newStatus.label} via ${if (isBuy) "Bid" else "Ask"} @ $execExitPrice"
            )
            lockedSignalsBySymbol[symbol] = updated
            return updated
        }

        return current
    }

    /**
     * Evaluates a candlestick strictly on the 1-minute execution timeframe.
     * Any candle from another timeframe (5M, 15M, 30M, etc.) is NEVER used as execution truth.
     */
    fun processExecutionCandle(
        symbol: String,
        candle: Candle?,
        timeframe: Timeframe,
        fineTicksInCandle: List<MarketExecutionTick> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (candle == null || current.status.isTerminalOutcome) return current

        // Timeframe isolation: 30M / 15M / 5M candles must NEVER recalculate or trigger SL/TP!
        if (timeframe != Timeframe.M1) {
            return current
        }

        val updated = evaluateM1CandleLifecycle(current, candle, fineTicksInCandle, nowMs)
        lockedSignalsBySymbol[symbol] = updated
        return updated
    }

    /**
     * Explicit verification check when ONLY a coarse timeframe candle (e.g. 30M) is available
     * after entry activation and crosses SL/TP without 1M or tick history:
     * marks UNVERIFIED instead of fabricating a false SL or TP hit.
     */
    fun verifyCoarseTimeframeFallback(
        symbol: String,
        coarseCandle: Candle,
        timeframe: Timeframe
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (current.status.isTerminalOutcome || current.status == SignalStatus.CONDITIONAL) return current
        if (timeframe == Timeframe.M1) return processExecutionCandle(symbol, coarseCandle, timeframe)

        val activatedAt = current.entryActivatedAtMs ?: return current
        if (coarseCandle.closeTimeMs <= activatedAt) return current

        val isBuy = current.direction == SignalDirection.BUY
        val crossesSl = if (isBuy) coarseCandle.low <= current.stopLoss else coarseCandle.high >= current.stopLoss
        val crossesTp = if (isBuy) coarseCandle.high >= current.tp1 else coarseCandle.low <= current.tp1

        if (crossesSl || crossesTp) {
            val unverified = current.copy(
                status = SignalStatus.UNVERIFIED,
                outcomeTimestampMs = coarseCandle.closeTimeMs,
                outcomeSourceNote = "1M/tick execution data unavailable on ${timeframe.label} bar"
            )
            lockedSignalsBySymbol[symbol] = unverified
            return unverified
        }
        return current
    }

    private fun evaluateM1CandleLifecycle(
        signal: TradeSignal,
        candle: Candle?,
        fineTicksInCandle: List<MarketExecutionTick>,
        nowMs: Long
    ): TradeSignal {
        if (candle == null || signal.status.isTerminalOutcome) return signal

        // Duplicate finalized closed-candle guard
        val lastFinalized = finalizedCandleTimeBySignalId[signal.id]
        if (candle.isClosed && lastFinalized != null && candle.openTimeMs <= lastFinalized) {
            return signal
        }

        val isBuy = signal.direction == SignalDirection.BUY

        // 1. CONDITIONAL signal: NEVER trigger SL or TP before entry activation!
        if (signal.status == SignalStatus.CONDITIONAL) {
            // Ignore any candle that closed at or before signal creation
            if (candle.closeTimeMs <= signal.createdAtMs) return signal

            if (candle.closeTimeMs >= signal.expiresAtMs) {
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                return signal.copy(
                    status = SignalStatus.EXPIRED,
                    outcomeTimestampMs = candle.closeTimeMs,
                    outcomeSourceNote = "Expired before entry trigger"
                )
            }

            // Conditional confirmation requires candle touching entry AND closing in trade direction above/below SL
            val touchesEntry = candle.low <= signal.entryPrice && candle.high >= signal.entryPrice
            val directionalConfirm = if (isBuy) {
                candle.isClosed && candle.close > candle.open && candle.close > signal.stopLoss && touchesEntry
            } else {
                candle.isClosed && candle.close < candle.open && candle.close < signal.stopLoss && touchesEntry
            }

            if (directionalConfirm) {
                val activationTs = candle.closeTimeMs
                finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                lastTickTimestampBySignalId[signal.id] = activationTs
                return signal.copy(
                    status = SignalStatus.ACTIVE,
                    entryActivatedAtMs = activationTs,
                    actualEntryPrice = signal.entryPrice,
                    outcomeSourceNote = "1M entry confirmed @ ${signal.entryPrice}"
                )
            }
            return signal
        }

        // 2. ACTIVE / TP1_HIT / TP2_HIT: strictly require candle AFTER entry activation
        val activatedAt = signal.entryActivatedAtMs ?: return signal
        // Pre-entry historical candles (or partially overlapping candles before activation) cannot trigger SL/TP!
        if (candle.openTimeMs < activatedAt) {
            // If fine-grained ticks exist after activatedAt inside this partial candle, replay only those ticks!
            val postTicks = fineTicksInCandle
                .filter { it.timestampMs > activatedAt && it.timestampMs >= candle.openTimeMs && it.timestampMs <= candle.closeTimeMs }
                .sortedBy { it.timestampMs }
            if (postTicks.isNotEmpty()) {
                lockedSignalsBySymbol[signal.symbol] = signal
                var latest = signal
                for (t in postTicks) {
                    latest = processTick(signal.symbol, t) ?: latest
                    if (latest.status.isTerminalOutcome) break
                }
                return latest
            }
            return signal
        }

        val effectiveStop = if (moveSlToBreakevenAfterTp1 && signal.tp1Hit) {
            signal.actualEntryPrice ?: signal.entryPrice
        } else {
            signal.stopLoss
        }
        val slCrossed = if (isBuy) {
            ((candle.isClosed && candle.close <= effectiveStop) || candle.low <= effectiveStop)
        } else {
            ((candle.isClosed && candle.close >= effectiveStop) || candle.high >= effectiveStop)
        }

        val nextTpCrossed = if (isBuy) {
            (!signal.tp1Hit && candle.high >= signal.tp1) ||
                (signal.tp1Hit && !signal.tp2Hit && candle.high >= signal.tp2) ||
                (signal.tp2Hit && !signal.tp3Hit && candle.high >= signal.tp3)
        } else {
            (!signal.tp1Hit && candle.low <= signal.tp1) ||
                (signal.tp1Hit && !signal.tp2Hit && candle.low <= signal.tp2) ||
                (signal.tp2Hit && !signal.tp3Hit && candle.low <= signal.tp3)
        }

        // Ambiguous candle check: same 1M OHLC candle crosses both SL and next TP
        if (slCrossed && nextTpCrossed) {
            val postTicks = fineTicksInCandle
                .filter { it.timestampMs > activatedAt && it.timestampMs >= candle.openTimeMs && it.timestampMs <= candle.closeTimeMs }
                .sortedBy { it.timestampMs }
            if (postTicks.isNotEmpty()) {
                lockedSignalsBySymbol[signal.symbol] = signal
                var latest = signal
                for (t in postTicks) {
                    latest = processTick(signal.symbol, t) ?: latest
                    if (latest.status.isTerminalOutcome) break
                }
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                return latest
            }

            if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
            return signal.copy(
                status = SignalStatus.AMBIGUOUS,
                outcomeTimestampMs = candle.closeTimeMs,
                outcomeSourceNote = "Ambiguous 1M candle crossed both SL and TP without tick order"
            )
        }

        if (slCrossed) {
            if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
            if (moveSlToBreakevenAfterTp1 && signal.tp1Hit) {
                return signal.copy(
                    status = SignalStatus.BREAKEVEN,
                    slHitPrice = effectiveStop,
                    slHitAtMs = candle.closeTimeMs,
                    outcomePrice = effectiveStop,
                    outcomeTimestampMs = candle.closeTimeMs,
                    outcomeSourceNote = "Returned to entry breakeven after TP1"
                )
            }
            return signal.copy(
                status = SignalStatus.STOP_LOSS_HIT,
                invalidatedAtMs = candle.closeTimeMs,
                invalidationReason = if (signal.tp1Hit) {
                    "Post-TP1 Stop Loss breached on remaining position @ ${signal.stopLoss}"
                } else {
                    "Post-entry Stop Loss breached @ ${signal.stopLoss}"
                },
                slHitPrice = signal.stopLoss,
                slHitAtMs = candle.closeTimeMs,
                outcomePrice = signal.stopLoss,
                outcomeTimestampMs = candle.closeTimeMs,
                outcomeSourceNote = "Post-entry 1M bar breached SL"
            )
        }

        var tp1 = signal.tp1Hit
        var tp2 = signal.tp2Hit
        var tp3 = signal.tp3Hit
        var tp1Price = signal.tp1HitPrice
        var tp1Ts = signal.tp1HitAtMs
        var tp2Price = signal.tp2HitPrice
        var tp2Ts = signal.tp2HitAtMs
        var tp3Price = signal.tp3HitPrice
        var tp3Ts = signal.tp3HitAtMs
        var outPrice = signal.outcomePrice
        var outTs = signal.outcomeTimestampMs

        if (isBuy) {
            if (!tp1 && candle.high >= signal.tp1) {
                tp1 = true; tp1Price = signal.tp1; tp1Ts = candle.closeTimeMs
                outPrice = signal.tp1; outTs = candle.closeTimeMs
            }
            if (!tp2 && candle.high >= signal.tp2) {
                tp2 = true; tp2Price = signal.tp2; tp2Ts = candle.closeTimeMs
                outPrice = signal.tp2; outTs = candle.closeTimeMs
            }
            if (!tp3 && candle.high >= signal.tp3) {
                tp3 = true; tp3Price = signal.tp3; tp3Ts = candle.closeTimeMs
                outPrice = signal.tp3; outTs = candle.closeTimeMs
            }
        } else {
            if (!tp1 && candle.low <= signal.tp1) {
                tp1 = true; tp1Price = signal.tp1; tp1Ts = candle.closeTimeMs
                outPrice = signal.tp1; outTs = candle.closeTimeMs
            }
            if (!tp2 && candle.low <= signal.tp2) {
                tp2 = true; tp2Price = signal.tp2; tp2Ts = candle.closeTimeMs
                outPrice = signal.tp2; outTs = candle.closeTimeMs
            }
            if (!tp3 && candle.low <= signal.tp3) {
                tp3 = true; tp3Price = signal.tp3; tp3Ts = candle.closeTimeMs
                outPrice = signal.tp3; outTs = candle.closeTimeMs
            }
        }

        val newStatus = when {
            tp3 -> SignalStatus.TP3_HIT
            tp2 -> SignalStatus.TP2_HIT
            tp1 -> SignalStatus.TP1_HIT
            else -> SignalStatus.ACTIVE
        }

        if (candle.isClosed) {
            finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
        }

        return signal.copy(
            status = newStatus,
            tp1Hit = tp1,
            tp2Hit = tp2,
            tp3Hit = tp3,
            tp1HitPrice = tp1Price,
            tp1HitAtMs = tp1Ts,
            tp2HitPrice = tp2Price,
            tp2HitAtMs = tp2Ts,
            tp3HitPrice = tp3Price,
            tp3HitAtMs = tp3Ts,
            outcomePrice = outPrice,
            outcomeTimestampMs = outTs,
            outcomeSourceNote = if (newStatus != signal.status) "${newStatus.label} on post-entry 1M bar" else signal.outcomeSourceNote
        )
    }
}
