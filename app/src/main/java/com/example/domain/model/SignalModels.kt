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

enum class EntryTriggerMethod(val label: String, val shortLabel: String) {
    PRICE_TOUCH("Price Touch", "Touch"),
    CANDLE_CLOSE_CONFIRMATION("Candle Close Confirmation", "1M Close"),
    ZONE_REJECTION_CLOSE("Zone Touch + Rejection Close", "Touch+Close")
}

enum class EntryDirectionMode(val label: String) {
    AUTO("Auto"),
    PULLBACK_LIMIT("Pullback Limit"),
    BREAKOUT_STOP("Breakout / Breakdown Trigger")
}

enum class SignalStatus(val label: String) {
    CONDITIONAL("CONDITIONAL"),
    ENTRY_TRIGGERED("ENTRY TRIGGERED"),
    ACTIVE("EXECUTED"),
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

    val isAwaitingExecution: Boolean
        get() = this == CONDITIONAL || this == ENTRY_TRIGGERED
}

enum class ProactiveSetupState(val label: String) {
    SCANNING("SCANNING"),
    SETUP_PREPARED("SETUP PREPARED"),
    WAITING_FOR_TRIGGER("WAITING FOR TRIGGER"),
    ACTIVE_SIGNAL("ACTIVE SIGNAL"),
    INVALIDATED("INVALIDATED"),
    EXPIRED("EXPIRED");

    val isExecutableOrLive: Boolean
        get() = this == ACTIVE_SIGNAL
}

enum class ScalpSetupModel(val code: String, val label: String) {
    INTERNAL_LIQUIDITY_SWEEP("A", "Internal Liquidity Sweep + Reversal"),
    FVG_TAP_REJECTION("B", "FVG Tap + Price Rejection"),
    ORDER_BLOCK_REACTION("C", "Order Block Reaction + Displacement"),
    MINOR_CHOCH_PULLBACK("D", "Minor CHoCH/MSS + Pullback"),
    BREAKOUT_RETEST("E", "Breakout + Retest"),
    MOMENTUM_CONTINUATION("F", "Momentum Continuation + Micro Pullback"),
    EQH_EQL_SWEEP("G", "EQH/EQL Sweep + Reversal"),
    TRENDLINE_LIQUIDITY_SWEEP("H", "Trendline Liquidity Sweep + Rejection"),
    DISPLACEMENT_FIRST_FVG("I", "Strong Displacement + First FVG Retracement");
}

enum class ScoreTier(val label: String) {
    HIGH_QUALITY("HIGH-QUALITY (80-100)"),
    VALID_CANDIDATE("VALID SCALP (70-79)"),
    WATCHING("WATCHING (60-69)"),
    REJECTED("REJECTED (<60)");

    companion object {
        fun fromScore(score: Int): ScoreTier = when {
            score >= 80 -> HIGH_QUALITY
            score >= 70 -> VALID_CANDIDATE
            score >= 60 -> WATCHING
            else -> REJECTED
        }
    }
}

/**
 * Flexible 100-Point Micro-Liquidity Confluence Scoring Model:
 * - Liquidity event or relevant liquidity context: 25 pts
 * - FVG / Order Block reaction:                   20 pts
 * - Price action confirmation:                    20 pts
 * - Micro market structure:                       15 pts
 * - Short-term trend alignment:                   10 pts
 * - Momentum and volatility:                      10 pts
 */
