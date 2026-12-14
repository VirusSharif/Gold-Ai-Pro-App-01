package com.example

import com.example.data.market.CandleUtils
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
import com.example.ui.chart.ChartViewport
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class ChartPositionBoxAnchoringTest {

    private fun buildSeries(
        count: Int,
        startTimeMs: Long = 1_750_000_000_000L, // divisible by 30m (1_800_000) & 1m (60_000)
        intervalMs: Long = 60_000L,
        basePrice: Double = 3700.0
    ): List<Candle> {
        return (0 until count).map { i ->
            val openT = startTimeMs + i * intervalMs
            val wave = kotlin.math.sin(i * 0.15) * 12.0 + (i * 0.05)
            val o = basePrice + wave
            val c = o + if (i % 2 == 0) 2.5 else -1.8
            val h = maxOf(o, c) + 3.2
            val l = minOf(o, c) - 3.0
            Candle(
                openTimeMs = openT,
                closeTimeMs = openT + intervalMs - 1L,
                open = o,
                high = h,
                low = l,
                close = c,
                volume = 120.0,
                isClosed = true
            )
        }
    }

    private fun makeSignal(
        direction: SignalDirection,
        anchorCandle: Candle
    ): TradeSignal {
        val isBuy = direction == SignalDirection.BUY
        val entry = anchorCandle.close
        val sl = if (isBuy) entry - 15.0 else entry + 15.0
        val tp1 = if (isBuy) entry + 20.0 else entry - 20.0
        val tp2 = if (isBuy) entry + 35.0 else entry - 35.0
        val tp3 = if (isBuy) entry + 50.0 else entry - 50.0

        return TradeSignal(
            id = "SIG_ANCHOR_${direction.name}",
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
            riskRewardTp1 = 1.33,
            riskRewardTp2 = 2.33,
            riskRewardTp3 = 3.33,
            analysisTimeframe = Timeframe.M1,
            executionTimeframe = Timeframe.M1,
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
            boxEndTimeMs = anchorCandle.openTimeMs + 24 * 60_000L
        )
    }

    private fun viewportFor(
        candles: List<Candle>,
        visibleBars: Float,
        scrollOffsetBars: Float,
        priceZoom: Float = 1.0f,
        pricePanFactor: Float = 0.0f,
        chartWidth: Float = 900f,
        chartHeight: Float = 600f,
        intervalMs: Long = 60_000L
    ): ChartViewport {
        val endBar = candles.size.toFloat() - scrollOffsetBars
        val startBar = (endBar - visibleBars).coerceAtLeast(0f)
        val (minP, maxP) = ChartCoordinateMapper.computePriceBounds(
            candles = candles,
            startBar = startBar,
            visibleBars = visibleBars,
            priceZoom = priceZoom,
            pricePanFactor = pricePanFactor
        )
        return ChartViewport(
            candles = candles,
            startBar = startBar,
            visibleBars = visibleBars,
            minPrice = minP,
            maxPrice = maxP,
            chartWidth = chartWidth,
            chartHeight = chartHeight,
            intervalMs = intervalMs
        )
    }

    @Test
    fun `TEST 1 and TEST 7 - zoom in keeps BUY and SELL position boxes locked to exact anchor candle and scaled proportionally`() {
        val candles = buildSeries(360)
        val anchorIdx = 327
        for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
            val signal = makeSignal(dir, candles[anchorIdx])

            val vpDefault = viewportFor(candles, visibleBars = 80f, scrollOffsetBars = 0f)
            val geomDefault = ChartCoordinateMapper.computePositionBoxGeometry(vpDefault, signal)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vpDefault, anchorIdx),
                geomDefault.startX,
                0.01f
            )

            // Zoom in (80 bars -> 20 bars)
            val vpZoomIn = viewportFor(candles, visibleBars = 20f, scrollOffsetBars = 18f)
            val geomZoomIn = ChartCoordinateMapper.computePositionBoxGeometry(vpZoomIn, signal)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vpZoomIn, anchorIdx),
                geomZoomIn.startX,
                0.01f
            )
            // Box width MUST scale proportionally (~4x wider when visibleBars shrinks 4x)
            assertTrue(geomZoomIn.boxWidth > geomDefault.boxWidth * 3.5f)
        }
    }

    @Test
    fun `TEST 2 and TEST 7 - zoom out significantly keeps BUY and SELL position boxes locked to exact anchor candle`() {
        val candles = buildSeries(420)
        val anchorIdx = 350
        for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
            val signal = makeSignal(dir, candles[anchorIdx])

            val vpDefault = viewportFor(candles, visibleBars = 80f, scrollOffsetBars = 0f)
            val geomDefault = ChartCoordinateMapper.computePositionBoxGeometry(vpDefault, signal)

            // Zoom out significantly (80 -> 320 bars)
            val vpZoomOut = viewportFor(candles, visibleBars = 320f, scrollOffsetBars = 0f)
            val geomZoomOut = ChartCoordinateMapper.computePositionBoxGeometry(vpZoomOut, signal)

            assertEquals(
                ChartCoordinateMapper.candleCenterX(vpZoomOut, anchorIdx),
                geomZoomOut.startX,
                0.01f
            )
            // Width shrinks proportionally with candle barStep
            assertTrue(geomZoomOut.boxWidth < geomDefault.boxWidth * 0.35f)
        }
    }

    @Test
    fun `TEST 3 and TEST 7 - horizontal chart drag moves position box cleanly with its candle including off-screen edges`() {
        val candles = buildSeries(300)
        val anchorIdx = 250
        for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
            val signal = makeSignal(dir, candles[anchorIdx])

            // Pan left (viewing older history so anchor candle moves toward right / off right edge)
            val vpRightEdge = viewportFor(candles, visibleBars = 60f, scrollOffsetBars = 60f)
            val geomRight = ChartCoordinateMapper.computePositionBoxGeometry(vpRightEdge, signal)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vpRightEdge, anchorIdx),
                geomRight.startX,
                0.01f
            )
            assertTrue("Box must move off-screen right with its candle instead of clamping", geomRight.startX > vpRightEdge.chartWidth)

            // Pan right so anchor candle scrolls past left edge (< 0) while end candle stays visible
            val vpLeftClipped = viewportFor(candles, visibleBars = 60f, scrollOffsetBars = 0f)
            // Shift anchorIdx to 235 (just left of startBar=240)
            val olderSignal = makeSignal(dir, candles[235])
            val geomLeft = ChartCoordinateMapper.computePositionBoxGeometry(vpLeftClipped, olderSignal)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vpLeftClipped, 235),
                geomLeft.startX,
                0.01f
            )
            assertTrue("Anchor startX must go negative instead of snapping to 15% screen width", geomLeft.startX < 0f)
        }
    }

    @Test
    fun `TEST 4 and TEST 7 - vertical price scale and pan keep Entry SL TP1 TP2 TP3 aligned and preserve BUY SELL geometry`() {
        val candles = buildSeries(160)
        val anchorCandle = candles[120]

        val buySignal = makeSignal(SignalDirection.BUY, anchorCandle)
        val sellSignal = makeSignal(SignalDirection.SELL, anchorCandle)

        for (priceZoom in listOf(0.5f, 1.0f, 2.5f)) {
            for (pricePan in listOf(-0.6f, 0.0f, 0.6f)) {
                val vp = viewportFor(candles, 80f, 0f, priceZoom = priceZoom, pricePanFactor = pricePan)

                val buyGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, buySignal)
                assertEquals(buySignal.entryPrice, ChartCoordinateMapper.yToPrice(vp, buyGeom.yEntry), 1e-4)
                assertEquals(buySignal.stopLoss, ChartCoordinateMapper.yToPrice(vp, buyGeom.ySl), 1e-4)
                assertEquals(buySignal.tp1, ChartCoordinateMapper.yToPrice(vp, buyGeom.yTp1), 1e-4)
                assertEquals(buySignal.tp2, ChartCoordinateMapper.yToPrice(vp, buyGeom.yTp2), 1e-4)
                assertEquals(buySignal.tp3, ChartCoordinateMapper.yToPrice(vp, buyGeom.yTp3), 1e-4)
                // BUY: green profit above entry (smaller Y), red risk below entry (larger Y)
                assertTrue(buyGeom.profitTop < buyGeom.profitBottom)
                assertEquals(buyGeom.yEntry, buyGeom.profitBottom, 0.01f)
                assertEquals(buyGeom.yEntry, buyGeom.riskTop, 0.01f)
                assertTrue(buyGeom.riskBottom > buyGeom.riskTop)

                val sellGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, sellSignal)
                assertEquals(sellSignal.entryPrice, ChartCoordinateMapper.yToPrice(vp, sellGeom.yEntry), 1e-4)
                assertEquals(sellSignal.stopLoss, ChartCoordinateMapper.yToPrice(vp, sellGeom.ySl), 1e-4)
                assertEquals(sellSignal.tp1, ChartCoordinateMapper.yToPrice(vp, sellGeom.yTp1), 1e-4)
                assertEquals(sellSignal.tp2, ChartCoordinateMapper.yToPrice(vp, sellGeom.yTp2), 1e-4)
                assertEquals(sellSignal.tp3, ChartCoordinateMapper.yToPrice(vp, sellGeom.yTp3), 1e-4)
                // SELL: red risk above entry (smaller Y), green profit below entry (larger Y)
                assertTrue(sellGeom.riskTop < sellGeom.riskBottom)
                assertEquals(sellGeom.yEntry, sellGeom.riskBottom, 0.01f)
                assertEquals(sellGeom.yEntry, sellGeom.profitTop, 0.01f)
                assertTrue(sellGeom.profitBottom > sellGeom.profitTop)
            }
        }
    }

    @Test
    fun `TEST 5 and TEST 7 - timeframe switch 1M to 30M and back to 1M preserves exact signal anchors on containing bar`() {
        // Align startTimeMs to exact 30-min boundary: 1_750_001_400_000 % 1_800_000 == 0
        val alignedStart = 1_750_001_400_000L
        val m1Candles = buildSeries(300, startTimeMs = alignedStart, intervalMs = 60_000L)
        val m30Candles = CandleUtils.aggregateCandles(m1Candles, Timeframe.M30)
        assertEquals(10, m30Candles.size)

        // Anchor on 1M index 217 (which is 3h37m after start -> inside 30M candle index 7 covering 210..239)
        val anchorM1Idx = 217
        val expectedM30Idx = 7

        for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
            val canonical = makeSignal(dir, m1Candles[anchorM1Idx])

            val vp1mInitial = viewportFor(m1Candles, 80f, 0f, intervalMs = Timeframe.M1.intervalMs)
            val geom1mInitial = ChartCoordinateMapper.computePositionBoxGeometry(vp1mInitial, canonical)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vp1mInitial, anchorM1Idx),
                geom1mInitial.startX,
                0.01f
            )

            // Switch to 30M: anchor must attach strictly to containing 30M candle (index 7), NEVER newest candle (index 9)
            val vp30m = viewportFor(m30Candles, 10f, 0f, intervalMs = Timeframe.M30.intervalMs)
            val geom30m = ChartCoordinateMapper.computePositionBoxGeometry(vp30m, canonical)
            assertEquals(
                ChartCoordinateMapper.candleCenterX(vp30m, expectedM30Idx),
                geom30m.startX,
                0.01f
            )

            // Switch back to 1M: anchor must attach strictly back to 1M candle index 217
            val geom1mBack = ChartCoordinateMapper.computePositionBoxGeometry(vp1mInitial, canonical)
            assertEquals(geom1mInitial.startX, geom1mBack.startX, 0.01f)
            assertEquals("SIG_ANCHOR_${dir.name}", canonical.id)
        }
    }

    @Test
    fun `TEST 6 and TEST 7 - Android container resize keeps BUY and SELL position boxes locked to anchor candle and price`() {
        val candles = buildSeries(200)
        val anchorIdx = 165
        for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
            val signal = makeSignal(dir, candles[anchorIdx])

            val sizes = listOf(
                900f to 1400f,  // mobile portrait
                2000f to 700f,  // mobile landscape
                1600f to 1100f  // foldable / tablet
            )
            for ((w, h) in sizes) {
                val vp = viewportFor(candles, 80f, 0f, chartWidth = w, chartHeight = h)
                val geom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal)
                assertEquals(ChartCoordinateMapper.candleCenterX(vp, anchorIdx), geom.startX, 0.01f)
                assertEquals(signal.entryPrice, ChartCoordinateMapper.yToPrice(vp, geom.yEntry), 1e-4)
                assertEquals(signal.stopLoss, ChartCoordinateMapper.yToPrice(vp, geom.ySl), 1e-4)
                assertEquals(signal.tp3, ChartCoordinateMapper.yToPrice(vp, geom.yTp3), 1e-4)
            }
        }
    }
}
