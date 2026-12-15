package com.example

import com.example.domain.engine.MarketExecutionTick
import com.example.domain.engine.PaperTradeLifecycleEngine
import com.example.domain.engine.SignalStateManager
import com.example.domain.model.Candle
import com.example.domain.model.EntryDirectionMode
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.EntryTriggerMethod
import com.example.domain.model.MarketBias
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryTriggerAndLifecycleTest {

    private val t0 = 1_750_000_000_000L

    private fun btcSellSignal(
        id: String = "BTC_SELL_CASE",
        entry: Double = 44178.53,
        sl: Double = 44223.21,
        marketAtCreation: Double = 44120.00,
        triggerMethod: EntryTriggerMethod = EntryTriggerMethod.ZONE_REJECTION_CLOSE,
        directionMode: EntryDirectionMode = EntryDirectionMode.AUTO,
        createdAtMs: Long = t0
    ): TradeSignal {
        val risk = kotlin.math.abs(sl - entry)
        return TradeSignal(
            id = id,
            setupSignature = "BTCUSDT_SELL_${id}",
            symbol = "BTCUSDT",
            direction = SignalDirection.SELL,
            classification = SignalClassification.CONDITIONAL_SELL,
            executionType = EntryExecutionType.CONDITIONAL_ENTRY,
            triggerMethod = triggerMethod,
            entryDirectionMode = directionMode,
            setupType = "BSL Sweep + Bearish FVG Rejection",
            entryPrice = entry,
            stopLoss = sl,
            tp1 = entry - risk * 2.0,
            tp2 = entry - risk * 3.0,
            tp3 = entry - risk * 4.5,
            riskRewardTp1 = 2.0,
            riskRewardTp2 = 3.0,
            riskRewardTp3 = 4.5,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BEARISH,
            mtfBias5m = MarketBias.BEARISH,
            ltfBias3m = MarketBias.BEARISH,
            liquiditySweepLevel = sl - 5.0,
            liquiditySweepLabel = "BSL sweep @ ${sl - 5.0}",
            marketStructureConfirmation = "1M Bearish MSS",
            fvgOrObInfo = "Bearish FVG [${entry - 6.0} - ${entry + 6.0}]",
            emaConfirmation = "Below EMA 20",
            rsiConfirmation = "RSI < 48",
            fibConfluenceInfo = "0.618 OTE",
            validityConditions = "Reject @ $entry without breaking $sl",
            invalidationConditions = "1M close above $sl",
            scoreBreakdown = ScoreBreakdown.create6Factor(22, 18, 17, 13, 8, 8),
            status = SignalStatus.CONDITIONAL,
            createdAtMs = createdAtMs,
            anchorTimeMs = createdAtMs,
            expiresAtMs = createdAtMs + 4 * 60 * 60_000L,
            marketPriceAtCreation = marketAtCreation,
            entryZoneLow = entry - 5.0,
            entryZoneHigh = entry + 5.0
        )
    }

    private fun buySignal(
        id: String = "BTC_BUY_CASE",
        entry: Double = 44000.00,
        sl: Double = 43950.00,
        marketAtCreation: Double = 44050.00,
        triggerMethod: EntryTriggerMethod = EntryTriggerMethod.ZONE_REJECTION_CLOSE,
        directionMode: EntryDirectionMode = EntryDirectionMode.AUTO,
        createdAtMs: Long = t0
    ): TradeSignal {
        val risk = kotlin.math.abs(entry - sl)
        return TradeSignal(
            id = id,
            setupSignature = "BTCUSDT_BUY_${id}",
            symbol = "BTCUSDT",
            direction = SignalDirection.BUY,
            classification = SignalClassification.CONDITIONAL_BUY,
            executionType = EntryExecutionType.CONDITIONAL_ENTRY,
            triggerMethod = triggerMethod,
            entryDirectionMode = directionMode,
            setupType = "SSL Sweep + Bullish FVG Pullback",
            entryPrice = entry,
            stopLoss = sl,
            tp1 = entry + risk * 2.0,
            tp2 = entry + risk * 3.0,
            tp3 = entry + risk * 4.5,
            riskRewardTp1 = 2.0,
            riskRewardTp2 = 3.0,
            riskRewardTp3 = 4.5,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BULLISH,
            mtfBias5m = MarketBias.BULLISH,
            ltfBias3m = MarketBias.BULLISH,
            liquiditySweepLevel = sl + 5.0,
            liquiditySweepLabel = "SSL sweep @ ${sl + 5.0}",
            marketStructureConfirmation = "1M Bullish MSS",
            fvgOrObInfo = "Bullish FVG [${entry - 6.0} - ${entry + 6.0}]",
            emaConfirmation = "Above EMA 20",
            rsiConfirmation = "RSI > 52",
            fibConfluenceInfo = "0.618 OTE",
            validityConditions = "Bounce @ $entry without breaking $sl",
            invalidationConditions = "1M close below $sl",
            scoreBreakdown = ScoreBreakdown.create6Factor(22, 18, 17, 13, 8, 8),
            status = SignalStatus.CONDITIONAL,
            createdAtMs = createdAtMs,
            anchorTimeMs = createdAtMs,
            expiresAtMs = createdAtMs + 4 * 60 * 60_000L,
            marketPriceAtCreation = marketAtCreation,
            entryZoneLow = entry - 5.0,
            entryZoneHigh = entry + 5.0
        )
    }

    private fun m1Candle(
        openTimeMs: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        isClosed: Boolean = true
    ) = Candle(
        openTimeMs = openTimeMs,
        closeTimeMs = openTimeMs + 59_999L,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = 125.0,
        isClosed = isClosed
    )

    @Test
    fun `BTCUSDT SELL pullback limit stays CONDITIONAL when price drops to 44084_70 without touching 44178_53`() {
        val manager = SignalStateManager()
        manager.registerSignal(
            btcSellSignal(
                entry = 44178.53,
                sl = 44223.21,
                marketAtCreation = 44120.00,
                triggerMethod = EntryTriggerMethod.PRICE_TOUCH,
                directionMode = EntryDirectionMode.PULLBACK_LIMIT
            )
        )

        val tickRes = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(timestampMs = t0 + 10_000L, price = 44084.70, bid = 44084.50, ask = 44085.00),
            nowMs = t0 + 10_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, tickRes.status)
        assertNull(tickRes.entryActivatedAtMs)
        assertTrue(tickRes.statusExplanation.contains("pull back up to 44178.53"))
    }

    @Test
    fun `BTCUSDT SELL breakdown trigger executes via PRICE_TOUCH when live quote or unclosed 1M candle crosses below entry`() {
        val manager = SignalStateManager()
        manager.registerSignal(
            btcSellSignal(
                id = "BTC_BREAKDOWN_TICK",
                entry = 44178.53,
                sl = 44223.21,
                marketAtCreation = 44195.00,
                triggerMethod = EntryTriggerMethod.PRICE_TOUCH
            )
        )

        val tickExecuted = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(timestampMs = t0 + 15_000L, price = 44084.70, bid = 44084.70, ask = 44085.20),
            nowMs = t0 + 15_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, tickExecuted.status)
        assertEquals("EXECUTED", tickExecuted.status.label)
        assertNotNull(tickExecuted.entryTriggeredAtMs)
        assertNotNull(tickExecuted.entryActivatedAtMs)
        assertEquals(44084.70, tickExecuted.actualEntryPrice!!, 0.001)

        // Crypto exchanges emit unclosed 1M candles via WebSocket: verify unclosed 1M candle also executes PRICE_TOUCH
        val managerCandle = SignalStateManager()
        managerCandle.registerSignal(
            btcSellSignal(
                id = "BTC_BREAKDOWN_WS_CANDLE",
                entry = 44178.53,
                sl = 44223.21,
                marketAtCreation = 44195.00,
                triggerMethod = EntryTriggerMethod.PRICE_TOUCH
            )
        )
        val liveUnclosed = managerCandle.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(openTimeMs = t0 + 5_000L, open = 44192.00, high = 44194.00, low = 44084.70, close = 44084.70, isClosed = false),
            timeframe = Timeframe.M1,
            nowMs = t0 + 25_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, liveUnclosed.status)
        assertEquals(44178.53, liveUnclosed.actualEntryPrice!!, 0.001)
    }

    @Test
    fun `BTCUSDT SELL CANDLE_CLOSE_CONFIRMATION transitions CONDITIONAL to ENTRY_TRIGGERED on live bar then EXECUTED on bearish close`() {
        val manager = SignalStateManager()
        manager.registerSignal(
            btcSellSignal(
                entry = 44178.53,
                sl = 44223.21,
                marketAtCreation = 44195.00,
                triggerMethod = EntryTriggerMethod.CANDLE_CLOSE_CONFIRMATION
            )
        )

        // Unclosed live candle touches/crosses entry -> ENTRY_TRIGGERED (does NOT execute before candle closes!)
        val unclosed = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(openTimeMs = t0 + 10_000L, open = 44190.00, high = 44192.00, low = 44165.00, close = 44170.00, isClosed = false),
            timeframe = Timeframe.M1,
            nowMs = t0 + 30_000L
        )!!
        assertEquals(SignalStatus.ENTRY_TRIGGERED, unclosed.status)
        assertNull(unclosed.entryActivatedAtMs)
        assertTrue(unclosed.statusExplanation.contains("waiting for 1M candle close confirmation"))

        // Closed bullish/inconclusive candle above entry keeps ENTRY_TRIGGERED (no false execution)
        val closedAbove = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(openTimeMs = t0 + 10_000L, open = 44180.00, high = 44192.00, low = 44165.00, close = 44188.00, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 70_000L
        )!!
        assertEquals(SignalStatus.ENTRY_TRIGGERED, closedAbove.status)
        assertNull(closedAbove.entryActivatedAtMs)

        // Next closed 1M candle closes bearishly below entry (44084.70) -> EXECUTED
        val closedBelow = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(openTimeMs = t0 + 70_000L, open = 44186.00, high = 44187.00, low = 44080.00, close = 44084.70, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 130_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, closedBelow.status)
        assertEquals(44084.70, closedBelow.actualEntryPrice!!, 0.001)
    }

    @Test
    fun `full lifecycle CONDITIONAL to ENTRY_TRIGGERED to EXECUTED to TP1 TP2 TP3 CLOSED with exact R calculations`() {
        val manager = SignalStateManager()
        val sig = btcSellSignal(
            entry = 44178.53,
            sl = 44223.21, // risk = 44.68
            marketAtCreation = 44120.00,
            triggerMethod = EntryTriggerMethod.ZONE_REJECTION_CLOSE,
            directionMode = EntryDirectionMode.PULLBACK_LIMIT
        )
        manager.registerSignal(sig)

        // Bar 1 touches SELL entry zone up to 44179.50 cleanly inside SL, closes at 44179.00 (no bearish rejection yet)
        val s1 = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(t0 + 60_000L, open = 44150.00, high = 44180.00, low = 44148.00, close = 44179.00, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 120_000L
        )!!
        assertEquals(SignalStatus.ENTRY_TRIGGERED, s1.status)

        // Bar 2 rejects bearishly and closes at 44160.00 (<= entryPrice) -> EXECUTED
        val s2 = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(t0 + 120_000L, open = 44179.00, high = 44181.00, low = 44155.00, close = 44160.00, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 180_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, s2.status)
        assertEquals(44160.00, s2.actualEntryPrice!!, 0.001)

        // Bar 3 sweeps TP1 & TP2, Bar 4 hits TP3 -> CLOSED (TP3_HIT)
        val s3 = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(t0 + 180_000L, open = 44160.00, high = 44162.00, low = sig.tp2 - 2.0, close = sig.tp2, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 240_000L
        )!!
        assertEquals(SignalStatus.TP2_HIT, s3.status)
        assertTrue(s3.tp1Hit && s3.tp2Hit && !s3.tp3Hit)

        val s4 = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(t0 + 240_000L, open = sig.tp2, high = sig.tp2 + 1.0, low = sig.tp3 - 1.0, close = sig.tp3, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 300_000L
        )!!
        assertEquals(SignalStatus.TP3_HIT, s4.status)
        assertTrue(s4.status.isTerminalOutcome)
        assertTrue(s4.tp1Hit && s4.tp2Hit && s4.tp3Hit)

        val journal = PaperTradeLifecycleEngine.synchronizePaperTrade(s4, existing = null)
        assertEquals("WIN", journal.finalResult.label)
        assertEquals(0, journal.remainingQtyPct)
        assertTrue(journal.realizedRMultiple > 1.5)
        assertTrue(journal.realizedPnlUsd > 0.0)
    }

    @Test
    fun `BUY direction-aware triggers honor Pullback Limit vs Breakout and compute SL R-multiple accurately`() {
        val manager = SignalStateManager()
        val sig = buySignal(
            entry = 44000.00,
            sl = 43950.00, // risk = 50
            marketAtCreation = 44050.00,
            triggerMethod = EntryTriggerMethod.ZONE_REJECTION_CLOSE
        )
        manager.registerSignal(sig)

        // Price rallying higher to 44080 without pulling back to 44000 must stay CONDITIONAL
        val held = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 5_000L, price = 44080.00, bid = 44079.50, ask = 44080.50),
            nowMs = t0 + 5_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, held.status)

        // 1M bearish candle touches 44000.00 zone without bullish rejection -> ENTRY_TRIGGERED only
        val touchedBearish = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(t0 + 10_000L, open = 44030.00, high = 44032.00, low = 43996.00, close = 44012.00, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 70_000L
        )!!
        assertEquals(SignalStatus.ENTRY_TRIGGERED, touchedBearish.status)

        // Next 1M candle closes bullishly inside/above entry (44012.00 > open 43998.00) -> EXECUTED
        val executed = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(t0 + 70_000L, open = 43998.00, high = 44015.00, low = 43996.00, close = 44012.00, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 130_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, executed.status)
        assertEquals(44012.00, executed.actualEntryPrice!!, 0.001)

        // Subsequent SL hit @ 43949 -> STOP_LOSS_HIT with -1R realized
        val slHit = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 140_000L, price = 43949.00, bid = 43949.00, ask = 43949.50),
            nowMs = t0 + 140_000L
        )!!
        assertEquals(SignalStatus.STOP_LOSS_HIT, slHit.status)
        val entry = PaperTradeLifecycleEngine.synchronizePaperTrade(slHit, existing = null)
        assertEquals("LOSS", entry.finalResult.label)
        assertTrue(entry.realizedRMultiple < -0.95)
    }

    @Test
    fun `prevents duplicate execution and ignores historical candles and non-1M timeframes`() {
        val manager = SignalStateManager()
        val sig = btcSellSignal(
            entry = 44178.53,
            sl = 44223.21,
            marketAtCreation = 44195.00,
            triggerMethod = EntryTriggerMethod.PRICE_TOUCH,
            createdAtMs = t0
        )
        manager.registerSignal(sig)

        // Historical 1M candle closing BEFORE signal creation must NEVER trigger execution
        val afterHist = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = m1Candle(openTimeMs = t0 - 120_000L, open = 44190.00, high = 44195.00, low = 44080.00, close = 44084.70, isClosed = true),
            timeframe = Timeframe.M1,
            nowMs = t0 + 5_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, afterHist.status)
        assertNull(afterHist.entryActivatedAtMs)

        // Coarse 15M candle must NEVER trigger execution
        val afterM15 = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = Candle(
                openTimeMs = t0 + 1_000L,
                closeTimeMs = t0 + 900_000L,
                open = 44190.0,
                high = 44195.0,
                low = 44080.0,
                close = 44084.70,
                volume = 500.0,
                isClosed = true
            ),
            timeframe = Timeframe.M15,
            nowMs = t0 + 900_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, afterM15.status)

        // Legitimate execution @ t0 + 15_000
        val executed = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 15_000L, price = 44175.00, bid = 44175.00, ask = 44175.50),
            nowMs = t0 + 15_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, executed.status)
        val firstActivationMs = executed.entryActivatedAtMs
        val firstEntryPrice = executed.actualEntryPrice

        // Duplicate tick or explicit re-activation attempt MUST NOT overwrite activation time/price
        val dupTick = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 15_000L, price = 44160.00, bid = 44160.00, ask = 44160.50),
            nowMs = t0 + 16_000L
        )!!
        val dupCall = manager.activateConditionalEntry("BTCUSDT", t0 + 25_000L, 44150.00)!!
        assertEquals(firstActivationMs, dupTick.entryActivatedAtMs)
        assertEquals(firstEntryPrice, dupTick.actualEntryPrice)
        assertEquals(firstActivationMs, dupCall.entryActivatedAtMs)
        assertEquals(firstEntryPrice, dupCall.actualEntryPrice)
    }

    @Test
    fun `handles WebSocket disconnect stale quotes and missing or malformed candles safely`() {
        val manager = SignalStateManager()
        manager.registerSignal(
            btcSellSignal(
                entry = 44178.53,
                sl = 44223.21,
                marketAtCreation = 44195.00,
                triggerMethod = EntryTriggerMethod.PRICE_TOUCH
            )
        )

        // 1. Disconnected WebSocket blocks execution even if tick crosses entry
        val paused = manager.setFeedHealth("BTCUSDT", isConnected = false, isStale = false, reason = "Socket closed", nowMs = t0 + 10_000L)!!
        assertTrue(paused.isFeedStaleOrDisconnected)
        assertTrue(paused.statusExplanation.contains("Socket closed"))

        val ignoredWhileDisconnected = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 15_000L, price = 44084.70, bid = 44084.70, ask = 44085.00),
            nowMs = t0 + 15_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, ignoredWhileDisconnected.status)

        // 2. Reconnect, then test stale tick (> 120s old)
        manager.setFeedHealth("BTCUSDT", isConnected = true, isStale = false, nowMs = t0 + 20_000L)
        val staleRes = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 5_000L, price = 44084.70, bid = 44084.70, ask = 44085.00),
            nowMs = t0 + 200_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, staleRes.status)
        assertTrue(staleRes.isFeedStaleOrDisconnected)

        // 3. Missing (null) and malformed (NaN / high < low) candles hold state safely
        val missingCandleRes = manager.processExecutionCandle("BTCUSDT", candle = null, timeframe = Timeframe.M1, nowMs = t0 + 210_000L)!!
        assertEquals(SignalStatus.CONDITIONAL, missingCandleRes.status)
        assertTrue(missingCandleRes.statusExplanation.contains("Missing 1M"))

        val malformedCandleRes = manager.processExecutionCandle(
            symbol = "BTCUSDT",
            candle = Candle(t0 + 20_000L, t0 + 79_999L, 44190.0, 44100.0, 44200.0, 44084.70, 10.0, true), // high < low
            timeframe = Timeframe.M1,
            nowMs = t0 + 215_000L
        )!!
        assertEquals(SignalStatus.CONDITIONAL, malformedCandleRes.status)
        assertTrue(malformedCandleRes.statusExplanation.contains("Malformed 1M"))

        // 4. Valid live quote resumes execution cleanly
        val resumed = manager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 220_000L, price = 44084.70, bid = 44084.70, ask = 44085.00),
            nowMs = t0 + 220_000L
        )!!
        assertEquals(SignalStatus.ACTIVE, resumed.status)
        assertFalse(resumed.isFeedStaleOrDisconnected)
    }
}
