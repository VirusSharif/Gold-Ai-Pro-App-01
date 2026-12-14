package com.example.ui.chart

import com.example.domain.model.Candle
import com.example.domain.model.TradeSignal
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

/**
 * Immutable snapshot of the active chart viewport transformation.
 * All chart overlays (signals, position boxes, manual drawings, crosshairs)
 * convert time <-> X and price <-> Y exclusively through this coordinate system.
 */
data class ChartViewport(
    val candles: List<Candle>,
    val startBar: Float,
    val visibleBars: Float,
    val minPrice: Double,
    val maxPrice: Double,
    val chartWidth: Float,
    val chartHeight: Float,
    val intervalMs: Long
) {
    val barStep: Float
        get() = chartWidth / visibleBars.coerceAtLeast(1f)
}

/**
 * Exact, unclamped screen-space geometry for a TradingView-style Position Box
 * derived solely from canonical time and price anchors.
 */
data class PositionBoxGeometry(
    val startX: Float,
    val endX: Float,
    val yEntry: Float,
    val ySl: Float,
    val yTp1: Float,
    val yTp2: Float,
    val yTp3: Float,
    val profitTop: Float,
    val profitBottom: Float,
    val riskTop: Float,
    val riskBottom: Float
) {
    val boxWidth: Float get() = (endX - startX).coerceAtLeast(0f)
    val isHorizontallyVisible: Boolean get() = endX >= 0f && startX <= Float.MAX_VALUE
}

object ChartCoordinateMapper {

    const val DEFAULT_VISIBLE_BARS = 80f
    const val DEFAULT_RIGHT_OFFSET_BARS = 24f

    fun clampVisibleBars(candlesCount: Int, desiredVisibleBars: Float): Float {
        val maxVis = candlesCount.coerceAtLeast(16).coerceAtMost(1000).toFloat()
        val minVis = min(12f, maxVis)
        return desiredVisibleBars.coerceIn(minVis, maxVis)
    }

    /**
     * Valid horizontal rightOffset range in bar widths:
     * - Negative values pan LEFT into historical candles (0 = latest candle at right border).
     * - Positive values pan RIGHT into empty future chart space past the latest candle.
     */
    fun rightOffsetBounds(candlesCount: Int, visibleBars: Float): ClosedFloatingPointRange<Float> {
        val safeKeepLeft = min(4f, visibleBars * 0.25f)
        val minOffset = -(candlesCount.toFloat() - safeKeepLeft).coerceAtLeast(0f)
        val maxOffset = max(visibleBars - min(4f, visibleBars * 0.2f), 20f)
        return minOffset..maxOffset
    }

    fun initialRightOffsetForCount(
        candlesCount: Int,
        visibleBars: Float,
        configuredRightOffset: Float = DEFAULT_RIGHT_OFFSET_BARS
    ): Float {
        val bounds = rightOffsetBounds(candlesCount, visibleBars)
        val cappedDefault = min(configuredRightOffset, visibleBars * 0.375f)
        return cappedDefault.coerceIn(bounds.start, bounds.endInclusive)
    }

    fun computeViewport(
        candles: List<Candle>,
        visibleBars: Float,
        rightOffsetBars: Float,
        priceZoom: Float,
        pricePanFactor: Float,
        chartWidth: Float,
        chartHeight: Float,
        intervalMs: Long
    ): ChartViewport {
        val clampedVisible = clampVisibleBars(candles.size, visibleBars)
        val bounds = rightOffsetBounds(candles.size, clampedVisible)
        val clampedRightOffset = rightOffsetBars.coerceIn(bounds.start, bounds.endInclusive)
        val endBar = candles.size.toFloat() + clampedRightOffset
        val startBar = endBar - clampedVisible
        val (minP, maxP) = computePriceBounds(
            candles = candles,
            startBar = startBar,
            visibleBars = clampedVisible,
            priceZoom = priceZoom,
            pricePanFactor = pricePanFactor
        )
        return ChartViewport(
            candles = candles,
            startBar = startBar,
            visibleBars = clampedVisible,
            minPrice = minP,
            maxPrice = maxP,
            chartWidth = chartWidth,
            chartHeight = chartHeight,
            intervalMs = intervalMs
        )
    }

