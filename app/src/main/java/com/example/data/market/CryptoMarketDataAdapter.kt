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

/**
 * Dedicated Cryptocurrency Spot Adapter (BTCUSDT, ETHUSDT, BNBUSDT, SOLUSDT, XRPUSDT).
 * Enforces Single Exchange Source of Truth:
 * - If historical candles come from Binance Vision/Spot, WebSocket streams ONLY from Binance.
 * - If historical candles come from OKX, WebSocket streams ONLY from OKX.
 * - If historical candles come from Bybit, live updates poll/stream ONLY from Bybit.
 * - Includes Best Bid / Best Ask extraction and honest POLLING vs REAL-TIME status.
 */
class CryptoMarketDataAdapter(
    private val httpClient: OkHttpClient
) : MarketDataAdapter {

    companion object {
        const val PROVIDER_BINANCE_VISION = "BINANCE_VISION_SPOT"
        const val PROVIDER_BINANCE_GLOBAL = "BINANCE_GLOBAL_SPOT"
        const val PROVIDER_OKX_SPOT = "OKX_SPOT"
        const val PROVIDER_BYBIT_SPOT = "BYBIT_SPOT"
    }

    override fun supports(symbol: MarketSymbol): Boolean = symbol.assetClass == AssetClass.CRYPTO

    override suspend fun fetchHistorical(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int,
        optionalApiKey: String?,
        lockedProviderId: String?
    ): Result<HistoricalFetchResult> = withContext(Dispatchers.IO) {
        val errors = mutableListOf<String>()

        val binanceSym = symbol.binanceSymbol
        if (binanceSym != null) {
            val hosts = buildList {
                if (lockedProviderId == null || lockedProviderId == PROVIDER_BINANCE_VISION) {
                    add(Triple("https://data-api.binance.vision", "Binance Vision Spot", PROVIDER_BINANCE_VISION))
                }
                if (lockedProviderId == null || lockedProviderId == PROVIDER_BINANCE_GLOBAL) {
                    add(Triple("https://api.binance.com", "Binance Global Spot", PROVIDER_BINANCE_GLOBAL))
                }
            }
            for ((host, label, pid) in hosts) {
                try {
                    val result = fetchBinanceKlines(host, label, pid, symbol, binanceSym, timeframe, limit)
                    if (result.candles.isNotEmpty()) return@withContext Result.success(result)
                } catch (e: Exception) {
                    errors.add("$label: ${e.message}")
                }
            }
        }

        val okxInst = symbol.okxInstId
        if (okxInst != null && (lockedProviderId == null || lockedProviderId == PROVIDER_OKX_SPOT)) {
            try {
                val result = fetchOkxKlines(okxInst, symbol, timeframe, limit)
                if (result.candles.isNotEmpty()) return@withContext Result.success(result)
            } catch (e: Exception) {
                errors.add("OKX Spot: ${e.message}")
            }
        }

        val bybitSym = symbol.bybitSymbol
        if (bybitSym != null && (lockedProviderId == null || lockedProviderId == PROVIDER_BYBIT_SPOT)) {
            try {
                val result = fetchBybitKlines(bybitSym, symbol, timeframe, limit)
                if (result.candles.isNotEmpty()) return@withContext Result.success(result)
            } catch (e: Exception) {
                errors.add("Bybit Spot: ${e.message}")
            }
        }

        Result.failure(
            IOException("Public crypto feeds unavailable for ${symbol.symbol}: ${errors.joinToString(" | ")}")
        )
    }

    override fun streamLiveUpdates(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        lockedProviderId: String,
        lockedInstrumentCode: String,
        optionalApiKey: String?
    ): Flow<LiveFeedEvent> = callbackFlow {
        var currentWs: WebSocket? = null
        var closedByCollector = false

        val job = launch(Dispatchers.IO) {
            if (lockedProviderId == PROVIDER_BYBIT_SPOT) {
                // Poll Bybit on the exact same exchange
                while (isActive && !closedByCollector) {
                    try {
                        val res = fetchBybitKlines(lockedInstrumentCode, symbol, timeframe, 10)
                        val last = res.candles.lastOrNull()
                        if (last != null) {
                            trySend(
                                LiveFeedEvent.CandleOrTick(
                                    providerId = PROVIDER_BYBIT_SPOT,
                                    instrumentCode = lockedInstrumentCode,
                                    candle = last,
                                    sourceName = res.meta.sourceName,
                                    freshness = FeedFreshness.POLLING,
                                    isWebSocket = false,
                                    providerTimestampMs = res.meta.providerTimestampMs,
                                    receivedAtMs = System.currentTimeMillis(),
                                    bid = res.ticker?.bid,
                                    ask = res.ticker?.ask
                                )
                            )
                        }
                    } catch (e: Exception) {
                        trySend(LiveFeedEvent.ConnectionLost(PROVIDER_BYBIT_SPOT, e.message ?: "Bybit poll failure", System.currentTimeMillis()))
                    }
                    delay(3_000L)
                }
                return@launch
            }

            // Locked single-exchange WebSocket URL
            val (wsUrl, wsLabel) = when (lockedProviderId) {
                PROVIDER_BINANCE_VISION ->
                    "wss://data-stream.binance.vision/ws/${lockedInstrumentCode.lowercase()}@kline_${timeframe.binanceInterval}" to "Binance Vision WS"
                PROVIDER_BINANCE_GLOBAL ->
                    "wss://stream.binance.com:9443/ws/${lockedInstrumentCode.lowercase()}@kline_${timeframe.binanceInterval}" to "Binance Global WS"
                PROVIDER_OKX_SPOT ->
                    "wss://ws.okx.com:8443/ws/v5/public" to "OKX Spot WS"
                else -> return@launch
            }

            var backoffMs = 1_500L
            while (isActive && !closedByCollector) {
                val latch = CompletableDeferred<Boolean>()
                val request = Request.Builder().url(wsUrl).build()
                currentWs = httpClient.newWebSocket(request, object : WebSocketListener() {
                    override fun onOpen(webSocket: WebSocket, response: Response) {
                        backoffMs = 1_500L
                        if (lockedProviderId == PROVIDER_OKX_SPOT) {
                            val sub = JSONObject().apply {
                                put("op", "subscribe")
                                put("args", JSONArray().apply {
                                    put(JSONObject().apply {
                                        put("channel", "candle${timeframe.okxBar}")
                                        put("instId", lockedInstrumentCode)
                                    })
                                })
                            }
                            webSocket.send(sub.toString())
                        }
                    }

                    override fun onMessage(webSocket: WebSocket, text: String) {
                        try {
                            val parsed = if (lockedProviderId == PROVIDER_OKX_SPOT) {
                                parseOkxWsMessage(text, timeframe, symbol.priceDecimals)
                            } else {
                                parseBinanceWsMessage(text, symbol.priceDecimals)
                            }
                            if (parsed != null) {
                                val (candle, eventTs) = parsed
                                trySend(
                                    LiveFeedEvent.CandleOrTick(
                                        providerId = lockedProviderId,
                                        instrumentCode = lockedInstrumentCode,
                                        candle = candle,
                                        sourceName = "$wsLabel ($lockedInstrumentCode)",
                                        freshness = FeedFreshness.REALTIME,
                                        isWebSocket = true,
                                        providerTimestampMs = eventTs,
                                        receivedAtMs = System.currentTimeMillis()
                                    )
                                )
                            }
                        } catch (_: Exception) { }
                    }

                    override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                        webSocket.close(1000, null)
                        trySend(LiveFeedEvent.ConnectionLost(lockedProviderId, "WS closed: $reason", System.currentTimeMillis()))
                        if (!latch.isCompleted) latch.complete(false)
                    }

                    override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                        trySend(LiveFeedEvent.ConnectionLost(lockedProviderId, t.message ?: "WS disconnected", System.currentTimeMillis()))
                        if (!latch.isCompleted) latch.complete(false)
                    }
                })

                latch.await()
                currentWs?.cancel()
                currentWs = null
                if (!isActive || closedByCollector) break
                delay(backoffMs)
                backoffMs = (backoffMs * 2).coerceAtMost(15_000L)
            }
        }

        awaitClose {
            closedByCollector = true
            currentWs?.cancel()
            job.cancel()
        }
    }

    private fun fetchBinanceKlines(
        host: String,
        sourceName: String,
        providerId: String,
        symbol: MarketSymbol,
        binanceSymbol: String,
        timeframe: Timeframe,
        limit: Int
    ): HistoricalFetchResult {
        val reqLimit = limit.coerceIn(2, 1000)
        val klineUrl = "$host/api/v3/klines?symbol=$binanceSymbol&interval=${timeframe.binanceInterval}&limit=$reqLimit"
        val arr = JSONArray(executeGet(klineUrl))
        val now = System.currentTimeMillis()
        val dec = symbol.priceDecimals
        val rawCandles = ArrayList<Candle>(arr.length())
        for (i in 0 until arr.length()) {
            val row = arr.getJSONArray(i)
            val openTime = row.getLong(0)
            val open = MarketDataValidator.roundToPrecision(row.getString(1).toDouble(), dec)
            val high = MarketDataValidator.roundToPrecision(row.getString(2).toDouble(), dec)
            val low = MarketDataValidator.roundToPrecision(row.getString(3).toDouble(), dec)
            val close = MarketDataValidator.roundToPrecision(row.getString(4).toDouble(), dec)
            val vol = row.getString(5).toDouble()
            val closeTime = row.getLong(6)
            rawCandles.add(Candle(openTime, closeTime, open, high, low, close, vol, closeTime < now))
        }

        val fullSourceName = "$sourceName ($binanceSymbol)"
        val validation = MarketDataValidator.validateHistoricalCandles(
            symbol = symbol,
            timeframe = timeframe,
            providerId = providerId,
            sourceName = fullSourceName,
            instrumentCode = binanceSymbol,
            rawCandles = rawCandles,
            updateMode = FeedFreshness.POLLING.label,
            maxCount = reqLimit,
            requireMultiCandleHistory = limit > 30
        )
        if (!validation.isSuccess) {
            throw IOException(validation.errorMessage ?: "Binance historical validation failed")
        }
        val sorted = validation.candles

        val ticker = try {
            val tJson = JSONObject(executeGet("$host/api/v3/ticker/24hr?symbol=$binanceSymbol"))
            val bid = tJson.optString("bidPrice").toDoubleOrNull()?.takeIf { it > 0 }?.let { MarketDataValidator.roundToPrecision(it, dec) }
            val ask = tJson.optString("askPrice").toDoubleOrNull()?.takeIf { it > 0 }?.let { MarketDataValidator.roundToPrecision(it, dec) }
            val closeTs = tJson.optLong("closeTime", now)
            MarketTicker(
                symbol = symbol.symbol,
                lastPrice = MarketDataValidator.roundToPrecision(tJson.getString("lastPrice").toDouble(), dec),
                priceChange = tJson.getString("priceChange").toDouble(),
                priceChangePercent = tJson.getString("priceChangePercent").toDouble(),
                high24h = tJson.getString("highPrice").toDouble(),
                low24h = tJson.getString("lowPrice").toDouble(),
                bid = bid,
                ask = ask,
                quoteTimestampMs = closeTs
            )
        } catch (_: Exception) {
            sorted.lastOrNull()?.let { last ->
                val first = sorted.first()
                val chg = last.close - first.open
                val pct = if (first.open > 0) (chg / first.open) * 100.0 else 0.0
                MarketTicker(symbol.symbol, last.close, chg, pct, sorted.maxOf { it.high }, sorted.minOf { it.low }, quoteTimestampMs = now)
            }
        }

        return HistoricalFetchResult(
            candles = sorted,
            ticker = ticker,
            meta = MarketFeedMeta(
                providerId = providerId,
                instrumentCode = binanceSymbol,
                sourceName = fullSourceName,
                freshness = FeedFreshness.POLLING, // Upgraded to REALTIME only when WS frames arrive
                isWebSocketConnected = false,
                lastUpdatedMs = now,
                providerTimestampMs = ticker?.quoteTimestampMs ?: now,
                statusNote = "${sorted.size} historical bars loaded ($binanceSymbol, ${timeframe.code})."
            ),
            diagnostics = validation.diagnostics
        )
    }

    private fun fetchOkxKlines(
        okxInstId: String,
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int
    ): HistoricalFetchResult {
        val clampedLimit = limit.coerceAtMost(300)
        val url = "https://www.okx.com/api/v5/market/candles?instId=$okxInstId&bar=${timeframe.okxBar}&limit=$clampedLimit"
        val data = JSONObject(executeGet(url)).optJSONArray("data") ?: JSONArray()
        val now = System.currentTimeMillis()
        val dec = symbol.priceDecimals
        val candles = ArrayList<Candle>(data.length())
        for (i in 0 until data.length()) {
            val row = data.getJSONArray(i)
            val openTime = row.getString(0).toLong()
            candles.add(
                Candle(
                    openTimeMs = openTime,
                    closeTimeMs = openTime + timeframe.intervalMs - 1L,
                    open = MarketDataValidator.roundToPrecision(row.getString(1).toDouble(), dec),
                    high = MarketDataValidator.roundToPrecision(row.getString(2).toDouble(), dec),
                    low = MarketDataValidator.roundToPrecision(row.getString(3).toDouble(), dec),
                    close = MarketDataValidator.roundToPrecision(row.getString(4).toDouble(), dec),
                    volume = row.getString(5).toDouble(),
                    isClosed = row.optString(8, "1") == "1"
                )
            )
        }
        val sourceName = "OKX Spot ($okxInstId)"
        val validation = MarketDataValidator.validateHistoricalCandles(
            symbol = symbol,
            timeframe = timeframe,
            providerId = PROVIDER_OKX_SPOT,
            sourceName = sourceName,
            instrumentCode = okxInstId,
            rawCandles = candles,
            updateMode = FeedFreshness.POLLING.label,
            maxCount = clampedLimit,
            requireMultiCandleHistory = limit > 30
        )
        if (!validation.isSuccess) {
            throw IOException(validation.errorMessage ?: "OKX historical validation failed")
        }
        val sorted = validation.candles
        val ticker = try {
            val item = JSONObject(executeGet("https://www.okx.com/api/v5/market/ticker?instId=$okxInstId"))
                .getJSONArray("data").getJSONObject(0)
            val last = MarketDataValidator.roundToPrecision(item.getString("last").toDouble(), dec)
            val open24 = item.getString("open24h").toDouble()
            val bid = item.optString("bidPx").toDoubleOrNull()?.takeIf { it > 0 }?.let { MarketDataValidator.roundToPrecision(it, dec) }
            val ask = item.optString("askPx").toDoubleOrNull()?.takeIf { it > 0 }?.let { MarketDataValidator.roundToPrecision(it, dec) }
            val ts = item.optString("ts").toLongOrNull() ?: now
            val chg = last - open24
            val pct = if (open24 > 0) (chg / open24) * 100.0 else 0.0
            MarketTicker(symbol.symbol, last, chg, pct, item.getString("high24h").toDouble(), item.getString("low24h").toDouble(), bid, ask, ts)
        } catch (_: Exception) {
            null
        }
        return HistoricalFetchResult(
            candles = sorted,
            ticker = ticker,
            meta = MarketFeedMeta(
                providerId = PROVIDER_OKX_SPOT,
                instrumentCode = okxInstId,
                sourceName = sourceName,
                freshness = FeedFreshness.POLLING,
                isWebSocketConnected = false,
                lastUpdatedMs = now,
                providerTimestampMs = ticker?.quoteTimestampMs ?: now,
                statusNote = "${sorted.size} historical bars loaded ($okxInstId, ${timeframe.code})."
            ),
            diagnostics = validation.diagnostics
        )
    }

    private fun fetchBybitKlines(
        bybitSymbol: String,
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int
    ): HistoricalFetchResult {
        val clampedLimit = limit.coerceIn(2, 1000)
        val url = "https://api.bybit.com/v5/market/kline?category=spot&symbol=$bybitSymbol&interval=${timeframe.bybitInterval}&limit=$clampedLimit"
        val list = JSONObject(executeGet(url)).getJSONObject("result").getJSONArray("list")
        val now = System.currentTimeMillis()
        val dec = symbol.priceDecimals
        val candles = ArrayList<Candle>(list.length())
        for (i in 0 until list.length()) {
            val row = list.getJSONArray(i)
            val openTime = row.getString(0).toLong()
            val closeTime = openTime + timeframe.intervalMs - 1L
            candles.add(
                Candle(
                    openTimeMs = openTime,
                    closeTimeMs = closeTime,
                    open = MarketDataValidator.roundToPrecision(row.getString(1).toDouble(), dec),
                    high = MarketDataValidator.roundToPrecision(row.getString(2).toDouble(), dec),
                    low = MarketDataValidator.roundToPrecision(row.getString(3).toDouble(), dec),
                    close = MarketDataValidator.roundToPrecision(row.getString(4).toDouble(), dec),
                    volume = row.getString(5).toDouble(),
                    isClosed = closeTime < now
                )
            )
        }
        val sourceName = "Bybit Spot ($bybitSymbol)"
        val validation = MarketDataValidator.validateHistoricalCandles(
            symbol = symbol,
            timeframe = timeframe,
            providerId = PROVIDER_BYBIT_SPOT,
            sourceName = sourceName,
            instrumentCode = bybitSymbol,
            rawCandles = candles,
            updateMode = FeedFreshness.POLLING.label,
            maxCount = clampedLimit,
            requireMultiCandleHistory = limit > 30
        )
        if (!validation.isSuccess) {
            throw IOException(validation.errorMessage ?: "Bybit historical validation failed")
        }
        val sorted = validation.candles
        val last = sorted.lastOrNull()
        val first = sorted.firstOrNull()
        val ticker = if (last != null && first != null) {
            val chg = last.close - first.open
            val pct = if (first.open > 0) (chg / first.open) * 100.0 else 0.0
            MarketTicker(symbol.symbol, last.close, chg, pct, sorted.maxOf { it.high }, sorted.minOf { it.low }, quoteTimestampMs = now)
        } else null
        return HistoricalFetchResult(
            candles = sorted,
            ticker = ticker,
            meta = MarketFeedMeta(
                providerId = PROVIDER_BYBIT_SPOT,
                instrumentCode = bybitSymbol,
                sourceName = sourceName,
                freshness = FeedFreshness.POLLING,
                isWebSocketConnected = false,
                lastUpdatedMs = now,
                providerTimestampMs = now,
                statusNote = "${sorted.size} historical bars loaded ($bybitSymbol, ${timeframe.code})."
            ),
            diagnostics = validation.diagnostics
        )
    }

    private fun parseBinanceWsMessage(text: String, decimals: Int): Pair<Candle, Long>? {
        val root = JSONObject(text)
        val k = root.optJSONObject("k") ?: return null
        val eventTime = root.optLong("E", System.currentTimeMillis())
        val candle = Candle(
            openTimeMs = k.getLong("t"),
            closeTimeMs = k.getLong("T"),
            open = MarketDataValidator.roundToPrecision(k.getString("o").toDouble(), decimals),
            high = MarketDataValidator.roundToPrecision(k.getString("h").toDouble(), decimals),
            low = MarketDataValidator.roundToPrecision(k.getString("l").toDouble(), decimals),
            close = MarketDataValidator.roundToPrecision(k.getString("c").toDouble(), decimals),
            volume = k.getString("v").toDouble(),
            isClosed = k.getBoolean("x")
        )
        return candle to eventTime
    }

    private fun parseOkxWsMessage(text: String, timeframe: Timeframe, decimals: Int): Pair<Candle, Long>? {
        val root = JSONObject(text)
        val data = root.optJSONArray("data") ?: return null
        if (data.length() == 0) return null
        val row = data.getJSONArray(0)
        val openTime = row.getString(0).toLong()
        val candle = Candle(
            openTimeMs = openTime,
            closeTimeMs = openTime + timeframe.intervalMs - 1L,
            open = MarketDataValidator.roundToPrecision(row.getString(1).toDouble(), decimals),
            high = MarketDataValidator.roundToPrecision(row.getString(2).toDouble(), decimals),
            low = MarketDataValidator.roundToPrecision(row.getString(3).toDouble(), decimals),
            close = MarketDataValidator.roundToPrecision(row.getString(4).toDouble(), decimals),
            volume = row.getString(5).toDouble(),
            isClosed = row.optString(8, "0") == "1"
        )
        return candle to System.currentTimeMillis()
    }

    private fun executeGet(url: String): String {
        val req = Request.Builder().url(url).header("Accept", "application/json").build()
        httpClient.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) throw IOException("HTTP ${resp.code}")
            return resp.body?.string() ?: throw IOException("Empty response body")
        }
    }
}
