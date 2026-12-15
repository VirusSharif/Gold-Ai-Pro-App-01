package com.example.domain.engine

import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.FairValueGap
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.LiquidityLevel
import com.example.domain.model.LiquiditySide
import com.example.domain.model.LiquiditySweep
import com.example.domain.model.MarketBias
import com.example.domain.model.OrderBlock
import com.example.domain.model.ProactiveScenario
import com.example.domain.model.ProactiveSetupState
import com.example.domain.model.RsiDivergence
import com.example.domain.model.ScalpSetupModel
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.StructureBreakType
import com.example.domain.model.SwingType
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.TradeSignal
import com.example.domain.model.ZoneDirection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Anticipatory Dual-Scenario Liquidity Planner & Lightweight Live-Tick Monitor.
 */
object ProactiveScenarioPlanner {

    data class EvalSnapshot(
        val direction: SignalDirection,
        val confirmationScore: ScoreBreakdown,
        val hasSweep: Boolean,
        val sweep: LiquiditySweep?,
        val hasStructureConfirm: Boolean,
        val hasPriceActionConfirm: Boolean,
        val signal: TradeSignal?,
        val missingReasons: List<String>,
        val holdingLabel: String,
        val setupModel: ScalpSetupModel? = null,
        val rationaleSummary: String = ""
    )

