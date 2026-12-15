package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.ConfidenceLevel
import com.example.domain.model.FairValueGap
import com.example.domain.model.ForecastEvidenceSnapshot
import com.example.domain.model.ForecastRecordStatus
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.LiquidityLevel
import com.example.domain.model.LiquiditySide
import com.example.domain.model.LiquiditySweep
import com.example.domain.model.LiquidityTargetPrediction
import com.example.domain.model.MarketBias
import com.example.domain.model.MarketForecast
import com.example.domain.model.MarketRegime
import com.example.domain.model.OrderBlock
import com.example.domain.model.PredictedBehaviorType
import com.example.domain.model.ReversalZonePrediction
import com.example.domain.model.RsiDivergence
import com.example.domain.model.SignalDirection
import com.example.domain.model.StructureBreakType
import com.example.domain.model.SwingType
import com.example.domain.model.Timeframe
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.ZoneDirection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Liquidity-Based Market Direction, Price Target & Reversal Zone Prediction Engine.
 *
 * Runs BEFORE trade signal generation to forecast:
 * 1. Most probable next market direction & behavior (sweep-reversal, FVG/OB reaction, continuation, or range)
 * 2. Ranked genuine liquidity targets (major external + minor internal) & expected movement distance
 * 3. Calibrated probabilities (Bullish/Bearish continuation, Reversal, TP1/TP2/TP3, SL-before-TP)
 * 4. Potential Reversal Zones & live exhaustion / failed-breakout monitoring
 * 5. Practical entry, structural invalidation, SL, RR, and time horizon
 */
object MarketPredictionEngine {

