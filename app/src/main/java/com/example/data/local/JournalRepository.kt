package com.example.data.local

import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.PaperTradeLifecycleEngine
import com.example.domain.engine.SignalStateManager
import com.example.domain.model.Candle
import com.example.domain.model.ChartDrawing
import com.example.domain.model.DrawingToolType
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.FinalTradeResult
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketBias
import com.example.domain.model.PaperScreenshotEventType
import com.example.domain.model.PartialCloseEvent
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeOutcome
import com.example.domain.model.TradeProgressEvent
import com.example.domain.model.TradeScreenshotRecord
import com.example.domain.model.TradeSignal
import com.squareup.moshi.JsonAdapter
import com.squareup.moshi.Moshi
import com.squareup.moshi.Types
import com.squareup.moshi.kotlin.reflect.KotlinJsonAdapterFactory
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileOutputStream
import java.util.UUID

class JournalRepository(
    private val journalDao: JournalDao,
    private val drawingDao: ChartDrawingDao,
    private val backupFile: File? = null
) {
    private val syncMutex = Mutex()
    private val _storageError = MutableStateFlow<String?>(null)
    val storageError: StateFlow<String?> = _storageError.asStateFlow()

    fun clearStorageError() {
        _storageError.value = null
    }

    val allJournalEntries: Flow<List<JournalEntry>> = journalDao.observeAllEntries()
        .map { rows ->
            dedupeDomainEntries(rows.map { it.toDomain() })
        }
        .catch { e ->
            if (e is CancellationException) throw e
            _storageError.value = "Failed to load saved journal records: ${e.message ?: "database read error"}"
            val recovered = runCatching { loadMirrorEntitiesLocked().map { it.toDomain() } }.getOrDefault(emptyList())
            emit(dedupeDomainEntries(recovered))
        }

    fun observeDrawings(symbol: String, timeframe: String): Flow<List<ChartDrawing>> =
        drawingDao.observeDrawings(symbol, timeframe).map { list -> list.map { it.toDomain() } }

    /**
     * Ensures Room database is readable on app launch and automatically recovers journal records
     * from the durable atomic mirror file if the SQLite database was wiped or reset externally.
     */
    suspend fun ensureInitializedAndRecover(): Result<Int> = withContext(Dispatchers.IO) {
        syncMutex.withLock {
            try {
                val roomRows = journalDao.getAllEntriesOnce()
                if (roomRows.isEmpty() && backupFile != null && backupFile.exists() && backupFile.length() > 0L) {
                    val mirrored = dedupeEntities(loadMirrorEntitiesLocked())
                    if (mirrored.isNotEmpty()) {
                        journalDao.upsertAll(mirrored)
                        _storageError.value = null
                        return@withLock Result.success(mirrored.size)
                    }
                } else if (roomRows.isNotEmpty() && backupFile != null && (!backupFile.exists() || backupFile.length() == 0L)) {
                    persistMirrorLocked(roomRows)
                }
                _storageError.value = null
                Result.success(0)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _storageError.value = "Failed to initialize journal storage: ${e.message ?: "unknown error"}"
                Result.failure(e)
            }
        }
    }

    suspend fun getAllEntriesOnce(): List<JournalEntry> = withContext(Dispatchers.IO) {
        try {
            dedupeDomainEntries(journalDao.getAllEntriesOnce().map { it.toDomain() })
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            _storageError.value = "Unable to read journal records: ${e.message ?: "storage error"}"
            dedupeDomainEntries(loadMirrorEntitiesLocked().map { it.toDomain() })
        }
    }

    suspend fun getOpenPaperTradesOnce(): List<JournalEntry> =
        getAllEntriesOnce().filter { it.isStillOpenPaperTrade }

    suspend fun getRestorableLifecycleSignalsOnce(): List<JournalEntry> =
        getAllEntriesOnce().filter { it.isRestorableLifecycleSignal }

    suspend fun saveSignalSnapshot(signal: TradeSignal, markExecuted: Boolean = false) {
        syncCanonicalSignal(signal, markExecuted)
    }

    /**
     * Synchronizes a canonical TradeSignal lifecycle state into the Trading Journal
     * as a SINGLE permanent paper trade record (preventing duplicates across reconnects/ticks).
     */
    suspend fun syncCanonicalSignal(
        signal: TradeSignal,
        markExecuted: Boolean = false,
        allocationConfig: PaperTradeLifecycleEngine.PaperAllocationConfig = PaperTradeLifecycleEngine.PaperAllocationConfig(),
        candlesAfterEntry: List<Candle> = emptyList()
    ): JournalEntry? = withContext(Dispatchers.IO + NonCancellable) {
        syncMutex.withLock {
            try {
                val derivedId = "PT_${signal.id.removePrefix("SIG_")}"
                val bySignal = journalDao.findBySignalId(signal.id)?.toDomain()
                val idOccupant = if (bySignal == null) journalDao.findById(derivedId)?.toDomain() else null
                val existing = bySignal ?: idOccupant?.takeIf { it.signalId == null || it.signalId == signal.id }

                if (existing != null) {
                    if (existing.outcome == TradeOutcome.MANUALLY_CLOSED) {
                        return@withLock existing
                    }
                    val existingIsFinalTerminal = existing.outcome == TradeOutcome.TP3_HIT ||
                        existing.outcome == TradeOutcome.SL_HIT ||
                        existing.outcome == TradeOutcome.BREAKEVEN ||
                        existing.outcome == TradeOutcome.AMBIGUOUS ||
                        existing.outcome == TradeOutcome.UNVERIFIED ||
                        existing.outcome == TradeOutcome.INVALIDATED ||
                        existing.outcome == TradeOutcome.EXPIRED
                    if (existingIsFinalTerminal) {
                        return@withLock existing
                    }
                }

                val normalizedSignal = if (markExecuted && signal.entryActivatedAtMs == null && signal.status == SignalStatus.ACTIVE) {
                    signal.copy(
                        entryActivatedAtMs = signal.createdAtMs,
                        actualEntryPrice = signal.actualEntryPrice ?: signal.entryPrice
                    )
                } else {
                    signal
                }

                var synced = PaperTradeLifecycleEngine.synchronizePaperTrade(
                    signal = normalizedSignal,
                    existing = existing,
                    config = allocationConfig,
                    candlesAfterEntry = candlesAfterEntry
                )
                // Guard against primary key collision with an unrelated signal row
                if (existing == null && idOccupant != null && idOccupant.signalId != signal.id) {
                    synced = synced.copy(id = "${derivedId}_${UUID.randomUUID().toString().take(4)}")
                }

                journalDao.upsertEntry(synced.toEntity())
                persistMirrorFromDaoLocked()
                _storageError.value = null
                synced
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                _storageError.value = "Failed to auto-save trade ${signal.symbol}: ${e.message ?: "storage error"}"
                null
            }
        }
    }

    /**
     * Atomically attaches a chart screenshot to an existing paper trade record,
     * rejecting duplicate screenshots for the same (signalId, eventType).
     */
    suspend fun attachScreenshot(signalId: String, record: TradeScreenshotRecord): Boolean =
        withContext(Dispatchers.IO + NonCancellable) {
            syncMutex.withLock {
                try {
                    val existing = journalDao.findBySignalId(signalId)?.toDomain() ?: return@withLock false
                    if (existing.screenshots.any { it.eventType == record.eventType }) {
                        return@withLock false
                    }
                    val updated = existing.copy(
                        screenshots = (existing.screenshots + record).sortedBy { it.timestampMs }
                    )
                    journalDao.upsertEntry(updated.toEntity())
                    persistMirrorFromDaoLocked()
                    _storageError.value = null
                    true
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _storageError.value = "Failed to attach trade screenshot: ${e.message ?: "storage error"}"
                    false
                }
            }
        }

    /**
     * Audits existing journal records against verified 1M historical candles strictly after signal creation/activation.
     */
    suspend fun reconcileMisclassifiedEntries(historicalM1BySymbol: Map<String, List<Candle>>): Int =
        withContext(Dispatchers.IO) {
            syncMutex.withLock {
                try {
                    val current = journalDao.getAllEntriesOnce().map { it.toDomain() }
                    val updated = reconcileJournalEntriesWithHistory(current, historicalM1BySymbol)
                    val changed = updated.filterIndexed { index, item -> item != current[index] }
                    if (changed.isNotEmpty()) {
                        journalDao.upsertAll(changed.map { it.toEntity() })
                        persistMirrorFromDaoLocked()
                    }
                    changed.size
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _storageError.value = "Journal reconciliation warning: ${e.message ?: "storage error"}"
                    0
                }
            }
        }

    suspend fun upsertJournalEntry(entry: JournalEntry): Result<JournalEntry> =
        withContext(Dispatchers.IO + NonCancellable) {
            syncMutex.withLock {
                try {
                    val now = System.currentTimeMillis()
                    val existingBySig = entry.signalId?.let { journalDao.findBySignalId(it)?.toDomain() }
                    val targetId = existingBySig?.id ?: entry.id

                    val computedR = if (entry.partialCloses.isNotEmpty()) {
                        entry.partialCloses.sumOf { it.netR }
                    } else {
                        computeOutcomeR(
                            direction = entry.direction,
                            entryPrice = entry.actualEntry ?: entry.plannedEntry,
                            stopLoss = entry.stopLoss,
                            plannedRr = entry.riskRewardPlanned,
                            outcome = entry.outcome,
                            exitPrice = entry.actualExitPrice,
                            wasExecuted = entry.wasExecuted
                        )
                    }

                    val isOpenPartial = entry.wasExecuted &&
                        (entry.outcome == TradeOutcome.TP1_HIT || entry.outcome == TradeOutcome.TP2_HIT)
                    val finalClosedAt = when (entry.outcome) {
                        TradeOutcome.CONDITIONAL, TradeOutcome.ENTRY_TRIGGERED, TradeOutcome.PENDING -> null
                        TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT ->
                            if (!entry.wasExecuted || entry.remainingQtyPct == 0) (entry.closedAtMs ?: now) else null
                        else -> entry.closedAtMs ?: now
                    }
                    val finalOutcomeTs = when (entry.outcome) {
                        TradeOutcome.CONDITIONAL, TradeOutcome.ENTRY_TRIGGERED, TradeOutcome.PENDING -> entry.outcomeTimestampMs
                        else -> entry.outcomeTimestampMs ?: finalClosedAt ?: now
                    }
                    val finalActivatedAt = if (entry.wasExecuted) {
                        entry.entryActivatedAtMs ?: entry.createdAtMs
                    } else {
                        entry.entryActivatedAtMs
                    }
                    val finalRemainingPct = when {
                        !entry.wasExecuted -> 0
                        entry.outcome == TradeOutcome.PENDING -> 100
                        isOpenPartial -> entry.remainingQtyPct.takeIf { it > 0 } ?: 0
                        else -> 0
                    }
                    val riskUsd = entry.accountRiskUsd.takeIf { it.isFinite() && it > 0.0 } ?: 100.0
                    val safeNetR = sanitizeDouble(computedR, 0.0)
                    val safeGrossR = if (entry.partialCloses.isNotEmpty()) {
                        sanitizeDouble(entry.partialCloses.sumOf { it.grossR }, safeNetR)
                    } else {
                        safeNetR
                    }
                    val finalResult = deriveFinalResult(
                        outcome = entry.outcome,
                        tp1Hit = entry.tp1Hit || entry.outcome == TradeOutcome.TP1_HIT,
                        tp2Hit = entry.tp2Hit || entry.outcome == TradeOutcome.TP2_HIT,
                        realizedRMultiple = safeNetR
                    )
                    val verificationNote = if (entry.signalId != null && entry.outcomeVerificationNote.isNullOrBlank()) {
                        "Manually updated in Journal"
                    } else {
                        entry.outcomeVerificationNote
                    }

                    val normalized = entry.copy(
                        id = targetId,
                        realizedRMultiple = safeNetR,
                        grossRMultiple = safeGrossR,
                        accountRiskUsd = riskUsd,
                        realizedPnlUsd = safeNetR * riskUsd,
                        remainingQtyPct = finalRemainingPct,
                        finalResult = finalResult,
                        entryActivatedAtMs = finalActivatedAt,
                        outcomeTimestampMs = finalOutcomeTs,
                        closedAtMs = finalClosedAt,
                        outcomeVerificationNote = verificationNote
                    )

                    journalDao.upsertEntry(normalized.toEntity())
                    persistMirrorFromDaoLocked()
                    _storageError.value = null
                    Result.success(normalized)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _storageError.value = "Failed to save journal entry (${entry.symbol}): ${e.message ?: "storage error"}"
                    Result.failure(e)
                }
            }
        }

    suspend fun deleteJournalEntry(id: String): Result<Unit> =
        withContext(Dispatchers.IO + NonCancellable) {
            syncMutex.withLock {
                try {
                    journalDao.deleteById(id)
                    persistMirrorFromDaoLocked()
                    _storageError.value = null
                    Result.success(Unit)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _storageError.value = "Failed to delete journal entry: ${e.message ?: "storage error"}"
                    Result.failure(e)
                }
            }
        }

    suspend fun saveDrawing(drawing: ChartDrawing) = withContext(Dispatchers.IO + NonCancellable) {
        drawingDao.upsertDrawing(drawing.toEntity())
    }

    suspend fun deleteDrawing(id: String) = withContext(Dispatchers.IO + NonCancellable) {
        drawingDao.deleteById(id)
    }

    suspend fun clearDrawings(symbol: String, timeframe: String) = withContext(Dispatchers.IO + NonCancellable) {
        drawingDao.clearForSymbolTimeframe(symbol, timeframe)
    }

    fun exportJsonBackup(entries: List<JournalEntry>): String {
        val safeEntities = dedupeEntities(entries.map { sanitizeEntity(it.toEntity()) })
        val payload = JournalBackupPayload(
            app = "Gold AI Pro",
            version = 3,
            exportedAtMs = System.currentTimeMillis(),
            entries = safeEntities
        )
        return backupPayloadAdapter.toJson(payload)
    }

    suspend fun importJsonBackup(jsonText: String): Result<Int> =
        withContext(Dispatchers.IO + NonCancellable) {
            syncMutex.withLock {
                try {
                    val parsed = parseJsonBackupEntities(jsonText)
                    val existingBySignal = journalDao.getAllEntriesOnce()
                        .mapNotNull { row -> row.signalId?.let { it to row.id } }
                        .toMap()

                    val remapped = parsed.map { entity ->
                        val existingId = entity.signalId?.let { existingBySignal[it] }
                        if (existingId != null) entity.copy(id = existingId) else entity
                    }
                    val deduped = dedupeEntities(remapped)
                    if (deduped.isNotEmpty()) {
                        journalDao.upsertAll(deduped)
                        persistMirrorFromDaoLocked()
                    }
                    _storageError.value = null
                    Result.success(deduped.size)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    _storageError.value = "Failed to restore journal backup: ${e.message ?: "invalid backup"}"
                    Result.failure(e)
                }
            }
        }

    private suspend fun persistMirrorFromDaoLocked() {
        if (backupFile == null) return
        val currentRows = journalDao.getAllEntriesOnce()
        persistMirrorLocked(currentRows)
    }

    private fun persistMirrorLocked(rows: List<JournalEntryEntity>) {
        val target = backupFile ?: return
        try {
            target.parentFile?.mkdirs()
            val safeEntities = dedupeEntities(rows.map { sanitizeEntity(it) })
            val json = backupPayloadAdapter.toJson(
                JournalBackupPayload(
                    app = "Gold AI Pro",
                    version = 3,
                    exportedAtMs = System.currentTimeMillis(),
                    entries = safeEntities
                )
            )

            val tmpFile = File(target.parentFile, "${target.name}.tmp")
            FileOutputStream(tmpFile).use { fos ->
                fos.write(json.toByteArray(Charsets.UTF_8))
                fos.flush()
                runCatching { fos.fd.sync() }
            }
            if (!tmpFile.renameTo(target)) {
                tmpFile.copyTo(target, overwrite = true)
                tmpFile.delete()
            }
        } catch (e: Exception) {
            // Do not mask primary DB save, but surface warning cleanly if backup write fails
            if (_storageError.value == null) {
                _storageError.value = "Warning: backup mirror write failed (${e.message ?: "I/O error"})"
            }
        }
    }

    private fun loadMirrorEntitiesLocked(): List<JournalEntryEntity> {
        val target = backupFile ?: return emptyList()
        if (!target.exists() || target.length() == 0L) return emptyList()
        return runCatching {
            parseJsonBackupEntities(target.readText(Charsets.UTF_8))
        }.getOrElse { emptyList() }
    }

    private fun parseJsonBackupEntities(jsonText: String): List<JournalEntryEntity> {
        val payload = backupPayloadAdapter.fromJson(jsonText)
            ?: throw IllegalArgumentException("Empty journal backup payload")
        return payload.entries.map { sanitizeEntity(it) }
    }

    private fun JournalEntryEntity.toDomain(): JournalEntry {
        val parsedOutcome = TradeOutcome.entries.firstOrNull { it.name == outcome } ?: TradeOutcome.PENDING
        val parsedResult = FinalTradeResult.entries.firstOrNull { it.name == finalResult }
            ?: deriveFinalResult(parsedOutcome, tp1Hit, tp2Hit, realizedRMultiple)
        return JournalEntry(
            id = id,
            signalId = signalId,
            symbol = symbol,
            direction = SignalDirection.entries.firstOrNull { it.name == direction } ?: SignalDirection.BUY,
            wasExecuted = wasExecuted,
            plannedEntry = plannedEntry,
            actualEntry = actualEntry,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            actualExitPrice = actualExitPrice,
            outcome = parsedOutcome,
            riskRewardPlanned = riskRewardPlanned,
            realizedRMultiple = realizedRMultiple,
            strategy = strategy,
            score = score,
            timeframe = timeframe,
            analysisSnapshotSummary = analysisSnapshotSummary,
            notes = notes,
            createdAtMs = createdAtMs,
            closedAtMs = closedAtMs,
            entryActivatedAtMs = entryActivatedAtMs,
            outcomeTimestampMs = outcomeTimestampMs,
            outcomeVerificationNote = outcomeVerificationNote,
            tp1Hit = tp1Hit,
            tp1HitPrice = tp1HitPrice,
            tp1HitAtMs = tp1HitAtMs,
            tp2Hit = tp2Hit,
            tp2HitPrice = tp2HitPrice,
            tp2HitAtMs = tp2HitAtMs,
            tp3Hit = tp3Hit,
            tp3HitPrice = tp3HitPrice,
            tp3HitAtMs = tp3HitAtMs,
            slHit = slHit,
            slHitPrice = slHitPrice,
            slHitAtMs = slHitAtMs,
            allocationTp1Pct = allocationTp1Pct,
            allocationTp2Pct = allocationTp2Pct,
            allocationTp3Pct = allocationTp3Pct,
            remainingQtyPct = remainingQtyPct,
            grossRMultiple = grossRMultiple,
            tradingCostR = tradingCostR,
            tradingCostUsd = tradingCostUsd,
            accountRiskUsd = accountRiskUsd,
            realizedPnlUsd = realizedPnlUsd,
            finalResult = parsedResult,
            executionSpread = executionSpread,
            executionSlippage = executionSlippage,
            atrAtEntry = atrAtEntry,
            htfBiasSnapshot = htfBiasSnapshot,
            entryReasoning = entryReasoning,
            tpSuccessAnalysis = tpSuccessAnalysis,
            slFailureAnalysis = slFailureAnalysis,
            screenshots = decodeScreenshots(screenshotsJson),
            partialCloses = decodePartialCloses(partialClosesJson),
            progressEvents = decodeProgressEvents(progressEventsJson),
            signalMetaJson = signalMetaJson
        )
    }

    private fun JournalEntry.toEntity() = JournalEntryEntity(
        id = id,
        signalId = signalId,
        symbol = symbol,
        direction = direction.name,
        wasExecuted = wasExecuted,
        plannedEntry = sanitizeDouble(plannedEntry, 0.0),
        actualEntry = actualEntry?.takeIf { it.isFinite() },
        stopLoss = sanitizeDouble(stopLoss, 0.0),
        tp1 = sanitizeDouble(tp1, 0.0),
        tp2 = sanitizeDouble(tp2, 0.0),
        tp3 = sanitizeDouble(tp3, 0.0),
        actualExitPrice = actualExitPrice?.takeIf { it.isFinite() },
        outcome = outcome.name,
        riskRewardPlanned = sanitizeDouble(riskRewardPlanned, 0.0),
        realizedRMultiple = sanitizeDouble(realizedRMultiple, 0.0),
        strategy = strategy,
        score = score,
        timeframe = timeframe,
        analysisSnapshotSummary = analysisSnapshotSummary,
        notes = notes,
        createdAtMs = createdAtMs,
        closedAtMs = closedAtMs,
        entryActivatedAtMs = entryActivatedAtMs,
        outcomeTimestampMs = outcomeTimestampMs,
        outcomeVerificationNote = outcomeVerificationNote,
        tp1Hit = tp1Hit,
        tp1HitPrice = tp1HitPrice?.takeIf { it.isFinite() },
        tp1HitAtMs = tp1HitAtMs,
        tp2Hit = tp2Hit,
        tp2HitPrice = tp2HitPrice?.takeIf { it.isFinite() },
        tp2HitAtMs = tp2HitAtMs,
        tp3Hit = tp3Hit,
        tp3HitPrice = tp3HitPrice?.takeIf { it.isFinite() },
        tp3HitAtMs = tp3HitAtMs,
        slHit = slHit,
        slHitPrice = slHitPrice?.takeIf { it.isFinite() },
        slHitAtMs = slHitAtMs,
        allocationTp1Pct = allocationTp1Pct,
        allocationTp2Pct = allocationTp2Pct,
        allocationTp3Pct = allocationTp3Pct,
        remainingQtyPct = remainingQtyPct,
        grossRMultiple = sanitizeDouble(grossRMultiple, 0.0),
        tradingCostR = sanitizeDouble(tradingCostR, 0.0),
        tradingCostUsd = sanitizeDouble(tradingCostUsd, 0.0),
        accountRiskUsd = sanitizeDouble(accountRiskUsd, 100.0),
        realizedPnlUsd = sanitizeDouble(realizedPnlUsd, 0.0),
        finalResult = finalResult.name,
        executionSpread = sanitizeDouble(executionSpread, 0.0),
        executionSlippage = sanitizeDouble(executionSlippage, 0.0),
        atrAtEntry = sanitizeDouble(atrAtEntry, 0.0),
        htfBiasSnapshot = htfBiasSnapshot,
        entryReasoning = entryReasoning,
        tpSuccessAnalysis = tpSuccessAnalysis,
        slFailureAnalysis = slFailureAnalysis,
        screenshotsJson = encodeScreenshots(screenshots),
        partialClosesJson = encodePartialCloses(partialCloses),
        progressEventsJson = encodeProgressEvents(progressEvents),
        signalMetaJson = signalMetaJson
    )

    private fun ChartDrawingEntity.toDomain() = ChartDrawing(
        id = id,
        symbol = symbol,
        timeframe = timeframe,
        toolType = DrawingToolType.entries.firstOrNull { it.name == toolType } ?: DrawingToolType.HORIZONTAL_LINE,
        time1Ms = time1Ms,
        price1 = price1,
        time2Ms = time2Ms,
        price2 = price2,
        price3 = price3,
        label = label,
        colorHex = colorHex,
        createdAtMs = createdAtMs
    )

    private fun ChartDrawing.toEntity() = ChartDrawingEntity(
        id = id,
        symbol = symbol,
        timeframe = timeframe,
        toolType = toolType.name,
        time1Ms = time1Ms,
        price1 = price1,
        time2Ms = time2Ms,
        price2 = price2,
        price3 = price3,
        label = label,
        colorHex = colorHex,
        createdAtMs = createdAtMs
    )

    companion object {
        private data class JournalBackupPayload(
            val app: String = "Gold AI Pro",
            val version: Int = 3,
            val exportedAtMs: Long = 0L,
            val entries: List<JournalEntryEntity> = emptyList()
        )

        private val moshi: Moshi by lazy {
            Moshi.Builder().addLast(KotlinJsonAdapterFactory()).build()
        }
        private val backupPayloadAdapter: JsonAdapter<JournalBackupPayload> by lazy {
            moshi.adapter(JournalBackupPayload::class.java).indent("  ")
        }
        private val screenshotsAdapter: JsonAdapter<List<TradeScreenshotRecord>> by lazy {
            moshi.adapter(Types.newParameterizedType(List::class.java, TradeScreenshotRecord::class.java))
        }
        private val partialClosesAdapter: JsonAdapter<List<PartialCloseEvent>> by lazy {
            moshi.adapter(Types.newParameterizedType(List::class.java, PartialCloseEvent::class.java))
        }
        private val progressEventsAdapter: JsonAdapter<List<TradeProgressEvent>> by lazy {
            moshi.adapter(Types.newParameterizedType(List::class.java, TradeProgressEvent::class.java))
        }

        fun mapSignalStatusToOutcome(status: SignalStatus): TradeOutcome =
            PaperTradeLifecycleEngine.mapSignalStatusToOutcome(status)

        private fun sanitizeDouble(value: Double, fallback: Double): Double =
            if (value.isFinite()) value else fallback

        private fun sanitizeEntity(e: JournalEntryEntity): JournalEntryEntity = e.copy(
            plannedEntry = sanitizeDouble(e.plannedEntry, 0.0),
            actualEntry = e.actualEntry?.takeIf { it.isFinite() },
            stopLoss = sanitizeDouble(e.stopLoss, 0.0),
            tp1 = sanitizeDouble(e.tp1, 0.0),
            tp2 = sanitizeDouble(e.tp2, 0.0),
            tp3 = sanitizeDouble(e.tp3, 0.0),
            actualExitPrice = e.actualExitPrice?.takeIf { it.isFinite() },
            riskRewardPlanned = sanitizeDouble(e.riskRewardPlanned, 0.0),
            realizedRMultiple = sanitizeDouble(e.realizedRMultiple, 0.0),
            tp1HitPrice = e.tp1HitPrice?.takeIf { it.isFinite() },
            tp2HitPrice = e.tp2HitPrice?.takeIf { it.isFinite() },
            tp3HitPrice = e.tp3HitPrice?.takeIf { it.isFinite() },
            slHitPrice = e.slHitPrice?.takeIf { it.isFinite() },
            grossRMultiple = sanitizeDouble(e.grossRMultiple, e.realizedRMultiple),
            tradingCostR = sanitizeDouble(e.tradingCostR, 0.0),
            tradingCostUsd = sanitizeDouble(e.tradingCostUsd, 0.0),
            accountRiskUsd = sanitizeDouble(e.accountRiskUsd, 100.0),
            realizedPnlUsd = sanitizeDouble(e.realizedPnlUsd, 0.0),
            executionSpread = sanitizeDouble(e.executionSpread, 0.0),
            executionSlippage = sanitizeDouble(e.executionSlippage, 0.0),
            atrAtEntry = sanitizeDouble(e.atrAtEntry, 0.0)
        )

        private fun dedupeDomainEntries(entries: List<JournalEntry>): List<JournalEntry> =
            entries
                .distinctBy { it.id }
                .distinctBy { it.signalId ?: it.id }
                .sortedByDescending { it.createdAtMs }

        private fun dedupeEntities(entries: List<JournalEntryEntity>): List<JournalEntryEntity> =
            entries
                .distinctBy { it.id }
                .distinctBy { it.signalId ?: it.id }
                .sortedByDescending { it.createdAtMs }

        private fun deriveFinalResult(
            outcome: TradeOutcome,
            tp1Hit: Boolean,
            tp2Hit: Boolean,
            realizedRMultiple: Double
        ): FinalTradeResult = when (outcome) {
            TradeOutcome.PENDING, TradeOutcome.CONDITIONAL, TradeOutcome.ENTRY_TRIGGERED -> FinalTradeResult.OPEN
            TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT -> FinalTradeResult.PARTIAL
            TradeOutcome.TP3_HIT -> FinalTradeResult.WIN
            TradeOutcome.SL_HIT -> if (tp1Hit || tp2Hit) {
                when {
                    realizedRMultiple > 0.05 -> FinalTradeResult.WIN
                    realizedRMultiple < -0.05 -> FinalTradeResult.LOSS
                    else -> FinalTradeResult.BREAKEVEN
                }
            } else FinalTradeResult.LOSS
            TradeOutcome.BREAKEVEN -> if (realizedRMultiple > 0.05) FinalTradeResult.WIN else FinalTradeResult.BREAKEVEN
            TradeOutcome.MANUALLY_CLOSED -> when {
                realizedRMultiple > 0.05 -> FinalTradeResult.WIN
                realizedRMultiple < -0.05 -> FinalTradeResult.LOSS
                else -> FinalTradeResult.BREAKEVEN
            }
            TradeOutcome.AMBIGUOUS -> FinalTradeResult.AMBIGUOUS
            TradeOutcome.UNVERIFIED -> FinalTradeResult.UNVERIFIED
            TradeOutcome.INVALIDATED -> FinalTradeResult.INVALIDATED
            TradeOutcome.EXPIRED -> FinalTradeResult.EXPIRED
        }

        private fun encodeScreenshots(list: List<TradeScreenshotRecord>): String {
            if (list.isEmpty()) return "[]"
            return runCatching { screenshotsAdapter.toJson(list) }.getOrDefault("[]")
        }

        private fun decodeScreenshots(raw: String): List<TradeScreenshotRecord> {
            if (raw.isBlank() || raw == "[]") return emptyList()
            return runCatching { screenshotsAdapter.fromJson(raw).orEmpty() }.getOrDefault(emptyList())
        }

        private fun encodePartialCloses(list: List<PartialCloseEvent>): String {
            if (list.isEmpty()) return "[]"
            return runCatching { partialClosesAdapter.toJson(list) }.getOrDefault("[]")
        }

        private fun decodePartialCloses(raw: String): List<PartialCloseEvent> {
            if (raw.isBlank() || raw == "[]") return emptyList()
            return runCatching { partialClosesAdapter.fromJson(raw).orEmpty() }.getOrDefault(emptyList())
        }

        private fun encodeProgressEvents(list: List<TradeProgressEvent>): String {
            if (list.isEmpty()) return "[]"
            return runCatching { progressEventsAdapter.toJson(list) }.getOrDefault("[]")
        }

        private fun decodeProgressEvents(raw: String): List<TradeProgressEvent> {
            if (raw.isBlank() || raw == "[]") return emptyList()
            return runCatching { progressEventsAdapter.fromJson(raw).orEmpty() }.getOrDefault(emptyList())
        }

        private fun computeOutcomeR(
            direction: SignalDirection,
            entryPrice: Double,
            stopLoss: Double,
            plannedRr: Double,
            outcome: TradeOutcome,
            exitPrice: Double?,
            wasExecuted: Boolean
        ): Double {
            if (!wasExecuted ||
                outcome == TradeOutcome.CONDITIONAL ||
                outcome == TradeOutcome.ENTRY_TRIGGERED ||
                outcome == TradeOutcome.PENDING ||
                outcome == TradeOutcome.AMBIGUOUS ||
                outcome == TradeOutcome.UNVERIFIED ||
                outcome == TradeOutcome.INVALIDATED ||
                outcome == TradeOutcome.EXPIRED
            ) {
                return 0.0
            }
            if (exitPrice != null) {
                return JournalAnalyticsCalculator.calculateRealizedRMultiple(
                    direction = direction,
                    entryPrice = entryPrice,
                    stopLoss = stopLoss,
                    exitPrice = exitPrice
                )
            }
            return when (outcome) {
                TradeOutcome.TP1_HIT -> plannedRr
                TradeOutcome.TP2_HIT -> plannedRr * 1.6
                TradeOutcome.TP3_HIT -> plannedRr * 2.4
                TradeOutcome.SL_HIT -> -1.0
                TradeOutcome.BREAKEVEN -> 0.0
                else -> 0.0
            }
        }

        /**
         * Pure reconciliation helper used both by Room repository and unit tests.
         * Audits historical signal-linked rows for pre-entry false SL/TP hits or missing 1M history.
         */
        fun reconcileJournalEntriesWithHistory(
            entries: List<JournalEntry>,
            historicalM1BySymbol: Map<String, List<Candle>>
        ): List<JournalEntry> {
            return entries.map { entry ->
                val isManualOverride = entry.outcomeVerificationNote?.startsWith("Manually", ignoreCase = true) == true
                val isAutoSignalRow = entry.signalId != null && !isManualOverride
                val needsOutcomeAudit = isAutoSignalRow && (
                    entry.outcome == TradeOutcome.SL_HIT ||
                        entry.outcome == TradeOutcome.TP1_HIT ||
                        entry.outcome == TradeOutcome.TP2_HIT ||
                        entry.outcome == TradeOutcome.TP3_HIT
                    )
                if (!needsOutcomeAudit) return@map entry

                val effectiveActivationRef = entry.entryActivatedAtMs ?: entry.createdAtMs
                // Case 1: Outcome timestamp is explicitly before or at entry activation -> pre-entry false classification!
                if (entry.outcomeTimestampMs != null && entry.outcomeTimestampMs <= effectiveActivationRef) {
                    val hasActivation = entry.entryActivatedAtMs != null && entry.wasExecuted
                    return@map entry.copy(
                        wasExecuted = hasActivation,
                        outcome = if (hasActivation) TradeOutcome.PENDING else TradeOutcome.CONDITIONAL,
                        actualExitPrice = null,
                        realizedRMultiple = 0.0,
                        closedAtMs = null,
                        outcomeTimestampMs = null,
                        outcomeVerificationNote = "Corrected: prior ${entry.outcome.label} occurred before entry activation"
                    )
                }

                // Case 2: Legacy row missing verification metadata (entryActivatedAtMs or outcomeTimestampMs null)
                if (entry.entryActivatedAtMs == null || entry.outcomeTimestampMs == null) {
                    val m1Bars = historicalM1BySymbol[entry.symbol]
                        .orEmpty()
                        .filter { it.openTimeMs >= entry.createdAtMs }
                        .sortedBy { it.openTimeMs }

                    if (m1Bars.isEmpty()) {
                        return@map entry.copy(
                            outcome = TradeOutcome.UNVERIFIED,
                            realizedRMultiple = 0.0,
                            outcomeVerificationNote = "Legacy outcome unverified: 1M post-entry history unavailable"
                        )
                    }

                    val replaySignal = TradeSignal(
                        id = entry.signalId,
                        setupSignature = "RECON_${entry.id}",
                        symbol = entry.symbol,
                        direction = entry.direction,
                        classification = if (entry.direction == SignalDirection.BUY) {
                            SignalClassification.CONFIRMED_BUY
                        } else {
                            SignalClassification.CONFIRMED_SELL
                        },
                        executionType = if (entry.wasExecuted) EntryExecutionType.MARKET_ENTRY else EntryExecutionType.CONDITIONAL_ENTRY,
                        setupType = entry.strategy,
                        entryPrice = entry.actualEntry ?: entry.plannedEntry,
                        stopLoss = entry.stopLoss,
                        tp1 = entry.tp1,
                        tp2 = entry.tp2,
                        tp3 = entry.tp3,
                        riskRewardTp1 = entry.riskRewardPlanned,
                        riskRewardTp2 = entry.riskRewardPlanned * 1.6,
                        riskRewardTp3 = entry.riskRewardPlanned * 2.4,
                        analysisTimeframe = Timeframe.M1,
                        executionTimeframe = Timeframe.M1,
                        htfBias15m = MarketBias.NEUTRAL,
                        mtfBias5m = MarketBias.NEUTRAL,
                        ltfBias3m = MarketBias.NEUTRAL,
                        liquiditySweepLevel = null,
                        liquiditySweepLabel = "",
                        marketStructureConfirmation = "",
                        fvgOrObInfo = "",
                        emaConfirmation = "",
                        rsiConfirmation = "",
                        fibConfluenceInfo = "",
                        validityConditions = "",
                        invalidationConditions = "",
                        scoreBreakdown = ScoreBreakdown(entry.score.coerceAtMost(30), 0, 0, 0, 0, 0, 0, 0),
                        status = if (entry.wasExecuted) SignalStatus.ACTIVE else SignalStatus.CONDITIONAL,
                        createdAtMs = entry.createdAtMs,
                        anchorTimeMs = entry.createdAtMs,
                        entryActivatedAtMs = if (entry.wasExecuted) entry.createdAtMs else null,
                        actualEntryPrice = if (entry.wasExecuted) (entry.actualEntry ?: entry.plannedEntry) else null,
                        expiresAtMs = entry.createdAtMs + 4 * 60 * 60_000L
                    )

                    val mgr = SignalStateManager()
                    mgr.registerSignal(replaySignal)
                    var verified = replaySignal
                    for (bar in m1Bars) {
                        verified = mgr.processExecutionCandle(entry.symbol, bar, Timeframe.M1) ?: verified
                        if (verified.status.isTerminalOutcome) break
                    }

                    val verifiedOutcome = mapSignalStatusToOutcome(verified.status)
                    val verifiedExecuted = verified.status.isActivatedTrade && verified.entryActivatedAtMs != null
                    val verifiedEntry = if (verifiedExecuted) (verified.actualEntryPrice ?: entry.plannedEntry) else null
                    val verifiedR = computeOutcomeR(
                        direction = entry.direction,
                        entryPrice = verifiedEntry ?: entry.plannedEntry,
                        stopLoss = entry.stopLoss,
                        plannedRr = entry.riskRewardPlanned,
                        outcome = verifiedOutcome,
                        exitPrice = verified.outcomePrice,
                        wasExecuted = verifiedExecuted
                    )
                    return@map entry.copy(
                        wasExecuted = verifiedExecuted,
                        actualEntry = verifiedEntry,
                        actualExitPrice = verified.outcomePrice,
                        outcome = verifiedOutcome,
                        realizedRMultiple = verifiedR,
                        closedAtMs = if (verifiedOutcome != TradeOutcome.CONDITIONAL && verifiedOutcome != TradeOutcome.PENDING) {
                            verified.outcomeTimestampMs
                        } else null,
                        entryActivatedAtMs = verified.entryActivatedAtMs,
                        outcomeTimestampMs = verified.outcomeTimestampMs,
                        outcomeVerificationNote = "Reconciled via 1M post-entry verification"
                    )
                }

                entry
            }
        }
    }
}
