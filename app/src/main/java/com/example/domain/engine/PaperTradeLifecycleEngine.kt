package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.FinalTradeResult
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketBias
import com.example.domain.model.PartialCloseEvent
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeOutcome
import com.example.domain.model.TradeProgressEvent
import com.example.domain.model.TradeSignal
import kotlin.math.abs

/**
 * Pure-Kotlin Paper Trading Engine that converts canonical TradeSignal lifecycle state
 * into a single, progressive, duplicate-free JournalEntry with exact partial closes,
 * spread/slippage costs, remaining position sizing, and post-trade AI reasoning.
 */
object PaperTradeLifecycleEngine {

    data class PaperAllocationConfig(
        val tp1Pct: Int = 50,
        val tp2Pct: Int = 30,
        val tp3Pct: Int = 20,
        val accountBalanceUsd: Double = 10_000.0,
        val riskPerTradePct: Double = 1.0
    ) {
        val normalizedTp1Pct: Int = tp1Pct.coerceIn(0, 100)
        val normalizedTp2Pct: Int = tp2Pct.coerceIn(0, 100 - normalizedTp1Pct)
        val normalizedTp3Pct: Int = (100 - normalizedTp1Pct - normalizedTp2Pct).coerceIn(0, 100)
        val riskAmountUsd: Double = (accountBalanceUsd * (riskPerTradePct / 100.0)).coerceAtLeast(1.0)
    }

