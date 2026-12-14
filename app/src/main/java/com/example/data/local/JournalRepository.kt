package com.example.data.local

import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.SignalStateManager
import com.example.domain.model.Candle
import com.example.domain.model.ChartDrawing
import com.example.domain.model.DrawingToolType
import com.example.domain.model.EntryExecutionType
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
import kotlinx.coroutines.flow.map
import org.json.JSONArray
import org.json.JSONObject
import kotlin.math.abs

class JournalRepository(
    private val journalDao: JournalDao,
    private val drawingDao: ChartDrawingDao
) {
    val allJournalEntries: Flow<List<JournalEntry>> = journalDao.observeAllEntries().map { rows ->
        rows.map { it.toDomain() }
    }

    fun observeDrawings(symbol: String, timeframe: String): Flow<List<ChartDrawing>> =
        drawingDao.observeDrawings(symbol, timeframe).map { list -> list.map { it.toDomain() } }

    suspend fun saveSignalSnapshot(signal: TradeSignal, markExecuted: Boolean = false) {
        syncCanonicalSignal(signal, markExecuted)
    }

    /**
     * Synchronizes a canonical TradeSignal lifecycle state into the Trading Journal.
     * - CONDITIONAL signals are NEVER marked wasExecuted = true until entryActivatedAtMs is confirmed.
     * - Duplicate or contradictory terminal overrides are blocked.
     */
    suspend fun syncCanonicalSignal(signal: TradeSignal, markExecuted: Boolean = false) {
        val existing = journalDao.findBySignalId(signal.id)?.toDomain()
        val mappedOutcome = mapSignalStatusToOutcome(signal.status)
        val isActivated = signal.status.isActivatedTrade && signal.entryActivatedAtMs != null

        // Preserve user-closed manual outcome unless upgrading an open/conditional state
        if (existing != null) {
            if (existing.outcome == TradeOutcome.MANUALLY_CLOSED) {
                return
            }
            val existingIsFinalTerminal = existing.outcome == TradeOutcome.TP3_HIT ||
                existing.outcome == TradeOutcome.SL_HIT ||
                existing.outcome == TradeOutcome.BREAKEVEN ||
                existing.outcome == TradeOutcome.AMBIGUOUS ||
                existing.outcome == TradeOutcome.UNVERIFIED ||
                existing.outcome == TradeOutcome.INVALIDATED ||
                existing.outcome == TradeOutcome.EXPIRED
            if (existingIsFinalTerminal) {
                return
            }
        }

        val finalExecuted = when {
            signal.status == SignalStatus.CONDITIONAL -> false
            signal.status == SignalStatus.INVALIDATED || signal.status == SignalStatus.EXPIRED ->
                isActivated && (existing?.wasExecuted == true || markExecuted)
            else -> isActivated || (existing?.wasExecuted == true) || markExecuted
        }

        val effectiveEntry = if (finalExecuted) {
            signal.actualEntryPrice ?: existing?.actualEntry ?: signal.entryPrice
        } else {
            existing?.actualEntry
        }

        val computedR = computeOutcomeR(
            direction = signal.direction,
            entryPrice = effectiveEntry ?: signal.entryPrice,
            stopLoss = signal.stopLoss,
            plannedRr = signal.riskRewardTp1,
            outcome = mappedOutcome,
            exitPrice = signal.outcomePrice,
            wasExecuted = finalExecuted
        )

        val closedAt = if (
            mappedOutcome != TradeOutcome.CONDITIONAL &&
            mappedOutcome != TradeOutcome.PENDING
        ) {
            signal.outcomeTimestampMs ?: existing?.closedAtMs ?: System.currentTimeMillis()
        } else null

        val summary = buildString {
            append("${signal.classification.label} (${signal.executionType.label} • ${signal.executionTimeframe.label}) | ")
            append("Score ${signal.scoreBreakdown.totalScore}/100 | ")
            append("15M ${signal.htfBias15m.label}, 5M ${signal.mtfBias5m.label} | ")
            append("Sweep: ${signal.liquiditySweepLabel} | ")
            append("Struct: ${signal.marketStructureConfirmation} | ")
            append("Zone: ${signal.fvgOrObInfo}")
        }

        val entry = JournalEntry(
            id = existing?.id ?: "JRN_${signal.id}",
            signalId = signal.id,
            symbol = signal.symbol,
            direction = signal.direction,
            wasExecuted = finalExecuted,
            plannedEntry = signal.entryPrice,
            actualEntry = effectiveEntry,
            stopLoss = signal.stopLoss,
            tp1 = signal.tp1,
            tp2 = signal.tp2,
            tp3 = signal.tp3,
            actualExitPrice = signal.outcomePrice ?: existing?.actualExitPrice,
            outcome = mappedOutcome,
            riskRewardPlanned = signal.riskRewardTp1,
            realizedRMultiple = computedR,
            strategy = signal.setupType,
            score = signal.scoreBreakdown.totalScore,
            timeframe = signal.executionTimeframe.code,
            analysisSnapshotSummary = existing?.analysisSnapshotSummary?.ifBlank { summary } ?: summary,
            notes = existing?.notes?.ifBlank { signal.validityConditions } ?: signal.validityConditions,
            createdAtMs = signal.createdAtMs,
            closedAtMs = closedAt,
            entryActivatedAtMs = signal.entryActivatedAtMs ?: existing?.entryActivatedAtMs,
            outcomeTimestampMs = signal.outcomeTimestampMs ?: existing?.outcomeTimestampMs,
            outcomeVerificationNote = signal.outcomeSourceNote ?: existing?.outcomeVerificationNote
        )
        journalDao.upsertEntry(entry.toEntity())
    }

    /**
     * Audits existing journal records against verified 1M historical candles strictly after signal creation/activation.
     * Reclassifies pre-entry SL hits or unverified coarse outcomes without fabricating missing market history.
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
        val computedR = computeOutcomeR(
            direction = entry.direction,
            entryPrice = entry.actualEntry ?: entry.plannedEntry,
            stopLoss = entry.stopLoss,
            plannedRr = entry.riskRewardPlanned,
            outcome = entry.outcome,
            exitPrice = entry.actualExitPrice,
            wasExecuted = entry.wasExecuted
        )
        val finalClosedAt = when (entry.outcome) {
            TradeOutcome.CONDITIONAL, TradeOutcome.PENDING -> null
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
            })
        }
        return JSONObject().apply {
            put("app", "Gold AI Pro")
            put("version", 2)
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
                        outcomeVerificationNote = if (o.isNull("outcomeVerificationNote")) null else o.optString("outcomeVerificationNote").ifEmpty { null }
                    )
                )
            }
            journalDao.upsertAll(parsed)
            Result.success(parsed.size)
        } catch (e: Exception) {
            Result.failure(e)
        }
    }

    private fun JournalEntryEntity.toDomain() = JournalEntry(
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
        outcome = TradeOutcome.entries.firstOrNull { it.name == outcome } ?: TradeOutcome.PENDING,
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
        outcomeVerificationNote = outcomeVerificationNote
    )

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
        outcomeVerificationNote = outcomeVerificationNote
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
        fun mapSignalStatusToOutcome(status: SignalStatus): TradeOutcome = when (status) {
            SignalStatus.CONDITIONAL -> TradeOutcome.CONDITIONAL
            SignalStatus.ACTIVE -> TradeOutcome.PENDING
            SignalStatus.TP1_HIT -> TradeOutcome.TP1_HIT
            SignalStatus.TP2_HIT -> TradeOutcome.TP2_HIT
            SignalStatus.TP3_HIT -> TradeOutcome.TP3_HIT
            SignalStatus.STOP_LOSS_HIT -> TradeOutcome.SL_HIT
            SignalStatus.BREAKEVEN -> TradeOutcome.BREAKEVEN
            SignalStatus.AMBIGUOUS -> TradeOutcome.AMBIGUOUS
            SignalStatus.UNVERIFIED -> TradeOutcome.UNVERIFIED
            SignalStatus.INVALIDATED -> TradeOutcome.INVALIDATED
            SignalStatus.EXPIRED -> TradeOutcome.EXPIRED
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
                        // Insufficient post-creation 1M data -> never fabricate; flag UNVERIFIED
                        return@map entry.copy(
                            outcome = TradeOutcome.UNVERIFIED,
                            realizedRMultiple = 0.0,
                            outcomeVerificationNote = "Legacy outcome unverified: 1M post-entry history unavailable"
                        )
                    }

                    // Re-verify using strictly post-creation 1M bars via SignalStateManager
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
