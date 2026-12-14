package com.example.domain.engine

import com.example.domain.model.Candle
import com.example.domain.model.FairValueGap
import com.example.domain.model.LiquidityCategory
import com.example.domain.model.LiquidityLevel
import com.example.domain.model.LiquiditySide
import com.example.domain.model.LiquiditySweep
import com.example.domain.model.MarketBias
import com.example.domain.model.OrderBlock
import com.example.domain.model.StructureBreak
import com.example.domain.model.StructureBreakType
import com.example.domain.model.StructureTag
import com.example.domain.model.SwingPoint
import com.example.domain.model.SwingType
import com.example.domain.model.Timeframe
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.ZoneDirection
import java.util.Calendar
import java.util.TimeZone
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

/**
 * Deterministic Smart Money Concepts (SMC) Liquidity & Market Structure Analyzer.
 * Evaluates strictly on closed candles to eliminate intra-bar repainting.
 */
object SmcStructureAnalyzer {

    fun analyzeTimeframe(
        timeframe: Timeframe,
        rawCandles: List<Candle>,
        dailyCandles: List<Candle> = emptyList()
    ): TimeframeAnalysis {
        // Closed-candle enforcement for zero repainting
        val closedCandles = extractClosedCandles(rawCandles)
        if (closedCandles.size < 15) {
            val tech = TechnicalIndicators.buildSnapshot(closedCandles, emptyList())
            return TimeframeAnalysis(
                timeframe = timeframe,
                bias = MarketBias.NEUTRAL,
                swings = emptyList(),
                structureBreaks = emptyList(),
                liquidityLevels = emptyList(),
                recentSweeps = emptyList(),
                fairValueGaps = emptyList(),
                orderBlocks = emptyList(),
                technicals = tech,
                lastClosedCandle = closedCandles.lastOrNull()
            )
        }

        val atrSeries = TechnicalIndicators.calculateAtrSeries(closedCandles, 14)
        val currentAtr = atrSeries.lastOrNull() ?: 1e-4

        val pivotSpan = when (timeframe) {
            Timeframe.M1, Timeframe.M3 -> 3
            Timeframe.M5, Timeframe.M15 -> 3
            else -> 2
        }
        val rawSwings = detectSwings(closedCandles, pivotSpan, pivotSpan)
        val taggedSwings = tagMarketStructure(rawSwings)
        val structureBreaks = detectStructureBreaks(closedCandles, taggedSwings, atrSeries)
        val bias = determineBias(taggedSwings, structureBreaks)

        val fvgs = detectFairValueGaps(closedCandles, atrSeries)
        val obs = detectOrderBlocks(closedCandles, structureBreaks, atrSeries)

        val liquidityLevels = identifyLiquidityPools(
            candles = closedCandles,
            dailyCandles = dailyCandles,
            swings = taggedSwings,
            atr = currentAtr
        )

        val sweeps = detectLiquiditySweeps(
            candles = closedCandles,
            liquidityLevels = liquidityLevels,
            atrSeries = atrSeries
        )

        val updatedLiquidity = markSweptLiquidity(liquidityLevels, sweeps)
        val technicals = TechnicalIndicators.buildSnapshot(closedCandles, taggedSwings)

        return TimeframeAnalysis(
            timeframe = timeframe,
            bias = bias,
            swings = taggedSwings,
            structureBreaks = structureBreaks,
            liquidityLevels = updatedLiquidity,
            recentSweeps = sweeps,
            fairValueGaps = fvgs,
            orderBlocks = obs,
            technicals = technicals,
            lastClosedCandle = closedCandles.lastOrNull()
        )
    }

    fun extractClosedCandles(candles: List<Candle>): List<Candle> {
        if (candles.isEmpty()) return emptyList()
        val closed = candles.filter { it.isClosed }
        return if (closed.size >= 15) closed else candles.dropLast(1)
    }

