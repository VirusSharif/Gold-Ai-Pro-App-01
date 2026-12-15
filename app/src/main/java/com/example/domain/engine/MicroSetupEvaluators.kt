package com.example.domain.engine

import com.example.domain.model.EntryDirectionMode
import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.FairValueGap
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.LiquidityLevel
import com.example.domain.model.LiquiditySide
import com.example.domain.model.LiquiditySweep
import com.example.domain.model.MarketBias
import com.example.domain.model.OrderBlock
import com.example.domain.model.RsiDivergence
import com.example.domain.model.ScalpSetupModel
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalDirection
import com.example.domain.model.StructureBreak
import com.example.domain.model.StructureBreakType
import com.example.domain.model.SwingType
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.ZoneDirection
import java.util.Locale
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Independent Setup Model Evaluators (Models A–I) for the Smart Micro-Liquidity Scalping Engine.
 *
 * Each model is evaluated independently for BUY and SELL without requiring external sweeps,
 * simultaneous HTF alignment, or rigid multi-gate blockers.
 * Scoring uses the 6-factor 100-point model:
 * - Liquidity context / event:   25 pts
 * - FVG / Order Block reaction:  20 pts
 * - Price action confirmation:   20 pts
 * - Micro market structure:      15 pts
 * - Short-term trend alignment:  10 pts
 * - Momentum & volatility:       10 pts
 */
object MicroSetupEvaluators {

    data class SetupCandidateBlueprint(
        val model: ScalpSetupModel,
        val direction: SignalDirection,
        val executionType: EntryExecutionType,
        val entryDirectionMode: EntryDirectionMode = EntryDirectionMode.AUTO,
        val entryPrice: Double,
        val entryZoneLow: Double,
        val entryZoneHigh: Double,
        val structuralStopAnchor: Double,
        val sweep: LiquiditySweep?,
        val fvg: FairValueGap?,
        val ob: OrderBlock?,
        val structureBreak: StructureBreak?,
        val liquidityContextLabel: String,
        val structureLabel: String,
        val scoreBreakdown: ScoreBreakdown,
        val validityText: String,
        val rationaleSummary: String
    )

