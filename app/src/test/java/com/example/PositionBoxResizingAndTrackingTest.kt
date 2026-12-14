package com.example

import com.example.data.market.CandleUtils
import com.example.domain.engine.MarketExecutionTick
import com.example.domain.engine.SignalStateManager
import com.example.domain.model.Candle
import com.example.domain.model.EntryExecutionType
import com.example.domain.model.MarketBias
import com.example.domain.model.PositionBoxPresentation
import com.example.domain.model.ScoreBreakdown
import com.example.domain.model.SignalClassification
import com.example.domain.model.SignalDirection
import com.example.domain.model.SignalStatus
import com.example.domain.model.Timeframe
import com.example.domain.model.TradeSignal
import com.example.ui.chart.ChartCoordinateMapper
import com.example.ui.chart.PositionBoxHandle
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PositionBoxResizingAndTrackingTest {

    private fun buildSeries(
        count: Int,
        timeframe: Timeframe = Timeframe.M1,
        startTimeMs: Long = 1_750_001_400_000L, // divisible by 30m, 15m, 5m, 1m
        basePrice: Double = 3703.23
    ): List<Candle> {
        val intervalMs = timeframe.intervalMs
        return (0 until count).map { i ->
            val openT = startTimeMs + i * intervalMs
            val wave = kotlin.math.sin(i * 0.12) * 8.0
            val o = basePrice + wave
            val c = o + if (i % 2 == 0) 1.8 else -1.2
            Candle(
                openTimeMs = openT,
                closeTimeMs = openT + intervalMs - 1L,
                open = o,
                high = maxOf(o, c) + 2.5,
                low = minOf(o, c) - 2.5,
                close = c,
                volume = 125.0,
                isClosed = true
            )
        }
    }

    private fun makeSignal(
        direction: SignalDirection,
        anchorCandle: Candle,
        status: SignalStatus = SignalStatus.ACTIVE,
        executionType: EntryExecutionType = EntryExecutionType.MARKET_ENTRY,
        entryPrice: Double = anchorCandle.close
    ): TradeSignal {
        val isBuy = direction == SignalDirection.BUY
        val sl = if (isBuy) entryPrice - 17.73 else entryPrice + 17.73
        val tp1 = if (isBuy) entryPrice + 23.99 else entryPrice - 23.99
        val tp2 = if (isBuy) entryPrice + 42.0 else entryPrice - 42.0
        val tp3 = if (isBuy) entryPrice + 60.0 else entryPrice - 60.0

        return TradeSignal(
            id = "SIG_${direction.name}_BOX_TRACK",
            setupSignature = "SIG_${direction.name}_SETUP",
            symbol = "XAUUSD",
            direction = direction,
            classification = if (isBuy) SignalClassification.CONFIRMED_BUY else SignalClassification.CONFIRMED_SELL,
            executionType = executionType,
            setupType = "SSL Sweep + MSS",
            entryPrice = entryPrice,
            stopLoss = sl,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            riskRewardTp1 = 1.35,
            riskRewardTp2 = 2.37,
            riskRewardTp3 = 3.38,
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
            status = status,
            createdAtMs = anchorCandle.closeTimeMs,
            anchorTimeMs = anchorCandle.openTimeMs,
            boxEndTimeMs = anchorCandle.openTimeMs + 16 * 60_000L,
            entryActivatedAtMs = if (status == SignalStatus.ACTIVE) anchorCandle.closeTimeMs else null,
            actualEntryPrice = if (status == SignalStatus.ACTIVE) entryPrice else null
        )
    }

    @Test
    fun `TEST 1 - extending BUY position box horizontally increases box width while keeping Entry SL and all TP levels immutable`() {
        val candles = buildSeries(240, Timeframe.M1)
        val signal = makeSignal(SignalDirection.BUY, candles[220], entryPrice = 3703.23)

        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = 80f,
            rightOffsetBars = 24f,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        val initialGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal, presentation = null)
        // Drag right handle forward into future space (+18 bars past current endX)
        val extendedTargetX = initialGeom.endX + vp.barStep * 18f
        val extendedPres = ChartCoordinateMapper.resizePositionBoxHorizontally(
            viewport = vp,
            signal = signal,
            currentPresentation = null,
            handle = PositionBoxHandle.RIGHT,
            targetX = extendedTargetX
        )

        val extendedGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal, extendedPres)
        assertTrue("Extended box width must be significantly longer", extendedGeom.boxWidth > initialGeom.boxWidth + vp.barStep * 15f)
        assertEquals(initialGeom.startX, extendedGeom.startX, 0.01f)

        // All vertical price coordinates & immutable TradeSignal values must remain 100% identical
        assertEquals(initialGeom.yEntry, extendedGeom.yEntry, 0.001f)
        assertEquals(initialGeom.ySl, extendedGeom.ySl, 0.001f)
        assertEquals(initialGeom.yTp1, extendedGeom.yTp1, 0.001f)
        assertEquals(initialGeom.yTp2, extendedGeom.yTp2, 0.001f)
        assertEquals(initialGeom.yTp3, extendedGeom.yTp3, 0.001f)
        assertEquals(3703.23, signal.entryPrice, 0.0001)
    }

    @Test
    fun `TEST 2 - shortening position box backwards decreases only horizontal duration without altering signal prices or left anchor`() {
        val candles = buildSeries(240, Timeframe.M1)
        val signal = makeSignal(SignalDirection.SELL, candles[210])
        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = 80f,
            rightOffsetBars = 24f,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        val defaultGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal)
        // Drag right handle backwards to 6 bars past startX
        val shortenedTargetX = defaultGeom.startX + vp.barStep * 6f
        val shortenedPres = ChartCoordinateMapper.resizePositionBoxHorizontally(
            viewport = vp,
            signal = signal,
            currentPresentation = null,
            handle = PositionBoxHandle.RIGHT,
            targetX = shortenedTargetX
        )
        val shortenedGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal, shortenedPres)

        assertTrue("Shortened box must be narrower than default", shortenedGeom.boxWidth < defaultGeom.boxWidth * 0.5f)
        assertEquals(vp.barStep * 6f, shortenedGeom.boxWidth, 0.5f)
        assertEquals(defaultGeom.startX, shortenedGeom.startX, 0.01f)
        assertEquals(defaultGeom.yEntry, shortenedGeom.yEntry, 0.001f)
        assertEquals(defaultGeom.ySl, shortenedGeom.ySl, 0.001f)
        assertEquals(defaultGeom.yTp3, shortenedGeom.yTp3, 0.001f)

        // Optional left handle drag only moves presentation startTimeMs; signal.anchorTimeMs & entryActivatedAtMs stay untouched
        val origAnchor = signal.anchorTimeMs
        val origActivated = signal.entryActivatedAtMs
        val leftAdjustedPres = ChartCoordinateMapper.resizePositionBoxHorizontally(
            viewport = vp,
            signal = signal,
            currentPresentation = shortenedPres,
            handle = PositionBoxHandle.LEFT,
            targetX = defaultGeom.startX - vp.barStep * 5f
        )
        assertTrue(leftAdjustedPres.startTimeMs < origAnchor)
        assertEquals(origAnchor, signal.anchorTimeMs)
        assertEquals(origActivated, signal.entryActivatedAtMs)
    }

    @Test
    fun `TEST 3 - vertical drag attempts and NONE handles cannot modify Entry SL TP1 TP2 TP3 or R R`() {
        val candles = buildSeries(200, Timeframe.M1)
        val signal = makeSignal(SignalDirection.BUY, candles[180], entryPrice = 3705.0)
        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = 80f,
            rightOffsetBars = 24f,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        val beforeGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal)
        // Trying to resize with NONE handle leaves presentation unchanged
        val unchangedPres = ChartCoordinateMapper.resizePositionBoxHorizontally(
            viewport = vp,
            signal = signal,
            currentPresentation = null,
            handle = PositionBoxHandle.NONE,
            targetX = beforeGeom.startX + 40f
        )
        val afterGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal, unchangedPres)
        assertEquals(beforeGeom.yEntry, afterGeom.yEntry, 0.0001f)
        assertEquals(beforeGeom.ySl, afterGeom.ySl, 0.0001f)
        assertEquals(beforeGeom.yTp1, afterGeom.yTp1, 0.0001f)
        assertEquals(beforeGeom.yTp2, afterGeom.yTp2, 0.0001f)
        assertEquals(beforeGeom.yTp3, afterGeom.yTp3, 0.0001f)
        assertEquals(beforeGeom.profitTop, afterGeom.profitTop, 0.0001f)
        assertEquals(beforeGeom.riskBottom, afterGeom.riskBottom, 0.0001f)
        assertEquals(1.35, signal.riskRewardTp1, 0.0001)
    }

    @Test
    fun `TEST 4 - active trade displays dashed tracking line from original entry anchor to latest market price and hides on CONDITIONAL`() {
        val candles = buildSeries(220, Timeframe.M1)
        val conditionalSignal = makeSignal(
            direction = SignalDirection.BUY,
            anchorCandle = candles[205],
            status = SignalStatus.CONDITIONAL,
            executionType = EntryExecutionType.CONDITIONAL_ENTRY
        )
        val activeBuy = makeSignal(SignalDirection.BUY, candles[205], status = SignalStatus.ACTIVE)

        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = 80f,
            rightOffsetBars = 24f,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        assertNull("CONDITIONAL signal must NOT show active tracking line", ChartCoordinateMapper.computeTrackingLineGeometry(vp, conditionalSignal, liveMarketPrice = 3710.0))

        val livePrice = 3718.50
        val track = ChartCoordinateMapper.computeTrackingLineGeometry(vp, activeBuy, liveMarketPrice = livePrice)
        assertNotNull(track)
        assertTrue(track!!.isLiveTracking)
        assertEquals(ChartCoordinateMapper.candleCenterX(vp, 205), track.startX, 0.01f)
        assertEquals(ChartCoordinateMapper.priceToY(vp, activeBuy.entryPrice), track.startY, 0.01f)
        assertEquals(ChartCoordinateMapper.candleCenterX(vp, candles.lastIndex), track.endX, 0.01f)
        assertEquals(ChartCoordinateMapper.priceToY(vp, livePrice), track.endY, 0.01f)
    }

    @Test
    fun `TEST 5 - live price updates continuously update tracking line endpoint for BUY and SELL without changing entry anchor`() {
        val candles = buildSeries(220, Timeframe.M1)
        val vp = ChartCoordinateMapper.computeViewport(
            candles = candles,
            visibleBars = 80f,
            rightOffsetBars = 24f,
            priceZoom = 1f,
            pricePanFactor = 0f,
            chartWidth = 800f,
            chartHeight = 600f,
            intervalMs = Timeframe.M1.intervalMs
        )

        for (dir in listOf(SignalDirection.BUY, SignalDirection.SELL)) {
            val sig = makeSignal(dir, candles[200], status = SignalStatus.ACTIVE, entryPrice = 3705.0)
            val tick1 = ChartCoordinateMapper.computeTrackingLineGeometry(vp, sig, liveMarketPrice = 3709.0)!!
            val tick2 = ChartCoordinateMapper.computeTrackingLineGeometry(vp, sig, liveMarketPrice = 3698.0)!!

            assertEquals(tick1.startX, tick2.startX, 0.001f)
            assertEquals(tick1.startY, tick2.startY, 0.001f)
            assertEquals(3709.0, tick1.trackedPrice, 0.0001)
            assertEquals(3698.0, tick2.trackedPrice, 0.0001)
            assertTrue("Higher price must map to smaller screen Y", tick1.endY < tick2.endY)
        }
    }

    @Test
    fun `TEST 6 - zoom in zoom out and horizontal scroll keep resized position box and tracking line synchronized to chart coordinates`() {
        val candles = buildSeries(320, Timeframe.M1)
        val anchorIdx = 280
        val signal = makeSignal(SignalDirection.BUY, candles[anchorIdx], status = SignalStatus.ACTIVE)

        val vpBase = ChartCoordinateMapper.computeViewport(candles, 80f, 24f, 1f, 0f, 900f, 600f, Timeframe.M1.intervalMs)
        val customPres = PositionBoxPresentation(
            signalId = signal.id,
            startTimeMs = candles[anchorIdx].openTimeMs,
            endTimeMs = candles[anchorIdx].openTimeMs + 50L * Timeframe.M1.intervalMs,
            isSelected = true
        )

        val testViewports = listOf(
            vpBase,
            ChartCoordinateMapper.computeViewport(candles, 25f, 10f, 1.5f, 0.2f, 900f, 600f, Timeframe.M1.intervalMs),
            ChartCoordinateMapper.computeViewport(candles, 200f, -20f, 0.7f, -0.3f, 900f, 600f, Timeframe.M1.intervalMs),
            ChartCoordinateMapper.computeViewport(candles, 80f, 52f, 1f, 0f, 900f, 600f, Timeframe.M1.intervalMs)
        )

        val livePrice = 3714.25
        for (vp in testViewports) {
            val boxGeom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal, customPres)
            val trackGeom = ChartCoordinateMapper.computeTrackingLineGeometry(vp, signal, livePrice)!!

            assertEquals(ChartCoordinateMapper.candleCenterX(vp, anchorIdx), boxGeom.startX, 0.01f)
            assertEquals(ChartCoordinateMapper.timeToX(vp, customPres.endTimeMs), boxGeom.endX, 0.01f)
            assertEquals(ChartCoordinateMapper.candleCenterX(vp, anchorIdx), trackGeom.startX, 0.01f)
            assertEquals(ChartCoordinateMapper.priceToY(vp, signal.entryPrice), trackGeom.startY, 0.01f)
            assertEquals(ChartCoordinateMapper.candleCenterX(vp, candles.lastIndex), trackGeom.endX, 0.01f)
            assertEquals(ChartCoordinateMapper.priceToY(vp, livePrice), trackGeom.endY, 0.01f)
        }
    }

    @Test
    fun `TEST 7 - switching between 1M 5M 15M and 30M keeps original signal prices and resized timestamps unchanged`() {
        val m1Candles = buildSeries(300, Timeframe.M1)
        val anchorM1 = 240 // aligns cleanly across 1M, 5M, 15M, 30M
        val signal = makeSignal(SignalDirection.BUY, m1Candles[anchorM1], entryPrice = 3703.23)
        val pres = PositionBoxPresentation(
            signalId = signal.id,
            startTimeMs = signal.anchorTimeMs,
            endTimeMs = signal.anchorTimeMs + 45L * 60_000L
        )

        val timeframes = listOf(Timeframe.M1, Timeframe.M5, Timeframe.M15, Timeframe.M30)
        for (tf in timeframes) {
            val tfCandles = if (tf == Timeframe.M1) m1Candles else CandleUtils.aggregateCandles(m1Candles, tf)
            val vp = ChartCoordinateMapper.computeViewport(
                candles = tfCandles,
                visibleBars = 80f,
                rightOffsetBars = 24f,
                priceZoom = 1f,
                pricePanFactor = 0f,
                chartWidth = 900f,
                chartHeight = 600f,
                intervalMs = tf.intervalMs
            )
            val geom = ChartCoordinateMapper.computePositionBoxGeometry(vp, signal, pres)
            val track = ChartCoordinateMapper.computeTrackingLineGeometry(vp, signal, liveMarketPrice = 3716.0)!!

            assertEquals(signal.entryPrice, ChartCoordinateMapper.yToPrice(vp, geom.yEntry), 1e-4)
            assertEquals(signal.stopLoss, ChartCoordinateMapper.yToPrice(vp, geom.ySl), 1e-4)
            assertEquals(signal.tp1, ChartCoordinateMapper.yToPrice(vp, geom.yTp1), 1e-4)
            assertEquals(signal.tp2, ChartCoordinateMapper.yToPrice(vp, geom.yTp2), 1e-4)
            assertEquals(signal.tp3, ChartCoordinateMapper.yToPrice(vp, geom.yTp3), 1e-4)
            assertEquals(signal.entryPrice, track.entryPrice, 1e-6)
        }
    }

    @Test
    fun `TEST 8 - completing trade through TP3 or SL stops live tracking and preserves final verified outcome state`() {
        val candles = buildSeries(220, Timeframe.M1)
        val mgr = SignalStateManager()

        // 8a: Complete via TP3
        val buySignal = makeSignal(SignalDirection.BUY, candles[200], status = SignalStatus.ACTIVE, entryPrice = 3700.0)
        mgr.registerSignal(buySignal)
        val tpTs = candles[210].closeTimeMs
        val tp3Hit = mgr.processTick(
            "XAUUSD",
            MarketExecutionTick(timestampMs = tpTs, price = 3762.0, bid = 3762.0, ask = 3762.4)
        )!!
        assertEquals(SignalStatus.TP3_HIT, tp3Hit.status)

        val vp = ChartCoordinateMapper.computeViewport(candles, 80f, 24f, 1f, 0f, 800f, 600f, Timeframe.M1.intervalMs)
        // Even if live market price changes later to 3690.0, frozen tracking line stays locked at verified TP3 outcome!
        val frozenTpTrack = ChartCoordinateMapper.computeTrackingLineGeometry(vp, tp3Hit, liveMarketPrice = 3690.0)!!
        assertFalse(frozenTpTrack.isLiveTracking)
        assertEquals(tpTs, frozenTpTrack.trackedTimeMs)
        assertEquals(3762.0, frozenTpTrack.trackedPrice, 0.001)

        // 8b: Complete via Stop Loss
        mgr.clearSignal("XAUUSD")
        val sellSignal = makeSignal(SignalDirection.SELL, candles[200], status = SignalStatus.ACTIVE, entryPrice = 3700.0)
        mgr.registerSignal(sellSignal)
        val slTs = candles[208].closeTimeMs
        val slHit = mgr.processTick(
            "XAUUSD",
            MarketExecutionTick(timestampMs = slTs, price = 3720.0, bid = 3719.6, ask = 3720.0)
        )!!
        assertEquals(SignalStatus.STOP_LOSS_HIT, slHit.status)

        val frozenSlTrack = ChartCoordinateMapper.computeTrackingLineGeometry(vp, slHit, liveMarketPrice = 3680.0)!!
        assertFalse(frozenSlTrack.isLiveTracking)
        assertEquals(slTs, frozenSlTrack.trackedTimeMs)
        assertEquals(3720.0, frozenSlTrack.trackedPrice, 0.001)

        // 8c: EXPIRED / INVALIDATED stops tracking completely
        assertNull(ChartCoordinateMapper.computeTrackingLineGeometry(vp, sellSignal.copy(status = SignalStatus.EXPIRED), 3700.0))
        assertNull(ChartCoordinateMapper.computeTrackingLineGeometry(vp, sellSignal.copy(status = SignalStatus.INVALIDATED), 3700.0))
    }
}
