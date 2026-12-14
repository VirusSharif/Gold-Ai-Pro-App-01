package com.example.data.market

import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.FeedFreshness
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.Timeframe
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone

/**
 * Dedicated Spot Metals Data Adapter for XAUUSD (Gold Spot) and XAGUSD (Silver Spot).
 *
 * STRICT DATA INTEGRITY RULES:
 * - NEVER uses COMEX Futures (GC=F, SI=F) or crypto proxies (PAXG, XAUT).
 * - NEVER treats a 1-candle quote snapshot as a historical OHLC chart.
 * - Enforces Single Source of Truth: historical candles and live updates come from the same locked provider.
 * - Priority:
 *   1. Twelve Data Spot (XAU/USD, XAG/USD) when optional free Twelve Data API key is configured.
 *   2. Biquote Public Spot OHLC + Bid/Ask (XAUUSD, XAGUSD) — 300-1000 real historical bars with zero key.
 *   3. Yahoo Finance Spot Cross (XAUUSD=X / XAGUSD=X ONLY) if Biquote is unreachable — strictly validated & labeled.
 */
class MetalsSpotAdapter(
    private val httpClient: OkHttpClient
) : MarketDataAdapter {

    companion object {
        const val PROVIDER_TWELVE_DATA = "TWELVE_DATA_SPOT"
        const val PROVIDER_BIQUOTE_SPOT = "BIQUOTE_SPOT"
        const val PROVIDER_SWISSQUOTE_BBO = "SWISSQUOTE_SPOT_BBO"
        const val PROVIDER_YAHOO_SPOT_CROSS = "YAHOO_SPOT_CROSS"
    }

    override fun supports(symbol: MarketSymbol): Boolean = symbol.assetClass == AssetClass.METALS

    override suspend fun fetchHistorical(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int,
        optionalApiKey: String?,
        lockedProviderId: String?
    ): Result<HistoricalFetchResult> = withContext(Dispatchers.IO) {
        val cleanKey = optionalApiKey?.trim().orEmpty()
        val errors = mutableListOf<String>()

        // 1. Twelve Data Spot (full historical OHLC + live polling/WS on same provider)
        if ((lockedProviderId == null || lockedProviderId == PROVIDER_TWELVE_DATA) &&
            cleanKey.isNotEmpty() && symbol.twelveDataSymbol != null
        ) {
            try {
                val res = TwelveDataSpotClient.fetchTimeSeries(httpClient, symbol, timeframe, limit, cleanKey, PROVIDER_TWELVE_DATA)
                if (res.candles.size > 1) {
                    return@withContext Result.success(res)
                }
                errors.add("Twelve Data returned ${res.candles.size} candle(s)")
            } catch (e: Exception) {
                errors.add("Twelve Data (${symbol.twelveDataSymbol}): ${e.message}")
            }
        }

        // 2. Biquote Public Spot OHLC + BBO (300-1000 historical spot bars + live Bid/Ask on SAME provider)
        if (lockedProviderId == null || lockedProviderId == PROVIDER_BIQUOTE_SPOT) {
            try {
                val res = BiquoteSpotClient.fetchHistoricalOhlc(httpClient, symbol, timeframe, limit, PROVIDER_BIQUOTE_SPOT)
                if (res.candles.size > 1) {
                    return@withContext Result.success(res)
                }
                errors.add("Biquote returned ${res.candles.size} candle(s)")
            } catch (e: Exception) {
                errors.add("Biquote (${symbol.symbol}): ${e.message}")
            }
        }

        // 3. Yahoo Spot Cross ONLY (strictly XAUUSD=X / XAGUSD=X — NEVER GC=F or SI=F!)
        if ((lockedProviderId == null || lockedProviderId == PROVIDER_YAHOO_SPOT_CROSS) &&
            symbol.yahooSpotTicker != null
        ) {
            if (!MarketDataValidator.validateInstrumentMapping(symbol, symbol.yahooSpotTicker)) {
                errors.add("Blocked invalid/futures ticker ${symbol.yahooSpotTicker}")
            } else {
                try {
                    val res = YahooSpotCrossClient.fetchSpotChart(
                        httpClient = httpClient,
                        symbol = symbol,
                        spotTicker = symbol.yahooSpotTicker,
                        providerId = PROVIDER_YAHOO_SPOT_CROSS,
                        timeframe = timeframe,
                        limit = limit
                    )
                    if (res.candles.size > 1) {
                        return@withContext Result.success(res)
                    }
                    errors.add("Yahoo Spot returned ${res.candles.size} candle(s)")
                } catch (e: Exception) {
                    errors.add("Yahoo Spot (${symbol.yahooSpotTicker}): ${e.message}")
                }
            }
        }

        Result.failure(
            IOException("Historical OHLC dataset unavailable for ${symbol.symbol} (${timeframe.code}): ${errors.joinToString(" | ")}. Single-candle snapshots and futures proxies are blocked.")
        )
    }

    override fun streamLiveUpdates(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        lockedProviderId: String,
        lockedInstrumentCode: String,
        optionalApiKey: String?
    ): Flow<LiveFeedEvent> = callbackFlow {
        val cleanKey = optionalApiKey?.trim().orEmpty()
        var closedByCollector = false
        var currentWs: WebSocket? = null

        val job = launch(Dispatchers.IO) {
            when (lockedProviderId) {
                PROVIDER_TWELVE_DATA -> {
                    val tdSym = symbol.twelveDataSymbol ?: return@launch
                    if (cleanKey.isEmpty()) return@launch
                    var wsUnsupported = false
                    var backoffMs = 2_000L

                    // Launch WebSocket attempt; if unsupported on free tier, switch gracefully to Twelve Data REST quote polling on SAME provider
                    while (isActive && !closedByCollector && !wsUnsupported) {
                        val latch = CompletableDeferred<Boolean>()
                        val wsUrl = "wss://ws.twelvedata.com/v1/quotes/price?apikey=$cleanKey"
                        val req = Request.Builder().url(wsUrl).build()
                        var runningOpen = 0.0
                        var runningHigh = 0.0
                        var runningLow = Double.MAX_VALUE
                        var currentBucket = -1L

                        currentWs = httpClient.newWebSocket(req, object : WebSocketListener() {
                            override fun onOpen(webSocket: WebSocket, response: Response) {
                                backoffMs = 2_000L
                                val sub = JSONObject().apply {
                                    put("action", "subscribe")
                                    put("params", JSONObject().apply { put("symbols", tdSym) })
                                }
                                webSocket.send(sub.toString())
                            }

                            override fun onMessage(webSocket: WebSocket, text: String) {
                                try {
                                    val json = JSONObject(text)
                                    val event = json.optString("event")
                                    if (event == "subscribe-status" && json.optString("status") == "error") {
                                        wsUnsupported = true
                                        if (!latch.isCompleted) latch.complete(false)
                                        return
                                    }
                                    if (event != "price") return
                                    val msgSym = json.optString("symbol", tdSym)
                                    if (!MarketDataValidator.validateInstrumentMapping(symbol, msgSym)) return
                                    val price = json.optDouble("price", Double.NaN)
                                    val tsMs = json.optLong("timestamp", System.currentTimeMillis() / 1000L) * 1000L
                                    if (!price.isFinite() || price <= 0.0) return

                                    val bucket = (tsMs / timeframe.intervalMs) * timeframe.intervalMs
                                    if (bucket != currentBucket) {
                                        currentBucket = bucket
                                        runningOpen = price
                                        runningHigh = price
                                        runningLow = price
                                    } else {
                                        runningHigh = maxOf(runningHigh, price)
                                        runningLow = minOf(runningLow, price)
                                    }
                                    val candle = Candle(
                                        openTimeMs = bucket,
                                        closeTimeMs = bucket + timeframe.intervalMs - 1L,
                                        open = runningOpen,
                                        high = runningHigh,
                                        low = runningLow,
                                        close = price,
                                        volume = 0.0,
                                        isClosed = false
                                    )
                                    trySend(
                                        LiveFeedEvent.CandleOrTick(
                                            providerId = PROVIDER_TWELVE_DATA,
                                            instrumentCode = tdSym,
                                            candle = candle,
                                            sourceName = "Twelve Data WS ($tdSym)",
                                            freshness = FeedFreshness.REALTIME,
                                            isWebSocket = true,
                                            providerTimestampMs = tsMs,
                                            receivedAtMs = System.currentTimeMillis()
                                        )
                                    )
                                } catch (_: Exception) { }
                            }

                            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                                webSocket.close(1000, null)
                                if (!latch.isCompleted) latch.complete(false)
                            }

                            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                                if (response?.code == 401 || response?.code == 403) wsUnsupported = true
                                trySend(LiveFeedEvent.ConnectionLost(PROVIDER_TWELVE_DATA, t.message ?: "Twelve Data WS disconnected", System.currentTimeMillis()))
                                if (!latch.isCompleted) latch.complete(false)
                            }
                        })
                        latch.await()
                        currentWs?.cancel()
                        currentWs = null
                        if (!isActive || closedByCollector || wsUnsupported) break
                        delay(backoffMs)
                        backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
                    }

                    // Fallback to Twelve Data REST polling (same provider!) when WS is unavailable on free key
                    while (isActive && !closedByCollector) {
                        try {
                            val res = TwelveDataSpotClient.fetchLatestQuote(httpClient, symbol, timeframe, cleanKey)
                            trySend(
                                LiveFeedEvent.CandleOrTick(
                                    providerId = PROVIDER_TWELVE_DATA,
                                    instrumentCode = tdSym,
                                    candle = res.candle,
                                    sourceName = "Twelve Data Spot REST ($tdSym)",
                                    freshness = FeedFreshness.POLLING,
                                    isWebSocket = false,
                                    providerTimestampMs = res.providerTimestampMs,
                                    receivedAtMs = System.currentTimeMillis(),
                                    bid = res.bid,
                                    ask = res.ask
                                )
                            )
                        } catch (e: Exception) {
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_TWELVE_DATA, e.message ?: "Twelve Data REST error", System.currentTimeMillis()))
                        }
                        delay(10_000L)
                    }
                }

                PROVIDER_BIQUOTE_SPOT -> {
                    while (isActive && !closedByCollector) {
                        try {
                            val q = BiquoteSpotClient.fetchLiveQuote(httpClient, symbol)
                            val bucket = (q.providerTimestampMs / timeframe.intervalMs) * timeframe.intervalMs
                            val candle = Candle(
                                openTimeMs = bucket,
                                closeTimeMs = bucket + timeframe.intervalMs - 1L,
                                open = q.midPrice,
                                high = q.midPrice,
                                low = q.midPrice,
                                close = q.midPrice,
                                volume = 0.0,
                                isClosed = false
                            )
                            trySend(
                                LiveFeedEvent.CandleOrTick(
                                    providerId = PROVIDER_BIQUOTE_SPOT,
                                    instrumentCode = symbol.symbol,
                                    candle = candle,
                                    sourceName = "Biquote Spot (${symbol.symbol})",
                                    freshness = FeedFreshness.POLLING,
                                    isWebSocket = false,
                                    providerTimestampMs = q.providerTimestampMs,
                                    receivedAtMs = System.currentTimeMillis(),
                                    bid = q.bid,
                                    ask = q.ask
                                )
                            )
                        } catch (e: Exception) {
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_BIQUOTE_SPOT, e.message ?: "Biquote quote error", System.currentTimeMillis()))
                        }
                        delay(2_500L)
                    }
                }

                PROVIDER_SWISSQUOTE_BBO -> {
                    // Poll Swissquote institutional spot BBO every 2.5s (strictly labeled POLLING, never fake WS REALTIME)
                    while (isActive && !closedByCollector) {
                        try {
                            val q = SwissquoteSpotClient.fetchSpotBbo(httpClient, symbol, PROVIDER_SWISSQUOTE_BBO)
                            val bucket = (q.providerTimestampMs / timeframe.intervalMs) * timeframe.intervalMs
                            val candle = Candle(
                                openTimeMs = bucket,
                                closeTimeMs = bucket + timeframe.intervalMs - 1L,
                                open = q.midPrice,
                                high = q.midPrice,
                                low = q.midPrice,
                                close = q.midPrice,
                                volume = 0.0,
                                isClosed = false
                            )
                            trySend(
                                LiveFeedEvent.CandleOrTick(
                                    providerId = PROVIDER_SWISSQUOTE_BBO,
                                    instrumentCode = q.instrumentCode,
                                    candle = candle,
                                    sourceName = "Swissquote Spot BBO (${q.instrumentCode})",
                                    freshness = FeedFreshness.POLLING,
                                    isWebSocket = false,
                                    providerTimestampMs = q.providerTimestampMs,
                                    receivedAtMs = System.currentTimeMillis(),
                                    bid = q.bid,
                                    ask = q.ask
                                )
                            )
                        } catch (e: Exception) {
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_SWISSQUOTE_BBO, e.message ?: "Swissquote BBO error", System.currentTimeMillis()))
                        }
                        delay(2_500L)
                    }
                }

                PROVIDER_YAHOO_SPOT_CROSS -> {
                    val ticker = symbol.yahooSpotTicker ?: return@launch
                    while (isActive && !closedByCollector) {
                        try {
                            val res = YahooSpotCrossClient.fetchSpotChart(httpClient, symbol, ticker, PROVIDER_YAHOO_SPOT_CROSS, timeframe, 30)
                            val last = res.candles.lastOrNull()
                            if (last != null) {
                                trySend(
                                    LiveFeedEvent.CandleOrTick(
                                        providerId = PROVIDER_YAHOO_SPOT_CROSS,
                                        instrumentCode = ticker,
                                        candle = last,
                                        sourceName = res.meta.sourceName,
                                        freshness = res.meta.freshness,
                                        isWebSocket = false,
                                        providerTimestampMs = res.meta.providerTimestampMs,
                                        receivedAtMs = System.currentTimeMillis()
                                    )
                                )
                            }
                        } catch (e: Exception) {
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_YAHOO_SPOT_CROSS, e.message ?: "Yahoo Spot poll error", System.currentTimeMillis()))
                        }
                        delay(15_000L)
                    }
                }
            }
        }

        awaitClose {
            closedByCollector = true
            currentWs?.cancel()
            job.cancel()
        }
    }
}