    fun buildScenario(
        symbol: String,
        direction: SignalDirection,
        eval: EvalSnapshot,
        profile: InstrumentScalpingProfile,
        config: ScalpingEngineConfig,
        closedM1: List<Candle>,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m1: TimeframeAnalysis,
        bid: Double?,
        ask: Double?,
        nowMs: Long
    ): ProactiveScenario {
        val lastClosed = closedM1.lastOrNull()
        val currentPrice = lastClosed?.close ?: 0.0
        val atr1m = m1.technicals.atr14
        val isBuy = direction == SignalDirection.BUY
        val tech = m1.technicals

        // 1. If a confirmed/conditional TradeSignal already exists for this direction, mirror & lock it
        val liveSig = eval.signal
        if (liveSig != null) {
            val prepBreakdown = ScoreBreakdown.create6Factor(
                liquidityContextPts = 25,
                fvgObReactionPts = eval.confirmationScore.boundedFvgObPts,
                priceActionConfirmPts = eval.confirmationScore.boundedPriceActionPts,
                microStructurePts = 15,
                shortTermTrendPts = eval.confirmationScore.boundedHtfPts,
                momentumVolatilityPts = eval.confirmationScore.boundedVolatilityPts
            )
            val sweepLow = if (isBuy) min(liveSig.stopLoss, liveSig.liquiditySweepLevel ?: liveSig.entryPrice) else (liveSig.liquiditySweepLevel ?: liveSig.entryPrice)
            val sweepHigh = if (isBuy) (liveSig.liquiditySweepLevel ?: liveSig.entryPrice) else max(liveSig.stopLoss, liveSig.liquiditySweepLevel ?: liveSig.entryPrice)
            val distAtr = if (atr1m > 1e-9) abs(currentPrice - liveSig.entryPrice) / atr1m else 0.0
            return ProactiveScenario(
                symbol = symbol,
                direction = direction,
                state = ProactiveSetupState.ACTIVE_SIGNAL,
                statusHeadline = "${direction.label} ACTIVE • ${liveSig.setupType} (${liveSig.scoreBreakdown.totalScore}/100)",
                currentPrice = currentPrice,
                preparationBreakdown = prepBreakdown,
                scoreBreakdown = liveSig.scoreBreakdown.clamped(),
                targetLiquidityLevel = liveSig.liquiditySweepLevel,
                targetLiquidityLabel = liveSig.liquiditySweepLabel,
                expectedSweepZoneLow = sweepLow,
                expectedSweepZoneHigh = sweepHigh,
                entryZoneLow = liveSig.entryZoneLow,
                entryZoneHigh = liveSig.entryZoneHigh,
                plannedEntryPrice = liveSig.entryPrice,
                stopLoss = liveSig.stopLoss,
                tp1 = liveSig.tp1,
                tp2 = liveSig.tp2,
                tp3 = liveSig.tp3,
                riskRewardTp1 = liveSig.riskRewardTp1,
                riskRewardTp2 = liveSig.riskRewardTp2,
                riskRewardTp3 = liveSig.riskRewardTp3,
                slAtrMultiple = liveSig.slAtrMultiple,
                atr1m = atr1m,
                expectedHoldLabel = liveSig.expectedHoldLabel,
                requiredCandleBehavior = liveSig.validityConditions,
                confirmationChecklist = listOf(
                    "[OK] ${liveSig.liquiditySweepLabel}",
                    "[OK] ${liveSig.marketStructureConfirmation}",
                    "[OK] ${liveSig.fvgOrObInfo}",
                    "[OK] Score ${liveSig.scoreBreakdown.totalScore}/100 (${liveSig.scoreTier.label})"
                ),
                expirationCondition = liveSig.invalidationConditions,
                expiresAtMs = liveSig.expiresAtMs,
                invalidationPrice = liveSig.stopLoss,
                invalidationReason = null,
                distanceToTriggerAtr = distAtr,
                htfBias15m = m15.bias,
                mtfBias5m = m5.bias,
                ltfBias3m = m3.bias,
                evaluatedAtMs = nowMs,
                isLockedFromActiveSignal = true,
                setupModel = liveSig.setupModel,
                rationaleSummary = liveSig.rationaleSummary
            )
        }

        // Insufficient history or dead/corrupt ATR -> SCANNING
        if (lastClosed == null || closedM1.size < 20 || atr1m <= 1e-9 || currentPrice <= 0.0) {
            val zero = ScoreBreakdown.create6Factor(0, 0, 0, 0, 0, 0)
            return ProactiveScenario(
                symbol = symbol,
                direction = direction,
                state = ProactiveSetupState.SCANNING,
                statusHeadline = "Scanning ${direction.label} micro-liquidity (warming bars)",
                currentPrice = currentPrice,
                preparationBreakdown = zero,
                scoreBreakdown = zero,
                targetLiquidityLevel = null,
                targetLiquidityLabel = "Collecting >= 20 closed execution candles",
                expectedSweepZoneLow = null,
                expectedSweepZoneHigh = null,
                entryZoneLow = null,
                entryZoneHigh = null,
                plannedEntryPrice = null,
                stopLoss = null,
                tp1 = null,
                tp2 = null,
                tp3 = null,
                riskRewardTp1 = null,
                riskRewardTp2 = null,
                riskRewardTp3 = null,
                slAtrMultiple = null,
                atr1m = atr1m,
                expectedHoldLabel = "--",
                requiredCandleBehavior = "Awaiting sufficient history for ${direction.label} scan.",
                confirmationChecklist = listOf("[..] Load >= 20 closed candles"),
                expirationCondition = "Auto-updates on next closed 1M bar.",
                expiresAtMs = nowMs + 15 * 60_000L,
                htfBias15m = m15.bias,
                mtfBias5m = m5.bias,
                ltfBias3m = m3.bias,
                evaluatedAtMs = nowMs,
                setupModel = eval.setupModel,
                rationaleSummary = eval.rationaleSummary
            )
        }

        val rawSpread = if (bid != null && ask != null && ask >= bid && bid > 0.0) {
            ask - bid
        } else {
            profile.estimatedSpreadPrice
        }
        val atrPercent = (atr1m / currentPrice) * 100.0
        val spreadToAtr = rawSpread / atr1m
        val volRegimeValid = atrPercent >= profile.minAtrPercentOfPrice &&
            tech.volatilityExpansionRatio <= config.maxVolatilityExpansionRatio
        val spreadValid = spreadToAtr <= profile.maxSpreadToAtrRatio

        // 2. Collect real target liquidity pool for this direction:
        //    BUY  -> Sell-Side Liquidity (SSL/EQL/PDL/PWL/Session Low/Swing Low) BELOW price (or already swept!)
        //    SELL -> Buy-Side Liquidity (BSL/EQH/PDH/PWH/Session High/Swing High) ABOVE price (or already swept!)
        val targetSide = if (isBuy) LiquiditySide.SELL_SIDE else LiquiditySide.BUY_SIDE
        val opposingPools = collectOpposingTargets(isBuy = isBuy, m1 = m1, m3 = m3, m5 = m5, m15 = m15)
        val effectiveMinTp1Rr = config.minRiskRewardTp1.coerceIn(1.0, 4.0)
        val sweepAlreadyRejected = eval.missingReasons.any {
            it.contains("liquidity target", ignoreCase = true) ||
                it.contains("exceeds", ignoreCase = true) ||
                it.contains("SL", ignoreCase = false)
        }
        val sweep = if (sweepAlreadyRejected) {
            null
        } else {
            eval.sweep?.takeIf {
                val barsAgo = (closedM1.lastIndex - it.sweepCandleIndex).coerceAtLeast(0)
                barsAgo <= 4 && abs(currentPrice - it.level.price) <= atr1m * 1.0
            }
        }
        val targetPool: LiquidityLevel? = sweep?.level ?: findNearestEntryLiquidityPool(
            isBuy = isBuy,
            currentPrice = currentPrice,
            atr1m = atr1m,
            m1 = m1,
            m3 = m3,
            m5 = m5,
            m15 = m15,
            buffer = atr1m * config.atrStopBufferMultiplier + rawSpread * 0.5,
            minTp1Rr = effectiveMinTp1Rr,
            opposingPools = opposingPools,
            profile = profile
        )

        if (targetPool == null) {
            val prep = ScoreBreakdown.create6Factor(
                liquidityContextPts = 0,
                fvgObReactionPts = 0,
                priceActionConfirmPts = 0,
                microStructurePts = 4,
                shortTermTrendPts = computeDirectionalHtfPts(isBuy, false, m30, m15, m5, m3),
                momentumVolatilityPts = if (volRegimeValid && spreadValid) 6 else 0
            )
            return ProactiveScenario(
                symbol = symbol,
                direction = direction,
                state = ProactiveSetupState.SCANNING,
                statusHeadline = "Scanning ${direction.label}: no clean nearby ${if (isBuy) "SSL" else "BSL"} pool within scalp reach",
                currentPrice = currentPrice,
                preparationBreakdown = prep,
                scoreBreakdown = eval.confirmationScore.clamped(),
                targetLiquidityLevel = null,
                targetLiquidityLabel = if (isBuy) "No nearby SSL/EQL/PDL pool below price" else "No nearby BSL/EQH/PDH pool above price",
                expectedSweepZoneLow = null,
                expectedSweepZoneHigh = null,
                entryZoneLow = null,
                entryZoneHigh = null,
                plannedEntryPrice = null,
                stopLoss = null,
                tp1 = null,
                tp2 = null,
                tp3 = null,
                riskRewardTp1 = null,
                riskRewardTp2 = null,
                riskRewardTp3 = null,
                slAtrMultiple = null,
                atr1m = atr1m,
                expectedHoldLabel = "--",
                requiredCandleBehavior = if (isBuy) {
                    "Wait for a fresh 1M swing low / SSL / Bullish FVG zone before preparing LONG."
                } else {
                    "Wait for a fresh 1M swing high / BSL / Bearish FVG zone before preparing SHORT."
                },
                confirmationChecklist = buildChecklist(isBuy, eval, config, hasLiquidityTarget = false),
                expirationCondition = "Re-scans automatically on every closed 1M bar.",
                expiresAtMs = nowMs + 10 * 60_000L,
                invalidationReason = "No nearby ${if (isBuy) "sell-side" else "buy-side"} liquidity within 6x ATR.",
                htfBias15m = m15.bias,
                mtfBias5m = m5.bias,
                ltfBias3m = m3.bias,
                evaluatedAtMs = nowMs,
                setupModel = eval.setupModel,
                rationaleSummary = eval.rationaleSummary
            )
        }

        // 3. Identify nearby directional FVG & Order Block for anticipatory entry zone
        val targetZoneDir = if (isBuy) ZoneDirection.BULLISH else ZoneDirection.BEARISH
        val maxLookbackZoneDist = atr1m * 4.5
        val fvgZone: FairValueGap? = m1.fairValueGaps
            .filter { it.direction == targetZoneDir && !it.isInvalidated }
            .filter { abs(currentPrice - it.consequentEncroachment) <= maxLookbackZoneDist }
            .lastOrNull()
            ?: m3.fairValueGaps
                .filter { it.direction == targetZoneDir && !it.isInvalidated }
                .lastOrNull { abs(currentPrice - it.consequentEncroachment) <= maxLookbackZoneDist }

        val obZone: OrderBlock? = m1.orderBlocks
            .filter { it.direction == targetZoneDir && !it.isInvalidated }
            .filter { abs(it.top - it.bottom) <= atr1m * 1.9 && abs(currentPrice - (if (isBuy) it.top else it.bottom)) <= maxLookbackZoneDist }
            .lastOrNull()

        // 4. Compute expected sweep zone, conditional entry, and strict 1M structural SL
        val expectedSweepLow: Double
        val expectedSweepHigh: Double
        val plannedEntry: Double
        val entryZoneLow: Double
        val entryZoneHigh: Double
        val structuralSl: Double

        val buffer = atr1m * config.atrStopBufferMultiplier + rawSpread * 0.5
        if (sweep != null) {
            expectedSweepLow = if (isBuy) sweep.sweepExtremePrice else sweep.level.price
            expectedSweepHigh = if (isBuy) sweep.level.price else sweep.sweepExtremePrice

            // After sweep: prefer FVG proximal / CE or OB edge, else tight reclaim trigger
            if (fvgZone != null && !fvgZone.isMitigated) {
                val range = (fvgZone.top - fvgZone.bottom).coerceAtLeast(0.0)
                plannedEntry = if (isBuy) fvgZone.bottom + range * 0.80 else fvgZone.top - range * 0.80
                entryZoneLow = fvgZone.bottom
                entryZoneHigh = fvgZone.top
            } else if (obZone != null && !obZone.isMitigated) {
                plannedEntry = if (isBuy) obZone.top else obZone.bottom
                entryZoneLow = obZone.bottom
                entryZoneHigh = obZone.top
            } else {
                plannedEntry = if (isBuy) max(sweep.rejectionClosePrice, lastClosed.close) else min(sweep.rejectionClosePrice, lastClosed.close)
                entryZoneLow = if (isBuy) sweep.level.price else plannedEntry - atr1m * 0.25
                entryZoneHigh = if (isBuy) plannedEntry + atr1m * 0.25 else sweep.level.price
            }

            val startIdx = sweep.sweepCandleIndex.coerceIn(0, closedM1.lastIndex)
            val localExt = if (isBuy) {
                min(sweep.sweepExtremePrice, closedM1.subList(startIdx, closedM1.size).minOf { it.low })
            } else {
                max(sweep.sweepExtremePrice, closedM1.subList(startIdx, closedM1.size).maxOf { it.high })
            }
            val rawAnchor = if (isBuy) localExt - buffer else localExt + buffer
            val minRisk = atr1m * config.minSlAtrMultiple
            val rawRisk = abs(plannedEntry - rawAnchor)
            val finalRisk = max(rawRisk, minRisk)
            structuralSl = if (isBuy) plannedEntry - finalRisk else plannedEntry + finalRisk
        } else {
            // Anticipatory pre-sweep or FVG tap plan with tight micro SL
            val expectedSweepDepth = atr1m * 0.22
            if (isBuy) {
                expectedSweepLow = targetPool.price - expectedSweepDepth
                expectedSweepHigh = targetPool.price
                val baseAnchor = expectedSweepLow - atr1m * 0.10 - buffer
                val fvgEntry = fvgZone?.takeIf { !it.isInvalidated }?.let { it.bottom + (it.top - it.bottom) * 0.60 }
                val obEntry = obZone?.top
                val fvgAnchorOk = fvgEntry != null && abs(fvgEntry - baseAnchor) <= atr1m * 0.85 && fvgEntry > targetPool.price - atr1m * 0.2
                val obAnchorOk = obEntry != null && abs(obEntry - baseAnchor) <= atr1m * 0.85 && obEntry > targetPool.price - atr1m * 0.2
                val reclaimEntry = when {
                    fvgAnchorOk -> fvgEntry!!
                    obAnchorOk -> obEntry!!
                    else -> targetPool.price + atr1m * 0.10
                }
                plannedEntry = reclaimEntry
                entryZoneLow = if (fvgAnchorOk) fvgZone!!.bottom else targetPool.price
                entryZoneHigh = if (fvgAnchorOk) fvgZone!!.top else (plannedEntry + atr1m * 0.22)
                val rawRisk = max(plannedEntry - baseAnchor, atr1m * 0.45)
                structuralSl = plannedEntry - rawRisk
            } else {
                expectedSweepLow = targetPool.price
                expectedSweepHigh = targetPool.price + expectedSweepDepth
                val baseAnchor = expectedSweepHigh + atr1m * 0.10 + buffer
                val fvgEntry = fvgZone?.takeIf { !it.isInvalidated }?.let { it.top - (it.top - it.bottom) * 0.60 }
                val obEntry = obZone?.bottom
                val fvgAnchorOk = fvgEntry != null && abs(baseAnchor - fvgEntry) <= atr1m * 0.85 && fvgEntry < targetPool.price + atr1m * 0.2
                val obAnchorOk = obEntry != null && abs(baseAnchor - obEntry) <= atr1m * 0.85 && obEntry < targetPool.price + atr1m * 0.2
                val reclaimEntry = when {
                    fvgAnchorOk -> fvgEntry!!
                    obAnchorOk -> obEntry!!
                    else -> targetPool.price - atr1m * 0.10
                }
                plannedEntry = reclaimEntry
                entryZoneLow = if (fvgAnchorOk) fvgZone!!.bottom else (plannedEntry - atr1m * 0.22)
                entryZoneHigh = if (fvgAnchorOk) fvgZone!!.top else targetPool.price
                val rawRisk = max(baseAnchor - plannedEntry, atr1m * 0.45)
                structuralSl = plannedEntry + rawRisk
            }
        }

        val plannedRisk = abs(plannedEntry - structuralSl)
        val slAtrMult = plannedRisk / atr1m
        val slPct = if (plannedEntry > 0.0) (plannedRisk / plannedEntry) * 100.0 else 999.0

        // 5. Compute genuine opposing liquidity targets for planned TP1/TP2/TP3 (prioritizing 1:3, 1:4, 1:5)
        val targets = calculateAnticipatedTargets(
            isBuy = isBuy,
            entryPrice = plannedEntry,
            risk = plannedRisk,
            minTp1Rr = effectiveMinTp1Rr,
            pools = opposingPools,
            atr = atr1m,
            profile = profile
        )

        // 6. Check strict risk/geometry/volatility/spread invalidations
        var invalidationReason: String? = null
        val maxAllowedAtr = max(config.maxSlAtrMultiple, profile.maxSlAtrMultiple)
        when {
            !volRegimeValid -> invalidationReason = if (atrPercent < profile.minAtrPercentOfPrice) {
                "1M ATR too compressed (${String.format(Locale.US, "%.4f", atrPercent)}%)"
            } else {
                "Volatility spike (${String.format(Locale.US, "%.2f", tech.volatilityExpansionRatio)}x avg ATR) exceeds cap"
            }
            !spreadValid -> invalidationReason = "Spread (${formatPrice(rawSpread, symbol)}) exceeds ${String.format(Locale.US, "%.0f", profile.maxSpreadToAtrRatio * 100)}% of 1M ATR"
            slAtrMult > maxAllowedAtr -> invalidationReason = "Structural 1M SL (${String.format(Locale.US, "%.2f", slAtrMult)}x ATR) exceeds ${maxAllowedAtr}x ATR cap"
            slPct > profile.maxSlPercentOfPrice -> invalidationReason = "SL (${String.format(Locale.US, "%.3f", slPct)}%) exceeds ${profile.symbol} cap (${profile.maxSlPercentOfPrice}%)"
            (rawSpread / plannedRisk.coerceAtLeast(1e-9)) > profile.maxSpreadToSlRatio -> invalidationReason = "Spread consumes > ${String.format(Locale.US, "%.0f", profile.maxSpreadToSlRatio * 100)}% of SL"
            targets == null -> invalidationReason = "No nearby opposing ${if (isBuy) "BSL" else "SSL"} target >= 1:${String.format(Locale.US, "%.1f", effectiveMinTp1Rr)} within scalp reach"
            sweep != null && ((isBuy && lastClosed.close < expectedSweepLow) || (!isBuy && lastClosed.close > expectedSweepHigh)) ->
                invalidationReason = "Candle closed beyond sweep extreme (${formatPrice(if (isBuy) expectedSweepLow else expectedSweepHigh, symbol)}) without rejection"
            sweep != null && abs(currentPrice - plannedEntry) > atr1m * profile.maxConditionalZoneDistAtr ->
                invalidationReason = "Price extended > ${profile.maxConditionalZoneDistAtr}x ATR from entry zone (anti-chase)"
        }

        val tp1 = targets?.first
        val tp2 = targets?.second
        val tp3 = targets?.third
        val rr1 = tp1?.let { abs(it - plannedEntry) / plannedRisk.coerceAtLeast(1e-9) }
        val rr2 = tp2?.let { abs(it - plannedEntry) / plannedRisk.coerceAtLeast(1e-9) }
        val rr3 = tp3?.let { abs(it - plannedEntry) / plannedRisk.coerceAtLeast(1e-9) }

        val distToTriggerAtr = if (sweep != null) {
            abs(currentPrice - plannedEntry) / atr1m
        } else {
            abs(currentPrice - targetPool.price) / atr1m
        }

        // 7. Compute Preparation Score (0-100) using exact 6-factor caps (25/20/20/15/10/10)
        val isMajorPool = targetPool.isExternal || targetPool.category in setOf(
            LiquidityCategory.EQH, LiquidityCategory.EQL,
            LiquidityCategory.PDH, LiquidityCategory.PDL,
            LiquidityCategory.PWH, LiquidityCategory.PWL,
            LiquidityCategory.SESSION_HIGH, LiquidityCategory.SESSION_LOW
        )
        val prepLiqPts = when {
            sweep != null && isMajorPool -> 25
            sweep != null -> 22
            isMajorPool && distToTriggerAtr <= 1.25 -> 22
            distToTriggerAtr <= 1.25 -> 19
            else -> 15
        }
        val prepFvgObPts = when {
            fvgZone != null && !fvgZone.isInvalidated && fvgZone.hasDisplacement -> 18
            fvgZone != null || obZone != null -> 15
            targets != null -> 10
            else -> 3
        }
        val prepPaPts = when {
            eval.hasPriceActionConfirm -> 18
            targets != null && slAtrMult in 0.35..1.4 -> 14
            targets != null -> 10
            else -> 4
        }
        val prepStructPts = when {
            eval.hasStructureConfirm && targets != null -> 15
            (fvgZone != null || obZone != null) && targets != null -> 11
            targets != null -> 8
            else -> 3
        }
        val prepTrendPts = computeDirectionalHtfPts(isBuy, isMajorPool && sweep != null, m30, m15, m5, m3)
        val prepMomVolPts = if (volRegimeValid && spreadValid && invalidationReason == null) {
            if (slAtrMult in 0.35..1.35) 10 else 8
        } else if (volRegimeValid && spreadValid) {
            5
        } else 0

        val prepBreakdown = ScoreBreakdown.create6Factor(
            liquidityContextPts = prepLiqPts,
            fvgObReactionPts = prepFvgObPts,
            priceActionConfirmPts = prepPaPts,
            microStructurePts = prepStructPts,
            shortTermTrendPts = prepTrendPts,
            momentumVolatilityPts = prepMomVolPts
        )

        // 8. Determine exact proactive state
        val state = when {
            invalidationReason != null -> ProactiveSetupState.INVALIDATED
            sweep != null || distToTriggerAtr <= 1.25 -> ProactiveSetupState.WAITING_FOR_TRIGGER
            prepBreakdown.totalScore >= 45 -> ProactiveSetupState.SETUP_PREPARED
            else -> ProactiveSetupState.SCANNING
        }

        val liqLabel = "${targetPool.category.shortLabel} @ ${formatPrice(targetPool.price, symbol)}"
        val requiredCandleBehavior = buildRequiredBehavior(
            isBuy = isBuy,
            hasSweep = sweep != null,
            hasStructure = eval.hasStructureConfirm,
            targetPool = targetPool,
            fvgZone = fvgZone,
            obZone = obZone,
            plannedEntry = plannedEntry,
            symbol = symbol,
            minScoreThreshold = config.minScoreThreshold
        )
        val checklist = buildChecklist(isBuy, eval, config, hasLiquidityTarget = true)
        val invalidationPrice = structuralSl
        val expirationCondition = if (isBuy) {
            "Expires in 20m if ${targetPool.category.shortLabel} stays unswept, or invalidates on 1M close < ${formatPrice(structuralSl, symbol)}."
        } else {
            "Expires in 20m if ${targetPool.category.shortLabel} stays unswept, or invalidates on 1M close > ${formatPrice(structuralSl, symbol)}."
        }
        val headline = when (state) {
            ProactiveSetupState.WAITING_FOR_TRIGGER ->
                if (sweep != null) "${direction.label} TRIGGER WATCH • ${targetPool.category.shortLabel} swept, awaiting CHoCH/entry"
                else "${direction.label} IN SWEEP ZONE • ${String.format(Locale.US, "%.2f", distToTriggerAtr)}x ATR to $liqLabel"
            ProactiveSetupState.SETUP_PREPARED ->
                "${direction.label} PREPARED • Watch $liqLabel (${String.format(Locale.US, "%.2f", distToTriggerAtr)}x ATR away)"
            ProactiveSetupState.INVALIDATED ->
                "${direction.label} INVALIDATED • $invalidationReason"
            else ->
                "${direction.label} SCANNING • Monitoring $liqLabel"
        }

        return ProactiveScenario(
            symbol = symbol,
            direction = direction,
            state = state,
            statusHeadline = headline,
            currentPrice = currentPrice,
            preparationBreakdown = prepBreakdown,
            scoreBreakdown = eval.confirmationScore.clamped(),
            targetLiquidityLevel = targetPool.price,
            targetLiquidityLabel = liqLabel,
            expectedSweepZoneLow = expectedSweepLow,
            expectedSweepZoneHigh = expectedSweepHigh,
            entryZoneLow = entryZoneLow,
            entryZoneHigh = entryZoneHigh,
            plannedEntryPrice = plannedEntry,
            stopLoss = structuralSl,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            riskRewardTp1 = rr1,
            riskRewardTp2 = rr2,
            riskRewardTp3 = rr3,
            slAtrMultiple = slAtrMult,
            atr1m = atr1m,
            expectedHoldLabel = eval.holdingLabel,
            requiredCandleBehavior = requiredCandleBehavior,
            confirmationChecklist = checklist,
            expirationCondition = expirationCondition,
            expiresAtMs = nowMs + 20 * 60_000L,
            invalidationPrice = invalidationPrice,
            invalidationReason = invalidationReason,
            distanceToTriggerAtr = distToTriggerAtr,
            htfBias15m = m15.bias,
            mtfBias5m = m5.bias,
            ltfBias3m = m3.bias,
            evaluatedAtMs = nowMs,
            isLockedFromActiveSignal = false,
            setupModel = eval.setupModel,
            rationaleSummary = eval.rationaleSummary.ifBlank { requiredCandleBehavior }
        )
    }

