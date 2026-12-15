package com.example.domain.model

enum class SwingType {
    HIGH,
    LOW
}

enum class StructureTag {
    HH,
    HL,
    LH,
    LL
}

data class SwingPoint(
    val candleIndex: Int,
    val timeMs: Long,
    val price: Double,
    val type: SwingType,
    val structureTag: StructureTag? = null,
    val isExternal: Boolean = false
)

enum class StructureBreakType {
    BULLISH_BOS,
    BEARISH_BOS,
    BULLISH_CHOCH,
    BEARISH_CHOCH,
    BULLISH_MSS,
    BEARISH_MSS
}

data class StructureBreak(
    val type: StructureBreakType,
    val breakCandleIndex: Int,
    val breakTimeMs: Long,
    val brokenLevel: Double,
    val originSwingTimeMs: Long,
    val hasDisplacement: Boolean
)

enum class LiquidityCategory(val shortLabel: String) {
    BSL("BSL"),
    SSL("SSL"),
    EQH("EQH"),
    EQL("EQL"),
    PDH("PDH"),
    PDL("PDL"),
    PWH("PWH"),
    PWL("PWL"),
    SESSION_HIGH("SESS H"),
    SESSION_LOW("SESS L"),
    INDUCEMENT("IDM"),
    INTERNAL("INT LIQ"),
    CONSOLIDATION("RANGE LIQ"),
    TRENDLINE("TL LIQ")
}

enum class LiquiditySide {
    BUY_SIDE,
    SELL_SIDE
}

data class LiquidityLevel(
    val id: String,
    val category: LiquidityCategory,
    val side: LiquiditySide,
    val price: Double,
    val startTimeMs: Long,
    val endTimeMs: Long,
    val isExternal: Boolean,
    val isSwept: Boolean = false,
    val sweptAtTimeMs: Long? = null,
    val strength: Int = 1 // 1..3
)

data class LiquiditySweep(
    val level: LiquidityLevel,
    val sweepCandleIndex: Int,
    val sweepTimeMs: Long,
    val sweepExtremePrice: Double,
    val rejectionClosePrice: Double,
    val sweepDepthAtr: Double,
    val wickRejectionRatio: Double,
    val side: LiquiditySide,
    val isConfirmedWithDisplacement: Boolean
)

enum class ZoneDirection {
    BULLISH,
    BEARISH
}

data class FairValueGap(
    val id: String,
    val direction: ZoneDirection,
    val top: Double,
    val bottom: Double,
    val consequentEncroachment: Double, // 50% midpoint
    val createdTimeMs: Long,
    val createdIndex: Int,
    val isMitigated: Boolean,
    val isInvalidated: Boolean,
    val hasDisplacement: Boolean
)

data class OrderBlock(
    val id: String,
    val direction: ZoneDirection,
    val top: Double,
    val bottom: Double,
    val createdTimeMs: Long,
    val createdIndex: Int,
    val isMitigated: Boolean,
    val isInvalidated: Boolean,
    val linkedBreakType: StructureBreakType?
)

enum class RsiDivergence {
    NONE,
    BULLISH_REGULAR,
    BEARISH_REGULAR
}

data class FibonacciLevels(
    val anchorHigh: Double,
    val anchorLow: Double,
    val isUpswing: Boolean,
    val level382: Double,
    val level500: Double,
    val level618: Double,
    val level705: Double,
    val level786: Double,
    val ext1272: Double,
    val ext1618: Double
)

data class TechnicalSnapshot(
    val ema9: Double?,
    val ema20: Double?,
    val ema50: Double?,
    val ema200: Double?,
    val ema9Series: List<Double?>,
    val ema20Series: List<Double?>,
    val ema50Series: List<Double?>,
    val ema200Series: List<Double?>,
    val rsi14: Double?,
    val rsiDivergence: RsiDivergence,
    val atr14: Double,
    val volatilityExpansionRatio: Double,
    val averageBodyToWickRatio: Double,
    val volumeSpikeRatio: Double?,
    val fibonacci: FibonacciLevels?
)

enum class MarketBias(val label: String) {
    BULLISH("BULLISH"),
    BEARISH("BEARISH"),
    NEUTRAL("NEUTRAL")
}

data class TimeframeAnalysis(
    val timeframe: Timeframe,
    val bias: MarketBias,
    val swings: List<SwingPoint>,
    val structureBreaks: List<StructureBreak>,
    val liquidityLevels: List<LiquidityLevel>,
    val recentSweeps: List<LiquiditySweep>,
    val fairValueGaps: List<FairValueGap>,
    val orderBlocks: List<OrderBlock>,
    val technicals: TechnicalSnapshot,
    val lastClosedCandle: Candle?
)
