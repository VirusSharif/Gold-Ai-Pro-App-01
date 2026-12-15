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
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.json.JSONArray
import org.json.JSONObject

class JournalRepository(
    private val journalDao: JournalDao,
    private val drawingDao: ChartDrawingDao
) {
    private val syncMutex = Mutex()

    val allJournalEntries: Flow<List<JournalEntry>> = journalDao.observeAllEntries().map { rows ->
        rows.map { it.toDomain() }
    }

    fun observeDrawings(symbol: String, timeframe: String): Flow<List<ChartDrawing>> =
        drawingDao.observeDrawings(symbol, timeframe).map { list -> list.map { it.toDomain() } }

    suspend fun getOpenPaperTradesOnce(): List<JournalEntry> =
        journalDao.getAllEntriesOnce()
            .map { it.toDomain() }
            .filter { it.isStillOpenPaperTrade }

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
    ): JournalEntry? = syncMutex.withLock {
        val existing = journalDao.findBySignalId(signal.id)?.toDomain()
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

        val synced = PaperTradeLifecycleEngine.synchronizePaperTrade(
            signal = normalizedSignal,
            existing = existing,
            config = allocationConfig,
            candlesAfterEntry = candlesAfterEntry
        )
        journalDao.upsertEntry(synced.toEntity())
        synced
    }

    /**
     * Atomically attaches a chart screenshot to an existing paper trade record,
     * rejecting duplicate screenshots for the same (signalId, eventType).
     */
    suspend fun attachScreenshot(signalId: String, record: TradeScreenshotRecord): Boolean = syncMutex.withLock {
        val existing = journalDao.findBySignalId(signalId)?.toDomain() ?: return@withLock false
        if (existing.screenshots.any { it.eventType == record.eventType }) {
            return@withLock false
        }
        val updated = existing.copy(
            screenshots = (existing.screenshots + record).sortedBy { it.timestampMs }
        )
        journalDao.upsertEntry(updated.toEntity())
        true
    }

    /**
     * Audits existing journal records against verified 1M historical candles strictly after signal creation/activation.
     */
    suspend fun reconcileMisclassifiedEntries(historicalM1BySymbol: Map<String, List<Candle>>): Int {
        val current = journalDao.getAllEntriesOnce().map { it.toDomain() }
        val updated = reconcileJournalEntriesWithHistory(current, historicalM1BySymbol)
        val changed = updated.filterIndexed { index, item -> item != current[index] }
        if (changed.isNotEmpty()) {
            journalDao.upsertAll(changed.map { it.toEntity() })
        }
        return changed.size
    }

    suspend fun upsertJournalEntry(entry: JournalEntry) {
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
        val finalClosedAt = when (entry.outcome) {
            TradeOutcome.CONDITIONAL, TradeOutcome.PENDING -> null
            TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT -> if (entry.remainingQtyPct == 0) (entry.closedAtMs ?: System.currentTimeMillis()) else null
            else -> entry.closedAtMs ?: System.currentTimeMillis()
        }

        journalDao.upsertEntry(
            entry.copy(
                realizedRMultiple = computedR,
                closedAtMs = finalClosedAt
            ).toEntity()
        )
    }

    suspend fun deleteJournalEntry(id: String) = journalDao.deleteById(id)

    suspend fun saveDrawing(drawing: ChartDrawing) = drawingDao.upsertDrawing(drawing.toEntity())

    suspend fun deleteDrawing(id: String) = drawingDao.deleteById(id)

    suspend fun clearDrawings(symbol: String, timeframe: String) =
        drawingDao.clearForSymbolTimeframe(symbol, timeframe)

    fun exportJsonBackup(entries: List<JournalEntry>): String {
        val arr = JSONArray()
        for (e in entries) {
            arr.put(JSONObject().apply {
                put("id", e.id)
                put("signalId", e.signalId)
                put("symbol", e.symbol)
                put("direction", e.direction.name)
                put("wasExecuted", e.wasExecuted)
                put("plannedEntry", e.plannedEntry)
                put("actualEntry", e.actualEntry)
                put("stopLoss", e.stopLoss)
                put("tp1", e.tp1)
                put("tp2", e.tp2)
                put("tp3", e.tp3)
                put("actualExitPrice", e.actualExitPrice)
                put("outcome", e.outcome.name)
                put("riskRewardPlanned", e.riskRewardPlanned)
                put("realizedRMultiple", e.realizedRMultiple)
                put("strategy", e.strategy)
                put("score", e.score)
                put("timeframe", e.timeframe)
                put("analysisSnapshotSummary", e.analysisSnapshotSummary)
                put("notes", e.notes)
                put("createdAtMs", e.createdAtMs)
                put("closedAtMs", e.closedAtMs)
                put("entryActivatedAtMs", e.entryActivatedAtMs)
                put("outcomeTimestampMs", e.outcomeTimestampMs)
                put("outcomeVerificationNote", e.outcomeVerificationNote)
                put("tp1Hit", e.tp1Hit)
                put("tp1HitPrice", e.tp1HitPrice)
                put("tp1HitAtMs", e.tp1HitAtMs)
                put("tp2Hit", e.tp2Hit)
                put("tp2HitPrice", e.tp2HitPrice)
                put("tp2HitAtMs", e.tp2HitAtMs)
                put("tp3Hit", e.tp3Hit)
                put("tp3HitPrice", e.tp3HitPrice)
                put("tp3HitAtMs", e.tp3HitAtMs)
                put("slHit", e.slHit)
                put("slHitPrice", e.slHitPrice)
                put("slHitAtMs", e.slHitAtMs)
                put("allocationTp1Pct", e.allocationTp1Pct)
                put("allocationTp2Pct", e.allocationTp2Pct)
                put("allocationTp3Pct", e.allocationTp3Pct)
                put("remainingQtyPct", e.remainingQtyPct)
                put("grossRMultiple", e.grossRMultiple)
                put("tradingCostR", e.tradingCostR)
                put("tradingCostUsd", e.tradingCostUsd)
                put("accountRiskUsd", e.accountRiskUsd)
                put("realizedPnlUsd", e.realizedPnlUsd)
                put("finalResult", e.finalResult.name)
                put("executionSpread", e.executionSpread)
                put("executionSlippage", e.executionSlippage)
                put("atrAtEntry", e.atrAtEntry)
                put("htfBiasSnapshot", e.htfBiasSnapshot)
                put("entryReasoning", e.entryReasoning)
                put("tpSuccessAnalysis", e.tpSuccessAnalysis)
                put("slFailureAnalysis", e.slFailureAnalysis)
                put("screenshotsJson", encodeScreenshots(e.screenshots))
                put("partialClosesJson", encodePartialCloses(e.partialCloses))
                put("progressEventsJson", encodeProgressEvents(e.progressEvents))
            })
        }
        return JSONObject().apply {
            put("app", "Gold AI Pro")
            put("version", 3)
            put("exportedAtMs", System.currentTimeMillis())
            put("entries", arr)
        }.toString(2)
    }

    suspend fun importJsonBackup(jsonText: String): Result<Int> {
        return try {
            val root = JSONObject(jsonText)
            val arr = root.getJSONArray("entries")
            val parsed = mutableListOf<JournalEntryEntity>()
            for (i in 0 until arr.length()) {
                val o = arr.getJSONObject(i)
                parsed.add(
                    JournalEntryEntity(
                        id = o.getString("id"),
                        signalId = o.optString("signalId").ifEmpty { null },
                        symbol = o.getString("symbol"),
                        direction = o.getString("direction"),
                        wasExecuted = o.getBoolean("wasExecuted"),
                        plannedEntry = o.getDouble("plannedEntry"),
                        actualEntry = if (o.isNull("actualEntry")) null else o.optDouble("actualEntry"),
                        stopLoss = o.getDouble("stopLoss"),
                        tp1 = o.getDouble("tp1"),
                        tp2 = o.getDouble("tp2"),
                        tp3 = o.getDouble("tp3"),
                        actualExitPrice = if (o.isNull("actualExitPrice")) null else o.optDouble("actualExitPrice"),
                        outcome = o.getString("outcome"),
                        riskRewardPlanned = o.getDouble("riskRewardPlanned"),
                        realizedRMultiple = o.getDouble("realizedRMultiple"),
                        strategy = o.optString("strategy", "SMC Liquidity"),
                        score = o.optInt("score", 0),
                        timeframe = o.optString("timeframe", "1m"),
                        analysisSnapshotSummary = o.optString("analysisSnapshotSummary", ""),
                        notes = o.optString("notes", ""),
                        createdAtMs = o.getLong("createdAtMs"),
                        closedAtMs = if (o.isNull("closedAtMs")) null else o.optLong("closedAtMs"),
                        entryActivatedAtMs = if (o.isNull("entryActivatedAtMs")) null else o.optLong("entryActivatedAtMs"),
                        outcomeTimestampMs = if (o.isNull("outcomeTimestampMs")) null else o.optLong("outcomeTimestampMs"),
                        outcomeVerificationNote = if (o.isNull("outcomeVerificationNote")) null else o.optString("outcomeVerificationNote").ifEmpty { null },
                        tp1Hit = o.optBoolean("tp1Hit", false),
                        tp1HitPrice = if (o.isNull("tp1HitPrice")) null else o.optDouble("tp1HitPrice").takeIf { !it.isNaN() },
                        tp1HitAtMs = if (o.isNull("tp1HitAtMs")) null else o.optLong("tp1HitAtMs"),
                        tp2Hit = o.optBoolean("tp2Hit", false),
                        tp2HitPrice = if (o.isNull("tp2HitPrice")) null else o.optDouble("tp2HitPrice").takeIf { !it.isNaN() },
                        tp2HitAtMs = if (o.isNull("tp2HitAtMs")) null else o.optLong("tp2HitAtMs"),
                        tp3Hit = o.optBoolean("tp3Hit", false),
                        tp3HitPrice = if (o.isNull("tp3HitPrice")) null else o.optDouble("tp3HitPrice").takeIf { !it.isNaN() },
                        tp3HitAtMs = if (o.isNull("tp3HitAtMs")) null else o.optLong("tp3HitAtMs"),
                        slHit = o.optBoolean("slHit", false),
                        slHitPrice = if (o.isNull("slHitPrice")) null else o.optDouble("slHitPrice").takeIf { !it.isNaN() },
                        slHitAtMs = if (o.isNull("slHitAtMs")) null else o.optLong("slHitAtMs"),
                        allocationTp1Pct = o.optInt("allocationTp1Pct", 50),
                        allocationTp2Pct = o.optInt("allocationTp2Pct", 30),
                        allocationTp3Pct = o.optInt("allocationTp3Pct", 20),
                        remainingQtyPct = o.optInt("remainingQtyPct", 0),
                        grossRMultiple = o.optDouble("grossRMultiple", o.getDouble("realizedRMultiple")),
                        tradingCostR = o.optDouble("tradingCostR", 0.0),
                        tradingCostUsd = o.optDouble("tradingCostUsd", 0.0),
                        accountRiskUsd = o.optDouble("accountRiskUsd", 100.0),
                        realizedPnlUsd = o.optDouble("realizedPnlUsd", o.getDouble("realizedRMultiple") * 100.0),
                        finalResult = o.optString("finalResult", "OPEN"),
                        executionSpread = o.optDouble("executionSpread", 0.0),
                        executionSlippage = o.optDouble("executionSlippage", 0.0),
                        atrAtEntry = o.optDouble("atrAtEntry", 0.0),
                        htfBiasSnapshot = o.optString("htfBiasSnapshot", ""),
                        entryReasoning = o.optString("entryReasoning", ""),
                        tpSuccessAnalysis = o.optString("tpSuccessAnalysis", ""),
                        slFailureAnalysis = o.optString("slFailureAnalysis", ""),
                        screenshotsJson = o.optString("screenshotsJson", "[]"),
                        partialClosesJson = o.optString("partialClosesJson", "[]"),
                        progressEventsJson = o.optString("progressEventsJson", "[]")
                    )
                )
            }
            journalDao.upsertAll(parsed)
            Result.success(parsed.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun JournalEntryEntity.toDomain(): JournalEntry {
        val parsedOutcome = TradeOutcome.entries.firstOrNull { it.name == outcome } ?: TradeOutcome.PENDING
        val parsedResult = FinalTradeResult.entries.firstOrNull { it.name == finalResult } ?: when (parsedOutcome) {
            TradeOutcome.PENDING, TradeOutcome.CONDITIONAL -> FinalTradeResult.OPEN
            TradeOutcome.TP1_HIT, TradeOutcome.TP2_HIT -> if (remainingQtyPct > 0) FinalTradeResult.PARTIAL else FinalTradeResult.WIN
            TradeOutcome.TP3_HIT -> FinalTradeResult.WIN
            TradeOutcome.SL_HIT -> FinalTradeResult.LOSS
            TradeOutcome.BREAKEVEN -> FinalTradeResult.BREAKEVEN
            TradeOutcome.AMBIGUOUS -> FinalTradeResult.AMBIGUOUS
            TradeOutcome.UNVERIFIED -> FinalTradeResult.UNVERIFIED
            TradeOutcome.INVALIDATED -> FinalTradeResult.INVALIDATED
            TradeOutcome.EXPIRED -> FinalTradeResult.EXPIRED
            TradeOutcome.MANUALLY_CLOSED -> if (realizedRMultiple >= 0.05) FinalTradeResult.WIN else FinalTradeResult.LOSS
        }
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
            progressEvents = decodeProgressEvents(progressEventsJson)
        )
    }

    private fun JournalEntry.toEntity() = JournalEntryEntity(
        id = id,
        signalId = signalId,
        symbol = symbol,
        direction = direction.name,
        wasExecuted = wasExecuted,
        plannedEntry = plannedEntry,
        actualEntry = actualEntry,
        stopLoss = stopLoss,
        tp1 = tp1,
        tp2 = tp2,
        tp3 = tp3,
        actualExitPrice = actualExitPrice,
        outcome = outcome.name,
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
        finalResult = finalResult.name,
        executionSpread = executionSpread,
        executionSlippage = executionSlippage,
        atrAtEntry = atrAtEntry,
        htfBiasSnapshot = htfBiasSnapshot,
        entryReasoning = entryReasoning,
        tpSuccessAnalysis = tpSuccessAnalysis,
        slFailureAnalysis = slFailureAnalysis,
        screenshotsJson = encodeScreenshots(screenshots),
        partialClosesJson = encodePartialCloses(partialCloses),
        progressEventsJson = encodeProgressEvents(progressEvents)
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
        fun mapSignalStatusToOutcome(status: SignalStatus): TradeOutcome =
            PaperTradeLifecycleEngine.mapSignalStatusToOutcome(status)

        private fun encodeScreenshots(list: List<TradeScreenshotRecord>): String {
            val arr = JSONArray()
            for (item in list) {
                arr.put(
                    JSONObject().apply {
                        put("eventType", item.eventType.name)
                        put("filePath", item.filePath)
                        put("timestampMs", item.timestampMs)
                        put("price", item.price)
                        put("caption", item.caption)
                    }
                )
            }
            return arr.toString()
        }

        private fun decodeScreenshots(raw: String): List<TradeScreenshotRecord> {
            if (raw.isBlank() || raw == "[]") return emptyList()
            return try {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        val evt = PaperScreenshotEventType.entries.firstOrNull { it.name == o.optString("eventType") }
                            ?: PaperScreenshotEventType.ENTRY
                        add(
                            TradeScreenshotRecord(
                                eventType = evt,
                                filePath = o.optString("filePath"),
                                timestampMs = o.optLong("timestampMs"),
                                price = o.optDouble("price"),
                                caption = o.optString("caption")
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun encodePartialCloses(list: List<PartialCloseEvent>): String {
            val arr = JSONArray()
            for (item in list) {
                arr.put(
                    JSONObject().apply {
                        put("legLabel", item.legLabel)
                        put("closePercent", item.closePercent)
                        put("hitPrice", item.hitPrice)
                        put("timestampMs", item.timestampMs)
                        put("grossR", item.grossR)
                        put("netR", item.netR)
                        put("pnlUsd", item.pnlUsd)
                    }
                )
            }
            return arr.toString()
        }

        private fun decodePartialCloses(raw: String): List<PartialCloseEvent> {
            if (raw.isBlank() || raw == "[]") return emptyList()
            return try {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            PartialCloseEvent(
                                legLabel = o.optString("legLabel"),
                                closePercent = o.optInt("closePercent"),
                                hitPrice = o.optDouble("hitPrice"),
                                timestampMs = o.optLong("timestampMs"),
                                grossR = o.optDouble("grossR"),
                                netR = o.optDouble("netR"),
                                pnlUsd = o.optDouble("pnlUsd")
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
        }

        private fun encodeProgressEvents(list: List<TradeProgressEvent>): String {
            val arr = JSONArray()
            for (item in list) {
                arr.put(
                    JSONObject().apply {
                        put("label", item.label)
                        put("timestampMs", item.timestampMs)
                        put("price", item.price)
                        put("detail", item.detail)
                    }
                )
            }
            return arr.toString()
        }

        private fun decodeProgressEvents(raw: String): List<TradeProgressEvent> {
            if (raw.isBlank() || raw == "[]") return emptyList()
            return try {
                val arr = JSONArray(raw)
                buildList {
                    for (i in 0 until arr.length()) {
                        val o = arr.getJSONObject(i)
                        add(
                            TradeProgressEvent(
                                label = o.optString("label"),
                                timestampMs = o.optLong("timestampMs"),
                                price = o.optDouble("price"),
                                detail = o.optString("detail")
                            )
                        )
                    }
                }
            } catch (_: Exception) {
                emptyList()
            }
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
                val isAutoSignalRow = entry.signalId != null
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
                        id = entry.signalId ?: entry.id,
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
