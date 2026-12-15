package com.example

import com.example.data.market.CandleUtils
import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.SignalStateManager
import com.example.domain.engine.SmcStructureAnalyzer
import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketBias
import com.example.domain.model.ReportPeriod
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeOutcome
import com.example.domain.model.TradeSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class SmcSignalEngineTest {

    private fun buildCandle(
        idx: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        vol: Double = 100.0,
        intervalMs: Long = 60_000L
    ): Candle {
        val openTime = 1_700_000_000_000L + idx * intervalMs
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

    @Test
    fun `candle deduplication and 1m to 3m aggregation work deterministically`() {
        val c0 = buildCandle(0, 2600.0, 2602.0, 2599.0, 2601.0)
        val c1 = buildCandle(1, 2601.0, 2604.0, 2600.5, 2603.0)
        val c2 = buildCandle(2, 2603.0, 2605.0, 2602.0, 2604.5)
        val dup = buildCandle(1, 2601.0, 2604.5, 2600.5, 2603.5)

        val merged = CandleUtils.mergeAndDeduplicate(listOf(c0, c1, c2), listOf(dup))
        assertEquals(3, merged.size)
        assertEquals(2603.5, merged[1].close, 1e-6)

        // Align timestamps to 3-min boundary (1700000100000 % 180000 == 0)
        val base = 1_700_000_100_000L
        val aligned = listOf(
            Candle(base, base + 59_999L, 100.0, 102.0, 99.0, 101.0, 10.0, true),
            Candle(base + 60_000L, base + 119_999L, 101.0, 105.0, 100.0, 104.0, 20.0, true),
            Candle(base + 120_000L, base + 179_999L, 104.0, 106.0, 103.0, 105.0, 15.0, true)
        )
        val agg = CandleUtils.aggregateCandles(aligned, Timeframe.M3)
        assertEquals(1, agg.size)
        assertEquals(100.0, agg[0].open, 1e-6)
        assertEquals(106.0, agg[0].high, 1e-6)
        assertEquals(99.0, agg[0].low, 1e-6)
        assertEquals(105.0, agg[0].close, 1e-6)
        assertEquals(45.0, agg[0].volume, 1e-6)
    }

    @Test
    fun `smc analyzer detects sell-side liquidity sweep and bullish structure shift`() {
        // Construct clean price action: swing high at 2620, swing low (SSL) at 2600,
        // lower high at 2612, sweep below 2600 to 2595 with strong rejection close at 2603,
        // then bullish displacement closing above 2612 (CHoCH/MSS).
        val prices = listOf(
            listOf(2610.0, 2612.0, 2608.0, 2611.0),
            listOf(2611.0, 2615.0, 2610.0, 2614.0),
            listOf(2614.0, 2618.0, 2613.0, 2617.0),
            listOf(2617.0, 2620.0, 2616.0, 2618.0), // Swing High ~2620
            listOf(2618.0, 2619.0, 2613.0, 2614.0),
            listOf(2614.0, 2615.0, 2609.0, 2610.0),
            listOf(2610.0, 2611.0, 2604.0, 2605.0),
            listOf(2605.0, 2606.0, 2600.0, 2602.0), // Swing Low (SSL) = 2600
            listOf(2602.0, 2607.0, 2601.5, 2606.0),
            listOf(2606.0, 2610.0, 2605.0, 2609.0),
            listOf(2609.0, 2612.0, 2608.0, 2611.0), // Lower High = 2612
            listOf(2611.0, 2611.5, 2607.0, 2608.0),
            listOf(2608.0, 2609.0, 2604.0, 2605.0),
            listOf(2605.0, 2606.0, 2602.0, 2603.0),
            listOf(2603.0, 2604.0, 2601.0, 2602.0),
            // Sweep candle: wicks below 2600 to 2595, closes back above 2600 at 2603
            listOf(2602.0, 2604.0, 2595.0, 2603.0),
            // Bullish displacement & FVG + CHoCH above 2612
            listOf(2603.0, 2610.0, 2602.5, 2609.5),
            listOf(2609.5, 2617.0, 2609.0, 2616.5),
            listOf(2616.5, 2619.0, 2614.0, 2618.0)
        )
        val candles = prices.mapIndexed { idx, ohlc ->
            buildCandle(idx, ohlc[0], ohlc[1], ohlc[2], ohlc[3], vol = 250.0)
        }

        val analysis = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M1, candles)
        assertTrue("Expected at least one SSL/swing liquidity pool", analysis.liquidityLevels.isNotEmpty())
        assertTrue("Expected sell-side liquidity sweep detection", analysis.recentSweeps.isNotEmpty())
        assertTrue("Expected bullish structure break", analysis.structureBreaks.isNotEmpty())
        assertEquals(MarketBias.BULLISH, analysis.bias)
    }

    @Test
    fun `signal engine refuses to force signal without sweep or structural confirmation`() {
        // Flat sideways range with no sweeps or breaks
        val flatCandles = (0 until 40).map { idx ->
            val p = 100.0 + (idx % 2) * 0.1
            buildCandle(idx, p, p + 0.15, p - 0.15, p + 0.05)
        }
        val engine = MultiTimeframeSignalEngine()
        val result = engine.evaluate(
            symbol = "BTCUSDT",
            m15Candles = flatCandles,
            m5Candles = flatCandles,
            m3Candles = flatCandles,
            m1Candles = flatCandles
        )
        assertNull("Should not force a trade when no sweep/structure exists", result.activeSignal)
        assertNotNull("Should provide developing setup guidance instead", result.developingSetup)
    }

    @Test
    fun `signal state manager prevents repainting and locks active signal levels`() {
        val manager = SignalStateManager()
        val sigBuy = TradeSignal(
            id = "SIG_1",
            setupSignature = "BTC_BUY_1",
            symbol = "BTCUSDT",
            direction = SignalDirection.BUY,
            classification = SignalClassification.CONFIRMED_BUY,
            executionType = EntryExecutionType.MARKET_ENTRY,
            setupType = "SSL Sweep + BULLISH MSS",
            entryPrice = 50000.0,
            stopLoss = 49800.0,
            tp1 = 50300.0,
            tp2 = 50600.0,
            tp3 = 50900.0,
            riskRewardTp1 = 1.5,
            riskRewardTp2 = 3.0,
            riskRewardTp3 = 4.5,
            analysisTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BULLISH,
            mtfBias5m = MarketBias.BULLISH,
            ltfBias3m = MarketBias.BULLISH,
            liquiditySweepLevel = 49850.0,
            liquiditySweepLabel = "SSL @ 49850",
            marketStructureConfirmation = "BULLISH MSS",
            fvgOrObInfo = "Bullish FVG",
            emaConfirmation = "EMA 9>20",
            rsiConfirmation = "RSI 48",
            fibConfluenceInfo = "0.618 OTE",
            validityConditions = "Confirmed",
            invalidationConditions = "Close < 49800",
            scoreBreakdown = ScoreBreakdown(30, 20, 15, 10, 10, 5, 3, 5),
            status = SignalStatus.ACTIVE,
            createdAtMs = 1_000_000L,
            anchorTimeMs = 999_000L
        )
        val firstRes = SignalEngineResult(sigBuy, null, null, null, null, null, 1_000_000L)
        val lockedRes = manager.reconcile("BTCUSDT", firstRes, buildCandle(1, 50010.0, 50050.0, 49990.0, 50040.0))
        assertEquals("SIG_1", lockedRes.activeSignal?.id)

        // Attempt to overwrite with opposite SELL signal while BUY is still ACTIVE
        val oppositeSell = sigBuy.copy(
            id = "SIG_2",
            setupSignature = "BTC_SELL_2",
            direction = SignalDirection.SELL,
            classification = SignalClassification.CONFIRMED_SELL,
            entryPrice = 50030.0,
            stopLoss = 50200.0,
            tp1 = 49700.0
        )
        val secondRes = SignalEngineResult(oppositeSell, null, null, null, null, null, 1_060_000L)
        val reconciled = manager.reconcile("BTCUSDT", secondRes, buildCandle(2, 50040.0, 50080.0, 50010.0, 50030.0))
        assertEquals("Active BUY must remain locked against intra-setup opposite signal", SignalDirection.BUY, reconciled.activeSignal?.direction)
        assertEquals(50000.0, reconciled.activeSignal?.entryPrice ?: 0.0, 1e-6)

        // Price hits TP1 on 1M execution candle -> status transitions to TP1_HIT cleanly
        val tp1Candle = buildCandle(3, 50030.0, 50320.0, 50020.0, 50310.0)
        val afterTp1 = manager.processExecutionCandle("BTCUSDT", tp1Candle, Timeframe.M1)
        assertEquals(SignalStatus.TP1_HIT, afterTp1?.status)
        assertTrue(afterTp1?.tp1Hit == true)
    }

    @Test
    fun `journal analytics separates generated signals from executed trades`() {
        val baseSignalSnapshotOnly = JournalEntry(
            id = "J1", signalId = "S1", symbol = "XAUUSD", direction = SignalDirection.BUY,
            wasExecuted = false, plannedEntry = 2600.0, actualEntry = null, stopLoss = 2595.0,
            tp1 = 2610.0, tp2 = 2615.0, tp3 = 2620.0, actualExitPrice = 2610.0,
            outcome = TradeOutcome.TP1_HIT, riskRewardPlanned = 2.0, realizedRMultiple = 2.0,
            strategy = "SSL Sweep", score = 85, timeframe = "1m",
            analysisSnapshotSummary = "", notes = "", createdAtMs = 1_700_000_000_000L, closedAtMs = 1_700_000_500_000L
        )
        val executedWin = baseSignalSnapshotOnly.copy(
            id = "J2", signalId = "S2", wasExecuted = true, actualEntry = 2600.0,
            actualExitPrice = 2610.0, outcome = TradeOutcome.TP1_HIT, realizedRMultiple = 2.0
        )
        val executedLoss = baseSignalSnapshotOnly.copy(
            id = "J3", signalId = "S3", symbol = "BTCUSDT", wasExecuted = true, actualEntry = 50000.0,
            stopLoss = 49900.0, actualExitPrice = 49900.0, outcome = TradeOutcome.SL_HIT, realizedRMultiple = -1.0
        )

        val stats = JournalAnalyticsCalculator.computeStats(
            listOf(baseSignalSnapshotOnly, executedWin, executedLoss),
            ReportPeriod.ALL
        )

        assertEquals(3, stats.totalSignalsGenerated)
        assertEquals(2, stats.totalExecutedTrades)
        assertEquals(1, stats.winningTrades)
        assertEquals(1, stats.losingTrades)
        assertEquals(50.0, stats.winRatePercent, 1e-6)
        assertEquals(1.0, stats.netRMultiple, 1e-6)
        assertEquals(2.0, stats.profitFactor, 1e-6)
        assertEquals("XAUUSD", stats.bestPerformingSymbol)
        assertEquals("BTCUSDT", stats.worstPerformingSymbol)
    }

    @Test
    fun `multi-timeframe engine generates confirmed buy signal with strict 1m sl and nearby liquidity tps`() {
        // Build 38 realistic 1M XAUUSD candles (1M ATR ~1.6):
        // 1) Uptrend seeding nearby BSL pools (2604.2, 2605.6, 2607.2)
        // 2) Pullback forming SSL at 2600.0
        // 3) 1M sweep below 2600.0 to 2598.9 with strong bullish wick rejection closing at 2600.6
        // 4) Bullish displacement + FVG + MSS above 2601.8 -> pullback entry ~2601.1
        val baseSeries = mutableListOf<List<Double>>()
        // Form Equal Low 1 at 2600.0, rally to BSLs (2607.2, 2605.8, 2604.6), pull back to Equal Low 2 at 2600.0,
        // sweep to 2599.0 with bullish wick rejection, break 2602.4 (MSS), and pull back into 1M FVG at 2601.2.
        for (k in 0 until 15) {
            val base = 2595.0 + k * 0.40
            baseSeries.add(listOf(base, base + 1.0, base - 0.4, base + 0.5))
        }
        val seed = listOf(
            listOf(2601.0, 2602.2, 2600.4, 2601.8),
            listOf(2601.8, 2602.0, 2600.0, 2601.4), // First Equal Low (EQL1) = 2600.0
            listOf(2601.4, 2603.5, 2601.2, 2603.0),
            listOf(2603.0, 2607.2, 2602.8, 2606.4), // Nearby BSL3 ~2607.2
            listOf(2606.4, 2606.6, 2603.8, 2604.2),
            listOf(2604.2, 2605.8, 2603.5, 2605.1), // Nearby BSL2 ~2605.8
            listOf(2605.1, 2605.3, 2602.2, 2602.6),
            listOf(2602.6, 2603.6, 2602.0, 2603.2),
            listOf(2603.2, 2603.5, 2601.8, 2602.5),
            listOf(2602.5, 2605.0, 2602.2, 2604.2), // True 2-bar BSL1 ~2605.0 (~1.35R from 2601.4)
            listOf(2604.2, 2604.4, 2601.4, 2601.8),
            listOf(2601.8, 2602.1, 2600.0, 2600.5), // Second Equal Low (EQL2) = 2600.0
            listOf(2600.5, 2601.6, 2600.2, 2601.3),
            listOf(2601.3, 2602.4, 2601.1, 2602.0), // True 2-bar Swing High (LH) = 2602.4
            listOf(2602.0, 2601.9, 2600.6, 2600.9),
            listOf(2600.9, 2601.2, 2600.2, 2600.4),
            // 1M EQL/SSL sweep candle: sweeps 2600.0 down to 2599.0 (wick rejection), closes 2600.7
            listOf(2600.4, 2600.9, 2599.0, 2600.7),
            // Strong bullish displacement (>=1.5x ATR body) + FVG + MSS closing cleanly above 2602.4
            listOf(2600.7, 2603.6, 2600.6, 2603.4),
            listOf(2603.4, 2603.9, 2602.6, 2603.5),
            // Pullback mitigation into 1M FVG/OB with bullish close (~2601.4)
            listOf(2601.0, 2601.7, 2600.9, 2601.4)
        )
        baseSeries.addAll(seed)

        fun buildBullishHtf(tfMs: Long, count: Int = 40): List<Candle> {
            val endBase = 1_700_050_000_000L
            val startBase = endBase - count * tfMs
            return (0 until count).map { i ->
                val openT = startBase + i * tfMs
                val cycle = i / 8
                val pos = i % 8
                val base = 2576.0 + cycle * 4.0
                val wave = when (pos) {
                    0 -> base + 0.0
                    1 -> base + 1.5
                    2 -> base + 3.0
                    3 -> base + 4.8 // 3-bar Swing High
                    4 -> base + 3.2
                    5 -> base + 2.0
                    6 -> base + 1.2 // 3-bar Swing Low (HL)
                    else -> base + 2.8
                }
                Candle(openT, openT + tfMs - 1L, wave - 0.5, wave + 1.1, wave - 1.1, wave + 0.7, 500.0, true)
            }
        }

        val endBase = 1_700_050_000_000L
        val m1Candles = baseSeries.mapIndexed { i, v ->
            val openT = endBase - (baseSeries.size - i) * 60_000L
            Candle(openT, openT + 59_999L, v[0], v[1], v[2], v[3], 300.0, true)
        }
        val m3Candles = buildBullishHtf(180_000L)
        val m5Candles = buildBullishHtf(300_000L)
        val m15Candles = buildBullishHtf(900_000L)

        val engine = MultiTimeframeSignalEngine(minRiskRewardTp1 = 1.1)
        val result = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = m15Candles,
            m5Candles = m5Candles,
            m3Candles = m3Candles,
            m1Candles = m1Candles
        )
        val sig = result.activeSignal
        assertNotNull(
            "Expected qualified BUY signal (${result.developingSetup?.reasonNoConfirmedSignal}; score=${result.developingSetup?.scoreBreakdown}; m15=${result.m15Analysis?.bias}, m5=${result.m5Analysis?.bias}, m3=${result.m3Analysis?.bias}, m1=${result.m1Analysis?.bias})",
            sig
        )
        assertEquals(SignalDirection.BUY, sig!!.direction)
        assertEquals(Timeframe.M1, sig.executionTimeframe)
        assertTrue(sig.stopLoss < sig.entryPrice)
        assertTrue("SL must stay within strict 0.5-2.0x ATR(14), got ${sig.slAtrMultiple}", sig.slAtrMultiple in 0.5..2.0)
        assertTrue(sig.tp1 > sig.entryPrice)
        assertTrue(sig.tp2 >= sig.tp1)
        assertTrue(sig.tp3 >= sig.tp2)
        assertTrue(sig.riskRewardTp1 >= 1.1)
        assertTrue("Expected score >= 80, got ${sig.scoreBreakdown.totalScore}", sig.scoreBreakdown.totalScore >= 80)
        assertTrue(sig.expectedHoldMaxMinutes in 2..25)
        assertNotNull(result.m1Analysis?.technicals?.ema9)
        assertNotNull(result.m1Analysis?.technicals?.rsi14)
        assertTrue((result.m1Analysis?.liquidityLevels?.size ?: 0) > 0)
    }

    @Test
    fun `btcusdt engine rejects oversized sl exceeding 2x atr or instrument percentage cap`() {
        // Reproduces the oversized BTCUSDT SELL bug scenario:
        // 1M ATR is ~$40 (~0.085%), while a deep spike/sweep pushes structural SL > $500 (> 1.0% / > 10x ATR).
        // Strict engine MUST reject instead of shipping a $526 SL on a 1M scalp.
        val m1 = mutableListOf<Candle>()
        val basePrice = 46900.0
        for (i in 0 until 45) {
            val p = basePrice + ((i % 4) - 1.5) * 15.0
            m1.add(buildCandle(i, p, p + 20.0, p - 20.0, p + 5.0, vol = 150.0))
        }
        // Swing high (BSL) at 46950
        m1.add(buildCandle(45, 46910.0, 46950.0, 46900.0, 46940.0, vol = 220.0))
        m1.add(buildCandle(46, 46940.0, 46945.0, 46880.0, 46890.0, vol = 220.0))
        m1.add(buildCandle(47, 46890.0, 46910.0, 46870.0, 46885.0, vol = 200.0))
        // Oversized sweep candle spiking +520 pts to 47418.44 then crashing to 46891.88
        m1.add(buildCandle(48, 46885.0, 47418.44, 46880.0, 46891.88, vol = 900.0))
        // Bearish break below 46870
        m1.add(buildCandle(49, 46891.88, 46900.0, 46830.0, 46840.0, vol = 400.0))

        val engine = MultiTimeframeSignalEngine()
        val result = engine.evaluate(
            symbol = "BTCUSDT",
            m15Candles = CandleUtils.aggregateCandles(m1, Timeframe.M15),
            m5Candles = CandleUtils.aggregateCandles(m1, Timeframe.M5),
            m3Candles = CandleUtils.aggregateCandles(m1, Timeframe.M3),
            m1Candles = m1
        )
        assertNull("Oversized BTCUSDT 526-pt SL must be rejected on 1M scalp", result.activeSignal)
        assertNotNull(result.developingSetup)
    }

    @Test
    fun `score below 80 rejects setup even when structure and sweep exist`() {
        val baseSeries = mutableListOf<List<Double>>()
        for (k in 0 until 15) {
            val base = 2595.0 + k * 0.40
            baseSeries.add(listOf(base, base + 1.0, base - 0.4, base + 0.5))
        }
        val seed = listOf(
            listOf(2601.0, 2602.2, 2600.4, 2601.8),
            listOf(2601.8, 2602.0, 2600.0, 2601.4),
            listOf(2601.4, 2603.5, 2601.2, 2603.0),
            listOf(2603.0, 2607.2, 2602.8, 2606.4),
            listOf(2606.4, 2606.6, 2603.8, 2604.2),
            listOf(2604.2, 2605.8, 2603.5, 2605.1),
            listOf(2605.1, 2605.3, 2602.2, 2602.6),
            listOf(2602.6, 2603.6, 2602.0, 2603.2),
            listOf(2603.2, 2603.5, 2601.8, 2602.5),
            listOf(2602.5, 2605.0, 2602.2, 2604.2),
            listOf(2604.2, 2604.4, 2601.4, 2601.8),
            listOf(2601.8, 2602.1, 2600.0, 2600.5),
            listOf(2600.5, 2601.6, 2600.2, 2601.3),
            listOf(2601.3, 2602.4, 2601.1, 2602.0),
            listOf(2602.0, 2601.9, 2600.6, 2600.9),
            listOf(2600.9, 2601.2, 2600.2, 2600.4),
            listOf(2600.4, 2600.9, 2599.0, 2600.7),
            listOf(2600.7, 2603.6, 2600.6, 2603.4),
            listOf(2603.4, 2603.9, 2602.6, 2603.5),
            listOf(2601.0, 2601.7, 2600.9, 2601.4)
        )
        baseSeries.addAll(seed)
        val endBase = 1_700_050_000_000L
        fun buildBullishHtf(tfMs: Long, count: Int = 40): List<Candle> {
            val startBase = endBase - count * tfMs
            return (0 until count).map { i ->
                val openT = startBase + i * tfMs
                val cycle = i / 8
                val pos = i % 8
                val base = 2576.0 + cycle * 4.0
                val wave = when (pos) {
                    0 -> base + 0.0
                    1 -> base + 1.5
                    2 -> base + 3.0
                    3 -> base + 4.8
                    4 -> base + 3.2
                    5 -> base + 2.0
                    6 -> base + 1.2
                    else -> base + 2.8
                }
                Candle(openT, openT + tfMs - 1L, wave - 0.5, wave + 1.1, wave - 1.1, wave + 0.7, 500.0, true)
            }
        }
        val m1 = baseSeries.mapIndexed { i, v ->
            val openT = endBase - (baseSeries.size - i) * 60_000L
            Candle(openT, openT + 59_999L, v[0], v[1], v[2], v[3], 300.0, true)
        }
        val m3 = buildBullishHtf(180_000L)
        val m5 = buildBullishHtf(300_000L)
        val m15 = buildBullishHtf(900_000L)

        // With threshold raised above the fixture's score (e.g., 99), engine must reject
        val strictEngine = MultiTimeframeSignalEngine(
            config = com.example.domain.engine.ScalpingEngineConfig(minScoreThreshold = 99)
        )
        val rejected = strictEngine.evaluate("XAUUSD", m15, m5, m3, m1)
        assertNull("Signal with score < threshold must be rejected", rejected.activeSignal)
        assertTrue(
            rejected.developingSetup?.rejectionAudit?.any { it.contains("Confluence score", ignoreCase = true) } == true
        )
    }

    @Test
    fun `wide spread above 28 percent of 1m atr is rejected even when structure exists`() {
        val m1 = (0 until 35).map { idx ->
            val p = 2600.0 + (idx % 3) * 0.4
            buildCandle(idx, p, p + 0.8, p - 0.6, p + 0.2, vol = 180.0)
        }
        val engine = MultiTimeframeSignalEngine()
        val result = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = CandleUtils.aggregateCandles(m1, Timeframe.M15),
            m5Candles = CandleUtils.aggregateCandles(m1, Timeframe.M5),
            m3Candles = CandleUtils.aggregateCandles(m1, Timeframe.M3),
            m1Candles = m1,
            bid = 2600.0,
            ask = 2601.5 // $1.50 spread >> 28% of ~$1.40 1M ATR
        )
        assertNull("Wide spread must block trade entry", result.activeSignal)
        assertTrue(
            result.developingSetup?.rejectionAudit?.any { it.contains("Spread", ignoreCase = true) } == true
        )
    }

    @Test
    fun `signal state manager enforces opposite-direction cooldown after stop loss`() {
        val manager = SignalStateManager(oppositeDirectionCooldownMs = 180_000L, sameDirectionCooldownMs = 60_000L)
        val buy = TradeSignal(
            id = "SIG_SL_1",
            setupSignature = "BTC_BUY_SL1",
            symbol = "BTCUSDT",
            direction = SignalDirection.BUY,
            classification = SignalClassification.CONFIRMED_BUY,
            executionType = EntryExecutionType.MARKET_ENTRY,
            setupType = "SSL Sweep",
            entryPrice = 50000.0,
            stopLoss = 49940.0,
            tp1 = 50080.0,
            tp2 = 50120.0,
            tp3 = 50160.0,
            riskRewardTp1 = 1.33,
            riskRewardTp2 = 2.0,
            riskRewardTp3 = 2.67,
            analysisTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BULLISH,
            mtfBias5m = MarketBias.BULLISH,
            ltfBias3m = MarketBias.BULLISH,
            liquiditySweepLevel = 49950.0,
            liquiditySweepLabel = "SSL",
            marketStructureConfirmation = "BULLISH MSS",
            fvgOrObInfo = "FVG",
            emaConfirmation = "EMA9>20",
            rsiConfirmation = "RSI 48",
            fibConfluenceInfo = "1.1x ATR SL",
            validityConditions = "Confirmed",
            invalidationConditions = "SL < 49940",
            scoreBreakdown = ScoreBreakdown(30, 20, 18, 10, 5, 4, 8),
            status = SignalStatus.ACTIVE,
            createdAtMs = 1_000_000L,
            anchorTimeMs = 940_000L,
            entryActivatedAtMs = 1_000_000L
        )
        manager.registerSignal(buy)
        // Stop loss hit at 1,060,000 ms
        val slCandle = Candle(1_000_000L, 1_059_999L, 49995.0, 50005.0, 49930.0, 49935.0, 100.0, true)
        val afterSl = manager.processExecutionCandle("BTCUSDT", slCandle, Timeframe.M1, nowMs = 1_060_000L)
        assertEquals(SignalStatus.STOP_LOSS_HIT, afterSl?.status)

        // Immediate opposite SELL 60s later (inside 180s cooldown) must be blocked
        val oppSell = buy.copy(
            id = "SIG_OPP_2",
            setupSignature = "BTC_SELL_2",
            direction = SignalDirection.SELL,
            classification = SignalClassification.CONFIRMED_SELL,
            entryPrice = 49930.0,
            stopLoss = 49990.0,
            tp1 = 49850.0,
            createdAtMs = 1_120_000L
        )
        val blocked = manager.reconcile(
            "BTCUSDT",
            SignalEngineResult(oppSell, null, null, null, null, null, 1_120_000L),
            null,
            nowMs = 1_120_000L
        )
        assertEquals("Opposite flip inside cooldown should remain blocked", "SIG_SL_1", blocked.activeSignal?.id)

        // After 180s cooldown expires, opposite SELL is allowed
        val allowed = manager.reconcile(
            "BTCUSDT",
            SignalEngineResult(oppSell, null, null, null, null, null, 1_260_000L),
            null,
            nowMs = 1_260_000L
        )
        assertEquals("SIG_OPP_2", allowed.activeSignal?.id)
    }

    @Test
    fun `chart position box hides invalidated or expired signals while preserving active TP hits and default volume off`() {
        val manager = SignalStateManager()
        val settings = com.example.data.local.TerminalSettings()
        assertEquals(false, settings.showVolumeBars)
        assertEquals(true, settings.showSignalPositionBox)

        val base = TradeSignal(
            id = "SIG_CLEAN_1",
            setupSignature = "XAU_BUY_CLEAN",
            symbol = "XAUUSD",
            direction = SignalDirection.BUY,
            classification = SignalClassification.CONFIRMED_BUY,
            executionType = EntryExecutionType.MARKET_ENTRY,
            setupType = "SSL Sweep",
            entryPrice = 3300.0,
            stopLoss = 3290.0,
            tp1 = 3315.0,
            tp2 = 3325.0,
            tp3 = 3340.0,
            riskRewardTp1 = 1.5,
            riskRewardTp2 = 2.5,
            riskRewardTp3 = 4.0,
            analysisTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BULLISH,
            mtfBias5m = MarketBias.BULLISH,
            ltfBias3m = MarketBias.BULLISH,
            liquiditySweepLevel = 3292.0,
            liquiditySweepLabel = "SSL",
            marketStructureConfirmation = "MSS",
            fvgOrObInfo = "FVG",
            emaConfirmation = "EMA9>20",
            rsiConfirmation = "RSI 45",
            fibConfluenceInfo = "0.618",
            validityConditions = "Valid",
            invalidationConditions = "SL < 3290",
            scoreBreakdown = ScoreBreakdown(25, 20, 15, 10, 10, 5, 4, 5),
            status = SignalStatus.ACTIVE,
            createdAtMs = 1_750_000_000_000L,
            anchorTimeMs = 1_749_999_940_000L
        )

        assertTrue(manager.isChartDisplayable(base))
        assertTrue(manager.isChartDisplayable(base.copy(status = SignalStatus.TP1_HIT, tp1Hit = true)))
        assertTrue(manager.isChartDisplayable(base.copy(status = SignalStatus.TP3_HIT, tp1Hit = true, tp2Hit = true, tp3Hit = true)))
        assertEquals(false, manager.isChartDisplayable(base.copy(status = SignalStatus.INVALIDATED)))
        assertEquals(false, manager.isChartDisplayable(base.copy(status = SignalStatus.EXPIRED)))
        assertEquals(false, manager.isChartDisplayable(null))
    }
}
