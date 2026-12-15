package com.example.data.market

import com.example.domain.model.Candle
import com.example.domain.model.FeedFreshness
import com.example.domain.model.HistoricalDiagnostics
import com.example.domain.model.MarketDataSnapshot
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.Timeframe
import kotlinx.coroutines.async
import kotlinx.coroutines.coroutineScope
import okhttp3.OkHttpClient
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

data class MultiTimeframeBundle(
    val m15: List<Candle>,
    val m5: List<Candle>,
    val m3: List<Candle>,
    val m1: List<Candle>,
    val daily: List<Candle>,
    val meta: MarketFeedMeta,
    val diagnostics: HistoricalDiagnostics = HistoricalDiagnostics()
)

class MarketDataRepository {
    private data class CachedHistory(
        val snapshot: MarketDataSnapshot,
        val cachedAtMs: Long
    )

    val httpClient: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(12, TimeUnit.SECONDS)
        .readTimeout(15, TimeUnit.SECONDS)
        .writeTimeout(12, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .build()

    private val cryptoAdapter = CryptoMarketDataAdapter(httpClient)
    private val metalsAdapter = MetalsSpotAdapter(httpClient)
    private val forexAdapter = ForexSpotAdapter(httpClient)

    private val historyCache = ConcurrentHashMap<String, CachedHistory>()

    private fun cacheKey(symbolCode: String, timeframe: Timeframe): String = "$symbolCode|${timeframe.code}"

    private fun adapterFor(symbol: MarketSymbol): MarketDataAdapter = when {
        cryptoAdapter.supports(symbol) -> cryptoAdapter
        metalsAdapter.supports(symbol) -> metalsAdapter
        else -> forexAdapter
    }

    suspend fun fetchSnapshot(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int = 500,
        optionalTwelveDataKey: String? = null,
        lockedProviderId: String? = null,
        forceRefresh: Boolean = false
    ): Result<MarketDataSnapshot> {
        val now = System.currentTimeMillis()
        val key = cacheKey(symbol.symbol, timeframe)
        if (!forceRefresh) {
            val cached = historyCache[key]
            val maxCacheAgeMs = minOf(timeframe.intervalMs, 60_000L).coerceAtLeast(20_000L)
            if (cached != null &&
                cached.snapshot.candles.size > 1 &&
                (lockedProviderId == null || cached.snapshot.meta.providerId == lockedProviderId) &&
                (now - cached.cachedAtMs) < maxCacheAgeMs
            ) {
                return Result.success(cached.snapshot)
            }
        }

        val adapter = adapterFor(symbol)
        return adapter.fetchHistorical(
            symbol = symbol,
            timeframe = timeframe,
            limit = limit,
            optionalApiKey = optionalTwelveDataKey,
            lockedProviderId = lockedProviderId
        ).mapCatching { res ->
            if (!MarketDataValidator.validateInstrumentMapping(symbol, res.meta.instrumentCode)) {
                throw IllegalStateException("Blocked mismatched/futures instrument: ${res.meta.instrumentCode}")
            }
            if (limit > 30 && res.candles.size <= 1) {
                throw IllegalStateException(
                    "Historical OHLC validation failed: ${res.meta.sourceName} returned ${res.candles.size} candle(s)."
                )
            }
            val snap = MarketDataSnapshot(
                symbol = symbol,
                timeframe = timeframe,
                candles = res.candles,
                ticker = res.ticker,
                meta = res.meta,
                diagnostics = res.diagnostics
            )
            if (res.candles.size > 1) {
                historyCache[key] = CachedHistory(snap, System.currentTimeMillis())
            }
            snap
        }
    }

    fun updateCachedCandle(symbol: MarketSymbol, timeframe: Timeframe, updatedCandle: Candle) {
        val key = cacheKey(symbol.symbol, timeframe)
        val cached = historyCache[key] ?: return
        val updatedList = CandleUtils.upsertSingleCandle(cached.snapshot.candles, updatedCandle, 1000)
        val updatedDiag = if (updatedList.isNotEmpty()) {
            cached.snapshot.diagnostics.copy(
                validCount = updatedList.size,
                latestCandleMs = updatedList.last().openTimeMs
            )
        } else cached.snapshot.diagnostics
        historyCache[key] = CachedHistory(
            snapshot = cached.snapshot.copy(candles = updatedList, diagnostics = updatedDiag),
            cachedAtMs = System.currentTimeMillis()
        )
    }

    fun getCachedCandles(symbolCode: String, timeframe: Timeframe): List<Candle> =
        historyCache[cacheKey(symbolCode, timeframe)]?.snapshot?.candles.orEmpty()

    fun invalidateCacheForSymbol(symbolCode: String) {
        val prefix = "$symbolCode|"
        historyCache.keys.filter { it.startsWith(prefix) }.forEach { historyCache.remove(it) }
    }

    fun streamLiveUpdates(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        lockedProviderId: String,
        lockedInstrumentCode: String,
        optionalTwelveDataKey: String? = null
    ) = adapterFor(symbol).streamLiveUpdates(
        symbol = symbol,
        timeframe = timeframe,
        lockedProviderId = lockedProviderId,
        lockedInstrumentCode = lockedInstrumentCode,
        optionalApiKey = optionalTwelveDataKey
    )

    /**
     * Fetches aligned multi-timeframe data (15m, 5m, 3m, 1m, and 1d) from the SAME
     * validated provider (Single Source of Truth) for the SMC Liquidity Analysis Engine.
     * Never mixes candles across different providers or futures contracts.
     */
    suspend fun fetchMultiTimeframeBundle(
        symbol: MarketSymbol,
        optionalTwelveDataKey: String? = null,
        existingM1: List<Candle> = emptyList(),
        lockedProviderId: String? = null
    ): Result<MultiTimeframeBundle> = coroutineScope {
        val adapter = adapterFor(symbol)
        val r1 = adapter.fetchHistorical(
            symbol = symbol,
            timeframe = Timeframe.M1,
            limit = 500,
            optionalApiKey = optionalTwelveDataKey,
            lockedProviderId = lockedProviderId
        )
        val m1Res = r1.getOrElse { return@coroutineScope Result.failure(it) }
        val bundleProviderId = m1Res.meta.providerId
        if (!MarketDataValidator.validateInstrumentMapping(symbol, m1Res.meta.instrumentCode)) {
            return@coroutineScope Result.failure(
                IllegalStateException("Blocked invalid/futures instrument mapping: ${m1Res.meta.instrumentCode}")
            )
        }

        val mergedM1 = CandleUtils.mergeAndDeduplicate(existingM1, m1Res.candles, 1000)

        // Lock every HTF request to the EXACT same providerId so candle sources never mix
        val d15 = async { adapter.fetchHistorical(symbol, Timeframe.M15, 300, optionalTwelveDataKey, bundleProviderId) }
        val d5 = async { adapter.fetchHistorical(symbol, Timeframe.M5, 400, optionalTwelveDataKey, bundleProviderId) }
        val d3 = async { adapter.fetchHistorical(symbol, Timeframe.M3, 300, optionalTwelveDataKey, bundleProviderId) }
        val dDaily = async { adapter.fetchHistorical(symbol, Timeframe.D1, 60, optionalTwelveDataKey, bundleProviderId) }

        val r15 = d15.await().getOrNull()
        val r5 = d5.await().getOrNull()
        val r3 = d3.await().getOrNull()
        val rDaily = dDaily.await().getOrNull()

        val effectiveM3 = if (r3 != null && r3.candles.size > 1) r3.candles else CandleUtils.aggregateCandles(mergedM1, Timeframe.M3)
        val effectiveM5 = if (r5 != null && r5.candles.size > 1) r5.candles else CandleUtils.aggregateCandles(mergedM1, Timeframe.M5)
        val effectiveM15 = if (r15 != null && r15.candles.size > 1) r15.candles else CandleUtils.aggregateCandles(mergedM1, Timeframe.M15)
        val dailyCandles = rDaily?.candles.orEmpty()

        // Seed local cache for each fetched timeframe
        val now = System.currentTimeMillis()
        listOf(
            Timeframe.M1 to mergedM1,
            Timeframe.M3 to effectiveM3,
            Timeframe.M5 to effectiveM5,
            Timeframe.M15 to effectiveM15,
            Timeframe.D1 to dailyCandles
        ).forEach { (tf, list) ->
            if (list.size > 1) {
                historyCache[cacheKey(symbol.symbol, tf)] = CachedHistory(
                    snapshot = MarketDataSnapshot(symbol, tf, list, m1Res.ticker, m1Res.meta, m1Res.diagnostics),
                    cachedAtMs = now
                )
            }
        }

        Result.success(
            MultiTimeframeBundle(
                m15 = effectiveM15,
                m5 = effectiveM5,
                m3 = effectiveM3,
                m1 = mergedM1,
                daily = dailyCandles,
                meta = m1Res.meta,
                diagnostics = m1Res.diagnostics
            )
        )
    }

    fun evaluateFreshness(meta: MarketFeedMeta, timeframe: Timeframe, nowMs: Long = System.currentTimeMillis()): MarketFeedMeta {
        if (meta.freshness == FeedFreshness.UNAVAILABLE || meta.freshness == FeedFreshness.DISCONNECTED) {
            return meta
        }
        val ageMs = nowMs - meta.lastUpdatedMs
        val staleThreshold = if (meta.isWebSocketConnected) {
            30_000L
        } else {
            maxOf(timeframe.intervalMs * 2L, 60_000L)
        }
        return if (ageMs > staleThreshold) {
            meta.copy(freshness = FeedFreshness.STALE, isWebSocketConnected = false)
        } else {
            meta
        }
    }

    fun shutdown() {
        historyCache.clear()
        httpClient.dispatcher.executorService.shutdown()
        httpClient.connectionPool.evictAll()
    }
}
