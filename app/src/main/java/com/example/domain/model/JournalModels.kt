package com.example.domain.model

enum class TradeOutcome(val label: String) {
    CONDITIONAL("CONDITIONAL"),
    PENDING("OPEN"),
    TP1_HIT("TP1 HIT"),
    TP2_HIT("TP2 HIT"),
    TP3_HIT("TP3 HIT"),
    SL_HIT("SL HIT"),
    BREAKEVEN("BREAKEVEN"),
    AMBIGUOUS("AMBIGUOUS"),
    UNVERIFIED("UNVERIFIED"),
    INVALIDATED("INVALIDATED"),
    EXPIRED("EXPIRED"),
    MANUALLY_CLOSED("CLOSED")
}

data class JournalEntry(
    val id: String,
    val signalId: String?,
    val symbol: String,
    val direction: SignalDirection,
    val wasExecuted: Boolean,
    val plannedEntry: Double,
    val actualEntry: Double?,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val actualExitPrice: Double?,
    val outcome: TradeOutcome,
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

enum class ReportPeriod(val label: String) {
    ALL("All Time"),
    DAILY("Daily"),
    WEEKLY("Weekly"),
    MONTHLY("Monthly")
}

data class PeriodBreakdownRow(
    val periodLabel: String,
    val executedTrades: Int,
    val wins: Int,
    val losses: Int,
    val breakevens: Int,
    val winRatePercent: Double,
    val netR: Double
)

data class PerformanceStats(
    val totalSignalsGenerated: Int,
    val totalExecutedTrades: Int,
    val openExecutedTrades: Int,
    val completedTrades: Int = 0,
    val unverifiedOutcomes: Int = 0,
    val winningTrades: Int,
    val losingTrades: Int,
    val breakevenTrades: Int,
    val winRatePercent: Double,
    val lossRatePercent: Double,
    val tp1HitRatePercent: Double,
    val tp2HitRatePercent: Double,
    val tp3HitRatePercent: Double,
    val slHitRatePercent: Double,
    val averagePlannedRR: Double,
    val netRMultiple: Double,
    val profitFactor: Double,
    val maxDrawdownR: Double,
    val bestPerformingSymbol: String?,
    val worstPerformingSymbol: String?,
    val equityCurveR: List<Double>,
    val periodBreakdowns: List<PeriodBreakdownRow>
)