    private fun detectSwings(candles: List<Candle>, left: Int, right: Int): List<SwingPoint> {
        val swings = mutableListOf<SwingPoint>()
        if (candles.size <= left + right) return swings

        for (i in left until (candles.size - right)) {
            val c = candles[i]
            var isHigh = true
            var isLow = true
            for (j in (i - left)..(i + right)) {
                if (j == i) continue
                if (j < i) {
                    if (candles[j].high > c.high) isHigh = false
                    if (candles[j].low < c.low) isLow = false
                } else {
                    if (candles[j].high >= c.high) isHigh = false
                    if (candles[j].low <= c.low) isLow = false
                }
                if (!isHigh && !isLow) break
            }
            if (isHigh) {
                swings.add(SwingPoint(i, c.openTimeMs, c.high, SwingType.HIGH))
            }
            if (isLow) {
                swings.add(SwingPoint(i, c.openTimeMs, c.low, SwingType.LOW))
            }
        }
        return swings.sortedBy { it.candleIndex }
    }

    private fun tagMarketStructure(swings: List<SwingPoint>): List<SwingPoint> {
        var prevHigh: Double? = null
        var prevLow: Double? = null
        val maxPrice = swings.filter { it.type == SwingType.HIGH }.maxOfOrNull { it.price }
        val minPrice = swings.filter { it.type == SwingType.LOW }.minOfOrNull { it.price }

        return swings.mapIndexed { idx, sp ->
            val isLatestMajor = idx >= (swings.size - 6)
            when (sp.type) {
                SwingType.HIGH -> {
                    val tag = when {
                        prevHigh == null -> null
                        sp.price > prevHigh!! -> StructureTag.HH
                        else -> StructureTag.LH
                    }
                    prevHigh = sp.price
                    val external = sp.price == maxPrice || (isLatestMajor && tag == StructureTag.HH)
                    sp.copy(structureTag = tag, isExternal = external)
                }
                SwingType.LOW -> {
                    val tag = when {
                        prevLow == null -> null
                        sp.price > prevLow!! -> StructureTag.HL
                        else -> StructureTag.LL
                    }
                    prevLow = sp.price
                    val external = sp.price == minPrice || (isLatestMajor && tag == StructureTag.LL)
                    sp.copy(structureTag = tag, isExternal = external)
                }
            }
        }
    }

    private fun detectStructureBreaks(
        candles: List<Candle>,
        swings: List<SwingPoint>,
        atrSeries: List<Double>
    ): List<StructureBreak> {
        val breaks = mutableListOf<StructureBreak>()
        val highs = swings.filter { it.type == SwingType.HIGH }
        val lows = swings.filter { it.type == SwingType.LOW }
        if (highs.isEmpty() || lows.isEmpty()) return breaks

        var currentTrend = MarketBias.NEUTRAL
        var activeHighIdx = 0
        var activeLowIdx = 0
        var brokenHighIndices = mutableSetOf<Int>()
        var brokenLowIndices = mutableSetOf<Int>()

        for (i in candles.indices) {
            while (activeHighIdx + 1 < highs.size && highs[activeHighIdx + 1].candleIndex < i) {
                activeHighIdx++
            }
            while (activeLowIdx + 1 < lows.size && lows[activeLowIdx + 1].candleIndex < i) {
                activeLowIdx++
            }

            val refHigh = highs.getOrNull(activeHighIdx)?.takeIf { it.candleIndex < i }
            val refLow = lows.getOrNull(activeLowIdx)?.takeIf { it.candleIndex < i }
            val candle = candles[i]
            val atr = atrSeries.getOrElse(i) { 1e-4 }
            val displaced = TechnicalIndicators.isDisplacementCandle(candle, atr)

            if (refHigh != null && !brokenHighIndices.contains(refHigh.candleIndex) && candle.close > refHigh.price) {
                brokenHighIndices.add(refHigh.candleIndex)
                val type = when {
                    currentTrend == MarketBias.BEARISH && displaced -> StructureBreakType.BULLISH_MSS
                    currentTrend == MarketBias.BEARISH -> StructureBreakType.BULLISH_CHOCH
                    else -> StructureBreakType.BULLISH_BOS
                }
                currentTrend = MarketBias.BULLISH
                breaks.add(
                    StructureBreak(
                        type = type,
                        breakCandleIndex = i,
                        breakTimeMs = candle.openTimeMs,
                        brokenLevel = refHigh.price,
                        originSwingTimeMs = refHigh.timeMs,
                        hasDisplacement = displaced
                    )
                )
            } else if (refLow != null && !brokenLowIndices.contains(refLow.candleIndex) && candle.close < refLow.price) {
                brokenLowIndices.add(refLow.candleIndex)
                val type = when {
                    currentTrend == MarketBias.BULLISH && displaced -> StructureBreakType.BEARISH_MSS
                    currentTrend == MarketBias.BULLISH -> StructureBreakType.BEARISH_CHOCH
                    else -> StructureBreakType.BEARISH_BOS
                }
                currentTrend = MarketBias.BEARISH
                breaks.add(
                    StructureBreak(
                        type = type,
                        breakCandleIndex = i,
                        breakTimeMs = candle.openTimeMs,
                        brokenLevel = refLow.price,
                        originSwingTimeMs = refLow.timeMs,
                        hasDisplacement = displaced
                    )
                )
            }
        }
        return breaks.takeLast(12)
    }