    fun predict(
        symbol: String,
        executionTimeframe: Timeframe,
        closedExecCandles: List<Candle>,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        execAnalysis: TimeframeAnalysis,
        profile: InstrumentScalpingProfile,
        config: ScalpingEngineConfig,
        bid: Double?,
        ask: Double?,
        nowMs: Long
    ): MarketForecast {
        val lastCandle = closedExecCandles.lastOrNull()
        val currentPrice = lastCandle?.close ?: 0.0
        val atr1m = execAnalysis.technicals.atr14.coerceAtLeast(1e-8)
        val spread = if (bid != null && ask != null && ask >= bid && bid > 0.0) {
            ask - bid
        } else {
            profile.estimatedSpreadPrice
        }

        // Horizon scales sensibly by execution timeframe
        val horizonBars = when (executionTimeframe) {
            Timeframe.M1 -> 15
            Timeframe.M3 -> 10
            Timeframe.M5 -> 8
            else -> 12
        }
        val tfMinutes = max(1, (executionTimeframe.intervalMs / 60_000L).toInt())

        val quant = QuantitativeMarketAnalyzer.analyze(
            closedExecCandles = closedExecCandles,
            m1Analysis = execAnalysis,
            m5Analysis = m5,
            m15Analysis = m15,
            horizonBars = horizonBars
        )

        if (lastCandle == null || closedExecCandles.size < 20 || currentPrice <= 0.0) {
            return buildInsufficientEvidenceForecast(
                symbol = symbol,
                executionTimeframe = executionTimeframe,
                currentPrice = currentPrice,
                quant = quant,
                nowMs = nowMs
            )
        }

        // 1. Evaluate multi-timeframe evidence & post-sweep reactions (do NOT assume sweep always reverses!)
        val evalEvidence = evaluateDirectionalEvidence(
            closedCandles = closedExecCandles,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            execAnalysis = execAnalysis,
            quant = quant,
            atr = atr1m
        )

        // 2. Calibrate Bullish / Bearish / Reversal probabilities via logistic blend + historical similarity
        val probs = computeDirectionalProbabilities(
            evidence = evalEvidence,
            quant = quant
        )

        val minDirMargin = if (quant.metrics.marketRegime == MarketRegime.VOLATILITY_COMPRESSION) 0.12 else 0.06
        val predictedDirection = when {
            probs.bullishProb >= probs.bearishProb + minDirMargin -> MarketBias.BULLISH
            probs.bearishProb >= probs.bullishProb + minDirMargin -> MarketBias.BEARISH
            else -> MarketBias.NEUTRAL
        }

        val effectiveDir = when (predictedDirection) {
            MarketBias.BULLISH -> SignalDirection.BUY
            MarketBias.BEARISH -> SignalDirection.SELL
            MarketBias.NEUTRAL -> if (probs.bullishProb >= probs.bearishProb) SignalDirection.BUY else SignalDirection.SELL
        }
        val isBuy = effectiveDir == SignalDirection.BUY

        // 3. Collect & rank real liquidity targets in predicted direction (Major External + Minor Internal)
        val allDirPools = collectDirectionalLiquidityPools(
            isBuy = isBuy,
            currentPrice = currentPrice,
            m1 = execAnalysis,
            m3 = m3,
            m5 = m5,
            m15 = m15,
            m30 = m30
        )

        // 4. Plan structural entry & invalidation BEFORE selecting targets so R:R is evaluated realistically
        val entryPlan = planEntryAndInvalidation(
            isBuy = isBuy,
            currentPrice = currentPrice,
            closedCandles = closedExecCandles,
            execAnalysis = execAnalysis,
            m3 = m3,
            atr = atr1m,
            spread = spread,
            config = config,
            profile = profile
        )

        val directionalEdgeProb = if (isBuy) probs.bullishProb else probs.bearishProb
        val totalExecCost = spread + profile.estimatedSlippagePrice * 2.0

        val rankedTargets = rankLiquidityTargets(
            isBuy = isBuy,
            currentPrice = currentPrice,
            plannedEntry = entryPlan.plannedEntry,
            stopLoss = entryPlan.stopLoss,
            pools = allDirPools,
            atr = atr1m,
            volAdjustedMove = quant.metrics.volatilityAdjustedExpectedMovePoints,
            directionalEdgeProb = directionalEdgeProb,
            totalExecCost = totalExecCost,
            quant = quant,
            profile = profile,
            symbol = symbol
        )

        // Select TP1 / TP2 / TP3 strictly from genuine liquidity pools (prioritizing 1:3, 1:4, 1:5 when supported)
        val riskDist = abs(entryPlan.plannedEntry - entryPlan.stopLoss).coerceAtLeast(atr1m * 0.35)
        val selectedTps = selectRealisticTargets(
            rankedTargets = rankedTargets,
            plannedEntry = entryPlan.plannedEntry,
            risk = riskDist,
            atr = atr1m,
            minPreferredRr = config.minRiskRewardTp1.coerceIn(1.5, 4.0)
        )

        val tp1Target = selectedTps.getOrNull(0)
        val tp2Target = selectedTps.getOrNull(1)
        val tp3Target = selectedTps.getOrNull(2)

        val tp1Price = tp1Target?.price
        val tp2Price = tp2Target?.price
        val tp3Price = tp3Target?.price

        val rr1 = tp1Price?.let { abs(it - entryPlan.plannedEntry) / riskDist }
        val rr2 = tp2Price?.let { abs(it - entryPlan.plannedEntry) / riskDist }
        val rr3 = tp3Price?.let { abs(it - entryPlan.plannedEntry) / riskDist }

        // 5. Estimate realistic expected price movement BEFORE trade signal generation
        val structuralTargetDist = tp1Price?.let { abs(it - currentPrice) }
            ?: rankedTargets.firstOrNull()?.distancePoints
            ?: quant.metrics.volatilityAdjustedExpectedMovePoints

        val volModelMove = quant.metrics.volatilityAdjustedExpectedMovePoints
        val expectedMove = if (rankedTargets.isNotEmpty()) {
            (0.50 * structuralTargetDist + 0.50 * volModelMove).coerceAtLeast(atr1m * 0.9)
        } else {
            volModelMove
        }
        val expectedMoveMin = min(expectedMove * 0.72, tp1Price?.let { abs(it - currentPrice) } ?: (expectedMove * 0.65))
            .coerceAtLeast(atr1m * 0.55)
        val expectedMoveMax = max(
            tp3Price?.let { abs(it - currentPrice) } ?: (expectedMove * 1.45),
            expectedMove * 1.25
        )

        // 6. Calibrate TP1 / TP2 / TP3 / SL-before-TP probabilities and Expected Value
        val tp1Cal = tp1Target?.let {
            QuantitativeMarketAnalyzer.calibrateBarrierProbabilities(
                targetDistancePoints = abs(it.price - entryPlan.plannedEntry),
                stopDistancePoints = riskDist,
                directionalEdgeProb = directionalEdgeProb,
                atr = atr1m,
                spreadAndSlippageCost = totalExecCost,
                historicalBaseRate = quant.similarity.targetReachBaseRate,
                historicalSamples = quant.similarity.sampleCount,
                poolStrength = if (it.isExternal) 3 else 2
            )
        }
        val tp2Cal = tp2Target?.let {
            QuantitativeMarketAnalyzer.calibrateBarrierProbabilities(
                targetDistancePoints = abs(it.price - entryPlan.plannedEntry),
                stopDistancePoints = riskDist,
                directionalEdgeProb = directionalEdgeProb,
                atr = atr1m,
                spreadAndSlippageCost = totalExecCost,
                historicalBaseRate = quant.similarity.targetReachBaseRate * 0.78,
                historicalSamples = quant.similarity.sampleCount,
                poolStrength = if (it.isExternal) 3 else 2
            )
        }
        val tp3Cal = tp3Target?.let {
            QuantitativeMarketAnalyzer.calibrateBarrierProbabilities(
                targetDistancePoints = abs(it.price - entryPlan.plannedEntry),
                stopDistancePoints = riskDist,
                directionalEdgeProb = directionalEdgeProb,
                atr = atr1m,
                spreadAndSlippageCost = totalExecCost,
                historicalBaseRate = quant.similarity.targetReachBaseRate * 0.58,
                historicalSamples = quant.similarity.sampleCount,
                poolStrength = if (it.isExternal) 3 else 2
            )
        }

        val tp1Prob = (tp1Cal?.tpReachProb ?: (directionalEdgeProb * 0.55)).coerceIn(0.08, 0.82)
        val tp2Prob = min(tp1Prob * 0.88, tp2Cal?.tpReachProb ?: (tp1Prob * 0.65)).coerceIn(0.05, tp1Prob)
        val tp3Prob = min(tp2Prob * 0.85, tp3Cal?.tpReachProb ?: (tp2Prob * 0.60)).coerceIn(0.03, tp2Prob)
        val slBeforeTpProb = (tp1Cal?.slBeforeTpProb ?: (1.0 - tp1Prob)).coerceIn(0.18, 0.92)

        val costR = totalExecCost / riskDist
        val evR = if (rr1 != null) {
            val blendedRewardR = 0.50 * rr1 + 0.30 * (rr2 ?: rr1) + 0.20 * (rr3 ?: rr2 ?: rr1)
            val weightedWinProb = 0.50 * tp1Prob + 0.30 * tp2Prob + 0.20 * tp3Prob
            (weightedWinProb * blendedRewardR) - (slBeforeTpProb * 1.0) - costR
        } else {
            0.0
        }

        // 7. Identify Potential Reversal Zone & check whether reversal structure is actively developing
        val reversalZone = predictReversalZone(
            isBuyForecast = isBuy,
            currentPrice = currentPrice,
            target1 = tp1Price,
            target2 = tp2Price,
            target3 = tp3Price,
            closedCandles = closedExecCandles,
            execAnalysis = execAnalysis,
            m3 = m3,
            m5 = m5,
            m15 = m15,
            quant = quant,
            atr = atr1m,
            symbol = symbol
        )

        // 8. Time horizon estimate
        val barsNeeded = (expectedMove / (atr1m * 0.38 * execAnalysis.technicals.volatilityExpansionRatio.coerceIn(0.65, 1.55)))
            .coerceIn(2.0, 45.0)
        val midMin = (barsNeeded * tfMinutes).roundToInt().coerceIn(3, 120)
        val minMin = (midMin * 0.55).roundToInt().coerceAtLeast(2)
        val maxMin = (midMin * 1.45).roundToInt().coerceAtLeast(minMin + 3)
        val horizonLabel = "$minMin–$maxMin min"

        // 9. Confidence assessment (never invent high confidence!)
        val dirMargin = abs(probs.bullishProb - probs.bearishProb)
        val hasEnoughData = closedExecCandles.size >= 45
        val confidence = when {
            !hasEnoughData || rankedTargets.isEmpty() -> ConfidenceLevel.LOW
            predictedDirection == MarketBias.NEUTRAL || dirMargin < 0.10 -> ConfidenceLevel.LOW
            dirMargin >= 0.22 && evalEvidence.hasStructuralDriver && tp1Target != null -> ConfidenceLevel.HIGH
            else -> ConfidenceLevel.MODERATE
        }
        val confidenceReason = buildConfidenceReason(
            confidence = confidence,
            dirMargin = dirMargin,
            samples = quant.similarity.sampleCount,
            hasTarget = tp1Target != null,
            hasStructuralDriver = evalEvidence.hasStructuralDriver,
            regime = quant.metrics.marketRegime
        )

        val mtfNotes = buildMultiTimeframeNotes(
            m15 = m15,
            m5 = m5,
            m3 = m3,
            m1 = execAnalysis,
            predictedDirection = predictedDirection,
            symbol = symbol
        )

        val invalidationCondition = if (isBuy) {
            "${executionTimeframe.label} close below structural invalidation ${formatPrice(entryPlan.structuralInvalidation, symbol)} " +
                "or bearish MSS breaking ${formatPrice(entryPlan.stopLoss, symbol)} negates bullish target path."
        } else {
            "${executionTimeframe.label} close above structural invalidation ${formatPrice(entryPlan.structuralInvalidation, symbol)} " +
                "or bullish MSS breaking ${formatPrice(entryPlan.stopLoss, symbol)} negates bearish target path."
        }

        val explanation = buildDetailedExplanation(
            symbol = symbol,
            currentPrice = currentPrice,
            predictedDirection = predictedDirection,
            behavior = evalEvidence.behavior,
            expectedMove = expectedMove,
            atr = atr1m,
            tp1 = tp1Target,
            tp2 = tp2Target,
            tp3 = tp3Target,
            reversalZone = reversalZone,
            quant = quant,
            evalEvidence = evalEvidence,
            confidence = confidence
        )

        val latestSweep = execAnalysis.recentSweeps.lastOrNull()
        val latestBreak = execAnalysis.structureBreaks.lastOrNull()

        return MarketForecast(
            id = "FCST_${symbol}_${executionTimeframe.code}_$nowMs",
            symbol = symbol,
            executionTimeframe = executionTimeframe,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
            revisionNumber = 1,
            status = ForecastRecordStatus.ACTIVE,
            currentPrice = currentPrice,
            predictedDirection = predictedDirection,
            predictedBehavior = evalEvidence.behavior,
            confidenceLevel = confidence,
            confidenceReason = confidenceReason,
            expectedMovePoints = expectedMove,
            expectedMoveMinPoints = expectedMoveMin,
            expectedMoveMaxPoints = expectedMoveMax,
            expectedMoveAtr = expectedMove / atr1m,
            mostProbableTarget = tp1Target,
            alternativeTargets = rankedTargets.drop(1).take(4),
            target1 = tp1Price,
            target2 = tp2Price,
            target3 = tp3Price,
            reversalZone = reversalZone,
            bullishContinuationProb = probs.bullishProb,
            bearishContinuationProb = probs.bearishProb,
            reversalProb = probs.reversalProb,
            tp1Prob = tp1Prob,
            tp2Prob = tp2Prob,
            tp3Prob = tp3Prob,
            slBeforeTpProb = slBeforeTpProb,
            plannedEntry = entryPlan.plannedEntry,
            structuralInvalidationLevel = entryPlan.structuralInvalidation,
            plannedStopLoss = entryPlan.stopLoss,
            riskRewardTp1 = rr1,
            riskRewardTp2 = rr2,
            riskRewardTp3 = rr3,
            expectedTimeHorizonLabel = horizonLabel,
            expectedHorizonMinMinutes = minMin,
            expectedHorizonMaxMinutes = maxMin,
            invalidationCondition = invalidationCondition,
            detailedExplanation = explanation,
            mathMetrics = quant.metrics.copy(expectedValueR = evR),
            multiTimeframeNotes = mtfNotes,
            evidenceSnapshot = ForecastEvidenceSnapshot(
                lastSweepTimeMs = latestSweep?.sweepTimeMs,
                lastSweepSide = latestSweep?.side,
                lastBreakTimeMs = latestBreak?.breakTimeMs,
                lastBreakType = latestBreak?.type,
                atrAtForecast = atr1m,
                volatilityRatioAtForecast = execAnalysis.technicals.volatilityExpansionRatio,
                liquidityPoolCount = execAnalysis.liquidityLevels.size + m5.liquidityLevels.size + m15.liquidityLevels.size,
                directionMarginProb = dirMargin
            )
        )
    }

