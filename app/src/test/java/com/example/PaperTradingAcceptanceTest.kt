package com.example

import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.MarketExecutionTick
import com.example.domain.engine.PaperTradeLifecycleEngine
import com.example.domain.engine.SignalStateManager
import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.FinalTradeResult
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PaperTradingAcceptanceTest {

    private val t0 = 1_700_000_000_000L

    private fun buildBuySignal(
        id: String = "SIG_ACC_01",
        symbol: String = "XAUUSD",
        entry: Double = 2650.00,
        sl: Double = 2648.00, // risk = 2.00
        tp1: Double = 2656.00, // +3R
        tp2: Double = 2658.00, // +4R
        tp3: Double = 2660.00, // +5R
        status: SignalStatus = SignalStatus.ACTIVE,
        htfBias: MarketBias = MarketBias.BULLISH,
        atr: Double = 1.50,
        spread: Double = 0.25,
        createdAtMs: Long = t0
    ): TradeSignal {
        return TradeSignal(
            id = id,
            setupSignature = "SIG_${id}_$symbol",
            symbol = symbol,
            direction = SignalDirection.BUY,
            classification = if (status == SignalStatus.CONDITIONAL) {
                SignalClassification.CONDITIONAL_BUY
            } else {
                SignalClassification.CONFIRMED_BUY
            },
            executionType = EntryExecutionType.MARKET_ENTRY,
            setupType = "Internal Liquidity Sweep + Reversal",
            entryPrice = entry,
            stopLoss = sl,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            riskRewardTp1 = 3.0,
            riskRewardTp2 = 4.0,
            riskRewardTp3 = 5.0,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
            htfBias15m = htfBias,
            mtfBias5m = htfBias,
            ltfBias3m = MarketBias.BULLISH,
            liquiditySweepLevel = 2648.40,
            liquiditySweepLabel = "SSL sweep @ 2648.40",
            marketStructureConfirmation = "1M MSS + bullish displacement",
            fvgOrObInfo = "1M Bullish FVG [2649.10 - 2649.80]",
            emaConfirmation = "Above EMA 9/21",
            rsiConfirmation = "RSI(14) reclaimed 54",
            fibConfluenceInfo = "0.618 OTE",
            validityConditions = "Valid while 2648.00 holds",
            invalidationConditions = "1M close below 2648.00",
            scoreBreakdown = ScoreBreakdown.create6Factor(22, 18, 17, 13, 8, 8),
            status = status,
            createdAtMs = createdAtMs,
            anchorTimeMs = createdAtMs,
            entryActivatedAtMs = if (status == SignalStatus.ACTIVE) createdAtMs else null,
            actualEntryPrice = if (status == SignalStatus.ACTIVE) entry else null,
            expiresAtMs = createdAtMs + 60 * 60_000L,
            atr1mAtCreation = atr,
            slAtrMultiple = 1.33,
            spreadCostAtCreation = spread
        )
    }

    private fun m1Bar(
        openOffsetMin: Int,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        isClosed: Boolean = true
    ): Candle {
        val openMs = t0 + openOffsetMin * 60_000L
        return Candle(
            openTimeMs = openMs,
            closeTimeMs = openMs + 59_999L,
            open = open,
            high = high,
            low = low,
            close = close,
            volume = 100.0,
            isClosed = isClosed
        )
    }

    /**
     * TEST A: Trade triggered -> TP1 -> TP2 -> TP3 hit sequentially.
     * Verifies 1 unified JournalEntry, exact 50/30/20 partial closes, remainingQtyPct = 0,
     * gross/cost/net R math, WIN result, and Entry + TP Success AI explanations.
     */
    @Test
    fun testA_sequentialTp1Tp2Tp3_unifiedEntryAndExactProfit() {
        val stateManager = SignalStateManager(moveSlToBreakevenAfterTp1 = false)
        val signal = buildBuySignal(status = SignalStatus.ACTIVE)
        stateManager.registerSignal(signal)

        val config = PaperTradeLifecycleEngine.PaperAllocationConfig(
            tp1Pct = 50,
            tp2Pct = 30,
            tp3Pct = 20,
            accountBalanceUsd = 10_000.0,
            riskPerTradePct = 1.0 // $100 risk
        )

        // Bar 1 hits TP1 (2656.00)
        val b1 = m1Bar(1, 2650.2, 2656.3, 2649.5, 2655.8)
        val s1 = stateManager.processExecutionCandle("XAUUSD", b1, Timeframe.M1)!!
        assertEquals(SignalStatus.TP1_HIT, s1.status)
        assertTrue(s1.tp1Hit)
        assertFalse(s1.tp2Hit)

        val j1 = PaperTradeLifecycleEngine.synchronizePaperTrade(s1, null, config, listOf(b1))
        assertEquals(TradeOutcome.TP1_HIT, j1.outcome)
        assertEquals(FinalTradeResult.PARTIAL, j1.finalResult)
        assertEquals(50, j1.remainingQtyPct)
        assertEquals(1, j1.partialCloses.size)
        assertTrue(j1.isStillOpenPaperTrade)
        assertTrue(j1.entryReasoning.contains("WHY THIS BUY TRADE WAS PLACED"))

        // Bar 2 hits TP2 (2658.00)
        val b2 = m1Bar(2, 2655.8, 2658.4, 2655.2, 2658.1)
        val s2 = stateManager.processExecutionCandle("XAUUSD", b2, Timeframe.M1)!!
        assertEquals(SignalStatus.TP2_HIT, s2.status)
        assertTrue(s2.tp1Hit && s2.tp2Hit && !s2.tp3Hit)

        val j2 = PaperTradeLifecycleEngine.synchronizePaperTrade(s2, j1, config, listOf(b1, b2))
        assertEquals(j1.id, j2.id) // strictly unified single trade record
        assertEquals(20, j2.remainingQtyPct)
        assertEquals(2, j2.partialCloses.size)
        assertEquals(FinalTradeResult.PARTIAL, j2.finalResult)

        // Bar 3 hits TP3 (2660.00)
        val b3 = m1Bar(3, 2658.1, 2660.5, 2657.8, 2660.2)
        val s3 = stateManager.processExecutionCandle("XAUUSD", b3, Timeframe.M1)!!
        assertEquals(SignalStatus.TP3_HIT, s3.status)
        assertTrue(s3.tp1Hit && s3.tp2Hit && s3.tp3Hit)

        val j3 = PaperTradeLifecycleEngine.synchronizePaperTrade(s3, j2, config, listOf(b1, b2, b3))
        assertEquals(j1.id, j3.id)
        assertEquals(TradeOutcome.TP3_HIT, j3.outcome)
        assertEquals(FinalTradeResult.WIN, j3.finalResult)
        assertEquals(0, j3.remainingQtyPct)
        assertFalse(j3.isStillOpenPaperTrade)
        assertEquals(3, j3.partialCloses.size)

        // Gross R = 0.5*3.0 + 0.3*4.0 + 0.2*5.0 = 1.5 + 1.2 + 1.0 = 3.70R
        assertEquals(3.70, j3.grossRMultiple, 0.02)
        assertTrue(j3.tradingCostR > 0.0)
        assertEquals(j3.grossRMultiple - j3.tradingCostR, j3.realizedRMultiple, 1e-6)
        assertEquals(j3.realizedRMultiple * 100.0, j3.realizedPnlUsd, 1e-4)
        assertTrue(j3.tpSuccessAnalysis.contains("AI TAKE PROFIT SUCCESS ANALYSIS"))
        assertTrue(j3.tpSuccessAnalysis.contains("TP1 (50%)"))
        assertTrue(j3.tpSuccessAnalysis.contains("TP3 (20%)"))
    }

    /**
     * TEST B: Trade triggered -> TP1 hit (50% @ +3R) -> reverses to SL on remaining 50% (@ -1R).
     * Verifies TP1 profit is preserved, final net R is exact (1.5R - 0.5R - costs),
     * remainingQtyPct = 0, stats count TP1 hit properly, and AI SL analysis cites post-TP1 reversal.
     */
    @Test
    fun testB_tp1HitThenSlHit_preservesTp1ProfitAndAnalyzesReversal() {
        val stateManager = SignalStateManager(moveSlToBreakevenAfterTp1 = false)
        val signal = buildBuySignal(id = "SIG_ACC_02", status = SignalStatus.ACTIVE)
        stateManager.registerSignal(signal)
        val config = PaperTradeLifecycleEngine.PaperAllocationConfig(50, 30, 20, 10_000.0, 1.0)

        val b1 = m1Bar(1, 2650.1, 2656.2, 2649.8, 2655.9)
        val s1 = stateManager.processExecutionCandle("XAUUSD", b1, Timeframe.M1)!!
        val j1 = PaperTradeLifecycleEngine.synchronizePaperTrade(s1, null, config, listOf(b1))
        assertTrue(j1.tp1Hit)
        assertEquals(50, j1.remainingQtyPct)

        // Bar 2 drops to hit SL 2648.00
        val b2 = m1Bar(2, 2655.0, 2655.2, 2647.5, 2647.9)
        val s2 = stateManager.processExecutionCandle("XAUUSD", b2, Timeframe.M1)!!
        assertEquals(SignalStatus.STOP_LOSS_HIT, s2.status)
        assertTrue(s2.tp1Hit) // preserved!

        val j2 = PaperTradeLifecycleEngine.synchronizePaperTrade(s2, j1, config, listOf(b1, b2))
        assertEquals(j1.id, j2.id)
        assertTrue(j2.tp1Hit)
        assertTrue(j2.slHit)
        assertNotNull(j2.tp1HitPrice)
        assertNotNull(j2.slHitPrice)
        assertEquals(0, j2.remainingQtyPct)
        assertEquals(2, j2.partialCloses.size) // TP1 (50%) + SL (50%)
        // Gross R = 0.5 * 3.0 + 0.5 * (-1.0) = +1.00R minus costs => WIN net positive
        assertEquals(1.00, j2.grossRMultiple, 0.02)
        assertTrue(j2.realizedRMultiple > 0.7)
        assertEquals(FinalTradeResult.WIN, j2.finalResult)
        assertTrue(j2.slFailureAnalysis.contains("AI STOP LOSS FAILURE ANALYSIS"))
        assertTrue(j2.slFailureAnalysis.contains("TP1"))

        val stats = JournalAnalyticsCalculator.computeStats(listOf(j2), ReportPeriod.ALL)
        assertEquals(1, stats.completedTrades)
        assertEquals(100.0, stats.tp1HitRatePercent, 0.1)
        assertEquals(100.0, stats.slHitRatePercent, 0.1)
        assertEquals(1, stats.winningTrades)
    }

    /**
     * TEST C: Trade triggered -> SL hit directly before TP1.
     * Verifies 1 LOSS record at ~(-1.0R - cost), and 5-part AI SL Failure Analysis grounded in metrics.
     */
    @Test
    fun testC_directSlHit_recordsLossAndGroundedFailureAnalysis() {
        val stateManager = SignalStateManager(moveSlToBreakevenAfterTp1 = false)
        // Counter-trend BUY against 15M BEARISH bias to verify evidence-based conflict attribution
        val signal = buildBuySignal(
            id = "SIG_ACC_03",
            status = SignalStatus.ACTIVE,
            htfBias = MarketBias.BEARISH
        )
        stateManager.registerSignal(signal)

        val b1 = m1Bar(1, 2649.8, 2650.2, 2647.6, 2647.8)
        val s1 = stateManager.processExecutionCandle("XAUUSD", b1, Timeframe.M1)!!
        assertEquals(SignalStatus.STOP_LOSS_HIT, s1.status)
        assertFalse(s1.tp1Hit)

        val j1 = PaperTradeLifecycleEngine.synchronizePaperTrade(s1, null, candlesAfterEntry = listOf(b1))
        assertEquals(TradeOutcome.SL_HIT, j1.outcome)
        assertEquals(FinalTradeResult.LOSS, j1.finalResult)
        assertEquals(0, j1.remainingQtyPct)
        assertEquals(-1.0, j1.grossRMultiple, 0.01)
        assertTrue(j1.realizedRMultiple < -1.0)
        assertTrue(j1.realizedPnlUsd < -100.0)
        assertTrue(j1.slFailureAnalysis.contains("1. Primary Reason SL Was Hit:"))
        assertTrue(j1.slFailureAnalysis.contains("Counter-trend entry opposed the 15M directional bias"))
        assertTrue(j1.slFailureAnalysis.contains("5. Diagnostic Takeaway:"))
    }

    /**
     * TEST D: App Restart Restoration.
     * Persists a partially completed open paper trade (TP1_HIT, remaining 50%), restores it
     * into a brand-new SignalStateManager via PaperTradeLifecycleEngine.toRestorableTradeSignal,
     * processes TP2 and TP3 bars, and verifies seamless completion on the SAME entry without losing TP1.
     */
    @Test
    fun testD_appRestartRestoration_continuesOpenPartialTradeSeamlessly() {
        val originalSignal = buildBuySignal(id = "SIG_RESTORE_04", status = SignalStatus.ACTIVE)
        val firstSessionManager = SignalStateManager()
        firstSessionManager.registerSignal(originalSignal)

        val b1 = m1Bar(1, 2650.0, 2656.2, 2649.7, 2656.0)
        val afterTp1 = firstSessionManager.processExecutionCandle("XAUUSD", b1, Timeframe.M1)!!
        val persistedEntry = PaperTradeLifecycleEngine.synchronizePaperTrade(afterTp1, null)
        assertTrue(persistedEntry.isStillOpenPaperTrade)
        assertTrue(persistedEntry.isPartiallyClosedOpen)
        assertEquals(50, persistedEntry.remainingQtyPct)

        // Simulate fresh app process restart: reconstruct TradeSignal & restore into fresh SignalStateManager
        val restoredSignal = PaperTradeLifecycleEngine.toRestorableTradeSignal(persistedEntry)
        assertNotNull(restoredSignal)
        val restartedManager = SignalStateManager()
        restartedManager.restoreSignals(listOf(restoredSignal!!))

        // Feed TP2 then TP3 candles in the restarted session
        val b2 = m1Bar(2, 2656.0, 2658.5, 2655.6, 2658.2)
        val afterTp2 = restartedManager.processExecutionCandle("XAUUSD", b2, Timeframe.M1)!!
        assertEquals(SignalStatus.TP2_HIT, afterTp2.status)

        val b3 = m1Bar(3, 2658.2, 2660.5, 2658.0, 2660.1)
        val afterTp3 = restartedManager.processExecutionCandle("XAUUSD", b3, Timeframe.M1)!!
        assertEquals(SignalStatus.TP3_HIT, afterTp3.status)

        val finalEntry = PaperTradeLifecycleEngine.synchronizePaperTrade(
            afterTp3,
            persistedEntry,
            candlesAfterEntry = listOf(b1, b2, b3)
        )
        assertEquals(persistedEntry.id, finalEntry.id)
        assertTrue(finalEntry.tp1Hit && finalEntry.tp2Hit && finalEntry.tp3Hit)
        assertEquals(0, finalEntry.remainingQtyPct)
        assertEquals(FinalTradeResult.WIN, finalEntry.finalResult)
        assertEquals(3, finalEntry.partialCloses.size)
    }

    /**
     * TEST E: Duplicate Trigger Prevention & Analytics Deduplication.
     * Verifies duplicate ticks, duplicate reconcile signatures, and duplicate signalId records
     * never create extra trades or double-count statistics.
     */
    @Test
    fun testE_duplicateTriggerAndDuplicateStats_preventedCleanly() {
        val manager = SignalStateManager()
        val sig = buildBuySignal(id = "SIG_DUP_05", status = SignalStatus.CONDITIONAL)
        manager.registerSignal(sig)

        // Activation tick crosses entry once
        val actTick = MarketExecutionTick(timestampMs = t0 + 10_000L, price = 2650.0, bid = 2649.8, ask = 2650.0)
        val activated = manager.processTick("XAUUSD", actTick)!!
        assertEquals(SignalStatus.ACTIVE, activated.status)

        // Replay identical timestamp tick -> ignored
        val staleTick = MarketExecutionTick(timestampMs = t0 + 10_000L, price = 2657.0, bid = 2657.0, ask = 2657.2)
        val afterStale = manager.processTick("XAUUSD", staleTick)!!
        assertEquals(SignalStatus.ACTIVE, afterStale.status)
        assertFalse(afterStale.tp1Hit)

        // Close via TP3
        val tp3Tick = MarketExecutionTick(timestampMs = t0 + 90_000L, price = 2660.5, bid = 2660.3, ask = 2660.5)
        val completedSig = manager.processTick("XAUUSD", tp3Tick)!!
        assertEquals(SignalStatus.TP3_HIT, completedSig.status)

        // Reconcile same setupSignature again -> ignored (no duplicate signal spawned)
        val dupResult = SignalEngineResult(
            activeSignal = sig.copy(id = "SIG_DUP_CLONE", status = SignalStatus.ACTIVE),
            developingSetup = null,
            m15Analysis = null,
            m5Analysis = null,
            m3Analysis = null,
            m1Analysis = null,
            evaluatedAtMs = t0 + 95_000L
        )
        val reconciled = manager.reconcile("XAUUSD", dupResult, null, nowMs = t0 + 95_000L)
        assertEquals(completedSig.id, reconciled.activeSignal?.id)

        // Analytics deduplication even if two entries share signalId
        val entry1 = PaperTradeLifecycleEngine.synchronizePaperTrade(completedSig, null)
        val stats = JournalAnalyticsCalculator.computeStats(listOf(entry1, entry1.copy(id = "PT_CLONE")), ReportPeriod.ALL)
        assertEquals(1, stats.totalExecutedTrades)
        assertEquals(1, stats.completedTrades)
    }

    /**
     * TEST F: Feed Disconnect / Reconnect, Ambiguous Bar Safety & Coarse TF Isolation.
     * Verifies 15M/30M candles are ignored for execution, and a single disconnect-gap 1M candle
     * crossing both SL and TP1 marks AMBIGUOUS unless post-entry fine ticks prove exact order.
     */
    @Test
    fun testF_feedDisconnectReconnect_coarseTfIgnoredAndAmbiguousResolvedSafely() {
        val manager = SignalStateManager()
        val sig = buildBuySignal(id = "SIG_GAP_06", status = SignalStatus.ACTIVE)
        manager.registerSignal(sig)

        // Coarse 15M bar touching SL & TP must NOT trigger execution
        val coarse15m = m1Bar(5, 2650.0, 2661.0, 2645.0, 2655.0)
        val afterCoarse = manager.processExecutionCandle("XAUUSD", coarse15m, Timeframe.M15)!!
        assertEquals(SignalStatus.ACTIVE, afterCoarse.status)

        // Disconnect/reconnect 1M candle touching both SL (2648) & TP1 (2656) without sub-bar ticks -> AMBIGUOUS
        val wideBar = m1Bar(6, 2650.0, 2657.0, 2647.0, 2652.0)
        val ambiguous = manager.processExecutionCandle("XAUUSD", wideBar, Timeframe.M1)!!
        assertEquals(SignalStatus.AMBIGUOUS, ambiguous.status)
        val ambiguousJournal = PaperTradeLifecycleEngine.synchronizePaperTrade(ambiguous, null)
        assertEquals(FinalTradeResult.AMBIGUOUS, ambiguousJournal.finalResult)
        assertEquals(0, ambiguousJournal.remainingQtyPct)

        // Now verify fine ticks during reconnect resolve cleanly to TP1 when TP1 happens first
        val managerWithTicks = SignalStateManager()
        val sig2 = buildBuySignal(id = "SIG_GAP_07", status = SignalStatus.ACTIVE)
        managerWithTicks.registerSignal(sig2)
        val tBar = wideBar.openTimeMs
        val fineTicks = listOf(
            MarketExecutionTick(tBar + 10_000L, price = 2656.2, bid = 2656.1, ask = 2656.3), // TP1 first
            MarketExecutionTick(tBar + 40_000L, price = 2647.5, bid = 2647.4, ask = 2647.6)  // SL second
        )
        val resolved = managerWithTicks.processExecutionCandle("XAUUSD", wideBar, Timeframe.M1, fineTicks)!!
        assertEquals(SignalStatus.STOP_LOSS_HIT, resolved.status)
        assertTrue(resolved.tp1Hit) // TP1 happened first and is preserved!
    }

    /**
     * BONUS CHECK: Custom Allocation (40% / 40% / 20%) + Breakeven-after-TP1 toggle.
     */
    @Test
    fun testCustomAllocation_andBreakevenAfterTp1Toggle() {
        val manager = SignalStateManager(moveSlToBreakevenAfterTp1 = true)
        val sig = buildBuySignal(id = "SIG_CUSTOM_08", status = SignalStatus.ACTIVE)
        manager.registerSignal(sig)

        val config = PaperTradeLifecycleEngine.PaperAllocationConfig(40, 40, 20, 20_000.0, 1.0) // $200 risk
        val b1 = m1Bar(1, 2650.0, 2656.3, 2649.8, 2656.0)
        val s1 = manager.processExecutionCandle("XAUUSD", b1, Timeframe.M1)!!
        val j1 = PaperTradeLifecycleEngine.synchronizePaperTrade(s1, null, config)
        assertEquals(60, j1.remainingQtyPct)

        // Price pulls back to original entry (2650.0) -> triggers protected BREAKEVEN on remaining 60%
        val b2 = m1Bar(2, 2655.0, 2655.2, 2649.9, 2650.0)
        val s2 = manager.processExecutionCandle("XAUUSD", b2, Timeframe.M1)!!
        assertEquals(SignalStatus.BREAKEVEN, s2.status)
        val j2 = PaperTradeLifecycleEngine.synchronizePaperTrade(s2, j1, config)
        assertEquals(0, j2.remainingQtyPct)
        // Gross R = 0.4 * 3.0 + 0.6 * 0.0 = 1.20R
        assertEquals(1.20, j2.grossRMultiple, 0.02)
        assertEquals(FinalTradeResult.WIN, j2.finalResult)
        assertTrue(j2.realizedPnlUsd > 200.0)
    }
}
