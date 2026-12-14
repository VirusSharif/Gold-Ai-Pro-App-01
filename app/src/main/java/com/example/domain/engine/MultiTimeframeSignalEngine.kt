package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.DevelopingSetup
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.FairValueGap
import com.example.domain.model.LiquidityLevel
import com.example.domain.model.LiquiditySide
import com.example.domain.model.LiquiditySweep
import com.example.domain.model.MarketBias
import com.example.domain.model.OrderBlock
import com.example.domain.model.RsiDivergence
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.SignalStatus
import com.example.domain.model.StructureBreak
import com.example.domain.model.StructureBreakType
import com.example.domain.model.Timeframe
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.TradeSignal
import com.example.domain.model.ZoneDirection
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Multi-Timeframe Liquidity Scalping Signal Engine (15m -> 5m -> 3m -> 1m).
 * Prioritizes:
 * 1. Liquidity Sweep (30 pts)
 * 2. Market Structure Shift / CHoCH / BOS (20 pts)
 * 3. Displacement & FVG (15 pts)
 * 4. Order Block (10 pts)
 * 5. Higher Timeframe Alignment (10 pts)
 * 6. EMA Confirmation (5 pts)
 * 7. RSI Confirmation (5 pts)
 * 8. Fibonacci OTE Confluence (5 pts)
 */