    /**
     * Translates touch drag pan.x into updated rightOffsetBars:
     * - Swiping finger RIGHT (panPx > 0) reveals older history (rightOffset decreases).
     * - Swiping finger LEFT (panPx < 0) moves into empty future space (rightOffset increases).
     */
    fun applyHorizontalPan(
        candlesCount: Int,
        visibleBars: Float,
        currentRightOffsetBars: Float,
        panPx: Float,
        chartWidth: Float
    ): Float {
        val clampedVisible = clampVisibleBars(candlesCount, visibleBars)
        val barStep = (chartWidth / clampedVisible).coerceAtLeast(0.5f)
        val deltaBars = panPx / barStep
        val bounds = rightOffsetBounds(candlesCount, clampedVisible)
        return (currentRightOffsetBars - deltaBars).coerceIn(bounds.start, bounds.endInclusive)
    }

    /**
     * Applies zoom while either scaling future space naturally (autoFollow = true)
     * or anchoring strictly to the bar under pivotRatio without pulling back to latest candle (autoFollow = false).
     */
    fun applyZoom(
        candlesCount: Int,
        currentVisibleBars: Float,
        currentRightOffsetBars: Float,
        zoomFactor: Float,
        pivotRatio: Float,
        autoFollow: Boolean,
        panPx: Float = 0f,
        chartWidth: Float = 900f
    ): Pair<Float, Float> {
        val safeCurVis = clampVisibleBars(candlesCount, currentVisibleBars)
        val nextVisible = clampVisibleBars(candlesCount, safeCurVis / zoomFactor.coerceAtLeast(0.1f))
        val bounds = rightOffsetBounds(candlesCount, nextVisible)

        if (autoFollow) {
            val scale = nextVisible / safeCurVis
            val minFuture = min(6f, nextVisible * 0.25f)
            val maxFuture = max(30f, nextVisible * 0.40f)
            val nextRight = (currentRightOffsetBars * scale)
                .coerceIn(minFuture, maxFuture)
                .coerceIn(bounds.start, bounds.endInclusive)
            return nextVisible to nextRight
        }

        val currentStartBar = candlesCount.toFloat() + currentRightOffsetBars - safeCurVis
        val pivotBar = currentStartBar + pivotRatio.coerceIn(0f, 1f) * safeCurVis
        val nextBarStep = (chartWidth / nextVisible).coerceAtLeast(0.5f)
        val panBars = panPx / nextBarStep
        val nextStartBar = pivotBar - pivotRatio.coerceIn(0f, 1f) * nextVisible - panBars
        val nextEndBar = nextStartBar + nextVisible
        val nextRightOffset = (nextEndBar - candlesCount.toFloat()).coerceIn(bounds.start, bounds.endInclusive)
        return nextVisible to nextRightOffset
    }

    /**
     * Preserves viewport behavior when new live candles arrive:
     * - autoFollow == true: maintains configured rightOffset future space with latest candle visible.
     * - autoFollow == false: shifts rightOffsetBars by -addedBars so user's viewport stays locked in place.
     */
    fun onNewCandlesArrived(
        candlesCount: Int,
        addedBars: Int,
        visibleBars: Float,
        currentRightOffsetBars: Float,
        autoFollow: Boolean
    ): Float {
        val clampedVisible = clampVisibleBars(candlesCount, visibleBars)
        val bounds = rightOffsetBounds(candlesCount, clampedVisible)
        return if (autoFollow) {
            currentRightOffsetBars.coerceIn(bounds.start, bounds.endInclusive)
        } else {
            (currentRightOffsetBars - addedBars).coerceIn(bounds.start, bounds.endInclusive)
        }
    }

