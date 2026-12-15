package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.EntryDirectionMode
import com.example.domain.model.EntryTriggerMethod
import com.example.domain.model.ProactiveSetupState
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal
import kotlin.math.abs

data class MarketExecutionTick(
    val timestampMs: Long,
    val price: Double,
    val bid: Double? = null,
    val ask: Double? = null
)

data class FeedHealthState(
    val isConnected: Boolean = true,
    val isStale: Boolean = false,
    val lastFeedTimestampMs: Long = 0L,
    val statusReason: String? = null
)

/**
 * Single Canonical Signal & Trade Outcome Controller.
 *
 * Guarantees:
 * - Reliable trade lifecycle: CONDITIONAL -> ENTRY_TRIGGERED -> ACTIVE ("EXECUTED") -> TP/SL HIT -> terminal CLOSED.
 * - Direction-aware entry validation supporting Pullback Limit & Breakout/Breakdown trigger modes.
 * - Respects configured EntryTriggerMethod (PRICE_TOUCH, CANDLE_CLOSE_CONFIRMATION, ZONE_REJECTION_CLOSE).
 * - Never executes just because current price is above/below entry without verifying the trigger condition.
 * - Duplicate execution prevention: once activated, entry triggers never re-fire.
 * - Historical candle isolation: bars closed at or before signal creation never trigger entries or SL/TP.
 * - Timeframe-independent execution: ONLY 1-minute candles or validated live ticks drive transitions.
 * - Stale/disconnected/missing data safety: pauses triggering cleanly without false fills.
 */
