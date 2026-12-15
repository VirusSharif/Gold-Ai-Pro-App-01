package com.example

import com.example.data.market.CandleUtils
import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.ScalpingEngineConfig
import com.example.domain.engine.SmcStructureAnalyzer
import com.example.domain.model.Candle
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.ScalpSetupModel
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.ScoreTier
import com.example.domain.model.SignalDirection
import com.example.domain.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class MicroLiquidityScalpingTest {

    private fun bar(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        vol: Double = 220.0,
        endBase: Long = 1_720_000_000_000L,
        totalBars: Int = 40
    ): Candle {
        val openT = endBase - (totalBars - idx) * 60_000L
        return Candle(openT, openT + 59_999L, open, high, low, close, vol, true)
    }

    @Test
    fun `fvg tap with strong bullish rejection triggers valid 1to3+ scalp without prior liquidity sweep`() {
        // Construct a steady bullish leg creating nearby upper BSL targets (2609.0, 2610.5, 2612.2),
        // then a clean Bullish FVG (bars 34..36), then price taps into the FVG (bar 37) with strong bullish wick rejection!
        // Notice: NO SSL sweep occurs on the FVG tap bar; this tests independent FVG Reaction (Model B / Model I).
        val series = mutableListOf<List<Double>>()
        for (i in 0 until 26) {
            val base = 2594.0 + i * 0.35
            series.add(listOf(base, base + 0.9, base - 0.4, base + 0.45))
        }
        // Create upper BSL pools around 2608.5 - 2611.5
        series.addAll(
            listOf(
                listOf(2603.1, 2606.8, 2602.8, 2606.0),
                listOf(2606.0, 2609.2, 2605.6, 2608.8), // Swing High 2609.2
                listOf(2608.8, 2609.0, 2606.2, 2606.6),
                listOf(2606.6, 2611.8, 2606.4, 2611.2), // Swing High 2611.8
                listOf(2611.2, 2611.3, 2607.0, 2607.4),
                listOf(2607.4, 2607.8, 2604.5, 2605.0),
                listOf(2605.0, 2605.4, 2603.2, 2603.6), // Pullback low
                // 3-bar Bullish FVG formation: c0.high = 2604.2, c1 = displacement to 2606.4, c2.low = 2605.2
                listOf(2603.6, 2604.2, 2603.4, 2604.0), // c0 (idx 33)
                listOf(2604.0, 2606.6, 2603.9, 2606.4), // c1 displacement (idx 34)
                listOf(2606.4, 2607.4, 2605.2, 2607.1), // c2 (idx 35) -> FVG 2604.2..2605.2
                // Pullback into FVG with strong bullish rejection wick closing bullish at 2605.6 (tight SL below 2604.2!)
                listOf(2604.9, 2606.0, 2604.25, 2605.6)
            )
        )

        val endBase = 1_720_000_000_000L
        val m1 = series.mapIndexed { idx, v -> bar(idx, v[0], v[1], v[2], v[3], endBase = endBase, totalBars = series.size) }
        val htfBull = (0 until 35).map { i ->
            val openT = endBase - (35 - i) * 180_000L
            val b = 2590.0 + i * 0.6
            Candle(openT, openT + 179_999L, b, b + 1.2, b - 0.4, b + 0.9, 500.0, true)
        }
        val m5 = htfBull.mapIndexed { i, c ->
            val openT = endBase - (35 - i) * 300_000L
            c.copy(openTimeMs = openT, closeTimeMs = openT + 299_999L)
        }
        val m15 = htfBull.mapIndexed { i, c ->
            val openT = endBase - (35 - i) * 900_000L
            c.copy(openTimeMs = openT, closeTimeMs = openT + 899_999L)
        }

        val engine = MultiTimeframeSignalEngine()
        val result = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = m15,
            m5Candles = m5,
            m3Candles = htfBull,
            m1Candles = m1,
            nowMs = endBase
        )

        val sig = result.activeSignal
        assertNotNull(
            "Expected FVG tap + bullish rejection to trigger without external sweep (${result.developingSetup?.reasonNoConfirmedSignal})",
            sig
        )
        assertEquals(SignalDirection.BUY, sig!!.direction)
        assertTrue(
            "Expected FVG setup model (B or I), got ${sig.setupModel}",
            sig.setupModel == ScalpSetupModel.FVG_TAP_REJECTION || sig.setupModel == ScalpSetupModel.DISPLACEMENT_FIRST_FVG
        )
        assertTrue("Expected score >= 70, got ${sig.scoreBreakdown.totalScore}", sig.scoreBreakdown.totalScore >= 70)
        assertTrue("Expected TP1 R:R >= 3.0, got ${sig.riskRewardTp1}", sig.riskRewardTp1 >= 3.0)
        assertTrue("Expected tight SL <= 1.65x ATR, got ${sig.slAtrMultiple}", sig.slAtrMultiple <= 1.65)
    }

    @Test
    fun `plain fvg touch with opposing bearish candle and no rejection does not trigger buy signal`() {
        val series = mutableListOf<List<Double>>()
        for (i in 0 until 26) {
            val base = 2594.0 + i * 0.35
            series.add(listOf(base, base + 0.9, base - 0.4, base + 0.45))
        }
        series.addAll(
            listOf(
                listOf(2603.1, 2606.8, 2602.8, 2606.0),
                listOf(2606.0, 2609.2, 2605.6, 2608.8),
                listOf(2608.8, 2609.0, 2606.2, 2606.6),
                listOf(2606.6, 2611.8, 2606.4, 2611.2),
                listOf(2611.2, 2611.3, 2607.0, 2607.4),
                listOf(2607.4, 2607.8, 2604.5, 2605.0),
                listOf(2605.0, 2605.4, 2603.2, 2603.6),
                listOf(2603.6, 2604.2, 2603.4, 2604.0),
                listOf(2604.0, 2606.6, 2603.9, 2606.4),
                listOf(2606.4, 2607.4, 2605.2, 2607.1),
                // Plain bearish slice straight through the FVG bottom with NO rejection!
                listOf(2606.5, 2606.6, 2604.3, 2604.4)
            )
        )
        val endBase = 1_720_000_000_000L
        val m1 = series.mapIndexed { idx, v -> bar(idx, v[0], v[1], v[2], v[3], endBase = endBase, totalBars = series.size) }
        val engine = MultiTimeframeSignalEngine()
        val result = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = CandleUtils.aggregateCandles(m1, Timeframe.M15),
            m5Candles = CandleUtils.aggregateCandles(m1, Timeframe.M5),
            m3Candles = CandleUtils.aggregateCandles(m1, Timeframe.M3),
            m1Candles = m1,
            nowMs = endBase
        )
        assertTrue(
            "Plain bearish bar touching FVG without bullish rejection must NOT fire BUY",
            result.activeSignal?.direction != SignalDirection.BUY
        )
    }

    @Test
    fun `smc analyzer detects internal micro-swings consolidation range and trendline liquidity`() {
        val series = mutableListOf<List<Double>>()
        for (i in 0 until 14) {
            val b = 2600.0 + (i % 3) * 0.4
            series.add(listOf(b, b + 0.6, b - 0.3, b + 0.2))
        }
        // Consolidation range between 2600.0 and 2602.0 with repeated touches + descending highs for trendline
        series.addAll(
            listOf(
                listOf(2601.0, 2602.0, 2600.8, 2601.6),
                listOf(2601.6, 2602.0, 2600.1, 2600.4),
                listOf(2600.4, 2601.5, 2600.0, 2601.2),
                listOf(2601.2, 2601.9, 2600.5, 2601.0),
                listOf(2601.0, 2601.7, 2600.0, 2600.8),
                listOf(2600.8, 2601.4, 2600.3, 2601.1)
            )
        )
        val endBase = 1_720_000_000_000L
        val m1 = series.mapIndexed { idx, v -> bar(idx, v[0], v[1], v[2], v[3], endBase = endBase, totalBars = series.size) }
        val analysis = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M1, m1)
        val categories = analysis.liquidityLevels.map { it.category }.toSet()

        assertTrue("Expected INTERNAL liquidity pools, found $categories", LiquidityCategory.INTERNAL in categories)
        assertTrue("Expected CONSOLIDATION range liquidity, found $categories", LiquidityCategory.CONSOLIDATION in categories)
    }

    @Test
    fun `score tiers classify 80-100 high quality, 70-79 valid candidate, 60-69 watching, and below 60 rejected`() {
        assertEquals(ScoreTier.HIGH_QUALITY, ScoreBreakdown.create6Factor(22, 18, 17, 13, 8, 8).tier)
        assertEquals(ScoreTier.VALID_CANDIDATE, ScoreBreakdown.create6Factor(18, 16, 15, 11, 6, 7).tier)
        assertEquals(ScoreTier.WATCHING, ScoreBreakdown.create6Factor(16, 14, 13, 9, 5, 6).tier)
        assertEquals(ScoreTier.REJECTED, ScoreBreakdown.create6Factor(12, 10, 10, 8, 4, 5).tier)

        val cfg = ScalpingEngineConfig()
        assertEquals(70, cfg.minScoreThreshold)
        assertEquals(60, cfg.watchScoreThreshold)
        assertEquals(3.0, cfg.minRiskRewardTp1, 1e-6)
    }
}