    private data class DirectionalEvidence(
        val bullLogit: Double,
        val bearLogit: Double,
        val reversalPressure: Double,
        val behavior: PredictedBehaviorType,
        val hasStructuralDriver: Boolean,
        val sweepNarrative: String,
        val fvgObNarrative: String
    )

    private fun evaluateDirectionalEvidence(
        closedCandles: List<Candle>,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        execAnalysis: TimeframeAnalysis,
        quant: QuantitativeMarketAnalyzer.QuantitativeSnapshot,
        atr: Double
    ): DirectionalEvidence {
        val last = closedCandles.last()
        val prev = closedCandles.getOrNull(closedCandles.lastIndex - 1)
        var bullScore = 0.0
        var bearScore = 0.0
        var reversalPressure = 0.15
        var hasDriver = false

        // A. Evaluate Post-Sweep Reaction (NEVER assume sweep always reverses!)
        val latestSweep = execAnalysis.recentSweeps.lastOrNull()
        var sweepNarrative = "No fresh micro-sweep in recent bars"
        var behavior: PredictedBehaviorType? = null

        if (latestSweep != null) {
            val barsSince = (closedCandles.lastIndex - latestSweep.sweepCandleIndex).coerceAtLeast(0)
            if (barsSince <= 10) {
                hasDriver = true
                val postBars = closedCandles.subList(latestSweep.sweepCandleIndex, closedCandles.size)
                val postClose = postBars.last().close
                val levelPrice = latestSweep.level.price

                if (latestSweep.side == LiquiditySide.SELL_SIDE) {
                    // SSL swept: did price reject upward OR accept below SSL (bearish continuation)?
                    val rejectedUp = postClose > levelPrice && (latestSweep.wickRejectionRatio >= 0.26 || latestSweep.isConfirmedWithDisplacement)
                    val acceptedBelow = postClose < levelPrice - atr * 0.25 && postBars.count { it.close < levelPrice } >= 2
                    if (rejectedUp) {
                        val weight = if (latestSweep.isConfirmedWithDisplacement) 1.35 else 0.95
                        bullScore += weight
                        reversalPressure += 0.22
                        behavior = if (latestSweep.level.isExternal) {
                            PredictedBehaviorType.REVERSE_AFTER_LIQUIDITY_GRAB
                        } else {
                            PredictedBehaviorType.SWEEP_SSL_MOVE_UP
                        }
                        sweepNarrative = "SSL @ ${String.format(Locale.US, "%.2f", levelPrice)} swept & rejected upward (${barsSince}b ago)"
                    } else if (acceptedBelow) {
                        bearScore += 0.85
                        behavior = PredictedBehaviorType.CONTINUE_MOMENTUM
                        sweepNarrative = "SSL @ ${String.format(Locale.US, "%.2f", levelPrice)} broke & accepted below (bearish continuation)"
                    } else {
                        bullScore += 0.35
                        sweepNarrative = "SSL @ ${String.format(Locale.US, "%.2f", levelPrice)} probed; awaiting post-sweep confirmation"
                    }
                } else {
                    val rejectedDown = postClose < levelPrice && (latestSweep.wickRejectionRatio >= 0.26 || latestSweep.isConfirmedWithDisplacement)
                    val acceptedAbove = postClose > levelPrice + atr * 0.25 && postBars.count { it.close > levelPrice } >= 2
                    if (rejectedDown) {
                        val weight = if (latestSweep.isConfirmedWithDisplacement) 1.35 else 0.95
                        bearScore += weight
                        reversalPressure += 0.22
                        behavior = if (latestSweep.level.isExternal) {
                            PredictedBehaviorType.REVERSE_AFTER_LIQUIDITY_GRAB
                        } else {
                            PredictedBehaviorType.SWEEP_BSL_MOVE_DOWN
                        }
                        sweepNarrative = "BSL @ ${String.format(Locale.US, "%.2f", levelPrice)} swept & rejected downward (${barsSince}b ago)"
                    } else if (acceptedAbove) {
                        bullScore += 0.85
                        behavior = PredictedBehaviorType.CONTINUE_MOMENTUM
                        sweepNarrative = "BSL @ ${String.format(Locale.US, "%.2f", levelPrice)} broke & accepted above (bullish continuation)"
                    } else {
                        bearScore += 0.35
                        sweepNarrative = "BSL @ ${String.format(Locale.US, "%.2f", levelPrice)} probed; awaiting post-sweep confirmation"
                    }
                }
            }
        }

        // B. Market Structure (BOS / CHoCH / MSS across 1M, 3M, 5M, 15M)
        val execBreak = execAnalysis.structureBreaks.lastOrNull()
        if (execBreak != null) {
            hasDriver = true
            val isBullBreak = execBreak.type == StructureBreakType.BULLISH_BOS ||
                execBreak.type == StructureBreakType.BULLISH_CHOCH ||
                execBreak.type == StructureBreakType.BULLISH_MSS
            val weight = when (execBreak.type) {
                StructureBreakType.BULLISH_MSS, StructureBreakType.BEARISH_MSS -> 1.15
                StructureBreakType.BULLISH_CHOCH, StructureBreakType.BEARISH_CHOCH -> 0.95
                else -> 0.70
            }
            if (isBullBreak) bullScore += weight else bearScore += weight
            if (execBreak.type == StructureBreakType.BULLISH_CHOCH || execBreak.type == StructureBreakType.BEARISH_CHOCH ||
                execBreak.type == StructureBreakType.BULLISH_MSS || execBreak.type == StructureBreakType.BEARISH_MSS
            ) {
                reversalPressure += 0.18
            }
        }

        // Higher-timeframe contextual weighting (15M & 5M guide context without blindly blocking strong 1M setups)
        when (m15.bias) {
            MarketBias.BULLISH -> bullScore += 0.55
            MarketBias.BEARISH -> bearScore += 0.55
            MarketBias.NEUTRAL -> {}
        }
        when (m5.bias) {
            MarketBias.BULLISH -> bullScore += 0.55
            MarketBias.BEARISH -> bearScore += 0.55
            MarketBias.NEUTRAL -> {}
        }
        when (m3.bias) {
            MarketBias.BULLISH -> bullScore += 0.40
            MarketBias.BEARISH -> bearScore += 0.40
            MarketBias.NEUTRAL -> {}
        }
        if (m30?.bias == MarketBias.BULLISH) bullScore += 0.25
        else if (m30?.bias == MarketBias.BEARISH) bearScore += 0.25

        // C. FVG & Order Block Proximity + Reaction
        var fvgObNarrative = "No active FVG/OB reaction in immediate range"
        val bullFvgTap = execAnalysis.fairValueGaps.lastOrNull {
            it.direction == ZoneDirection.BULLISH && !it.isInvalidated && last.low <= it.top + atr * 0.25 && last.close >= it.bottom
        }
        val bearFvgTap = execAnalysis.fairValueGaps.lastOrNull {
            it.direction == ZoneDirection.BEARISH && !it.isInvalidated && last.high >= it.bottom - atr * 0.25 && last.close <= it.top
        }
        val bullObTap = execAnalysis.orderBlocks.lastOrNull {
            it.direction == ZoneDirection.BULLISH && !it.isInvalidated && last.low <= it.top + atr * 0.25 && last.close >= it.bottom
        }
        val bearObTap = execAnalysis.orderBlocks.lastOrNull {
            it.direction == ZoneDirection.BEARISH && !it.isInvalidated && last.high >= it.bottom - atr * 0.25 && last.close <= it.top
        }

        if (bullFvgTap != null || bullObTap != null) {
            hasDriver = true
            bullScore += if (bullFvgTap != null && bullObTap != null) 0.90 else 0.60
            fvgObNarrative = "Reacting inside Bullish ${if (bullFvgTap != null) "FVG" else "OB"}"
            if (behavior == null) behavior = PredictedBehaviorType.REACT_FROM_FVG_OR_OB
        }
        if (bearFvgTap != null || bearObTap != null) {
            hasDriver = true
            bearScore += if (bearFvgTap != null && bearObTap != null) 0.90 else 0.60
            fvgObNarrative = "Reacting inside Bearish ${if (bearFvgTap != null) "FVG" else "OB"}"
            if (behavior == null) behavior = PredictedBehaviorType.REACT_FROM_FVG_OR_OB
        }

        // D. Momentum, Velocity, Acceleration, EMA & RSI Divergence (supporting tools)
        val tech = execAnalysis.technicals
        if (tech.ema9 != null && tech.ema20 != null) {
            if (tech.ema9 > tech.ema20 && last.close > tech.ema20) bullScore += 0.35
            else if (tech.ema9 < tech.ema20 && last.close < tech.ema20) bearScore += 0.35
        }
        if (tech.rsiDivergence == RsiDivergence.BULLISH_REGULAR) {
            bullScore += 0.45
            reversalPressure += 0.20
        } else if (tech.rsiDivergence == RsiDivergence.BEARISH_REGULAR) {
            bearScore += 0.45
            reversalPressure += 0.20
        }
        if (quant.metrics.velocityPerBar > 0.22) bullScore += 0.30
        else if (quant.metrics.velocityPerBar < -0.22) bearScore += 0.30

        // Detect momentum deceleration against current velocity -> increases reversal pressure
        if (quant.metrics.velocityPerBar > 0.25 && quant.metrics.accelerationPerBar < -0.20) {
            reversalPressure += 0.15
        } else if (quant.metrics.velocityPerBar < -0.25 && quant.metrics.accelerationPerBar > 0.20) {
            reversalPressure += 0.15
        }

        // E. Unswept nearby opposing liquidity draw (magnetic pull)
        val nearSsl = execAnalysis.liquidityLevels.any { !it.isSwept && it.side == LiquiditySide.SELL_SIDE && it.price < last.close && (last.close - it.price) <= atr * 3.0 }
        val nearBsl = execAnalysis.liquidityLevels.any { !it.isSwept && it.side == LiquiditySide.BUY_SIDE && it.price > last.close && (it.price - last.close) <= atr * 3.0 }
        if (nearBsl && !nearSsl) bullScore += 0.20
        if (nearSsl && !nearBsl) bearScore += 0.20

        // Resolve behavior type if not already set by sweep/FVG
        val resolvedBehavior = behavior ?: when {
            quant.metrics.marketRegime == MarketRegime.VOLATILITY_COMPRESSION ->
                PredictedBehaviorType.RANGE_CONSOLIDATION
            quant.metrics.trendStrengthScore >= 55.0 && abs(bullScore - bearScore) >= 0.65 ->
                PredictedBehaviorType.CONTINUE_MOMENTUM
            nearBsl || nearSsl ->
                PredictedBehaviorType.CONTINUE_TOWARD_OPPOSING_LIQUIDITY
            else ->
                PredictedBehaviorType.RANGE_CONSOLIDATION
        }

        // Displacement candle confirmation boost
        if (prev != null && TechnicalIndicators.isDisplacementCandle(last, atr)) {
            if (last.close > last.open) bullScore += 0.45 else bearScore += 0.45
        }

        return DirectionalEvidence(
            bullLogit = bullScore,
            bearLogit = bearScore,
            reversalPressure = reversalPressure.coerceIn(0.08, 0.78),
            behavior = resolvedBehavior,
            hasStructuralDriver = hasDriver,
            sweepNarrative = sweepNarrative,
            fvgObNarrative = fvgObNarrative
        )
    }