internal data class SpotBboQuote(
    val instrumentCode: String,
    val bid: Double,
    val ask: Double,
    val midPrice: Double,
    val providerTimestampMs: Long
)

internal object SwissquoteSpotClient {
    fun fetchSpotBbo(
        httpClient: OkHttpClient,
        symbol: MarketSymbol,
        providerId: String
    ): SpotBboQuote {
        val base = symbol.swissquoteBase ?: throw IOException("No Swissquote base")
        val quote = symbol.swissquoteQuote ?: throw IOException("No Swissquote quote")
        val instrumentCode = "$base/$quote"
        if (!MarketDataValidator.validateInstrumentMapping(symbol, instrumentCode)) {
            throw IOException("Invalid spot instrument mapping: $instrumentCode")
        }

        val url = "https://forex-data-feed.swissquote.com/public-quotes/bboquotes/instrument/$base/$quote"
        val req = Request.Builder()
            .url(url)
            .header("Accept", "application/json")
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .build()

        val body = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("Empty Swissquote body")
        }

        val arr = JSONArray(body)
        if (arr.length() == 0) throw IOException("No Swissquote quotes returned")

        // Prefer Prime/Standard profile with valid bid/ask
        var bestBid: Double? = null
        var bestAsk: Double? = null
        var bestTs = 0L