    /**
     * Builds or updates the SINGLE canonical JournalEntry for a TradeSignal.
     * - Prevents duplicate entries per signalId.
     * - Never erases prior TP1/TP2 hits when SL or BE occurs later.
     * - Computes exact gross R, spread/slippage cost R, net realized R, and USD P/L.
     */
    fun synchronizePaperTrade(
        signal: TradeSignal,
        existing: JournalEntry?,
        config: PaperAllocationConfig = PaperAllocationConfig(),
        candlesAfterEntry: List<Candle> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): JournalEntry {
        val mappedOutcome = mapSignalStatusToOutcome(signal.status)
        val isActivated = signal.status.isActivatedTrade && signal.entryActivatedAtMs != null
        val wasExecuted = when {
            signal.status == SignalStatus.CONDITIONAL -> false
            signal.status == SignalStatus.INVALIDATED || signal.status == SignalStatus.EXPIRED ->
                isActivated && (existing?.wasExecuted == true)
            else -> isActivated || (existing?.wasExecuted == true)
        }

        val effectiveEntry = if (wasExecuted) {
            signal.actualEntryPrice ?: existing?.actualEntry ?: signal.entryPrice
        } else {
            existing?.actualEntry
        }
        val entryForMath = effectiveEntry ?: signal.entryPrice

        val a1 = existing?.allocationTp1Pct ?: config.normalizedTp1Pct
        val a2 = existing?.allocationTp2Pct ?: config.normalizedTp2Pct
        val a3 = existing?.allocationTp3Pct ?: config.normalizedTp3Pct
        val riskUsd = existing?.accountRiskUsd?.takeIf { it > 0.0 } ?: config.riskAmountUsd

        val profile = ScalpingProfiles.forSymbol(signal.symbol)
        val spread = when {
            existing != null && existing.executionSpread > 0.0 -> existing.executionSpread
            signal.spreadCostAtCreation > 0.0 -> signal.spreadCostAtCreation
            else -> profile.estimatedSpreadPrice
        }
        val slippage = when {
            existing != null && existing.executionSlippage > 0.0 -> existing.executionSlippage
            else -> profile.estimatedSlippagePrice
        }

        val riskDist = abs(entryForMath - signal.stopLoss).coerceAtLeast(1e-9)
        val fullCostPrice = spread + slippage
        val fullCostR = (fullCostPrice / riskDist).coerceIn(0.0, 0.45)

        // Monotonically preserve prior TP hits even if SL or BE hits later
        val tp1Hit = signal.tp1Hit || (existing?.tp1Hit == true)
        val tp2Hit = signal.tp2Hit || (existing?.tp2Hit == true)
        val tp3Hit = signal.tp3Hit || (existing?.tp3Hit == true)
        val slHit = signal.status == SignalStatus.STOP_LOSS_HIT || (existing?.slHit == true)
        val beHit = signal.status == SignalStatus.BREAKEVEN

        val tp1Price = signal.tp1HitPrice ?: existing?.tp1HitPrice ?: if (tp1Hit) signal.tp1 else null
        val tp1At = signal.tp1HitAtMs ?: existing?.tp1HitAtMs ?: if (tp1Hit) (signal.outcomeTimestampMs ?: nowMs) else null
        val tp2Price = signal.tp2HitPrice ?: existing?.tp2HitPrice ?: if (tp2Hit) signal.tp2 else null
        val tp2At = signal.tp2HitAtMs ?: existing?.tp2HitAtMs ?: if (tp2Hit) (signal.outcomeTimestampMs ?: nowMs) else null
        val tp3Price = signal.tp3HitPrice ?: existing?.tp3HitPrice ?: if (tp3Hit) signal.tp3 else null
        val tp3At = signal.tp3HitAtMs ?: existing?.tp3HitAtMs ?: if (tp3Hit) (signal.outcomeTimestampMs ?: nowMs) else null
        val slPrice = signal.slHitPrice ?: existing?.slHitPrice ?: if (slHit) (signal.outcomePrice ?: signal.stopLoss) else null
        val slAt = signal.slHitAtMs ?: existing?.slHitAtMs ?: if (slHit) (signal.outcomeTimestampMs ?: nowMs) else null

        val partialCloses = mutableListOf<PartialCloseEvent>()
        var closedPct = 0

        if (wasExecuted) {
            if (tp1Hit && a1 > 0 && tp1Price != null) {
                val rawR = JournalAnalyticsCalculator.calculateRealizedRMultiple(signal.direction, entryForMath, signal.stopLoss, tp1Price)
                val w = a1 / 100.0
                val grossR = rawR * w
                val costR = fullCostR * w
                val netR = grossR - costR
                partialCloses.add(
                    PartialCloseEvent(
                        legLabel = "TP1 ($a1%)",
                        closePercent = a1,
                        hitPrice = tp1Price,
                        timestampMs = tp1At ?: nowMs,
                        grossR = grossR,
                        netR = netR,
                        pnlUsd = netR * riskUsd
                    )
                )
                closedPct += a1
            }
            if (tp2Hit && a2 > 0 && tp2Price != null) {
                val rawR = JournalAnalyticsCalculator.calculateRealizedRMultiple(signal.direction, entryForMath, signal.stopLoss, tp2Price)
                val w = a2 / 100.0
                val grossR = rawR * w
                val costR = fullCostR * w
                val netR = grossR - costR
                partialCloses.add(
                    PartialCloseEvent(
                        legLabel = "TP2 ($a2%)",
                        closePercent = a2,
                        hitPrice = tp2Price,
                        timestampMs = tp2At ?: nowMs,
                        grossR = grossR,
                        netR = netR,
                        pnlUsd = netR * riskUsd
                    )
                )
                closedPct += a2
            }
            if (tp3Hit && a3 > 0 && tp3Price != null) {
                val rawR = JournalAnalyticsCalculator.calculateRealizedRMultiple(signal.direction, entryForMath, signal.stopLoss, tp3Price)
                val w = a3 / 100.0
                val grossR = rawR * w
                val costR = fullCostR * w
                val netR = grossR - costR
                partialCloses.add(
                    PartialCloseEvent(
                        legLabel = "TP3 ($a3%)",
                        closePercent = a3,
                        hitPrice = tp3Price,
                        timestampMs = tp3At ?: nowMs,
                        grossR = grossR,
                        netR = netR,
                        pnlUsd = netR * riskUsd
                    )
                )
                closedPct += a3
            }

            val remainingBeforeStop = (100 - closedPct).coerceIn(0, 100)
            if ((slHit || beHit) && remainingBeforeStop > 0) {
                val exitP = if (beHit) entryForMath else (slPrice ?: signal.stopLoss)
                val rawR = JournalAnalyticsCalculator.calculateRealizedRMultiple(signal.direction, entryForMath, signal.stopLoss, exitP)
                val w = remainingBeforeStop / 100.0
                val grossR = rawR * w
                val costR = fullCostR * w
                val netR = grossR - costR
                val legTs = if (beHit) (signal.outcomeTimestampMs ?: nowMs) else (slAt ?: signal.outcomeTimestampMs ?: nowMs)
                partialCloses.add(
                    PartialCloseEvent(
                        legLabel = if (beHit) "BE ($remainingBeforeStop%)" else "SL ($remainingBeforeStop%)",
                        closePercent = remainingBeforeStop,
                        hitPrice = exitP,
                        timestampMs = legTs,
                        grossR = grossR,
                        netR = netR,
                        pnlUsd = netR * riskUsd
                    )
                )
                closedPct = 100
            }
        }

        val remainingPct = when {
            !wasExecuted -> 0
            mappedOutcome == TradeOutcome.AMBIGUOUS ||
                mappedOutcome == TradeOutcome.UNVERIFIED ||
                mappedOutcome == TradeOutcome.INVALIDATED ||
                mappedOutcome == TradeOutcome.EXPIRED -> 0
            else -> (100 - closedPct).coerceIn(0, 100)
        }

        val grossR = if (wasExecuted && mappedOutcome != TradeOutcome.AMBIGUOUS && mappedOutcome != TradeOutcome.UNVERIFIED) {
            partialCloses.sumOf { it.grossR }
        } else 0.0
        val costR = if (wasExecuted && partialCloses.isNotEmpty()) {
            partialCloses.sumOf { it.grossR - it.netR }
        } else 0.0
        val netR = grossR - costR
        val costUsd = costR * riskUsd
        val netUsd = netR * riskUsd

        val finalResult = when (mappedOutcome) {
            TradeOutcome.CONDITIONAL -> FinalTradeResult.OPEN
            TradeOutcome.PENDING -> FinalTradeResult.OPEN
            TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT -> FinalTradeResult.PARTIAL
            TradeOutcome.TP3_HIT -> FinalTradeResult.WIN
            TradeOutcome.SL_HIT -> when {
                !tp1Hit && !tp2Hit -> FinalTradeResult.LOSS
                netR > 0.05 -> FinalTradeResult.WIN
                netR < -0.05 -> FinalTradeResult.LOSS
                else -> FinalTradeResult.BREAKEVEN
            }
            TradeOutcome.BREAKEVEN -> if (netR > 0.05) FinalTradeResult.WIN else FinalTradeResult.BREAKEVEN
            TradeOutcome.MANUALLY_CLOSED -> when {
                netR > 0.05 -> FinalTradeResult.WIN
                netR < -0.05 -> FinalTradeResult.LOSS
                else -> FinalTradeResult.BREAKEVEN
            }
            TradeOutcome.AMBIGUOUS -> FinalTradeResult.AMBIGUOUS
            TradeOutcome.UNVERIFIED -> FinalTradeResult.UNVERIFIED
            TradeOutcome.INVALIDATED -> FinalTradeResult.INVALIDATED
            TradeOutcome.EXPIRED -> FinalTradeResult.EXPIRED
        }

        val progressEvents = buildProgressEvents(
            signal = signal,
            effectiveEntry = entryForMath,
            wasExecuted = wasExecuted,
            tp1Hit = tp1Hit, tp1Price = tp1Price, tp1At = tp1At, a1 = a1,
            tp2Hit = tp2Hit, tp2Price = tp2Price, tp2At = tp2At, a2 = a2,
            tp3Hit = tp3Hit, tp3Price = tp3Price, tp3At = tp3At, a3 = a3,
            slHit = slHit, slPrice = slPrice, slAt = slAt,
            beHit = beHit
        )

        val isFullyClosed = when (mappedOutcome) {
            TradeOutcome.TP3_HIT,
            TradeOutcome.SL_HIT,
            TradeOutcome.BREAKEVEN,
            TradeOutcome.AMBIGUOUS,
            TradeOutcome.UNVERIFIED,
            TradeOutcome.INVALIDATED,
            TradeOutcome.EXPIRED,
            TradeOutcome.MANUALLY_CLOSED -> true
            TradeOutcome.PENDING,
            TradeOutcome.CONDITIONAL,
            TradeOutcome.TP1_HIT,
            TradeOutcome.TP2_HIT -> remainingPct == 0 && wasExecuted && mappedOutcome != TradeOutcome.PENDING
        }

        val closedAtMs = if (isFullyClosed) {
            slAt ?: tp3At ?: signal.outcomeTimestampMs ?: existing?.closedAtMs ?: nowMs
        } else null

        val htfSummary = existing?.htfBiasSnapshot?.ifBlank { null }
            ?: "15M ${signal.htfBias15m.label} | 5M ${signal.mtfBias5m.label} | 3M ${signal.ltfBias3m.label}"
        val summary = existing?.analysisSnapshotSummary?.ifBlank { null } ?: buildString {
            append("${signal.classification.label} (${signal.executionType.label} • ${signal.executionTimeframe.label}) | ")
            append("Score ${signal.scoreBreakdown.totalScore}/100 | ")
            append("$htfSummary | ")
            append("Sweep: ${signal.liquiditySweepLabel} | ")
            append("Struct: ${signal.marketStructureConfirmation} | ")
            append("Zone: ${signal.fvgOrObInfo}")
        }

        val entryReason = existing?.entryReasoning?.ifBlank { null }
            ?: if (wasExecuted) {
                TradePostAnalysisEngine.buildEntryReasoning(signal, spread, slippage)
            } else ""

        val draft = JournalEntry(
            id = existing?.id ?: "PT_${signal.id.removePrefix("SIG_")}",
            signalId = signal.id,
            symbol = signal.symbol,
            direction = signal.direction,
            wasExecuted = wasExecuted,
            plannedEntry = signal.entryPrice,
            actualEntry = effectiveEntry,
            stopLoss = signal.stopLoss,
            tp1 = signal.tp1,
            tp2 = signal.tp2,
            tp3 = signal.tp3,
            actualExitPrice = signal.outcomePrice ?: tp3Price ?: slPrice ?: tp2Price ?: tp1Price ?: existing?.actualExitPrice,
            outcome = mappedOutcome,
            riskRewardPlanned = signal.riskRewardTp1,
            realizedRMultiple = netR,
            strategy = signal.setupType,
            score = signal.scoreBreakdown.totalScore,
            timeframe = signal.executionTimeframe.code,
            analysisSnapshotSummary = summary,
            notes = existing?.notes?.ifBlank { signal.validityConditions } ?: signal.validityConditions,
            createdAtMs = existing?.createdAtMs ?: signal.createdAtMs,
            closedAtMs = closedAtMs,
            entryActivatedAtMs = signal.entryActivatedAtMs ?: existing?.entryActivatedAtMs,
            outcomeTimestampMs = signal.outcomeTimestampMs ?: existing?.outcomeTimestampMs,
            outcomeVerificationNote = signal.outcomeSourceNote ?: existing?.outcomeVerificationNote,
            tp1Hit = tp1Hit,
            tp1HitPrice = tp1Price,
            tp1HitAtMs = tp1At,
            tp2Hit = tp2Hit,
            tp2HitPrice = tp2Price,
            tp2HitAtMs = tp2At,
            tp3Hit = tp3Hit,
            tp3HitPrice = tp3Price,
            tp3HitAtMs = tp3At,
            slHit = slHit,
            slHitPrice = slPrice,
            slHitAtMs = slAt,
            allocationTp1Pct = a1,
            allocationTp2Pct = a2,
            allocationTp3Pct = a3,
            remainingQtyPct = remainingPct,
            grossRMultiple = grossR,
            tradingCostR = costR,
            tradingCostUsd = costUsd,
            accountRiskUsd = riskUsd,
            realizedPnlUsd = netUsd,
            finalResult = finalResult,
            executionSpread = spread,
            executionSlippage = slippage,
            atrAtEntry = existing?.atrAtEntry?.takeIf { it > 0.0 } ?: signal.atr1mAtCreation,
            htfBiasSnapshot = htfSummary,
            entryReasoning = entryReason,
            tpSuccessAnalysis = existing?.tpSuccessAnalysis.orEmpty(),
            slFailureAnalysis = existing?.slFailureAnalysis.orEmpty(),
            screenshots = existing?.screenshots.orEmpty(),
            partialCloses = partialCloses,
            progressEvents = progressEvents
        )

        val tpAnalysis = if (tp1Hit || tp2Hit || tp3Hit) {
            TradePostAnalysisEngine.buildTakeProfitSuccessAnalysis(draft, candlesAfterEntry)
        } else draft.tpSuccessAnalysis

        val slAnalysis = if (slHit || beHit) {
            TradePostAnalysisEngine.buildStopLossFailureAnalysis(draft, signal, candlesAfterEntry)
        } else draft.slFailureAnalysis

        return draft.copy(
            tpSuccessAnalysis = tpAnalysis,
            slFailureAnalysis = slAnalysis
        )
    }

