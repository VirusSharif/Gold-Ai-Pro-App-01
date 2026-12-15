package com.example.domain.engine

import com.example.data.market.CandleUtils
import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.ConfidenceLevel
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.ForecastRegimeAccuracy
import com.example.domain.model.ForecastTimeframeAccuracy
import com.example.domain.model.ForecastValidationSummary
import com.example.domain.model.MarketBias
import com.example.domain.model.MarketForecast
import com.example.domain.model.ScalpSetupModel
import com.example.domain.model.SignalDirection
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class BacktestTradeRecord(
    val signalId: String,
    val symbol: String,
    val direction: SignalDirection,
    val executionType: EntryExecutionType,
    val setupModel: ScalpSetupModel,
    val executionTimeframe: Timeframe,
    val signalCreatedAtMs: Long,
    val entryTimeMs: Long,
    val exitTimeMs: Long,
    val entryPriceWithCost: Double,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val slAtrMultiple: Double,
    val slPercentOfPrice: Double,
    val hitTp1: Boolean,
    val hitTp2: Boolean,
    val hitTp3: Boolean,
    val hitSl: Boolean,
    val closedAtBreakeven: Boolean,
    val achieved3R: Boolean,
    val achieved4R: Boolean,
    val achieved5R: Boolean,
    val maxNetFavorableR: Double,
    val holdingMinutes: Double,
    val grossR: Double,
    val executionCostR: Double,
    val netR: Double,
    val score: Int
)

data class ModelBacktestSummary(
    val model: ScalpSetupModel,
    val executedTrades: Int,
    val winningTrades: Int,
    val winRatePercent: Double,
    val expectancyR: Double,
    val netRMultiple: Double,
    val achieved3RCount: Int,
    val achieved4RCount: Int,
    val achieved5RCount: Int,
    val avgHoldingMinutes: Double
)

data class BacktestMetrics(
    val splitName: String,
    val executionTimeframe: Timeframe,
    val barsEvaluated: Int,
    val totalSignalsGenerated: Int,
    val executedTrades: Int,
    val expiredConditionalSetups: Int,
    val winningTrades: Int,
    val losingTrades: Int,
    val breakevenTrades: Int,
    val winRatePercent: Double,
    val profitFactor: Double,
    val expectancyR: Double,
    val netRMultiple: Double,
    val maxDrawdownR: Double,
    val avgHoldingMinutes: Double,
    val tp1HitRatePercent: Double,
    val tp2HitRatePercent: Double,
    val tp3HitRatePercent: Double,
    val slHitRatePercent: Double,
    val achieved3RCount: Int,
    val achieved4RCount: Int,
    val achieved5RCount: Int,
    val avgSlAtrMultiple: Double,
    val avgSlPercentOfPrice: Double,
    val totalExecutionCostR: Double,
    val perModelStats: Map<ScalpSetupModel, ModelBacktestSummary>,
    val trades: List<BacktestTradeRecord>
)

data class WalkForwardBacktestReport(
    val symbol: String,
    val executionTimeframe: Timeframe,
    val inSample: BacktestMetrics,
    val outOfSample: BacktestMetrics
)

data class WalkForwardForecastReport(
    val symbol: String,
    val inSample: ForecastValidationSummary,
    val outOfSample: ForecastValidationSummary
)

/**
 * Zero-Look-Ahead Chronological Walk-Forward Backtester for the Smart Micro-Liquidity Scalping Engine.
 *
 * Supports:
 * - Multi-timeframe execution backtesting (1M, 3M, 5M).
 * - Independent per-model evaluation across all 9 Setup Models (A-I).
 * - Explicit tracking of 1:3, 1:4, and 1:5 R:R achievements net of spread, slippage, and commission.
 * - Worst-case intra-bar conflict resolution (if a bar crosses SL before TP1, SL wins).
 */
