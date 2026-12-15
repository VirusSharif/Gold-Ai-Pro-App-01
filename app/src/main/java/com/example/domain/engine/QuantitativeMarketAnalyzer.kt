package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.MarketBias
import com.example.domain.model.MarketRegime
import com.example.domain.model.MathematicalMarketMetrics
import com.example.domain.model.StructureBreakType
import com.example.domain.model.TimeframeAnalysis
import kotlin.math.abs
import kotlin.math.exp
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.sqrt

/**
 * Quantitative & Mathematical Market Analyzer.
 *
 * Implements:
 * - ATR-based volatility modelling & volatility contraction/expansion percentiles
 * - Empirical return distribution (mean, stdDev, skewness, horizon excursion quantiles)
 * - Velocity (1st derivative) & Acceleration (2nd derivative) momentum exhaustion detection
 * - OLS Linear Regression slope & R^2 + Efficiency Ratio for Market Regime classification
 * - Strictly causal Historical Pattern Similarity matching (with Bayesian shrinkage to prevent overfitting)
 * - Calibrated Barrier / Target Reach & SL-Before-TP Probability estimation
 */
object QuantitativeMarketAnalyzer {

    data class ReturnDistributionStats(
        val meanPointChange: Double,
        val stdDevPointChange: Double,
        val skewness: Double,
        val medianAbsExcursionAtr: Double,
        val p75AbsExcursionAtr: Double,
        val p90AbsExcursionAtr: Double
    )

    data class RegressionTrendStats(
        val slopePerBarAtr: Double,
        val rSquared: Double,
        val efficiencyRatio: Double,
        val trendStrengthScore: Double // 0..100
    )

    data class HistoricalSimilarityResult(
        val sampleCount: Int,
        val bullishRate: Double,
        val bearishRate: Double,
        val meanExcursionAtr: Double,
        val targetReachBaseRate: Double
    )

    fun analyze(
        closedExecCandles: List<Candle>,
        m1Analysis: TimeframeAnalysis,
        m5Analysis: TimeframeAnalysis?,
        m15Analysis: TimeframeAnalysis?,
        horizonBars: Int = 12
    ): QuantitativeSnapshot {
        val atr1m = m1Analysis.technicals.atr14.coerceAtLeast(1e-8)
        val atr5m = (m5Analysis?.technicals?.atr14 ?: (atr1m * sqrt(5.0))).coerceAtLeast(atr1m)
        val atr15m = (m15Analysis?.technicals?.atr14 ?: (atr1m * sqrt(15.0))).coerceAtLeast(atr5m)

        val returnsStats = computeReturnDistribution(closedExecCandles, atr1m, horizonBars)
        val regression = computeRegressionAndEfficiency(closedExecCandles, atr1m)
        val (velocity, acceleration) = computeVelocityAndAcceleration(closedExecCandles, atr1m)
        val volPercentile = computeVolatilityPercentile(closedExecCandles)
        val regime = classifyRegime(
            regression = regression,
            volExpansionRatio = m1Analysis.technicals.volatilityExpansionRatio,
            volPercentile = volPercentile,
            m5Bias = m5Analysis?.bias ?: MarketBias.NEUTRAL,
            m15Bias = m15Analysis?.bias ?: MarketBias.NEUTRAL
        )
        val similarity = computeHistoricalPatternSimilarity(
            candles = closedExecCandles,
            atr = atr1m,
            execAnalysis = m1Analysis,
            horizonBars = horizonBars
        )

        // Volatility-adjusted expected move over horizonBars:
        // Blend empirical median directional excursion with sqrt(T)*ATR scaling damped by efficiency
        val sqrtHorizonMove = atr1m * sqrt(horizonBars.toDouble()) * (0.52 + 0.32 * regression.efficiencyRatio)
        val empiricalMove = returnsStats.medianAbsExcursionAtr * atr1m
        val volAdjustedMove = (0.50 * sqrtHorizonMove + 0.50 * empiricalMove).coerceAtLeast(atr1m * 1.0)

        val metrics = MathematicalMarketMetrics(
            atr1m = atr1m,
            atr5m = atr5m,
            atr15m = atr15m,
            volatilityAdjustedExpectedMovePoints = volAdjustedMove,
            returnDistributionMean = returnsStats.meanPointChange,
            returnDistributionStdDev = returnsStats.stdDevPointChange,
            returnSkewness = returnsStats.skewness,
            velocityPerBar = velocity,
            accelerationPerBar = acceleration,
            trendStrengthScore = regression.trendStrengthScore,
            regressionSlopeAtr = regression.slopePerBarAtr,
            regressionR2 = regression.rSquared,
            marketRegime = regime,
            historicalSimilaritySamples = similarity.sampleCount,
            historicalMatchedDirectionRate = max(similarity.bullishRate, similarity.bearishRate),
            historicalMatchedTargetHitRate = similarity.targetReachBaseRate,
            expectedValueR = 0.0 // Populated after target & SL probabilities are calibrated
        )

        return QuantitativeSnapshot(
            metrics = metrics,
            returnsStats = returnsStats,
            regression = regression,
            volatilityPercentile = volPercentile,
            similarity = similarity
        )
    }

