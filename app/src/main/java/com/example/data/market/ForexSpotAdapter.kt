package com.example.data.market

import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.FeedFreshness
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.Timeframe
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.awaitClose
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.callbackFlow
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import java.io.IOException

/**
 * Dedicated Forex Spot Data Adapter (EURUSD, GBPUSD, USDJPY, AUDUSD, USDCAD).
 * Enforces Single Source of Truth per active session.
 */
class ForexSpotAdapter(
    private val httpClient: OkHttpClient
) : MarketDataAdapter {

    companion object {
        const val PROVIDER_TWELVE_DATA = "TWELVE_DATA_FX"
        const val PROVIDER_BIQUOTE_FX = "BIQUOTE_FX_SPOT"
        const val PROVIDER_YAHOO_FX_SPOT = "YAHOO_FX_SPOT"
    }

    override fun supports(symbol: MarketSymbol): Boolean = symbol.assetClass == AssetClass.FOREX

    override suspend fun fetchHistorical(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int,
        optionalApiKey: String?,
        lockedProviderId: String?
    ): Result<HistoricalFetchResult> = withContext(Dispatchers.IO) {
        val cleanKey = optionalApiKey?.trim().orEmpty()
        val errors = mutableListOf<String>()

        if ((lockedProviderId == null || lockedProviderId == PROVIDER_TWELVE_DATA) &&
            cleanKey.isNotEmpty() && symbol.twelveDataSymbol != null
        ) {
            try {
                val res = TwelveDataSpotClient.fetchTimeSeries(httpClient, symbol, timeframe, limit, cleanKey, PROVIDER_TWELVE_DATA)
                if (res.candles.size > 1) return@withContext Result.success(res)
                errors.add("Twelve Data returned ${res.candles.size} candle(s)")
            } catch (e: Exception) {
                errors.add("Twelve Data (${symbol.twelveDataSymbol}): ${e.message}")
            }
        }

        if (lockedProviderId == null || lockedProviderId == PROVIDER_BIQUOTE_FX) {
            try {
                val res = BiquoteSpotClient.fetchHistoricalOhlc(httpClient, symbol, timeframe, limit, PROVIDER_BIQUOTE_FX)
                if (res.candles.size > 1) return@withContext Result.success(res)
                errors.add("Biquote returned ${res.candles.size} candle(s)")
            } catch (e: Exception) {
                errors.add("Biquote (${symbol.symbol}): ${e.message}")
            }
        }

        if ((lockedProviderId == null || lockedProviderId == PROVIDER_YAHOO_FX_SPOT) &&
            symbol.yahooSpotTicker != null
        ) {
            try {
                val res = YahooSpotCrossClient.fetchSpotChart(
                    httpClient = httpClient,
                    symbol = symbol,
                    spotTicker = symbol.yahooSpotTicker,
                    providerId = PROVIDER_YAHOO_FX_SPOT,
                    timeframe = timeframe,
                    limit = limit
                )
                if (res.candles.size > 1) return@withContext Result.success(res)
                errors.add("Yahoo FX Spot returned ${res.candles.size} candle(s)")
            } catch (e: Exception) {
                errors.add("Yahoo FX Spot (${symbol.yahooSpotTicker}): ${e.message}")
            }
        }

        Result.failure(
            IOException("Historical Forex OHLC dataset unavailable for ${symbol.symbol} (${timeframe.code}): ${errors.joinToString(" | ")}")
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
        val job = launch(Dispatchers.IO) {
            when (lockedProviderId) {
                PROVIDER_TWELVE_DATA -> {
                    val tdSym = symbol.twelveDataSymbol ?: return@launch
                    if (cleanKey.isEmpty()) return@launch
                    while (isActive && !closedByCollector) {
                        try {
                            val res = TwelveDataSpotClient.fetchLatestQuote(httpClient, symbol, timeframe, cleanKey)
                            trySend(
                                LiveFeedEvent.CandleOrTick(
                                    providerId = PROVIDER_TWELVE_DATA,
                                    instrumentCode = tdSym,
                                    candle = res.candle,
                                    sourceName = "Twelve Data FX REST ($tdSym)",
                                    freshness = FeedFreshness.POLLING,
                                    isWebSocket = false,
                                    providerTimestampMs = res.providerTimestampMs,
                                    receivedAtMs = System.currentTimeMillis(),
                                    bid = res.bid,
                                    ask = res.ask
                                )
                            )
                        } catch (e: Exception) {
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_TWELVE_DATA, e.message ?: "Twelve Data FX poll error", System.currentTimeMillis()))
                        }
                        delay(10_000L)
                    }
                }

                PROVIDER_BIQUOTE_FX -> {
                    while (isActive && !closedByCollector) {
                        try {
                            val q = BiquoteSpotClient.fetchLiveQuote(httpClient, symbol)
                            val bucket = (q.providerTimestampMs / timeframe.intervalMs) * timeframe.intervalMs
                            val candle = Candle(bucket, bucket + timeframe.intervalMs - 1L, q.midPrice, q.midPrice, q.midPrice, q.midPrice, 0.0, false)
                            trySend(
                                LiveFeedEvent.CandleOrTick(
                                    providerId = PROVIDER_BIQUOTE_FX,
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
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_BIQUOTE_FX, e.message ?: "Biquote FX poll error", System.currentTimeMillis()))
                        }
                        delay(2_500L)
                    }
                }

                PROVIDER_YAHOO_FX_SPOT -> {
                    val ticker = symbol.yahooSpotTicker ?: return@launch
                    while (isActive && !closedByCollector) {
                        try {
                            val res = YahooSpotCrossClient.fetchSpotChart(httpClient, symbol, ticker, PROVIDER_YAHOO_FX_SPOT, timeframe, 30)
                            val last = res.candles.lastOrNull()
                            if (last != null) {
                                trySend(
                                    LiveFeedEvent.CandleOrTick(
                                        providerId = PROVIDER_YAHOO_FX_SPOT,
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
                            trySend(LiveFeedEvent.ConnectionLost(PROVIDER_YAHOO_FX_SPOT, e.message ?: "Yahoo FX poll error", System.currentTimeMillis()))
                        }
                        delay(15_000L)
                    }
                }
            }
        }

        awaitClose {
            closedByCollector = true
            job.cancel()
        }
    }
}