    /**
     * Lightweight O(1) live-tick monitor for prepared scenarios.
     * NEVER performs full historical SMC computation on price ticks and NEVER mutates ACTIVE_SIGNAL levels.
     */
    fun monitorWithLiveTick(
        result: SignalEngineResult,
        livePrice: Double,
        bid: Double? = null,
        ask: Double? = null,
        nowMs: Long = System.currentTimeMillis()
    ): SignalEngineResult {
        if (livePrice <= 0.0) return result
        val updatedBull = result.bullishScenario?.let { monitorSingleScenario(it, livePrice, bid, ask, nowMs) }
        val updatedBear = result.bearishScenario?.let { monitorSingleScenario(it, livePrice, bid, ask, nowMs) }
        val nextScannerState = resolveScannerState(result.activeSignal, updatedBull, updatedBear)
        return result.copy(
            bullishScenario = updatedBull,
            bearishScenario = updatedBear,
            scannerState = nextScannerState
        )
    }

    fun resolveScannerState(
        activeSignal: TradeSignal?,
        bullish: ProactiveScenario?,
        bearish: ProactiveScenario?
    ): ProactiveSetupState {
        if (activeSignal != null && !activeSignal.status.isTerminalOutcome) {
            return ProactiveSetupState.ACTIVE_SIGNAL
        }
        val states = listOfNotNull(bullish?.state, bearish?.state)
        return when {
            ProactiveSetupState.ACTIVE_SIGNAL in states -> ProactiveSetupState.ACTIVE_SIGNAL
            ProactiveSetupState.WAITING_FOR_TRIGGER in states -> ProactiveSetupState.WAITING_FOR_TRIGGER
            ProactiveSetupState.SETUP_PREPARED in states -> ProactiveSetupState.SETUP_PREPARED
            ProactiveSetupState.SCANNING in states -> ProactiveSetupState.SCANNING
            ProactiveSetupState.INVALIDATED in states -> ProactiveSetupState.INVALIDATED
            ProactiveSetupState.EXPIRED in states -> ProactiveSetupState.EXPIRED
            else -> ProactiveSetupState.SCANNING
        }
    }