    data class QuantitativeSnapshot(
        val metrics: MathematicalMarketMetrics,
        val returnsStats: ReturnDistributionStats,
        val regression: RegressionTrendStats,
        val volatilityPercentile: Double,
        val similarity: HistoricalSimilarityResult
    )

    fun computeReturnDistribution(
        candles: List<Candle>,
        atr: Double,
        horizonBars: Int
    ): ReturnDistributionStats {
        if (candles.size < 10) {
            return ReturnDistributionStats(0.0, atr * 0.5, 0.0, 1.5, 2.5, 3.5)
        }
        val window = candles.takeLast(120)
        val deltas = DoubleArray(window.size - 1) { idx ->
            window[idx + 1].close - window[idx].close
        }
        val mean = deltas.average()
        val variance = deltas.map { (it - mean).pow(2) }.average().coerceAtLeast(1e-12)
        val stdDev = sqrt(variance)
        val skewness = if (stdDev > 1e-9 && deltas.size >= 8) {
            deltas.map { ((it - mean) / stdDev).pow(3) }.average().coerceIn(-3.0, 3.0)
        } else 0.0

        // Empirical rolling horizon excursion distribution (high-low max directional travel from open)
        val step = max(1, horizonBars / 3)
        val excursionsAtr = mutableListOf<Double>()
        if (window.size > horizonBars + 2) {
            var i = 0
            while (i + horizonBars < window.size) {
                val startClose = window[i].close
                var maxAbsMove = 0.0
                for (k in 1..horizonBars) {
                    val c = window[i + k]
                    maxAbsMove = max(maxAbsMove, max(abs(c.high - startClose), abs(startClose - c.low)))
                }
                excursionsAtr.add((maxAbsMove / atr.coerceAtLeast(1e-9)).coerceIn(0.2, 18.0))
                i += step
            }
        }
        val sorted = excursionsAtr.sorted()
        fun quantile(q: Double, fallback: Double): Double {
            if (sorted.isEmpty()) return fallback
            val idx = ((sorted.size - 1) * q).toInt().coerceIn(0, sorted.lastIndex)
            return sorted[idx]
        }

        return ReturnDistributionStats(
            meanPointChange = mean,
            stdDevPointChange = stdDev,
            skewness = skewness,
            medianAbsExcursionAtr = quantile(0.50, 2.2),
            p75AbsExcursionAtr = quantile(0.75, 3.4),
            p90AbsExcursionAtr = quantile(0.90, 4.8)
        )
    }

