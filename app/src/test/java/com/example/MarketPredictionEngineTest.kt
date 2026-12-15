package com.example

import com.example.data.market.CandleUtils
import com.example.domain.engine.ForecastStateManager
import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.ScalpingBacktester
import com.example.domain.model.Candle
import com.example.domain.model.ConfidenceLevel
import com.example.domain.model.ForecastRecordStatus
import com.example.domain.model.LiquiditySide
import com.example.domain.model.MarketBias
import com.example.domain.model.PredictedBehaviorType
import com.example.domain.model.StructureBreakType
import com.example.domain.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

class MarketPredictionEngineTest {

    private fun buildCandle(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        vol: Double = 200.0,
        intervalMs: Long = 60_000L,
        baseTimeMs: Long = 1_710_000_000_000L
    ): Candle {
        val openTime = baseTimeMs + idx * intervalMs
        return Candle(
            openTimeMs = openTime,
            closeTimeMs = openTime + intervalMs - 1L,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = vol,
            isClosed = true
        )
    }

    private fun generateMultiRegimeXauM1(totalBars: Int = 1800, seed: Long = 909L): List<Candle> {
        val rng = Random(seed)
        val candles = ArrayList<Candle>(totalBars)
        val startMs = 1_715_000_000_000L
        var price = 2625.0
        var macroTrend = 1.0
        var barsInLeg = 0
        var legTargetBars = 14
        var rangeAnchor = 2625.0

        for (i in 0 until totalBars) {
            val halfIdx = i % (totalBars / 2)
            val halfLen = totalBars / 2
            val regime = when {
                halfIdx < halfLen / 3 -> 1          // Ranging / Accumulation
                halfIdx < (halfLen * 2) / 3 -> 2    // Trending with liquidity sweeps
                else -> 3                           // High-volatility expansion
            }
            val stepVol = 1.45 * when (regime) {
                1 -> 0.80
                2 -> 1.05
                else -> 1.42
            }
            val open = price
            val cyclePos = i % 28
            val close: Double
            val high: Double
            val low: Double

            if (cyclePos == 18) {
                val trueSweep = rng.nextDouble() < 0.65
                val sweepDir = -macroTrend
                val extremeDelta = sweepDir * stepVol * (0.95 + rng.nextDouble() * 0.45)
                if (trueSweep) {
                    close = open + macroTrend * stepVol * (0.35 + rng.nextDouble() * 0.35)
                    high = if (sweepDir > 0) max(open, close) + abs(extremeDelta) else max(open, close) + stepVol * 0.15
                    low = if (sweepDir < 0) min(open, close) - abs(extremeDelta) else min(open, close) - stepVol * 0.15
                } else {
                    close = open + sweepDir * stepVol * (0.85 + rng.nextDouble() * 0.45)
                    high = max(open, close) + stepVol * 0.2
                    low = min(open, close) - stepVol * 0.2
                }
            } else {
                barsInLeg++
                if (barsInLeg >= legTargetBars && cyclePos !in 19..26) {
                    barsInLeg = 0
                    legTargetBars = 12 + rng.nextInt(14)
                    if (regime == 1) {
                        macroTrend = if (price > rangeAnchor) -1.0 else 1.0
                    } else if (rng.nextDouble() < (if (regime == 3) 0.50 else 0.30)) {
                        macroTrend = -macroTrend
                    }
                }
                val drift = macroTrend * stepVol * (0.22 + rng.nextDouble() * 0.28)
                val noise = (rng.nextDouble() - 0.5) * stepVol * (if (regime == 3) 1.32 else 0.95)
                val reversion = if (regime == 1) (rangeAnchor - price) * 0.08 else 0.0
                close = open + drift + noise + reversion
                high = max(open, close) + stepVol * (0.15 + rng.nextDouble() * 0.40)
                low = min(open, close) - stepVol * (0.15 + rng.nextDouble() * 0.40)
            }

            if (regime == 1 && i % 60 == 0) {
                rangeAnchor = close
            }

            val openT = startMs + i * 60_000L
            candles.add(Candle(openT, openT + 59_999L, open, high, low, close, 200.0 + rng.nextDouble() * 250.0, true))
            price = close
        }
        return candles
    }