    private fun monitorSingleScenario(
        scenario: ProactiveScenario,
        livePrice: Double,
        bid: Double?,
        ask: Double?,
        nowMs: Long
    ): ProactiveScenario {
        // Active signal levels are immutable once triggered
        if (scenario.isLockedFromActiveSignal || scenario.state == ProactiveSetupState.ACTIVE_SIGNAL) {
            return scenario.copy(currentPrice = livePrice)
        }
        if (scenario.state == ProactiveSetupState.INVALIDATED || scenario.state == ProactiveSetupState.EXPIRED) {
            return scenario.copy(currentPrice = livePrice)
        }

        val atr = scenario.atr1m.coerceAtLeast(1e-9)
        val isBuy = scenario.direction == SignalDirection.BUY
        val checkPrice = if (isBuy) (bid ?: livePrice) else (ask ?: livePrice)

        // 1. Expiration check
        if (nowMs >= scenario.expiresAtMs) {
            return scenario.copy(
                state = ProactiveSetupState.EXPIRED,
                currentPrice = livePrice,
                invalidationReason = "Scenario window expired; awaiting fresh setup on next 1M close.",
                statusHeadline = "${scenario.direction.label} EXPIRED • Re-scanning next 1M candle"
            )
        }

        // 2. Hard invalidation check: price breaks straight through planned SL / sweep invalidation
        val invPrice = scenario.invalidationPrice
        if (invPrice != null) {
            val breached = if (isBuy) checkPrice <= invPrice else checkPrice >= invPrice
            if (breached) {
                val pTxt = formatPrice(invPrice, scenario.symbol)
                return scenario.copy(
                    state = ProactiveSetupState.INVALIDATED,
                    currentPrice = livePrice,
                    invalidationReason = "Live price breached invalidation SL ($pTxt) without rejection.",
                    statusHeadline = "${scenario.direction.label} INVALIDATED • Breached $pTxt"
                )
            }
        }

        // 3. Anti-chasing expiration: price already ran past TP1 before sweep/entry occurred
        val tp1 = scenario.tp1
        val targetLiq = scenario.targetLiquidityLevel
        if (tp1 != null && targetLiq != null && scenario.confirmationScore < 80) {
            val ranPastTp1 = if (isBuy) livePrice >= tp1 else livePrice <= tp1
            if (ranPastTp1 && scenario.state == ProactiveSetupState.SETUP_PREPARED) {
                return scenario.copy(
                    state = ProactiveSetupState.EXPIRED,
                    currentPrice = livePrice,
                    invalidationReason = "Price reached opposing TP1 (${formatPrice(tp1, scenario.symbol)}) before sweeping ${scenario.targetLiquidityLabel}.",
                    statusHeadline = "${scenario.direction.label} EXPIRED • Liquidity target reached without fill"
                )
            }
        }

        // 4. Proximity & Intrabar Entry Zone update (SETUP_PREPARED <-> WAITING_FOR_TRIGGER)
        val inEntryZone = scenario.entryZoneLow != null &&
            scenario.entryZoneHigh != null &&
            livePrice in min(scenario.entryZoneLow, scenario.entryZoneHigh)..max(scenario.entryZoneLow, scenario.entryZoneHigh)
        val refLevel = scenario.targetLiquidityLevel ?: scenario.plannedEntryPrice
        val distAtr = refLevel?.let { abs(livePrice - it) / atr }
        val nextState = when {
            inEntryZone -> ProactiveSetupState.WAITING_FOR_TRIGGER
            distAtr != null && distAtr <= 1.25 -> ProactiveSetupState.WAITING_FOR_TRIGGER
            distAtr != null && distAtr > 1.65 && scenario.confirmationScore < 60 -> ProactiveSetupState.SETUP_PREPARED
            else -> scenario.state
        }
        val nextHeadline = when {
            inEntryZone -> "${scenario.direction.label} IN ENTRY ZONE • Awaiting reaction confirmation"
            nextState == ProactiveSetupState.WAITING_FOR_TRIGGER && distAtr != null ->
                "${scenario.direction.label} IN ZONE • ${String.format(Locale.US, "%.2f", distAtr)}x ATR to ${scenario.targetLiquidityLabel}"
            nextState == ProactiveSetupState.SETUP_PREPARED && distAtr != null ->
                "${scenario.direction.label} PREPARED • ${String.format(Locale.US, "%.2f", distAtr)}x ATR to ${scenario.targetLiquidityLabel}"
            else -> scenario.statusHeadline
        }

        return scenario.copy(
            state = nextState,
            currentPrice = livePrice,
            distanceToTriggerAtr = distAtr,
            statusHeadline = nextHeadline
        )
    }

