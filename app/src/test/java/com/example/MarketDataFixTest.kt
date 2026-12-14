package com.example

import com.example.data.market.CandleUtils
import com.example.data.market.MarketDataRepository
import com.example.data.market.MarketDataValidator
import com.example.data.market.MetalsSpotAdapter
import com.example.data.market.TickStreamGuard
import com.example.data.market.TickValidationResult
import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.SmcStructureAnalyzer
import com.example.domain.engine.TechnicalIndicators
import com.example.domain.model.Candle
import com.example.domain.model.FeedFreshness
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.Timeframe
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class MarketDataFixTest {

    @Test
    fun `XAUUSD and XAGUSD strictly map to spot instruments and block all futures tickers`() {
        val xau = SupportedMarkets.find("XAUUSD")
        val xag = SupportedMarkets.find("XAGUSD")

        // Verify zero futures tickers remain in SupportedMarkets
        SupportedMarkets.ALL.forEach { market ->
            val yahooTicker = market.yahooSpotTicker.orEmpty()
            assertFalse("Futures ticker found on ${market.symbol}: $yahooTicker", yahooTicker.contains("=F"))
        }

        // Verify valid spot mappings
        assertEquals("XAU/USD", xau.twelveDataSymbol)
        assertEquals("XAU", xau.swissquoteBase)
        assertEquals("USD", xau.swissquoteQuote)
        assertEquals("XAUUSD=X", xau.yahooSpotTicker)

        assertTrue(MarketDataValidator.validateInstrumentMapping(xau, "XAU/USD"))
        assertTrue(MarketDataValidator.validateInstrumentMapping(xau, "XAUUSD=X"))
        assertTrue(MarketDataValidator.validateInstrumentMapping(xag, "XAG/USD"))

        // Verify futures and mismatched crypto proxies are strictly rejected
        assertFalse(MarketDataValidator.validateInstrumentMapping(xau, "GC=F"))
        assertFalse(MarketDataValidator.validateInstrumentMapping(xau, "XAUUSD=F"))
        assertFalse(MarketDataValidator.validateInstrumentMapping(xau, "PAXGUSDT"))
        assertFalse(MarketDataValidator.validateInstrumentMapping(xag, "SI=F"))
        assertTrue(MarketDataValidator.isProhibitedFuturesInstrument("GC=F"))
        assertTrue(MarketDataValidator.isProhibitedFuturesInstrument("COMEX_GOLD_FUTURES"))
    }

    @Test
    fun `TickStreamGuard enforces single source of truth, timestamps, bid-ask integrity, and deduplication`() {
        val xau = SupportedMarkets.find("XAUUSD")
        val guard = TickStreamGuard(
            symbol = xau,
            timeframe = Timeframe.M1,
            expectedProviderId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            expectedInstrumentCode = "XAU/USD"
        )
        val nowMs = 1_750_000_020_000L

        // Valid quote tick
        val r1 = guard.processQuoteTick(
            providerId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            instrumentCode = "XAU/USD",
            rawPrice = 3325.456,
            rawBid = 3325.254,
            rawAsk = 3325.658,
            providerTimestampMs = nowMs,
            currentLastCandle = null,
            nowMs = nowMs + 200L
        )
        assertTrue(r1 is TickValidationResult.Accepted)
        val accepted1 = r1 as TickValidationResult.Accepted
        assertEquals(3325.46, accepted1.normalizedPrice, 1e-6)
        assertEquals(3325.25, accepted1.bid ?: 0.0, 1e-6)
        assertEquals(3325.66, accepted1.ask ?: 0.0, 1e-6)

        // Mismatched provider (attempted silent fallback to Yahoo or futures) -> REJECTED
        val rWrongProvider = guard.processQuoteTick(
            providerId = MetalsSpotAdapter.PROVIDER_YAHOO_SPOT_CROSS,
            instrumentCode = "GC=F",
            rawPrice = 3350.0,
            rawBid = null,
            rawAsk = null,
            providerTimestampMs = nowMs + 1_000L,
            currentLastCandle = accepted1.candle,
            nowMs = nowMs + 1_200L
        )
        assertTrue(rWrongProvider is TickValidationResult.Rejected)

        // Out-of-order tick -> REJECTED
        val rOutOfOrder = guard.processQuoteTick(
            providerId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            instrumentCode = "XAU/USD",
            rawPrice = 3326.00,
            rawBid = 3325.80,
            rawAsk = 3326.20,
            providerTimestampMs = nowMs - 500L,
            currentLastCandle = accepted1.candle,
            nowMs = nowMs + 1_200L
        )
        assertTrue(rOutOfOrder is TickValidationResult.Rejected)

        // Duplicate tick (same timestamp + same price/bid/ask) -> REJECTED
        val rDup = guard.processQuoteTick(
            providerId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            instrumentCode = "XAU/USD",
            rawPrice = 3325.456,
            rawBid = 3325.254,
            rawAsk = 3325.658,
            providerTimestampMs = nowMs,
            currentLastCandle = accepted1.candle,
            nowMs = nowMs + 1_200L
        )
        assertTrue(rDup is TickValidationResult.Rejected)

        // Crossed bid/ask (ask < bid) -> REJECTED
        val rCrossed = guard.processQuoteTick(
            providerId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            instrumentCode = "XAU/USD",
            rawPrice = 3325.50,
            rawBid = 3326.00,
            rawAsk = 3325.00,
            providerTimestampMs = nowMs + 2_000L,
            currentLastCandle = accepted1.candle,
            nowMs = nowMs + 2_200L
        )
        assertTrue(rCrossed is TickValidationResult.Rejected)

        // Future-skewed timestamp (> 60s ahead) -> REJECTED
        val rFuture = guard.processQuoteTick(
            providerId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            instrumentCode = "XAU/USD",
            rawPrice = 3326.00,
            rawBid = 3325.80,
            rawAsk = 3326.20,
            providerTimestampMs = nowMs + 120_000L,
            currentLastCandle = accepted1.candle,
            nowMs = nowMs + 2_200L
        )
        assertTrue(rFuture is TickValidationResult.Rejected)
    }

    @Test
    fun `live quote ticks aggregate into UTC OHLC candles and sync across indicators and signal engine`() {
        val xau = SupportedMarkets.find("XAUUSD")
        val guard = TickStreamGuard(
            symbol = xau,
            timeframe = Timeframe.M1,
            expectedProviderId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            expectedInstrumentCode = "XAU/USD"
        )
        // Exact 1m UTC boundary: 1_750_000_020_000 % 60_000 == 0
        val bucket0 = 1_750_000_020_000L

        // Seed 16 prior closed 1m spot candles on the same source so EMA(9) and RSI(14) are active
        var candles = (16 downTo 1).map { offset ->
            val openT = bucket0 - offset * 60_000L
            val p = 3315.0 + (16 - offset) * 0.3
            Candle(openT, openT + 59_999L, p, p + 1.2, p - 0.8, p + 0.4, 0.0, isClosed = true)
        }

        // Tick 1 at +5s -> Open=3320.00
        val t1 = guard.processQuoteTick(MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO, "XAU/USD", 3320.00, 3319.80, 3320.20, bucket0 + 5_000L, candles.lastOrNull(), bucket0 + 5_100L) as TickValidationResult.Accepted
        candles = CandleUtils.upsertSingleCandle(candles, t1.candle)

        // Tick 2 at +20s -> High=3323.50
        val t2 = guard.processQuoteTick(MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO, "XAU/USD", 3323.50, 3323.30, 3323.70, bucket0 + 20_000L, candles.lastOrNull(), bucket0 + 20_100L) as TickValidationResult.Accepted
        candles = CandleUtils.upsertSingleCandle(candles, t2.candle)

        // Tick 3 at +40s -> Low=3318.20, Close=3318.20
        val t3 = guard.processQuoteTick(MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO, "XAU/USD", 3318.20, 3318.00, 3318.40, bucket0 + 40_000L, candles.lastOrNull(), bucket0 + 40_100L) as TickValidationResult.Accepted
        candles = CandleUtils.upsertSingleCandle(candles, t3.candle)

        assertEquals(17, candles.size)
        val liveBucket0 = candles.last()
        assertEquals(bucket0, liveBucket0.openTimeMs)
        assertEquals(3320.00, liveBucket0.open, 1e-6)
        assertEquals(3323.50, liveBucket0.high, 1e-6)
        assertEquals(3318.20, liveBucket0.low, 1e-6)
        assertEquals(3318.20, liveBucket0.close, 1e-6)
        assertFalse(liveBucket0.isClosed)

        // Tick 4 in next UTC minute (+65s) closes bucket0 and starts bucket1
        val t4 = guard.processQuoteTick(MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO, "XAU/USD", 3319.10, 3318.90, 3319.30, bucket0 + 65_000L, candles.lastOrNull(), bucket0 + 65_100L) as TickValidationResult.Accepted
        candles = CandleUtils.upsertSingleCandle(candles, t4.candle)

        assertEquals(18, candles.size)
        assertTrue(candles[16].isClosed)
        assertEquals(bucket0 + 60_000L, candles[17].openTimeMs)
        assertEquals(3319.10, candles[17].close, 1e-6)

        // Verify EMA/RSI & SMC structure read directly from the exact same closed spot candles
        val closedCandles = candles.filter { it.isClosed }
        val ema9 = TechnicalIndicators.calculateEmaSeries(closedCandles, 9)
        val rsi14 = TechnicalIndicators.calculateRsiSeries(closedCandles, 14)
        val smc = SmcStructureAnalyzer.analyzeTimeframe(Timeframe.M1, candles)
        val engineRes = MultiTimeframeSignalEngine().evaluate("XAUUSD", candles, candles, candles, candles)

        assertEquals(closedCandles.last(), smc.lastClosedCandle)
        assertEquals(ema9.last() ?: Double.NaN, smc.technicals.ema9 ?: Double.NaN, 1e-6)
        assertEquals(rsi14.last() ?: Double.NaN, smc.technicals.rsi14 ?: Double.NaN, 1e-6)
        assertEquals(null, engineRes.activeSignal)
    }

    @Test
    fun `freshness watchdog marks stale feeds accurately and never labels polling or disconnected as real-time`() {
        val repo = MarketDataRepository()
        val now = 1_750_000_000_000L

        val freshPolling = MarketFeedMeta(
            providerId = MetalsSpotAdapter.PROVIDER_SWISSQUOTE_BBO,
            instrumentCode = "XAU/USD",
            sourceName = "Swissquote Spot BBO (XAU/USD)",
            freshness = FeedFreshness.POLLING,
            isWebSocketConnected = false,
            lastUpdatedMs = now - 5_000L
        )
        assertEquals(FeedFreshness.POLLING, repo.evaluateFreshness(freshPolling, Timeframe.M1, now).freshness)

        // Stale polling (> 2 * 1m = 120s) -> STALE
        val stalePolling = freshPolling.copy(lastUpdatedMs = now - 130_000L)
        assertEquals(FeedFreshness.STALE, repo.evaluateFreshness(stalePolling, Timeframe.M1, now).freshness)

        // Stale WebSocket (> 30s without heartbeat/message) -> STALE and disconnected
        val staleWs = freshPolling.copy(
            freshness = FeedFreshness.REALTIME,
            isWebSocketConnected = true,
            lastUpdatedMs = now - 35_000L
        )
        val evalWs = repo.evaluateFreshness(staleWs, Timeframe.M1, now)
        assertEquals(FeedFreshness.STALE, evalWs.freshness)
        assertFalse(evalWs.isWebSocketConnected)

        // DISCONNECTED remains DISCONNECTED
        val disconnected = freshPolling.copy(freshness = FeedFreshness.DISCONNECTED)
        assertEquals(FeedFreshness.DISCONNECTED, repo.evaluateFreshness(disconnected, Timeframe.M1, now).freshness)

        repo.shutdown()
    }

    @Test
    fun `parseIsoUtcMillis parses UTC timestamps with and without fractional seconds`() {
        val t1 = MarketDataValidator.parseIsoUtcMillis("2026-08-18T11:59:53Z")
        val t2 = MarketDataValidator.parseIsoUtcMillis("2026-08-18T11:59:53.456789Z")
        val t3 = MarketDataValidator.parseIsoUtcMillis("2026-08-18T11:59:53+00:00")
        val bad = MarketDataValidator.parseIsoUtcMillis("not-a-timestamp")

        assertTrue(t1 != null && t1 > 1_700_000_000_000L)
        assertEquals((t1 ?: 0L) + 456L, t2)
        assertEquals(t1, t3)
        assertEquals(null, bad)
    }

    @Test
    fun `validateHistoricalCandles accepts 500 bars, deduplicates, rejects invalid OHLC, and blocks 1-candle datasets`() {
        val xau = SupportedMarkets.find("XAUUSD")
        val baseOpen = 1_750_000_020_000L

        // 1-candle-only response MUST be rejected when requireMultiCandleHistory = true
        val singleCandle = listOf(
            Candle(baseOpen, baseOpen + 59_999L, 3320.0, 3321.0, 3319.5, 3320.5, 0.0, false)
        )
        val singleOutcome = MarketDataValidator.validateHistoricalCandles(
            symbol = xau,
            timeframe = Timeframe.M1,
            providerId = MetalsSpotAdapter.PROVIDER_BIQUOTE_SPOT,
            sourceName = "Biquote Spot (XAUUSD)",
            instrumentCode = "XAU/USD",
            rawCandles = singleCandle,
            updateMode = "POLLING",
            requireMultiCandleHistory = true
        )
        assertFalse(singleOutcome.isSuccess)
        assertTrue(singleOutcome.candles.isEmpty())
        assertEquals(1, singleOutcome.diagnostics.validCount)
        assertTrue(singleOutcome.diagnosticErrorOrEmpty().contains("only 1 candle"))

        // Empty response MUST be rejected
        val emptyOutcome = MarketDataValidator.validateHistoricalCandles(
            symbol = xau,
            timeframe = Timeframe.M1,
            providerId = MetalsSpotAdapter.PROVIDER_BIQUOTE_SPOT,
            sourceName = "Biquote Spot (XAUUSD)",
            instrumentCode = "XAU/USD",
            rawCandles = emptyList(),
            updateMode = "POLLING"
        )
        assertFalse(emptyOutcome.isSuccess)

        // 500 valid historical candles reversed + 2 duplicates + 2 invalid OHLC (high < low, zero price)
        val valid500 = (0 until 500).map { i ->
            val t = baseOpen + i * 60_000L
            val o = 3300.0 + i * 0.05
            Candle(t, t + 59_999L, o, o + 1.2, o - 0.9, o + 0.3, 10.0, isClosed = i < 499)
        }
        val noisyBatch = valid500.reversed() +
            listOf(
                valid500[10], // duplicate timestamp
                valid500[20], // duplicate timestamp
                Candle(baseOpen - 60_000L, baseOpen - 1L, 3300.0, 3295.0, 3305.0, 3300.0, 0.0, true), // high < low
                Candle(baseOpen - 120_000L, baseOpen - 60_001L, 0.0, 1.0, 0.0, 1.0, 0.0, true) // non-positive
            )

        val validOutcome = MarketDataValidator.validateHistoricalCandles(
            symbol = xau,
            timeframe = Timeframe.M1,
            providerId = MetalsSpotAdapter.PROVIDER_BIQUOTE_SPOT,
            sourceName = "Biquote Spot (XAUUSD)",
            instrumentCode = "XAU/USD",
            rawCandles = noisyBatch,
            updateMode = "POLLING",
            maxCount = 1000
        )
        assertTrue(validOutcome.isSuccess)
        assertEquals(500, validOutcome.candles.size)
        assertEquals(504, validOutcome.diagnostics.rawCount)
        assertEquals(500, validOutcome.diagnostics.validCount)
        assertEquals(2, validOutcome.diagnostics.rejectedInvalidOhlc)
        assertEquals(2, validOutcome.diagnostics.removedDuplicates)
        assertEquals(baseOpen, validOutcome.candles.first().openTimeMs)
        assertEquals(baseOpen + 499 * 60_000L, validOutcome.candles.last().openTimeMs)
        // Strictly ascending timestamps
        for (i in 1 until validOutcome.candles.size) {
            assertTrue(validOutcome.candles[i].openTimeMs > validOutcome.candles[i - 1].openTimeMs)
        }
    }

    @Test
    fun `aggregateCandles and upsertSingleCandle preserve 300+ historical candles across timeframes and live ticks`() {
        val baseOpen = 1_750_000_080_000L // exact 3m/15m aligned or regular 1m sequence
        val alignedBase = (baseOpen / Timeframe.M15.intervalMs) * Timeframe.M15.intervalMs
        val m1History = (0 until 450).map { i ->
            val t = alignedBase + i * 60_000L
            val o = 3310.0 + i * 0.1
            Candle(t, t + 59_999L, o, o + 1.5, o - 0.5, o + 0.4, 5.0, isClosed = true)
        }

        val m3 = CandleUtils.aggregateCandles(m1History, Timeframe.M3)
        val m15 = CandleUtils.aggregateCandles(m1History, Timeframe.M15)
        assertEquals(150, m3.size)
        assertEquals(30, m15.size)
        assertEquals(m1History[0].open, m3[0].open, 1e-6)
        assertEquals(maxOf(m1History[0].high, m1History[1].high, m1History[2].high), m3[0].high, 1e-6)
        assertEquals(minOf(m1History[0].low, m1History[1].low, m1History[2].low), m3[0].low, 1e-6)
        assertEquals(m1History[2].close, m3[0].close, 1e-6)

        // Updating active candle in 450-bar history MUST NOT discard history
        val activeTickSameBar = m1History.last().copy(
            high = m1History.last().high + 2.0,
            close = m1History.last().close + 1.2,
            isClosed = false
        )
        val afterUpdate = CandleUtils.upsertSingleCandle(m1History, activeTickSameBar, maxCount = 1000)
        assertEquals(450, afterUpdate.size)
        assertEquals(m1History.first().openTimeMs, afterUpdate.first().openTimeMs)
        assertEquals(activeTickSameBar.high, afterUpdate.last().high, 1e-6)

        // Opening next UTC minute appends 451st candle and preserves all 450 historical candles
        val nextOpen = m1History.last().openTimeMs + 60_000L
        val nextBar = Candle(nextOpen, nextOpen + 59_999L, 3360.0, 3360.5, 3359.8, 3360.2, 0.0, isClosed = false)
        val afterAppend = CandleUtils.upsertSingleCandle(afterUpdate, nextBar, maxCount = 1000)
        assertEquals(451, afterAppend.size)
        assertEquals(m1History.first().openTimeMs, afterAppend.first().openTimeMs)
        assertEquals(nextOpen, afterAppend.last().openTimeMs)
    }

    private fun MarketDataValidator.HistoricalValidationOutcome.diagnosticErrorOrEmpty(): String =
        diagnostics.diagnosticError.orEmpty()
}
