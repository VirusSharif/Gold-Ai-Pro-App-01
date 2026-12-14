package com.example.domain.model

enum class SignalDirection(val label: String) {
    BUY("BUY"),
    SELL("SELL")
}

enum class SignalClassification(val label: String) {
    CONFIRMED_BUY("CONFIRMED BUY"),
    CONFIRMED_SELL("CONFIRMED SELL"),
    CONDITIONAL_BUY("CONDITIONAL BUY"),
    CONDITIONAL_SELL("CONDITIONAL SELL"),
    NO_VALID_SETUP("NO VALID SETUP")
}

enum class EntryExecutionType(val label: String) {
    MARKET_ENTRY("MARKET ENTRY"),
    CONDITIONAL_ENTRY("CONDITIONAL ENTRY")
}

enum class SignalStatus(val label: String) {
    CONDITIONAL("CONDITIONAL"),
    ACTIVE("ACTIVE"),
    TP1_HIT("TP1 HIT"),
    TP2_HIT("TP2 HIT"),
    TP3_HIT("TP3 HIT"),
    STOP_LOSS_HIT("STOP LOSS HIT"),
    BREAKEVEN("BREAKEVEN"),
    INVALIDATED("INVALIDATED"),
    EXPIRED("EXPIRED"),
    AMBIGUOUS("AMBIGUOUS"),
    UNVERIFIED("UNVERIFIED");

    val isTerminalOutcome: Boolean
        get() = this == TP3_HIT ||
            this == STOP_LOSS_HIT ||
            this == BREAKEVEN ||
            this == INVALIDATED ||
            this == EXPIRED ||
            this == AMBIGUOUS ||
            this == UNVERIFIED

    val isActivatedTrade: Boolean
        get() = this == ACTIVE ||
            this == TP1_HIT ||
            this == TP2_HIT ||
            this == TP3_HIT ||
            this == STOP_LOSS_HIT ||
            this == BREAKEVEN ||
            this == AMBIGUOUS ||
            this == UNVERIFIED
}

data class ScoreBreakdown(
    val liquiditySweepPts: Int,      // max 30
    val marketStructurePts: Int,     // max 20
    val displacementFvgPts: Int,     // max 15
    val orderBlockPts: Int,          // max 10
    val htfAlignmentPts: Int,        // max 10
    val emaConfirmationPts: Int,     // max 5
    val rsiConfirmationPts: Int,     // max 5
    val fibConfluencePts: Int        // max 5
) {
    val totalScore: Int
        get() = (liquiditySweepPts + marketStructurePts + displacementFvgPts +
            orderBlockPts + htfAlignmentPts + emaConfirmationPts +
            rsiConfirmationPts + fibConfluencePts).coerceIn(0, 100)
}

data class TradeSignal(
    val id: String,
    val setupSignature: String,
    val symbol: String,
    val direction: SignalDirection,
    val classification: SignalClassification,
    val executionType: EntryExecutionType,
    val setupType: String,
    val entryPrice: Double,
    val stopLoss: Double,
    val tp1: Double,
    val tp2: Double,
    val tp3: Double,
    val riskRewardTp1: Double,
    val riskRewardTp2: Double,
    val riskRewardTp3: Double,
    val analysisTimeframe: Timeframe,
    val executionTimeframe: Timeframe = Timeframe.M1,
    val htfBias15m: MarketBias,
    val mtfBias5m: MarketBias,
    val ltfBias3m: MarketBias,
    val liquiditySweepLevel: Double?,
    val liquiditySweepLabel: String,
    val marketStructureConfirmation: String,
    val fvgOrObInfo: String,
    val emaConfirmation: String,
    val rsiConfirmation: String,
    val fibConfluenceInfo: String,
    val validityConditions: String,
    val invalidationConditions: String,
    val scoreBreakdown: ScoreBreakdown,
    val status: SignalStatus,
    val createdAtMs: Long,
    val anchorTimeMs: Long,
    val boxEndTimeMs: Long? = null,
    val entryActivatedAtMs: Long? = if (status == SignalStatus.ACTIVE) createdAtMs else null,
    val actualEntryPrice: Double? = if (status == SignalStatus.ACTIVE) entryPrice else null,
    val expiresAtMs: Long = createdAtMs + 4 * 60 * 60_000L,
    val tp1Hit: Boolean = false,
    val tp2Hit: Boolean = false,
    val tp3Hit: Boolean = false,
    val invalidatedAtMs: Long? = null,
    val invalidationReason: String? = null,
    val outcomePrice: Double? = null,
    val outcomeTimestampMs: Long? = null,
    val outcomeSourceNote: String? = null
)

data class DevelopingSetup(
    val symbol: String,
    val potentialDirection: SignalDirection?,
    val htfBias15m: MarketBias,
    val mtfBias5m: MarketBias,
    val ltfBias3m: MarketBias,
    val nearestLiquidityTarget: String,
    val entryTriggerDescription: String,
    val requiredConditions: List<String>,
    val scoreBreakdown: ScoreBreakdown,
    val reasonNoConfirmedSignal: String,
    val evaluatedAtMs: Long
)

data class SignalEngineResult(
    val activeSignal: TradeSignal?,
    val developingSetup: DevelopingSetup?,
    val m15Analysis: TimeframeAnalysis?,
    val m5Analysis: TimeframeAnalysis?,
    val m3Analysis: TimeframeAnalysis?,
    val m1Analysis: TimeframeAnalysis?,
    val evaluatedAtMs: Long
)

enum class DrawingToolType(val label: String, val shortCode: String) {
    SELECT("Select / Move", "PTR"),
    HORIZONTAL_LINE("Horizontal Line", "HLINE"),
    TREND_LINE("Trend Line", "TREND"),
    RAY("Ray", "RAY"),
    RECTANGLE("Rectangle", "RECT"),
    FIB_RETRACEMENT("Fib Retracement", "FIB-R"),
    FIB_EXTENSION("Fib Extension", "FIB-E"),
    LONG_POSITION("Long Position", "LONG"),
    SHORT_POSITION("Short Position", "SHORT"),
    TEXT_ANNOTATION("Text Note", "TEXT"),
    PRICE_MARKER("Price Marker", "MARK"),
    SUPPORT_RESISTANCE("Support / Resistance", "S/R")
}

data class ChartDrawing(
    val id: String,
    val symbol: String,
    val timeframe: String,
    val toolType: DrawingToolType,
    val time1Ms: Long,
    val price1: Double,
    val time2Ms: Long,
    val price2: Double,
    val price3: Double? = null, // stop loss / target / fib 3rd anchor
    val label: String = "",
    val colorHex: Long = 0xFFF0B90B,
    val createdAtMs: Long = System.currentTimeMillis()
)

/**
 * Presentation-only horizontal layout settings for an AI Position Box.
 * Kept strictly separated from immutable TradeSignal pricing and execution data.
 */
data class PositionBoxPresentation(
    val signalId: String,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val isSelected: Boolean = false
)