    fun evaluateAllModelsForDirection(
        symbol: String,
        direction: SignalDirection,
        profile: InstrumentScalpingProfile,
        config: ScalpingEngineConfig,
        closedExecutionBars: List<Candle>,
        m30: TimeframeAnalysis?,
        m15: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        execAnalysis: TimeframeAnalysis,
        volRegimeValid: Boolean,
        spreadValid: Boolean,
        spreadToAtr: Double,
        isOptionalFilter: ScalpSetupModel? = null
    ): List<SetupCandidateBlueprint> {
        if (closedExecutionBars.size < 15) return emptyList()
        val lastBar = closedExecutionBars.last()
        val atr = execAnalysis.technicals.atr14.coerceAtLeast(1e-9)
        val isBuy = direction == SignalDirection.BUY
        val candidates = mutableListOf<SetupCandidateBlueprint>()

        fun shouldRun(m: ScalpSetupModel) = isOptionalFilter == null || isOptionalFilter == m

        val targetSweepSide = if (isBuy) LiquiditySide.SELL_SIDE else LiquiditySide.BUY_SIDE
        val targetZoneDir = if (isBuy) ZoneDirection.BULLISH else ZoneDirection.BEARISH
        val maxSweepAgeBars = config.maxSweepAgeBars1m
        val recentSweeps = execAnalysis.recentSweeps
            .filter {
                it.side == targetSweepSide &&
                    it.sweepCandleIndex >= (closedExecutionBars.size - maxSweepAgeBars - 1)
            }
            .sortedByDescending { it.sweepCandleIndex }

        val validBreakTypes = if (isBuy) {
            setOf(StructureBreakType.BULLISH_MSS, StructureBreakType.BULLISH_CHOCH, StructureBreakType.BULLISH_BOS)
        } else {
            setOf(StructureBreakType.BEARISH_MSS, StructureBreakType.BEARISH_CHOCH, StructureBreakType.BEARISH_BOS)
        }
        val recentBreaks = execAnalysis.structureBreaks
            .filter { it.type in validBreakTypes && it.breakCandleIndex >= (closedExecutionBars.size - 12) }
        val m3Breaks = m3.structureBreaks.filter { it.type in validBreakTypes }
        val latestBreak = recentBreaks.lastOrNull() ?: m3Breaks.lastOrNull()

        val activeFvgs = (execAnalysis.fairValueGaps + m3.fairValueGaps)
            .filter { it.direction == targetZoneDir && !it.isInvalidated }
            .distinctBy { it.id }

        val activeObs = (execAnalysis.orderBlocks + m3.orderBlocks)
            .filter { it.direction == targetZoneDir && !it.isInvalidated && abs(it.top - it.bottom) <= atr * 1.85 }
            .distinctBy { it.id }

        val nearestFvg = activeFvgs.lastOrNull {
            abs(lastBar.close - it.consequentEncroachment) <= atr * profile.maxConditionalZoneDistAtr
        }
        val nearestOb = activeObs.lastOrNull {
            abs(lastBar.close - (if (isBuy) it.top else it.bottom)) <= atr * profile.maxConditionalZoneDistAtr
        }

        // Precompute shared context scores (Micro Structure 15, Trend 10, Momentum/Vol 10)
        val trendPts = computeShortTermTrendPts(isBuy, execAnalysis, m3, m5, m15, m30, atr)
        val momVolPts = computeMomentumVolatilityPts(
            isBuy = isBuy,
            tech = execAnalysis.technicals,
            volRegimeValid = volRegimeValid,
            spreadValid = spreadValid,
            spreadToAtr = spreadToAtr
        )

        val reactionQuality = evaluateCandleReaction(isBuy, closedExecutionBars, atr)

        // =====================================================================
        // MODEL A: Internal Liquidity Sweep + Reversal
        // MODEL G: EQH / EQL Sweep + Reversal
        // MODEL H: Trendline Liquidity Sweep + Rejection
        // =====================================================================
        for (sweep in recentSweeps.take(6)) {
            val model = when (sweep.level.category) {
                LiquidityCategory.EQH, LiquidityCategory.EQL -> ScalpSetupModel.EQH_EQL_SWEEP
                LiquidityCategory.TRENDLINE -> ScalpSetupModel.TRENDLINE_LIQUIDITY_SWEEP
                else -> ScalpSetupModel.INTERNAL_LIQUIDITY_SWEEP
            }
            if (!shouldRun(model)) continue

            val distFromSweep = abs(lastBar.close - sweep.rejectionClosePrice)
            if (distFromSweep > atr * (profile.maxEntryChaseAtr + 0.6)) continue

            val breakAfterSweep = recentBreaks.lastOrNull { it.breakTimeMs >= sweep.sweepTimeMs - 60_000L }
                ?: m3Breaks.lastOrNull { it.breakTimeMs >= sweep.sweepTimeMs - 180_000L }

            // Allow reversal either with structure break OR strong immediate rejection + FVG/OB recovery
            val strongRejection = sweep.wickRejectionRatio >= 0.28 || reactionQuality.score >= 12 || sweep.isConfirmedWithDisplacement
            if (!strongRejection && breakAfterSweep == null) continue

            val entryPlan = resolveEntryForSweep(isBuy, lastBar, sweep, nearestFvg, nearestOb, atr, profile, symbol)
                ?: continue

            val startIdx = sweep.sweepCandleIndex.coerceIn(0, closedExecutionBars.lastIndex)
            val localExt = if (isBuy) {
                min(sweep.sweepExtremePrice, closedExecutionBars.subList(startIdx, closedExecutionBars.size).minOf { it.low })
            } else {
                max(sweep.sweepExtremePrice, closedExecutionBars.subList(startIdx, closedExecutionBars.size).maxOf { it.high })
            }

            val liqPts = when (model) {
                ScalpSetupModel.EQH_EQL_SWEEP -> if (sweep.isConfirmedWithDisplacement) 25 else 23
                ScalpSetupModel.TRENDLINE_LIQUIDITY_SWEEP -> if (sweep.isConfirmedWithDisplacement) 24 else 21
                else -> when {
                    sweep.level.isExternal && sweep.isConfirmedWithDisplacement -> 25
                    sweep.level.isExternal -> 23
                    sweep.isConfirmedWithDisplacement -> 22
                    else -> 19
                }
            }
            val fvgObPts = computeFvgObPts(nearestFvg, nearestOb, lastBar, atr, bonusReaction = if (sweep.isConfirmedWithDisplacement) 3 else 0)
            val paPts = max(
                reactionQuality.score,
                (if (sweep.wickRejectionRatio >= 0.34) 11 else 8) + (if (sweep.isConfirmedWithDisplacement) 7 else 4)
            ).coerceIn(0, 20)
            val structPts = computeMicroStructurePts(breakAfterSweep ?: latestBreak, isBuy, closedExecutionBars, hasHigherBiasBonus = sweep.level.isExternal)

            val breakdown = ScoreBreakdown.create6Factor(
                liquidityContextPts = liqPts,
                fvgObReactionPts = fvgObPts,
                priceActionConfirmPts = paPts,
                microStructurePts = structPts,
                shortTermTrendPts = if (sweep.level.isExternal) max(trendPts, 6) else trendPts,
                momentumVolatilityPts = momVolPts
            )

            candidates.add(
                SetupCandidateBlueprint(
                    model = model,
                    direction = direction,
                    executionType = entryPlan.executionType,
                    entryDirectionMode = entryPlan.directionMode,
                    entryPrice = entryPlan.entryPrice,
                    entryZoneLow = entryPlan.zoneLow,
                    entryZoneHigh = entryPlan.zoneHigh,
                    structuralStopAnchor = localExt,
                    sweep = sweep,
                    fvg = nearestFvg,
                    ob = nearestOb,
                    structureBreak = breakAfterSweep ?: latestBreak,
                    liquidityContextLabel = "${sweep.level.category.shortLabel} @ ${formatPrice(sweep.level.price, symbol)} (${String.format(Locale.US, "%.2f", sweep.sweepDepthAtr)}x ATR sweep)",
                    structureLabel = (breakAfterSweep ?: latestBreak)?.let { "${it.type.name.replace("_", " ")} @ ${formatPrice(it.brokenLevel, symbol)}" }
                        ?: "Micro reversal off ${sweep.level.category.shortLabel}",
                    scoreBreakdown = breakdown,
                    validityText = "${model.label} confirmed at ${formatPrice(entryPlan.entryPrice, symbol)}.",
                    rationaleSummary = "[${model.code}] Swept ${sweep.level.category.shortLabel} @ ${formatPrice(sweep.level.price, symbol)} with ${if (isBuy) "bullish" else "bearish"} rejection."
                )
            )
        }

        // =====================================================================
        // MODEL B: FVG Tap + Price Rejection (Independent — NO sweep required!)
        // MODEL I: Strong Displacement + First FVG Retracement
        // =====================================================================
        if (shouldRun(ScalpSetupModel.FVG_TAP_REJECTION) || shouldRun(ScalpSetupModel.DISPLACEMENT_FIRST_FVG)) {
            val tappedFvgs = activeFvgs.filter { fvg ->
                val touchTol = atr * 0.10
                val prevBar = closedExecutionBars.getOrNull(closedExecutionBars.lastIndex - 1)
                val lastTaps = lastBar.low <= fvg.top + touchTol && lastBar.high >= fvg.bottom - touchTol
                val prevTapped = prevBar != null && prevBar.low <= fvg.top + touchTol && prevBar.high >= fvg.bottom - touchTol
                // Ensure price didn't already run away > 1.2x ATR past the FVG edge
                val closeNearZone = abs(lastBar.close - fvg.consequentEncroachment) <= atr * 1.65
                (lastTaps || prevTapped) && closeNearZone
            }

            for (fvg in tappedFvgs.takeLast(3)) {
                // CRITICAL: Touch alone is NOT enough! Require genuine rejection/absorption close.
                if (!reactionQuality.isValidDirectionalReaction) continue

                val isFirstDispFvg = fvg.hasDisplacement && fvg.createdIndex >= (closedExecutionBars.size - 8)
                val model = if (isFirstDispFvg && shouldRun(ScalpSetupModel.DISPLACEMENT_FIRST_FVG)) {
                    ScalpSetupModel.DISPLACEMENT_FIRST_FVG
                } else if (shouldRun(ScalpSetupModel.FVG_TAP_REJECTION)) {
                    ScalpSetupModel.FVG_TAP_REJECTION
                } else continue

                val entry = lastBar.close
                val slAnchor = if (isBuy) min(fvg.bottom, lastBar.low) else max(fvg.top, lastBar.high)

                val recentSweepBonus = if (recentSweeps.any { abs(it.sweepCandleIndex - fvg.createdIndex) <= 5 }) 4 else 0
                val liqPts = (16 + recentSweepBonus + (if (fvg.hasDisplacement) 2 else 0)).coerceAtMost(25)
                val fvgObPts = if (fvg.hasDisplacement) 20 else 17
                val paPts = max(14, reactionQuality.score).coerceAtMost(20)
                val structPts = max(10, computeMicroStructurePts(latestBreak, isBuy, closedExecutionBars, hasHigherBiasBonus = fvg.hasDisplacement))

                val breakdown = ScoreBreakdown.create6Factor(
                    liquidityContextPts = liqPts,
                    fvgObReactionPts = fvgObPts,
                    priceActionConfirmPts = paPts,
                    microStructurePts = structPts,
                    shortTermTrendPts = trendPts,
                    momentumVolatilityPts = momVolPts
                )

                candidates.add(
                    SetupCandidateBlueprint(
                        model = model,
                        direction = direction,
                        executionType = EntryExecutionType.MARKET_ENTRY,
                        entryPrice = entry,
                        entryZoneLow = fvg.bottom,
                        entryZoneHigh = fvg.top,
                        structuralStopAnchor = slAnchor,
                        sweep = recentSweeps.firstOrNull(),
                        fvg = fvg,
                        ob = nearestOb,
                        structureBreak = latestBreak,
                        liquidityContextLabel = if (isFirstDispFvg) "First Displacement FVG @ ${formatPrice(fvg.consequentEncroachment, symbol)}"
                        else "FVG Mitigation Reaction @ ${formatPrice(fvg.consequentEncroachment, symbol)}",
                        structureLabel = latestBreak?.let { "${it.type.name.replace("_", " ")} + FVG Imbalance" }
                            ?: "Displacement FVG Imbalance Hold",
                        scoreBreakdown = breakdown,
                        validityText = "${model.label}: ${if (isBuy) "bullish" else "bearish"} rejection inside FVG (${formatPrice(fvg.bottom, symbol)}–${formatPrice(fvg.top, symbol)}).",
                        rationaleSummary = "[${model.code}] Price tapped ${if (isBuy) "Bullish" else "Bearish"} FVG @ ${formatPrice(fvg.consequentEncroachment, symbol)} with strong rejection."
                    )
                )
            }
        }

        // =====================================================================
        // MODEL C: Order Block Reaction + Displacement
        // =====================================================================
        if (shouldRun(ScalpSetupModel.ORDER_BLOCK_REACTION)) {
            val tappedObs = activeObs.filter { ob ->
                val tol = atr * 0.12
                val taps = lastBar.low <= ob.top + tol && lastBar.high >= ob.bottom - tol
                taps && abs(lastBar.close - (if (isBuy) ob.top else ob.bottom)) <= atr * 1.4
            }
            for (ob in tappedObs.takeLast(2)) {
                if (!reactionQuality.isValidDirectionalReaction) continue
                val slAnchor = if (isBuy) min(ob.bottom, lastBar.low) else max(ob.top, lastBar.high)
                val liqPts = if (recentSweeps.isNotEmpty()) 21 else 17
                val fvgObPts = if (nearestFvg != null) 20 else 17
                val paPts = max(14, reactionQuality.score).coerceAtMost(20)
                val structPts = max(11, computeMicroStructurePts(latestBreak, isBuy, closedExecutionBars, hasHigherBiasBonus = true))

                val breakdown = ScoreBreakdown.create6Factor(
                    liquidityContextPts = liqPts,
                    fvgObReactionPts = fvgObPts,
                    priceActionConfirmPts = paPts,
                    microStructurePts = structPts,
                    shortTermTrendPts = trendPts,
                    momentumVolatilityPts = momVolPts
                )
                candidates.add(
                    SetupCandidateBlueprint(
                        model = ScalpSetupModel.ORDER_BLOCK_REACTION,
                        direction = direction,
                        executionType = EntryExecutionType.MARKET_ENTRY,
                        entryPrice = lastBar.close,
                        entryZoneLow = ob.bottom,
                        entryZoneHigh = ob.top,
                        structuralStopAnchor = slAnchor,
                        sweep = recentSweeps.firstOrNull(),
                        fvg = nearestFvg,
                        ob = ob,
                        structureBreak = latestBreak,
                        liquidityContextLabel = "Order Block Tap @ ${formatPrice(if (isBuy) ob.top else ob.bottom, symbol)}",
                        structureLabel = "${ob.linkedBreakType?.name?.replace("_", " ") ?: "OB"} Reaction",
                        scoreBreakdown = breakdown,
                        validityText = "OB Reaction: ${if (isBuy) "bullish" else "bearish"} rejection off OB (${formatPrice(ob.bottom, symbol)}–${formatPrice(ob.top, symbol)}).",
                        rationaleSummary = "[C] Strong rejection at ${if (isBuy) "Bullish" else "Bearish"} Order Block @ ${formatPrice(if (isBuy) ob.top else ob.bottom, symbol)}."
                    )
                )
            }
        }

        // =====================================================================
        // MODEL D: Minor CHoCH/MSS + Pullback
        // =====================================================================
        if (shouldRun(ScalpSetupModel.MINOR_CHOCH_PULLBACK)) {
            val chochOrMss = recentBreaks.lastOrNull {
                it.type == StructureBreakType.BULLISH_CHOCH ||
                    it.type == StructureBreakType.BULLISH_MSS ||
                    it.type == StructureBreakType.BEARISH_CHOCH ||
                    it.type == StructureBreakType.BEARISH_MSS
            }
            if (chochOrMss != null && chochOrMss.breakCandleIndex < closedExecutionBars.lastIndex) {
                val impulseStart = max(0, chochOrMss.breakCandleIndex - 4)
                val impulseSeg = closedExecutionBars.subList(impulseStart, chochOrMss.breakCandleIndex + 1)
                val impLow = impulseSeg.minOf { it.low }
                val impHigh = impulseSeg.maxOf { it.high }
                val impRange = (impHigh - impLow).coerceAtLeast(atr * 0.5)
                val retraceRatio = if (isBuy) (impHigh - lastBar.low) / impRange else (lastBar.high - impLow) / impRange

                if (retraceRatio in 0.25..0.85 && reactionQuality.isValidDirectionalReaction) {
                    val slAnchor = if (isBuy) min(impLow, lastBar.low) else max(impHigh, lastBar.high)
                    val breakdown = ScoreBreakdown.create6Factor(
                        liquidityContextPts = if (recentSweeps.isNotEmpty()) 21 else 16,
                        fvgObReactionPts = computeFvgObPts(nearestFvg, nearestOb, lastBar, atr, bonusReaction = 3),
                        priceActionConfirmPts = max(13, reactionQuality.score),
                        microStructurePts = 15,
                        shortTermTrendPts = trendPts,
                        momentumVolatilityPts = momVolPts
                    )
                    candidates.add(
                        SetupCandidateBlueprint(
                            model = ScalpSetupModel.MINOR_CHOCH_PULLBACK,
                            direction = direction,
                            executionType = EntryExecutionType.MARKET_ENTRY,
                            entryPrice = lastBar.close,
                            entryZoneLow = min(lastBar.close, chochOrMss.brokenLevel),
                            entryZoneHigh = max(lastBar.close, chochOrMss.brokenLevel),
                            structuralStopAnchor = slAnchor,
                            sweep = recentSweeps.firstOrNull(),
                            fvg = nearestFvg,
                            ob = nearestOb,
                            structureBreak = chochOrMss,
                            liquidityContextLabel = "Pullback after ${chochOrMss.type.name.replace("_", " ")} @ ${formatPrice(chochOrMss.brokenLevel, symbol)}",
                            structureLabel = "${chochOrMss.type.name.replace("_", " ")} + ${String.format(Locale.US, "%.0f", retraceRatio * 100)}% Pullback",
                            scoreBreakdown = breakdown,
                            validityText = "Minor CHoCH/MSS pullback entry at ${formatPrice(lastBar.close, symbol)}.",
                            rationaleSummary = "[D] ${chochOrMss.type.name.replace("_", " ")} followed by ${String.format(Locale.US, "%.0f", retraceRatio * 100)}% pullback rejection."
                        )
                    )
                }
            }
        }

        // =====================================================================
        // MODEL E: Breakout + Retest
        // =====================================================================
        if (shouldRun(ScalpSetupModel.BREAKOUT_RETEST)) {
            val retestBreak = recentBreaks.lastOrNull {
                it.breakCandleIndex in (closedExecutionBars.size - 7)..(closedExecutionBars.size - 2)
            }
            if (retestBreak != null) {
                val lvl = retestBreak.brokenLevel
                val retested = if (isBuy) {
                    lastBar.low <= lvl + atr * 0.35 && lastBar.close > lvl && reactionQuality.isValidDirectionalReaction
                } else {
                    lastBar.high >= lvl - atr * 0.35 && lastBar.close < lvl && reactionQuality.isValidDirectionalReaction
                }
                if (retested) {
                    val slAnchor = if (isBuy) min(lastBar.low, lvl - atr * 0.25) else max(lastBar.high, lvl + atr * 0.25)
                    val breakdown = ScoreBreakdown.create6Factor(
                        liquidityContextPts = 18,
                        fvgObReactionPts = max(12, computeFvgObPts(nearestFvg, nearestOb, lastBar, atr, bonusReaction = 2)),
                        priceActionConfirmPts = max(14, reactionQuality.score),
                        microStructurePts = 14,
                        shortTermTrendPts = max(trendPts, 6),
                        momentumVolatilityPts = momVolPts
                    )
                    candidates.add(
                        SetupCandidateBlueprint(
                            model = ScalpSetupModel.BREAKOUT_RETEST,
                            direction = direction,
                            executionType = EntryExecutionType.MARKET_ENTRY,
                            entryPrice = lastBar.close,
                            entryZoneLow = min(lvl, lastBar.close),
                            entryZoneHigh = max(lvl, lastBar.close),
                            structuralStopAnchor = slAnchor,
                            sweep = recentSweeps.firstOrNull(),
                            fvg = nearestFvg,
                            ob = nearestOb,
                            structureBreak = retestBreak,
                            liquidityContextLabel = "Broken Structure Retest @ ${formatPrice(lvl, symbol)}",
                            structureLabel = "Breakout + Retest Hold @ ${formatPrice(lvl, symbol)}",
                            scoreBreakdown = breakdown,
                            validityText = "Breakout + Retest confirmed holding ${if (isBuy) "above" else "below"} ${formatPrice(lvl, symbol)}.",
                            rationaleSummary = "[E] Clean breakout above/below ${formatPrice(lvl, symbol)} with immediate retest hold."
                        )
                    )
                }
            }
        }

        // =====================================================================
        // MODEL F: Momentum Continuation + Micro Pullback
        // =====================================================================
        if (shouldRun(ScalpSetupModel.MOMENTUM_CONTINUATION)) {
            val tech = execAnalysis.technicals
            val ema9 = tech.ema9
            val ema20 = tech.ema20
            val emaAligned = ema9 != null && ema20 != null &&
                (if (isBuy) ema9 > ema20 && lastBar.close > ema9 else ema9 < ema20 && lastBar.close < ema9)
            val prevBar = closedExecutionBars.getOrNull(closedExecutionBars.lastIndex - 1)
            val prev2Bar = closedExecutionBars.getOrNull(closedExecutionBars.lastIndex - 2)
            val hadMicroPullback = prevBar != null && prev2Bar != null && if (isBuy) {
                (prevBar.close < prevBar.open || prevBar.low < prev2Bar.low) &&
                    lastBar.close > max(prevBar.high, prevBar.open) &&
                    lastBar.close > lastBar.open
            } else {
                (prevBar.close > prevBar.open || prevBar.high > prev2Bar.high) &&
                    lastBar.close < min(prevBar.low, prevBar.open) &&
                    lastBar.close < lastBar.open
            }
            val rsiOk = tech.rsi14 == null || (if (isBuy) tech.rsi14 in 44.0..72.0 else tech.rsi14 in 28.0..56.0)
            val hasTrendBias = (if (isBuy) m3.bias == MarketBias.BULLISH || m5.bias == MarketBias.BULLISH else m3.bias == MarketBias.BEARISH || m5.bias == MarketBias.BEARISH)
            if (emaAligned && hadMicroPullback && rsiOk && hasTrendBias && reactionQuality.isValidDirectionalReaction) {
                val slAnchor = if (isBuy) min(lastBar.low, prevBar!!.low) else max(lastBar.high, prevBar!!.high)
                val breakdown = ScoreBreakdown.create6Factor(
                    liquidityContextPts = if (recentSweeps.isNotEmpty()) 21 else 16,
                    fvgObReactionPts = max(13, computeFvgObPts(nearestFvg, nearestOb, lastBar, atr, bonusReaction = 4)),
                    priceActionConfirmPts = max(15, reactionQuality.score),
                    microStructurePts = max(12, computeMicroStructurePts(latestBreak, isBuy, closedExecutionBars, hasHigherBiasBonus = false)),
                    shortTermTrendPts = max(trendPts, 9),
                    momentumVolatilityPts = max(momVolPts, 8)
                )
                candidates.add(
                    SetupCandidateBlueprint(
                        model = ScalpSetupModel.MOMENTUM_CONTINUATION,
                        direction = direction,
                        executionType = EntryExecutionType.MARKET_ENTRY,
                        entryPrice = lastBar.close,
                        entryZoneLow = min(lastBar.close, prevBar.low),
                        entryZoneHigh = max(lastBar.close, prevBar.high),
                        structuralStopAnchor = slAnchor,
                        sweep = recentSweeps.firstOrNull(),
                        fvg = nearestFvg,
                        ob = nearestOb,
                        structureBreak = latestBreak,
                        liquidityContextLabel = "EMA Momentum Pullback Draw (${if (isBuy) "BSL" else "SSL"} target)",
                        structureLabel = "Trend Continuation Micro-Pullback",
                        scoreBreakdown = breakdown,
                        validityText = "Momentum continuation after shallow pullback into EMA9/20.",
                        rationaleSummary = "[F] Aligned short-term momentum resumed after shallow micro-pullback."
                    )
                )
            }
        }

        return candidates.sortedByDescending { it.scoreBreakdown.totalScore }
    }