    /**
     * Reconstructs an active TradeSignal from a persisted OPEN/TP1_HIT/TP2_HIT JournalEntry
     * so paper trade tracking resumes immediately after an app restart.
     */
    fun toRestorableTradeSignal(entry: JournalEntry): TradeSignal? {
        if (!entry.isStillOpenPaperTrade) return null
        val sigId = entry.signalId ?: entry.id
        val status = when {
            entry.tp2Hit -> SignalStatus.TP2_HIT
            entry.tp1Hit -> SignalStatus.TP1_HIT
            else -> SignalStatus.ACTIVE
        }
        val tf = Timeframe.fromCode(entry.timeframe)
        val activatedAt = entry.entryActivatedAtMs ?: entry.createdAtMs
        val entryPrice = entry.actualEntry ?: entry.plannedEntry
        val risk = abs(entryPrice - entry.stopLoss).coerceAtLeast(1e-9)
        val rr1 = abs(entry.tp1 - entryPrice) / risk
        val rr2 = abs(entry.tp2 - entryPrice) / risk
        val rr3 = abs(entry.tp3 - entryPrice) / risk

        return TradeSignal(
            id = sigId,
            setupSignature = "RESTORED_${sigId}",
            symbol = entry.symbol,
            direction = entry.direction,
            classification = if (entry.direction == SignalDirection.BUY) {
                SignalClassification.CONFIRMED_BUY
            } else {
                SignalClassification.CONFIRMED_SELL
            },
            executionType = EntryExecutionType.MARKET_ENTRY,
            setupType = entry.strategy,
            entryPrice = entry.plannedEntry,
            stopLoss = entry.stopLoss,
            tp1 = entry.tp1,
            tp2 = entry.tp2,
            tp3 = entry.tp3,
            riskRewardTp1 = rr1,
            riskRewardTp2 = rr2,
            riskRewardTp3 = rr3,
            analysisTimeframe = tf,
            executionTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.NEUTRAL,
            mtfBias5m = MarketBias.NEUTRAL,
            ltfBias3m = MarketBias.NEUTRAL,
            liquiditySweepLevel = null,
            liquiditySweepLabel = "Restored active paper trade",
            marketStructureConfirmation = entry.analysisSnapshotSummary,
            fvgOrObInfo = "",
            emaConfirmation = "",
            rsiConfirmation = "",
            fibConfluenceInfo = "",
            validityConditions = entry.notes,
            invalidationConditions = "SL @ ${entry.stopLoss}",
            scoreBreakdown = ScoreBreakdown.create6Factor(
                liquidityContextPts = (entry.score / 4).coerceIn(0, 25),
                fvgObReactionPts = (entry.score / 5).coerceIn(0, 20),
                priceActionConfirmPts = (entry.score / 5).coerceIn(0, 20),
                microStructurePts = (entry.score / 7).coerceIn(0, 15),
                shortTermTrendPts = 5,
                momentumVolatilityPts = 5
            ),
            status = status,
            createdAtMs = entry.createdAtMs,
            anchorTimeMs = entry.createdAtMs,
            entryActivatedAtMs = activatedAt,
            actualEntryPrice = entryPrice,
            expiresAtMs = activatedAt + 6 * 60 * 60_000L,
            tp1Hit = entry.tp1Hit,
            tp2Hit = entry.tp2Hit,
            tp3Hit = entry.tp3Hit,
            atr1mAtCreation = entry.atrAtEntry,
            spreadCostAtCreation = entry.executionSpread,
            outcomePrice = entry.actualExitPrice,
            outcomeTimestampMs = entry.outcomeTimestampMs,
            outcomeSourceNote = entry.outcomeVerificationNote ?: "Restored open paper trade",
            tp1HitPrice = entry.tp1HitPrice,
            tp1HitAtMs = entry.tp1HitAtMs,
            tp2HitPrice = entry.tp2HitPrice,
            tp2HitAtMs = entry.tp2HitAtMs,
            tp3HitPrice = entry.tp3HitPrice,
            tp3HitAtMs = entry.tp3HitAtMs,
            slHitPrice = entry.slHitPrice,
            slHitAtMs = entry.slHitAtMs
        )
    }

