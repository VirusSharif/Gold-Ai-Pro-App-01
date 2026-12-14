package com.example

import com.example.data.local.TerminalSettings
import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.MarketBias
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal
import com.example.ui.chart.ChartCoordinateMapper
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartFutureSpaceTest {

    private fun buildSeries(
        count: Int,
        timeframe: Timeframe = Timeframe.M1,
        startTimeMs: Long = 1_750_000_200_000L,
        basePrice: Double = 3700.0
    ): List<Candle> {
        val intervalMs = timeframe.intervalMs
        return (0 until count).map { i ->
            val openT = startTimeMs + i * intervalMs
            val wave = kotlin.math.sin(i * 0.14) * 10.0 + (i * 0.04)
            val o = basePrice + wave
            val c = o + if (i % 2 == 0) 2.2 else -1.6
            Candle(
                openTimeMs = openT,
                closeTimeMs = openT + intervalMs - 1L,
                open = o,
                high = maxOf(o, c) + 2.8,
                low = minOf(o, c) - 2.6,
                close = c,
                volume = 110.0,
                isClosed = true
            )
        }
    }

    private fun makeSignal(
        direction: SignalDirection,
        anchorCandle: Candle,
        timeframe: Timeframe
    ): TradeSignal {
        val isBuy = direction == SignalDirection.BUY
        val entry = anchorCandle.close
        val sl = if (isBuy) entry - 14.0 else entry + 14.0
        val tp1 = if (isBuy) entry + 18.0 else entry - 18.0
        val tp2 = if (isBuy) entry + 32.0 else entry - 32.0
        val tp3 = if (isBuy) entry + 46.0 else entry - 46.0

        return TradeSignal(
            id = "SIG_FUTURE_${direction.name}_${timeframe.code}",
            setupSignature = "SIG_SIG_${direction.name}",
            symbol = "XAUUSD",
            direction = direction,
            classification = if (isBuy) SignalClassification.CONFIRMED_BUY else SignalClassification.CONFIRMED_SELL,
            executionType = EntryExecutionType.MARKET_ENTRY,
            setupType = "SSL Sweep + MSS",
            entryPrice = entry,
            stopLoss = sl,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            riskRewardTp1 = 1.29,
            riskRewardTp2 = 2.29,
            riskRewardTp3 = 3.29,
            analysisTimeframe = timeframe,
            executionTimeframe = timeframe,
            htfBias15m = if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH,
            mtfBias5m = if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH,
            ltfBias3m = if (isBuy) MarketBias.BULLISH else MarketBias.BEARISH,
            liquiditySweepLevel = sl,
            liquiditySweepLabel = "Sweep",
            marketStructureConfirmation = "MSS",
            fvgOrObInfo = "FVG",
            emaConfirmation = "EMA",
            rsiConfirmation = "RSI",
            fibConfluenceInfo = "0.618",
            validityConditions = "Valid",
            invalidationConditions = "SL",
            scoreBreakdown = ScoreBreakdown(25, 18, 12, 8, 10, 4, 3, 5),
            status = SignalStatus.ACTIVE,
            createdAtMs = anchorCandle.closeTimeMs,
            anchorTimeMs = anchorCandle.openTimeMs,
            boxEndTimeMs = anchorCandle.openTimeMs + 16L * timeframe.intervalMs
        )
    }

    @Test
    fun `TEST 1 - initial view provides 20 to 30 candle widths of empty future space with zero fake candles`() {
        val settings = TerminalSettings()
        assertTrue(settings.defaultRightOffsetBars in 20f..30f)

        val candles = buildSeries(300, Timeframe.M5)
        val initialSize = candles.size
        val rightOffset = ChartCoordinateMapper.initialRightOffsetForCount(
            candlesCount = candles.size,
            visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS,
            configuredRightOffset = settings.defaultRightOffsetBars
        )
        assertTrue(rightOffset in 20f..30f)

        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = ChartCoordinateMapper.DEFAULT_VISIBLE_BARS,
            rightOffsetBars = rightOffset,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M5.intervalMs
        )
        val latestX = ChartCoordinateMapper.candleCenterX(vp, candles.lastIndex)
        val futureSpacePx = vp.chartWidth - (latestX + vp.barStep * 0.5f)
        val futureSpaceBars = futureSpacePx / vp.barStep

        assertEquals(rightOffset, futureSpaceBars, 0.01f)
        assertTrue("Expected latest candle left of chart right edge", latestX < vp.chartWidth - vp.barStep * 20f)
        assertEquals(initialSize, candles.size)
    }

    @Test
    fun `TEST 2 - horizontal swiping moves smoothly into history and past latest candle into future space`() {
        val candles = buildSeries(250, Timeframe.M1)
        val chartWidth = 800f
        val visibleBars = 80f
        val barStep = chartWidth / visibleBars // 10 px/bar
        var rightOffset = ChartCoordinateMapper.initialRightOffsetForCount(candles.size, visibleBars, 24f)

        // Swipe finger RIGHT (panPx > 0) -> reveals older historical candles
        rightOffset = ChartCoordinateMapper.applyHorizontalPan(
            candlesCount = candles.size,
            visibleBars = visibleBars,
            currentRightOffsetBars = rightOffset,
            panPx = 500f, // 50 bars right
            chartWidth = chartWidth
        )
        assertEquals(-26f, rightOffset, 0.01f)

        // Swipe finger LEFT (panPx < 0) -> moves forward past latest candle into deep empty future space
        rightOffset = ChartCoordinateMapper.applyHorizontalPan(
            candlesCount = candles.size,
            visibleBars = visibleBars,
            currentRightOffsetBars = rightOffset,
            panPx = -760f, // 76 bars left -> +50f into future
            chartWidth = chartWidth
        )
        assertEquals(50f, rightOffset, 0.01f)

        val vpFuture = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = visibleBars,
            rightOffsetBars = rightOffset,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = chartWidth,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )
        val latestCenterX = ChartCoordinateMapper.candleCenterX(vpFuture, candles.lastIndex)
        // Latest candle moved well away from right border into left/center area, leaving 50 bars of future space
        assertTrue(latestCenterX < chartWidth * 0.4f)
    }

    @Test
    fun `TEST 3 - future area remains empty with projected timestamps and zero artificial OHLC candles`() {
        val candles = buildSeries(200, Timeframe.M15)
        val rightOffset = 45f
        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = 80f,
            rightOffsetBars = rightOffset,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M15.intervalMs
        )
        // Inspect X positions inside empty future space (bar indices beyond candles.lastIndex)
        val futureBarIdx = candles.lastIndex + 20
        val futureX = ChartCoordinateMapper.candleCenterX(vp, futureBarIdx)
        assertTrue(futureX in 0f..vp.chartWidth)

        // xToTime projects clean future timestamp without fabricating candle data
        val projectedTimeMs = ChartCoordinateMapper.xToTime(vp, futureX)
        assertEquals(
            candles.last().openTimeMs + 20L * Timeframe.M15.intervalMs,
            projectedTimeMs
        )
        assertEquals(200, candles.size)
        // Continuous bar past lastIndex + 0.5 is strictly empty future space (not a candle)
        val continuousBar = vp.startBar + (futureX / vp.barStep) - 0.5f
        assertFalse(continuousBar <= candles.lastIndex + 0.5f)
    }

    @Test
    fun `TEST 4 - zoom in and zoom out maintain accessible proportional future space in both modes`() {
        val candles = buildSeries(400, Timeframe.M5)
        val initialRight = 24f

        // Auto Follow ON: Zoom In (2x) and Zoom Out (0.4x) scale future space proportionally
        val (visZoomIn, rightZoomIn) = ChartCoordinateMapper.applyZoom(
            candlesCount = candles.size,
            currentVisibleBars = 80f,
            currentRightOffsetBars = initialRight,
            zoomFactor = 2.0f,
            pivotRatio = 0.5f,
            autoFollow = true,
            chartWidth = 800f
        )
        assertEquals(40f, visZoomIn, 0.01f)
        assertEquals(12f, rightZoomIn, 0.01f) // still 30% of viewport width!

        val (visZoomOut, rightZoomOut) = ChartCoordinateMapper.applyZoom(
            candlesCount = candles.size,
            currentVisibleBars = 80f,
            currentRightOffsetBars = initialRight,
            zoomFactor = 0.4f,
            pivotRatio = 0.5f,
            autoFollow = true,
            chartWidth = 800f
        )
        assertEquals(200f, visZoomOut, 0.01f)
        assertEquals(60f, rightZoomOut, 0.01f) // still 30% of viewport width!

        // Auto Follow OFF: user zoomed while exploring deep future space stays centered on pivot without jumping back
        val futureExploreRight = 56f
        val pivotRatio = 0.5f
        val startBefore = candles.size + futureExploreRight - 80f
        val pivotBefore = startBefore + pivotRatio * 80f

        val (visManual, rightManual) = ChartCoordinateMapper.applyZoom(
            candlesCount = candles.size,
            currentVisibleBars = 80f,
            currentRightOffsetBars = futureExploreRight,
            zoomFactor = 1.6f,
            pivotRatio = pivotRatio,
            autoFollow = false,
            chartWidth = 800f
        )
        val startAfter = candles.size + rightManual - visManual
        val pivotAfter = startAfter + pivotRatio * visManual
        assertEquals(pivotBefore, pivotAfter, 0.05f)
        assertTrue(rightManual > 20f)
    }

    @Test
    fun `TEST 5 - live updates with Auto Follow OFF preserve user viewport without jumping back to latest candle`() {
        val candlesBefore = buildSeries(220, Timeframe.M1)
        val visibleBars = 80f
        // User scrolled into history (-60 bars) or deep future (+48 bars) -> Auto Follow is OFF
        for (manualOffset in listOf(-60f, 48f)) {
            val vpBefore = ChartCoordinateMapper.computeViewport(
                candles = candlesBefore,
                visibleBars = visibleBars,
                rightOffsetBars = manualOffset,
                priceZoom = 1f,
                pricePanFactor = 0f,
                chartWidth = 800f,
                chartHeight = 600f,
                intervalMs = Timeframe.M1.intervalMs
            )

            // 3 new live candles arrive
            val candlesAfter = buildSeries(223, Timeframe.M1)
            val updatedOffset = ChartCoordinateMapper.onNewCandlesArrived(
                candlesCount = candlesAfter.size,
                addedBars = 3,
                visibleBars = visibleBars,
                currentRightOffsetBars = manualOffset,
                autoFollow = false
            )
            val vpAfter = ChartCoordinateMapper.computeViewport(
                candles = candlesAfter,
                visibleBars = visibleBars,
                rightOffsetBars = updatedOffset,
                priceZoom = 1f,
                pricePanFactor = 0f,
                chartWidth = 800f,
                chartHeight = 600f,
                intervalMs = Timeframe.M1.intervalMs
            )

            // Exact same historical/future bar window must remain locked in place!
            assertEquals(vpBefore.startBar, vpAfter.startBar, 0.01f)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vpBefore, 120),
                ChartCoordinateMapper.candleCenterX(vpAfter, 120),
                0.01f
            )
        }
    }

    @Test
    fun `TEST 6 - live updates with Auto Follow ON keep latest candle visible and maintain configured future space`() {
        val visibleBars = 80f
        val configuredRight = 24f

        val candlesBefore = buildSeries(200, Timeframe.M1)
        val offsetBefore = ChartCoordinateMapper.initialRightOffsetForCount(candlesBefore.size, visibleBars, configuredRight)
        val vpBefore = ChartCoordinateMapper.computeViewport(
            candles = candlesBefore,
            visibleBars = visibleBars,
            rightOffsetBars = offsetBefore,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        val candlesAfter = buildSeries(205, Timeframe.M1)
        val offsetAfter = ChartCoordinateMapper.onNewCandlesArrived(
            candlesCount = candlesAfter.size,
            addedBars = 5,
            visibleBars = visibleBars,
            currentRightOffsetBars = offsetBefore,
            autoFollow = true
        )
        val vpAfter = ChartCoordinateMapper.computeViewport(
            candles = candlesAfter,
            visibleBars = visibleBars,
            rightOffsetBars = offsetAfter,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        // Latest candle stays at the exact same screen X while preserving the configured 24-bar future space
        assertEquals(configuredRight, offsetAfter, 0.01f)
        assertEquals(
            ChartCoordinateMapper.candleCenterX(vpBefore, candlesBefore.lastIndex),
            ChartCoordinateMapper.candleCenterX(vpAfter, candlesAfter.lastIndex),
            0.01f
        )
    }

    @Test
    fun `TEST 7 and TEST 8 - BUY and SELL Position Boxes stay anchored across 1M 3M 5M 15M and 30M with future space enabled`() {
        val timeframes = listOf(Timeframe.M1, Timeframe.M3, Timeframe.M5, Timeframe.M15, Timeframe.M30)
        for (tf in timeframes) {
            val candles = buildSeries(240, timeframe = tf)
            val anchorIdx = 225
            for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
                val signal = makeSignal(dir, candles[anchorIdx], tf)

                // Default view with 24-bar future space
                val rightDefault = ChartCoordinateMapper.initialRightOffsetForCount(candles.size, 80f, 24f)
                assertTrue("[$tf] default right offset should be 20..30", rightDefault in 20f..30f)

                val vpDefault = ChartCoordinateMapper.computeViewport(
                    candles = candles,
                    visibleBars = 80f,
                    rightOffsetBars = rightDefault,
                    priceZoom = 1f,
                    pricePanFactor = 0f,
                    chartWidth = 900f,
                    chartHeight = 600f,
                    intervalMs = tf.intervalMs
                )
                val geomDefault = ChartCoordinateMapper.computePositionBoxGeometry(vpDefault, signal)
                assertEquals(
                    "[$tf][$dir] Position box startX must lock to anchor candle",
                    ChartCoordinateMapper.candleCenterX(vpDefault, anchorIdx),
                    geomDefault.startX,
                    0.01f
                )
                assertEquals(signal.entryPrice, ChartCoordinateMapper.yToPrice(vpDefault, geomDefault.yEntry), 1e-4)
                assertEquals(signal.stopLoss, ChartCoordinateMapper.yToPrice(vpDefault, geomDefault.ySl), 1e-4)
                assertEquals(signal.tp3, ChartCoordinateMapper.yToPrice(vpDefault, geomDefault.yTp3), 1e-4)

                // Pan into empty future space (rightOffset = 52 bars)
                val rightFuture = ChartCoordinateMapper.applyHorizontalPan(
                    candlesCount = candles.size,
                    visibleBars = 80f,
                    currentRightOffsetBars = rightDefault,
                    panPx = -315f,
                    chartWidth = 900f
                )
                assertTrue("[$tf] pan left should increase future space beyond 24", rightFuture > 45f)

                val vpFuture = ChartCoordinateMapper.computeViewport(
                    candles = candles,
                    visibleBars = 80f,
                    rightOffsetBars = rightFuture,
                    priceZoom = 1f,
                    pricePanFactor = 0f,
                    chartWidth = 900f,
                    chartHeight = 600f,
                    intervalMs = tf.intervalMs
                )
                val geomFuture = ChartCoordinateMapper.computePositionBoxGeometry(vpFuture, signal)
                assertEquals(
                    "[$tf][$dir] Position box must stay locked to anchor candle when panning into future space",
                    ChartCoordinateMapper.candleCenterX(vpFuture, anchorIdx),
                    geomFuture.startX,
                    0.01f
                )
                assertEquals(signal.entryPrice, ChartCoordinateMapper.yToPrice(vpFuture, geomFuture.yEntry), 1e-4)
            }
        }
    }
}