        for (i in 0 until arr.length()) {
            val item = arr.getJSONObject(i)
            val ts = item.optLong("ts", 0L)
            val profiles = item.optJSONArray("spreadProfilePrices") ?: continue
            for (j in 0 until profiles.length()) {
                val p = profiles.getJSONObject(j)
                val bid = p.optDouble("bid", Double.NaN)
                val ask = p.optDouble("ask", Double.NaN)
                if (bid.isFinite() && ask.isFinite() && bid > 0.0 && ask >= bid) {
                    val profileName = p.optString("spreadProfile")
                    if (bestBid == null || profileName.equals("Prime", ignoreCase = true) || profileName.equals("Standard", ignoreCase = true)) {
                        bestBid = bid
                        bestAsk = ask
                        bestTs = ts
                    }
                }
            }
        }

        val finalBid = bestBid ?: throw IOException("No valid Bid/Ask in Swissquote response")
        val finalAsk = bestAsk ?: throw IOException("No valid Ask in Swissquote response")
        val now = System.currentTimeMillis()
        val effectiveTs = if (MarketDataValidator.validateProviderTimestamp(bestTs, now)) bestTs else now

        val dec = symbol.priceDecimals
        val normBid = MarketDataValidator.roundToPrecision(finalBid, dec)
        val normAsk = MarketDataValidator.roundToPrecision(finalAsk, dec)
        val mid = MarketDataValidator.roundToPrecision((normBid + normAsk) / 2.0, dec)