    private data class ProbTuple(
        val bullishProb: Double,
        val bearishProb: Double,
        val reversalProb: Double
    )

    private fun computeDirectionalProbabilities(
        evidence: DirectionalEvidence,
        quant: QuantitativeMarketAnalyzer.QuantitativeSnapshot
    ): ProbTuple {
        val diff = (evidence.bullLogit - evidence.bearLogit).coerceIn(-3.5, 3.5)
        // Logistic transform with temperature scaling so probabilities are realistic (never 99%/1%)
        val structuralBullProb = 1.0 / (1.0 + exp(-diff * 0.85))
        val simWeight = (quant.similarity.sampleCount / 25.0).coerceIn(0.0, 0.30)
        val bullProb = ((1.0 - simWeight) * structuralBullProb + simWeight * quant.similarity.bullishRate)
            .coerceIn(0.14, 0.86)
        val bearProb = (1.0 - bullProb).coerceIn(0.14, 0.86)
        return ProbTuple(
            bullishProb = bullProb,
            bearishProb = bearProb,
            reversalProb = evidence.reversalPressure
        )
    }

    private fun collectDirectionalLiquidityPools(
        isBuy: Boolean,
        currentPrice: Double,
        m1: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m15: TimeframeAnalysis,
        m30: TimeframeAnalysis?
    ): List<LiquidityLevel> {
        val targetSide = if (isBuy) LiquiditySide.BUY_SIDE else LiquiditySide.SELL_SIDE
        val targetSwingType = if (isBuy) SwingType.HIGH else SwingType.LOW
        val targetCat = if (isBuy) LiquidityCategory.BSL else LiquidityCategory.SSL
        val oppZoneDir = if (isBuy) ZoneDirection.BEARISH else ZoneDirection.BULLISH

        val raw = mutableListOf<LiquidityLevel>()
        listOfNotNull(m1, m3, m5, m15, m30).forEach { tf ->
            raw.addAll(tf.liquidityLevels.filter { it.side == targetSide })
            tf.swings.filter { it.type == targetSwingType }.takeLast(14).forEach { sp ->
                raw.add(
                    LiquidityLevel(
                        id = "PRED_SW_${tf.timeframe.code}_${sp.timeMs}",
                        category = targetCat,
                        side = targetSide,
                        price = sp.price,
                        startTimeMs = sp.timeMs,
                        endTimeMs = sp.timeMs,
                        isExternal = sp.isExternal || tf.timeframe == Timeframe.M15 || tf.timeframe == Timeframe.M30,
                        strength = if (tf.timeframe == Timeframe.M15 || tf.timeframe == Timeframe.M30) 3 else if (sp.isExternal) 3 else 2
                    )
                )
            }
            tf.orderBlocks.filter { it.direction == oppZoneDir && !it.isInvalidated }.forEach { ob ->
                raw.add(
                    LiquidityLevel(
                        id = "PRED_OB_${ob.id}",
                        category = LiquidityCategory.INTERNAL,
                        side = targetSide,
                        price = if (isBuy) ob.bottom else ob.top,
                        startTimeMs = ob.createdTimeMs,
                        endTimeMs = ob.createdTimeMs,
                        isExternal = tf.timeframe == Timeframe.M15,
                        strength = 2
                    )
                )
            }
            tf.fairValueGaps.filter { it.direction == oppZoneDir && !it.isInvalidated }.forEach { fvg ->
                raw.add(
                    LiquidityLevel(
                        id = "PRED_FVG_${fvg.id}",
                        category = LiquidityCategory.INTERNAL,
                        side = targetSide,
                        price = if (isBuy) fvg.bottom else fvg.top,
                        startTimeMs = fvg.createdTimeMs,
                        endTimeMs = fvg.createdTimeMs,
                        isExternal = false,
                        strength = 2
                    )
                )
            }
        }

        return raw
            .filter { if (isBuy) it.price > currentPrice else it.price < currentPrice }
            .distinctBy { String.format(Locale.US, "%.4f", it.price) }
            .sortedBy { abs(it.price - currentPrice) }
    }