    @Test
    fun `insufficient candle history returns INSUFFICIENT_EVIDENCE without fabricated targets`() {
        val fewBars = (0 until 12).map { i ->
            buildCandle(i, 2600.0 + i * 0.2, 2601.0 + i * 0.2, 2599.5 + i * 0.2, 2600.5 + i * 0.2)
        }
        val engine = MultiTimeframeSignalEngine()
        val result = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = fewBars,
            m5Candles = fewBars,
            m3Candles = fewBars,
            m1Candles = fewBars
        )
        val forecast = result.marketForecast
        assertNotNull("MarketForecast should always be present even during warmup", forecast)
        assertEquals(ConfidenceLevel.INSUFFICIENT_EVIDENCE, forecast!!.confidenceLevel)
        assertNull("Must not fabricate liquidity targets with insufficient history", forecast.target1)
        assertEquals(0.0, forecast.expectedMovePoints, 1e-6)
    }

    @Test
    fun `ssl sweep with bullish rejection predicts BULLISH direction with real targets and probabilities`() {
        val m1 = mutableListOf<Candle>()
        // Build 60 baseline bars + clean BSL above + SSL at 2600 + SSL sweep + bullish MSS displacement
        for (i in 0 until 35) {
            val base = 2596.0 + (i % 5) * 1.1
            m1.add(buildCandle(i, base, base + 1.2, base - 0.6, base + 0.5, vol = 220.0))
        }
        // Seed explicit BSL highs at 2608.5 and 2612.0, and SSL at 2600.0
        m1.add(buildCandle(35, 2601.0, 2608.5, 2600.8, 2607.0, vol = 280.0))
        m1.add(buildCandle(36, 2607.0, 2612.0, 2606.2, 2610.5, vol = 310.0))
        m1.add(buildCandle(37, 2610.5, 2610.8, 2603.5, 2604.0, vol = 250.0))
        m1.add(buildCandle(38, 2604.0, 2604.5, 2600.0, 2601.2, vol = 260.0)) // SSL low = 2600.0
        m1.add(buildCandle(39, 2601.2, 2604.2, 2600.9, 2603.8, vol = 240.0)) // LH = 2604.2
        m1.add(buildCandle(40, 2603.8, 2604.0, 2600.5, 2601.0, vol = 230.0))
        // Sweep below 2600.0 to 2598.4 and reject closing back above at 2601.8
        m1.add(buildCandle(41, 2601.0, 2602.2, 2598.4, 2601.8, vol = 450.0))
        // Strong bullish displacement breaking above 2604.2
        m1.add(buildCandle(42, 2601.8, 2605.4, 2601.6, 2605.1, vol = 520.0))
        m1.add(buildCandle(43, 2605.1, 2606.2, 2603.8, 2605.8, vol = 340.0))

        val engine = MultiTimeframeSignalEngine(minRiskRewardTp1 = 1.2)
        val res = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = CandleUtils.aggregateCandles(m1, Timeframe.M15) + m1.takeLast(20),
            m5Candles = CandleUtils.aggregateCandles(m1, Timeframe.M5) + m1.takeLast(25),
            m3Candles = CandleUtils.aggregateCandles(m1, Timeframe.M3) + m1.takeLast(30),
            m1Candles = m1
        )

        val fc = res.marketForecast
        assertNotNull(fc)
        assertEquals(MarketBias.BULLISH, fc!!.predictedDirection)
        assertTrue(
            "Expected bullish prob > bearish prob, got bull=${fc.bullishContinuationProb}, bear=${fc.bearishContinuationProb}",
            fc.bullishContinuationProb > fc.bearishContinuationProb
        )
        assertTrue("Expected non-zero expected move distance", fc.expectedMovePoints > 0.0)
        assertTrue("Expected move range min <= expected <= max", fc.expectedMoveMinPoints <= fc.expectedMovePoints + 1e-6 && fc.expectedMovePoints <= fc.expectedMoveMaxPoints + 1e-6)
        assertNotNull("Most probable liquidity target must exist", fc.mostProbableTarget)
        assertTrue("TP1 prob must be bounded realistically (0..1)", fc.tp1Prob in 0.05..0.85)
        assertTrue("Monotonic probabilities TP1 >= TP2 >= TP3", fc.tp1Prob >= fc.tp2Prob - 1e-6 && fc.tp2Prob >= fc.tp3Prob - 1e-6)
        assertNotNull("Expected potential reversal zone above targets", fc.reversalZone)
        assertTrue("Explanation should cite real analysis", fc.detailedExplanation.contains("XAUUSD"))
    }

    @Test
    fun `ssl breakdown with bearish acceptance below level does not blindly predict bullish reversal`() {
        val m1 = mutableListOf<Candle>()
        for (i in 0 until 32) {
            val base = 2610.0 + (i % 4) * 0.4
            m1.add(buildCandle(i, base, base + 0.9, base - 0.7, base + 0.2, vol = 200.0))
        }
        // SSL formed at 2607.0
        m1.add(buildCandle(32, 2609.0, 2609.5, 2607.0, 2608.0, vol = 220.0))
        m1.add(buildCandle(33, 2608.0, 2610.2, 2607.8, 2609.5, vol = 210.0))
        // Bearish breakdown: breaks 2607.0 AND closes multiple consecutive bars below 2607.0 with bearish momentum
        m1.add(buildCandle(34, 2609.5, 2609.7, 2605.0, 2605.3, vol = 480.0))
        m1.add(buildCandle(35, 2605.3, 2605.8, 2602.8, 2603.1, vol = 460.0))
        m1.add(buildCandle(36, 2603.1, 2603.6, 2600.5, 2600.9, vol = 440.0))
        // Lower SSL targets seeded earlier in history won't even be needed if we seed prior low at 2596
        val seeded = listOf(buildCandle(0, 2597.0, 2602.0, 2594.0, 2601.0)) + m1.drop(1)

        val engine = MultiTimeframeSignalEngine()
        val res = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = seeded,
            m5Candles = seeded,
            m3Candles = seeded,
            m1Candles = seeded
        )
        val fc = res.marketForecast!!
        assertEquals("Strong breakdown with bearish acceptance must predict BEARISH continuation, not blind sweep reversal", MarketBias.BEARISH, fc.predictedDirection)
        assertTrue(fc.bearishContinuationProb > fc.bullishContinuationProb)
        assertTrue(fc.predictedBehavior != PredictedBehaviorType.SWEEP_SSL_MOVE_UP)
    }

    @Test
    fun `forecast state manager avoids flickering and archives immutable revisions on genuine breaks`() {
        val manager = ForecastStateManager()
        val engine = MultiTimeframeSignalEngine()
        val m1 = generateMultiRegimeXauM1(totalBars = 240, seed = 42L)
        val res1 = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = CandleUtils.aggregateCandles(m1, Timeframe.M15),
            m5Candles = CandleUtils.aggregateCandles(m1, Timeframe.M5),
            m3Candles = CandleUtils.aggregateCandles(m1, Timeframe.M3),
            m1Candles = m1,
            nowMs = 1_715_014_400_000L
        )
        val baseFc = res1.marketForecast!!

        val rec1 = manager.reconcile("XAUUSD", baseFc, m1.last(), nowMs = 1_715_014_400_000L)
        assertEquals(1, rec1.activeForecast.revisionNumber)
        assertEquals(1, rec1.history.size)

        // 1. Minor noise tick / 15s update without sweep, break, regime shift, or material prob shift -> MUST NOT flicker
        val minorNoiseCandidate = baseFc.copy(
            id = "FCST_NOISE",
            createdAtMs = 1_715_014_415_000L,
            currentPrice = baseFc.currentPrice + 0.15,
            bullishContinuationProb = (baseFc.bullishContinuationProb + 0.02).coerceAtMost(0.86),
            bearishContinuationProb = (baseFc.bearishContinuationProb - 0.02).coerceAtLeast(0.14)
        )
        val recNoise = manager.reconcile("XAUUSD", minorNoiseCandidate, m1.last(), nowMs = 1_715_014_415_000L)
        assertEquals("Minor noise must preserve Rev #1 without creating new revision", 1, recNoise.activeForecast.revisionNumber)
        assertEquals(baseFc.id, recNoise.activeForecast.id)
        assertEquals(1, recNoise.history.size)

        // 2. Genuine new structure break / sweep arrives -> creates Rev #2 while archiving Rev #1 immutably
        val structuralTriggerCandidate = baseFc.copy(
            id = "FCST_REV2",
            createdAtMs = 1_715_014_520_000L,
            currentPrice = baseFc.currentPrice + 2.5,
            evidenceSnapshot = baseFc.evidenceSnapshot.copy(
                lastSweepTimeMs = 1_715_014_500_000L,
                lastSweepSide = LiquiditySide.BUY_SIDE,
                lastBreakTimeMs = 1_715_014_510_000L,
                lastBreakType = StructureBreakType.BEARISH_MSS
            ),
            predictedDirection = MarketBias.BEARISH
        )
        val rec2 = manager.reconcile("XAUUSD", structuralTriggerCandidate, null, nowMs = 1_715_014_520_000L)
        assertEquals(2, rec2.activeForecast.revisionNumber)
        assertEquals(baseFc.id, rec2.activeForecast.previousForecastId)
        assertEquals(2, rec2.history.size)

        val archivedRev1 = rec2.history.last()
        assertEquals(baseFc.id, archivedRev1.id)
        assertEquals(ForecastRecordStatus.REVISED, archivedRev1.status)
        assertEquals(baseFc.predictedDirection, archivedRev1.predictedDirection)
        assertEquals(baseFc.target1, archivedRev1.target1)
    }

    @Test
    fun `walk-forward forecast validation measures out-of-sample XAUUSD accuracy across timeframes and regimes`() {
        val xauData = generateMultiRegimeXauM1(totalBars = 1800, seed = 888L)
        val backtester = ScalpingBacktester(warmupBars1m = 180)
        val report = backtester.validateForecastsWalkForward(
            symbol = "XAUUSD",
            allM1Candles = xauData,
            trainFraction = 0.50,
            timeframes = listOf(Timeframe.M1, Timeframe.M3, Timeframe.M5, Timeframe.M15)
        )

        val oos = report.outOfSample
        println(
            String.format(
                Locale.US,
                "[FORECAST OOS XAUUSD] n=%d dirAcc=%.1f%% TP1=%.1f%% TP2=%.1f%% TP3=%.1f%% SL<TP=%.1f%% predTP1=%.1f%% empTP1=%.1f%% brier=%.3f err=%.2f distErr=%.2f avgTime=%.1fm",
                oos.forecastsEvaluated, oos.directionalAccuracyPercent, oos.tp1HitRatePercent,
                oos.tp2HitRatePercent, oos.tp3HitRatePercent, oos.slBeforeTpRatePercent,
                oos.predictedTp1ProbAvgPercent, oos.empiricalTp1HitRatePercent,
                oos.brierCalibrationError, oos.meanForecastErrorPoints,
                oos.meanTargetDistanceErrorPoints, oos.avgTimeToTargetMinutes
            )
        )
        oos.timeframeBreakdowns.forEach { tf ->
            println(
                String.format(
                    Locale.US,
                    "  [TF %s] n=%d dir=%.1f%% TP1=%.1f%% SL=%.1f%% distErr=%.2f avgT=%.1fm",
                    tf.timeframe.label, tf.forecastsEvaluated, tf.directionalAccuracyPercent,
                    tf.tp1HitRatePercent, tf.slBeforeTpRatePercent, tf.meanTargetDistanceErrorPoints,
                    tf.avgTimeToTargetMinutes
                )
            )
        }
        oos.regimeBreakdowns.forEach { rg ->
            println(
                String.format(
                    Locale.US,
                    "  [REGIME %s] n=%d dir=%.1f%% TP1=%.1f%% SL=%.1f%% err=%.2f",
                    rg.regime.label, rg.forecastsEvaluated, rg.directionalAccuracyPercent,
                    rg.tp1HitRatePercent, rg.slBeforeTpRatePercent, rg.meanForecastErrorPoints
                )
            )
        }

        assertTrue("Expected out-of-sample forecasts across timeframes, got ${oos.forecastsEvaluated}", oos.forecastsEvaluated >= 20)
        assertTrue("Expected multiple timeframes evaluated in OOS breakdown", oos.timeframeBreakdowns.size >= 2)
        assertTrue("Expected multiple regimes evaluated in OOS breakdown", oos.regimeBreakdowns.size >= 2)
        assertTrue("Brier calibration error should be finite and reasonable (<0.45), got ${oos.brierCalibrationError}", oos.brierCalibrationError in 0.0..0.45)
        assertTrue("Directional accuracy must be measured truthfully (0..100%)", oos.directionalAccuracyPercent in 0.0..100.0)
    }
}