    fun computeRegressionAndEfficiency(candles: List<Candle>, atr: Double): RegressionTrendStats {
        val window = candles.takeLast(24)
        if (window.size < 8 || atr <= 1e-9) {
            return RegressionTrendStats(0.0, 0.0, 0.0, 0.0)
        }
        val n = window.size
        val xs = DoubleArray(n) { it.toDouble() }
        val ys = DoubleArray(n) { window[it].close }
        val meanX = xs.average()
        val meanY = ys.average()

        var cov = 0.0
        var varX = 0.0
        var varY = 0.0
        for (i in 0 until n) {
            val dx = xs[i] - meanX
            val dy = ys[i] - meanY
            cov += dx * dy
            varX += dx * dx
            varY += dy * dy
        }
        val slope = if (varX > 1e-12) cov / varX else 0.0
        val r2 = if (varX > 1e-12 && varY > 1e-12) ((cov * cov) / (varX * varY)).coerceIn(0.0, 1.0) else 0.0
        val slopeAtr = (slope / atr).coerceIn(-2.5, 2.5)

        var pathSum = 0.0
        for (i in 1 until n) {
            pathSum += abs(ys[i] - ys[i - 1])
        }
        val netMove = abs(ys.last() - ys.first())
        val efficiency = if (pathSum > 1e-9) (netMove / pathSum).coerceIn(0.0, 1.0) else 0.0

        val slopeStrength = (abs(slopeAtr) / 0.35).coerceIn(0.0, 1.0)
        val trendScore = ((0.45 * r2 + 0.35 * efficiency + 0.20 * slopeStrength) * 100.0).coerceIn(0.0, 100.0)
        return RegressionTrendStats(
            slopePerBarAtr = slopeAtr,
            rSquared = r2,
            efficiencyRatio = efficiency,
            trendStrengthScore = trendScore
        )
    }

    fun computeVelocityAndAcceleration(candles: List<Candle>, atr: Double): Pair<Double, Double> {
        if (candles.size < 10 || atr <= 1e-9) return 0.0 to 0.0
        val n = candles.size
        val vNow = (candles[n - 1].close - candles[n - 5].close) / (4.0 * atr)
        val vPrev = (candles[n - 4].close - candles[n - 8].close) / (4.0 * atr)
        val accel = vNow - vPrev
        return vNow.coerceIn(-4.0, 4.0) to accel.coerceIn(-4.0, 4.0)
    }

    fun computeVolatilityPercentile(candles: List<Candle>): Double {
        if (candles.size < 25) return 0.5
        val atrSeries = TechnicalIndicators.calculateAtrSeries(candles, 14)
        val recent = atrSeries.takeLast(80)
        val current = recent.lastOrNull() ?: return 0.5
        val belowCount = recent.count { it <= current }
        return (belowCount.toDouble() / recent.size.toDouble()).coerceIn(0.0, 1.0)
    }

    private fun classifyRegime(
        regression: RegressionTrendStats,
        volExpansionRatio: Double,
        volPercentile: Double,
        m5Bias: MarketBias,
        m15Bias: MarketBias
    ): MarketRegime {
        if (volExpansionRatio >= 1.75 || volPercentile >= 0.88) {
            return MarketRegime.HIGH_VOLATILITY_EXPANSION
        }
        if (volExpansionRatio <= 0.68 || volPercentile <= 0.16) {
            return MarketRegime.VOLATILITY_COMPRESSION
        }
        if (regression.trendStrengthScore >= 48.0 || (regression.rSquared >= 0.42 && abs(regression.slopePerBarAtr) >= 0.07)) {
            return when {
                regression.slopePerBarAtr > 0.0 && (m5Bias != MarketBias.BEARISH || regression.rSquared >= 0.55) ->
                    MarketRegime.TRENDING_BULLISH
                regression.slopePerBarAtr < 0.0 && (m5Bias != MarketBias.BULLISH || regression.rSquared >= 0.55) ->
                    MarketRegime.TRENDING_BEARISH
                m15Bias == MarketBias.BULLISH && regression.slopePerBarAtr > 0.0 ->
                    MarketRegime.TRENDING_BULLISH
                m15Bias == MarketBias.BEARISH && regression.slopePerBarAtr < 0.0 ->
                    MarketRegime.TRENDING_BEARISH
                else -> MarketRegime.RANGING_ACCUMULATION
            }
        }
        return MarketRegime.RANGING_ACCUMULATION
    }