    private data class ReactionMetrics(
        val isValidDirectionalReaction: Boolean,
        val score: Int
    )

    private fun evaluateCandleReaction(
        isBuy: Boolean,
        candles: List<Candle>,
        atr: Double
    ): ReactionMetrics {
        val c = candles.last()
        val prev = candles.getOrNull(candles.lastIndex - 1)
        val range = (c.high - c.low).coerceAtLeast(1e-9)
        val body = abs(c.close - c.open)
        val bodyRatio = body / range

        val dirMatch = if (isBuy) c.close > c.open else c.close < c.open
        val closePosition = if (isBuy) (c.close - c.low) / range else (c.high - c.close) / range
        val rejectionWick = if (isBuy) min(c.open, c.close) - c.low else c.high - max(c.open, c.close)
        val wickRatio = rejectionWick / range

        val engulfsPrev = prev != null && if (isBuy) {
            prev.close <= prev.open && c.close > prev.open && body >= abs(prev.close - prev.open) * 0.85
        } else {
            prev.close >= prev.open && c.close < prev.open && body >= abs(prev.close - prev.open) * 0.85
        }
        val displacement = TechnicalIndicators.isDisplacementCandle(c, atr)

        // Plain weak doji or opposing candle is NOT a valid reaction
        val valid = dirMatch && (
            wickRatio >= 0.25 ||
                (bodyRatio >= 0.42 && closePosition >= 0.58) ||
                engulfsPrev ||
                displacement
            )

        var pts = 0
        if (dirMatch) pts += 6
        if (wickRatio >= 0.35) pts += 6 else if (wickRatio >= 0.22) pts += 4
        if (displacement) pts += 5 else if (bodyRatio >= 0.48 && closePosition >= 0.60) pts += 4
        if (engulfsPrev) pts += 4

        return ReactionMetrics(valid, pts.coerceIn(0, 20))
    }