    private fun findNearestEntryLiquidityPool(
        isBuy: Boolean,
        currentPrice: Double,
        atr1m: Double,
        m1: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m15: TimeframeAnalysis,
        buffer: Double,
        minTp1Rr: Double,
        opposingPools: List<LiquidityLevel>,
        profile: InstrumentScalpingProfile
    ): LiquidityLevel? {
        val targetSide = if (isBuy) LiquiditySide.SELL_SIDE else LiquiditySide.BUY_SIDE
        val maxReach = atr1m * 6.0

        val poolCandidates = mutableListOf<LiquidityLevel>()
        listOf(m1, m3, m5, m15).forEach { tf ->
            tf.liquidityLevels
                .filter { !it.isSwept && it.side == targetSide }
                .forEach { poolCandidates.add(it) }
        }

        // Also include recent 1M/3M/5M swing extremes as clean structural liquidity pools
        val swingType = if (isBuy) SwingType.LOW else SwingType.HIGH
        val fallbackCat = if (isBuy) LiquidityCategory.SSL else LiquidityCategory.BSL
        listOf(m1, m3, m5).forEach { tf ->
            tf.swings.filter { it.type == swingType }.takeLast(8).forEach { sp ->
                poolCandidates.add(
                    LiquidityLevel(
                        id = "SW_${tf.timeframe.code}_${sp.timeMs}",
                        category = fallbackCat,
                        side = targetSide,
                        price = sp.price,
                        startTimeMs = sp.timeMs,
                        endTimeMs = sp.timeMs,
                        isExternal = sp.isExternal,
                        strength = if (sp.isExternal) 3 else 2
                    )
                )
            }
        }

        val structuralPools = poolCandidates
            .filter { if (isBuy) it.price < currentPrice else it.price > currentPrice }
            .filter { abs(currentPrice - it.price) <= maxReach }
        val nonTransient = structuralPools.filter { !it.id.startsWith("PREV_") }
        val poolList = (if (nonTransient.isNotEmpty()) nonTransient else structuralPools)
            .sortedBy { pool ->
                val bonus = when {
                    pool.isExternal -> atr1m * 0.40
                    pool.category == LiquidityCategory.CONSOLIDATION -> atr1m * 0.25
                    pool.category == LiquidityCategory.EQH || pool.category == LiquidityCategory.EQL -> atr1m * 0.45
                    else -> 0.0
                }
                abs(currentPrice - pool.price) - bonus
            }

        if (poolList.isEmpty()) return null

        // Prefer the nearest pool that actually offers a valid 1:3+ opposing liquidity path
        val expectedSweepDepth = atr1m * 0.22
        return poolList.firstOrNull { pool ->
            val estEntry = if (isBuy) pool.price + atr1m * 0.10 else pool.price - atr1m * 0.10
            val estAnchor = if (isBuy) {
                pool.price - expectedSweepDepth - atr1m * 0.10 - buffer
            } else {
                pool.price + expectedSweepDepth + atr1m * 0.10 + buffer
            }
            val estRisk = max(abs(estEntry - estAnchor), atr1m * 0.45)
            calculateAnticipatedTargets(
                isBuy = isBuy,
                entryPrice = estEntry,
                risk = estRisk,
                minTp1Rr = minTp1Rr,
                pools = opposingPools,
                atr = atr1m,
                profile = profile
            ) != null
        } ?: poolList.first()
    }