        return SpotBboQuote(
            instrumentCode = instrumentCode,
            bid = normBid,
            ask = normAsk,
            midPrice = mid,
            providerTimestampMs = effectiveTs
        )
    }
}

internal object TwelveDataSpotClient {
    data class QuoteSnapshot(
        val candle: Candle,
        val bid: Double?,
        val ask: Double?,
        val providerTimestampMs: Long
    )

    fun fetchTimeSeries(
        httpClient: OkHttpClient,
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int,
        apiKey: String,
        providerId: String
    ): HistoricalFetchResult {
        val tdSym = symbol.twelveDataSymbol ?: throw IOException("No Twelve Data symbol")
        if (!MarketDataValidator.validateInstrumentMapping(symbol, tdSym)) {
            throw IOException("Invalid Twelve Data mapping: $tdSym")
        }
        val encodedSym = URLEncoder.encode(tdSym, "UTF-8")
        val fetchCount = if (timeframe == Timeframe.M3) (limit * 3).coerceAtMost(1500) else limit.coerceIn(300, 1000)
        val url = "https://api.twelvedata.com/time_series?symbol=$encodedSym&interval=${timeframe.twelveDataInterval}&outputsize=$fetchCount&timezone=UTC&apikey=$apiKey"
        val json = JSONObject(executeGet(httpClient, url))
        if (json.optString("status") == "error") {
            throw IOException(json.optString("message", "Twelve Data error"))
        }
        val values = json.optJSONArray("values") ?: throw IOException("No values returned by Twelve Data")

        val parser = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }
        val dayParser = SimpleDateFormat("yyyy-MM-dd", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }

        val now = System.currentTimeMillis()
        val baseIntervalMs = if (timeframe == Timeframe.M3) Timeframe.M1.intervalMs else timeframe.intervalMs
        val parsed = ArrayList<Candle>(values.length())
        val dec = symbol.priceDecimals

        for (i in 0 until values.length()) {
            val row = values.getJSONObject(i)
            val dtStr = row.getString("datetime")
            val openTime = (if (dtStr.length > 10) parser.parse(dtStr) else dayParser.parse(dtStr))?.time ?: continue
            val closeTime = openTime + baseIntervalMs - 1L
            val open = row.getString("open").toDoubleOrNull()?.let { MarketDataValidator.roundToPrecision(it, dec) } ?: continue
            val high = row.getString("high").toDoubleOrNull()?.let { MarketDataValidator.roundToPrecision(it, dec) } ?: continue
            val low = row.getString("low").toDoubleOrNull()?.let { MarketDataValidator.roundToPrecision(it, dec) } ?: continue
            val close = row.getString("close").toDoubleOrNull()?.let { MarketDataValidator.roundToPrecision(it, dec) } ?: continue
            val vol = row.optString("volume", "0").toDoubleOrNull() ?: 0.0
            parsed.add(Candle(openTime, closeTime, open, high, low, close, vol, closeTime < now))
        }

        val aggregated = if (timeframe == Timeframe.M3) {
            CandleUtils.aggregateCandles(parsed, Timeframe.M3)
        } else {
            parsed
        }

        val sourceName = "Twelve Data Spot ($tdSym)"
        val validation = MarketDataValidator.validateHistoricalCandles(
            symbol = symbol,
            timeframe = timeframe,
            providerId = providerId,
            sourceName = sourceName,
            instrumentCode = tdSym,
            rawCandles = aggregated,
            updateMode = FeedFreshness.POLLING.label,
            maxCount = limit.coerceIn(300, 1000),
            requireMultiCandleHistory = true
        )
        if (!validation.isSuccess) {
            throw IOException(validation.errorMessage ?: "Twelve Data historical validation failed")
        }
        val finalCandles = validation.candles

        val last = finalCandles.lastOrNull()
        val prev = finalCandles.getOrNull((finalCandles.size - 2).coerceAtLeast(0))
        val first = finalCandles.firstOrNull()
        val ticker = if (last != null && first != null) {
            val ref = prev?.close ?: first.open
            val chg = last.close - ref
            val pct = if (ref > 0) (chg / ref) * 100.0 else 0.0
            MarketTicker(
                symbol = symbol.symbol,
                lastPrice = last.close,
                priceChange = chg,
                priceChangePercent = pct,
                high24h = finalCandles.maxOf { it.high },
                low24h = finalCandles.minOf { it.low },
                quoteTimestampMs = last.openTimeMs
            )
        } else null