    private data class ResolvedSweepEntryPlan(
        val executionType: EntryExecutionType,
        val directionMode: EntryDirectionMode,
        val entryPrice: Double,
        val zoneLow: Double,
        val zoneHigh: Double
    )

    private fun resolveEntryForSweep(
        isBuy: Boolean,
        lastBar: Candle,
        sweep: LiquiditySweep,
        fvg: FairValueGap?,
        ob: OrderBlock?,
        atr: Double,
        profile: InstrumentScalpingProfile,
        symbol: String
    ): ResolvedSweepEntryPlan? {
        val currentPrice = lastBar.close
        val inFvg = fvg != null && currentPrice in (fvg.bottom - atr * 0.25)..(fvg.top + atr * 0.25)
        val inOb = ob != null && currentPrice in (ob.bottom - atr * 0.25)..(ob.top + atr * 0.25)
        val candleRejects = if (isBuy) lastBar.close > lastBar.open else lastBar.close < lastBar.open

        if ((inFvg || inOb) && candleRejects) {
            val zLow = fvg?.bottom ?: ob?.bottom ?: (currentPrice - atr * 0.2)
            val zHigh = fvg?.top ?: ob?.top ?: (currentPrice + atr * 0.2)
            return ResolvedSweepEntryPlan(
                executionType = EntryExecutionType.MARKET_ENTRY,
                directionMode = EntryDirectionMode.AUTO,
                entryPrice = currentPrice,
                zoneLow = zLow,
                zoneHigh = zHigh
            )
        }
        if (fvg != null && !fvg.isMitigated) {
            val range = (fvg.top - fvg.bottom).coerceAtLeast(0.0)
            val targetEntry = if (isBuy) fvg.bottom + range * 0.80 else fvg.top - range * 0.80
            if (abs(currentPrice - targetEntry) <= atr * profile.maxConditionalZoneDistAtr &&
                ((isBuy && targetEntry < currentPrice) || (!isBuy && targetEntry > currentPrice))
            ) {
                return ResolvedSweepEntryPlan(
                    executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                    directionMode = EntryDirectionMode.PULLBACK_LIMIT,
                    entryPrice = targetEntry,
                    zoneLow = fvg.bottom,
                    zoneHigh = fvg.top
                )
            }
        }
        if (ob != null && !ob.isMitigated) {
            val targetEntry = if (isBuy) ob.top else ob.bottom
            if (abs(currentPrice - targetEntry) <= atr * profile.maxConditionalZoneDistAtr &&
                ((isBuy && targetEntry < currentPrice) || (!isBuy && targetEntry > currentPrice))
            ) {
                return ResolvedSweepEntryPlan(
                    executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                    directionMode = EntryDirectionMode.PULLBACK_LIMIT,
                    entryPrice = targetEntry,
                    zoneLow = ob.bottom,
                    zoneHigh = ob.top
                )
            }
        }
        val distFromSweep = abs(currentPrice - sweep.rejectionClosePrice)
        if (distFromSweep > atr * profile.maxEntryChaseAtr) return null
        return if (candleRejects) {
            ResolvedSweepEntryPlan(
                executionType = EntryExecutionType.MARKET_ENTRY,
                directionMode = EntryDirectionMode.AUTO,
                entryPrice = currentPrice,
                zoneLow = min(currentPrice, sweep.level.price),
                zoneHigh = max(currentPrice, sweep.level.price)
            )
        } else {
            val trig = if (isBuy) lastBar.high else lastBar.low
            if (abs(trig - sweep.sweepExtremePrice) > atr * profile.maxSlAtrMultiple) return null
            ResolvedSweepEntryPlan(
                executionType = EntryExecutionType.CONDITIONAL_ENTRY,
                directionMode = EntryDirectionMode.BREAKOUT_STOP,
                entryPrice = trig,
                zoneLow = min(trig, sweep.level.price),
                zoneHigh = max(trig, sweep.level.price)
            )
        }
    }