    fun computePriceBounds(
        candles: List<Candle>,
        startBar: Float,
        visibleBars: Float,
        priceZoom: Float,
        pricePanFactor: Float
    ): Pair<Double, Double> {
        if (candles.isEmpty()) return 0.0 to 1.0
        val startIdx = startBar.toInt().coerceIn(0, candles.lastIndex)
        val rawEnd = kotlin.math.ceil((startBar + visibleBars).toDouble()).toInt()
        val endIdx = rawEnd.coerceIn(startIdx + 1, candles.size)
        val slice = candles.subList(startIdx, endIdx)
        val rawHigh = slice.maxOf { it.high }
        val rawLow = slice.minOf { it.low }
        val baseRange = (rawHigh - rawLow).coerceAtLeast(abs(rawHigh) * 0.0005).coerceAtLeast(1e-6)
        val center = (rawHigh + rawLow) / 2.0 + baseRange * pricePanFactor
        val halfSpan = (baseRange * 0.62) / priceZoom.coerceIn(0.25f, 6.0f)
        return (center - halfSpan) to (center + halfSpan)
    }

    /**
     * Maps any timestamp (ms) onto a continuous candle bar index across the full dataset.
     * - Matches any containing candle where openTimeMs <= timeMs <= closeTimeMs (crucial across 1M..1D switches).
     * - Projects linearly left/right outside loaded candle history using timeframe intervalMs,
     *   never clamping off-screen anchors to viewport boundaries.
     */
    fun timeToBarIndex(
        candles: List<Candle>,
        timeMs: Long,
        intervalMs: Long
    ): Float {
        if (candles.isEmpty()) return 0f
        val safeInterval = intervalMs.coerceAtLeast(1L).toDouble()
        val first = candles.first()
        if (timeMs < first.openTimeMs) {
            return ((timeMs - first.openTimeMs).toDouble() / safeInterval).toFloat()
        }
        val last = candles.last()
        val lastEffectiveClose = max(last.closeTimeMs, last.openTimeMs + intervalMs - 1L)
        if (timeMs > lastEffectiveClose) {
            return candles.lastIndex.toFloat() + ((timeMs - last.openTimeMs).toDouble() / safeInterval).toFloat()
        }

        // Binary search for largest index with openTimeMs <= timeMs
        var lo = 0
        var hi = candles.lastIndex
        var candidate = 0
        while (lo <= hi) {
            val mid = (lo + hi) ushr 1
            val midOpen = candles[mid].openTimeMs
            if (midOpen <= timeMs) {
                candidate = mid
                lo = mid + 1
            } else {
                hi = mid - 1
            }
        }

        val c = candles[candidate]
        val cClose = max(c.closeTimeMs, c.openTimeMs + intervalMs - 1L)
        if (timeMs <= cClose || candidate == candles.lastIndex) {
            return candidate.toFloat()
        }

        // Gap between candidate.closeTimeMs and candles[candidate + 1].openTimeMs
        val next = candles[candidate + 1]
        val gapSpan = (next.openTimeMs - c.openTimeMs).coerceAtLeast(1L).toDouble()
        val frac = ((timeMs - c.openTimeMs).toDouble() / gapSpan).coerceIn(0.0, 1.0)
        return (candidate + frac).toFloat()
    }

    fun candleCenterX(viewport: ChartViewport, candleIndex: Int): Float {
        return (candleIndex.toFloat() - viewport.startBar + 0.5f) * viewport.barStep
    }

    fun timeToX(viewport: ChartViewport, timeMs: Long): Float {
        val barIdx = timeToBarIndex(viewport.candles, timeMs, viewport.intervalMs)
        return (barIdx - viewport.startBar + 0.5f) * viewport.barStep
    }

    fun xToCandleIndex(viewport: ChartViewport, x: Float): Int {
        if (viewport.candles.isEmpty()) return 0
        val continuousBar = viewport.startBar + (x / viewport.barStep) - 0.5f
        return continuousBar.roundToInt().coerceIn(0, viewport.candles.lastIndex)
    }