    /**
     * Strictly causal Historical Pattern Similarity:
     * Compares current compact 5D market state against historical windows separated by >= horizonBars + 5
     * to prevent look-ahead leakage and overfitting. Applies Beta(2, 2) shrinkage to outcome probabilities.
     */
    fun computeHistoricalPatternSimilarity(
        candles: List<Candle>,
        atr: Double,
        execAnalysis: TimeframeAnalysis,
        horizonBars: Int
    ): HistoricalSimilarityResult {
        if (candles.size < 65 || atr <= 1e-9) {
            return HistoricalSimilarityResult(0, 0.50, 0.50, 1.5, 0.35)
        }

        val ema9 = execAnalysis.technicals.ema9Series
        val ema20 = execAnalysis.technicals.ema20Series
        val rsiSeries = TechnicalIndicators.calculateRsiSeries(candles, 14)
        val atrSeries = TechnicalIndicators.calculateAtrSeries(candles, 14)

        fun buildStateVector(idx: Int): DoubleArray? {
            if (idx < 20 || idx >= candles.size) return null
            val localAtr = atrSeries.getOrElse(idx) { atr }.coerceAtLeast(1e-9)
            val slope5 = ((candles[idx].close - candles[idx - 5].close) / (5.0 * localAtr)).coerceIn(-2.0, 2.0) / 2.0
            val e9 = ema9.getOrNull(idx)
            val e20 = ema20.getOrNull(idx)
            val emaSpread = if (e9 != null && e20 != null) ((e9 - e20) / localAtr).coerceIn(-2.5, 2.5) / 2.5 else 0.0
            val rsi = ((rsiSeries.getOrNull(idx) ?: 50.0) - 50.0) / 50.0
            val avgAtr = atrSeries.subList(max(0, idx - 20), idx + 1).average().coerceAtLeast(1e-9)
            val volRatio = ((localAtr / avgAtr) - 1.0).coerceIn(-0.6, 1.4)
            val barBody = ((candles[idx].close - candles[idx].open) / localAtr).coerceIn(-2.0, 2.0) / 2.0
            return doubleArrayOf(slope5, emaSpread, rsi, volRatio, barBody)
        }

        val currentVec = buildStateVector(candles.lastIndex)
            ?: return HistoricalSimilarityResult(0, 0.50, 0.50, 1.5, 0.35)

        val maxSearchIdx = candles.size - horizonBars - 6
        if (maxSearchIdx <= 22) {
            return HistoricalSimilarityResult(0, 0.50, 0.50, 1.5, 0.35)
        }

        var matches = 0
        var bullWins = 0
        var bearWins = 0
        var totalExcursionAtr = 0.0
        var reached15Atr = 0

        var idx = 22
        while (idx <= maxSearchIdx) {
            val candVec = buildStateVector(idx)
            if (candVec != null) {
                val sim = cosineSimilarity(currentVec, candVec)
                val dist = euclideanDistance(currentVec, candVec)
                if (sim >= 0.72 && dist <= 1.20) {
                    val startClose = candles[idx].close
                    val endClose = candles[idx + horizonBars].close
                    val localAtr = atrSeries.getOrElse(idx) { atr }.coerceAtLeast(1e-9)
                    val netMoveAtr = (endClose - startClose) / localAtr
                    var maxFav = 0.0
                    for (k in 1..horizonBars) {
                        val b = candles[idx + k]
                        maxFav = max(maxFav, max(abs(b.high - startClose), abs(startClose - b.low)))
                    }
                    val excAtr = maxFav / localAtr
                    totalExcursionAtr += excAtr
                    if (excAtr >= 1.5) reached15Atr++
                    if (netMoveAtr > 0.25) bullWins++ else if (netMoveAtr < -0.25) bearWins++
                    matches++
                    // Step by 4 bars to avoid overlapping correlated windows (prevents overfitting)
                    idx += 4
                    continue
                }
            }
            idx++
        }

        if (matches == 0) {
            return HistoricalSimilarityResult(0, 0.50, 0.50, 1.5, 0.35)
        }

        // Bayesian Beta(2, 2) shrinkage toward 0.50
        val prior = 2.0
        val dirTotal = (bullWins + bearWins).toDouble()
        val bullRate = (bullWins + prior) / (dirTotal + 2.0 * prior)
        val bearRate = (bearWins + prior) / (dirTotal + 2.0 * prior)
        val reachRate = (reached15Atr + 1.5) / (matches + 4.0)
        val meanExc = totalExcursionAtr / matches.toDouble()

        return HistoricalSimilarityResult(
            sampleCount = matches,
            bullishRate = bullRate.coerceIn(0.15, 0.85),
            bearishRate = bearRate.coerceIn(0.15, 0.85),
            meanExcursionAtr = meanExc,
            targetReachBaseRate = reachRate.coerceIn(0.15, 0.85)
        )
    }

