package com.example.data.market

import com.example.domain.model.Candle
import com.example.domain.model.FeedFreshness
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.Timeframe
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/**
 * Public Spot OHLC & Live Quote client for Biquote (https://biquote.io).
 * Returns 300-1000 genuine historical OHLC bars and live Bid/Ask/Mid ticks
 * for Spot Metals (XAUUSD, XAGUSD) and Forex without API keys or futures proxies.
 */
internal object BiquoteSpotClient {

    data class LiveQuote(
        val bid: Double?,
        val ask: Double?,
        val midPrice: Double,
        val high24h: Double?,
        val low24h: Double?,
        val dayDiffPercent: Double?,
        val providerTimestampMs: Long
    )

    fun fetchHistoricalOhlc(
        httpClient: OkHttpClient,
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int,
        providerId: String
    ): HistoricalFetchResult {
        if (!MarketDataValidator.validateInstrumentMapping(symbol, symbol.symbol)) {
            throw IOException("Invalid spot symbol mapping for Biquote: ${symbol.symbol}")
        }

        val fetchLimit = if (timeframe == Timeframe.M3) {
            (limit * 3).coerceIn(300, 1000)
        } else {
            limit.coerceIn(300, 1000)
        }
        val reqInterval = timeframe.biquoteInterval
        val url = "https://biquote.io/api/${symbol.symbol}/ohlc?interval=$reqInterval&limit=$fetchLimit"
        val body = executeGet(httpClient, url)
        val root = JSONObject(body)

        val returnedSym = root.optString("symbol", symbol.symbol)
        if (!MarketDataValidator.validateInstrumentMapping(symbol, returnedSym)) {
            throw IOException("Biquote symbol mismatch: expected ${symbol.symbol}, got $returnedSym")
        }

        val bars = root.optJSONArray("bars") ?: JSONArray()
        val now = System.currentTimeMillis()
        val baseIntervalMs = if (timeframe == Timeframe.M3) Timeframe.M1.intervalMs else timeframe.intervalMs
        val dec = symbol.priceDecimals
        val rawCandles = ArrayList<Candle>(bars.length())

        for (i in 0 until bars.length()) {
            val row = bars.getJSONObject(i)
            val openTime = MarketDataValidator.parseIsoUtcMillis(row.optString("openTime")) ?: continue
            val closeTime = openTime + baseIntervalMs - 1L
            val open = row.optDouble("open", Double.NaN)
            val high = row.optDouble("high", Double.NaN)
            val low = row.optDouble("low", Double.NaN)
            val close = row.optDouble("close", Double.NaN)
            if (!open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite()) continue
            val vol = row.optDouble("tickVolume", row.optDouble("volume", 0.0)).let { if (it.isFinite() && it >= 0.0) it else 0.0 }
            val isOpenFlag = if (row.has("isOpen")) row.optBoolean("isOpen", false) else (closeTime >= now)
            rawCandles.add(
                Candle(
                    openTimeMs = openTime,
                    closeTimeMs = closeTime,
                    open = MarketDataValidator.roundToPrecision(open, dec),
                    high = MarketDataValidator.roundToPrecision(high, dec),
                    low = MarketDataValidator.roundToPrecision(low, dec),
                    close = MarketDataValidator.roundToPrecision(close, dec),
                    volume = vol,
                    isClosed = !isOpenFlag && closeTime < now
                )
            )
        }

        val candidateCandles = if (timeframe == Timeframe.M3) {
            CandleUtils.aggregateCandles(rawCandles, Timeframe.M3)
        } else {
            rawCandles
        }

        val sourceName = "Biquote Spot (${symbol.symbol})"
        val validation = MarketDataValidator.validateHistoricalCandles(
            symbol = symbol,
            timeframe = timeframe,
            providerId = providerId,
            sourceName = sourceName,
            instrumentCode = symbol.symbol,
            rawCandles = candidateCandles,
            updateMode = FeedFreshness.POLLING.label,
            maxCount = limit.coerceIn(300, 1000),
            requireMultiCandleHistory = true
        )
        if (!validation.isSuccess) {
            throw IOException(validation.errorMessage ?: "Biquote historical validation failed")
        }

        val finalCandles = validation.candles
        val quote = runCatching { fetchLiveQuote(httpClient, symbol) }.getOrNull()

        val last = finalCandles.last()
        val first = finalCandles.first()
        val latestPrice = quote?.midPrice ?: last.close
        val pct = quote?.dayDiffPercent ?: run {
            val ref = first.open
            if (ref > 0.0) ((latestPrice - ref) / ref) * 100.0 else 0.0
        }
        val chg = if (pct.isFinite() && latestPrice > 0.0) {
            val base = latestPrice / (1.0 + pct / 100.0)
            latestPrice - base
        } else {
            latestPrice - first.open
        }
        val providerTs = quote?.providerTimestampMs ?: last.closeTimeMs
        val ticker = MarketTicker(
            symbol = symbol.symbol,
            lastPrice = latestPrice,
            priceChange = chg,
            priceChangePercent = pct,
            high24h = quote?.high24h ?: finalCandles.maxOf { it.high },
            low24h = quote?.low24h ?: finalCandles.minOf { it.low },
            bid = quote?.bid,
            ask = quote?.ask,
            quoteTimestampMs = providerTs
        )

        return HistoricalFetchResult(
            candles = finalCandles,
            ticker = ticker,
            meta = MarketFeedMeta(
                providerId = providerId,
                instrumentCode = symbol.symbol,
                sourceName = sourceName,
                freshness = FeedFreshness.POLLING,
                isWebSocketConnected = false,
                lastUpdatedMs = now,
                providerTimestampMs = providerTs,
                statusNote = "${finalCandles.size} historical spot bars loaded from Biquote (${timeframe.code}). Live Bid/Ask updates via POLL."
            ),
            diagnostics = validation.diagnostics
        )
    }