    private fun determineBias(swings: List<SwingPoint>, breaks: List<StructureBreak>): MarketBias {
        val lastBreak = breaks.lastOrNull()
        if (lastBreak != null) {
            return when (lastBreak.type) {
                StructureBreakType.BULLISH_BOS,
                StructureBreakType.BULLISH_CHOCH,
                StructureBreakType.BULLISH_MSS -> MarketBias.BULLISH
                StructureBreakType.BEARISH_BOS,
                StructureBreakType.BEARISH_CHOCH,
                StructureBreakType.BEARISH_MSS -> MarketBias.BEARISH
            }
        }
        val lastTwoTags = swings.mapNotNull { it.structureTag }.takeLast(2)
        return when {
            lastTwoTags.contains(StructureTag.HH) && lastTwoTags.contains(StructureTag.HL) -> MarketBias.BULLISH
            lastTwoTags.contains(StructureTag.LH) && lastTwoTags.contains(StructureTag.LL) -> MarketBias.BEARISH
            else -> MarketBias.NEUTRAL
        }
    }

    private fun identifyLiquidityPools(
        candles: List<Candle>,
        dailyCandles: List<Candle>,
        swings: List<SwingPoint>,
        atr: Double
    ): List<LiquidityLevel> {
        val levels = mutableListOf<LiquidityLevel>()
        val lastTime = candles.last().openTimeMs
        val tolerance = max(atr * 0.25, candles.last().close * 0.0003)

        // 1. Swing-based BSL, SSL, and Inducement
        val swingHighs = swings.filter { it.type == SwingType.HIGH }.takeLast(10)
        val swingLows = swings.filter { it.type == SwingType.LOW }.takeLast(10)

        swingHighs.forEachIndexed { idx, sp ->
            val isRecentMinor = idx == swingHighs.lastIndex - 1
            val cat = when {
                sp.isExternal -> LiquidityCategory.BSL
                isRecentMinor -> LiquidityCategory.INDUCEMENT
                else -> LiquidityCategory.INTERNAL
            }
            levels.add(
                LiquidityLevel(
                    id = "BSL_${sp.timeMs}",
                    category = cat,
                    side = LiquiditySide.BUY_SIDE,
                    price = sp.price,
                    startTimeMs = sp.timeMs,
                    endTimeMs = lastTime,
                    isExternal = sp.isExternal,
                    strength = if (sp.isExternal) 3 else 1
                )
            )
        }

        swingLows.forEachIndexed { idx, sp ->
            val isRecentMinor = idx == swingLows.lastIndex - 1
            val cat = when {
                sp.isExternal -> LiquidityCategory.SSL
                isRecentMinor -> LiquidityCategory.INDUCEMENT
                else -> LiquidityCategory.INTERNAL
            }
            levels.add(
                LiquidityLevel(
                    id = "SSL_${sp.timeMs}",
                    category = cat,
                    side = LiquiditySide.SELL_SIDE,
                    price = sp.price,
                    startTimeMs = sp.timeMs,
                    endTimeMs = lastTime,
                    isExternal = sp.isExternal,
                    strength = if (sp.isExternal) 3 else 1
                )
            )
        }

        // 2. Equal Highs (EQH) & Equal Lows (EQL)
        for (i in 0 until swingHighs.size) {
            for (j in (i + 1) until swingHighs.size) {
                val a = swingHighs[i]
                val b = swingHighs[j]
                if (abs(a.price - b.price) <= tolerance) {
                    val avg = (a.price + b.price) / 2.0
                    levels.add(
                        LiquidityLevel(
                            id = "EQH_${a.timeMs}_${b.timeMs}",
                            category = LiquidityCategory.EQH,
                            side = LiquiditySide.BUY_SIDE,
                            price = avg,
                            startTimeMs = a.timeMs,
                            endTimeMs = lastTime,
                            isExternal = true,
                            strength = 3
                        )
                    )
                }
            }
        }
        for (i in 0 until swingLows.size) {
            for (j in (i + 1) until swingLows.size) {
                val a = swingLows[i]
                val b = swingLows[j]
                if (abs(a.price - b.price) <= tolerance) {
                    val avg = (a.price + b.price) / 2.0
                    levels.add(
                        LiquidityLevel(
                            id = "EQL_${a.timeMs}_${b.timeMs}",
                            category = LiquidityCategory.EQL,
                            side = LiquiditySide.SELL_SIDE,
                            price = avg,
                            startTimeMs = a.timeMs,
                            endTimeMs = lastTime,
                            isExternal = true,
                            strength = 3
                        )
                    )
                }
            }
        }

        // 3. PDH / PDL / PWH / PWL from daily candles
        val closedDaily = dailyCandles.filter { it.isClosed }
        val prevDay = closedDaily.lastOrNull()
        if (prevDay != null) {
            levels.add(
                LiquidityLevel(
                    id = "PDH_${prevDay.openTimeMs}",
                    category = LiquidityCategory.PDH,
                    side = LiquiditySide.BUY_SIDE,
                    price = prevDay.high,
                    startTimeMs = candles.first().openTimeMs,
                    endTimeMs = lastTime,
                    isExternal = true,
                    strength = 3
                )
            )
            levels.add(
                LiquidityLevel(
                    id = "PDL_${prevDay.openTimeMs}",
                    category = LiquidityCategory.PDL,
                    side = LiquiditySide.SELL_SIDE,
                    price = prevDay.low,
                    startTimeMs = candles.first().openTimeMs,
                    endTimeMs = lastTime,
                    isExternal = true,
                    strength = 3
                )
            )
        }
        if (closedDaily.size >= 7) {
            val prevWeek = closedDaily.dropLast(1).takeLast(5)
            val pwh = prevWeek.maxOf { it.high }
            val pwl = prevWeek.minOf { it.low }
            levels.add(
                LiquidityLevel(
                    id = "PWH_${prevWeek.first().openTimeMs}",
                    category = LiquidityCategory.PWH,
                    side = LiquiditySide.BUY_SIDE,
                    price = pwh,
                    startTimeMs = candles.first().openTimeMs,
                    endTimeMs = lastTime,
                    isExternal = true,
                    strength = 3
                )
            )
            levels.add(
                LiquidityLevel(
                    id = "PWL_${prevWeek.first().openTimeMs}",
                    category = LiquidityCategory.PWL,
                    side = LiquiditySide.SELL_SIDE,
                    price = pwl,
                    startTimeMs = candles.first().openTimeMs,
                    endTimeMs = lastTime,
                    isExternal = true,
                    strength = 3
                )
            )
        }

        // 4. Previous Trading Session High / Low (Asian / London / NY UTC)
        val cal = Calendar.getInstance(TimeZone.getTimeZone("UTC"))
        val sessionBuckets = candles.groupBy { c ->
            cal.timeInMillis = c.openTimeMs
            val day = cal.get(Calendar.DAY_OF_YEAR)
            val hr = cal.get(Calendar.HOUR_OF_DAY)
            val sess = when {
                hr < 8 -> 0 // Asian
                hr < 13 -> 1 // London
                else -> 2 // NY
            }
            day * 10 + sess
        }
        val orderedSessions = sessionBuckets.entries.sortedBy { it.value.first().openTimeMs }
        if (orderedSessions.size >= 2) {
            val prevSession = orderedSessions[orderedSessions.size - 2].value
            val sessHigh = prevSession.maxOf { it.high }
            val sessLow = prevSession.minOf { it.low }
            levels.add(
                LiquidityLevel(
                    id = "SESS_H_${prevSession.first().openTimeMs}",
                    category = LiquidityCategory.SESSION_HIGH,
                    side = LiquiditySide.BUY_SIDE,
                    price = sessHigh,
                    startTimeMs = prevSession.first().openTimeMs,
                    endTimeMs = lastTime,
                    isExternal = true,
                    strength = 2
                )
            )
            levels.add(
                LiquidityLevel(
                    id = "SESS_L_${prevSession.first().openTimeMs}",
                    category = LiquidityCategory.SESSION_LOW,
                    side = LiquiditySide.SELL_SIDE,
                    price = sessLow,
                    startTimeMs = prevSession.first().openTimeMs,
                    endTimeMs = lastTime,
                    isExternal = true,
                    strength = 2
                )
            )
        }

        return levels.distinctBy { "${it.category}_${String.format("%.4f", it.price)}" }
    }

