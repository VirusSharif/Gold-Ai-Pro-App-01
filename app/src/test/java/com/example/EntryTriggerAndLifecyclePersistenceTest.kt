package com.example

import com.example.data.local.ChartDrawingDao
import com.example.data.local.ChartDrawingEntity
import com.example.data.local.JournalDao
import com.example.data.local.JournalEntryEntity
import com.example.data.local.JournalRepository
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
import com.example.domain.model.TradeOutcome
import com.example.domain.model.TradeSignal
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

class EntryTriggerAndLifecyclePersistenceTest {

    private class InMemoryJournalDao : JournalDao {
        private val entries = linkedMapOf<String, JournalEntryEntity>()
        private val flow = MutableStateFlow<List<JournalEntryEntity>>(emptyList())

        private fun emit() {
            flow.value = entries.values.sortedByDescending { it.createdAtMs }
        }

        override fun observeAllEntries(): Flow<List<JournalEntryEntity>> = flow
        override suspend fun getAllEntriesOnce(): List<JournalEntryEntity> = flow.value
        override suspend fun findById(id: String): JournalEntryEntity? = entries[id]
        override suspend fun findBySignalId(signalId: String): JournalEntryEntity? =
            entries.values.firstOrNull { it.signalId == signalId }
        override suspend fun upsertEntry(entry: JournalEntryEntity) {
            entries[entry.id] = entry
            emit()
        }
        override suspend fun upsertAll(entries: List<JournalEntryEntity>) {
            entries.forEach { this.entries[it.id] = it }
            emit()
        }
        override suspend fun deleteById(id: String) {
            entries.remove(id)
            emit()
        }
        override suspend fun clearAll() {
            entries.clear()
            emit()
        }
    }

    private class InMemoryChartDrawingDao : ChartDrawingDao {
        private val flow = MutableStateFlow<List<ChartDrawingEntity>>(emptyList())
        override fun observeDrawings(symbol: String, timeframe: String): Flow<List<ChartDrawingEntity>> = flow.map { emptyList() }
        override suspend fun upsertDrawing(drawing: ChartDrawingEntity) {}
        override suspend fun deleteById(id: String) {}
        override suspend fun clearForSymbolTimeframe(symbol: String, timeframe: String) {}
    }

    @Test
    fun `saves and restores CONDITIONAL and ENTRY_TRIGGERED states across app restart then resumes execution`() = runTest {
        val dao = InMemoryJournalDao()
        val repoBeforeRestart = JournalRepository(dao, InMemoryChartDrawingDao())

        val t0 = 1_750_000_000_000L
        val original = TradeSignal(
            id = "SIG_PERSIST_BTC_01",
            setupSignature = "BTCUSDT_SELL_PERSIST_01",
            symbol = "BTCUSDT",
            direction = SignalDirection.SELL,
            classification = SignalClassification.CONDITIONAL_SELL,
            executionType = EntryExecutionType.CONDITIONAL_ENTRY,
            triggerMethod = EntryTriggerMethod.CANDLE_CLOSE_CONFIRMATION,
            entryDirectionMode = EntryDirectionMode.BREAKOUT_STOP,
            setupType = "BSL Sweep + Breakdown",
            entryPrice = 44178.53,
            stopLoss = 44223.21,
            tp1 = 44089.17,
            tp2 = 44044.49,
            tp3 = 43977.47,
            riskRewardTp1 = 2.0,
            riskRewardTp2 = 3.0,
            riskRewardTp3 = 4.5,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
            htfBias15m = MarketBias.BEARISH,
            mtfBias5m = MarketBias.BEARISH,
            ltfBias3m = MarketBias.BEARISH,
            liquiditySweepLevel = 44215.0,
            liquiditySweepLabel = "BSL @ 44215",
            marketStructureConfirmation = "Bearish MSS",
            fvgOrObInfo = "Bearish FVG",
            emaConfirmation = "Below EMA 20",
            rsiConfirmation = "RSI 41",
            fibConfluenceInfo = "0.618",
            validityConditions = "Close <= 44178.53",
            invalidationConditions = "Close >= 44223.21",
            scoreBreakdown = ScoreBreakdown.create6Factor(22, 18, 17, 13, 8, 8),
            status = SignalStatus.ENTRY_TRIGGERED,
            createdAtMs = t0,
            anchorTimeMs = t0,
            entryTriggeredAtMs = t0 + 15_000L,
            entryTriggerPrice = 44178.00,
            expiresAtMs = t0 + 4 * 60 * 60_000L,
            marketPriceAtCreation = 44195.00,
            statusExplanation = "Entry touched — awaiting bearish 1M close"
        )

        val saved = repoBeforeRestart.syncCanonicalSignal(original)
        assertNotNull(saved)
        assertEquals(TradeOutcome.ENTRY_TRIGGERED, saved!!.outcome)
        assertEquals(false, saved.wasExecuted)

        // Simulate app restart with a fresh JournalRepository + SignalStateManager reading from the same persisted DAO rows
        val repoAfterRestart = JournalRepository(dao, InMemoryChartDrawingDao())
        val restartedEntries = repoAfterRestart.getRestorableLifecycleSignalsOnce()
        assertEquals(1, restartedEntries.size)
        val restoredSignal = PaperTradeLifecycleEngine.toRestorableTradeSignal(restartedEntries.first())!!
        assertEquals(SignalStatus.ENTRY_TRIGGERED, restoredSignal.status)
        assertEquals(EntryTriggerMethod.CANDLE_CLOSE_CONFIRMATION, restoredSignal.triggerMethod)
        assertEquals(EntryDirectionMode.BREAKOUT_STOP, restoredSignal.entryDirectionMode)
        assertEquals(t0 + 15_000L, restoredSignal.entryTriggeredAtMs)
        assertTrue(restoredSignal.statusExplanation.contains("awaiting bearish 1M close"))

        val freshManager = SignalStateManager()
        freshManager.restoreSignals(listOf(restoredSignal))
        // Price below entry on tick alone doesn't bypass CANDLE_CLOSE_CONFIRMATION, then closed 1M candle executes
        val afterTick = freshManager.processTick(
            symbol = "BTCUSDT",
            tick = MarketExecutionTick(t0 + 25_000L, price = 44084.70, bid = 44084.70, ask = 44085.00),
            nowMs = t0 + 25_000L
        )!!
        assertEquals(SignalStatus.ENTRY_TRIGGERED, afterTick.status)

        val closedBar = Candle(
            openTimeMs = t0 + 20_000L,
            closeTimeMs = t0 + 79_999L,
            open = 44180.0,
            high = 44182.0,
            low = 44080.0,
            close = 44084.70,
            volume = 110.0,
            isClosed = true
        )
        val executed = freshManager.processExecutionCandle("BTCUSDT", closedBar, Timeframe.M1, nowMs = t0 + 80_000L)!!
        assertEquals(SignalStatus.ACTIVE, executed.status)
        val syncedAfterExec = repoAfterRestart.syncCanonicalSignal(executed)!!
        assertEquals(TradeOutcome.PENDING, syncedAfterExec.outcome)
        assertEquals(true, syncedAfterExec.wasExecuted)
    }
}
