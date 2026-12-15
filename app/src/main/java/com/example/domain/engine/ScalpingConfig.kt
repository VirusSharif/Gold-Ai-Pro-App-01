package com.example.domain.engine

import com.example.domain.model.AssetClass
import com.example.domain.model.MarketSymbol
import com.example.domain.model.SupportedMarkets

/**
 * Instrument-specific 1-minute institutional scalping calibration.
 * Normalizes SL/TP/entry/spread/horizon across Metals, Crypto, and Forex
 * so high-nominal BTC prices never share distance thresholds with Gold or FX.
 */
data class InstrumentScalpingProfile(
    val symbol: String,
    val assetClass: AssetClass,
    val pipSize: Double,
    val minAtrPercentOfPrice: Double,
    val maxSlPercentOfPrice: Double,
    val maxTp1PercentOfPrice: Double,
    val maxTp3PercentOfPrice: Double,
    val minSlAtrMultiple: Double = 0.35,
    val preferredMinSlAtrMultiple: Double = 0.45,
    val preferredMaxSlAtrMultiple: Double = 1.15,
    val maxSlAtrMultiple: Double = 1.65,
    val preferredMaxTp1Rr: Double = 3.85,
    val preferredMaxTp2Rr: Double = 4.75,
    val maxTp3Rr: Double = 6.00,
    val maxTp1AtrMultiple: Double = 5.6,
    val maxTp3AtrMultiple: Double = 9.0,
    val estimatedSpreadPips: Double,
    val estimatedSlippagePips: Double,
    val maxSpreadToAtrRatio: Double = 0.35,
    val maxSpreadToSlRatio: Double = 0.34,
    val maxEntryChaseAtr: Double = 1.35,
    val maxConditionalZoneDistAtr: Double = 2.8,
    val maxHoldingMinutes: Int = 35
) {
    val estimatedSpreadPrice: Double get() = estimatedSpreadPips * pipSize
    val estimatedSlippagePrice: Double get() = estimatedSlippagePips * pipSize
}

object ScalpingProfiles {

    fun forSymbol(symbolCode: String): InstrumentScalpingProfile {
        val market: MarketSymbol = SupportedMarkets.find(symbolCode)
        return when (symbolCode.uppercase()) {
            "BTCUSDT" -> InstrumentScalpingProfile(
                symbol = "BTCUSDT",
                assetClass = AssetClass.CRYPTO,
                pipSize = market.pipSize,
                minAtrPercentOfPrice = 0.012,
                maxSlPercentOfPrice = 0.30,
                maxTp1PercentOfPrice = 0.95,
                maxTp3PercentOfPrice = 1.65,
                estimatedSpreadPips = 2.5,
                estimatedSlippagePips = 1.5,
                maxHoldingMinutes = 35
            )
            "ETHUSDT" -> InstrumentScalpingProfile(
                symbol = "ETHUSDT",
                assetClass = AssetClass.CRYPTO,
                pipSize = market.pipSize,
                minAtrPercentOfPrice = 0.015,
                maxSlPercentOfPrice = 0.38,
                maxTp1PercentOfPrice = 1.15,
                maxTp3PercentOfPrice = 1.95,
                estimatedSpreadPips = 2.0,
                estimatedSlippagePips = 1.5,
                maxHoldingMinutes = 35
            )
            "SOLUSDT", "BNBUSDT", "XRPUSDT" -> InstrumentScalpingProfile(
                symbol = symbolCode.uppercase(),
                assetClass = AssetClass.CRYPTO,
                pipSize = market.pipSize,
                minAtrPercentOfPrice = 0.020,
                maxSlPercentOfPrice = 0.42,
                maxTp1PercentOfPrice = 1.30,
                maxTp3PercentOfPrice = 2.20,
                estimatedSpreadPips = 2.5,
                estimatedSlippagePips = 1.5,
                maxHoldingMinutes = 35
            )
            "XAUUSD" -> InstrumentScalpingProfile(
                symbol = "XAUUSD",
                assetClass = AssetClass.METALS,
                pipSize = market.pipSize,
                minAtrPercentOfPrice = 0.010,
                maxSlPercentOfPrice = 0.35,
                maxTp1PercentOfPrice = 1.05,
                maxTp3PercentOfPrice = 1.80,
                estimatedSpreadPips = 2.2,
                estimatedSlippagePips = 0.6,
                maxHoldingMinutes = 30
            )
            "XAGUSD" -> InstrumentScalpingProfile(
                symbol = "XAGUSD",
                assetClass = AssetClass.METALS,
                pipSize = market.pipSize,
                minAtrPercentOfPrice = 0.015,
                maxSlPercentOfPrice = 0.42,
                maxTp1PercentOfPrice = 1.25,
                maxTp3PercentOfPrice = 2.10,
                estimatedSpreadPips = 0.7,
                estimatedSlippagePips = 0.2,
                maxHoldingMinutes = 30
            )
            else -> InstrumentScalpingProfile(
                symbol = symbolCode.uppercase(),
                assetClass = AssetClass.FOREX,
                pipSize = market.pipSize,
                minAtrPercentOfPrice = 0.004,
                maxSlPercentOfPrice = 0.16,
                maxTp1PercentOfPrice = 0.50,
                maxTp3PercentOfPrice = 0.85,
                estimatedSpreadPips = 0.6,
                estimatedSlippagePips = 0.2,
                maxHoldingMinutes = 32
            )
        }
    }
}

/**
 * Configurable parameters for the Smart Micro-Liquidity Scalping Engine.
 * - Score 80-100: High-quality setup
 * - Score 70-79: Valid scalp candidate (default threshold = 70)
 * - Score 60-69: Watch for confirmation
 * - Below 60: Reject
 */
data class ScalpingEngineConfig(
    val minRiskRewardTp1: Double = 3.0,
    val atrStopBufferMultiplier: Double = 0.12,
    val minSlAtrMultiple: Double = 0.35,
    val maxSlAtrMultiple: Double = 1.65,
    val minScoreThreshold: Int = 70,
    val watchScoreThreshold: Int = 60,
    val maxSweepAgeBars1m: Int = 18,
    val maxVolatilityExpansionRatio: Double = 3.4,
    val signalCooldownMs: Long = 120_000L,
    val conditionalTriggerMethod: com.example.domain.model.EntryTriggerMethod =
        com.example.domain.model.EntryTriggerMethod.ZONE_REJECTION_CLOSE
)