    private data class PlannedEntryInfo(
        val plannedEntry: Double,
        val stopLoss: Double,
        val structuralInvalidation: Double
    )

    private fun planEntryAndInvalidation(
        isBuy: Boolean,
        currentPrice: Double,
        closedCandles: List<Candle>,
        execAnalysis: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        atr: Double,
        spread: Double,
        config: ScalpingEngineConfig,
        profile: InstrumentScalpingProfile
    ): PlannedEntryInfo {
        val dirZone = if (isBuy) ZoneDirection.BULLISH else ZoneDirection.BEARISH
        val fvg = execAnalysis.fairValueGaps.lastOrNull {
            it.direction == dirZone && !it.isInvalidated && abs(currentPrice - it.consequentEncroachment) <= atr * 2.2
        } ?: m3.fairValueGaps.lastOrNull {
            it.direction == dirZone && !it.isInvalidated && abs(currentPrice - it.consequentEncroachment) <= atr * 2.4
        }
        val ob = execAnalysis.orderBlocks.lastOrNull {
            it.direction == dirZone && !it.isInvalidated && abs(currentPrice - (if (isBuy) it.top else it.bottom)) <= atr * 2.2
        }

        val plannedEntry = when {
            fvg != null && ((isBuy && fvg.consequentEncroachment <= currentPrice + atr * 0.2) || (!isBuy && fvg.consequentEncroachment >= currentPrice - atr * 0.2)) ->
                fvg.consequentEncroachment
            ob != null && ((isBuy && ob.top <= currentPrice + atr * 0.2) || (!isBuy && ob.bottom >= currentPrice - atr * 0.2)) ->
                if (isBuy) ob.top else ob.bottom
            else -> currentPrice
        }

        val recentBars = closedCandles.takeLast(6)
        val swingInvalidation = if (isBuy) {
            val swingLow = execAnalysis.swings.lastOrNull { it.type == SwingType.LOW && it.price < plannedEntry }?.price
            val barLow = recentBars.minOfOrNull { it.low } ?: (plannedEntry - atr)
            min(swingLow ?: barLow, barLow).coerceAtLeast(plannedEntry - atr * profile.maxSlAtrMultiple)
        } else {
            val swingHigh = execAnalysis.swings.lastOrNull { it.type == SwingType.HIGH && it.price > plannedEntry }?.price
            val barHigh = recentBars.maxOfOrNull { it.high } ?: (plannedEntry + atr)
            max(swingHigh ?: barHigh, barHigh).coerceAtMost(plannedEntry + atr * profile.maxSlAtrMultiple)
        }

        val buffer = atr * config.atrStopBufferMultiplier + spread * 0.5
        val rawSlDist = abs(plannedEntry - swingInvalidation) + buffer
        val clampedSlDist = rawSlDist.coerceIn(atr * config.minSlAtrMultiple, atr * profile.maxSlAtrMultiple)
        val stopLoss = if (isBuy) plannedEntry - clampedSlDist else plannedEntry + clampedSlDist

        return PlannedEntryInfo(
            plannedEntry = plannedEntry,
            stopLoss = stopLoss,
            structuralInvalidation = swingInvalidation
        )
    }