    fun mapSignalStatusToOutcome(status: SignalStatus): TradeOutcome = when (status) {
        SignalStatus.CONDITIONAL -> TradeOutcome.CONDITIONAL
        SignalStatus.ACTIVE -> TradeOutcome.PENDING
        SignalStatus.TP1_HIT -> TradeOutcome.TP1_HIT
        SignalStatus.TP2_HIT -> TradeOutcome.TP2_HIT
        SignalStatus.TP3_HIT -> TradeOutcome.TP3_HIT
        SignalStatus.STOP_LOSS_HIT -> TradeOutcome.SL_HIT
        SignalStatus.BREAKEVEN -> TradeOutcome.BREAKEVEN
        SignalStatus.AMBIGUOUS -> TradeOutcome.AMBIGUOUS
        SignalStatus.UNVERIFIED -> TradeOutcome.UNVERIFIED
        SignalStatus.INVALIDATED -> TradeOutcome.INVALIDATED
        SignalStatus.EXPIRED -> TradeOutcome.EXPIRED
    }

    private fun buildProgressEvents(
        signal: TradeSignal,
        effectiveEntry: Double,
        wasExecuted: Boolean,
        tp1Hit: Boolean, tp1Price: Double?, tp1At: Long?, a1: Int,
        tp2Hit: Boolean, tp2Price: Double?, tp2At: Long?, a2: Int,
        tp3Hit: Boolean, tp3Price: Double?, tp3At: Long?, a3: Int,
        slHit: Boolean, slPrice: Double?, slAt: Long?,
        beHit: Boolean
    ): List<TradeProgressEvent> {
        if (!wasExecuted) return emptyList()
        val list = mutableListOf<TradeProgressEvent>()
        list.add(
            TradeProgressEvent(
                label = "Triggered",
                timestampMs = signal.entryActivatedAtMs ?: signal.createdAtMs,
                price = effectiveEntry,
                detail = "Paper ${signal.direction.label} opened (100%)"
            )
        )
        if (tp1Hit && tp1Price != null) {
            list.add(
                TradeProgressEvent(
                    label = "TP1 Hit",
                    timestampMs = tp1At ?: signal.createdAtMs,
                    price = tp1Price,
                    detail = "Closed $a1% • Remaining ${100 - a1}%"
                )
            )
        }
        if (tp2Hit && tp2Price != null) {
            list.add(
                TradeProgressEvent(
                    label = "TP2 Hit",
                    timestampMs = tp2At ?: signal.createdAtMs,
                    price = tp2Price,
                    detail = "Closed $a2% • Remaining ${(100 - a1 - a2).coerceAtLeast(0)}%"
                )
            )
        }
        if (tp3Hit && tp3Price != null) {
            list.add(
                TradeProgressEvent(
                    label = "TP3 Hit",
                    timestampMs = tp3At ?: signal.createdAtMs,
                    price = tp3Price,
                    detail = "Closed final $a3% • Remaining 0%"
                )
            )
        }
        if (slHit && slPrice != null) {
            list.add(
                TradeProgressEvent(
                    label = "SL Hit",
                    timestampMs = slAt ?: signal.createdAtMs,
                    price = slPrice,
                    detail = if (tp1Hit || tp2Hit) "Closed remaining position at SL" else "Stopped out (100%)"
                )
            )
        } else if (beHit) {
            list.add(
                TradeProgressEvent(
                    label = "Breakeven",
                    timestampMs = signal.outcomeTimestampMs ?: signal.createdAtMs,
                    price = effectiveEntry,
                    detail = "Remaining position closed at entry"
                )
            )
        }
        return list.sortedBy { it.timestampMs }
    }
}
