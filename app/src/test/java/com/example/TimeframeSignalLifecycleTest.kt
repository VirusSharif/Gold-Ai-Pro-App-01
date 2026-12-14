package com.example

import com.example.data.local.JournalRepository
import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.MarketExecutionTick
import com.example.domain.engine.SignalStateManager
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
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class TimeframeSignalLifecycleTest {

    private fun makeBuySignal(
        id: String = "SIG_XAU_CANONICAL",
        status: SignalStatus = SignalStatus.CONDITIONAL,
        executionType: EntryExecutionType = EntryExecutionType.CONDITIONAL_ENTRY,
        createdAtMs: Long = 1_750_000_000_000L,
        entryActivatedAtMs: Long? = if (status == SignalStatus.ACTIVE) createdAtMs else null
    ): TradeSignal {
        return TradeSignal(
            id = id,
            setupSignature = "XAUUSD_BUY_${id}",
            symbol = "XAUUSD",
            direction = SignalDirection.BUY,
            classification = if (status == SignalStatus.CONDITIONAL) {
                SignalClassification.CONDITIONAL_BUY
            } else {
                SignalClassification.CONFIRMED_BUY
            },
            executionType = executionType,
            setupType = "SSL Sweep + BULLISH MSS",
            entryPrice = 3713.68,
            stopLoss = 3685.69,
            tp1 = 3854.38,
            tp2 = 3890.00,
            tp3 = 3930.00,
            riskRewardTp1 = 5.03,
            riskRewardTp2 = 6.30,
            riskRewardTp3 = 7.73,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BULLISH,
            mtfBias5m = MarketBias.BULLISH,
            ltfBias3m = MarketBias.BULLISH,
            liquiditySweepLevel = 3690.0,
            liquiditySweepLabel = "SSL @ 3690.00",
            marketStructureConfirmation = "BULLISH MSS",
            fvgOrObInfo = "Bullish FVG",
            emaConfirmation = "EMA 9 > 20",
            rsiConfirmation = "RSI 48.2",
            fibConfluenceInfo = "0.618 OTE",
            validityConditions = "Hold above 3685.69",
            invalidationConditions = "Close < 3685.69",
            scoreBreakdown = ScoreBreakdown(28, 18, 12, 8, 10, 5, 4, 5),
            status = status,
            createdAtMs = createdAtMs,
            anchorTimeMs = createdAtMs - 60_000L,
            entryActivatedAtMs = entryActivatedAtMs,
            actualEntryPrice = if (entryActivatedAtMs != null) 3713.68 else null,
            expiresAtMs = createdAtMs + 4 * 60 * 60_000L
        )
    }

    private fun candle(
        openTimeMs: Long,
        intervalMs: Long,
        open: Double,
        high: Double,
        low: Double,
        close: Double,
        isClosed: Boolean = true
    ) = Candle(
        openTimeMs = openTimeMs,
        closeTimeMs = openTimeMs + intervalMs - 1L,
        open = open,
        high = high,
        low = low,
        close = close,
        volume = 100.0,
        isClosed = isClosed
    )

    @Test
    fun `TEST A - pre-entry historical candle below SL must NOT invalidate signal on 1M or 30M`() {
        val t0 = 1_750_000_600_000L // aligned 10-min mark
        val manager = SignalStateManager()
        val signal = makeBuySignal(
            status = SignalStatus.ACTIVE,
            executionType = EntryExecutionType.MARKET_ENTRY,
            createdAtMs = t0,
            entryActivatedAtMs = t0
        )
        manager.registerSignal(signal)

        // Earlier candle at T0 - 10 minutes dipped to 3680.00 (below SL 3685.69),
        // and a 30M candle starting at T0 - 10 minutes also carries low = 3680.00!
        val earlier1mCandle = candle(t0 - 10 * 60_000L, 60_000L, 3695.0, 3710.0, 3680.00, 3708.0)
        val overlapping30mCandle = candle(t0 - 10 * 60_000L, 30 * 60_000L, 3695.0, 3722.0, 3680.00, 3715.0)

        val afterEarlier1m = manager.processExecutionCandle("XAUUSD", earlier1mCandle, Timeframe.M1)
        assertEquals(SignalStatus.ACTIVE, afterEarlier1m?.status)

        // Switching to 30M chart with overlapping 30M candle MUST NOT falsely mark STOP_LOSS_HIT
        val after30mView = manager.processExecutionCandle("XAUUSD", overlapping30mCandle, Timeframe.M30)
        assertEquals(SignalStatus.ACTIVE, after30mView?.status)
        assertNotEquals(SignalStatus.STOP_LOSS_HIT, after30mView?.status)
    }

    @Test
    fun `TEST B - conditional signal dropping below SL before entry activation NEVER becomes STOP LOSS HIT`() {
        val t0 = 1_750_000_000_000L
        val manager = SignalStateManager()
        val conditionalSignal = makeBuySignal(
            status = SignalStatus.CONDITIONAL,
            executionType = EntryExecutionType.CONDITIONAL_ENTRY,
            createdAtMs = t0,
            entryActivatedAtMs = null
        )
        manager.registerSignal(conditionalSignal)

        // Post-creation 1M bar & live tick drop well below SL (3685.69) BEFORE entry triggers at 3713.68
        val dropTick = MarketExecutionTick(timestampMs = t0 + 15_000L, price = 3682.00, bid = 3681.80, ask = 3682.20)
        val afterTick = manager.processTick("XAUUSD", dropTick)
        assertEquals(SignalStatus.CONDITIONAL, afterTick?.status)
        assertNull(afterTick?.entryActivatedAtMs)

        val drop1mCandle = candle(t0 + 60_000L, 60_000L, 3692.0, 3695.0, 3679.00, 3684.0)
        val afterCandle = manager.processExecutionCandle("XAUUSD", drop1mCandle, Timeframe.M1)
        assertEquals(SignalStatus.CONDITIONAL, afterCandle?.status)
        assertNotEquals(SignalStatus.STOP_LOSS_HIT, afterCandle?.status)
    }

    @Test
    fun `TEST C - confirmed post-entry SL hit transitions to STOP LOSS HIT and stays identical across timeframes`() {
        val t0 = 1_750_000_000_000L
        val t1 = t0 + 120_000L
        val t2 = t1 + 90_000L
        val manager = SignalStateManager()
        manager.registerSignal(
            makeBuySignal(
                status = SignalStatus.CONDITIONAL,
                executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                createdAtMs = t0,
                entryActivatedAtMs = null
            )
        )

        // Activate entry at T1
        val activated = manager.activateConditionalEntry("XAUUSD", t1, executionPrice = 3713.68)
        assertEquals(SignalStatus.ACTIVE, activated?.status)
        assertEquals(t1, activated?.entryActivatedAtMs)

        // Post-entry tick at T2 > T1 hits SL 3685.69 on Bid side
        val slTick = MarketExecutionTick(timestampMs = t2, price = 3685.75, bid = 3685.69, ask = 3686.05)
        val hitSl = manager.processTick("XAUUSD", slTick)
        assertEquals(SignalStatus.STOP_LOSS_HIT, hitSl?.status)
        assertEquals(t2, hitSl?.outcomeTimestampMs)

        // Switching across 1M, 5M, 15M, 30M preserves canonical STOP_LOSS_HIT and exact levels
        val bullishRecovery30m = candle(t2 + 60_000L, 30 * 60_000L, 3690.0, 3860.0, 3688.0, 3855.0)
        for (tf in listOf(Timeframe.M1, Timeframe.M5, Timeframe.M15, Timeframe.M30)) {
            val viewSignal = manager.processExecutionCandle("XAUUSD", bullishRecovery30m, tf)
            assertEquals(SignalStatus.STOP_LOSS_HIT, viewSignal?.status)
            assertEquals("SIG_XAU_CANONICAL", viewSignal?.id)
            assertEquals(3713.68, viewSignal?.entryPrice ?: 0.0, 1e-6)
            assertEquals(3685.69, viewSignal?.stopLoss ?: 0.0, 1e-6)
        }
    }

    @Test
    fun `TEST D - post-entry TP1 hit transitions to TP1 HIT and persists across all timeframes`() {
        val t0 = 1_750_000_000_000L
        val t1 = t0 + 60_000L
        val t2 = t1 + 120_000L
        val manager = SignalStateManager()
        manager.registerSignal(
            makeBuySignal(
                status = SignalStatus.ACTIVE,
                executionType = EntryExecutionType.MARKET_ENTRY,
                createdAtMs = t1,
                entryActivatedAtMs = t1
            )
        )

        val tp1Candle1m = candle(t2, 60_000L, 3810.0, 3856.0, 3808.0, 3855.0)
        val afterTp1 = manager.processExecutionCandle("XAUUSD", tp1Candle1m, Timeframe.M1)
        assertEquals(SignalStatus.TP1_HIT, afterTp1?.status)
        assertTrue(afterTp1?.tp1Hit == true)

        // Viewing 5M/15M/30M does not change status or signal levels
        val dummy5m = candle(t2, 300_000L, 3810.0, 3856.0, 3800.0, 3840.0)
        for (tf in listOf(Timeframe.M5, Timeframe.M15, Timeframe.M30)) {
            val acrossTf = manager.processExecutionCandle("XAUUSD", dummy5m, tf)
            assertEquals(SignalStatus.TP1_HIT, acrossTf?.status)
            assertEquals(3854.38, acrossTf?.tp1 ?: 0.0, 1e-6)
        }
    }

    @Test
    fun `TEST E - ambiguous candle touching both SL and TP1 resolves via ticks or marks AMBIGUOUS`() {
        val t0 = 1_750_000_000_000L
        val ambiguous1m = candle(t0 + 60_000L, 60_000L, 3715.0, 3860.0, 3680.0, 3750.0)

        // E1: Without sub-bar ticks -> MUST mark AMBIGUOUS instead of guessing SL or TP1
        val mgrNoTicks = SignalStateManager()
        mgrNoTicks.registerSignal(
            makeBuySignal(
                id = "SIG_AMB_1",
                status = SignalStatus.ACTIVE,
                executionType = EntryExecutionType.MARKET_ENTRY,
                createdAtMs = t0,
                entryActivatedAtMs = t0
            )
        )
        val resAmbiguous = mgrNoTicks.processExecutionCandle("XAUUSD", ambiguous1m, Timeframe.M1)
        assertEquals(SignalStatus.AMBIGUOUS, resAmbiguous?.status)

        // E2: With ordered fine-grained ticks inside the candle (SL hit first, then TP1) -> resolves chronologically to STOP_LOSS_HIT
        val mgrWithTicks = SignalStateManager()
        mgrWithTicks.registerSignal(
            makeBuySignal(
                id = "SIG_AMB_2",
                status = SignalStatus.ACTIVE,
                executionType = EntryExecutionType.MARKET_ENTRY,
                createdAtMs = t0,
                entryActivatedAtMs = t0
            )
        )
        val ticks = listOf(
            MarketExecutionTick(t0 + 70_000L, 3685.00, bid = 3684.90, ask = 3685.20),
            MarketExecutionTick(t0 + 95_000L, 3858.00, bid = 3857.80, ask = 3858.10)
        )
        val resolved = mgrWithTicks.processExecutionCandle("XAUUSD", ambiguous1m, Timeframe.M1, fineTicksInCandle = ticks)
        assertEquals(SignalStatus.STOP_LOSS_HIT, resolved?.status)
    }

    @Test
    fun `TEST F - switching timeframes 1M 5M 15M 30M preserves identical canonical signal ID levels and status`() {
        val t0 = 1_750_000_000_000L
        val manager = SignalStateManager()
        val canonical = makeBuySignal(
            id = "SIG_CANON_LOCK",
            status = SignalStatus.ACTIVE,
            executionType = EntryExecutionType.MARKET_ENTRY,
            createdAtMs = t0,
            entryActivatedAtMs = t0
        )
        manager.registerSignal(canonical)

        // Attempt re-evaluation on different engine results -> must keep exact canonical signal locked
        val competing = canonical.copy(
            id = "SIG_OTHER_30M",
            setupSignature = "OTHER_SIG",
            entryPrice = 3725.00,
            stopLoss = 3700.00,
            tp1 = 3800.00
        )
        val res = manager.reconcile(
            symbol = "XAUUSD",
            engineResult = SignalEngineResult(competing, null, null, null, null, null, t0 + 300_000L),
            latestExecutionM1Candle = candle(t0 + 240_000L, 60_000L, 3714.0, 3720.0, 3710.0, 3718.0)
        )

        val locked = res.activeSignal!!
        assertEquals("SIG_CANON_LOCK", locked.id)
        assertEquals(Timeframe.M1, locked.executionTimeframe)
        assertEquals(3713.68, locked.entryPrice, 1e-6)
        assertEquals(3685.69, locked.stopLoss, 1e-6)
        assertEquals(3854.38, locked.tp1, 1e-6)
        assertEquals(3890.00, locked.tp2, 1e-6)
        assertEquals(3930.00, locked.tp3, 1e-6)
        assertEquals(SignalStatus.ACTIVE, locked.status)
    }

    @Test
    fun `bid ask spread rules and duplicate tick timestamp guard work accurately`() {
        val t0 = 1_750_000_000_000L
        val manager = SignalStateManager()
        // BUY signal: SL = 3685.69. Mid/Last is 3685.80, Ask is 3686.00, Bid is 3685.60 -> Bid triggers SL!
        manager.registerSignal(
            makeBuySignal(
                status = SignalStatus.ACTIVE,
                executionType = EntryExecutionType.MARKET_ENTRY,
                createdAtMs = t0,
                entryActivatedAtMs = t0
            )
        )
        // Duplicate/older timestamp <= t0 is ignored
        val staleTick = MarketExecutionTick(timestampMs = t0, price = 3680.0, bid = 3680.0, ask = 3680.3)
        assertEquals(SignalStatus.ACTIVE, manager.processTick("XAUUSD", staleTick)?.status)

        // Post-entry tick where Bid hits SL even though Ask > SL
        val spreadSlTick = MarketExecutionTick(timestampMs = t0 + 5_000L, price = 3685.80, bid = 3685.60, ask = 3686.00)
        val afterSpreadTick = manager.processTick("XAUUSD", spreadSlTick)
        assertEquals(SignalStatus.STOP_LOSS_HIT, afterSpreadTick?.status)
    }

    @Test
    fun `journal analytics and reconciliation separate conditional unverified and correct pre-entry false SL hits`() {
        val t0 = 1_750_000_000_000L
        val falsePreEntrySl = JournalEntry(
            id = "JRN_FALSE_SL",
            signalId = "SIG_FALSE_SL",
            symbol = "XAUUSD",
            direction = SignalDirection.BUY,
            wasExecuted = false,
            plannedEntry = 3713.68,
            actualEntry = null,
            stopLoss = 3685.69,
            tp1 = 3854.38,
            tp2 = 3890.00,
            tp3 = 3930.00,
            actualExitPrice = 3685.69,
            outcome = TradeOutcome.SL_HIT,
            riskRewardPlanned = 5.03,
            realizedRMultiple = -1.0,
            strategy = "SSL Sweep",
            score = 88,
            timeframe = "30m",
            analysisSnapshotSummary = "",
            notes = "",
            createdAtMs = t0,
            closedAtMs = t0 - 300_000L, // False timestamp before creation!
            entryActivatedAtMs = null,
            outcomeTimestampMs = t0 - 300_000L
        )
        val missingHistoryLegacy = falsePreEntrySl.copy(
            id = "JRN_LEGACY_NO_M1",
            signalId = "SIG_LEGACY_NO_M1",
            wasExecuted = true,
            actualEntry = 3713.68,
            closedAtMs = t0 + 120_000L,
            entryActivatedAtMs = null,
            outcomeTimestampMs = null
        )

        val reconciled = JournalRepository.reconcileJournalEntriesWithHistory(
            entries = listOf(falsePreEntrySl, missingHistoryLegacy),
            historicalM1BySymbol = emptyMap()
        )
        assertEquals(TradeOutcome.CONDITIONAL, reconciled[0].outcome)
        assertFalse(reconciled[0].wasExecuted)
        assertEquals(0.0, reconciled[0].realizedRMultiple, 1e-6)
        assertEquals(TradeOutcome.UNVERIFIED, reconciled[1].outcome)

        // Verify analytics calculator excludes CONDITIONAL, AMBIGUOUS, and UNVERIFIED from Win/Loss metrics
        val stats = JournalAnalyticsCalculator.computeStats(reconciled, ReportPeriod.ALL)
        assertEquals(2, stats.totalSignalsGenerated)
        assertEquals(1, stats.totalExecutedTrades)
        assertEquals(0, stats.completedTrades)
        assertEquals(1, stats.unverifiedOutcomes)
        assertEquals(0.0, stats.netRMultiple, 1e-6)
    }
}
