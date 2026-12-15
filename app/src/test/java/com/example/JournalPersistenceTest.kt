package com.example

import com.example.data.local.ChartDrawingDao
import com.example.data.local.ChartDrawingEntity
import com.example.data.local.JournalDao
import com.example.data.local.JournalEntryEntity
import com.example.data.local.JournalRepository
import com.example.domain.model.EntryDirectionMode
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.EntryTriggerMethod
import com.example.domain.model.FinalTradeResult
import com.example.domain.model.JournalEntry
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
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.File
import java.io.IOException

class JournalPersistenceTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    /**
     * File-backed fake backing store simulating persistent SQLite table state across
     * JournalRepository recreations (app close / reopen) as well as simulated I/O failures.
     */
    private class PersistentBackingStore {
        val rows = linkedMapOf<String, JournalEntryEntity>()
        var failReads: Boolean = false
        var failWrites: Boolean = false
        var failDeletes: Boolean = false
    }

    private class StoreBackedJournalDao(
        private val store: PersistentBackingStore
    ) : JournalDao {
        private val updates = MutableStateFlow(snapshot())

        private fun snapshot(): List<JournalEntryEntity> =
            store.rows.values.sortedByDescending { it.createdAtMs }

        private fun notifyChanged() {
            updates.value = snapshot()
        }

        override fun observeAllEntries(): Flow<List<JournalEntryEntity>> = flow {
            if (store.failReads) throw IOException("Simulated SQLite read failure")
            updates.collect { emit(it) }
        }

        override suspend fun getAllEntriesOnce(): List<JournalEntryEntity> {
            if (store.failReads) throw IOException("Simulated SQLite read failure")
            return snapshot()
        }

        override suspend fun findById(id: String): JournalEntryEntity? {
            if (store.failReads) throw IOException("Simulated SQLite read failure")
            return store.rows[id]
        }

        override suspend fun findBySignalId(signalId: String): JournalEntryEntity? {
            if (store.failReads) throw IOException("Simulated SQLite read failure")
            return store.rows.values.firstOrNull { it.signalId == signalId }
        }

        override suspend fun upsertEntry(entry: JournalEntryEntity) {
            if (store.failWrites) throw IOException("Simulated disk full during upsert")
            store.rows[entry.id] = entry
            notifyChanged()
        }

        override suspend fun upsertAll(entries: List<JournalEntryEntity>) {
            if (store.failWrites) throw IOException("Simulated disk full during batch upsert")
            entries.forEach { store.rows[it.id] = it }
            notifyChanged()
        }

        override suspend fun deleteById(id: String) {
            if (store.failDeletes) throw IOException("Simulated SQLite delete failure")
            store.rows.remove(id)
            notifyChanged()
        }

        override suspend fun clearAll() {
            store.rows.clear()
            notifyChanged()
        }
    }

    private class NoOpChartDrawingDao : ChartDrawingDao {
        override fun observeDrawings(symbol: String, timeframe: String): Flow<List<ChartDrawingEntity>> =
            MutableStateFlow(emptyList())
        override suspend fun upsertDrawing(drawing: ChartDrawingEntity) {}
        override suspend fun deleteById(id: String) {}
        override suspend fun clearForSymbolTimeframe(symbol: String, timeframe: String) {}
    }

    private fun sampleManualEntry(
        id: String,
        symbol: String = "XAUUSD",
        direction: SignalDirection = SignalDirection.BUY,
        plannedEntry: Double = 3350.0,
        stopLoss: Double = 3340.0,
        tp1: Double = 3370.0,
        tp2: Double = 3380.0,
        tp3: Double = 3390.0,
        outcome: TradeOutcome = TradeOutcome.TP1_HIT,
        actualExit: Double? = 3370.0,
        notes: String = "London session sweep",
        createdAtMs: Long = 1_750_000_000_000L
    ): JournalEntry {
        val risk = kotlin.math.abs(plannedEntry - stopLoss).coerceAtLeast(1e-6)
        val rr = kotlin.math.abs(tp1 - plannedEntry) / risk
        return JournalEntry(
            id = id,
            signalId = null,
            symbol = symbol,
            direction = direction,
            wasExecuted = true,
            plannedEntry = plannedEntry,
            actualEntry = plannedEntry,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            actualExitPrice = actualExit,
            outcome = outcome,
            riskRewardPlanned = rr,
            realizedRMultiple = if (outcome == TradeOutcome.SL_HIT) -1.0 else rr,
            strategy = "Manual Entry",
            score = 85,
            timeframe = "15m",
            analysisSnapshotSummary = "SSL sweep + bullish displacement",
            notes = notes,
            createdAtMs = createdAtMs,
            closedAtMs = createdAtMs + 60_000L,
            entryActivatedAtMs = createdAtMs,
            outcomeTimestampMs = createdAtMs + 60_000L
        )
    }

    private fun sampleSignal(id: String, symbol: String, createdAtMs: Long): TradeSignal = TradeSignal(
        id = id,
        setupSignature = "${symbol}_SIG_$id",
        symbol = symbol,
        direction = SignalDirection.SELL,
        classification = SignalClassification.CONDITIONAL_SELL,
        executionType = EntryExecutionType.CONDITIONAL_ENTRY,
        triggerMethod = EntryTriggerMethod.CANDLE_CLOSE_CONFIRMATION,
        entryDirectionMode = EntryDirectionMode.BREAKOUT_STOP,
        setupType = "BSL Sweep + MSS",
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
        status = SignalStatus.CONDITIONAL,
        createdAtMs = createdAtMs,
        anchorTimeMs = createdAtMs,
        expiresAtMs = createdAtMs + 3_600_000L,
        marketPriceAtCreation = 44195.0,
        statusExplanation = "Awaiting entry trigger"
    )

    @Test
    fun `manual and signal trades persist across repository recreate and preserve all fields`() = runTest {
        val store = PersistentBackingStore()
        val mirror = File(tempFolder.root, "journal_permanent_store.json")

        val repo1 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        val entry1 = sampleManualEntry(
            id = "MAN_101",
            symbol = "XAUUSD",
            direction = SignalDirection.BUY,
            plannedEntry = 3350.0,
            stopLoss = 3340.0,
            tp1 = 3370.0,
            tp2 = 3380.0,
            tp3 = 3395.0,
            outcome = TradeOutcome.TP1_HIT,
            actualExit = 3370.0,
            notes = "NYC open long",
            createdAtMs = 1_750_000_001_000L
        )
        val saveResult = repo1.upsertJournalEntry(entry1)
        assertTrue(saveResult.isSuccess)
        assertTrue(mirror.exists() && mirror.length() > 0L)

        // Simulate closing and reopening the app with a brand new DAO/Repository pointing at the same storage
        val repo2 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        assertTrue(repo2.ensureInitializedAndRecover().isSuccess)
        val loaded = repo2.allJournalEntries.first()
        assertEquals(1, loaded.size)

        val restored = loaded.first()
        assertEquals("MAN_101", restored.id)
        assertEquals("XAUUSD", restored.symbol)
        assertEquals(SignalDirection.BUY, restored.direction)
        assertEquals(true, restored.wasExecuted)
        assertEquals(3350.0, restored.plannedEntry, 1e-6)
        assertEquals(3340.0, restored.stopLoss, 1e-6)
        assertEquals(3370.0, restored.tp1, 1e-6)
        assertEquals(3380.0, restored.tp2, 1e-6)
        assertEquals(3395.0, restored.tp3, 1e-6)
        assertEquals(3370.0, restored.actualExitPrice ?: 0.0, 1e-6)
        assertEquals(TradeOutcome.TP1_HIT, restored.outcome)
        assertEquals(2.0, restored.realizedRMultiple, 1e-6)
        assertEquals(200.0, restored.realizedPnlUsd, 1e-6)
        assertEquals(FinalTradeResult.PARTIAL, restored.finalResult)
        assertEquals("NYC open long", restored.notes)
    }

    @Test
    fun `adding new trades never overwrites previous trades and refresh prevents duplicates`() = runTest {
        val store = PersistentBackingStore()
        val mirror = File(tempFolder.root, "journal_permanent_store.json")
        val repo = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)

        val t0 = 1_750_000_100_000L
        assertTrue(repo.upsertJournalEntry(sampleManualEntry(id = "MAN_1", symbol = "XAUUSD", createdAtMs = t0)).isSuccess)
        assertTrue(repo.upsertJournalEntry(sampleManualEntry(id = "MAN_2", symbol = "EURUSD", plannedEntry = 1.1000, stopLoss = 1.0950, tp1 = 1.1100, tp2 = 1.1150, tp3 = 1.1200, actualExit = 1.0950, outcome = TradeOutcome.SL_HIT, createdAtMs = t0 + 10_000L)).isSuccess)

        val sig = sampleSignal(id = "SIG_BTC_1", symbol = "BTCUSDT", createdAtMs = t0 + 20_000L)
        val synced = repo.syncCanonicalSignal(sig)!!
        // Repeated refresh sync of the exact same signal must not create a duplicate row
        assertNotNull(repo.syncCanonicalSignal(sig))
        // Re-importing backup must preserve existing entries without duplicating signalId rows
        val json = repo.exportJsonBackup(repo.getAllEntriesOnce())
        val importRes = repo.importJsonBackup(json)
        assertTrue(importRes.isSuccess)

        // Reconciliation on refresh must not delete trades
        repo.reconcileMisclassifiedEntries(emptyMap())

        val reloadedRepo = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        val entries = reloadedRepo.getAllEntriesOnce()
        assertEquals(3, entries.size)
        assertEquals(setOf("MAN_1", "MAN_2", synced.id), entries.map { it.id }.toSet())
    }

    @Test
    fun `updating existing trade recalculates metrics persists across restart and survives reconciliation`() = runTest {
        val store = PersistentBackingStore()
        val mirror = File(tempFolder.root, "journal_permanent_store.json")
        val repo1 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)

        val t0 = 1_750_000_200_000L
        val sig = sampleSignal(id = "SIG_EDIT_1", symbol = "BTCUSDT", createdAtMs = t0)
        val created = repo1.syncCanonicalSignal(sig)!!
        assertEquals(TradeOutcome.CONDITIONAL, created.outcome)

        // User edits status to SL_HIT with updated note and exit price
        val edited = created.copy(
            wasExecuted = true,
            actualEntry = created.plannedEntry,
            outcome = TradeOutcome.SL_HIT,
            actualExitPrice = created.stopLoss,
            notes = "Closed manually at SL after FVG rejection"
        )
        val upsertResult = repo1.upsertJournalEntry(edited)
        assertTrue(upsertResult.isSuccess)
        val saved = upsertResult.getOrThrow()
        assertEquals(-1.0, saved.realizedRMultiple, 1e-6)
        assertEquals(-100.0, saved.realizedPnlUsd, 1e-6)
        assertEquals(FinalTradeResult.LOSS, saved.finalResult)
        assertNotNull(saved.entryActivatedAtMs)
        assertNotNull(saved.outcomeTimestampMs)
        assertNotNull(saved.closedAtMs)

        // Simulate app refresh/restart + historical reconciliation
        val repo2 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        repo2.reconcileMisclassifiedEntries(emptyMap())
        val loaded = repo2.getAllEntriesOnce()
        assertEquals(1, loaded.size)
        assertEquals(TradeOutcome.SL_HIT, loaded.first().outcome)
        assertEquals(-1.0, loaded.first().realizedRMultiple, 1e-6)
        assertEquals("Closed manually at SL after FVG rejection", loaded.first().notes)
    }

    @Test
    fun `deleting a trade removes it permanently without resurrecting on reload or wiping others`() = runTest {
        val store = PersistentBackingStore()
        val mirror = File(tempFolder.root, "journal_permanent_store.json")
        val repo1 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)

        repo1.upsertJournalEntry(sampleManualEntry(id = "KEEP_ME", symbol = "XAUUSD", createdAtMs = 1000L))
        repo1.upsertJournalEntry(sampleManualEntry(id = "DELETE_ME", symbol = "BTCUSDT", createdAtMs = 2000L))
        assertEquals(2, repo1.getAllEntriesOnce().size)

        val delRes = repo1.deleteJournalEntry("DELETE_ME")
        assertTrue(delRes.isSuccess)

        // Simulate app close & reopen
        val repo2 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        assertTrue(repo2.ensureInitializedAndRecover().isSuccess)
        val afterRestart = repo2.getAllEntriesOnce()
        assertEquals(1, afterRestart.size)
        assertEquals("KEEP_ME", afterRestart.first().id)

        // Delete last remaining entry and ensure mirror updates so it stays empty after reopen
        assertTrue(repo2.deleteJournalEntry("KEEP_ME").isSuccess)
        val repo3 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        assertTrue(repo3.ensureInitializedAndRecover().isSuccess)
        assertTrue(repo3.getAllEntriesOnce().isEmpty())
    }

    @Test
    fun `recovers persisted records from backup mirror if database table is empty after restart`() = runTest {
        val store = PersistentBackingStore()
        val mirror = File(tempFolder.root, "journal_permanent_store.json")
        val repo1 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)

        repo1.upsertJournalEntry(sampleManualEntry(id = "REC_1", symbol = "XAUUSD", notes = "Saved before wipe", createdAtMs = 10_000L))
        repo1.upsertJournalEntry(sampleManualEntry(id = "REC_2", symbol = "GBPUSD", plannedEntry = 1.27, stopLoss = 1.26, tp1 = 1.29, notes = "Second saved", createdAtMs = 20_000L))

        // Simulate database file reset / wiped table while app filesDir mirror survives
        store.rows.clear()

        val repo2 = JournalRepository(StoreBackedJournalDao(store), NoOpChartDrawingDao(), mirror)
        val recoveryResult = repo2.ensureInitializedAndRecover()
        assertTrue(recoveryResult.isSuccess)
        assertEquals(2, recoveryResult.getOrNull())

        val recovered = repo2.getAllEntriesOnce()
        assertEquals(2, recovered.size)
        assertEquals(setOf("REC_1", "REC_2"), recovered.map { it.id }.toSet())
        assertEquals("Saved before wipe", recovered.first { it.id == "REC_1" }.notes)
    }

    @Test
    fun `storage write delete and read failures report errors instead of failing silently`() = runTest {
        val store = PersistentBackingStore()
        val mirror = File(tempFolder.root, "journal_permanent_store.json")
        val dao = StoreBackedJournalDao(store)
        val repo = JournalRepository(dao, NoOpChartDrawingDao(), mirror)

        // First save one valid entry so mirror has valid persisted data
        assertTrue(repo.upsertJournalEntry(sampleManualEntry(id = "SAFE_1")).isSuccess)

        // 1. Write error surfaces failure + storageError message
        store.failWrites = true
        val failedWrite = repo.upsertJournalEntry(sampleManualEntry(id = "FAIL_2"))
        assertTrue(failedWrite.isFailure)
        assertNotNull(repo.storageError.value)
        assertTrue(repo.storageError.value!!.contains("Failed to save journal entry"))

        // Clear error and verify normal recovery
        repo.clearStorageError()
        assertNull(repo.storageError.value)
        store.failWrites = false

        // 2. Delete error surfaces failure + storageError message
        store.failDeletes = true
        val failedDelete = repo.deleteJournalEntry("SAFE_1")
        assertTrue(failedDelete.isFailure)
        assertNotNull(repo.storageError.value)
        assertTrue(repo.storageError.value!!.contains("Failed to delete journal entry"))
        store.failDeletes = false
        repo.clearStorageError()

        // 3. Read error on Flow falls back to atomic mirror and reports storageError
        store.failReads = true
        val fallbackEntries = repo.allJournalEntries.first()
        assertEquals(1, fallbackEntries.size)
        assertEquals("SAFE_1", fallbackEntries.first().id)
        assertNotNull(repo.storageError.value)
        assertFalse(repo.storageError.value.isNullOrBlank())
    }
}