class ScalpingBacktester(
    private val engine: MultiTimeframeSignalEngine = MultiTimeframeSignalEngine(),
    private val warmupBars1m: Int = 180,
    private val cryptoCommissionPerSideBps: Double = 2.0,
    private val fxMetalsCommissionPerSideBps: Double = 0.30
) {

    fun runWalkForward(
        symbol: String,
        allM1Candles: List<Candle>,
        dailyCandles: List<Candle> = emptyList(),
        trainFraction: Double = 0.50,
        executionTimeframe: Timeframe = Timeframe.M1,
        setupModelFilter: ScalpSetupModel? = null
    ): WalkForwardBacktestReport {
        val closed = allM1Candles.filter { it.isClosed }.sortedBy { it.openTimeMs }
        val minWarmup = effectiveWarmupM1Bars(executionTimeframe)
        val splitIdx = (closed.size * trainFraction).toInt()
            .coerceIn(minWarmup + 30, (closed.size - 30).coerceAtLeast(minWarmup))
        val inSampleSlice = closed.subList(0, splitIdx)

        val outSampleMetrics = evaluateWindow(
            splitName = "OUT_OF_SAMPLE",
            symbol = symbol,
            fullHistory = closed,
            startEvalIdx = splitIdx,
            endEvalIdx = closed.lastIndex,
            dailyCandles = dailyCandles,
            executionTimeframe = executionTimeframe,
            setupModelFilter = setupModelFilter
        )
        val inSampleMetrics = evaluateWindow(
            splitName = "IN_SAMPLE",
            symbol = symbol,
            fullHistory = inSampleSlice,
            startEvalIdx = minWarmup.coerceAtMost(inSampleSlice.lastIndex),
            endEvalIdx = inSampleSlice.lastIndex,
            dailyCandles = dailyCandles,
            executionTimeframe = executionTimeframe,
            setupModelFilter = setupModelFilter
        )
        return WalkForwardBacktestReport(
            symbol = symbol,
            executionTimeframe = executionTimeframe,
            inSample = inSampleMetrics,
            outOfSample = outSampleMetrics
        )
    }

    fun runPerModelAudit(
        symbol: String,
        allM1Candles: List<Candle>,
        dailyCandles: List<Candle> = emptyList(),
        executionTimeframe: Timeframe = Timeframe.M1
    ): Map<ScalpSetupModel, BacktestMetrics> {
        val closed = allM1Candles.filter { it.isClosed }.sortedBy { it.openTimeMs }
        val minWarmup = effectiveWarmupM1Bars(executionTimeframe)
        return ScalpSetupModel.entries.associateWith { model ->
            evaluateWindow(
                splitName = "MODEL_${model.code}",
                symbol = symbol,
                fullHistory = closed,
                startEvalIdx = minWarmup.coerceAtMost(closed.lastIndex),
                endEvalIdx = closed.lastIndex,
                dailyCandles = dailyCandles,
                executionTimeframe = executionTimeframe,
                setupModelFilter = model
            )
        }
    }

    fun evaluateWindow(
        splitName: String,
        symbol: String,
        fullHistory: List<Candle>,
        startEvalIdx: Int,
        endEvalIdx: Int,
        dailyCandles: List<Candle> = emptyList(),
        executionTimeframe: Timeframe = Timeframe.M1,
        setupModelFilter: ScalpSetupModel? = null
    ): BacktestMetrics {
        val minWarmup = effectiveWarmupM1Bars(executionTimeframe)
        if (fullHistory.size < minWarmup + 5 || startEvalIdx >= endEvalIdx) {
            return emptyMetrics(splitName, executionTimeframe)
        }
        val profile = ScalpingProfiles.forSymbol(symbol)
        val spread = profile.estimatedSpreadPrice
        val slippage = profile.estimatedSlippagePrice
        val roundTripSlipSpread = spread + slippage * 2.0

        val trades = mutableListOf<BacktestTradeRecord>()
        var signalsGenerated = 0
        var expiredConditionals = 0

        var activeSignal: TradeSignal? = null
        var isActivated = false
        var zoneTouched = false
        var entryTimeMs = 0L
        var actualEntry = 0.0
        var hitTp1 = false
        var hitTp2 = false
        var hitTp3 = false
        var maxPeakGrossR = 0.0
        var cooldownUntilBar = -1
        val seenSignatures = mutableSetOf<String>()

        val evalStepBars = when (executionTimeframe) {
            Timeframe.M3 -> 3
            Timeframe.M5 -> 5
            else -> 1
        }
        val historySpan = when (executionTimeframe) {
            Timeframe.M3 -> 960
            Timeframe.M5 -> 1440
            else -> 720
        }

        var i = startEvalIdx.coerceAtLeast(minWarmup)
        while (i <= endEvalIdx) {
            val bar = fullHistory[i]

            if (activeSignal != null) {
                val sig = activeSignal
                val isBuy = sig.direction == SignalDirection.BUY

                if (!isActivated) {
                    val preEntrySlBreached = if (isBuy) bar.low <= sig.stopLoss else bar.high >= sig.stopLoss
                    if (bar.closeTimeMs >= sig.expiresAtMs || preEntrySlBreached) {
                        expiredConditionals++
                        activeSignal = null
                        zoneTouched = false
                        cooldownUntilBar = i + 1
                    } else {
                        val touches = bar.low <= sig.entryPrice && bar.high >= sig.entryPrice
                        if (touches) zoneTouched = true
                        val candidateFill = if (isBuy) bar.close + spread * 0.5 + slippage else bar.close - spread * 0.5 - slippage
                        val remainingReward = if (isBuy) sig.tp1 - candidateFill else candidateFill - sig.tp1
                        val actualRisk = abs(candidateFill - sig.stopLoss).coerceAtLeast(1e-8)
                        val preservesRr = (remainingReward / actualRisk) >= 1.5
                        val directionalConfirm = if (isBuy) {
                            zoneTouched && bar.close > bar.open && bar.close > sig.stopLoss && preservesRr
                        } else {
                            zoneTouched && bar.close < bar.open && bar.close < sig.stopLoss && preservesRr
                        }
                        if (directionalConfirm) {
                            isActivated = true
                            zoneTouched = false
                            entryTimeMs = bar.closeTimeMs
                            actualEntry = candidateFill
                            maxPeakGrossR = 0.0
                        }
                    }
                    i++
                    continue
                }

                if (bar.closeTimeMs > entryTimeMs) {
                    val risk = abs(actualEntry - sig.stopLoss).coerceAtLeast(1e-8)
                    val slCrossed = if (isBuy) bar.low <= sig.stopLoss else bar.high >= sig.stopLoss
                    val tp1Crossed = if (isBuy) bar.high >= sig.tp1 else bar.low <= sig.tp1
                    val tp2Crossed = if (isBuy) bar.high >= sig.tp2 else bar.low <= sig.tp2
                    val tp3Crossed = if (isBuy) bar.high >= sig.tp3 else bar.low <= sig.tp3

                    val favorableExcursion = if (isBuy) bar.high - actualEntry else actualEntry - bar.low
                    val barPeakR = (favorableExcursion / risk).coerceAtLeast(0.0)

                    val commBps = if (profile.assetClass == AssetClass.CRYPTO) {
                        if (sig.executionType == EntryExecutionType.CONDITIONAL_ENTRY) 0.8 else cryptoCommissionPerSideBps
                    } else {
                        fxMetalsCommissionPerSideBps
                    }
                    val commissionCost = actualEntry * (commBps * 2.0 / 10_000.0)
                    val totalCostR = (roundTripSlipSpread + commissionCost) / risk

                    // Conservative worst-case: if SL is crossed before TP1 -> SL hit
                    if (slCrossed && !hitTp1) {
                        val holdMin = max(1.0, (bar.closeTimeMs - entryTimeMs) / 60_000.0)
                        val netR = -1.0 - totalCostR
                        val peakNet = max(0.0, maxPeakGrossR - totalCostR)
                        trades.add(
                            BacktestTradeRecord(
                                signalId = sig.id,
                                symbol = symbol,
                                direction = sig.direction,
                                executionType = sig.executionType,
                                setupModel = sig.setupModel,
                                executionTimeframe = executionTimeframe,
                                signalCreatedAtMs = sig.createdAtMs,
                                entryTimeMs = entryTimeMs,
                                exitTimeMs = bar.closeTimeMs,
                                entryPriceWithCost = actualEntry,
                                stopLoss = sig.stopLoss,
                                tp1 = sig.tp1,
                                tp2 = sig.tp2,
                                tp3 = sig.tp3,
                                slAtrMultiple = sig.slAtrMultiple,
                                slPercentOfPrice = (abs(sig.entryPrice - sig.stopLoss) / sig.entryPrice) * 100.0,
                                hitTp1 = false,
                                hitTp2 = false,
                                hitTp3 = false,
                                hitSl = true,
                                closedAtBreakeven = false,
                                achieved3R = false,
                                achieved4R = false,
                                achieved5R = false,
                                maxNetFavorableR = peakNet,
                                holdingMinutes = holdMin,
                                grossR = -1.0,
                                executionCostR = totalCostR,
                                netR = netR,
                                score = sig.scoreBreakdown.totalScore
                            )
                        )
                        activeSignal = null
                        cooldownUntilBar = i + 2
                        i++
                        continue
                    }

                    maxPeakGrossR = max(maxPeakGrossR, barPeakR)

                    val rr1Actual = abs(sig.tp1 - actualEntry) / risk
                    val rr2Actual = abs(sig.tp2 - actualEntry) / risk
                    val rr3Actual = abs(sig.tp3 - actualEntry) / risk

                    if (hitTp1) {
                        val backToEntry = if (isBuy) bar.low <= actualEntry else bar.high >= actualEntry
                        if (backToEntry && !tp2Crossed && !tp3Crossed) {
                            val holdMin = max(1.0, (bar.closeTimeMs - entryTimeMs) / 60_000.0)
                            val grossR = if (hitTp2) 0.50 * rr1Actual + 0.30 * rr2Actual else 0.60 * rr1Actual
                            val netR = grossR - totalCostR
                            val peakNet = max(netR, maxPeakGrossR - totalCostR)
                            trades.add(
                                BacktestTradeRecord(
                                    signalId = sig.id,
                                    symbol = symbol,
                                    direction = sig.direction,
                                    executionType = sig.executionType,
                                    setupModel = sig.setupModel,
                                    executionTimeframe = executionTimeframe,
                                    signalCreatedAtMs = sig.createdAtMs,
                                    entryTimeMs = entryTimeMs,
                                    exitTimeMs = bar.closeTimeMs,
                                    entryPriceWithCost = actualEntry,
                                    stopLoss = sig.stopLoss,
                                    tp1 = sig.tp1,
                                    tp2 = sig.tp2,
                                    tp3 = sig.tp3,
                                    slAtrMultiple = sig.slAtrMultiple,
                                    slPercentOfPrice = (abs(sig.entryPrice - sig.stopLoss) / sig.entryPrice) * 100.0,
                                    hitTp1 = true,
                                    hitTp2 = hitTp2,
                                    hitTp3 = false,
                                    hitSl = false,
                                    closedAtBreakeven = true,
                                    achieved3R = peakNet >= 3.0 || (rr1Actual - totalCostR) >= 2.85,
                                    achieved4R = peakNet >= 4.0 || (hitTp2 && rr2Actual - totalCostR >= 3.85),
                                    achieved5R = peakNet >= 5.0,
                                    maxNetFavorableR = peakNet,
                                    holdingMinutes = holdMin,
                                    grossR = grossR,
                                    executionCostR = totalCostR,
                                    netR = netR,
                                    score = sig.scoreBreakdown.totalScore
                                )
                            )
                            activeSignal = null
                            cooldownUntilBar = i + 2
                            i++
                            continue
                        }
                    }

                    if (!hitTp1 && tp1Crossed) hitTp1 = true
                    if (!hitTp2 && tp2Crossed) hitTp2 = true
                    if (!hitTp3 && tp3Crossed) hitTp3 = true

                    val tfMult = max(1, (executionTimeframe.intervalMs / 60_000L).toInt())
                    val maxHorizMs = max(profile.maxHoldingMinutes * 2, 48 * tfMult) * 60_000L
                    val timedOut = (bar.closeTimeMs - entryTimeMs) >= maxHorizMs

                    if (hitTp3 || (hitTp1 && sig.tp3 == sig.tp1) || timedOut) {
                        val holdMin = max(1.0, (bar.closeTimeMs - entryTimeMs) / 60_000.0)
                        val grossR = when {
                            hitTp3 -> 0.45 * rr1Actual + 0.30 * rr2Actual + 0.25 * rr3Actual
                            hitTp2 -> 0.60 * rr1Actual + 0.40 * rr2Actual
                            hitTp1 -> rr1Actual
                            else -> {
                                val exitDelta = if (isBuy) bar.close - actualEntry else actualEntry - bar.close
                                exitDelta / risk
                            }
                        }
                        val netR = grossR - totalCostR
                        val peakNet = max(netR, maxPeakGrossR - totalCostR)
                        trades.add(
                            BacktestTradeRecord(
                                signalId = sig.id,
                                symbol = symbol,
                                direction = sig.direction,
                                executionType = sig.executionType,
                                setupModel = sig.setupModel,
                                executionTimeframe = executionTimeframe,
                                signalCreatedAtMs = sig.createdAtMs,
                                entryTimeMs = entryTimeMs,
                                exitTimeMs = bar.closeTimeMs,
                                entryPriceWithCost = actualEntry,
                                stopLoss = sig.stopLoss,
                                tp1 = sig.tp1,
                                tp2 = sig.tp2,
                                tp3 = sig.tp3,
                                slAtrMultiple = sig.slAtrMultiple,
                                slPercentOfPrice = (abs(sig.entryPrice - sig.stopLoss) / sig.entryPrice) * 100.0,
                                hitTp1 = hitTp1,
                                hitTp2 = hitTp2,
                                hitTp3 = hitTp3,
                                hitSl = false,
                                closedAtBreakeven = false,
                                achieved3R = peakNet >= 3.0 || (hitTp1 && rr1Actual - totalCostR >= 2.85),
                                achieved4R = peakNet >= 4.0 || (hitTp2 && rr2Actual - totalCostR >= 3.85),
                                achieved5R = peakNet >= 5.0 || (hitTp3 && rr3Actual - totalCostR >= 4.85),
                                maxNetFavorableR = peakNet,
                                holdingMinutes = holdMin,
                                grossR = grossR,
                                executionCostR = totalCostR,
                                netR = netR,
                                score = sig.scoreBreakdown.totalScore
                            )
                        )
                        activeSignal = null
                        cooldownUntilBar = i + 2
                    }
                }
                i++
                continue
            }

            // Evaluate only on closed bars matching executionTimeframe cadence (zero look-ahead)
            val isBarAligned = ((i - minWarmup) % evalStepBars == 0)
            if (i >= cooldownUntilBar && isBarAligned) {
                val windowStart = max(0, i - historySpan)
                val m1Slice = fullHistory.subList(windowStart, i + 1)
                val m3Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M3)
                val m5Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M5)
                val m15Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M15)
                val m30Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M30)
                val validDaily = dailyCandles.filter { it.closeTimeMs <= bar.closeTimeMs }

                val res = engine.evaluate(
                    symbol = symbol,
                    m15Candles = m15Slice,
                    m5Candles = m5Slice,
                    m3Candles = m3Slice,
                    m1Candles = m1Slice,
                    dailyCandles = validDaily,
                    m30Candles = m30Slice,
                    nowMs = bar.closeTimeMs,
                    executionTimeframe = executionTimeframe,
                    setupModelFilter = setupModelFilter
                )

                val candidate = res.activeSignal
                if (candidate != null && !seenSignatures.contains(candidate.setupSignature)) {
                    seenSignatures.add(candidate.setupSignature)
                    signalsGenerated++
                    activeSignal = candidate
                    zoneTouched = false
                    hitTp1 = false
                    hitTp2 = false
                    hitTp3 = false
                    maxPeakGrossR = 0.0
                    if (candidate.executionType == EntryExecutionType.MARKET_ENTRY) {
                        isActivated = true
                        entryTimeMs = bar.closeTimeMs
                        val halfSpread = spread * 0.5
                        val isBuy = candidate.direction == SignalDirection.BUY
                        actualEntry = if (isBuy) candidate.entryPrice + halfSpread + slippage else candidate.entryPrice - halfSpread - slippage
                    } else {
                        isActivated = false
                        entryTimeMs = 0L
                        actualEntry = 0.0
                    }
                }
            }
            i++
        }

        return summarize(
            splitName = splitName,
            executionTimeframe = executionTimeframe,
            barsEvaluated = (endEvalIdx - startEvalIdx + 1).coerceAtLeast(0),
            signalsGenerated = signalsGenerated,
            expiredConditionals = expiredConditionals,
            trades = trades
        )
    }

    private fun effectiveWarmupM1Bars(tf: Timeframe): Int = when (tf) {
        Timeframe.M3 -> max(warmupBars1m, 240)
        Timeframe.M5 -> max(warmupBars1m, 300)
        else -> warmupBars1m
    }

    private fun summarize(
        splitName: String,
        executionTimeframe: Timeframe,
        barsEvaluated: Int,
        signalsGenerated: Int,
        expiredConditionals: Int,
        trades: List<BacktestTradeRecord>
    ): BacktestMetrics {
        if (trades.isEmpty()) {
            return emptyMetrics(splitName, executionTimeframe, barsEvaluated, signalsGenerated, expiredConditionals)
        }
        val wins = trades.count { it.netR > 0.05 }
        val losses = trades.count { it.netR < -0.05 }
        val breakevens = trades.size - wins - losses

        val grossWins = trades.filter { it.netR > 0.0 }.sumOf { it.netR }
        val grossLosses = abs(trades.filter { it.netR < 0.0 }.sumOf { it.netR })
        val profitFactor = when {
            grossLosses > 1e-8 -> grossWins / grossLosses
            grossWins > 0.0 -> 99.0
            else -> 0.0
        }

        val netR = trades.sumOf { it.netR }
        val expectancyR = netR / trades.size.toDouble()
        val winRate = (wins.toDouble() / trades.size.toDouble()) * 100.0

        var equity = 0.0
        var peak = 0.0
        var maxDd = 0.0
        for (t in trades) {
            equity += t.netR
            if (equity > peak) peak = equity
            val dd = peak - equity
            if (dd > maxDd) maxDd = dd
        }

        val perModel = trades.groupBy { it.setupModel }.mapValues { (model, list) ->
            val mWins = list.count { it.netR > 0.05 }
            val mNet = list.sumOf { it.netR }
            ModelBacktestSummary(
                model = model,
                executedTrades = list.size,
                winningTrades = mWins,
                winRatePercent = (mWins.toDouble() / list.size) * 100.0,
                expectancyR = mNet / list.size,
                netRMultiple = mNet,
                achieved3RCount = list.count { it.achieved3R },
                achieved4RCount = list.count { it.achieved4R },
                achieved5RCount = list.count { it.achieved5R },
                avgHoldingMinutes = list.map { it.holdingMinutes }.average()
            )
        }

        val n = trades.size.toDouble()
        return BacktestMetrics(
            splitName = splitName,
            executionTimeframe = executionTimeframe,
            barsEvaluated = barsEvaluated,
            totalSignalsGenerated = signalsGenerated,
            executedTrades = trades.size,
            expiredConditionalSetups = expiredConditionals,
            winningTrades = wins,
            losingTrades = losses,
            breakevenTrades = breakevens,
            winRatePercent = winRate,
            profitFactor = profitFactor,
            expectancyR = expectancyR,
            netRMultiple = netR,
            maxDrawdownR = maxDd,
            avgHoldingMinutes = trades.map { it.holdingMinutes }.average(),
            tp1HitRatePercent = (trades.count { it.hitTp1 } / n) * 100.0,
            tp2HitRatePercent = (trades.count { it.hitTp2 } / n) * 100.0,
            tp3HitRatePercent = (trades.count { it.hitTp3 } / n) * 100.0,
            slHitRatePercent = (trades.count { it.hitSl } / n) * 100.0,
            achieved3RCount = trades.count { it.achieved3R },
            achieved4RCount = trades.count { it.achieved4R },
            achieved5RCount = trades.count { it.achieved5R },
            avgSlAtrMultiple = trades.map { it.slAtrMultiple }.average(),
            avgSlPercentOfPrice = trades.map { it.slPercentOfPrice }.average(),
            totalExecutionCostR = trades.sumOf { it.executionCostR },
            perModelStats = perModel,
            trades = trades
        )
    }

    private fun emptyMetrics(
        splitName: String,
        executionTimeframe: Timeframe,
        barsEvaluated: Int = 0,
        signalsGenerated: Int = 0,
        expiredConditionals: Int = 0
    ) = BacktestMetrics(
        splitName = splitName,
        executionTimeframe = executionTimeframe,
        barsEvaluated = barsEvaluated,
        totalSignalsGenerated = signalsGenerated,
        executedTrades = 0,
        expiredConditionalSetups = expiredConditionals,
        winningTrades = 0,
        losingTrades = 0,
        breakevenTrades = 0,
        winRatePercent = 0.0,
        profitFactor = 0.0,
        expectancyR = 0.0,
        netRMultiple = 0.0,
        maxDrawdownR = 0.0,
        avgHoldingMinutes = 0.0,
        tp1HitRatePercent = 0.0,
        tp2HitRatePercent = 0.0,
        tp3HitRatePercent = 0.0,
        slHitRatePercent = 0.0,
        achieved3RCount = 0,
        achieved4RCount = 0,
        achieved5RCount = 0,
        avgSlAtrMultiple = 0.0,
        avgSlPercentOfPrice = 0.0,
        totalExecutionCostR = 0.0,
        perModelStats = emptyMap(),
        trades = emptyList()
    )

    private data class ForecastEvalOutcome(
        val forecast: MarketForecast,
        val directionCorrect: Boolean,
        val hitTp1: Boolean,
        val hitTp2: Boolean,
        val hitTp3: Boolean,
        val hitSlBeforeTp: Boolean,
        val forecastErrorPoints: Double,
        val targetDistanceErrorPoints: Double,
        val realizedMovePoints: Double,
        val timeToTargetMinutes: Double?,
        val brierSquaredError: Double
    )

    fun validateForecastsWalkForward(
        symbol: String,
        allM1Candles: List<Candle>,
        dailyCandles: List<Candle> = emptyList(),
        trainFraction: Double = 0.50,
        timeframes: List<Timeframe> = listOf(Timeframe.M1, Timeframe.M3, Timeframe.M5, Timeframe.M15),
        config: ScalpingEngineConfig = ScalpingEngineConfig()
    ): WalkForwardForecastReport {
        val closed = allM1Candles.filter { it.isClosed }.sortedBy { it.openTimeMs }
        val minWarmup = max(warmupBars1m, 120)
        val splitIdx = (closed.size * trainFraction).toInt()
            .coerceIn(minWarmup + 20, (closed.size - 25).coerceAtLeast(minWarmup))

        val inSample = evaluateForecastWindow(
            splitName = "IN_SAMPLE",
            symbol = symbol,
            history = closed.subList(0, splitIdx),
            startIdx = minWarmup.coerceAtMost(splitIdx - 1),
            endIdx = splitIdx - 1,
            dailyCandles = dailyCandles,
            timeframes = timeframes,
            config = config
        )
        val outOfSample = evaluateForecastWindow(
            splitName = "OUT_OF_SAMPLE",
            symbol = symbol,
            history = closed,
            startIdx = splitIdx,
            endIdx = closed.lastIndex,
            dailyCandles = dailyCandles,
            timeframes = timeframes,
            config = config
        )
        return WalkForwardForecastReport(
            symbol = symbol,
            inSample = inSample,
            outOfSample = outOfSample
        )
    }

    private fun evaluateForecastWindow(
        splitName: String,
        symbol: String,
        history: List<Candle>,
        startIdx: Int,
        endIdx: Int,
        dailyCandles: List<Candle>,
        timeframes: List<Timeframe>,
        config: ScalpingEngineConfig
    ): ForecastValidationSummary {
        if (history.size < 80 || startIdx >= endIdx) {
            return emptyForecastSummary(splitName, symbol)
        }
        val profile = ScalpingProfiles.forSymbol(symbol)
        val spread = profile.estimatedSpreadPrice
        val slippage = profile.estimatedSlippagePrice
        val outcomes = mutableListOf<ForecastEvalOutcome>()

        for (tf in timeframes) {
            val tfMinutes = max(1, (tf.intervalMs / 60_000L).toInt())
            val minNeededM1 = max(80, tfMinutes * 24)
            val evalStride = max(4, tfMinutes * 3)
            val windowLookback = max(420, tfMinutes * 60)

            var i = max(startIdx, minNeededM1)
            while (i <= endIdx - 12) {
                val winStart = max(0, i - windowLookback)
                val m1Slice = history.subList(winStart, i + 1)
                val m3Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M3)
                val m5Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M5)
                val m15Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M15)
                val m30Slice = CandleUtils.aggregateCandles(m1Slice, Timeframe.M30)
                val validDaily = dailyCandles.filter { it.closeTimeMs <= history[i].closeTimeMs }

                val m30 = if (m30Slice.size >= 15) SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M30, m30Slice, validDaily) else null
                val m15 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M15, m15Slice, validDaily)
                val m5 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M5, m5Slice, validDaily, externalLiquidityPools = m15.liquidityLevels)
                val m3 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M3, m3Slice, validDaily, externalLiquidityPools = m15.liquidityLevels + m5.liquidityLevels)
                val m1 = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M1, m1Slice, validDaily, externalLiquidityPools = m15.liquidityLevels + m5.liquidityLevels + m3.liquidityLevels)

                val execCandles = when (tf) {
                    Timeframe.M3 -> m3Slice
                    Timeframe.M5 -> m5Slice
                    Timeframe.M15 -> m15Slice
                    else -> m1Slice
                }
                val execAnalysis = when (tf) {
                    Timeframe.M3 -> m3
                    Timeframe.M5 -> m5
                    Timeframe.M15 -> m15
                    else -> m1
                }

                if (execCandles.size >= 24) {
                    val forecast = MarketPredictionEngine.predict(
                        symbol = symbol,
                        executionTimeframe = tf,
                        closedExecCandles = execCandles,
                        m30 = m30,
                        m15 = m15,
                        m5 = m5,
                        m3 = m3,
                        execAnalysis = execAnalysis,
                        profile = profile,
                        config = config,
                        bid = null,
                        ask = null,
                        nowMs = history[i].closeTimeMs
                    )
                    if (forecast.confidenceLevel != ConfidenceLevel.INSUFFICIENT_EVIDENCE &&
                        forecast.predictedDirection != MarketBias.NEUTRAL &&
                        forecast.target1 != null &&
                        forecast.plannedStopLoss != null
                    ) {
                        outcomes.add(
                            scoreForecastAgainstFutureBars(
                                forecast = forecast,
                                futureM1Bars = history.subList(i + 1, min(history.size, i + 1 + max(12, forecast.expectedHorizonMaxMinutes))),
                                spread = spread,
                                slippage = slippage,
                                commBps = if (profile.assetClass == AssetClass.CRYPTO) cryptoCommissionPerSideBps else fxMetalsCommissionPerSideBps
                            )
                        )
                    }
                }
                i += evalStride
            }
        }

        if (outcomes.isEmpty()) {
            return emptyForecastSummary(splitName, symbol)
        }

        val n = outcomes.size.toDouble()
        val regimeBreakdowns = outcomes.groupBy { it.forecast.mathMetrics.marketRegime }.map { (regime, list) ->
            val rn = list.size.toDouble()
            val times = list.mapNotNull { it.timeToTargetMinutes }
            ForecastRegimeAccuracy(
                regime = regime,
                forecastsEvaluated = list.size,
                directionalAccuracyPercent = (list.count { it.directionCorrect } / rn) * 100.0,
                tp1HitRatePercent = (list.count { it.hitTp1 } / rn) * 100.0,
                slBeforeTpRatePercent = (list.count { it.hitSlBeforeTp } / rn) * 100.0,
                meanForecastErrorPoints = list.map { it.forecastErrorPoints }.average(),
                avgTimeToTargetMinutes = if (times.isNotEmpty()) times.average() else 0.0
            )
        }.sortedByDescending { it.forecastsEvaluated }

        val timeframeBreakdowns = outcomes.groupBy { it.forecast.executionTimeframe }.map { (tf, list) ->
            val tn = list.size.toDouble()
            val times = list.mapNotNull { it.timeToTargetMinutes }
            ForecastTimeframeAccuracy(
                timeframe = tf,
                forecastsEvaluated = list.size,
                directionalAccuracyPercent = (list.count { it.directionCorrect } / tn) * 100.0,
                tp1HitRatePercent = (list.count { it.hitTp1 } / tn) * 100.0,
                slBeforeTpRatePercent = (list.count { it.hitSlBeforeTp } / tn) * 100.0,
                meanTargetDistanceErrorPoints = list.map { it.targetDistanceErrorPoints }.average(),
                avgTimeToTargetMinutes = if (times.isNotEmpty()) times.average() else 0.0
            )
        }.sortedBy { it.timeframe.intervalMs }

        val targetTimes = outcomes.mapNotNull { it.timeToTargetMinutes }
        return ForecastValidationSummary(
            splitName = splitName,
            symbol = symbol,
            forecastsEvaluated = outcomes.size,
            directionalAccuracyPercent = (outcomes.count { it.directionCorrect } / n) * 100.0,
            tp1HitRatePercent = (outcomes.count { it.hitTp1 } / n) * 100.0,
            tp2HitRatePercent = (outcomes.count { it.hitTp2 } / n) * 100.0,
            tp3HitRatePercent = (outcomes.count { it.hitTp3 } / n) * 100.0,
            slBeforeTpRatePercent = (outcomes.count { it.hitSlBeforeTp } / n) * 100.0,
            meanForecastErrorPoints = outcomes.map { it.forecastErrorPoints }.average(),
            meanTargetDistanceErrorPoints = outcomes.map { it.targetDistanceErrorPoints }.average(),
            meanPredictedMovePoints = outcomes.map { it.forecast.expectedMovePoints }.average(),
            meanRealizedMovePoints = outcomes.map { it.realizedMovePoints }.average(),
            avgTimeToTargetMinutes = if (targetTimes.isNotEmpty()) targetTimes.average() else 0.0,
            brierCalibrationError = outcomes.map { it.brierSquaredError }.average(),
            predictedTp1ProbAvgPercent = outcomes.map { it.forecast.tp1Prob * 100.0 }.average(),
            empiricalTp1HitRatePercent = (outcomes.count { it.hitTp1 } / n) * 100.0,
            regimeBreakdowns = regimeBreakdowns,
            timeframeBreakdowns = timeframeBreakdowns
        )
    }

    private fun scoreForecastAgainstFutureBars(
        forecast: MarketForecast,
        futureM1Bars: List<Candle>,
        spread: Double,
        slippage: Double,
        commBps: Double
    ): ForecastEvalOutcome {
        val isBuy = forecast.predictedDirection == MarketBias.BULLISH
        val refPrice = forecast.currentPrice
        val sl = forecast.plannedStopLoss ?: refPrice
        val tp1 = forecast.target1 ?: refPrice
        val tp2 = forecast.target2 ?: tp1
        val tp3 = forecast.target3 ?: tp2
        val roundTripCost = spread + slippage * 2.0 + refPrice * (commBps * 2.0 / 10_000.0)

        var hitTp1 = false
        var hitTp2 = false
        var hitTp3 = false
        var hitSlBeforeTp = false
        var timeToTp1Min: Double? = null
        var maxFavorable = 0.0

        for (bar in futureM1Bars) {
            val fav = if (isBuy) bar.high - refPrice - roundTripCost else refPrice - bar.low - roundTripCost
            if (fav > maxFavorable) maxFavorable = fav

            val slHit = if (isBuy) bar.low <= sl + slippage else bar.high >= sl - slippage
            val tp1HitNow = if (isBuy) bar.high >= tp1 + roundTripCost * 0.5 else bar.low <= tp1 - roundTripCost * 0.5
            val tp2HitNow = if (isBuy) bar.high >= tp2 + roundTripCost * 0.5 else bar.low <= tp2 - roundTripCost * 0.5
            val tp3HitNow = if (isBuy) bar.high >= tp3 + roundTripCost * 0.5 else bar.low <= tp3 - roundTripCost * 0.5

            // Conservative worst-case: if SL hits before TP1 (or same bar), SL wins
            if (slHit && !hitTp1) {
                hitSlBeforeTp = true
                break
            }
            if (!hitTp1 && tp1HitNow) {
                hitTp1 = true
                timeToTp1Min = max(1.0, (bar.closeTimeMs - forecast.createdAtMs) / 60_000.0)
            }
            if (!hitTp2 && tp2HitNow) hitTp2 = true
            if (!hitTp3 && tp3HitNow) hitTp3 = true

            if (slHit) break
        }

        val endClose = futureM1Bars.lastOrNull()?.close ?: refPrice
        val netDirMove = if (isBuy) endClose - refPrice else refPrice - endClose
        val directionCorrect = hitTp1 || (!hitSlBeforeTp && netDirMove > 0.0)
        val tp1Dist = abs(tp1 - refPrice)
        val forecastErr = abs(forecast.expectedMovePoints - maxFavorable)
        val targetDistErr = abs(tp1Dist - maxFavorable)
        val empiricalHit = if (hitTp1) 1.0 else 0.0
        val brier = (forecast.tp1Prob - empiricalHit).let { it * it }

        return ForecastEvalOutcome(
            forecast = forecast,
            directionCorrect = directionCorrect,
            hitTp1 = hitTp1,
            hitTp2 = hitTp2,
            hitTp3 = hitTp3,
            hitSlBeforeTp = hitSlBeforeTp,
            forecastErrorPoints = forecastErr,
            targetDistanceErrorPoints = targetDistErr,
            realizedMovePoints = maxFavorable,
            timeToTargetMinutes = timeToTp1Min,
            brierSquaredError = brier
        )
    }

    private fun emptyForecastSummary(splitName: String, symbol: String) = ForecastValidationSummary(
        splitName = splitName,
        symbol = symbol,
        forecastsEvaluated = 0,
        directionalAccuracyPercent = 0.0,
        tp1HitRatePercent = 0.0,
        tp2HitRatePercent = 0.0,
        tp3HitRatePercent = 0.0,
        slBeforeTpRatePercent = 0.0,
        meanForecastErrorPoints = 0.0,
        meanTargetDistanceErrorPoints = 0.0,
        meanPredictedMovePoints = 0.0,
        meanRealizedMovePoints = 0.0,
        avgTimeToTargetMinutes = 0.0,
        brierCalibrationError = 0.0,
        predictedTp1ProbAvgPercent = 0.0,
        empiricalTp1HitRatePercent = 0.0,
        regimeBreakdowns = emptyList(),
        timeframeBreakdowns = emptyList()
    )
}