    private fun collectOpposingTargets(
        isBuy: Boolean,
        m1: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m15: TimeframeAnalysis
    ): List<LiquidityLevel> {
        val targetSide = if (isBuy) LiquiditySide.BUY_SIDE else LiquiditySide.SELL_SIDE
        val targetSwingType = if (isBuy) SwingType.HIGH else SwingType.LOW
        val targetCat = if (isBuy) LiquidityCategory.BSL else LiquidityCategory.SSL
        val levels = mutableListOf<LiquidityLevel>()
        listOf(m1, m3, m5, m15).forEach { tf ->
            levels.addAll(tf.liquidityLevels.filter { it.side == targetSide })
        }
        listOf(m1, m3, m5).forEach { tf ->
            tf.swings.filter { it.type == targetSwingType }.takeLast(12).forEach { sp ->
                levels.add(
                    LiquidityLevel(
                        id = "OPP_${tf.timeframe.code}_${sp.timeMs}",
                        category = targetCat,
                        side = targetSide,
                        price = sp.price,
                        startTimeMs = sp.timeMs,
                        endTimeMs = sp.timeMs,
                        isExternal = sp.isExternal,
                        strength = if (sp.isExternal) 3 else 2
                    )
                )
            }
        }
        return levels.distinctBy { "${it.side}_${String.format(Locale.US, "%.5f", it.price)}" }
    }