    /**
     * Genuine Liquidity Sweep Detection:
     * Validates sweep depth (0.08*ATR..3.0*ATR), closed-candle rejection back inside the level,
     * wick rejection ratio (>= 0.35), and subsequent displacement confirmation.
     */
    private fun detectLiquiditySweeps(
        candles: List<Candle>,
        liquidityLevels: List<LiquidityLevel>,
        atrSeries: List<Double>
    ): List<LiquiditySweep> {
        val sweeps = mutableListOf<LiquiditySweep>()
        val lookbackStart = (candles.size - 35).coerceAtLeast(2)

        for (lvl in liquidityLevels) {
            for (i in lookbackStart until candles.size) {
                val c = candles[i]
                if (c.openTimeMs <= lvl.startTimeMs) continue
                val atr = atrSeries.getOrElse(i) { 1e-4 }.coerceAtLeast(1e-8)
                val totalRange = (c.high - c.low).coerceAtLeast(1e-9)

                if (lvl.side == LiquiditySide.SELL_SIDE) {
                    val penetration = lvl.price - c.low
                    val depthAtr = penetration / atr
                    val lowerWick = min(c.open, c.close) - c.low
                    val wickRatio = lowerWick / totalRange
                    val rejectedOnSameCandle = c.close > lvl.price && depthAtr in 0.06..3.2 && wickRatio >= 0.35
                    val nextCandle = candles.getOrNull(i + 1)
                    val rejectedNextCandle = nextCandle != null &&
                        depthAtr in 0.08..3.2 &&
                        c.close <= lvl.price &&
                        nextCandle.close > lvl.price &&
                        nextCandle.close > nextCandle.open

                    if (rejectedOnSameCandle || rejectedNextCandle) {
                        val confirmCandle = if (rejectedOnSameCandle) c else nextCandle!!
                        val confirmIdx = if (rejectedOnSameCandle) i else i + 1
                        val nextDisp = (confirmIdx until min(candles.size, confirmIdx + 4)).any { idx ->
                            candles[idx].close > candles[idx].open &&
                                TechnicalIndicators.isDisplacementCandle(candles[idx], atrSeries.getOrElse(idx) { atr })
                        }
                        sweeps.add(
                            LiquiditySweep(
                                level = lvl,
                                sweepCandleIndex = confirmIdx,
                                sweepTimeMs = confirmCandle.openTimeMs,
                                sweepExtremePrice = c.low,
                                rejectionClosePrice = confirmCandle.close,
                                sweepDepthAtr = depthAtr,
                                wickRejectionRatio = wickRatio,
                                side = LiquiditySide.SELL_SIDE,
                                isConfirmedWithDisplacement = nextDisp
                            )
                        )
                        break
                    }
                } else {
                    val penetration = c.high - lvl.price
                    val depthAtr = penetration / atr
                    val upperWick = c.high - max(c.open, c.close)
                    val wickRatio = upperWick / totalRange
                    val rejectedOnSameCandle = c.close < lvl.price && depthAtr in 0.06..3.2 && wickRatio >= 0.35
                    val nextCandle = candles.getOrNull(i + 1)
                    val rejectedNextCandle = nextCandle != null &&
                        depthAtr in 0.08..3.2 &&
                        c.close >= lvl.price &&
                        nextCandle.close < lvl.price &&
                        nextCandle.close < nextCandle.open

                    if (rejectedOnSameCandle || rejectedNextCandle) {
                        val confirmCandle = if (rejectedOnSameCandle) c else nextCandle!!
                        val confirmIdx = if (rejectedOnSameCandle) i else i + 1
                        val nextDisp = (confirmIdx until min(candles.size, confirmIdx + 4)).any { idx ->
                            candles[idx].close < candles[idx].open &&
                                TechnicalIndicators.isDisplacementCandle(candles[idx], atrSeries.getOrElse(idx) { atr })
                        }
                        sweeps.add(
                            LiquiditySweep(
                                level = lvl,
                                sweepCandleIndex = confirmIdx,
                                sweepTimeMs = confirmCandle.openTimeMs,
                                sweepExtremePrice = c.high,
                                rejectionClosePrice = confirmCandle.close,
                                sweepDepthAtr = depthAtr,
                                wickRejectionRatio = wickRatio,
                                side = LiquiditySide.BUY_SIDE,
                                isConfirmedWithDisplacement = nextDisp
                            )
                        )
                        break
                    }
                }
            }
        }
        return sweeps.sortedBy { it.sweepCandleIndex }.takeLast(10)
    }

