package com.example

import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.ProactiveScenarioPlanner
import com.example.domain.model.Candle
import com.example.domain.model.MarketBias
import com.example.domain.model.ProactiveSetupState
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalDirection
import com.example.domain.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ProactiveScannerTest {

    private fun buildTwoSidedMarket(
        m15Bearish: Boolean = true
    ): Pair<List<Candle>, List<Candle>> {
        val endBase = 1_700_100_000_000L

        // Build 1M candles oscillating cleanly between SSL (~2598.2) and BSL (~2603.8)
        // Current price ends near 2601.0 (midpoint), so BOTH SSL below and BSL above are unswept!
        val pattern = listOf(
            // Base warm-up
            listOf(2601.0, 2602.0, 2600.0, 2601.2),
            listOf(2601.2, 2602.4, 2600.5, 2601.8),
            listOf(2601.8, 2603.8, 2601.5, 2603.2), // Swing High (BSL1) = 2603.8
            listOf(2603.2, 2603.3, 2601.6, 2602.0),
            listOf(2602.0, 2602.2, 2600.4, 2600.8),
            listOf(2600.8, 2601.1, 2598.2, 2599.0), // Swing Low (SSL1) = 2598.2
            listOf(2599.0, 2600.6, 2598.8, 2600.2),
            listOf(2600.2, 2602.1, 2600.0, 2601.6),
            listOf(2601.6, 2603.7, 2601.4, 2603.0), // EQH / BSL2 = 2603.7
            listOf(2603.0, 2603.1, 2601.5, 2601.9),
            listOf(2601.9, 2602.3, 2600.2, 2600.6),
            listOf(2600.6, 2600.9, 2598.3, 2598.9), // EQL / SSL2 = 2598.3
            listOf(2598.9, 2600.5, 2598.7, 2600.1),
            listOf(2600.1, 2601.8, 2599.9, 2601.3),
            listOf(2601.3, 2602.0, 2600.4, 2601.0)
        )
        val m1List = mutableListOf<Candle>()
        var idx = 0
        // Repeat twice so >= 30 closed 1M bars with realistic ATR (~1.6)
        for (rep in 0 until 2) {
            for (v in pattern) {
                val openT = endBase - (pattern.size * 2 - idx) * 60_000L
                m1List.add(Candle(openT, openT + 59_999L, v[0], v[1], v[2], v[3], 250.0, true))
                idx++
            }
        }

        // Build HTF candles with explicit Bearish or Bullish trend
        fun buildHtf(tfMs: Long, count: Int = 36): List<Candle> {
            val start = endBase - count * tfMs
            return (0 until count).map { i ->
                val openT = start + i * tfMs
                val cycle = i / 8
                val pos = i % 8
                val drift = if (m15Bearish) 2640.0 - cycle * 4.5 else 2560.0 + cycle * 4.5
                val wave = when (pos) {
                    0 -> drift
                    1 -> drift + (if (m15Bearish) -1.2 else 1.2)
                    2 -> drift + (if (m15Bearish) -2.4 else 2.4)
                    3 -> drift + (if (m15Bearish) -3.8 else 3.8)
                    4 -> drift + (if (m15Bearish) -2.2 else 2.2)
                    5 -> drift + (if (m15Bearish) -1.0 else 1.0)
                    6 -> drift + (if (m15Bearish) -0.4 else 0.4)
                    else -> drift + (if (m15Bearish) -2.0 else 2.0)
                }
                Candle(openT, openT + tfMs - 1L, wave, wave + 1.0, wave - 1.0, wave + (if (m15Bearish) -0.6 else 0.6), 400.0, true)
            }
        }

        return m1List to buildHtf(900_000L)
    }

    @Test
    fun `proactive engine evaluates both bullish and bearish scenarios independently regardless of bearish 15m bias`() {
        val (m1, m15) = buildTwoSidedMarket(m15Bearish = true)
        val m5 = m15.mapIndexed { i, c -> c.copy(openTimeMs = 1_700_100_000_000L - (m15.size - i) * 300_000L, closeTimeMs = 1_700_100_000_000L - (m15.size - i) * 300_000L + 299_999L) }
        val m3 = m15.mapIndexed { i, c -> c.copy(openTimeMs = 1_700_100_000_000L - (m15.size - i) * 180_000L, closeTimeMs = 1_700_100_000_000L - (m15.size - i) * 180_000L + 179_999L) }

        val engine = MultiTimeframeSignalEngine()
        val res = engine.evaluate(
            symbol = "XAUUSD",
            m15Candles = m15,
            m5Candles = m5,
            m3Candles = m3,
            m1Candles = m1,
            nowMs = 1_700_100_000_000L
        )

        // Must NOT force an active signal before sweep+confirmation, even if preparation score is good
        assertNull(res.activeSignal)
        assertEquals(MarketBias.BEARISH, res.m15Analysis?.bias)

        val bull = res.bullishScenario
        val bear = res.bearishScenario
        assertNotNull("Bullish scenario must be independently evaluated even in bearish 15M bias", bull)
        assertNotNull("Bearish scenario must be independently evaluated", bear)

        assertEquals(SignalDirection.BUY, bull!!.direction)
        assertEquals(SignalDirection.SELL, bear!!.direction)

        // Directional liquidity symmetry check:
        // Bullish MUST target SSL below current price; Bearish MUST target BSL above current price
        val curPrice = m1.last().close
        assertNotNull(bull.targetLiquidityLevel)
        assertTrue("Bullish setup must target SSL below price ($curPrice), got ${bull.targetLiquidityLevel}", bull.targetLiquidityLevel!! < curPrice)
        assertNotNull(bear.targetLiquidityLevel)
        assertTrue("Bearish setup must target BSL above price ($curPrice), got ${bear.targetLiquidityLevel}", bear.targetLiquidityLevel!! > curPrice)

        // Both should have valid anticipatory setups (SETUP_PREPARED or WAITING_FOR_TRIGGER) with realistic SL/TPs
        assertTrue(
            "Expected proactive Bullish state (PREPARED/WAITING), got ${bull.state} (${bull.invalidationReason})",
            bull.state == ProactiveSetupState.SETUP_PREPARED || bull.state == ProactiveSetupState.WAITING_FOR_TRIGGER
        )
        assertTrue(
            "Expected proactive Bearish state (PREPARED/WAITING), got ${bear.state} (${bear.invalidationReason})",
            bear.state == ProactiveSetupState.SETUP_PREPARED || bear.state == ProactiveSetupState.WAITING_FOR_TRIGGER
        )

        assertTrue((bull.slAtrMultiple ?: 0.0) in 0.35..2.0)
        assertTrue((bear.slAtrMultiple ?: 0.0) in 0.35..2.0)
        assertNotNull(bull.tp1)
        assertNotNull(bear.tp1)
        assertTrue((bull.riskRewardTp1 ?: 0.0) >= 3.0)
        assertTrue((bear.riskRewardTp1 ?: 0.0) >= 3.0)
    }

    @Test
    fun `score breakdown enforces exact component caps and matches totalScore identically`() {
        val raw = ScoreBreakdown(
            liquiditySweepPts = 45,      // exceeds max 25
            fvgObReactionPts = 28,       // exceeds max 20
            priceActionConfirmPts = 25,  // exceeds max 20
            marketStructurePts = 22,     // exceeds max 15
            htfAlignmentPts = 14,        // exceeds max 10
            volatilitySpreadPts = 16     // exceeds max 10
        )
        val clamped = raw.clamped()
        assertEquals(25, clamped.liquiditySweepPts)
        assertEquals(20, clamped.fvgObReactionPts)
        assertEquals(20, clamped.priceActionConfirmPts)
        assertEquals(15, clamped.marketStructurePts)
        assertEquals(10, clamped.htfAlignmentPts)
        assertEquals(10, clamped.volatilitySpreadPts)
        assertEquals(100, raw.totalScore)
        assertEquals(100, clamped.totalScore)

        val (m1, m15) = buildTwoSidedMarket(m15Bearish = false)
        val engine = MultiTimeframeSignalEngine()
        val res = engine.evaluate("XAUUSD", m15, m15, m15, m1, nowMs = 1_700_100_000_000L)

        listOfNotNull(res.bullishScenario, res.bearishScenario).forEach { scen ->
            val p = scen.preparationBreakdown
            val pSum = p.boundedLiquidityPts + p.boundedFvgObPts + p.boundedPriceActionPts +
                p.boundedStructurePts + p.boundedHtfPts + p.boundedVolatilityPts
            assertEquals("Preparation totalScore must equal sum of 6 components", pSum, scen.preparationScore)

            val c = scen.scoreBreakdown
            val cSum = c.boundedLiquidityPts + c.boundedFvgObPts + c.boundedPriceActionPts +
                c.boundedStructurePts + c.boundedHtfPts + c.boundedVolatilityPts
            assertEquals("Confirmation totalScore must equal sum of 6 components", cSum, scen.confirmationScore)
        }
    }

    @Test
    fun `live tick monitor transitions prepared setup to waiting trigger, invalidates on breach, and expires on timeout`() {
        val (m1, m15) = buildTwoSidedMarket(m15Bearish = true)
        val engine = MultiTimeframeSignalEngine()
        val t0 = 1_700_100_000_000L
        val res = engine.evaluate("XAUUSD", m15, m15, m15, m1, nowMs = t0)
        val bull = res.bullishScenario!!
        val targetSsl = bull.targetLiquidityLevel!!
        val invSl = bull.invalidationPrice!!

        // 1. Move price right above SSL (within 0.5x ATR) -> WAITING_FOR_TRIGGER
        val nearSsl = ProactiveScenarioPlanner.monitorWithLiveTick(
            result = res,
            livePrice = targetSsl + bull.atr1m * 0.4,
            nowMs = t0 + 5_000L
        )
        assertEquals(ProactiveSetupState.WAITING_FOR_TRIGGER, nearSsl.bullishScenario?.state)

        // 2. Price pierces straight through invalidation SL without rejection -> INVALIDATED
        val breached = ProactiveScenarioPlanner.monitorWithLiveTick(
            result = nearSsl,
            livePrice = invSl - 0.1,
            nowMs = t0 + 10_000L
        )
        assertEquals(ProactiveSetupState.INVALIDATED, breached.bullishScenario?.state)
        assertNotNull(breached.bullishScenario?.invalidationReason)

        // 3. Bearish setup expires cleanly after expiresAtMs
        val bearTarget = res.bearishScenario!!
        val expired = ProactiveScenarioPlanner.monitorWithLiveTick(
            result = res,
            livePrice = bearTarget.currentPrice,
            nowMs = bearTarget.expiresAtMs + 1_000L
        )
        assertEquals(ProactiveSetupState.EXPIRED, expired.bearishScenario?.state)

        // 4. Locked ACTIVE_SIGNAL levels remain strictly immutable under live tick updates
        val lockedScenario = bearTarget.copy(
            state = ProactiveSetupState.ACTIVE_SIGNAL,
            isLockedFromActiveSignal = true
        )
        val lockedResult = res.copy(bearishScenario = lockedScenario, scannerState = ProactiveSetupState.ACTIVE_SIGNAL)
        val afterTick = ProactiveScenarioPlanner.monitorWithLiveTick(
            result = lockedResult,
            livePrice = (lockedScenario.stopLoss ?: 0.0) + 5.0,
            nowMs = bearTarget.expiresAtMs + 60_000L
        )
        assertEquals(ProactiveSetupState.ACTIVE_SIGNAL, afterTick.bearishScenario?.state)
        assertEquals(lockedScenario.plannedEntryPrice, afterTick.bearishScenario?.plannedEntryPrice)
        assertEquals(lockedScenario.stopLoss, afterTick.bearishScenario?.stopLoss)
        assertEquals(lockedScenario.tp1, afterTick.bearishScenario?.tp1)
    }
}