class MultiTimeframeSignalEngine(
    private val minRiskRewardTp1: Double = 1.25,
    private val atrStopBufferMultiplier: Double = 0.25
) {

    fun evaluate(
        symbol: String,
        m15Candles: List<Candle>,
        m5Candles: List<Candle>,
        m3Candles: List<Candle>,
        m1Candles: List<Candle>,
        dailyCandles: List<Candle> = emptyList(),
        nowMs: Long = System.currentTimeMillis()
    ): SignalEngineResult {
        val m15 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M15, m15Candles, dailyCandles)
        val m5 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M5, m5Candles, dailyCandles)
        val m3 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M3, m3Candles, dailyCandles)
        val m1 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M1, m1Candles, dailyCandles)

        val lastClosed = m1.lastClosedCandle
        if (lastClosed == null || SmcStructureAnalyzer.extractClosedCandles(m1Candles).size < 25) {
            val emptyScore = ScoreBreakdown(0, 0, 0, 0, 0, 0, 0, 0)
            return SignalEngineResult(
                activeSignal = null,
                developingSetup = DevelopingSetup(
                    symbol = symbol,
                    potentialDirection = null,
                    htfBias15m = m15.bias,
                    mtfBias5m = m5.bias,
                    ltfBias3m = m3.bias,
                    nearestLiquidityTarget = "Insufficient closed candles",
                    entryTriggerDescription = "Waiting for at least 25 closed 1M candles.",
                    requiredConditions = listOf("Load historical 1M & 15M candle data"),
                    scoreBreakdown = emptyScore,
                    reasonNoConfirmedSignal = "Insufficient closed-candle market history for SMC analysis.",
                    evaluatedAtMs = nowMs
                ),
                m15Analysis = m15,
                m5Analysis = m5,
                m3Analysis = m3,
                m1Analysis = m1,
                evaluatedAtMs = nowMs
            )
        }

        val buyCandidate = evaluateDirection(
            symbol = symbol,
            direction = SignalDirection.BUY,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            m1 = m1,
            nowMs = nowMs
        )
        val sellCandidate = evaluateDirection(
            symbol = symbol,
            direction = SignalDirection.SELL,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            m1 = m1,
            nowMs = nowMs
        )

        val chosen = selectBestCandidate(buyCandidate, sellCandidate)
        val signal = chosen.signal
        val developing = if (signal == null) {
            buildDevelopingSetup(symbol, buyCandidate, sellCandidate, m15, m5, m3, m1, nowMs)
        } else null

        return SignalEngineResult(
            activeSignal = signal,
            developingSetup = developing,
            m15Analysis = m15,
            m5Analysis = m5,
            m3Analysis = m3,
            m1Analysis = m1,
            evaluatedAtMs = nowMs
        )
    }

    private data class DirectionEvaluation(
        val direction: SignalDirection,
        val score: ScoreBreakdown,
        val hasSweep: Boolean,
        val hasStructureConfirm: Boolean,
        val signal: TradeSignal?,
        val missingReasons: List<String>,
        val triggerDescription: String,
        val nearestLiquidity: String
    )

    private fun evaluateDirection(
        symbol: String,
        direction: SignalDirection,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m1: TimeframeAnalysis,
        nowMs: Long
    ): DirectionEvaluation {
        val lastCandle = m1.lastClosedCandle!!
        val currentPrice = lastCandle.close
        val atr1m = m1.technicals.atr14.coerceAtLeast(currentPrice * 0.0001)
        val isBuy = direction == SignalDirection.BUY

        // 1. Liquidity Sweep (30 pts max) — Highest priority
        val targetSweepSide = if (isBuy) LiquiditySide.SELL_SIDE else LiquiditySide.BUY_SIDE
        val m1Sweep = m1.recentSweeps.lastOrNull { it.side == targetSweepSide && (m1.lastClosedCandle.openTimeMs - it.sweepTimeMs) <= 25 * 60_000L }
        val m3Sweep = m3.recentSweeps.lastOrNull { it.side == targetSweepSide && (m1.lastClosedCandle.openTimeMs - it.sweepTimeMs) <= 35 * 60_000L }
        val m5Sweep = m5.recentSweeps.lastOrNull { it.side == targetSweepSide && (m1.lastClosedCandle.openTimeMs - it.sweepTimeMs) <= 50 * 60_000L }
        val m15Sweep = m15.recentSweeps.lastOrNull { it.side == targetSweepSide && (m1.lastClosedCandle.openTimeMs - it.sweepTimeMs) <= 120 * 60_000L }

        val bestSweep: LiquiditySweep? = m15Sweep ?: m5Sweep ?: m3Sweep ?: m1Sweep
        val hasSweep = bestSweep != null
        val sweepPts = when {
            bestSweep == null -> 0
            bestSweep.level.isExternal && bestSweep.isConfirmedWithDisplacement -> 30
            bestSweep.level.isExternal || bestSweep.isConfirmedWithDisplacement -> 24
            else -> 18
        }

        // 2. Market Structure Confirmation (20 pts max)
        val validBreakTypes = if (isBuy) {
            setOf(StructureBreakType.BULLISH_MSS, StructureBreakType.BULLISH_CHOCH, StructureBreakType.BULLISH_BOS)
        } else {
            setOf(StructureBreakType.BEARISH_MSS, StructureBreakType.BEARISH_CHOCH, StructureBreakType.BEARISH_BOS)
        }
        val m1Break = m1.structureBreaks.lastOrNull { it.type in validBreakTypes }
        val m3Break = m3.structureBreaks.lastOrNull { it.type in validBreakTypes }
        val m5Break = m5.structureBreaks.lastOrNull { it.type in validBreakTypes }

        val breakAfterSweep = bestSweep != null && (
            (m1Break != null && m1Break.breakTimeMs >= bestSweep.sweepTimeMs) ||
                (m3Break != null && m3Break.breakTimeMs >= bestSweep.sweepTimeMs)
            )
        val primaryBreak: StructureBreak? = m1Break ?: m3Break
        val hasStructureConfirm = primaryBreak != null && (breakAfterSweep || m5Break != null)
        val structurePts = when {
            primaryBreak == null -> 0
            (primaryBreak.type == StructureBreakType.BULLISH_MSS || primaryBreak.type == StructureBreakType.BEARISH_MSS) && breakAfterSweep -> 20
            (primaryBreak.type == StructureBreakType.BULLISH_CHOCH || primaryBreak.type == StructureBreakType.BEARISH_CHOCH) && breakAfterSweep -> 18
            hasStructureConfirm -> 14
            else -> 8
        }

        // 3. Displacement & Fair Value Gap (15 pts max)
        val targetZoneDir = if (isBuy) ZoneDirection.BULLISH else ZoneDirection.BEARISH
        val activeFvgs = m1.fairValueGaps.filter { it.direction == targetZoneDir && !it.isInvalidated }
        val relevantFvg = activeFvgs.lastOrNull {
            if (isBuy) it.bottom <= currentPrice * 1.005 else it.top >= currentPrice * 0.995
        } ?: m3.fairValueGaps.lastOrNull { it.direction == targetZoneDir && !it.isInvalidated }
        val fvgPts = when {
            relevantFvg != null && relevantFvg.hasDisplacement && !relevantFvg.isMitigated -> 15
            relevantFvg != null -> 11
            primaryBreak?.hasDisplacement == true -> 8
            else -> 0
        }

        // 4. Order Block (10 pts max)
        val activeOb = m1.orderBlocks.lastOrNull { it.direction == targetZoneDir && !it.isInvalidated }
            ?: m3.orderBlocks.lastOrNull { it.direction == targetZoneDir && !it.isInvalidated }
        val obPts = when {
            activeOb != null && !activeOb.isMitigated -> 10
            activeOb != null -> 6
            else -> 0
        }

        // 5. Higher Timeframe Alignment (10 pts max)
        val expectedBias = if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH
        val htfPts = when {
            m15.bias == expectedBias && m5.bias == expectedBias -> 10
            m15.bias == expectedBias || (m5.bias == expectedBias && m15.bias == MarketBias.NEUTRAL) -> 7
            m15Sweep != null -> 8 // Counter-trend reversal directly off a 15m external sweep is structurally valid
            m5.bias == expectedBias -> 4
            else -> 0
        }

        // 6. EMA Confirmation (5 pts max)
        val tech = m1.technicals
        val emaAligned = if (tech.ema9 != null && tech.ema20 != null && tech.ema50 != null) {
            if (isBuy) tech.ema9 > tech.ema20 && currentPrice >= tech.ema20 else tech.ema9 < tech.ema20 && currentPrice <= tech.ema20
        } else false
        val emaPts = when {
            emaAligned && tech.ema50 != null && ((isBuy && tech.ema20!! > tech.ema50) || (!isBuy && tech.ema20!! < tech.ema50)) -> 5
            emaAligned -> 3
            else -> 0
        }

        // 7. RSI Confirmation (5 pts max)
        val rsi = tech.rsi14
        val rsiDivMatch = (isBuy && tech.rsiDivergence == RsiDivergence.BULLISH_REGULAR) ||
            (!isBuy && tech.rsiDivergence == RsiDivergence.BEARISH_REGULAR)
        val rsiZoneOk = rsi != null && if (isBuy) rsi in 32.0..68.0 else rsi in 32.0..68.0
        val rsiPts = when {
            rsiDivMatch -> 5
            rsiZoneOk -> 3
            else -> 0
        }

        // 8. Fibonacci OTE Confluence (5 pts max)
        val fib = tech.fibonacci
        val inOteZone = fib != null && fib.isUpswing == isBuy && run {
            val lowZone = min(fib.level500, fib.level786)
            val highZone = max(fib.level500, fib.level786)
            val zoneCheckPrice = relevantFvg?.consequentEncroachment ?: currentPrice
            zoneCheckPrice in lowZone..highZone
        }
        val fibPts = if (inOteZone) 5 else 0

        val score = ScoreBreakdown(
            liquiditySweepPts = sweepPts,
            marketStructurePts = structurePts,
            displacementFvgPts = fvgPts,
            orderBlockPts = obPts,
            htfAlignmentPts = htfPts,
            emaConfirmationPts = emaPts,
            rsiConfirmationPts = rsiPts,
            fibConfluencePts = fibPts
        )

        // Identify opposing liquidity targets for TP1, TP2, TP3
        val allPools = (m1.liquidityLevels + m3.liquidityLevels + m5.liquidityLevels + m15.liquidityLevels)
            .distinctBy { "${it.category}_${String.format("%.4f", it.price)}" }

        val nearestPool = findNearestOpposingPool(allPools, currentPrice, isBuy)
        val nearestDesc = nearestPool?.let { "${it.category.shortLabel} @ ${formatPrice(it.price, symbol)}" }
            ?: "Pending swing liquidity"

        val missing = mutableListOf<String>()
        if (!hasSweep) {
            missing.add(
                if (isBuy) "Sell-side liquidity sweep (SSL / EQL / PDL) required"
                else "Buy-side liquidity sweep (BSL / EQH / PDH) required"
            )
        }
        if (!hasStructureConfirm) {
            missing.add(
                if (isBuy) "Bullish 1M/3M CHoCH or MSS close required after sweep"
                else "Bearish 1M/3M CHoCH or MSS close required after sweep"
            )
        }
        if (m15.bias != expectedBias && m15.bias != MarketBias.NEUTRAL && m15Sweep == null) {
            missing.add("15M HTF bias is ${m15.bias.label} without a 15M liquidity sweep reversal")
        }

        // Critical Gating Rule: High numerical score NEVER overrides missing liquidity sweep or structural confirmation!
        if (!hasSweep || !hasStructureConfirm) {
            val trigger = buildPendingTrigger(direction, relevantFvg, activeOb, nearestPool, symbol)
            return DirectionEvaluation(
                direction = direction,
                score = score,
                hasSweep = hasSweep,
                hasStructureConfirm = hasStructureConfirm,
                signal = null,
                missingReasons = missing,
                triggerDescription = trigger,
                nearestLiquidity = nearestDesc
            )
        }

        // Determine Entry Type (MARKET vs CONDITIONAL) & Entry Price
        val zoneEntry = determineEntry(
            isBuy = isBuy,
            currentPrice = currentPrice,
            lastCandle = lastCandle,
            fvg = relevantFvg,
            ob = activeOb,
            atr = atr1m
        )

        // Calculate Stop Loss at real setup invalidation point + ATR volatility buffer
        val stopLoss = calculateStructuralStopLoss(
            isBuy = isBuy,
            entryPrice = zoneEntry.entryPrice,
            sweep = bestSweep!!,
            ob = activeOb,
            atr = atr1m
        )

        val risk = abs(zoneEntry.entryPrice - stopLoss)
        if (risk <= 1e-8) {
            missing.add("Invalid zero-distance stop loss structure")
            return DirectionEvaluation(direction, score, hasSweep, hasStructureConfirm, null, missing, "Wait for clearer swing structure", nearestDesc)
        }

        // Calculate TP1, TP2, TP3 using actual opposing liquidity pools
        val targets = calculateLiquidityTargets(
            isBuy = isBuy,
            entryPrice = zoneEntry.entryPrice,
            risk = risk,
            pools = allPools,
            atr = atr1m
        )
        if (targets == null) {
            missing.add("No opposing liquidity pool satisfies minimum R:R ($minRiskRewardTp1)")
            return DirectionEvaluation(
                direction = direction,
                score = score,
                hasSweep = hasSweep,
                hasStructureConfirm = hasStructureConfirm,
                signal = null,
                missingReasons = missing,
                triggerDescription = "R:R below $minRiskRewardTp1 against nearest opposing liquidity.",
                nearestLiquidity = nearestDesc
            )
        }

        val (tp1, tp2, tp3) = targets
        val rr1 = abs(tp1 - zoneEntry.entryPrice) / risk
        val rr2 = abs(tp2 - zoneEntry.entryPrice) / risk
        val rr3 = abs(tp3 - zoneEntry.entryPrice) / risk

        if (rr1 < minRiskRewardTp1) {
            missing.add("TP1 R:R (${String.format("%.2f", rr1)}) below minimum $minRiskRewardTp1")
            return DirectionEvaluation(
                direction = direction,
                score = score,
                hasSweep = hasSweep,
                hasStructureConfirm = hasStructureConfirm,
                signal = null,
                missingReasons = missing,
                triggerDescription = "Wait for deeper pullback into FVG/OB to improve R:R.",
                nearestLiquidity = nearestDesc
            )
        }

        val totalScore = score.totalScore
        val classification = when {
            totalScore >= 65 && zoneEntry.executionType == EntryExecutionType.MARKET_ENTRY ->
                if (isBuy) SignalClassification.CONFIRMED_BUY else SignalClassification.CONFIRMED_SELL
            totalScore >= 52 ->
                if (isBuy) SignalClassification.CONDITIONAL_BUY else SignalClassification.CONDITIONAL_SELL
            else -> null
        }

        if (classification == null) {
            missing.add("Confluence score $totalScore/100 below minimum threshold (52)")
            return DirectionEvaluation(
                direction = direction,
                score = score,
                hasSweep = hasSweep,
                hasStructureConfirm = hasStructureConfirm,
                signal = null,
                missingReasons = missing,
                triggerDescription = "Need stronger FVG/OB or HTF confluence before entry.",
                nearestLiquidity = nearestDesc
            )
        }

        val setupType = buildString {
            append(bestSweep.level.category.shortLabel)
            append(" Sweep + ")
            append(primaryBreak!!.type.name.replace("_", " "))
            if (relevantFvg != null) append(" + FVG")
            else if (activeOb != null) append(" + OB")
        }

        val setupSig = "${symbol}_${direction.name}_${bestSweep.level.id}_${primaryBreak!!.breakTimeMs}"
        val isMarketEntry = zoneEntry.executionType == EntryExecutionType.MARKET_ENTRY
        val initialStatus = if (isMarketEntry) SignalStatus.ACTIVE else SignalStatus.CONDITIONAL
        val signal = TradeSignal(
            id = "SIG_${symbol}_${nowMs}_${direction.name}",
            setupSignature = setupSig,
            symbol = symbol,
            direction = direction,
            classification = classification,
            executionType = zoneEntry.executionType,
            setupType = setupType,
            entryPrice = zoneEntry.entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            riskRewardTp1 = rr1,
            riskRewardTp2 = rr2,
            riskRewardTp3 = rr3,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
            htfBias15m = m15.bias,
            mtfBias5m = m5.bias,
            ltfBias3m = m3.bias,
            liquiditySweepLevel = bestSweep.level.price,
            liquiditySweepLabel = "${bestSweep.level.category.shortLabel} @ ${formatPrice(bestSweep.level.price, symbol)} (depth ${String.format("%.2f", bestSweep.sweepDepthAtr)} ATR)",
            marketStructureConfirmation = "${primaryBreak.type.name.replace("_", " ")} at ${formatPrice(primaryBreak.brokenLevel, symbol)}",
            fvgOrObInfo = buildZoneInfo(relevantFvg, activeOb, symbol),
            emaConfirmation = buildEmaInfo(tech.ema9, tech.ema20, tech.ema50, tech.ema200, isBuy, symbol),
            rsiConfirmation = buildRsiInfo(tech.rsi14, tech.rsiDivergence),
            fibConfluenceInfo = if (inOteZone) "Aligned with 0.500–0.786 OTE Retracement" else "Outside primary OTE zone",
            validityConditions = zoneEntry.validityText,
            invalidationConditions = if (isBuy) {
                "1M candle close below SL (${formatPrice(stopLoss, symbol)}) after activation."
            } else {
                "1M candle close above SL (${formatPrice(stopLoss, symbol)}) after activation."
            },
            scoreBreakdown = score,
            status = initialStatus,
            createdAtMs = nowMs,
            anchorTimeMs = lastCandle.openTimeMs,
            boxEndTimeMs = lastCandle.openTimeMs + 24 * 60_000L,
            entryActivatedAtMs = if (isMarketEntry) nowMs else null,
            actualEntryPrice = if (isMarketEntry) zoneEntry.entryPrice else null,
            expiresAtMs = if (isMarketEntry) nowMs + 4 * 60 * 60_000L else nowMs + 90 * 60_000L
        )

        return DirectionEvaluation(
            direction = direction,
            score = score,
            hasSweep = true,
            hasStructureConfirm = true,
            signal = signal,
            missingReasons = emptyList(),
            triggerDescription = zoneEntry.validityText,
            nearestLiquidity = nearestDesc
        )
    }

    private data class ZoneEntryPlan(
        val executionType: EntryExecutionType,
        val entryPrice: Double,
        val validityText: String
    )

    private fun determineEntry(
        isBuy: Boolean,
        currentPrice: Double,
        lastCandle: Candle,
        fvg: FairValueGap?,
        ob: OrderBlock?,
        atr: Double
    ): ZoneEntryPlan {
        // Check if price is currently inside or rejecting off FVG or OB -> Market Entry
        val inFvg = fvg != null && currentPrice in fvg.bottom..fvg.top
        val inOb = ob != null && currentPrice in ob.bottom..ob.top
        val candleRejectsInDirection = if (isBuy) lastCandle.close > lastCandle.open else lastCandle.close < lastCandle.open

        if ((inFvg || inOb) && candleRejectsInDirection) {
            return ZoneEntryPlan(
                executionType = EntryExecutionType.MARKET_ENTRY,
                entryPrice = currentPrice,
                validityText = "Price mitigated entry zone with closed 1M ${if (isBuy) "bullish" else "bearish"} confirmation candle."
            )
        }

        // If an unmitigated FVG sits slightly away, propose Conditional Entry at FVG Consequent Encroachment (50%)
        if (fvg != null && !fvg.isMitigated) {
            val targetEntry = fvg.consequentEncroachment
            val dist = abs(currentPrice - targetEntry)
            if (dist <= atr * 4.0 && ((isBuy && targetEntry < currentPrice) || (!isBuy && targetEntry > currentPrice))) {
                return ZoneEntryPlan(
                    executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                    entryPrice = targetEntry,
                    validityText = "Wait for pullback into FVG 50% CE (${String.format("%.4f", targetEntry)}) followed by a 1M ${if (isBuy) "bullish" else "bearish"} rejection close."
                )
            }
        }

        // If an unmitigated OB sits within reach, propose Conditional Entry at OB proximal edge
        if (ob != null && !ob.isMitigated) {
            val targetEntry = if (isBuy) ob.top else ob.bottom
            val dist = abs(currentPrice - targetEntry)
            if (dist <= atr * 4.5 && ((isBuy && targetEntry < currentPrice) || (!isBuy && targetEntry > currentPrice))) {
                return ZoneEntryPlan(
                    executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                    entryPrice = targetEntry,
                    validityText = "Wait for retracement into Order Block (${String.format("%.4f", targetEntry)}) and ${if (isBuy) "bullish" else "bearish"} engulfing/rejection close."
                )
            }
        }

        // Otherwise immediate market entry if candle is aligned and close to impulse
        return if (candleRejectsInDirection) {
            ZoneEntryPlan(
                executionType = EntryExecutionType.MARKET_ENTRY,
                entryPrice = currentPrice,
                validityText = "Sweep + structure shift confirmed on closed 1M bar with momentum alignment."
            )
        } else {
            val triggerLevel = if (isBuy) lastCandle.high else lastCandle.low
            ZoneEntryPlan(
                executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                entryPrice = triggerLevel,
                validityText = "Enter only after 1M candle closes ${if (isBuy) "above" else "below"} ${String.format("%.4f", triggerLevel)} confirming continuation."
            )
        }
    }

    private fun calculateStructuralStopLoss(
        isBuy: Boolean,
        entryPrice: Double,
        sweep: LiquiditySweep,
        ob: OrderBlock?,
        atr: Double
    ): Double {
        val buffer = atr * atrStopBufferMultiplier
        return if (isBuy) {
            val structuralLow = min(sweep.sweepExtremePrice, ob?.bottom ?: sweep.sweepExtremePrice)
            min(structuralLow - buffer, entryPrice - atr * 0.8)
        } else {
            val structuralHigh = max(sweep.sweepExtremePrice, ob?.top ?: sweep.sweepExtremePrice)
            max(structuralHigh + buffer, entryPrice + atr * 0.8)
        }
    }

    private fun calculateLiquidityTargets(
        isBuy: Boolean,
        entryPrice: Double,
        risk: Double,
        pools: List<LiquidityLevel>,
        atr: Double
    ): Triple<Double, Double, Double>? {
        val opposing = pools
            .filter { if (isBuy) it.price > entryPrice + risk * minRiskRewardTp1 else it.price < entryPrice - risk * minRiskRewardTp1 }
            .sortedBy { abs(it.price - entryPrice) }

        val minStep = max(risk * 0.65, atr * 0.8)
        val selected = mutableListOf<Double>()

        for (pool in opposing) {
            if (selected.isEmpty()) {
                selected.add(pool.price)
            } else if (abs(pool.price - selected.last()) >= minStep) {
                selected.add(pool.price)
                if (selected.size == 3) break
            }
        }

        if (selected.isEmpty()) return null

        val tp1 = selected[0]
        val tp2 = selected.getOrElse(1) {
            if (isBuy) max(tp1 + risk * 0.9, entryPrice + risk * 2.1)
            else min(tp1 - risk * 0.9, entryPrice - risk * 2.1)
        }
        val tp3 = selected.getOrElse(2) {
            if (isBuy) max(tp2 + risk * 1.1, entryPrice + risk * 3.2)
            else min(tp2 - risk * 1.1, entryPrice - risk * 3.2)
        }
        return Triple(tp1, tp2, tp3)
    }

    private fun findNearestOpposingPool(
        pools: List<LiquidityLevel>,
        price: Double,
        isBuy: Boolean
    ): LiquidityLevel? {
        return pools
            .filter { if (isBuy) it.price > price else it.price < price }
            .minByOrNull { abs(it.price - price) }
    }

    private fun selectBestCandidate(
        buy: DirectionEvaluation,
        sell: DirectionEvaluation
    ): DirectionEvaluation {
        return when {
            buy.signal != null && sell.signal == null -> buy
            sell.signal != null && buy.signal == null -> sell
            buy.signal != null && sell.signal != null ->
                if (buy.score.totalScore >= sell.score.totalScore) buy else sell
            else -> if (buy.score.totalScore >= sell.score.totalScore) buy else sell
        }
    }

    private fun buildDevelopingSetup(
        symbol: String,
        buy: DirectionEvaluation,
        sell: DirectionEvaluation,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m1: TimeframeAnalysis,
        nowMs: Long
    ): DevelopingSetup {
        val preferred = if (m15.bias == MarketBias.BULLISH) buy
        else if (m15.bias == MarketBias.BEARISH) sell
        else if (buy.score.totalScore >= sell.score.totalScore) buy else sell

        val currentPrice = m1.lastClosedCandle?.close ?: 0.0
        val targetPool = if (preferred.direction == SignalDirection.BUY) {
            m15.liquidityLevels.plus(m5.liquidityLevels)
                .filter { it.side == LiquiditySide.SELL_SIDE && it.price < currentPrice }
                .maxByOrNull { it.price }
        } else {
            m15.liquidityLevels.plus(m5.liquidityLevels)
                .filter { it.side == LiquiditySide.BUY_SIDE && it.price > currentPrice }
                .minByOrNull { it.price }
        }

        val liquidityText = targetPool?.let {
            "${it.category.shortLabel} @ ${formatPrice(it.price, symbol)}"
        } ?: preferred.nearestLiquidity

        return DevelopingSetup(
            symbol = symbol,
            potentialDirection = preferred.direction,
            htfBias15m = m15.bias,
            mtfBias5m = m5.bias,
            ltfBias3m = m3.bias,
            nearestLiquidityTarget = liquidityText,
            entryTriggerDescription = preferred.triggerDescription,
            requiredConditions = preferred.missingReasons.ifEmpty {
                listOf("Wait for liquidity sweep + 1M CHoCH confirmation")
            },
            scoreBreakdown = preferred.score,
            reasonNoConfirmedSignal = preferred.missingReasons.firstOrNull()
                ?: "Awaiting liquidity sweep & structure shift",
            evaluatedAtMs = nowMs
        )
    }

    private fun buildPendingTrigger(
        direction: SignalDirection,
        fvg: FairValueGap?,
        ob: OrderBlock?,
        pool: LiquidityLevel?,
        symbol: String
    ): String {
        return if (direction == SignalDirection.BUY) {
            val poolTxt = pool?.let { formatPrice(it.price, symbol) } ?: "nearest SSL"
            val fvgTxt = fvg?.let { "retrace to Bullish FVG (${formatPrice(it.consequentEncroachment, symbol)})" }
                ?: ob?.let { "retrace to Bullish OB (${formatPrice(it.top, symbol)})" }
                ?: "form a Bullish FVG/OB"
            "1) Sweep SSL ($poolTxt) -> 2) Close Bullish 1M CHoCH/MSS -> 3) $fvgTxt."
        } else {
            val poolTxt = pool?.let { formatPrice(it.price, symbol) } ?: "nearest BSL"
            val fvgTxt = fvg?.let { "retrace to Bearish FVG (${formatPrice(it.consequentEncroachment, symbol)})" }
                ?: ob?.let { "retrace to Bearish OB (${formatPrice(it.bottom, symbol)})" }
                ?: "form a Bearish FVG/OB"
            "1) Sweep BSL ($poolTxt) -> 2) Close Bearish 1M CHoCH/MSS -> 3) $fvgTxt."
        }
    }

    private fun buildZoneInfo(fvg: FairValueGap?, ob: OrderBlock?, symbol: String): String {
        val parts = mutableListOf<String>()
        if (fvg != null) {
            parts.add("FVG ${formatPrice(fvg.bottom, symbol)}–${formatPrice(fvg.top, symbol)} (50% CE ${formatPrice(fvg.consequentEncroachment, symbol)})")
        }
        if (ob != null) {
            parts.add("OB ${formatPrice(ob.bottom, symbol)}–${formatPrice(ob.top, symbol)}")
        }
        return if (parts.isEmpty()) "Displacement impulse zone" else parts.joinToString(" | ")
    }

    private fun buildEmaInfo(
        ema9: Double?,
        ema20: Double?,
        ema50: Double?,
        ema200: Double?,
        isBuy: Boolean,
        symbol: String
    ): String {
        if (ema9 == null || ema20 == null) return "EMA warming up"
        val trend = if (isBuy && ema9 > ema20) "Bullish EMA 9>20" else if (!isBuy && ema9 < ema20) "Bearish EMA 9<20" else "EMA Mixed"
        val e50 = ema50?.let { " | 50: ${formatPrice(it, symbol)}" } ?: ""
        val e200 = ema200?.let { " | 200: ${formatPrice(it, symbol)}" } ?: ""
        return "$trend$e50$e200"
    }

    private fun buildRsiInfo(rsi: Double?, div: RsiDivergence): String {
        val r = rsi?.let { String.format("%.1f", it) } ?: "--"
        val d = when (div) {
            RsiDivergence.BULLISH_REGULAR -> " (Bullish Divergence)"
            RsiDivergence.BEARISH_REGULAR -> " (Bearish Divergence)"
            RsiDivergence.NONE -> ""
        }
        return "RSI(14): $r$d"
    }

    private fun formatPrice(price: Double, symbol: String): String {
        val decimals = when {
            symbol.contains("JPY") || symbol == "XAGUSD" -> 3
            symbol == "XRPUSDT" || symbol in setOf("EURUSD", "GBPUSD", "AUDUSD", "USDCAD") -> 5
            else -> 2
        }
        return String.format("%.${decimals}f", price)
    }
}
