package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.DevelopingSetup
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.FairValueGap
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.LiquidityLevel
import com.example.domain.model.LiquiditySide
import com.example.domain.model.MarketBias
import com.example.domain.model.OrderBlock
import com.example.domain.model.ProactiveScenario
import com.example.domain.model.ProactiveSetupState
import com.example.domain.model.RsiDivergence
import com.example.domain.model.ScalpSetupModel
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.ScoreTier
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.SignalStatus
import com.example.domain.model.SwingType
import com.example.domain.model.Timeframe
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.TradeSignal
import com.example.domain.model.ZoneDirection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Smart Micro-Liquidity Scalping Engine (1M / 3M / 5M Execution).
 *
 * Philosophy:
 * - Flexible confluence across 9 independent setup models (A-I) instead of forcing every condition simultaneously.
 * - Prioritizes micro/internal liquidity (internal BSL/SSL, EQH/EQL, prev 1M/3M bars, consolidation, trendline)
 *   and independent Fair Value Gap / Order Block reaction setups.
 * - Tight structural Stop Loss (0.35-1.65x ATR) + genuine opposing liquidity targets prioritizing 1:3, 1:4, 1:5 R:R.
 * - 6-factor 100-point scoring:
 *   Liquidity (25) + FVG/OB (20) + Price Action (20) + Micro Structure (15) + Short-Term Trend (10) + Mom/Vol (10).
 *   Tiers: 80-100 High-Quality | 70-79 Valid Scalp Candidate | 60-69 Watching | <60 Rejected.
 */