    private fun computeFvgObPts(
        fvg: FairValueGap?,
        ob: OrderBlock?,
        lastBar: Candle,
        atr: Double,
        bonusReaction: Int
    ): Int {
        var pts = bonusReaction
        if (fvg != null) {
            val tapped = lastBar.low <= fvg.top + atr * 0.15 && lastBar.high >= fvg.bottom - atr * 0.15
            pts += when {
                tapped && fvg.hasDisplacement -> 16
                tapped -> 14
                !fvg.isMitigated -> 12
                else -> 9
            }
        }
        if (ob != null) {
            val tapped = lastBar.low <= ob.top + atr * 0.15 && lastBar.high >= ob.bottom - atr * 0.15
            pts += if (tapped) 8 else 5
        }
        return pts.coerceIn(0, 20)
    }

    private fun computeMicroStructurePts(
        latestBreak: StructureBreak?,
        isBuy: Boolean,
        closedBars: List<Candle>,
        hasHigherBiasBonus: Boolean
    ): Int {
        val base = when (latestBreak?.type) {
            StructureBreakType.BULLISH_MSS, StructureBreakType.BEARISH_MSS -> 15
            StructureBreakType.BULLISH_CHOCH, StructureBreakType.BEARISH_CHOCH -> 14
            StructureBreakType.BULLISH_BOS, StructureBreakType.BEARISH_BOS -> 12
            else -> {
                // Check short-term 3-bar higher-low / lower-high micro-structure
                val n = closedBars.size
                if (n >= 4) {
                    val b0 = closedBars[n - 3]
                    val b1 = closedBars[n - 2]
                    val b2 = closedBars[n - 1]
                    val microHl = isBuy && b1.low >= b0.low && b2.close > b1.high
                    val microLh = !isBuy && b1.high <= b0.high && b2.close < b1.low
                    if (microHl || microLh) 10 else 6
                } else 5
            }
        }
        return (base + if (hasHigherBiasBonus && base < 15) 1 else 0).coerceIn(0, 15)
    }