        val lastCandleTs = finalCandles.lastOrNull()?.closeTimeMs ?: now
        return HistoricalFetchResult(
            candles = finalCandles,
            ticker = ticker,
            meta = MarketFeedMeta(
                providerId = providerId,
                instrumentCode = tdSym,
                sourceName = sourceName,
                freshness = FeedFreshness.POLLING,
                isWebSocketConnected = false,
                lastUpdatedMs = now,
                providerTimestampMs = lastCandleTs,
                statusNote = "${finalCandles.size} historical spot bars loaded ($tdSym, ${timeframe.code})."
            ),
            diagnostics = validation.diagnostics
        )
    }

    fun fetchLatestQuote(
        httpClient: OkHttpClient,
        symbol: MarketSymbol,
        timeframe: Timeframe,
        apiKey: String
    ): QuoteSnapshot {
        val tdSym = symbol.twelveDataSymbol ?: throw IOException("No Twelve Data symbol")
        val encodedSym = URLEncoder.encode(tdSym, "UTF-8")
        val url = "https://api.twelvedata.com/price?symbol=$encodedSym&apikey=$apiKey"
        val json = JSONObject(executeGet(httpClient, url))
        if (json.optString("status") == "error") {
            throw IOException(json.optString("message", "Twelve Data quote error"))
        }
        val price = json.getString("price").toDouble()
        val norm = MarketDataValidator.roundToPrecision(price, symbol.priceDecimals)
        val now = System.currentTimeMillis()
        val bucket = (now / timeframe.intervalMs) * timeframe.intervalMs
        return QuoteSnapshot(
            candle = Candle(bucket, bucket + timeframe.intervalMs - 1L, norm, norm, norm, norm, 0.0, false),
            bid = null,
            ask = null,
            providerTimestampMs = now
        )
    }

    private fun executeGet(httpClient: OkHttpClient, url: String): String {
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty response body")
        }
    }
}

internal object YahooSpotCrossClient {
    fun fetchSpotChart(
        httpClient: OkHttpClient,
        symbol: MarketSymbol,
        spotTicker: String,
        providerId: String,
        timeframe: Timeframe,
        limit: Int
    ): HistoricalFetchResult {
        if (!MarketDataValidator.validateInstrumentMapping(symbol, spotTicker)) {
            throw IOException("Blocked prohibited futures/invalid ticker: $spotTicker")
        }

        val encoded = URLEncoder.encode(spotTicker, "UTF-8")
        val url = "https://query1.finance.yahoo.com/v8/finance/chart/$encoded?interval=${timeframe.yahooInterval}&range=${timeframe.yahooRange}&includePrePost=true"
        val req = Request.Builder()
            .url(url)
            .header("User-Agent", "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36")
            .header("Accept", "application/json")
            .build()
        val body = httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            resp.body?.string() ?: throw IOException("Empty Yahoo body")
        }

        val chart = JSONObject(body).getJSONObject("chart")
        val error = chart.opt("error")
        if (error != null && error != JSONObject.NULL) throw IOException(error.toString())

        val result = chart.getJSONArray("result").getJSONObject(0)
        val metaJson = result.optJSONObject("meta")
        val returnedSymbol = metaJson?.optString("symbol", spotTicker) ?: spotTicker
        if (!MarketDataValidator.validateInstrumentMapping(symbol, returnedSymbol)) {
            throw IOException("Provider returned non-matching/futures symbol: $returnedSymbol")
        }

        val timestamps = result.optJSONArray("timestamp") ?: JSONArray()
        val quote = result.getJSONObject("indicators").getJSONArray("quote").getJSONObject(0)
        val opens = quote.optJSONArray("open") ?: JSONArray()
        val highs = quote.optJSONArray("high") ?: JSONArray()
        val lows = quote.optJSONArray("low") ?: JSONArray()
        val closes = quote.optJSONArray("close") ?: JSONArray()
        val volumes = quote.optJSONArray("volume") ?: JSONArray()

        val baseIntervalMs = when (timeframe) {
            Timeframe.M3 -> Timeframe.M1.intervalMs
            Timeframe.H4 -> Timeframe.H1.intervalMs
            else -> timeframe.intervalMs
        }
        val now = System.currentTimeMillis()
        val dec = symbol.priceDecimals
        val rawCandles = ArrayList<Candle>(timestamps.length())

