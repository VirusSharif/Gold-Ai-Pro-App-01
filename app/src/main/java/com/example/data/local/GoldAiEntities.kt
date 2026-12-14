package com.example.data.local

import androidx.room.Entity
import androidx.room.PrimaryKey

@Entity(tableName = "journal_entries")
data class JournalEntryEntity(
    @PrimaryKey val id: String,
    val signalId: String?,
    val symbol: String,
    val direction: String,
    val wasExecuted: Boolean,
    val plannedEntry: Double,
    val actualEntry: Double?,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val actualExitPrice: Double?,
    val outcome: String,
    val riskRewardPlanned: Double,
    val realizedRMultiple: Double,
    val strategy: String,
    val score: Int,
    val timeframe: String,
    val analysisSnapshotSummary: String,
    val notes: String,
    val createdAtMs: Long,
    val closedAtMs: Long?,
    val entryActivatedAtMs: Long? = null,
    val outcomeTimestampMs: Long? = null,
    val outcomeVerificationNote: String? = null
)

@Entity(tableName = "chart_drawings")
data class ChartDrawingEntity(
    @PrimaryKey val id: String,
    val symbol: String,
    val timeframe: String,
    val toolType: String,
    val time1Ms: Long,
    val price1: Double,
    val time2Ms: Long,
    val price2: Double,
    val price3: Double?,
    val label: String,
    val colorHex: Long,
    val createdAtMs: Long
)