    private fun rankLiquidityTargets(
        isBuy: Boolean,
        currentPrice: Double,
        plannedEntry: Double,
        stopLoss: Double,
        pools: List<LiquidityLevel>,
        atr: Double,
        volAdjustedMove: Double,
        directionalEdgeProb: Double,
        totalExecCost: Double,
        quant: QuantitativeMarketAnalyzer.QuantitativeSnapshot,
        profile: InstrumentScalpingProfile,
        symbol: String
    ): List<LiquidityTargetPrediction> {
        val maxReach = min(atr * profile.maxTp3AtrMultiple * 1.25, currentPrice * (profile.maxTp3PercentOfPrice / 100.0) * 1.25)
        val risk = abs(plannedEntry - stopLoss).coerceAtLeast(atr * 0.35)

        return pools
            .filter { abs(it.price - currentPrice) in (atr * 0.35)..maxReach }
            .map { pool ->
                val dist = abs(pool.price - currentPrice)
                val distAtr = dist / atr
                val barrier = QuantitativeMarketAnalyzer.calibrateBarrierProbabilities(
                    targetDistancePoints = abs(pool.price - plannedEntry),
                    stopDistancePoints = risk,
                    directionalEdgeProb = directionalEdgeProb,
                    atr = atr,
                    spreadAndSlippageCost = totalExecCost,
                    historicalBaseRate = quant.similarity.targetReachBaseRate,
                    historicalSamples = quant.similarity.sampleCount,
                    poolStrength = pool.strength
                )
                val tagPrefix = if (pool.isExternal) "External ${pool.category.shortLabel}" else pool.category.shortLabel
                LiquidityTargetPrediction(
                    price = pool.price,
                    label = "$tagPrefix @ ${formatPrice(pool.price, symbol)}",
                    category = pool.category,
                    side = pool.side,
                    isExternal = pool.isExternal,
                    reachProbability = barrier.tpReachProb,
                    distancePoints = dist,
                    distanceAtr = distAtr,
                    tierRank = 0
                )
            }
            .sortedByDescending { target ->
                // Rank by probability weighted by structural strength and proximity to volatility-adjusted move
                val volMatch = 1.0 - (abs(target.distancePoints - volAdjustedMove) / max(volAdjustedMove, atr)).coerceIn(0.0, 0.7)
                target.reachProbability * 0.70 + (if (target.isExternal) 0.15 else 0.05) + volMatch * 0.15
            }
            .mapIndexed { idx, t -> t.copy(tierRank = idx + 1) }
    }

    private fun selectRealisticTargets(
        rankedTargets: List<LiquidityTargetPrediction>,
        plannedEntry: Double,
        risk: Double,
        atr: Double,
        minPreferredRr: Double
    ): List<LiquidityTargetPrediction> {
        if (rankedTargets.isEmpty()) return emptyList()
        val byDist = rankedTargets.sortedBy { abs(it.price - plannedEntry) }
        val minStep = max(risk * 0.35, atr * 0.25)

        // Prioritize 1:3, 1:4, 1:5 when genuine liquidity supports it; otherwise take nearest valid liquidity without fabricating!
        val tp1 = byDist.firstOrNull { abs(it.price - plannedEntry) / risk >= minPreferredRr }
            ?: byDist.firstOrNull { abs(it.price - plannedEntry) >= atr * 0.8 }
            ?: byDist.first()

        val tp1Dist = abs(tp1.price - plannedEntry)
        val tp2 = byDist.firstOrNull {
            val d = abs(it.price - plannedEntry)
            d >= tp1Dist + minStep && (d / risk) >= max(4.0, (tp1Dist / risk) + 0.5)
        } ?: byDist.firstOrNull { abs(it.price - plannedEntry) >= tp1Dist + minStep }

        val tp2Dist = tp2?.let { abs(it.price - plannedEntry) } ?: tp1Dist
        val tp3 = byDist.firstOrNull {
            val d = abs(it.price - plannedEntry)
            d >= tp2Dist + minStep && (d / risk) >= max(5.0, (tp2Dist / risk) + 0.5)
        } ?: byDist.firstOrNull { abs(it.price - plannedEntry) >= tp2Dist + minStep }

        return listOfNotNull(tp1, tp2, tp3)
    }