        for (i in 0 until timestamps.length()) {
            if (opens.isNull(i) || highs.isNull(i) || lows.isNull(i) || closes.isNull(i)) continue
            val open = opens.optDouble(i, Double.NaN)
            val high = highs.optDouble(i, Double.NaN)
            val low = lows.optDouble(i, Double.NaN)
            val close = closes.optDouble(i, Double.NaN)
            if (!open.isFinite() || !high.isFinite() || !low.isFinite() || !close.isFinite()) continue
            val openTime = timestamps.getLong(i) * 1000L
            val closeTime = openTime + baseIntervalMs - 1L
            val vol = if (!volumes.isNull(i)) volumes.optDouble(i, 0.0) else 0.0
            rawCandles.add(
                Candle(
                    openTimeMs = openTime,
                    closeTimeMs = closeTime,
                    open = MarketDataValidator.roundToPrecision(open, dec),
                    high = MarketDataValidator.roundToPrecision(high, dec),
                    low = MarketDataValidator.roundToPrecision(low, dec),
                    close = MarketDataValidator.roundToPrecision(close, dec),
                    volume = if (vol.isFinite()) vol else 0.0,
                    isClosed = closeTime < now
                )
            )
        }

        val aggregated = when (timeframe) {
            Timeframe.M3 -> CandleUtils.aggregateCandles(rawCandles, Timeframe.M3)
            Timeframe.H4 -> CandleUtils.aggregateCandles(rawCandles, Timeframe.H4)
            else -> rawCandles
        }

        val regularTimeSec = metaJson?.optLong("regularMarketTime", 0L) ?: 0L
        val lastBarTs = aggregated.lastOrNull()?.closeTimeMs ?: now
        val providerTs = if (regularTimeSec > 0L) regularTimeSec * 1000L else lastBarTs
        val ageMs = now - providerTs
        val freshness = if (ageMs > maxOf(timeframe.intervalMs * 2L, 120_000L)) {
            FeedFreshness.DELAYED
        } else {
            FeedFreshness.POLLING
        }

        val sourceName = "Yahoo Spot Cross ($spotTicker)"
        val validation = MarketDataValidator.validateHistoricalCandles(
            symbol = symbol,
            timeframe = timeframe,
            providerId = providerId,
            sourceName = sourceName,
            instrumentCode = spotTicker,
            rawCandles = aggregated,
            updateMode = freshness.label,
            maxCount = limit.coerceIn(300, 1000),
            requireMultiCandleHistory = true
        )
        if (!validation.isSuccess) {
            throw IOException(validation.errorMessage ?: "Yahoo Spot historical validation failed")
        }
        val finalCandles = validation.candles

        val regularPrice = metaJson?.optDouble("regularMarketPrice", Double.NaN)
        val prevClose = metaJson?.optDouble("chartPreviousClose", Double.NaN)
        val lastClose = if (regularPrice != null && regularPrice.isFinite() && regularPrice > 0.0) {
            MarketDataValidator.roundToPrecision(regularPrice, dec)
        } else {
            finalCandles.last().close
        }
        val baseRef = if (prevClose != null && prevClose.isFinite() && prevClose > 0.0) {
            prevClose
        } else {
            finalCandles.first().open
        }
        val chg = lastClose - baseRef
        val pct = if (baseRef > 0.0) (chg / baseRef) * 100.0 else 0.0

        val ticker = MarketTicker(
            symbol = symbol.symbol,
            lastPrice = lastClose,
            priceChange = chg,
            priceChangePercent = pct,
            high24h = finalCandles.maxOf { it.high },
            low24h = finalCandles.minOf { it.low },
            quoteTimestampMs = providerTs
        )

        return HistoricalFetchResult(
            candles = finalCandles,
            ticker = ticker,
            meta = MarketFeedMeta(
                providerId = providerId,
                instrumentCode = spotTicker,
                sourceName = sourceName,
                freshness = freshness,
                isWebSocketConnected = false,
                lastUpdatedMs = now,
                providerTimestampMs = providerTs,
                statusNote = "${finalCandles.size} spot cross bars loaded ($spotTicker). Add a free Twelve Data key in Settings for dedicated spot OHLC.",
                requiresOptionalKeyForRealtime = true
            ),
            diagnostics = validation.diagnostics
        )
    }
}