data class ScoreBreakdown(
    val liquiditySweepPts: Int,      // max 25 (Liquidity event or relevant liquidity context)
    val fvgObReactionPts: Int,       // max 20 (FVG / Order Block reaction)
    val priceActionConfirmPts: Int,  // max 20 (Price action confirmation)
    val marketStructurePts: Int,     // max 15 (Micro market structure)
    val htfAlignmentPts: Int,        // max 10 (Short-term trend alignment)
    val volatilitySpreadPts: Int     // max 10 (Momentum and volatility)
) {
    // Legacy 7-arg constructor preserved for test/repository call sites
    constructor(
        liquiditySweepPts: Int,
        marketStructurePts: Int,
        priceActionConfirmPts: Int,
        htfAlignmentPts: Int,
        emaConfirmationPts: Int,
        rsiConfirmationPts: Int,
        volatilitySpreadPts: Int
    ) : this(
        liquiditySweepPts = liquiditySweepPts.coerceIn(0, MAX_LIQUIDITY_PTS),
        fvgObReactionPts = (priceActionConfirmPts / 2 + emaConfirmationPts).coerceIn(0, MAX_FVG_OB_PTS),
        priceActionConfirmPts = priceActionConfirmPts.coerceIn(0, MAX_PRICE_ACTION_PTS),
        marketStructurePts = marketStructurePts.coerceIn(0, MAX_STRUCTURE_PTS),
        htfAlignmentPts = (htfAlignmentPts).coerceIn(0, MAX_TREND_PTS),
        volatilitySpreadPts = (volatilitySpreadPts + rsiConfirmationPts).coerceIn(0, MAX_MOMENTUM_VOL_PTS)
    )

    // Legacy 8-arg constructor preserved for existing unit tests
    constructor(
        liquiditySweepPts: Int,
        marketStructurePts: Int,
        displacementFvgPts: Int,
        orderBlockPts: Int,
        htfAlignmentPts: Int,
        emaConfirmationPts: Int,
        rsiConfirmationPts: Int,
        fibConfluencePts: Int
    ) : this(
        liquiditySweepPts = liquiditySweepPts.coerceIn(0, MAX_LIQUIDITY_PTS),
        fvgObReactionPts = (displacementFvgPts + orderBlockPts).coerceIn(0, MAX_FVG_OB_PTS),
        priceActionConfirmPts = (displacementFvgPts + orderBlockPts).coerceIn(0, MAX_PRICE_ACTION_PTS),
        marketStructurePts = marketStructurePts.coerceIn(0, MAX_STRUCTURE_PTS),
        htfAlignmentPts = (htfAlignmentPts + emaConfirmationPts).coerceIn(0, MAX_TREND_PTS),
        volatilitySpreadPts = (fibConfluencePts + rsiConfirmationPts).coerceIn(0, MAX_MOMENTUM_VOL_PTS)
    )

    val boundedLiquidityPts: Int get() = liquiditySweepPts.coerceIn(0, MAX_LIQUIDITY_PTS)
    val boundedFvgObPts: Int get() = fvgObReactionPts.coerceIn(0, MAX_FVG_OB_PTS)
    val boundedPriceActionPts: Int get() = priceActionConfirmPts.coerceIn(0, MAX_PRICE_ACTION_PTS)
    val boundedStructurePts: Int get() = marketStructurePts.coerceIn(0, MAX_STRUCTURE_PTS)
    val boundedHtfPts: Int get() = htfAlignmentPts.coerceIn(0, MAX_TREND_PTS)
    val boundedVolatilityPts: Int get() = volatilitySpreadPts.coerceIn(0, MAX_MOMENTUM_VOL_PTS)

    // Legacy aliases mapped cleanly so existing callers/tests compile without mismatch
    val emaConfirmationPts: Int get() = boundedHtfPts / 2
    val rsiConfirmationPts: Int get() = boundedVolatilityPts / 2
    val boundedEmaPts: Int get() = emaConfirmationPts
    val boundedRsiPts: Int get() = rsiConfirmationPts

    val totalScore: Int
        get() = (boundedLiquidityPts + boundedFvgObPts + boundedPriceActionPts +
            boundedStructurePts + boundedHtfPts + boundedVolatilityPts).coerceIn(0, 100)

    val tier: ScoreTier get() = ScoreTier.fromScore(totalScore)

    fun clamped(): ScoreBreakdown = ScoreBreakdown(
        liquiditySweepPts = boundedLiquidityPts,
        fvgObReactionPts = boundedFvgObPts,
        priceActionConfirmPts = boundedPriceActionPts,
        marketStructurePts = boundedStructurePts,
        htfAlignmentPts = boundedHtfPts,
        volatilitySpreadPts = boundedVolatilityPts
    )

    companion object {
        const val MAX_LIQUIDITY_PTS = 25
        const val MAX_FVG_OB_PTS = 20
        const val MAX_PRICE_ACTION_PTS = 20
        const val MAX_STRUCTURE_PTS = 15
        const val MAX_TREND_PTS = 10
        const val MAX_MOMENTUM_VOL_PTS = 10

        // Aliases for legacy callers
        const val MAX_HTF_PTS = MAX_TREND_PTS
        const val MAX_EMA_PTS = 5
        const val MAX_RSI_PTS = 5
        const val MAX_VOLATILITY_PTS = MAX_MOMENTUM_VOL_PTS

        fun create6Factor(
            liquidityContextPts: Int,
            fvgObReactionPts: Int,
            priceActionConfirmPts: Int,
            microStructurePts: Int,
            shortTermTrendPts: Int,
            momentumVolatilityPts: Int
        ): ScoreBreakdown = ScoreBreakdown(
            liquiditySweepPts = liquidityContextPts.coerceIn(0, MAX_LIQUIDITY_PTS),
            fvgObReactionPts = fvgObReactionPts.coerceIn(0, MAX_FVG_OB_PTS),
            priceActionConfirmPts = priceActionConfirmPts.coerceIn(0, MAX_PRICE_ACTION_PTS),
            marketStructurePts = microStructurePts.coerceIn(0, MAX_STRUCTURE_PTS),
            htfAlignmentPts = shortTermTrendPts.coerceIn(0, MAX_TREND_PTS),
            volatilitySpreadPts = momentumVolatilityPts.coerceIn(0, MAX_MOMENTUM_VOL_PTS)
        )

        fun create(
            liquiditySweepPts: Int,
            marketStructurePts: Int,
            priceActionConfirmPts: Int,
            htfAlignmentPts: Int,
            emaConfirmationPts: Int,
            rsiConfirmationPts: Int,
            volatilitySpreadPts: Int
        ): ScoreBreakdown = ScoreBreakdown(
            liquiditySweepPts = liquiditySweepPts.coerceIn(0, MAX_LIQUIDITY_PTS),
            fvgObReactionPts = (priceActionConfirmPts.coerceIn(0, MAX_FVG_OB_PTS)),
            priceActionConfirmPts = priceActionConfirmPts.coerceIn(0, MAX_PRICE_ACTION_PTS),
            marketStructurePts = marketStructurePts.coerceIn(0, MAX_STRUCTURE_PTS),
            htfAlignmentPts = htfAlignmentPts.coerceIn(0, MAX_TREND_PTS),
            volatilitySpreadPts = (volatilitySpreadPts + emaConfirmationPts / 2 + rsiConfirmationPts / 2).coerceIn(0, MAX_MOMENTUM_VOL_PTS)
        )
    }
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
    val expiresAtMs: Long = createdAtMs + 60 * 60_000L,
    val tp1Hit: Boolean = false,
    val tp2Hit: Boolean = false,
    val tp3Hit: Boolean = false,
    val invalidatedAtMs: Long? = null,
    val invalidationReason: String? = null,
    val outcomePrice: Double? = null,
    val outcomeTimestampMs: Long? = null,
    val outcomeSourceNote: String? = null,
    val expectedHoldMinMinutes: Int = 3,
    val expectedHoldMaxMinutes: Int = 15,
    val expectedHoldLabel: String = "3–15 min",
    val atr1mAtCreation: Double = 0.0,
    val slAtrMultiple: Double = 0.0,
    val spreadCostAtCreation: Double = 0.0,
    val scannerStatusLabel: String = "",
    val setupModel: ScalpSetupModel = ScalpSetupModel.INTERNAL_LIQUIDITY_SWEEP,
    val scoreTier: ScoreTier = scoreBreakdown.tier,
    val marketPriceAtCreation: Double = entryPrice,
    val entryZoneLow: Double = entryPrice,
    val entryZoneHigh: Double = entryPrice,
    val rationaleSummary: String = validityConditions,
    val tp1HitPrice: Double? = null,
    val tp1HitAtMs: Long? = null,
    val tp2HitPrice: Double? = null,
    val tp2HitAtMs: Long? = null,
    val tp3HitPrice: Double? = null,
    val tp3HitAtMs: Long? = null,
    val slHitPrice: Double? = null,
    val slHitAtMs: Long? = null,
    val triggerMethod: EntryTriggerMethod = EntryTriggerMethod.PRICE_TOUCH,
    val entryDirectionMode: EntryDirectionMode = EntryDirectionMode.AUTO,
    val entryTriggeredAtMs: Long? = if (status == SignalStatus.ACTIVE) createdAtMs else null,
    val entryTriggerPrice: Double? = if (status == SignalStatus.ACTIVE) entryPrice else null,
    val statusExplanation: String = "",
    val lastFeedTimestampMs: Long? = null,
    val isFeedStaleOrDisconnected: Boolean = false
)