    fun xToTime(viewport: ChartViewport, x: Float): Long {
        if (viewport.candles.isEmpty()) return 0L
        val continuousBar = viewport.startBar + (x / viewport.barStep) - 0.5f
        val nearestIdx = continuousBar.roundToInt()
        if (nearestIdx in viewport.candles.indices) {
            return viewport.candles[nearestIdx].openTimeMs
        }
        return if (nearestIdx < 0) {
            viewport.candles.first().openTimeMs + nearestIdx.toLong() * viewport.intervalMs
        } else {
            val extra = nearestIdx - viewport.candles.lastIndex
            viewport.candles.last().openTimeMs + extra.toLong() * viewport.intervalMs
        }
    }

    fun priceToY(viewport: ChartViewport, price: Double): Float {
        val span = (viewport.maxPrice - viewport.minPrice).let { if (abs(it) < 1e-12) 1.0 else it }
        val norm = ((price - viewport.minPrice) / span).toFloat()
        return viewport.chartHeight * (1f - norm)
    }

    fun yToPrice(viewport: ChartViewport, y: Float): Double {
        val span = viewport.maxPrice - viewport.minPrice
        val norm = 1.0 - (y / viewport.chartHeight.coerceAtLeast(1f)).toDouble()
        return viewport.minPrice + norm * span
    }

    /**
     * Computes exact TradingView-style Position Box screen geometry from canonical signal anchors.
     * - Left edge strictly locked to signal.anchorTimeMs (exact entry/signal candle).
     * - Right edge locked to signal end timestamp (outcomeTimestampMs if closed, else max(boxEndTimeMs, latestCandle)),
     *   with a minimum proportional candle width (4 * barStep) so it scales cleanly when zooming on coarse timeframes.
     * - Vertical edges use unclamped priceToY() so BUY/SELL zones stay aligned with exact chart prices.
     */
    fun computePositionBoxGeometry(
        viewport: ChartViewport,
        signal: TradeSignal
    ): PositionBoxGeometry {
        val startX = timeToX(viewport, signal.anchorTimeMs)

        val defaultSpanMs = 24L * viewport.intervalMs
        val lastCandleTime = viewport.candles.lastOrNull()?.openTimeMs ?: signal.anchorTimeMs
        val rawEndTimeMs = if (signal.status.isTerminalOutcome && signal.outcomeTimestampMs != null) {
            max(signal.outcomeTimestampMs, signal.anchorTimeMs)
        } else {
            max(signal.boxEndTimeMs ?: (signal.anchorTimeMs + defaultSpanMs), lastCandleTime)
        }

        val rawEndX = timeToX(viewport, rawEndTimeMs)
        val minScaledWidth = viewport.barStep * 4f
        val endX = max(rawEndX, startX + minScaledWidth)

        val yEntry = priceToY(viewport, signal.entryPrice)
        val ySl = priceToY(viewport, signal.stopLoss)
        val yTp1 = priceToY(viewport, signal.tp1)
        val yTp2 = priceToY(viewport, signal.tp2)
        val yTp3 = priceToY(viewport, signal.tp3)

        // BUY: TP3 > Entry (yTp3 < yEntry) -> Green profit above Entry; SL < Entry (ySl > yEntry) -> Red risk below Entry
        // SELL: TP3 < Entry (yTp3 > yEntry) -> Green profit below Entry; SL > Entry (ySl < yEntry) -> Red risk above Entry
        val profitTop = min(yEntry, yTp3)
        val profitBottom = max(yEntry, yTp3)
        val riskTop = min(yEntry, ySl)
        val riskBottom = max(yEntry, ySl)

        return PositionBoxGeometry(
            startX = startX,
            endX = endX,
            yEntry = yEntry,
            ySl = ySl,
            yTp1 = yTp1,
            yTp2 = yTp2,
            yTp3 = yTp3,
            profitTop = profitTop,
            profitBottom = profitBottom,
            riskTop = riskTop,
            riskBottom = riskBottom
        )
    }
}