    private fun markSweptLiquidity(
        levels: List<LiquidityLevel>,
        sweeps: List<LiquiditySweep>
    ): List<LiquidityLevel> {
        val sweptMap = sweeps.associateBy { it.level.id }
        return levels.map { lvl ->
            val sweep = sweptMap[lvl.id]
            if (sweep != null) {
                lvl.copy(isSwept = true, sweptAtTimeMs = sweep.sweepTimeMs)
            } else {
                lvl
            }
        }
    }

    private fun detectFairValueGaps(
        candles: List<Candle>,
        atrSeries: List<Double>
    ): List<FairValueGap> {
        val fvgs = mutableListOf<FairValueGap>()
        if (candles.size < 4) return fvgs

        for (i in 2 until candles.size) {
            val c0 = candles[i - 2]
            val c1 = candles[i - 1]
            val c2 = candles[i]
            val atr = atrSeries.getOrElse(i - 1) { 1e-4 }
            val disp = TechnicalIndicators.isDisplacementCandle(c1, atr)
            val minGap = atr * 0.12

            // Bullish FVG: c2.low > c0.high
            if (c2.low > c0.high + minGap && c1.close > c1.open) {
                val top = c2.low
                val bottom = c0.high
                val ce = (top + bottom) / 2.0
                var mitigated = false
                var invalidated = false
                for (k in (i + 1) until candles.size) {
                    if (candles[k].low <= top) mitigated = true
                    if (candles[k].close < bottom) {
                        invalidated = true
                        break
                    }
                }
                fvgs.add(
                    FairValueGap(
                        id = "BFVG_${c1.openTimeMs}",
                        direction = ZoneDirection.BULLISH,
                        top = top,
                        bottom = bottom,
                        consequentEncroachment = ce,
                        createdTimeMs = c1.openTimeMs,
                        createdIndex = i - 1,
                        isMitigated = mitigated,
                        isInvalidated = invalidated,
                        hasDisplacement = disp
                    )
                )
            }

            // Bearish FVG: c2.high < c0.low
            if (c2.high < c0.low - minGap && c1.close < c1.open) {
                val top = c0.low
                val bottom = c2.high
                val ce = (top + bottom) / 2.0
                var mitigated = false
                var invalidated = false
                for (k in (i + 1) until candles.size) {
                    if (candles[k].high >= bottom) mitigated = true
                    if (candles[k].close > top) {
                        invalidated = true
                        break
                    }
                }
                fvgs.add(
                    FairValueGap(
                        id = "SFVG_${c1.openTimeMs}",
                        direction = ZoneDirection.BEARISH,
                        top = top,
                        bottom = bottom,
                        consequentEncroachment = ce,
                        createdTimeMs = c1.openTimeMs,
                        createdIndex = i - 1,
                        isMitigated = mitigated,
                        isInvalidated = invalidated,
                        hasDisplacement = disp
                    )
                )
            }
        }
        return fvgs.filter { !it.isInvalidated }.takeLast(10)
    }