class MultiTimeframeSignalEngine(
    private val minRiskRewardTp1: Double = 3.0,
    private val atrStopBufferMultiplier: Double = 0.12,
    private val config: ScalpingEngineConfig = ScalpingEngineConfig(
        minRiskRewardTp1 = minRiskRewardTp1,
        atrStopBufferMultiplier = atrStopBufferMultiplier
    )
) {

    fun evaluate(
        symbol: String,
        m15Candles: List<Candle>,
        m5Candles: List<Candle>,
        m3Candles: List<Candle>,
        m1Candles: List<Candle>,
        dailyCandles: List<Candle> = emptyList(),
        m30Candles: List<Candle> = emptyList(),
        bid: Double? = null,
        ask: Double? = null,
        nowMs: Long = System.currentTimeMillis(),
        executionTimeframe: Timeframe = Timeframe.M1,
        setupModelFilter: ScalpSetupModel? = null
    ): SignalEngineResult {
        val profile = ScalpingProfiles.forSymbol(symbol)
        val m30 = if (m30Candles.size >= 15) {
            SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M30, m30Candles, dailyCandles)
        } else null
        val m15 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M15, m15Candles, dailyCandles)
        val htfForM5 = m15.liquidityLevels
        val m5 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M5, m5Candles, dailyCandles, externalLiquidityPools = htfForM5)
        val htfForM3 = (m15.liquidityLevels + m5.liquidityLevels)
        val m3 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M3, m3Candles, dailyCandles, externalLiquidityPools = htfForM3)
        val htfForM1 = (m15.liquidityLevels + m5.liquidityLevels + m3.liquidityLevels)
        val m1 = SmcStructureAnalyzer.analyzeTimeframe(
            timeframe = Timeframe.M1,
            rawCandles = m1Candles,
            dailyCandles = dailyCandles,
            externalLiquidityPools = htfForM1
        )

        val execCandlesRaw = when (executionTimeframe) {
            Timeframe.M3 -> m3Candles
            Timeframe.M5 -> m5Candles
            else -> m1Candles
        }
        val execAnalysis = when (executionTimeframe) {
            Timeframe.M3 -> m3
            Timeframe.M5 -> m5
            else -> m1
        }

        val closedExec = SmcStructureAnalyzer.extractClosedCandles(execCandlesRaw)
        val marketForecast = MarketPredictionEngine.predict(
            symbol = symbol,
            executionTimeframe = executionTimeframe,
            closedExecCandles = closedExec,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            execAnalysis = execAnalysis,
            profile = profile,
            config = config,
            bid = bid,
            ask = ask,
            nowMs = nowMs
        )

        val lastClosed = execAnalysis.lastClosedCandle
        if (lastClosed == null || closedExec.size < 20) {
            val emptyScore = ScoreBreakdown.create6Factor(0, 0, 0, 0, 0, 0)
            val emptyEvalBuy = ProactiveScenarioPlanner.EvalSnapshot(
                direction = SignalDirection.BUY,
                confirmationScore = emptyScore,
                hasSweep = false,
                sweep = null,
                hasStructureConfirm = false,
                hasPriceActionConfirm = false,
                signal = null,
                missingReasons = listOf("Load >= 20 closed ${executionTimeframe.label} candles"),
                holdingLabel = "--"
            )
            val emptyEvalSell = emptyEvalBuy.copy(direction = SignalDirection.SELL)
            val bullWarm = ProactiveScenarioPlanner.buildScenario(
                symbol = symbol, direction = SignalDirection.BUY, eval = emptyEvalBuy,
                profile = profile, config = config, closedM1 = closedExec,
                m30 = m30, m15 = m15, m5 = m5, m3 = m3, m1 = execAnalysis,
                bid = bid, ask = ask, nowMs = nowMs
            )
            val bearWarm = ProactiveScenarioPlanner.buildScenario(
                symbol = symbol, direction = SignalDirection.SELL, eval = emptyEvalSell,
                profile = profile, config = config, closedM1 = closedExec,
                m30 = m30, m15 = m15, m5 = m5, m3 = m3, m1 = execAnalysis,
                bid = bid, ask = ask, nowMs = nowMs
            )
            return SignalEngineResult(
                activeSignal = null,
                developingSetup = DevelopingSetup(
                    symbol = symbol,
                    potentialDirection = null,
                    htfBias15m = m15.bias,
                    mtfBias5m = m5.bias,
                    ltfBias3m = m3.bias,
                    nearestLiquidityTarget = "Insufficient closed ${executionTimeframe.label} candles",
                    entryTriggerDescription = "Waiting for at least 20 closed ${executionTimeframe.label} candles.",
                    requiredConditions = listOf("Load >= 20 closed ${executionTimeframe.label} candles for micro-liquidity scalping"),
                    scoreBreakdown = emptyScore,
                    reasonNoConfirmedSignal = "Insufficient closed-candle ${executionTimeframe.label} history.",
                    evaluatedAtMs = nowMs,
                    scannerState = ProactiveSetupState.SCANNING.label,
                    m30Bias = m30?.bias ?: MarketBias.NEUTRAL
                ),
                m15Analysis = m15,
                m5Analysis = m5,
                m3Analysis = m3,
                m1Analysis = m1,
                evaluatedAtMs = nowMs,
                m30Analysis = m30,
                bullishScenario = bullWarm,
                bearishScenario = bearWarm,
                scannerState = ProactiveSetupState.SCANNING,
                marketForecast = marketForecast
            )
        }

        val buyEvals = evaluateDirection(
            symbol = symbol,
            profile = profile,
            direction = SignalDirection.BUY,
            executionTimeframe = executionTimeframe,
            closedExec = closedExec,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            execAnalysis = execAnalysis,
            bid = bid,
            ask = ask,
            nowMs = nowMs,
            setupModelFilter = setupModelFilter
        )
        val sellEvals = evaluateDirection(
            symbol = symbol,
            profile = profile,
            direction = SignalDirection.SELL,
            executionTimeframe = executionTimeframe,
            closedExec = closedExec,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            execAnalysis = execAnalysis,
            bid = bid,
            ask = ask,
            nowMs = nowMs,
            setupModelFilter = setupModelFilter
        )

        val bestBuy = selectBestCandidateForDirection(buyEvals)
        val bestSell = selectBestCandidateForDirection(sellEvals)
        val chosen = selectBestCandidate(bestBuy, bestSell)
        val signal = chosen.signal

        val bullishScenario = ProactiveScenarioPlanner.buildScenario(
            symbol = symbol,
            direction = SignalDirection.BUY,
            eval = ProactiveScenarioPlanner.EvalSnapshot(
                direction = SignalDirection.BUY,
                confirmationScore = bestBuy.score,
                hasSweep = bestBuy.hasSweep,
                sweep = bestBuy.sweep,
                hasStructureConfirm = bestBuy.hasStructureConfirm,
                hasPriceActionConfirm = bestBuy.hasPriceActionConfirm,
                signal = bestBuy.signal,
                missingReasons = bestBuy.missingReasons,
                holdingLabel = bestBuy.holdingLabel,
                setupModel = bestBuy.setupModel,
                rationaleSummary = bestBuy.rationaleSummary
            ),
            profile = profile,
            config = config,
            closedM1 = closedExec,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            m1 = execAnalysis,
            bid = bid,
            ask = ask,
            nowMs = nowMs
        )
        val bearishScenario = ProactiveScenarioPlanner.buildScenario(
            symbol = symbol,
            direction = SignalDirection.SELL,
            eval = ProactiveScenarioPlanner.EvalSnapshot(
                direction = SignalDirection.SELL,
                confirmationScore = bestSell.score,
                hasSweep = bestSell.hasSweep,
                sweep = bestSell.sweep,
                hasStructureConfirm = bestSell.hasStructureConfirm,
                hasPriceActionConfirm = bestSell.hasPriceActionConfirm,
                signal = bestSell.signal,
                missingReasons = bestSell.missingReasons,
                holdingLabel = bestSell.holdingLabel,
                setupModel = bestSell.setupModel,
                rationaleSummary = bestSell.rationaleSummary
            ),
            profile = profile,
            config = config,
            closedM1 = closedExec,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            m1 = execAnalysis,
            bid = bid,
            ask = ask,
            nowMs = nowMs
        )
        val overallState = ProactiveScenarioPlanner.resolveScannerState(signal, bullishScenario, bearishScenario)

        val developing = if (signal == null) {
            val audit = (buyEvals + sellEvals)
                .flatMap { it.missingReasons }
                .distinct()
                .take(6)
            buildDevelopingSetup(
                symbol = symbol,
                buy = bestBuy,
                sell = bestSell,
                m30 = m30,
                m15 = m15,
                m5 = m5,
                m3 = m3,
                execAnalysis = execAnalysis,
                audit = audit,
                nowMs = nowMs
            ).copy(scannerState = overallState.label)
        } else null

        return SignalEngineResult(
            activeSignal = signal,
            developingSetup = developing,
            m15Analysis = m15,
            m5Analysis = m5,
            m3Analysis = m3,
            m1Analysis = m1,
            evaluatedAtMs = nowMs,
            m30Analysis = m30,
            bullishScenario = bullishScenario,
            bearishScenario = bearishScenario,
            scannerState = overallState,
            marketForecast = marketForecast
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
        val nearestLiquidity: String,
        val scannerState: String,
        val sweep: com.example.domain.model.LiquiditySweep? = null,
        val hasPriceActionConfirm: Boolean = false,
        val holdingLabel: String = "3–18 min",
        val setupModel: ScalpSetupModel? = null,
        val rationaleSummary: String = ""
    )

    private fun evaluateDirection(
        symbol: String,
        profile: InstrumentScalpingProfile,
        direction: SignalDirection,
        executionTimeframe: Timeframe,
        closedExec: List<Candle>,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        execAnalysis: TimeframeAnalysis,
        bid: Double?,
        ask: Double?,
        nowMs: Long,
        setupModelFilter: ScalpSetupModel?
    ): List<DirectionEvaluation> {
        val lastCandle = closedExec.last()
        val currentPrice = lastCandle.close
        val atr = execAnalysis.technicals.atr14
        val tech = execAnalysis.technicals
        val isBuy = direction == SignalDirection.BUY

        val rawSpread = if (bid != null && ask != null && ask >= bid && bid > 0.0) {
            ask - bid
        } else {
            profile.estimatedSpreadPrice
        }
        val atrPercent = if (currentPrice > 0.0) (atr / currentPrice) * 100.0 else 0.0
        val spreadToAtr = if (atr > 1e-9) rawSpread / atr else Double.POSITIVE_INFINITY
        val volExpansion = tech.volatilityExpansionRatio

        val volRegimeValid = atr > 1e-9 &&
            atrPercent >= profile.minAtrPercentOfPrice &&
            volExpansion <= config.maxVolatilityExpansionRatio
        val spreadValid = spreadToAtr <= profile.maxSpreadToAtrRatio

        val opposingPools = collectOpposingLiquidityTargets(
            isBuy = isBuy,
            m1 = execAnalysis,
            m3 = m3,
            m5 = m5,
            m15 = m15
        )
        val nearestOpposing = opposingPools
            .filter { if (isBuy) it.price > currentPrice else it.price < currentPrice }
            .minByOrNull { abs(it.price - currentPrice) }
        val nearestDesc = nearestOpposing?.let { "${it.category.shortLabel} @ ${formatPrice(it.price, symbol)}" }
            ?: "No nearby opposing liquidity"

        if (!volRegimeValid || !spreadValid) {
            val reason = when {
                !volRegimeValid && atrPercent < profile.minAtrPercentOfPrice ->
                    "${executionTimeframe.label} volatility too low (${String.format(Locale.US, "%.4f", atrPercent)}% ATR)"
                !volRegimeValid ->
                    "Extreme volatility spike (${String.format(Locale.US, "%.2f", volExpansion)}x avg ATR)"
                else ->
                    "Spread (${formatPrice(rawSpread, symbol)}) exceeds ${String.format(Locale.US, "%.0f", profile.maxSpreadToAtrRatio * 100)}% of ${executionTimeframe.label} ATR"
            }
            return listOf(
                DirectionEvaluation(
                    direction = direction,
                    score = ScoreBreakdown.create6Factor(0, 0, 0, 0, 0, 0),
                    hasSweep = false,
                    hasStructureConfirm = false,
                    signal = null,
                    missingReasons = listOf(reason),
                    triggerDescription = reason,
                    nearestLiquidity = nearestDesc,
                    scannerState = "NO VALID SETUP"
                )
            )
        }

        val blueprints = MicroSetupEvaluators.evaluateAllModelsForDirection(
            symbol = symbol,
            direction = direction,
            profile = profile,
            config = config,
            closedExecutionBars = closedExec,
            m30 = m30,
            m15 = m15,
            m5 = m5,
            m3 = m3,
            execAnalysis = execAnalysis,
            volRegimeValid = volRegimeValid,
            spreadValid = spreadValid,
            spreadToAtr = spreadToAtr,
            isOptionalFilter = setupModelFilter
        )

        if (blueprints.isEmpty()) {
            val fallbackScore = ScoreBreakdown.create6Factor(
                liquidityContextPts = if (nearestOpposing != null) 10 else 0,
                fvgObReactionPts = if (execAnalysis.fairValueGaps.any { !it.isInvalidated }) 8 else 0,
                priceActionConfirmPts = 4,
                microStructurePts = if (execAnalysis.structureBreaks.isNotEmpty()) 8 else 4,
                shortTermTrendPts = if (m5.bias == (if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH)) 6 else 2,
                momentumVolatilityPts = 6
            )
            return listOf(
                DirectionEvaluation(
                    direction = direction,
                    score = fallbackScore,
                    hasSweep = false,
                    hasStructureConfirm = execAnalysis.structureBreaks.isNotEmpty(),
                    signal = null,
                    missingReasons = listOf("Awaiting micro-liquidity sweep, FVG/OB rejection, or pullback reaction"),
                    triggerDescription = "Scanning ${executionTimeframe.label} micro-liquidity & FVG reactions toward $nearestDesc.",
                    nearestLiquidity = nearestDesc,
                    scannerState = "SCANNING"
                )
            )
        }

        return blueprints.map { bp ->
            evaluateBlueprint(
                bp = bp,
                symbol = symbol,
                profile = profile,
                executionTimeframe = executionTimeframe,
                closedExec = closedExec,
                m30 = m30,
                m15 = m15,
                m5 = m5,
                m3 = m3,
                execAnalysis = execAnalysis,
                opposingPools = opposingPools,
                nearestDesc = nearestDesc,
                atr = atr,
                rawSpread = rawSpread,
                volExpansion = volExpansion,
                nowMs = nowMs
            )
        }
    }

    private fun evaluateBlueprint(
        bp: MicroSetupEvaluators.SetupCandidateBlueprint,
        symbol: String,
        profile: InstrumentScalpingProfile,
        executionTimeframe: Timeframe,
        closedExec: List<Candle>,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        execAnalysis: TimeframeAnalysis,
        opposingPools: List<LiquidityLevel>,
        nearestDesc: String,
        atr: Double,
        rawSpread: Double,
        volExpansion: Double,
        nowMs: Long
    ): DirectionEvaluation {
        val isBuy = bp.direction == SignalDirection.BUY
        val lastCandle = closedExec.last()
        val tech = execAnalysis.technicals
        val missing = mutableListOf<String>()

        // 1. Tight Structural Stop Loss Validation (0.35 - 1.65x ATR + asset %)
        val slResult = calculateTightStructuralStopLoss(
            isBuy = isBuy,
            entryPrice = bp.entryPrice,
            structuralAnchor = bp.structuralStopAnchor,
            atr = atr,
            spread = rawSpread,
            profile = profile
        )
        if (slResult.rejectionReason != null) {
            missing.add(slResult.rejectionReason)
            return DirectionEvaluation(
                direction = bp.direction,
                score = bp.scoreBreakdown,
                hasSweep = bp.sweep != null,
                hasStructureConfirm = bp.structureBreak != null,
                signal = null,
                missingReasons = missing,
                triggerDescription = "Rejected [${bp.model.code}]: ${slResult.rejectionReason}",
                nearestLiquidity = nearestDesc,
                scannerState = "NO VALID SETUP",
                sweep = bp.sweep,
                hasPriceActionConfirm = bp.scoreBreakdown.boundedPriceActionPts >= 12,
                setupModel = bp.model,
                rationaleSummary = bp.rationaleSummary
            )
        }

        val stopLoss = slResult.stopLoss
        val risk = slResult.risk
        val slAtrMultiple = slResult.slAtrMultiple

        // 2. Genuine Opposing Liquidity Targets prioritizing 1:3, 1:4, 1:5
        val effectiveMinTp1Rr = config.minRiskRewardTp1.coerceIn(1.0, 4.0)
        val targets = calculateHighRrTargets(
            isBuy = isBuy,
            entryPrice = bp.entryPrice,
            risk = risk,
            minTp1Rr = effectiveMinTp1Rr,
            pools = opposingPools,
            atr = atr,
            profile = profile
        )
        if (targets == null) {
            missing.add("No genuine nearby liquidity target >= 1:${String.format(Locale.US, "%.1f", effectiveMinTp1Rr)} within scalp range")
            return DirectionEvaluation(
                direction = bp.direction,
                score = bp.scoreBreakdown,
                hasSweep = bp.sweep != null,
                hasStructureConfirm = bp.structureBreak != null,
                signal = null,
                missingReasons = missing,
                triggerDescription = "Watching [${bp.model.code}]: awaiting >= 1:${String.format(Locale.US, "%.1f", effectiveMinTp1Rr)} liquidity path.",
                nearestLiquidity = nearestDesc,
                scannerState = if (bp.scoreBreakdown.totalScore >= config.watchScoreThreshold) "WATCHING" else "NO VALID SETUP",
                sweep = bp.sweep,
                hasPriceActionConfirm = bp.scoreBreakdown.boundedPriceActionPts >= 12,
                setupModel = bp.model,
                rationaleSummary = bp.rationaleSummary
            )
        }

        val (tp1, tp2, tp3) = targets
        val rr1 = abs(tp1 - bp.entryPrice) / risk
        val rr2 = abs(tp2 - bp.entryPrice) / risk
        val rr3 = abs(tp3 - bp.entryPrice) / risk

        // 3. Holding horizon check (scaled sensibly for 1:3-1:5 scalps)
        val holdingEstimate = estimateHoldingTime(
            tp1Distance = abs(tp1 - bp.entryPrice),
            atr = atr,
            closedBars = closedExec,
            volExpansion = volExpansion,
            timeframe = executionTimeframe
        )
        val maxAllowedHold = max(profile.maxHoldingMinutes, if (effectiveMinTp1Rr >= 2.5) 55 else 40)
        if (holdingEstimate.midMinutes > maxAllowedHold) {
            missing.add("Estimated TP1 hold (${holdingEstimate.midMinutes}m) exceeds ${maxAllowedHold}m scalp horizon")
            return DirectionEvaluation(
                direction = bp.direction,
                score = bp.scoreBreakdown,
                hasSweep = bp.sweep != null,
                hasStructureConfirm = bp.structureBreak != null,
                signal = null,
                missingReasons = missing,
                triggerDescription = "Rejected [${bp.model.code}]: horizon exceeds scalp window.",
                nearestLiquidity = nearestDesc,
                scannerState = "NO VALID SETUP",
                sweep = bp.sweep,
                hasPriceActionConfirm = true,
                holdingLabel = holdingEstimate.label,
                setupModel = bp.model,
                rationaleSummary = bp.rationaleSummary
            )
        }

        // 4. Score Tier Gate (70-79 Valid Scalp, 80-100 High-Quality; 60-69 Watching; <60 Reject)
        val totalScore = bp.scoreBreakdown.totalScore
        val tier = bp.scoreBreakdown.tier
        if (totalScore < config.minScoreThreshold) {
            val statusTxt = if (totalScore >= config.watchScoreThreshold) "WATCHING (${totalScore}/100)" else "NO VALID SETUP"
            missing.add("Confluence score $totalScore/100 below actionable minimum (${config.minScoreThreshold}/100)")
            return DirectionEvaluation(
                direction = bp.direction,
                score = bp.scoreBreakdown,
                hasSweep = bp.sweep != null,
                hasStructureConfirm = bp.structureBreak != null,
                signal = null,
                missingReasons = missing,
                triggerDescription = "[${bp.model.code}] $totalScore/100 (${tier.label}) — needs >= ${config.minScoreThreshold}.",
                nearestLiquidity = nearestDesc,
                scannerState = statusTxt,
                sweep = bp.sweep,
                hasPriceActionConfirm = bp.scoreBreakdown.boundedPriceActionPts >= 12,
                holdingLabel = holdingEstimate.label,
                setupModel = bp.model,
                rationaleSummary = bp.rationaleSummary
            )
        }

        val isMarketEntry = bp.executionType == EntryExecutionType.MARKET_ENTRY
        val classification = when {
            isMarketEntry && isBuy -> SignalClassification.CONFIRMED_BUY
            isMarketEntry && !isBuy -> SignalClassification.CONFIRMED_SELL
            !isMarketEntry && isBuy -> SignalClassification.CONDITIONAL_BUY
            else -> SignalClassification.CONDITIONAL_SELL
        }
        val scannerLabel = when {
            isMarketEntry && isBuy -> "BUY • ${tier.label}"
            isMarketEntry && !isBuy -> "SELL • ${tier.label}"
            else -> "CONDITIONAL • ${tier.label}"
        }

        val setupType = "[${bp.model.code}] ${bp.model.label}"
        val setupSig = "${symbol}_${executionTimeframe.code}_${bp.direction.name}_${bp.model.code}_${lastCandle.openTimeMs}"
        val initialStatus = if (isMarketEntry) SignalStatus.ACTIVE else SignalStatus.CONDITIONAL
        val triggerMethod = if (isMarketEntry) {
            com.example.domain.model.EntryTriggerMethod.CANDLE_CLOSE_CONFIRMATION
        } else {
            config.conditionalTriggerMethod
        }
        val initialExplanation = if (isMarketEntry) {
            "EXECUTED @ ${formatPrice(bp.entryPrice, symbol)} on confirmed ${executionTimeframe.label} close • Tracking TP1/TP2/TP3 & SL"
        } else {
            val modeTxt = when (bp.entryDirectionMode) {
                com.example.domain.model.EntryDirectionMode.PULLBACK_LIMIT ->
                    if (isBuy) "pullback down <= ${formatPrice(bp.entryPrice, symbol)}" else "pullback up >= ${formatPrice(bp.entryPrice, symbol)}"
                else ->
                    if (isBuy) "break >= ${formatPrice(bp.entryPrice, symbol)}" else "break <= ${formatPrice(bp.entryPrice, symbol)}"
            }
            "CONDITIONAL: Waiting for $modeTxt (${triggerMethod.shortLabel}; Live: ${formatPrice(lastCandle.close, symbol)})"
        }
        val barMs = executionTimeframe.intervalMs
        val signal = TradeSignal(
            id = "SIG_${symbol}_${executionTimeframe.code}_${nowMs}_${bp.direction.name}",
            setupSignature = setupSig,
            symbol = symbol,
            direction = bp.direction,
            classification = classification,
            executionType = bp.executionType,
            setupType = setupType,
            entryPrice = bp.entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            riskRewardTp1 = rr1,
            riskRewardTp2 = rr2,
            riskRewardTp3 = rr3,
            analysisTimeframe = executionTimeframe,
            executionTimeframe = executionTimeframe,
            htfBias15m = m15.bias,
            mtfBias5m = m5.bias,
            ltfBias3m = m3.bias,
            liquiditySweepLevel = bp.sweep?.level?.price,
            liquiditySweepLabel = bp.liquidityContextLabel,
            marketStructureConfirmation = bp.structureLabel,
            fvgOrObInfo = buildZoneInfo(bp.fvg, bp.ob, symbol),
            emaConfirmation = buildEmaInfo(tech.ema9, tech.ema20, tech.ema50, tech.ema200, isBuy, symbol),
            rsiConfirmation = buildRsiInfo(tech.rsi14, tech.rsiDivergence),
            fibConfluenceInfo = buildRiskProfileInfo(slAtrMultiple, atr, rawSpread, symbol, m30?.bias),
            validityConditions = bp.validityText,
            invalidationConditions = if (isBuy) {
                "${executionTimeframe.label} close below SL (${formatPrice(stopLoss, symbol)}, ${String.format(Locale.US, "%.2f", slAtrMultiple)}x ATR)."
            } else {
                "${executionTimeframe.label} close above SL (${formatPrice(stopLoss, symbol)}, ${String.format(Locale.US, "%.2f", slAtrMultiple)}x ATR)."
            },
            scoreBreakdown = bp.scoreBreakdown,
            status = initialStatus,
            createdAtMs = nowMs,
            anchorTimeMs = lastCandle.openTimeMs,
            boxEndTimeMs = lastCandle.openTimeMs + max(10L, holdingEstimate.maxMinutes.toLong()) * barMs.coerceAtMost(180_000L),
            entryActivatedAtMs = if (isMarketEntry) nowMs else null,
            actualEntryPrice = if (isMarketEntry) bp.entryPrice else null,
            expiresAtMs = if (isMarketEntry) nowMs + 60 * 60_000L else nowMs + 25 * 60_000L,
            expectedHoldMinMinutes = holdingEstimate.minMinutes,
            expectedHoldMaxMinutes = holdingEstimate.maxMinutes,
            expectedHoldLabel = holdingEstimate.label,
            atr1mAtCreation = atr,
            slAtrMultiple = slAtrMultiple,
            spreadCostAtCreation = rawSpread,
            scannerStatusLabel = scannerLabel,
            setupModel = bp.model,
            scoreTier = tier,
            marketPriceAtCreation = lastCandle.close,
            entryZoneLow = bp.entryZoneLow,
            entryZoneHigh = bp.entryZoneHigh,
            rationaleSummary = bp.rationaleSummary,
            triggerMethod = triggerMethod,
            entryDirectionMode = bp.entryDirectionMode,
            entryTriggeredAtMs = if (isMarketEntry) nowMs else null,
            entryTriggerPrice = if (isMarketEntry) bp.entryPrice else null,
            statusExplanation = initialExplanation,
            lastFeedTimestampMs = lastCandle.closeTimeMs
        )

        return DirectionEvaluation(
            direction = bp.direction,
            score = bp.scoreBreakdown,
            hasSweep = bp.sweep != null,
            hasStructureConfirm = bp.structureBreak != null,
            signal = signal,
            missingReasons = emptyList(),
            triggerDescription = bp.validityText,
            nearestLiquidity = nearestDesc,
            scannerState = scannerLabel,
            sweep = bp.sweep,
            hasPriceActionConfirm = true,
            holdingLabel = holdingEstimate.label,
            setupModel = bp.model,
            rationaleSummary = bp.rationaleSummary
        )
    }

    private data class StopLossValidationResult(
        val stopLoss: Double,
        val risk: Double,
        val slAtrMultiple: Double,
        val rejectionReason: String? = null
    )

    private fun calculateTightStructuralStopLoss(
        isBuy: Boolean,
        entryPrice: Double,
        structuralAnchor: Double,
        atr: Double,
        spread: Double,
        profile: InstrumentScalpingProfile
    ): StopLossValidationResult {
        val buffer = atr * config.atrStopBufferMultiplier + spread * 0.5
        val anchoredSl = if (isBuy) structuralAnchor - buffer else structuralAnchor + buffer
        val rawRisk = if (isBuy) entryPrice - anchoredSl else anchoredSl - entryPrice
        if (rawRisk <= atr * 0.10 || rawRisk <= 1e-8) {
            return StopLossValidationResult(anchoredSl, rawRisk, 0.0, "Structural SL distance too tiny/invalid")
        }

        val minAllowedRisk = atr * config.minSlAtrMultiple
        val finalRisk = max(rawRisk, minAllowedRisk)
        val finalSl = if (isBuy) entryPrice - finalRisk else entryPrice + finalRisk

        val slAtrMultiple = finalRisk / atr
        val slPercent = (finalRisk / entryPrice) * 100.0
        val maxAllowedAtr = max(config.maxSlAtrMultiple, profile.maxSlAtrMultiple)

        if (slAtrMultiple > maxAllowedAtr) {
            return StopLossValidationResult(
                stopLoss = finalSl,
                risk = finalRisk,
                slAtrMultiple = slAtrMultiple,
                rejectionReason = "Structural SL (${String.format(Locale.US, "%.2f", slAtrMultiple)}x ATR) exceeds max ${maxAllowedAtr}x ATR"
            )
        }
        if (slPercent > profile.maxSlPercentOfPrice) {
            return StopLossValidationResult(
                stopLoss = finalSl,
                risk = finalRisk,
                slAtrMultiple = slAtrMultiple,
                rejectionReason = "SL (${String.format(Locale.US, "%.3f", slPercent)}%) exceeds ${profile.symbol} scalp cap (${profile.maxSlPercentOfPrice}%)"
            )
        }
        if ((spread / finalRisk) > profile.maxSpreadToSlRatio) {
            return StopLossValidationResult(
                stopLoss = finalSl,
                risk = finalRisk,
                slAtrMultiple = slAtrMultiple,
                rejectionReason = "Spread consumes ${String.format(Locale.US, "%.0f", (spread / finalRisk) * 100)}% of SL"
            )
        }

        return StopLossValidationResult(finalSl, finalRisk, slAtrMultiple, null)
    }

    private fun collectOpposingLiquidityTargets(
        isBuy: Boolean,
        m1: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m15: TimeframeAnalysis
    ): List<LiquidityLevel> {
        val levels = mutableListOf<LiquidityLevel>()
        levels.addAll(m1.liquidityLevels)
        levels.addAll(m3.liquidityLevels)
        levels.addAll(m5.liquidityLevels)
        levels.addAll(m15.liquidityLevels)

        val targetSwingType = if (isBuy) SwingType.HIGH else SwingType.LOW
        val targetSide = if (isBuy) LiquiditySide.BUY_SIDE else LiquiditySide.SELL_SIDE
        val targetCat = if (isBuy) LiquidityCategory.BSL else LiquidityCategory.SSL

        listOf(m1, m3, m5, m15).forEach { tf ->
            tf.swings.filter { it.type == targetSwingType }.takeLast(14).forEach { sp ->
                levels.add(
                    LiquidityLevel(
                        id = "SW_${tf.timeframe.code}_${sp.timeMs}",
                        category = targetCat,
                        side = targetSide,
                        price = sp.price,
                        startTimeMs = sp.timeMs,
                        endTimeMs = sp.timeMs,
                        isExternal = sp.isExternal,
                        strength = if (sp.isExternal) 3 else 2
                    )
                )
            }
        }

        val opposingZoneDir = if (isBuy) ZoneDirection.BEARISH else ZoneDirection.BULLISH
        listOf(m1, m3, m5).forEach { tf ->
            tf.orderBlocks.filter { it.direction == opposingZoneDir && !it.isInvalidated }.forEach { ob ->
                val price = if (isBuy) ob.bottom else ob.top
                levels.add(
                    LiquidityLevel(
                        id = "OB_TGT_${ob.id}",
                        category = LiquidityCategory.INTERNAL,
                        side = targetSide,
                        price = price,
                        startTimeMs = ob.createdTimeMs,
                        endTimeMs = ob.createdTimeMs,
                        isExternal = false,
                        strength = 2
                    )
                )
            }
            tf.fairValueGaps.filter { it.direction == opposingZoneDir && !it.isInvalidated }.forEach { fvg ->
                val price = if (isBuy) fvg.bottom else fvg.top
                levels.add(
                    LiquidityLevel(
                        id = "FVG_TGT_${fvg.id}",
                        category = LiquidityCategory.INTERNAL,
                        side = targetSide,
                        price = price,
                        startTimeMs = fvg.createdTimeMs,
                        endTimeMs = fvg.createdTimeMs,
                        isExternal = false,
                        strength = 2
                    )
                )
            }
        }

        return levels.distinctBy { "${it.side}_${String.format(Locale.US, "%.5f", it.price)}" }
    }

    /**
     * Prioritizes genuine 1:3 (TP1), 1:4 (TP2), 1:5 (TP3) targets strictly from real opposing liquidity pools.
     * Never fabricates synthetic prices when no real liquidity exists at or beyond minTp1Rr.
     */
    private fun calculateHighRrTargets(
        isBuy: Boolean,
        entryPrice: Double,
        risk: Double,
        minTp1Rr: Double,
        pools: List<LiquidityLevel>,
        atr: Double,
        profile: InstrumentScalpingProfile
    ): Triple<Double, Double, Double>? {
        val maxTp1Dist = min(atr * profile.maxTp1AtrMultiple, entryPrice * (profile.maxTp1PercentOfPrice / 100.0))
        val maxTp3Dist = min(atr * profile.maxTp3AtrMultiple, entryPrice * (profile.maxTp3PercentOfPrice / 100.0))
        val upperTp1Rr = max(profile.preferredMaxTp1Rr, minTp1Rr + 1.10)

        val candidates = pools
            .asSequence()
            .filter { if (isBuy) it.price > entryPrice else it.price < entryPrice }
            .map { it.price to abs(it.price - entryPrice) }
            .filter { (_, dist) -> dist <= maxTp3Dist }
            .sortedBy { it.second }
            .toList()

        // 1. TP1: First real opposing liquidity >= minTp1Rr (3.0R default)
        val tp1Pair = candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            rr >= minTp1Rr && rr <= upperTp1Rr && dist <= maxTp1Dist
        } ?: candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            rr >= minTp1Rr && dist <= maxTp3Dist * 0.72
        } ?: return null

        val tp1 = tp1Pair.first
        val rr1 = tp1Pair.second / risk
        val minStep = max(risk * 0.35, atr * 0.25)

        // 2. TP2: Genuine liquidity targeting ~1:4 (or >= rr1 + 0.50R)
        val tp2Pair = candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp1Pair.second + minStep && rr >= max(4.0, rr1 + 0.55) && rr <= max(profile.preferredMaxTp2Rr, rr1 + 1.4)
        } ?: candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp1Pair.second + minStep && rr <= profile.maxTp3Rr
        }
        val tp2 = tp2Pair?.first ?: tp1
        val tp2Dist = tp2Pair?.second ?: tp1Pair.second
        val rr2 = tp2Dist / risk

        // 3. TP3: Genuine liquidity targeting ~1:5 (or >= rr2 + 0.50R)
        val tp3Pair = candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp2Dist + minStep && rr >= max(5.0, rr2 + 0.55) && rr <= profile.maxTp3Rr
        } ?: candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp2Dist + minStep && rr <= profile.maxTp3Rr
        }
        val tp3 = tp3Pair?.first ?: tp2
        return Triple(tp1, tp2, tp3)
    }

    private data class HoldingTimeEstimate(
        val minMinutes: Int,
        val maxMinutes: Int,
        val midMinutes: Int,
        val label: String
    )

    private fun estimateHoldingTime(
        tp1Distance: Double,
        atr: Double,
        closedBars: List<Candle>,
        volExpansion: Double,
        timeframe: Timeframe
    ): HoldingTimeEstimate {
        val tfMinutes = max(1, (timeframe.intervalMs / 60_000L).toInt())
        val recentRanges = closedBars.takeLast(6).map { (it.high - it.low).coerceAtLeast(1e-8) }
        val avgRangeRatio = if (recentRanges.isNotEmpty() && atr > 1e-8) {
            (recentRanges.average() / atr).coerceIn(0.65, 1.55)
        } else 1.0
        val volFactor = volExpansion.coerceIn(0.65, 1.50)
        val tp1AtrUnits = (tp1Distance / atr.coerceAtLeast(1e-8)).coerceAtLeast(0.5)
        val barsToTp1 = (tp1AtrUnits / (0.36 * avgRangeRatio * volFactor)).coerceIn(2.0, 40.0)
        val mid = (barsToTp1 * tfMinutes).roundToInt().coerceIn(2, 90)
        val minM = (mid * 0.55).roundToInt().coerceAtLeast(1)
        val maxM = (mid * 1.45).roundToInt().coerceAtLeast(minM + 2)
        return HoldingTimeEstimate(
            minMinutes = minM,
            maxMinutes = maxM,
            midMinutes = mid,
            label = "$minM–$maxM min"
        )
    }

    private fun selectBestCandidateForDirection(evals: List<DirectionEvaluation>): DirectionEvaluation {
        val withSignal = evals.filter { it.signal != null }
        if (withSignal.isNotEmpty()) {
            return withSignal.maxByOrNull {
                it.score.totalScore * 10 + (it.signal?.riskRewardTp1 ?: 0.0).toInt()
            }!!
        }
        return evals.maxByOrNull {
            it.score.totalScore + (if (it.hasSweep) 10 else 0) + (if (it.hasStructureConfirm) 6 else 0)
        } ?: evals.first()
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
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        execAnalysis: TimeframeAnalysis,
        audit: List<String>,
        nowMs: Long
    ): DevelopingSetup {
        val preferred = if (buy.score.totalScore >= sell.score.totalScore) buy else sell
        val currentPrice = execAnalysis.lastClosedCandle?.close ?: 0.0
        val targetPool = if (preferred.direction == SignalDirection.BUY) {
            (m15.liquidityLevels + m5.liquidityLevels + execAnalysis.liquidityLevels)
                .filter { it.side == LiquiditySide.SELL_SIDE && it.price < currentPrice }
                .maxByOrNull { it.price }
        } else {
            (m15.liquidityLevels + m5.liquidityLevels + execAnalysis.liquidityLevels)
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
                listOf("Wait for micro-liquidity reaction + >= ${config.minScoreThreshold}/100 confluence")
            },
            scoreBreakdown = preferred.score,
            reasonNoConfirmedSignal = preferred.missingReasons.firstOrNull()
                ?: "Monitoring micro-liquidity pools & FVG reaction zones",
            evaluatedAtMs = nowMs,
            scannerState = preferred.scannerState,
            m30Bias = m30?.bias ?: MarketBias.NEUTRAL,
            rejectionAudit = audit
        )
    }

    private fun buildZoneInfo(fvg: FairValueGap?, ob: OrderBlock?, symbol: String): String {
        val parts = mutableListOf<String>()
        if (fvg != null) {
            parts.add("FVG ${formatPrice(fvg.bottom, symbol)}–${formatPrice(fvg.top, symbol)} (CE ${formatPrice(fvg.consequentEncroachment, symbol)})")
        }
        if (ob != null) {
            parts.add("OB ${formatPrice(ob.bottom, symbol)}–${formatPrice(ob.top, symbol)}")
        }
        return if (parts.isEmpty()) "Micro price-action reaction zone" else parts.joinToString(" | ")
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
        val r = rsi?.let { String.format(Locale.US, "%.1f", it) } ?: "--"
        val d = when (div) {
            RsiDivergence.BULLISH_REGULAR -> " (Bullish Divergence)"
            RsiDivergence.BEARISH_REGULAR -> " (Bearish Divergence)"
            RsiDivergence.NONE -> ""
        }
        return "RSI(14): $r$d"
    }

    private fun buildRiskProfileInfo(
        slAtrMultiple: Double,
        atr: Double,
        spread: Double,
        symbol: String,
        m30Bias: MarketBias?
    ): String {
        val m30Txt = m30Bias?.let { " | 30M Context: ${it.label}" } ?: ""
        return "ATR: ${formatPrice(atr, symbol)} | SL: ${String.format(Locale.US, "%.2f", slAtrMultiple)}x ATR | Spread: ${formatPrice(spread, symbol)}$m30Txt"
    }

    private fun formatPrice(price: Double, symbol: String): String =
        MicroSetupEvaluators.formatPrice(price, symbol)
}