    fun fetchLiveQuote(httpClient: OkHttpClient, symbol: MarketSymbol): LiveQuote {
        val url = "https://biquote.io/api/${symbol.symbol}"
        val json = JSONObject(executeGet(httpClient, url))
        val returnedSym = json.optString("symbol", symbol.symbol)
        if (!MarketDataValidator.validateInstrumentMapping(symbol, returnedSym)) {
            throw IOException("Biquote live quote symbol mismatch: $returnedSym")
        }

        val dec = symbol.priceDecimals
        val bid = json.optDouble("bid", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
            ?.let { MarketDataValidator.roundToPrecision(it, dec) }
        val ask = json.optDouble("ask", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
            ?.let { MarketDataValidator.roundToPrecision(it, dec) }
        val rawMid = json.optDouble("mid", Double.NaN).takeIf { it.isFinite() && it > 0.0 }
            ?: if (bid != null && ask != null) (bid + ask) / 2.0 else throw IOException("Missing mid/bid/ask in Biquote tick")
        val mid = MarketDataValidator.roundToPrecision(rawMid, dec)
        if (!MarketDataValidator.validateBidAsk(bid, ask)) {
            throw IOException("Invalid bid/ask from Biquote ($bid / $ask)")
        }

        val parsedTs = MarketDataValidator.parseIsoUtcMillis(json.optString("timestamp"))
        val now = System.currentTimeMillis()
        val effectiveTs = if (parsedTs != null && MarketDataValidator.validateProviderTimestamp(parsedTs, now)) parsedTs else now

        return LiveQuote(
            bid = bid,
            ask = ask,
            midPrice = mid,
            high24h = json.optDouble("high", Double.NaN).takeIf { it.isFinite() && it > 0.0 }?.let { MarketDataValidator.roundToPrecision(it, dec) },
            low24h = json.optDouble("low", Double.NaN).takeIf { it.isFinite() && it > 0.0 }?.let { MarketDataValidator.roundToPrecision(it, dec) },
            dayDiffPercent = json.optDouble("dayDiffPercent", Double.NaN).takeIf { it.isFinite() },
            providerTimestampMs = effectiveTs
        )
    }

    private fun executeGet(httpClient: OkHttpClient, url: String): String {
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty Biquote response body")
        }
    }
}