data class ProactiveScenario(
    val symbol: String,
    val direction: SignalDirection,
    val state: ProactiveSetupState,
    val statusHeadline: String,
    val currentPrice: Double,
    val preparationBreakdown: ScoreBreakdown,
    val scoreBreakdown: ScoreBreakdown, // Confirmation breakdown (max 100)
    val targetLiquidityLevel: Double?,
    val targetLiquidityLabel: String,
    val expectedSweepZoneLow: Double?,
    val expectedSweepZoneHigh: Double?,
    val entryZoneLow: Double?,
    val entryZoneHigh: Double?,
    val plannedEntryPrice: Double?,
    val stopLoss: Double?,
    val tp1: Double?,
    val tp2: Double?,
    val tp3: Double?,
    val riskRewardTp1: Double?,
    val riskRewardTp2: Double?,
    val riskRewardTp3: Double?,
    val slAtrMultiple: Double?,
    val atr1m: Double,
    val expectedHoldLabel: String,
    val requiredCandleBehavior: String,
    val confirmationChecklist: List<String>,
    val expirationCondition: String,
    val expiresAtMs: Long,
    val invalidationPrice: Double? = null,
    val invalidationReason: String? = null,
    val distanceToTriggerAtr: Double? = null,
    val htfBias15m: MarketBias = MarketBias.NEUTRAL,
    val mtfBias5m: MarketBias = MarketBias.NEUTRAL,
    val ltfBias3m: MarketBias = MarketBias.NEUTRAL,
    val evaluatedAtMs: Long = System.currentTimeMillis(),
    val isLockedFromActiveSignal: Boolean = false,
    val setupModel: ScalpSetupModel? = null,
    val rationaleSummary: String = ""
) {
    val preparationScore: Int get() = preparationBreakdown.totalScore
    val confirmationScore: Int get() = scoreBreakdown.totalScore
    val confirmationTier: ScoreTier get() = scoreBreakdown.tier
}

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
    val evaluatedAtMs: Long,
    val scannerState: String = "NO VALID SETUP",
    val m30Bias: MarketBias = MarketBias.NEUTRAL,
    val rejectionAudit: List<String> = emptyList()
)

data class SignalEngineResult(
    val activeSignal: TradeSignal?,
    val developingSetup: DevelopingSetup?,
    val m15Analysis: TimeframeAnalysis?,
    val m5Analysis: TimeframeAnalysis?,
    val m3Analysis: TimeframeAnalysis?,
    val m1Analysis: TimeframeAnalysis?,
    val evaluatedAtMs: Long,
    val m30Analysis: TimeframeAnalysis? = null,
    val bullishScenario: ProactiveScenario? = null,
    val bearishScenario: ProactiveScenario? = null,
    val scannerState: ProactiveSetupState = if (activeSignal != null) ProactiveSetupState.ACTIVE_SIGNAL else ProactiveSetupState.SCANNING,
    val marketForecast: MarketForecast? = null,
    val forecastHistory: List<MarketForecast> = emptyList()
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