class SignalStateManager(
    private val oppositeDirectionCooldownMs: Long = 180_000L,
    private val sameDirectionCooldownMs: Long = 60_000L,
    var moveSlToBreakevenAfterTp1: Boolean = false,
    private val maxTickStalenessMs: Long = 120_000L
) {

    private val lockedSignalsBySymbol = mutableMapOf<String, TradeSignal>()
    private val seenSignatures = mutableSetOf<String>()
    private val lastTickTimestampBySignalId = mutableMapOf<String, Long>()
    private val finalizedCandleTimeBySignalId = mutableMapOf<String, Long>()
    private val feedHealthBySymbol = mutableMapOf<String, FeedHealthState>()

    fun getLockedSignal(symbol: String): TradeSignal? = lockedSignalsBySymbol[symbol]

    fun getFeedHealth(symbol: String): FeedHealthState = feedHealthBySymbol[symbol] ?: FeedHealthState()

    fun clearSignal(symbol: String) {
        val removed = lockedSignalsBySymbol.remove(symbol)
        if (removed != null) {
            lastTickTimestampBySignalId.remove(removed.id)
            finalizedCandleTimeBySignalId.remove(removed.id)
        }
    }

    /**
     * Updates live connection & freshness health for a symbol.
     * When disconnected or stale, evaluation pauses safely without false triggers and updates explanation.
     */
    fun setFeedHealth(
        symbol: String,
        isConnected: Boolean,
        isStale: Boolean,
        reason: String? = null,
        nowMs: Long = System.currentTimeMillis()
    ): TradeSignal? {
        val prevHealth = feedHealthBySymbol[symbol]
        val nextHealth = FeedHealthState(
            isConnected = isConnected,
            isStale = isStale,
            lastFeedTimestampMs = if (isConnected && !isStale) nowMs else (prevHealth?.lastFeedTimestampMs ?: 0L),
            statusReason = reason
        )
        feedHealthBySymbol[symbol] = nextHealth

        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (current.status.isTerminalOutcome) return current

        val paused = !isConnected || isStale
        val updatedExplanation = if (paused) {
            val detail = reason?.takeIf { it.isNotBlank() }
                ?: if (!isConnected) "WebSocket disconnected" else "Market price stream stale"
            "Feed paused ($detail) — holding ${current.status.label} safely until live quotes resume"
        } else if (current.isFeedStaleOrDisconnected) {
            buildDefaultExplanation(current)
        } else {
            current.statusExplanation
        }

        val updated = current.copy(
            isFeedStaleOrDisconnected = paused,
            lastFeedTimestampMs = if (!paused) nowMs else current.lastFeedTimestampMs,
            statusExplanation = updatedExplanation
        )
        lockedSignalsBySymbol[symbol] = updated
        return updated
    }

    /**
     * Updates the configured trigger method for any currently waiting CONDITIONAL/ENTRY_TRIGGERED signal.
     */
    fun updateConditionalTriggerMethod(symbol: String, method: EntryTriggerMethod): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (!current.status.isAwaitingExecution) return current
        val updated = current.copy(
            triggerMethod = method,
            statusExplanation = buildDefaultExplanation(current.copy(triggerMethod = method))
        )
        lockedSignalsBySymbol[symbol] = updated
        return updated
    }

    /**
     * Restores open or awaiting-execution signals after app restart without overwriting live signals already in memory.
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
        val normalized = when {
            signal.status == SignalStatus.ACTIVE && signal.entryActivatedAtMs == null ->
                signal.copy(
                    entryTriggeredAtMs = signal.entryTriggeredAtMs ?: signal.createdAtMs,
                    entryTriggerPrice = signal.entryTriggerPrice ?: signal.actualEntryPrice ?: signal.entryPrice,
                    entryActivatedAtMs = signal.createdAtMs,
                    actualEntryPrice = signal.actualEntryPrice ?: signal.entryPrice
                )
            signal.status == SignalStatus.ENTRY_TRIGGERED && signal.entryTriggeredAtMs == null ->
                signal.copy(
                    entryTriggeredAtMs = signal.createdAtMs,
                    entryTriggerPrice = signal.entryTriggerPrice ?: signal.entryPrice
                )
            else -> signal
        }.let { base ->
            if (base.statusExplanation.isBlank()) {
                base.copy(statusExplanation = buildDefaultExplanation(base))
            } else base
        }

        lockedSignalsBySymbol[normalized.symbol] = normalized
        seenSignatures.add(normalized.setupSignature)
        normalized.entryActivatedAtMs?.let { ts ->
            val prev = lastTickTimestampBySignalId[normalized.id] ?: Long.MIN_VALUE
            if (ts > prev) lastTickTimestampBySignalId[normalized.id] = ts
        }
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

        // Preserve any non-terminal signal (CONDITIONAL, ENTRY_TRIGGERED, ACTIVE, TP1_HIT, TP2_HIT) across all timeframes
        val isStillOpen = updatedLocked != null && !updatedLocked.status.isTerminalOutcome
        if (isStillOpen) {
            val lockedSig = updatedLocked!!
            val bullSynced = if (lockedSig.direction == SignalDirection.BUY) {
                engineResult.bullishScenario?.copy(
                    state = ProactiveSetupState.ACTIVE_SIGNAL,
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
                    statusHeadline = "BUY ${lockedSig.status.label} • ${lockedSig.setupType}",
                    isLockedFromActiveSignal = true
                )
            } else engineResult.bullishScenario
            val bearSynced = if (lockedSig.direction == SignalDirection.SELL) {
                engineResult.bearishScenario?.copy(
                    state = ProactiveSetupState.ACTIVE_SIGNAL,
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
                    statusHeadline = "SELL ${lockedSig.status.label} • ${lockedSig.setupType}",
                    isLockedFromActiveSignal = true
                )
            } else engineResult.bearishScenario

            return engineResult.copy(
                activeSignal = lockedSig,
                bullishScenario = bullSynced,
                bearishScenario = bearSynced,
                scannerState = ProactiveSetupState.ACTIVE_SIGNAL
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
                        scannerState = ProactiveSetupState.ACTIVE_SIGNAL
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
     * Explicit entry activation for a CONDITIONAL or ENTRY_TRIGGERED signal at a verified post-creation timestamp.
     * Prevents duplicate execution if already activated.
     */
    fun activateConditionalEntry(
        symbol: String,
        activationTimeMs: Long,
        executionPrice: Double? = null
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (!current.status.isAwaitingExecution) return current
        if (activationTimeMs < current.createdAtMs) return current
        if (activationTimeMs >= current.expiresAtMs) {
            val expired = current.copy(
                status = SignalStatus.EXPIRED,
                outcomeTimestampMs = activationTimeMs,
                outcomeSourceNote = "Conditional signal expired before activation",
                statusExplanation = "Setup expired at ${activationTimeMs} before confirmed entry execution."
            )
            lockedSignalsBySymbol[symbol] = expired
            return expired
        }
        val execPrice = executionPrice ?: current.entryTriggerPrice ?: current.entryPrice
        val trigTime = current.entryTriggeredAtMs ?: activationTimeMs
        val activated = current.copy(
            status = SignalStatus.ACTIVE,
            entryTriggeredAtMs = trigTime,
            entryTriggerPrice = current.entryTriggerPrice ?: execPrice,
            entryActivatedAtMs = activationTimeMs,
            actualEntryPrice = execPrice,
            outcomeSourceNote = "Entry executed @ $execPrice",
            statusExplanation = "Entry confirmed and EXECUTED @ ${formatPriceCompact(execPrice)} — tracking TP1/TP2/TP3 & SL"
        )
        lockedSignalsBySymbol[symbol] = activated
        lastTickTimestampBySignalId[activated.id] = activationTimeMs
        return activated
    }

    /**
     * Evaluates a live tick with Bid/Ask execution side awareness, direction-aware entry verification,
     * configured EntryTriggerMethod enforcement, and feed/staleness guards.
     */
    fun processTick(
        symbol: String,
        tick: MarketExecutionTick,
        nowMs: Long = tick.timestampMs
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (current.status.isTerminalOutcome) return current

        // Guard invalid or non-finite market data
        if (!tick.price.isFinite() || tick.price <= 0.0) {
            val paused = current.copy(
                isFeedStaleOrDisconnected = true,
                statusExplanation = "Invalid quote received — holding ${current.status.label} without executing"
            )
            lockedSignalsBySymbol[symbol] = paused
            return paused
        }

        // Feed disconnection / staleness guard
        val health = feedHealthBySymbol[symbol]
        if (health != null && (!health.isConnected || health.isStale)) {
            val paused = current.copy(
                isFeedStaleOrDisconnected = true,
                statusExplanation = "Paused: ${health.statusReason ?: "feed disconnected/stale"} — no triggers evaluated"
            )
            lockedSignalsBySymbol[symbol] = paused
            return paused
        }
        if (nowMs - tick.timestampMs > maxTickStalenessMs) {
            val staleSig = current.copy(
                isFeedStaleOrDisconnected = true,
                statusExplanation = "Paused: stale quote timestamp (> ${maxTickStalenessMs / 1000}s old)"
            )
            lockedSignalsBySymbol[symbol] = staleSig
            return staleSig
        }

        // Duplicate / out-of-order tick protection (prevents duplicate execution)
        val lastTs = lastTickTimestampBySignalId[current.id]
        if (lastTs != null && tick.timestampMs <= lastTs) {
            return current
        }
        lastTickTimestampBySignalId[current.id] = tick.timestampMs

        val isBuy = current.direction == SignalDirection.BUY
        val execEntryPrice = if (isBuy) (tick.ask ?: tick.price) else (tick.bid ?: tick.price)
        val execExitPrice = if (isBuy) (tick.bid ?: tick.price) else (tick.ask ?: tick.price)

        // 1. Awaiting execution (CONDITIONAL or ENTRY_TRIGGERED): NEVER mark SL/TP hit pre-entry!
        if (current.status.isAwaitingExecution) {
            if (tick.timestampMs <= current.createdAtMs) return current
            if (tick.timestampMs >= current.expiresAtMs) {
                val expired = current.copy(
                    status = SignalStatus.EXPIRED,
                    outcomeTimestampMs = tick.timestampMs,
                    outcomeSourceNote = "Conditional setup expired before execution",
                    statusExplanation = "Expired before ${current.triggerMethod.label} confirmation."
                )
                lockedSignalsBySymbol[symbol] = expired
                return expired
            }

            // If pre-entry SL is violated before execution is confirmed, keep pre-entry CONDITIONAL & wait cleanly
            val preEntrySlBreached = if (isBuy) execExitPrice <= current.stopLoss else execExitPrice >= current.stopLoss
            if (preEntrySlBreached) {
                val held = current.copy(
                    status = SignalStatus.CONDITIONAL,
                    entryTriggeredAtMs = null,
                    entryTriggerPrice = null,
                    lastFeedTimestampMs = tick.timestampMs,
                    isFeedStaleOrDisconnected = false,
                    statusExplanation = "SL level (${formatPriceCompact(current.stopLoss)}) breached pre-entry @ ${formatPriceCompact(execExitPrice)} — setup stays CONDITIONAL, waiting for valid trigger on right side of SL"
                )
                lockedSignalsBySymbol[symbol] = held
                return held
            }

            val dirMode = resolveDirectionMode(current)
            val touchEval = evaluateTickTouch(current, dirMode, execEntryPrice)

            // Step A: CONDITIONAL -> ENTRY_TRIGGERED once entry level/zone is validly touched/crossed
            if (current.status == SignalStatus.CONDITIONAL) {
                if (!touchEval.touched) {
                    val updated = current.copy(
                        lastFeedTimestampMs = tick.timestampMs,
                        isFeedStaleOrDisconnected = false,
                        statusExplanation = touchEval.waitingExplanation
                    )
                    lockedSignalsBySymbol[symbol] = updated
                    return updated
                }

                // Entry zone/price validly touched!
                return if (current.triggerMethod == EntryTriggerMethod.PRICE_TOUCH) {
                    val executed = current.copy(
                        status = SignalStatus.ACTIVE,
                        entryTriggeredAtMs = tick.timestampMs,
                        entryTriggerPrice = execEntryPrice,
                        entryActivatedAtMs = tick.timestampMs,
                        actualEntryPrice = execEntryPrice,
                        lastFeedTimestampMs = tick.timestampMs,
                        isFeedStaleOrDisconnected = false,
                        outcomeSourceNote = "${if (isBuy) "Ask" else "Bid"} price touch executed @ ${formatPriceCompact(execEntryPrice)}",
                        statusExplanation = "${current.direction.label} EXECUTED via Price Touch @ ${formatPriceCompact(execEntryPrice)} — live TP/SL tracking active"
                    )
                    lockedSignalsBySymbol[symbol] = executed
                    executed
                } else {
                    val triggered = current.copy(
                        status = SignalStatus.ENTRY_TRIGGERED,
                        entryTriggeredAtMs = tick.timestampMs,
                        entryTriggerPrice = execEntryPrice,
                        lastFeedTimestampMs = tick.timestampMs,
                        isFeedStaleOrDisconnected = false,
                        outcomeSourceNote = "Entry triggered @ ${formatPriceCompact(execEntryPrice)}; awaiting ${current.triggerMethod.label}",
                        statusExplanation = "ENTRY TRIGGERED @ ${formatPriceCompact(execEntryPrice)} (${dirMode.label}) — waiting for 1M candle close confirmation (${current.triggerMethod.shortLabel})"
                    )
                    lockedSignalsBySymbol[symbol] = triggered
                    triggered
                }
            }

            // Step B: Already ENTRY_TRIGGERED; tick updates context while waiting for 1M candle close confirmation
            if (current.status == SignalStatus.ENTRY_TRIGGERED) {
                if (current.triggerMethod == EntryTriggerMethod.PRICE_TOUCH) {
                    val executed = current.copy(
                        status = SignalStatus.ACTIVE,
                        entryActivatedAtMs = tick.timestampMs,
                        actualEntryPrice = execEntryPrice,
                        lastFeedTimestampMs = tick.timestampMs,
                        isFeedStaleOrDisconnected = false,
                        outcomeSourceNote = "Entry executed @ ${formatPriceCompact(execEntryPrice)}",
                        statusExplanation = "${current.direction.label} EXECUTED @ ${formatPriceCompact(execEntryPrice)} — tracking TP/SL"
                    )
                    lockedSignalsBySymbol[symbol] = executed
                    return executed
                }

                val updated = current.copy(
                    lastFeedTimestampMs = tick.timestampMs,
                    isFeedStaleOrDisconnected = false,
                    statusExplanation = "ENTRY TRIGGERED @ ${formatPriceCompact(current.entryTriggerPrice ?: current.entryPrice)} — live price ${formatPriceCompact(execEntryPrice)}; awaiting closed 1M confirmation candle"
                )
                lockedSignalsBySymbol[symbol] = updated
                return updated
            }
            return current
        }

        // 2. ACTIVE / TP1_HIT / TP2_HIT: evaluate SL and TP strictly AFTER entryActivatedAtMs (never re-trigger entry!)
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
                    lastFeedTimestampMs = tick.timestampMs,
                    isFeedStaleOrDisconnected = false,
                    outcomeSourceNote = "Protected breakeven after TP1",
                    statusExplanation = "CLOSED at Breakeven (${formatPriceCompact(effectiveStop)}) after TP1 protection"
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
                    lastFeedTimestampMs = tick.timestampMs,
                    isFeedStaleOrDisconnected = false,
                    outcomeSourceNote = "${if (isBuy) "Bid" else "Ask"} $execExitPrice hit SL",
                    statusExplanation = "CLOSED: Stop Loss hit @ ${formatPriceCompact(execExitPrice)}"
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
                lastFeedTimestampMs = tick.timestampMs,
                isFeedStaleOrDisconnected = false,
                outcomeSourceNote = "${newStatus.label} via ${if (isBuy) "Bid" else "Ask"} @ $execExitPrice",
                statusExplanation = "${newStatus.label} reached @ ${formatPriceCompact(execExitPrice)}"
            )
            lockedSignalsBySymbol[symbol] = updated
            return updated
        }

        val syncedMeta = current.copy(
            lastFeedTimestampMs = tick.timestampMs,
            isFeedStaleOrDisconnected = false
        )
        lockedSignalsBySymbol[symbol] = syncedMeta
        return syncedMeta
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
        nowMs: Long = candle?.closeTimeMs ?: System.currentTimeMillis()
    ): TradeSignal? {
        val current = lockedSignalsBySymbol[symbol] ?: return null
        if (current.status.isTerminalOutcome) return current

        // Timeframe isolation: 30M / 15M / 5M candles must NEVER recalculate or trigger SL/TP!
        if (timeframe != Timeframe.M1) {
            return current
        }

        // Missing or malformed candle safety
        if (candle == null || !isValidCandle(candle)) {
            val safe = current.copy(
                statusExplanation = if (candle == null) {
                    "Missing 1M execution candle — holding ${current.status.label} safely"
                } else {
                    "Malformed 1M candle ignored — holding ${current.status.label} safely"
                }
            )
            lockedSignalsBySymbol[symbol] = safe
            return safe
        }

        // Feed health safety (stale / disconnected WebSocket)
        val health = feedHealthBySymbol[symbol]
        if (health != null && (!health.isConnected || health.isStale)) {
            val paused = current.copy(
                isFeedStaleOrDisconnected = true,
                statusExplanation = "Paused (${health.statusReason ?: "feed disconnected/stale"}) — 1M execution paused safely"
            )
            lockedSignalsBySymbol[symbol] = paused
            return paused
        }
        if (!candle.isClosed && (nowMs - candle.closeTimeMs > maxTickStalenessMs)) {
            val stale = current.copy(
                isFeedStaleOrDisconnected = true,
                statusExplanation = "Stale unclosed 1M candle (> ${maxTickStalenessMs / 1000}s old) — holding ${current.status.label}"
            )
            lockedSignalsBySymbol[symbol] = stale
            return stale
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
        if (current.status.isTerminalOutcome || current.status.isAwaitingExecution) return current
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
                outcomeSourceNote = "1M/tick execution data unavailable on ${timeframe.label} bar",
                statusExplanation = "Marked UNVERIFIED: 1M execution data unavailable during ${timeframe.label} bar"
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
        if (candle == null || !isValidCandle(candle) || signal.status.isTerminalOutcome) return signal

        // Duplicate finalized closed-candle guard
        val lastFinalized = finalizedCandleTimeBySignalId[signal.id]
        if (candle.isClosed && lastFinalized != null && candle.openTimeMs <= lastFinalized) {
            return signal
        }

        val isBuy = signal.direction == SignalDirection.BUY

        // 1. Awaiting execution (CONDITIONAL or ENTRY_TRIGGERED): NEVER trigger SL or TP pre-entry!
        if (signal.status.isAwaitingExecution) {
            // Historical candle isolation: reject any candle that closed at or before signal creation
            if (candle.closeTimeMs <= signal.createdAtMs) return signal

            if (candle.closeTimeMs >= signal.expiresAtMs) {
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                return signal.copy(
                    status = SignalStatus.EXPIRED,
                    outcomeTimestampMs = candle.closeTimeMs,
                    outcomeSourceNote = "Expired before entry confirmation",
                    statusExplanation = "Setup expired before ${signal.triggerMethod.label} completed."
                )
            }

            val dirMode = resolveDirectionMode(signal)
            val touchEval = evaluateCandleTouch(signal, dirMode, candle)

            // Check if SL was violated before confirmed entry
            val slViolatedInBar = if (isBuy) candle.low <= signal.stopLoss else candle.high >= signal.stopLoss
            val closeViolatedSl = if (isBuy) candle.close <= signal.stopLoss else candle.close >= signal.stopLoss
            if (closeViolatedSl || (slViolatedInBar && !touchEval.touched)) {
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                return signal.copy(
                    status = SignalStatus.CONDITIONAL,
                    entryTriggeredAtMs = null,
                    entryTriggerPrice = null,
                    lastFeedTimestampMs = maxOf(signal.lastFeedTimestampMs ?: 0L, minOf(candle.closeTimeMs, nowMs)),
                    isFeedStaleOrDisconnected = false,
                    statusExplanation = "Pre-entry SL (${formatPriceCompact(signal.stopLoss)}) breached (close ${formatPriceCompact(candle.close)}) — stays CONDITIONAL until valid re-trigger"
                )
            }

            // Touch established either on this bar or on an earlier bar (ENTRY_TRIGGERED state)
            val wasPreviouslyTriggered = signal.status == SignalStatus.ENTRY_TRIGGERED && signal.entryTriggeredAtMs != null
            val hasEntryTouch = wasPreviouslyTriggered || touchEval.touched

            if (!hasEntryTouch) {
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                return signal.copy(
                    lastFeedTimestampMs = maxOf(signal.lastFeedTimestampMs ?: 0L, minOf(candle.closeTimeMs, nowMs)),
                    isFeedStaleOrDisconnected = false,
                    statusExplanation = touchEval.waitingExplanation
                )
            }

            val triggerTs = signal.entryTriggeredAtMs ?: minOf(candle.closeTimeMs, nowMs)
            val triggerPx = signal.entryTriggerPrice ?: touchEval.triggerPrice ?: signal.entryPrice

            // Method 1: PRICE_TOUCH executes immediately on verified touch (even intra-bar live WS candle)
            if (signal.triggerMethod == EntryTriggerMethod.PRICE_TOUCH) {
                val activationTs = candle.closeTimeMs
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                lastTickTimestampBySignalId[signal.id] = activationTs
                return signal.copy(
                    status = SignalStatus.ACTIVE,
                    entryTriggeredAtMs = triggerTs,
                    entryTriggerPrice = triggerPx,
                    entryActivatedAtMs = activationTs,
                    actualEntryPrice = triggerPx,
                    lastFeedTimestampMs = activationTs,
                    isFeedStaleOrDisconnected = false,
                    outcomeSourceNote = "1M price touch executed @ ${formatPriceCompact(triggerPx)}",
                    statusExplanation = "${signal.direction.label} EXECUTED via Price Touch @ ${formatPriceCompact(triggerPx)} — monitoring TP1/TP2/TP3 & SL"
                )
            }

            // If candle is still forming (not closed yet), move to ENTRY_TRIGGERED immediately so Position Box updates live
            if (!candle.isClosed) {
                return signal.copy(
                    status = SignalStatus.ENTRY_TRIGGERED,
                    entryTriggeredAtMs = triggerTs,
                    entryTriggerPrice = triggerPx,
                    lastFeedTimestampMs = nowMs,
                    isFeedStaleOrDisconnected = false,
                    outcomeSourceNote = "Entry zone touched @ ${formatPriceCompact(triggerPx)}; awaiting 1M candle close",
                    statusExplanation = "ENTRY TRIGGERED @ ${formatPriceCompact(triggerPx)} — waiting for 1M candle close confirmation (${signal.triggerMethod.shortLabel})"
                )
            }

            // Candle IS closed: check confirmation method!
            val confirmedOnClose = when (signal.triggerMethod) {
                EntryTriggerMethod.PRICE_TOUCH -> true
                EntryTriggerMethod.CANDLE_CLOSE_CONFIRMATION -> if (isBuy) {
                    candle.close >= signal.entryPrice * (1.0 - 1e-6) && candle.close > signal.stopLoss
                } else {
                    candle.close <= signal.entryPrice * (1.0 + 1e-6) && candle.close < signal.stopLoss
                }
                EntryTriggerMethod.ZONE_REJECTION_CLOSE -> {
                    val zLow = minOf(signal.entryZoneLow, signal.entryZoneHigh, signal.entryPrice)
                    val zHigh = maxOf(signal.entryZoneLow, signal.entryZoneHigh, signal.entryPrice)
                    if (isBuy) {
                        candle.close > candle.open && candle.close > signal.stopLoss && candle.close >= zLow * (1.0 - 1e-6)
                    } else {
                        candle.close < candle.open && candle.close < signal.stopLoss && candle.close <= zHigh * (1.0 + 1e-6)
                    }
                }
            }

            finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs

            if (confirmedOnClose) {
                val activationTs = candle.closeTimeMs
                lastTickTimestampBySignalId[signal.id] = activationTs
                val execFillPrice = candle.close

                return signal.copy(
                    status = SignalStatus.ACTIVE,
                    entryTriggeredAtMs = triggerTs,
                    entryTriggerPrice = triggerPx,
                    entryActivatedAtMs = activationTs,
                    actualEntryPrice = execFillPrice,
                    lastFeedTimestampMs = activationTs,
                    isFeedStaleOrDisconnected = false,
                    outcomeSourceNote = "1M ${signal.triggerMethod.label} confirmed @ ${formatPriceCompact(execFillPrice)} (close ${formatPriceCompact(candle.close)})",
                    statusExplanation = "${signal.direction.label} EXECUTED: ${signal.triggerMethod.label} confirmed on 1M close @ ${formatPriceCompact(candle.close)}"
                )
            }

            // Closed 1M bar touched zone (or was already ENTRY_TRIGGERED) but close did not confirm rejection/direction yet
            val closeMissDetail = when {
                isBuy && candle.close < signal.entryPrice ->
                    "1M closed @ ${formatPriceCompact(candle.close)} below entry ${formatPriceCompact(signal.entryPrice)}"
                !isBuy && candle.close > signal.entryPrice ->
                    "1M closed @ ${formatPriceCompact(candle.close)} above entry ${formatPriceCompact(signal.entryPrice)}"
                isBuy && candle.close <= candle.open ->
                    "1M closed bearish (${formatPriceCompact(candle.close)}) — needs bullish close"
                !isBuy && candle.close >= candle.open ->
                    "1M closed bullish (${formatPriceCompact(candle.close)}) — needs bearish close"
                else -> "1M close (${formatPriceCompact(candle.close)}) awaiting confirmation"
            }

            return signal.copy(
                status = SignalStatus.ENTRY_TRIGGERED,
                entryTriggeredAtMs = triggerTs,
                entryTriggerPrice = triggerPx,
                lastFeedTimestampMs = candle.closeTimeMs,
                isFeedStaleOrDisconnected = false,
                outcomeSourceNote = "Entry triggered @ ${formatPriceCompact(triggerPx)}; $closeMissDetail",
                statusExplanation = "ENTRY TRIGGERED @ ${formatPriceCompact(triggerPx)} — $closeMissDetail"
            )
        }

        // 2. ACTIVE / TP1_HIT / TP2_HIT: strictly require candle AFTER entry activation
        val activatedAt = signal.entryActivatedAtMs ?: return signal
        // Pre-entry historical candles (or partially overlapping candles before activation) cannot trigger SL/TP!
        if (candle.openTimeMs < activatedAt) {
            val postTicks = fineTicksInCandle
                .filter { it.timestampMs > activatedAt && it.timestampMs >= candle.openTimeMs && it.timestampMs <= candle.closeTimeMs }
                .sortedBy { it.timestampMs }
            if (postTicks.isNotEmpty()) {
                lockedSignalsBySymbol[signal.symbol] = signal
                var latest = signal
                for (t in postTicks) {
                    latest = processTick(signal.symbol, t, nowMs = t.timestampMs) ?: latest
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
                    latest = processTick(signal.symbol, t, nowMs = t.timestampMs) ?: latest
                    if (latest.status.isTerminalOutcome) break
                }
                if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
                return latest
            }

            if (candle.isClosed) finalizedCandleTimeBySignalId[signal.id] = candle.openTimeMs
            return signal.copy(
                status = SignalStatus.AMBIGUOUS,
                outcomeTimestampMs = candle.closeTimeMs,
                lastFeedTimestampMs = candle.closeTimeMs,
                outcomeSourceNote = "Ambiguous 1M candle crossed both SL and TP without tick order",
                statusExplanation = "AMBIGUOUS: single 1M bar crossed both SL and TP without tick sequence"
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
                    lastFeedTimestampMs = candle.closeTimeMs,
                    isFeedStaleOrDisconnected = false,
                    outcomeSourceNote = "Returned to entry breakeven after TP1",
                    statusExplanation = "CLOSED at Breakeven (${formatPriceCompact(effectiveStop)}) after TP1 hit"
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
                lastFeedTimestampMs = candle.closeTimeMs,
                isFeedStaleOrDisconnected = false,
                outcomeSourceNote = "Post-entry 1M bar breached SL",
                statusExplanation = "CLOSED: Stop Loss hit @ ${formatPriceCompact(signal.stopLoss)}"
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
            lastFeedTimestampMs = maxOf(signal.lastFeedTimestampMs ?: 0L, minOf(candle.closeTimeMs, nowMs)),
            isFeedStaleOrDisconnected = false,
            outcomeSourceNote = if (newStatus != signal.status) "${newStatus.label} on post-entry 1M bar" else signal.outcomeSourceNote,
            statusExplanation = if (newStatus != signal.status) {
                "${newStatus.label} achieved @ ${formatPriceCompact(outPrice ?: candle.close)}"
            } else signal.statusExplanation
        )
    }

    private data class TouchEvaluation(
        val touched: Boolean,
        val exactEntryCrossed: Boolean,
        val triggerPrice: Double?,
        val waitingExplanation: String
    )

    private fun resolveDirectionMode(signal: TradeSignal): EntryDirectionMode {
        if (signal.entryDirectionMode != EntryDirectionMode.AUTO) return signal.entryDirectionMode
        val refPrice = signal.marketPriceAtCreation
        val tol = abs(signal.entryPrice) * 1e-6
        return if (signal.direction == SignalDirection.BUY) {
            if (refPrice > signal.entryPrice + tol) EntryDirectionMode.PULLBACK_LIMIT else EntryDirectionMode.BREAKOUT_STOP
        } else {
            if (refPrice < signal.entryPrice - tol) EntryDirectionMode.PULLBACK_LIMIT else EntryDirectionMode.BREAKOUT_STOP
        }
    }

    private fun evaluateTickTouch(
        signal: TradeSignal,
        dirMode: EntryDirectionMode,
        execPrice: Double
    ): TouchEvaluation {
        val isBuy = signal.direction == SignalDirection.BUY
        val tol = abs(signal.entryPrice) * 1e-6
        val zLow = minOf(signal.entryZoneLow, signal.entryZoneHigh, signal.entryPrice)
        val zHigh = maxOf(signal.entryZoneLow, signal.entryZoneHigh, signal.entryPrice)
        val inZone = execPrice in (zLow - tol)..(zHigh + tol)

        val touched = when (dirMode) {
            EntryDirectionMode.PULLBACK_LIMIT -> if (isBuy) {
                // Price pulls DOWN to <= entry (or into zone) while remaining strictly above SL
                execPrice > signal.stopLoss && (execPrice <= zHigh + tol || execPrice <= signal.entryPrice + tol)
            } else {
                // Price pulls UP to >= entry (or into zone) while remaining strictly below SL
                execPrice < signal.stopLoss && (execPrice >= zLow - tol || execPrice >= signal.entryPrice - tol)
            }
            EntryDirectionMode.BREAKOUT_STOP, EntryDirectionMode.AUTO -> if (isBuy) {
                execPrice > signal.stopLoss && (execPrice >= signal.entryPrice - tol || inZone)
            } else {
                execPrice < signal.stopLoss && (execPrice <= signal.entryPrice + tol || inZone)
            }
        }

        val waitingMsg = if (touched) {
            "Entry zone touched @ ${formatPriceCompact(execPrice)}"
        } else {
            when (dirMode) {
                EntryDirectionMode.PULLBACK_LIMIT -> if (isBuy) {
                    "CONDITIONAL BUY Pullback: live ${formatPriceCompact(execPrice)} must pull back down to ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                } else {
                    "CONDITIONAL SELL Pullback: live ${formatPriceCompact(execPrice)} must pull back up to ${formatPriceCompact(signal.entryPrice)} (SL ${formatPriceCompact(signal.stopLoss)}, ${signal.triggerMethod.shortLabel})"
                }
                else -> if (isBuy) {
                    "CONDITIONAL BUY Trigger: live ${formatPriceCompact(execPrice)} below entry ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                } else {
                    "CONDITIONAL SELL Trigger: live ${formatPriceCompact(execPrice)} above entry ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                }
            }
        }

        return TouchEvaluation(
            touched = touched,
            exactEntryCrossed = inZone || (if (isBuy) execPrice >= signal.entryPrice else execPrice <= signal.entryPrice),
            triggerPrice = if (touched) execPrice else null,
            waitingExplanation = waitingMsg
        )
    }

    private fun evaluateCandleTouch(
        signal: TradeSignal,
        dirMode: EntryDirectionMode,
        candle: Candle
    ): TouchEvaluation {
        val isBuy = signal.direction == SignalDirection.BUY
        val tol = abs(signal.entryPrice) * 1e-6
        val zLow = minOf(signal.entryZoneLow, signal.entryZoneHigh, signal.entryPrice)
        val zHigh = maxOf(signal.entryZoneLow, signal.entryZoneHigh, signal.entryPrice)

        val exactEntryCrossed = candle.low <= signal.entryPrice + tol && candle.high >= signal.entryPrice - tol
        val overlapsEntryZone = candle.low <= zHigh + tol && candle.high >= zLow - tol

        val directionalCrossed = when (dirMode) {
            EntryDirectionMode.PULLBACK_LIMIT -> if (isBuy) {
                overlapsEntryZone || (candle.low <= zHigh + tol && candle.low > signal.stopLoss)
            } else {
                overlapsEntryZone || (candle.high >= zLow - tol && candle.high < signal.stopLoss)
            }
            EntryDirectionMode.BREAKOUT_STOP, EntryDirectionMode.AUTO -> if (isBuy) {
                overlapsEntryZone || (candle.high >= signal.entryPrice - tol && candle.close > signal.stopLoss)
            } else {
                overlapsEntryZone || (candle.low <= signal.entryPrice + tol && candle.close < signal.stopLoss)
            }
        }

        val waitingMsg = if (directionalCrossed) {
            "Entry zone touched on 1M candle (${formatPriceCompact(candle.low)}–${formatPriceCompact(candle.high)})"
        } else {
            when (dirMode) {
                EntryDirectionMode.PULLBACK_LIMIT -> if (isBuy) {
                    "CONDITIONAL BUY Pullback: price ${formatPriceCompact(candle.close)} hasn't retraced down into entry ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                } else {
                    "CONDITIONAL SELL Pullback: price ${formatPriceCompact(candle.close)} hasn't pulled back up into entry ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                }
                else -> if (isBuy) {
                    "CONDITIONAL BUY: 1M close ${formatPriceCompact(candle.close)} waiting to trigger entry ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                } else {
                    "CONDITIONAL SELL: 1M close ${formatPriceCompact(candle.close)} waiting to trigger entry ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.shortLabel})"
                }
            }
        }

        return TouchEvaluation(
            touched = directionalCrossed,
            exactEntryCrossed = exactEntryCrossed || overlapsEntryZone,
            triggerPrice = if (directionalCrossed) {
                if (exactEntryCrossed) signal.entryPrice else candle.close
            } else null,
            waitingExplanation = waitingMsg
        )
    }

    private fun buildDefaultExplanation(signal: TradeSignal): String = when (signal.status) {
        SignalStatus.CONDITIONAL -> {
            val dirMode = resolveDirectionMode(signal)
            when (dirMode) {
                EntryDirectionMode.PULLBACK_LIMIT ->
                    "CONDITIONAL ${signal.direction.label}: waiting for pullback to ${formatPriceCompact(signal.entryPrice)} (${signal.triggerMethod.label})"
                else ->
                    "CONDITIONAL ${signal.direction.label}: waiting for ${signal.triggerMethod.label} @ ${formatPriceCompact(signal.entryPrice)}"
            }
        }
        SignalStatus.ENTRY_TRIGGERED ->
            "ENTRY TRIGGERED @ ${formatPriceCompact(signal.entryTriggerPrice ?: signal.entryPrice)} — waiting for 1M candle close confirmation (${signal.triggerMethod.shortLabel})"
        SignalStatus.ACTIVE ->
            "${signal.direction.label} EXECUTED @ ${formatPriceCompact(signal.actualEntryPrice ?: signal.entryPrice)} — tracking TP1/TP2/TP3 & SL"
        SignalStatus.TP1_HIT, SignalStatus.TP2_HIT ->
            "${signal.status.label} achieved — tracking remaining position"
        SignalStatus.TP3_HIT, SignalStatus.STOP_LOSS_HIT, SignalStatus.BREAKEVEN ->
            "CLOSED (${signal.status.label})"
        else -> signal.status.label
    }

    private fun isValidCandle(c: Candle): Boolean {
        return c.open.isFinite() && c.high.isFinite() && c.low.isFinite() && c.close.isFinite() &&
            c.open > 0.0 && c.low > 0.0 && c.high >= c.low &&
            c.closeTimeMs >= c.openTimeMs
    }

    private fun formatPriceCompact(value: Double): String {
        val decimals = when {
            value >= 1000.0 -> 2
            value >= 10.0 -> 3
            else -> 5
        }
        return String.format(java.util.Locale.US, "%.${decimals}f", value)
    }
}