    private fun computeShortTermTrendPts(
        isBuy: Boolean,
        execTf: TimeframeAnalysis,
        m3: TimeframeAnalysis,
        m5: TimeframeAnalysis,
        m15: TimeframeAnalysis,
        m30: TimeframeAnalysis?,
        atr: Double
    ): Int {
        val expected = if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH
        val tech = execTf.technicals
        val emaAligned = tech.ema9 != null && tech.ema20 != null &&
            (if (isBuy) tech.ema9 > tech.ema20 else tech.ema9 < tech.ema20)
        val priceAligned = tech.ema20 != null &&
            (if (isBuy) (execTf.lastClosedCandle?.close ?: 0.0) >= tech.ema20 - atr * 0.3
            else (execTf.lastClosedCandle?.close ?: 0.0) <= tech.ema20 + atr * 0.3)

        var pts = 0
        if (m3.bias == expected) pts += 3 else if (m3.bias == MarketBias.NEUTRAL) pts += 1
        if (m5.bias == expected) pts += 3 else if (m5.bias == MarketBias.NEUTRAL) pts += 1
        if (m15.bias == expected || (m30 != null && m30.bias == expected)) pts += 2
        if (emaAligned && priceAligned) pts += 2 else if (emaAligned || priceAligned) pts += 1
        return pts.coerceIn(0, 10)
    }

