package com.example.data.market

import com.example.domain.model.Candle
import com.example.domain.model.FeedFreshness
import com.example.domain.model.HistoricalDiagnostics
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.Timeframe
import kotlinx.coroutines.flow.Flow

data class HistoricalFetchResult(
    val candles: List<Candle>,
    val ticker: MarketTicker?,
    val meta: MarketFeedMeta,
    val diagnostics: HistoricalDiagnostics = HistoricalDiagnostics()
)

sealed class LiveFeedEvent {
    data class CandleOrTick(
        val providerId: String,
        val instrumentCode: String,
        val candle: Candle,
        val sourceName: String,
        val freshness: FeedFreshness,
        val isWebSocket: Boolean,
        val providerTimestampMs: Long,
        val receivedAtMs: Long,
        val bid: Double? = null,
        val ask: Double? = null
    ) : LiveFeedEvent()

    data class ConnectionLost(
        val providerId: String,
        val reason: String,
        val occurredAtMs: Long
    ) : LiveFeedEvent()
}

interface MarketDataAdapter {
    fun supports(symbol: MarketSymbol): Boolean

    suspend fun fetchHistorical(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        limit: Int = 500,
        optionalApiKey: String? = null,
        lockedProviderId: String? = null
    ): Result<HistoricalFetchResult>

    fun streamLiveUpdates(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        lockedProviderId: String,
        lockedInstrumentCode: String,
        optionalApiKey: String? = null
    ): Flow<LiveFeedEvent>
}

object CandleUtils {
    /**
     * Merges and deduplicates candles strictly sorted ascending by openTimeMs.
     * Prevents duplicate timestamps and preserves closed candles over stale ticks.
     */
    fun mergeAndDeduplicate(existing: List<Candle>, incoming: List<Candle>, maxCount: Int = 1000): List<Candle> {
        if (existing.isEmpty() && incoming.isEmpty()) return emptyList()
        val map = LinkedHashMap<Long, Candle>(existing.size + incoming.size)
        for (c in existing) {
            if (isValidCandle(c)) {
                map[c.openTimeMs] = c
            }
        }
        for (c in incoming) {
            if (!isValidCandle(c)) continue
            val prev = map[c.openTimeMs]
            if (prev == null || !prev.isClosed || c.isClosed) {
                map[c.openTimeMs] = c
            }
        }
        return map.values
            .sortedBy { it.openTimeMs }
            .takeLast(maxCount)
    }

    fun upsertSingleCandle(existing: List<Candle>, update: Candle, maxCount: Int = 1000): List<Candle> {
        if (!isValidCandle(update)) return existing
        if (existing.isEmpty()) return listOf(update)
        val last = existing.last()
        return when {
            update.openTimeMs == last.openTimeMs -> {
                val copy = existing.toMutableList()
                // Preserve high/low continuity within the active candle bucket
                val merged = update.copy(
                    open = last.open,
                    high = maxOf(last.high, update.high),
                    low = minOf(last.low, update.low)
                )
                copy[copy.lastIndex] = merged
                copy
            }
            update.openTimeMs > last.openTimeMs -> {
                val copy = existing.toMutableList()
                if (!last.isClosed) {
                    copy[copy.lastIndex] = last.copy(isClosed = true)
                }
                copy.add(update)
                if (copy.size > maxCount) copy.drop(copy.size - maxCount) else copy
            }
            else -> mergeAndDeduplicate(existing, listOf(update), maxCount)
        }
    }

    /**
     * Deterministically aggregates lower-timeframe OHLCV candles (e.g., 1m -> 3m, 1h -> 4h).
     */
    fun aggregateCandles(source: List<Candle>, targetTimeframe: Timeframe): List<Candle> {
        if (source.isEmpty()) return emptyList()
        val bucketMs = targetTimeframe.intervalMs
        val grouped = source
            .filter(::isValidCandle)
            .sortedBy { it.openTimeMs }
            .groupBy { (it.openTimeMs / bucketMs) * bucketMs }

        return grouped.entries.sortedBy { it.key }.map { (bucketOpen, bars) ->
            val first = bars.first()
            val last = bars.last()
            val high = bars.maxOf { it.high }
            val low = bars.minOf { it.low }
            val vol = bars.sumOf { it.volume }
            val allClosed = bars.all { it.isClosed } && (last.closeTimeMs >= bucketOpen + bucketMs - 1_000L)
            Candle(
                openTimeMs = bucketOpen,
                closeTimeMs = bucketOpen + bucketMs - 1L,
                open = first.open,
                high = high,
                low = low,
                close = last.close,
                volume = vol,
                isClosed = allClosed
            )
        }
    }

    fun isValidCandle(c: Candle): Boolean {
        return c.openTimeMs > 0L &&
            c.open.isFinite() && c.high.isFinite() && c.low.isFinite() && c.close.isFinite() &&
            c.open > 0.0 && c.high > 0.0 && c.low > 0.0 && c.close > 0.0 &&
            c.high >= c.low &&
            c.high >= maxOf(c.open, c.close) - 1e-9 &&
            c.low <= minOf(c.open, c.close) + 1e-9
    }
}