    private fun predictReversalZone(
        isBuyForecast: Boolean,
        currentPrice: Double,
        target1: Double?,
        target2: Double?,
        target3: Double?,
        closedCandles: List<Candle>,
        execAnalysis: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m15: TimeframeAnalysis,
        quant: QuantitativeMarketAnalyzer.QuantitativeSnapshot,
        atr: Double,
        symbol: String
    ): ReversalZonePrediction? {
        val oppSide = if (isBuyForecast) LiquiditySide.BUY_SIDE else LiquiditySide.SELL_SIDE
        val oppZoneDir = if (isBuyForecast) ZoneDirection.BEARISH else ZoneDirection.BULLISH
        val oppSwingType = if (isBuyForecast) SwingType.HIGH else SwingType.LOW

        val drivers = mutableListOf<String>()
        val candidatePrices = mutableListOf<Double>()

        // 1. Opposing external/major liquidity pools near projected target path
        val oppPools = (m15.liquidityLevels + m5.liquidityLevels + execAnalysis.liquidityLevels)
            .filter { it.side == oppSide && (if (isBuyForecast) it.price > currentPrice else it.price < currentPrice) }
            .sortedBy { abs(it.price - (target2 ?: target1 ?: currentPrice)) }
        oppPools.firstOrNull()?.let {
            candidatePrices.add(it.price)
            drivers.add("Opposing ${it.category.shortLabel} @ ${formatPrice(it.price, symbol)}")
        }

        // 2. Opposing Order Block / FVG supply or demand zone
        val oppOb = (m5.orderBlocks + m3.orderBlocks + execAnalysis.orderBlocks)
            .firstOrNull { it.direction == oppZoneDir && !it.isInvalidated && (if (isBuyForecast) it.bottom > currentPrice else it.top < currentPrice) }
        oppOb?.let {
            candidatePrices.add((it.top + it.bottom) / 2.0)
            drivers.add("Unmitigated ${if (isBuyForecast) "Supply/Bearish" else "Demand/Bullish"} OB")
        }

        val oppFvg = (m5.fairValueGaps + execAnalysis.fairValueGaps)
            .firstOrNull { it.direction == oppZoneDir && !it.isInvalidated && (if (isBuyForecast) it.bottom > currentPrice else it.top < currentPrice) }
        oppFvg?.let {
            candidatePrices.add(it.consequentEncroachment)
            drivers.add("Opposing FVG CE @ ${formatPrice(it.consequentEncroachment, symbol)}")
        }

        // 3. Historical reaction zones (clustered swing reversals in lookback)
        val swingCluster = (m15.swings + m5.swings)
            .filter { it.type == oppSwingType && (if (isBuyForecast) it.price > currentPrice else it.price < currentPrice) }
            .minByOrNull { abs(it.price - (target2 ?: target1 ?: currentPrice)) }
        swingCluster?.let {
            candidatePrices.add(it.price)
            drivers.add("Historical swing reaction @ ${formatPrice(it.price, symbol)}")
        }

        // 4. Fibonacci extension confluence if aligned
        execAnalysis.technicals.fibonacci?.let { fib ->
            val ext = if (isBuyForecast && fib.isUpswing) fib.ext1272 else if (!isBuyForecast && !fib.isUpswing) fib.ext1272 else null
            if (ext != null && (if (isBuyForecast) ext > currentPrice else ext < currentPrice)) {
                candidatePrices.add(ext)
                drivers.add("Fib 1.272 extension confluence")
            }
        }

        val center = when {
            candidatePrices.isNotEmpty() -> {
                val anchor = target3 ?: target2 ?: target1 ?: candidatePrices.first()
                candidatePrices.minByOrNull { abs(it - anchor) } ?: candidatePrices.average()
            }
            target2 != null -> target2
            target1 != null -> target1
            else -> return null
        }

        val halfBand = max(atr * 0.45, abs(center) * 0.00025)
        val zoneLow = center - halfBand
        val zoneHigh = center + halfBand

        // Evaluate whether a GENUINE reversal structure is currently developing (do NOT assume automatic reversal at TP!)
        val last = closedCandles.last()
        val prev = closedCandles.getOrNull(closedCandles.lastIndex - 1)
        val nearZone = currentPrice in (zoneLow - atr * 0.4)..(zoneHigh + atr * 0.4)
        val rsi = execAnalysis.technicals.rsi14
        val momentumExhaustion = (isBuyForecast && quant.metrics.velocityPerBar > 0.1 && quant.metrics.accelerationPerBar < -0.18) ||
            (!isBuyForecast && quant.metrics.velocityPerBar < -0.1 && quant.metrics.accelerationPerBar > 0.18) ||
            (isBuyForecast && (rsi ?: 50.0) >= 68.0) ||
            (!isBuyForecast && (rsi ?: 50.0) <= 32.0)
        val volContraction = execAnalysis.technicals.volatilityExpansionRatio <= 0.78
        val reversalCandle = prev != null && if (isBuyForecast) {
            val upperWick = last.high - max(last.open, last.close)
            val range = (last.high - last.low).coerceAtLeast(1e-8)
            (upperWick / range >= 0.35 && last.close < last.open) || (last.high > prev.high && last.close < prev.low)
        } else {
            val lowerWick = min(last.open, last.close) - last.low
            val range = (last.high - last.low).coerceAtLeast(1e-8)
            (lowerWick / range >= 0.35 && last.close > last.open) || (last.low < prev.low && last.close > prev.high)
        }
        val rsiDiv = (isBuyForecast && execAnalysis.technicals.rsiDivergence == RsiDivergence.BEARISH_REGULAR) ||
            (!isBuyForecast && execAnalysis.technicals.rsiDivergence == RsiDivergence.BULLISH_REGULAR)

        if (momentumExhaustion) drivers.add("Momentum deceleration / RSI stretch")
        if (volContraction) drivers.add("Volatility contraction near reaction level")
        if (rsiDiv) drivers.add("Regular RSI divergence")
        if (reversalCandle) drivers.add("Rejection / failed-breakout candle")

        val developingReversal = nearZone && (reversalCandle || rsiDiv || (momentumExhaustion && volContraction))
        val developingNote = when {
            developingReversal -> "LIVE WARNING: Reversal structure developing inside ${formatPrice(zoneLow, symbol)}–${formatPrice(zoneHigh, symbol)} (absorption/exhaustion detected)."
            nearZone -> "Price approaching potential reversal zone; monitor for rejection or failed breakout (no automatic reversal assumed)."
            else -> "Projected reaction zone where ${if (isBuyForecast) "bullish" else "bearish"} momentum may slow or face liquidity absorption."
        }

        val strength = (35 + drivers.distinct().size * 14 + (if (developingReversal) 15 else 0)).coerceIn(25, 95)

        return ReversalZonePrediction(
            zoneLow = zoneLow,
            zoneHigh = zoneHigh,
            centerPrice = center,
            opposingDirection = if (isBuyForecast) SignalDirection.SELL else SignalDirection.BUY,
            strengthScore = strength,
            drivers = drivers.distinct().take(5),
            isDevelopingReversal = developingReversal,
            developingNote = developingNote
        )
    }

    private fun buildConfidenceReason(
        confidence: ConfidenceLevel,
        dirMargin: Double,
        samples: Int,
        hasTarget: Boolean,
        hasStructuralDriver: Boolean,
        regime: MarketRegime
    ): String = when (confidence) {
        ConfidenceLevel.HIGH ->
            "Strong liquidity/structure convergence (${String.format(Locale.US, "%.0f", dirMargin * 100)}% directional margin, $samples historical pattern matches, ${regime.label})."
        ConfidenceLevel.MODERATE ->
            "Moderate directional edge (${String.format(Locale.US, "%.0f", dirMargin * 100)}% margin, $samples historical matches); await 1M trigger confirmation before execution."
        ConfidenceLevel.LOW ->
            if (!hasTarget) "Insufficient clean opposing liquidity within scalp range."
            else if (!hasStructuralDriver) "Weak liquidity/structure catalyst in current ${regime.label} regime."
            else "Mixed directional evidence (${String.format(Locale.US, "%.0f", dirMargin * 100)}% margin, $samples historical matches) — low confidence."
        ConfidenceLevel.INSUFFICIENT_EVIDENCE ->
            "Insufficient closed historical candles to calibrate probability distribution."
    }