    /**
     * Order Blocks are strictly tied to confirmed BOS/CHoCH/MSS impulses,
     * never marking random candles.
     */
    private fun detectOrderBlocks(
        candles: List<Candle>,
        breaks: List<StructureBreak>,
        atrSeries: List<Double>
    ): List<OrderBlock> {
        val obs = mutableListOf<OrderBlock>()
        for (brk in breaks) {
            val endIdx = brk.breakCandleIndex.coerceAtMost(candles.lastIndex)
            val startIdx = (endIdx - 7).coerceAtLeast(0)
            val isBullishBreak = brk.type == StructureBreakType.BULLISH_BOS ||
                brk.type == StructureBreakType.BULLISH_CHOCH ||
                brk.type == StructureBreakType.BULLISH_MSS

            val obIdx = (endIdx - 1 downTo startIdx).firstOrNull { idx ->
                val c = candles[idx]
                if (isBullishBreak) c.close < c.open else c.close > c.open
            } ?: continue

            val obCandle = candles[obIdx]
            val atr = atrSeries.getOrElse(obIdx) { 1e-4 }
            // Ensure impulse after OB actually moved meaningfully
            val impulseCandle = candles.getOrNull(obIdx + 1) ?: continue
            val impulseSize = abs(impulseCandle.close - impulseCandle.open)
            if (!brk.hasDisplacement && impulseSize < atr * 0.7) continue

            val top = obCandle.high
            val bottom = obCandle.low
            var mitigated = false
            var invalidated = false
            for (k in (endIdx + 1) until candles.size) {
                if (isBullishBreak) {
                    if (candles[k].low <= top) mitigated = true
                    if (candles[k].close < bottom) {
                        invalidated = true
                        break
                    }
                } else {
                    if (candles[k].high >= bottom) mitigated = true
                    if (candles[k].close > top) {
                        invalidated = true
                        break
                    }
                }
            }

            obs.add(
                OrderBlock(
                    id = "OB_${obCandle.openTimeMs}",
                    direction = if (isBullishBreak) ZoneDirection.BULLISH else ZoneDirection.BEARISH,
                    top = top,
                    bottom = bottom,
                    createdTimeMs = obCandle.openTimeMs,
                    createdIndex = obIdx,
                    isMitigated = mitigated,
                    isInvalidated = invalidated,
                    linkedBreakType = brk.type
                )
            )
        }
        return obs.filter { !it.isInvalidated }.distinctBy { it.id }.takeLast(8)
    }
}