    /**
     * Calibrated Barrier / Target Reach Probability using drift-adjusted random walk barrier approximation
     * blended with historical pattern reach rates and liquidity confluence strength.
     */
    fun calibrateBarrierProbabilities(
        targetDistancePoints: Double,
        stopDistancePoints: Double,
        directionalEdgeProb: Double, // P(move favors direction), 0.2..0.8
        atr: Double,
        spreadAndSlippageCost: Double,
        historicalBaseRate: Double,
        historicalSamples: Int,
        poolStrength: Int // 1..3
    ): BarrierProbResult {
        val effRisk = (stopDistancePoints + spreadAndSlippageCost).coerceAtLeast(atr * 0.25)
        val effReward = (targetDistancePoints + spreadAndSlippageCost * 0.5).coerceAtLeast(atr * 0.25)
        val rrRatio = effReward / effRisk

        // Random-walk barrier probability = effRisk / (effRisk + effReward), adjusted conservatively by directional edge
        val fairOdds = effRisk / (effRisk + effReward)
        val edgeShift = ((directionalEdgeProb - 0.5) * 1.15).coerceIn(-0.28, 0.28)
        val logitFair = kotlin.math.ln((fairOdds.coerceIn(0.04, 0.96)) / (1.0 - fairOdds.coerceIn(0.04, 0.96)))
        val driftProb = 1.0 / (1.0 + exp(-(logitFair + edgeShift * 1.45)))

        // Adjust historical base rate for actual R:R / ATR hurdle so closer targets don't borrow distant reach odds or vice versa
        val rrDecay = exp(-0.22 * max(0.0, rrRatio - 1.5))
        val scaledHistRate = (historicalBaseRate * rrDecay).coerceIn(0.08, 0.78)
        val sampleWeight = (historicalSamples / 25.0).coerceIn(0.0, 0.30)
        val poolAdj = (poolStrength - 2) * 0.025
        val rawTpProb = (1.0 - sampleWeight) * driftProb + sampleWeight * scaledHistRate + poolAdj
        val tpProb = rawTpProb.coerceIn(0.05, 0.80)
        val slBeforeTp = (1.0 - tpProb).coerceIn(0.20, 0.95)
        return BarrierProbResult(tpReachProb = tpProb, slBeforeTpProb = slBeforeTp)
    }

    data class BarrierProbResult(
        val tpReachProb: Double,
        val slBeforeTpProb: Double
    )

    private fun cosineSimilarity(a: DoubleArray, b: DoubleArray): Double {
        var dot = 0.0
        var magA = 0.0
        var magB = 0.0
        for (i in a.indices) {
            dot += a[i] * b[i]
            magA += a[i] * a[i]
            magB += b[i] * b[i]
        }
        val denom = sqrt(magA) * sqrt(magB)
        return if (denom > 1e-9) (dot / denom).coerceIn(-1.0, 1.0) else 0.0
    }

    private fun euclideanDistance(a: DoubleArray, b: DoubleArray): Double {
        var sum = 0.0
        for (i in a.indices) {
            val d = a[i] - b[i]
            sum += d * d
        }
        return sqrt(sum)
    }
}