    private fun buildMultiTimeframeNotes(
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m1: TimeframeAnalysis,
        predictedDirection: MarketBias,
        symbol: String
    ): List<String> {
        val m15Liq = m15.liquidityLevels.firstOrNull { !it.isSwept }
            ?.let { "${it.category.shortLabel} @ ${formatPrice(it.price, symbol)}" } ?: "Balanced"
        val m5Break = m5.structureBreaks.lastOrNull()?.type?.name?.replace("_", " ") ?: m5.bias.label
        val m3Fvg = m3.fairValueGaps.lastOrNull { !it.isInvalidated }
            ?.let { "${it.direction.name} FVG @ ${formatPrice(it.consequentEncroachment, symbol)}" } ?: m3.bias.label
        val m1Note = if (m1.bias == predictedDirection) {
            "1M execution aligned (${m1.recentSweeps.size} sweeps, ${m1.fairValueGaps.size} FVGs)"
        } else {
            "1M micro-execution independent of HTF (${m1.recentSweeps.size} sweeps, ${m1.structureBreaks.size} breaks)"
        }
        return listOf(
            "15M Context: ${m15.bias.label} • Key Pool: $m15Liq",
            "5M Structure: ${m5.bias.label} • Last Shift: $m5Break",
            "3M Behavior: ${m3.bias.label} • Zone: $m3Fvg",
            "1M Execution: $m1Note"
        )
    }

    private fun buildDetailedExplanation(
        symbol: String,
        currentPrice: Double,
        predictedDirection: MarketBias,
        behavior: PredictedBehaviorType,
        expectedMove: Double,
        atr: Double,
        tp1: LiquidityTargetPrediction?,
        tp2: LiquidityTargetPrediction?,
        tp3: LiquidityTargetPrediction?,
        reversalZone: ReversalZonePrediction?,
        quant: QuantitativeMarketAnalyzer.QuantitativeSnapshot,
        evalEvidence: DirectionalEvidence,
        confidence: ConfidenceLevel
    ): String {
        val parts = mutableListOf<String>()
        parts.add(
            "$symbol @ ${formatPrice(currentPrice, symbol)} forecasts ${predictedDirection.label} (${behavior.label}, ${confidence.label})."
        )
        parts.add(
            "Structure & Liquidity: ${evalEvidence.sweepNarrative}; ${evalEvidence.fvgObNarrative}."
        )
        parts.add(
            "Expected Move: ~${formatPrice(expectedMove, symbol)} (${String.format(Locale.US, "%.2f", expectedMove / atr)}x ATR) " +
                "in ${quant.metrics.marketRegime.label} regime (Trend ${String.format(Locale.US, "%.0f", quant.metrics.trendStrengthScore)}/100, R²=${String.format(Locale.US, "%.2f", quant.metrics.regressionR2)})."
        )
        if (tp1 != null) {
            val tList = listOfNotNull(tp1, tp2, tp3).joinToString(" -> ") {
                "${it.label} (${String.format(Locale.US, "%.0f", it.reachProbability * 100)}%)"
            }
            parts.add("Liquidity Targets: $tList.")
        }
        if (reversalZone != null) {
            parts.add(
                "Potential Reversal Zone: ${formatPrice(reversalZone.zoneLow, symbol)}–${formatPrice(reversalZone.zoneHigh, symbol)} " +
                    "(${reversalZone.drivers.take(2).joinToString(", ")})."
            )
        }
        parts.add(
            "Historical Similarity: ${quant.similarity.sampleCount} comparable windows matched " +
                "(${String.format(Locale.US, "%.0f", quant.metrics.historicalMatchedDirectionRate * 100)}% directional alignment, " +
                "EV ${if (quant.metrics.expectedValueR >= 0) "+" else ""}${String.format(Locale.US, "%.2f", quant.metrics.expectedValueR)}R)."
        )
        return parts.joinToString(" ")
    }

    private fun buildInsufficientEvidenceForecast(
        symbol: String,
        executionTimeframe: Timeframe,
        currentPrice: Double,
        quant: QuantitativeMarketAnalyzer.QuantitativeSnapshot,
        nowMs: Long
    ): MarketForecast {
        return MarketForecast(
            id = "FCST_${symbol}_${executionTimeframe.code}_$nowMs",
            symbol = symbol,
            executionTimeframe = executionTimeframe,
            createdAtMs = nowMs,
            updatedAtMs = nowMs,
            status = ForecastRecordStatus.ACTIVE,
            currentPrice = currentPrice,
            predictedDirection = MarketBias.NEUTRAL,
            predictedBehavior = PredictedBehaviorType.RANGE_CONSOLIDATION,
            confidenceLevel = ConfidenceLevel.INSUFFICIENT_EVIDENCE,
            confidenceReason = "Collecting at least 20 closed ${executionTimeframe.label} candles to initialize liquidity & probability model.",
            expectedMovePoints = 0.0,
            expectedMoveMinPoints = 0.0,
            expectedMoveMaxPoints = 0.0,
            expectedMoveAtr = 0.0,
            mostProbableTarget = null,
            alternativeTargets = emptyList(),
            target1 = null,
            target2 = null,
            target3 = null,
            reversalZone = null,
            bullishContinuationProb = 0.50,
            bearishContinuationProb = 0.50,
            reversalProb = 0.25,
            tp1Prob = 0.0,
            tp2Prob = 0.0,
            tp3Prob = 0.0,
            slBeforeTpProb = 0.0,
            plannedEntry = null,
            structuralInvalidationLevel = null,
            plannedStopLoss = null,
            riskRewardTp1 = null,
            riskRewardTp2 = null,
            riskRewardTp3 = null,
            expectedTimeHorizonLabel = "--",
            expectedHorizonMinMinutes = 0,
            expectedHorizonMaxMinutes = 0,
            invalidationCondition = "Waiting for sufficient historical market bars.",
            detailedExplanation = "Insufficient closed-candle history to estimate liquidity targets or probability distributions.",
            mathMetrics = quant.metrics,
            multiTimeframeNotes = listOf("Warming up ${executionTimeframe.label} / 5M / 15M candle buffers."),
            evidenceSnapshot = ForecastEvidenceSnapshot(
                lastSweepTimeMs = null,
                lastSweepSide = null,
                lastBreakTimeMs = null,
                lastBreakType = null,
                atrAtForecast = quant.metrics.atr1m,
                volatilityRatioAtForecast = 1.0,
                liquidityPoolCount = 0,
                directionMarginProb = 0.0
            )
        )
    }

    private fun formatPrice(price: Double, symbol: String): String =
        MicroSetupEvaluators.formatPrice(price, symbol)
}