    private fun computeMomentumVolatilityPts(
        isBuy: Boolean,
        tech: com.example.domain.model.TechnicalSnapshot,
        volRegimeValid: Boolean,
        spreadValid: Boolean,
        spreadToAtr: Double
    ): Int {
        if (!volRegimeValid || !spreadValid) return 0
        var pts = 0
        pts += when {
            spreadToAtr <= 0.14 -> 4
            spreadToAtr <= 0.24 -> 3
            else -> 2
        }
        val rsi = tech.rsi14
        val rsiDiv = (isBuy && tech.rsiDivergence == RsiDivergence.BULLISH_REGULAR) ||
            (!isBuy && tech.rsiDivergence == RsiDivergence.BEARISH_REGULAR)
        pts += when {
            rsiDiv -> 4
            rsi != null && ((isBuy && rsi in 32.0..68.0) || (!isBuy && rsi in 32.0..68.0)) -> 4
            rsi != null -> 2
            else -> 1
        }
        if (tech.volatilityExpansionRatio in 0.75..1.85) pts += 2 else pts += 1
        return pts.coerceIn(0, 10)
    }

    fun formatPrice(price: Double, symbol: String): String {
        val decimals = when {
            symbol.contains("JPY") || symbol == "XAGUSD" -> 3
            symbol == "XRPUSDT" || symbol in setOf("EURUSD", "GBPUSD", "AUDUSD", "USDCAD") -> 5
            else -> 2
        }
        return String.format(Locale.US, "%.${decimals}f", price)
    }
}
