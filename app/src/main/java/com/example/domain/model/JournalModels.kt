package com.example.domain.model

enum class TradeOutcome(val label: String) {
    CONDITIONAL("CONDITIONAL"),
    ENTRY_TRIGGERED("ENTRY TRIGGERED"),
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

enum class PaperScreenshotEventType(val label: String, val badgeText: String) {
    ENTRY("Entry", "ENTRY"),
    TP1_HIT("TP1 Hit", "TP1 HIT"),
    TP2_HIT("TP2 Hit", "TP2 HIT"),
    TP3_HIT("TP3 Hit", "TP3 HIT"),
    SL_HIT("Stop Loss Hit", "SL HIT")
}

data class TradeScreenshotRecord(
    val eventType: PaperScreenshotEventType,
    val filePath: String,
    val timestampMs: Long,
    val price: Double,
    val caption: String = ""
)

data class PartialCloseEvent(
    val legLabel: String, // e.g. "TP1", "TP2", "TP3", "SL", "BE"
    val closePercent: Int,
    val hitPrice: Double,
    val timestampMs: Long,
    val grossR: Double,
    val netR: Double,
    val pnlUsd: Double
)

data class TradeProgressEvent(
    val label: String,
    val timestampMs: Long,
    val price: Double,
    val detail: String
)

enum class FinalTradeResult(val label: String) {
    OPEN("OPEN"),
    WIN("WIN"),
    LOSS("LOSS"),
    BREAKEVEN("BREAKEVEN"),
    PARTIAL("PARTIAL"),
    AMBIGUOUS("AMBIGUOUS"),
    UNVERIFIED("UNVERIFIED"),
    INVALIDATED("INVALIDATED"),
    EXPIRED("EXPIRED")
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
    val outcomeVerificationNote: String? = null,
    val tp1Hit: Boolean = false,
    val tp1HitPrice: Double? = null,
    val tp1HitAtMs: Long? = null,
    val tp2Hit: Boolean = false,
    val tp2HitPrice: Double? = null,
    val tp2HitAtMs: Long? = null,
    val tp3Hit: Boolean = false,
    val tp3HitPrice: Double? = null,
    val tp3HitAtMs: Long? = null,
    val slHit: Boolean = false,
    val slHitPrice: Double? = null,
    val slHitAtMs: Long? = null,
    val allocationTp1Pct: Int = 50,
    val allocationTp2Pct: Int = 30,
    val allocationTp3Pct: Int = 20,
    val remainingQtyPct: Int = if (wasExecuted && outcome == TradeOutcome.PENDING) 100 else 0,
    val grossRMultiple: Double = realizedRMultiple,
    val tradingCostR: Double = 0.0,
    val tradingCostUsd: Double = 0.0,
    val accountRiskUsd: Double = 100.0,
    val realizedPnlUsd: Double = realizedRMultiple * 100.0,
    val finalResult: FinalTradeResult = when (outcome) {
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
    },
    val executionSpread: Double = 0.0,
    val executionSlippage: Double = 0.0,
    val atrAtEntry: Double = 0.0,
    val htfBiasSnapshot: String = "",
    val entryReasoning: String = "",
    val tpSuccessAnalysis: String = "",
    val slFailureAnalysis: String = "",
    val screenshots: List<TradeScreenshotRecord> = emptyList(),
    val partialCloses: List<PartialCloseEvent> = emptyList(),
    val progressEvents: List<TradeProgressEvent> = emptyList(),
    val signalMetaJson: String = "{}"
) {
    val isPartiallyClosedOpen: Boolean
        get() = wasExecuted && (outcome == TradeOutcome.TP1_HIT || outcome == TradeOutcome.TP2_HIT) && remainingQtyPct > 0

    val isStillOpenPaperTrade: Boolean
        get() = wasExecuted && (
            outcome == TradeOutcome.PENDING ||
                outcome == TradeOutcome.TP1_HIT ||
                outcome == TradeOutcome.TP2_HIT
            )

    val isRestorableLifecycleSignal: Boolean
        get() = isStillOpenPaperTrade ||
            outcome == TradeOutcome.CONDITIONAL ||
            outcome == TradeOutcome.ENTRY_TRIGGERED

    val holdingDurationMs: Long?
        get() {
            val start = entryActivatedAtMs ?: createdAtMs
            val end = closedAtMs ?: outcomeTimestampMs ?: return null
            return (end - start).coerceAtLeast(0L)
        }
}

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

data class SymbolPerformanceRow(
    val symbol: String,
    val totalTrades: Int,
    val completedTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePercent: Double,
    val netR: Double,
    val netPnlUsd: Double
)

data class StrategyPerformanceRow(
    val strategy: String,
    val totalTrades: Int,
    val completedTrades: Int,
    val wins: Int,
    val losses: Int,
    val winRatePercent: Double,
    val netR: Double,
    val netPnlUsd: Double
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
    val periodBreakdowns: List<PeriodBreakdownRow>,
    val partiallyCompletedTrades: Int = 0,
    val averageRealizedRR: Double = 0.0,
    val netPnlUsd: Double = 0.0,
    val avgHoldingMinutes: Double = 0.0,
    val symbolBreakdowns: List<SymbolPerformanceRow> = emptyList(),
    val strategyBreakdowns: List<StrategyPerformanceRow> = emptyList()
)
