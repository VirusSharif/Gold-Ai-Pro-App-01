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
    fun `multi-timeframe engine generates confirmed buy signal with structural sl and liquidity tps`() {
        // Build 35 1M candles forming:
        // 1) Uptrend with prior high liquidity pools above (2622, 2628, 2635)
        // 2) Pullback forming SSL at 2600
        // 3) Sweep below 2600 to 2596 with rejection close at 2603
        // 4) Bullish displacement + FVG + MSS above 2610
        val baseSeries = mutableListOf<List<Double>>()
        // Initial rally up to 2635 and pullback to 2600 to seed opposing BSL pools above
        val seed = listOf(
            listOf(2605.0, 2612.0, 2604.0, 2611.0),
            listOf(2611.0, 2622.0, 2610.0, 2621.0),
            listOf(2621.0, 2642.0, 2620.0, 2638.0), // BSL ~2642
            listOf(2638.0, 2639.0, 2625.0, 2626.0),
            listOf(2626.0, 2628.0, 2618.0, 2620.0),
            listOf(2620.0, 2622.0, 2614.0, 2615.0),
            listOf(2615.0, 2631.0, 2614.0, 2626.0), // BSL ~2631
            listOf(2626.0, 2627.0, 2616.0, 2617.0),
            listOf(2617.0, 2618.0, 2610.0, 2611.0),
            listOf(2611.0, 2622.0, 2610.0, 2620.0), // BSL ~2622
            listOf(2620.0, 2621.0, 2611.0, 2612.0),
            listOf(2612.0, 2613.0, 2605.0, 2606.0),
            listOf(2606.0, 2607.0, 2600.0, 2602.0), // SSL = 2600
            listOf(2602.0, 2607.0, 2601.0, 2606.0),
            listOf(2606.0, 2610.0, 2605.0, 2609.0),
            listOf(2609.0, 2610.5, 2606.0, 2607.0), // LH ~2610.5
            listOf(2607.0, 2608.0, 2603.0, 2604.0),
            listOf(2604.0, 2605.0, 2601.5, 2602.0),
            listOf(2602.0, 2603.0, 2601.0, 2601.5),
            // Sweep below 2600 to 2595.5, close back above at 2603.5
            listOf(2601.5, 2604.0, 2595.5, 2603.5),
            // Strong bullish displacement + Bullish FVG + MSS above 2610.5
            listOf(2603.5, 2611.5, 2603.0, 2611.2),
            listOf(2611.2, 2614.5, 2609.0, 2613.8),
            // Pullback mitigation into FVG / OB zone with bullish close
            listOf(2608.0, 2611.5, 2607.5, 2610.8)
        )
        // Pad earlier warm-up bars so EMA/ATR/swings have plenty of closed candles
        for (k in 0 until 15) {
            val p = 2598.0 + (k % 3) * 1.5
            baseSeries.add(listOf(p, p + 2.0, p - 1.5, p + 0.8))
        }
        baseSeries.addAll(seed)

        fun buildAligned(tfMs: Long): List<Candle> {
            val endBase = 1_700_050_000_000L
            val startBase = endBase - baseSeries.size * tfMs
            return baseSeries.mapIndexed { i, v ->
                val openT = startBase + i * tfMs
                Candle(openT, openT + tfMs - 1L, v[0], v[1], v[2], v[3], 300.0, true)
            }
        }

        val m1Candles = buildAligned(60_000L)
        val m3Candles = buildAligned(180_000L)
        val m5Candles = buildAligned(300_000L)
        val m15Candles = buildAligned(900_000L)

        val engine = MultiTimeframeSignalEngine(minRiskRewardTp1 = 1.1)
        val result = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = m15Candles,
            m5Candles = m5Candles,
            m3Candles = m3Candles,
            m1Candles = m1Candles
        )
        val sig = result.activeSignal
        assertNotNull("Expected qualified BUY signal (${result.developingSetup?.reasonNoConfirmedSignal})", sig)
        assertEquals(SignalDirection.BUY, sig!!.direction)
        assertTrue(sig.stopLoss < sig.entryPrice)
        assertTrue(sig.tp1 > sig.entryPrice)
        assertTrue(sig.tp2 >= sig.tp1)
        assertTrue(sig.tp3 >= sig.tp2)
        assertTrue(sig.riskRewardTp1 >= 1.1)
        assertTrue(sig.scoreBreakdown.totalScore >= 52)
        // Verify internal EMA/RSI and SMC zones are still calculated even when not drawn on chart
        assertNotNull(result.m1Analysis?.technicals?.ema9)
        assertNotNull(result.m1Analysis?.technicals?.rsi14)
        assertTrue((result.m1Analysis?.liquidityLevels?.size ?: 0) > 0)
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
