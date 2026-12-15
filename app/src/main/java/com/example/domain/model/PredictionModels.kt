package com.example.domain.model

enum class MarketRegime(val label: String) {
    TRENDING_BULLISH("Trending Bullish"),
    TRENDING_BEARISH("Trending Bearish"),
    RANGING_ACCUMULATION("Ranging / Accumulation"),
    HIGH_VOLATILITY_EXPANSION("High-Volatility Expansion"),
    VOLATILITY_COMPRESSION("Volatility Compression")
}

enum class PredictedBehaviorType(val label: String) {
    SWEEP_SSL_MOVE_UP("Sweep SSL & Move Upward"),
    SWEEP_BSL_MOVE_DOWN("Sweep BSL & Move Downward"),
    CONTINUE_TOWARD_OPPOSING_LIQUIDITY("Continue Toward Opposing Liquidity"),
    REACT_FROM_FVG_OR_OB("React from FVG / Order Block"),
    CONTINUE_MOMENTUM("Continue Existing Momentum"),
    REVERSE_AFTER_LIQUIDITY_GRAB("Reverse After Liquidity Grab"),
    RANGE_CONSOLIDATION("Range Consolidation / Indecision")
}

enum class ConfidenceLevel(val label: String) {
    HIGH("HIGH CONFIDENCE"),
    MODERATE("MODERATE CONFIDENCE"),
    LOW("LOW CONFIDENCE"),
    INSUFFICIENT_EVIDENCE("INSUFFICIENT EVIDENCE")
}

enum class ForecastRecordStatus(val label: String) {
    ACTIVE("ACTIVE FORECAST"),
    REVISED("REVISED (ARCHIVED)"),
    TARGET_1_REACHED("TP1 REACHED"),
    TARGET_2_REACHED("TP2 REACHED"),
    TARGET_3_REACHED("TP3 REACHED"),
    INVALIDATED("INVALIDATED"),
    EXPIRED("EXPIRED");

    val isTerminal: Boolean
        get() = this == REVISED || this == TARGET_3_REACHED || this == INVALIDATED || this == EXPIRED
}

data class LiquidityTargetPrediction(
    val price: Double,
    val label: String,
    val category: LiquidityCategory,
    val side: LiquiditySide,
    val isExternal: Boolean,
    val reachProbability: Double, // 0.0..1.0
    val distancePoints: Double,
    val distanceAtr: Double,
    val tierRank: Int
)

data class ReversalZonePrediction(
    val zoneLow: Double,
    val zoneHigh: Double,
    val centerPrice: Double,
    val opposingDirection: SignalDirection,
    val strengthScore: Int, // 0..100
    val drivers: List<String>,
    val isDevelopingReversal: Boolean,
    val developingNote: String
)

data class MathematicalMarketMetrics(
    val atr1m: Double,
    val atr5m: Double,
    val atr15m: Double,
    val volatilityAdjustedExpectedMovePoints: Double,
    val returnDistributionMean: Double,
    val returnDistributionStdDev: Double,
    val returnSkewness: Double,
    val velocityPerBar: Double,
    val accelerationPerBar: Double,
    val trendStrengthScore: Double, // 0..100
    val regressionSlopeAtr: Double,
    val regressionR2: Double,
    val marketRegime: MarketRegime,
    val historicalSimilaritySamples: Int,
    val historicalMatchedDirectionRate: Double,
    val historicalMatchedTargetHitRate: Double,
    val expectedValueR: Double
)

data class ForecastEvidenceSnapshot(
    val lastSweepTimeMs: Long?,
    val lastSweepSide: LiquiditySide?,
    val lastBreakTimeMs: Long?,
    val lastBreakType: StructureBreakType?,
    val atrAtForecast: Double,
    val volatilityRatioAtForecast: Double,
    val liquidityPoolCount: Int,
    val directionMarginProb: Double
)

data class MarketForecast(
    val id: String,
    val symbol: String,
    val executionTimeframe: Timeframe,
    val createdAtMs: Long,
    val updatedAtMs: Long,
    val revisionNumber: Int = 1,
    val previousForecastId: String? = null,
    val revisionReason: String? = null,
    val status: ForecastRecordStatus = ForecastRecordStatus.ACTIVE,
    val currentPrice: Double,
    val predictedDirection: MarketBias,
    val predictedBehavior: PredictedBehaviorType,
    val confidenceLevel: ConfidenceLevel,
    val confidenceReason: String,
    val expectedMovePoints: Double,
    val expectedMoveMinPoints: Double,
    val expectedMoveMaxPoints: Double,
    val expectedMoveAtr: Double,
    val mostProbableTarget: LiquidityTargetPrediction?,
    val alternativeTargets: List<LiquidityTargetPrediction>,
    val target1: Double?,
    val target2: Double?,
    val target3: Double?,
    val reversalZone: ReversalZonePrediction?,
    val bullishContinuationProb: Double,
    val bearishContinuationProb: Double,
    val reversalProb: Double,
    val tp1Prob: Double,
    val tp2Prob: Double,
    val tp3Prob: Double,
    val slBeforeTpProb: Double,
    val plannedEntry: Double?,
    val structuralInvalidationLevel: Double?,
    val plannedStopLoss: Double?,
    val riskRewardTp1: Double?,
    val riskRewardTp2: Double?,
    val riskRewardTp3: Double?,
    val expectedTimeHorizonLabel: String,
    val expectedHorizonMinMinutes: Int,
    val expectedHorizonMaxMinutes: Int,
    val invalidationCondition: String,
    val detailedExplanation: String,
    val mathMetrics: MathematicalMarketMetrics,
    val multiTimeframeNotes: List<String>,
    val evidenceSnapshot: ForecastEvidenceSnapshot,
    val target1ReachedAtMs: Long? = null,
    val target2ReachedAtMs: Long? = null,
    val target3ReachedAtMs: Long? = null,
    val invalidatedAtMs: Long? = null
)

data class ForecastRegimeAccuracy(
    val regime: MarketRegime,
    val forecastsEvaluated: Int,
    val directionalAccuracyPercent: Double,
    val tp1HitRatePercent: Double,
    val slBeforeTpRatePercent: Double,
    val meanForecastErrorPoints: Double,
    val avgTimeToTargetMinutes: Double
)

data class ForecastTimeframeAccuracy(
    val timeframe: Timeframe,
    val forecastsEvaluated: Int,
    val directionalAccuracyPercent: Double,
    val tp1HitRatePercent: Double,
    val slBeforeTpRatePercent: Double,
    val meanTargetDistanceErrorPoints: Double,
    val avgTimeToTargetMinutes: Double
)

data class ForecastValidationSummary(
    val splitName: String,
    val symbol: String,
    val forecastsEvaluated: Int,
    val directionalAccuracyPercent: Double,
    val tp1HitRatePercent: Double,
    val tp2HitRatePercent: Double,
    val tp3HitRatePercent: Double,
    val slBeforeTpRatePercent: Double,
    val meanForecastErrorPoints: Double,
    val meanTargetDistanceErrorPoints: Double,
    val meanPredictedMovePoints: Double,
    val meanRealizedMovePoints: Double,
    val avgTimeToTargetMinutes: Double,
    val brierCalibrationError: Double,
    val predictedTp1ProbAvgPercent: Double,
    val empiricalTp1HitRatePercent: Double,
    val regimeBreakdowns: List<ForecastRegimeAccuracy>,
    val timeframeBreakdowns: List<ForecastTimeframeAccuracy>
)