    private fun calculateAnticipatedTargets(
        isBuy: Boolean,
        entryPrice: Double,
        risk: Double,
        minTp1Rr: Double,
        pools: List<LiquidityLevel>,
        atr: Double,
        profile: InstrumentScalpingProfile
    ): Triple<Double, Double, Double>? {
        val maxTp1Dist = min(atr * profile.maxTp1AtrMultiple, entryPrice * (profile.maxTp1PercentOfPrice / 100.0))
        val maxTp3Dist = min(atr * profile.maxTp3AtrMultiple, entryPrice * (profile.maxTp3PercentOfPrice / 100.0))
        val upperTp1Rr = max(profile.preferredMaxTp1Rr, minTp1Rr + 1.10)

        val candidates = pools
            .asSequence()
            .filter { if (isBuy) it.price > entryPrice else it.price < entryPrice }
            .map { it.price to abs(it.price - entryPrice) }
            .filter { (_, dist) -> dist <= maxTp3Dist }
            .sortedBy { it.second }
            .toList()

        val tp1Pair = candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            rr >= minTp1Rr && rr <= upperTp1Rr && dist <= maxTp1Dist
        } ?: candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            rr >= minTp1Rr && dist <= maxTp3Dist * 0.72
        } ?: return null

        val tp1 = tp1Pair.first
        val rr1 = tp1Pair.second / risk
        val minStep = max(risk * 0.35, atr * 0.25)
        val tp2Pair = candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp1Pair.second + minStep && rr >= max(4.0, rr1 + 0.55) && rr <= max(profile.preferredMaxTp2Rr, rr1 + 1.4)
        } ?: candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp1Pair.second + minStep && rr <= profile.maxTp3Rr
        }
        val tp2 = tp2Pair?.first ?: tp1
        val tp2Dist = tp2Pair?.second ?: tp1Pair.second
        val rr2 = tp2Dist / risk
        val tp3Pair = candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp2Dist + minStep && rr >= max(5.0, rr2 + 0.55) && rr <= profile.maxTp3Rr
        } ?: candidates.firstOrNull { (_, dist) ->
            val rr = dist / risk
            dist >= tp2Dist + minStep && rr <= profile.maxTp3Rr
        }
        val tp3 = tp3Pair?.first ?: tp2
        return Triple(tp1, tp2, tp3)
    }

    private fun computeDirectionalHtfPts(
        isBuy: Boolean,
        htfSweptPool: Boolean,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis
    ): Int {
        val expected = if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH
        val m30Aligned = m30 == null || m30.bias == expected || m30.bias == MarketBias.NEUTRAL
        return when {
            m15.bias == expected && m5.bias == expected && m3.bias == expected -> if (m30Aligned) 10 else 8
            m15.bias == expected && (m5.bias == expected || m3.bias == expected) -> 8
            htfSweptPool && m5.bias == expected -> 8
            htfSweptPool -> 7
            m5.bias == expected && m3.bias == expected -> 6
            m15.bias == expected || m5.bias == expected -> 4
            else -> 1
        }
    }

    private fun buildRequiredBehavior(
        isBuy: Boolean,
        hasSweep: Boolean,
        hasStructure: Boolean,
        targetPool: LiquidityLevel,
        fvgZone: FairValueGap?,
        obZone: OrderBlock?,
        plannedEntry: Double,
        symbol: String,
        minScoreThreshold: Int
    ): String {
        val poolTxt = "${targetPool.category.shortLabel} @ ${formatPrice(targetPool.price, symbol)}"
        val zoneTxt = fvgZone?.let { "1M FVG (${formatPrice(it.consequentEncroachment, symbol)})" }
            ?: obZone?.let { "1M OB (${formatPrice(if (isBuy) it.top else it.bottom, symbol)})" }
            ?: "reclaim @ ${formatPrice(plannedEntry, symbol)}"
        return if (isBuy) {
            when {
                hasSweep && !hasStructure -> "SSL swept ($poolTxt). Wait for bullish reaction/FVG rejection -> enter at $zoneTxt."
                hasSweep && hasStructure -> "SSL swept & bullish shift confirmed. Enter on bullish rejection inside $zoneTxt (score >= $minScoreThreshold)."
                fvgZone != null -> "Watch Bullish FVG/OB tap ($zoneTxt) with bullish rejection close, or sweep below $poolTxt."
                else -> "Wait for micro SSL sweep below $poolTxt or bullish displacement + FVG reaction -> $zoneTxt."
            }
        } else {
            when {
                hasSweep && !hasStructure -> "BSL swept ($poolTxt). Wait for bearish reaction/FVG rejection -> enter at $zoneTxt."
                hasSweep && hasStructure -> "BSL swept & bearish shift confirmed. Enter on bearish rejection inside $zoneTxt (score >= $minScoreThreshold)."
                fvgZone != null -> "Watch Bearish FVG/OB tap ($zoneTxt) with bearish rejection close, or sweep above $poolTxt."
                else -> "Wait for micro BSL sweep above $poolTxt or bearish displacement + FVG reaction -> $zoneTxt."
            }
        }
    }

    private fun buildChecklist(
        isBuy: Boolean,
        eval: EvalSnapshot,
        config: ScalpingEngineConfig,
        hasLiquidityTarget: Boolean
    ): List<String> {
        val sweepLabel = if (isBuy) "1M Sell-Side Liquidity Sweep (SSL/EQL/PDL)" else "1M Buy-Side Liquidity Sweep (BSL/EQH/PDH)"
        val shiftLabel = if (isBuy) "1M/3M Bullish CHoCH or MSS close" else "1M/3M Bearish CHoCH or MSS close"
        val paLabel = if (isBuy) "Bullish rejection wick + displacement / FVG / OB" else "Bearish rejection wick + displacement / FVG / OB"
        val scoreOk = eval.confirmationScore.totalScore >= config.minScoreThreshold
        return listOf(
            "${if (hasLiquidityTarget) "[OK]" else "[..]"} Nearby liquidity pool mapped",
            "${if (eval.hasSweep) "[OK]" else "[..]"} $sweepLabel",
            "${if (eval.hasPriceActionConfirm) "[OK]" else "[..]"} $paLabel",
            "${if (eval.hasStructureConfirm) "[OK]" else "[..]"} $shiftLabel",
            "${if (scoreOk) "[OK]" else "[..]"} Confirmation Score ${eval.confirmationScore.totalScore}/${config.minScoreThreshold}+"
        )
    }

    private fun formatPrice(price: Double, symbol: String): String {
        val decimals = when {
            symbol.contains("JPY") || symbol == "XAGUSD" -> 3
            symbol == "XRPUSDT" || symbol in setOf("EURUSD", "GBPUSD", "AUDUSD", "USDCAD") -> 5
            else -> 2
        }
        return String.format(Locale.US, "%.${decimals}f", price)
    }
}
