package com.example.data.market

import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.HistoricalDiagnostics
import com.example.domain.model.MarketSymbol
import com.example.domain.model.Timeframe
import java.math.BigDecimal
import java.math.RoundingMode
import java.text.SimpleDateFormat
import java.util.Locale
import java.util.TimeZone
import kotlin.math.abs

sealed class TickValidationResult {
    data class Accepted(
        val candle: Candle,
        val normalizedPrice: Double,
        val bid: Double?,
        val ask: Double?,
        val timestampMs: Long
    ) : TickValidationResult()

    data class Rejected(val reason: String) : TickValidationResult()
}

/**
 * Validates instrument mappings, provider timestamps, bid/ask integrity,
 * duplicate ticks, out-of-order ticks, decimal precision, and single-source-of-truth locking.
 */
object MarketDataValidator {

    private const val MIN_VALID_EPOCH_MS = 1_577_836_800_000L // 2020-01-01T00:00:00Z
    private const val MAX_FUTURE_SKEW_MS = 60_000L

    fun isProhibitedFuturesInstrument(instrumentCode: String): Boolean {
        val upper = instrumentCode.trim().uppercase()
        return upper == "GC=F" ||
            upper == "SI=F" ||
            upper.endsWith("=F") ||
            upper.contains("FUTURES") ||
            upper.contains("COMEX")
    }

    fun validateInstrumentMapping(symbol: MarketSymbol, providerInstrument: String): Boolean {
        if (providerInstrument.isBlank()) return false
        if (isProhibitedFuturesInstrument(providerInstrument)) return false
        return when (symbol.assetClass) {
            AssetClass.METALS -> {
                val clean = providerInstrument.uppercase().replace("/", "").replace("-", "").replace("=X", "")
                clean == symbol.symbol
            }
            AssetClass.FOREX -> {
                val clean = providerInstrument.uppercase().replace("/", "").replace("-", "").replace("=X", "")
                clean == symbol.symbol
            }
            AssetClass.CRYPTO -> {
                val clean = providerInstrument.uppercase().replace("-", "").replace("/", "")
                clean == symbol.symbol
            }
        }
    }

    fun validateProviderTimestamp(timestampMs: Long, nowMs: Long = System.currentTimeMillis()): Boolean {
        return timestampMs >= MIN_VALID_EPOCH_MS && timestampMs <= nowMs + MAX_FUTURE_SKEW_MS
    }

    fun validateBidAsk(bid: Double?, ask: Double?): Boolean {
        if (bid == null && ask == null) return true
        if (bid != null && (!bid.isFinite() || bid <= 0.0)) return false
        if (ask != null && (!ask.isFinite() || ask <= 0.0)) return false
        if (bid != null && ask != null && ask < bid) return false
        return true
    }

    fun roundToPrecision(value: Double, decimals: Int): Double {
        if (!value.isFinite()) return value
        return BigDecimal.valueOf(value).setScale(decimals.coerceIn(0, 8), RoundingMode.HALF_UP).toDouble()
    }

    /**
     * Parses ISO-8601 UTC timestamps (e.g. "2026-08-18T11:59:53Z" or "...53.123456Z")
     * safely on Android API 24+ and JVM without requiring java.time desugaring.
     */
    fun parseIsoUtcMillis(raw: String?): Long? {
        if (raw.isNullOrBlank()) return null
        val normalized = raw.trim().replace("+00:00", "Z")
        val dotIdx = normalized.indexOf('.')
        val zIdx = normalized.indexOf('Z')
        var millisPart = 0L
        val cleanIso = if (dotIdx in 1 until zIdx) {
            val frac = normalized.substring(dotIdx + 1, zIdx).filter { it.isDigit() }
            millisPart = frac.padEnd(3, '0').take(3).toLongOrNull() ?: 0L
            normalized.substring(0, dotIdx) + "Z"
        } else {
            normalized
        }
        return try {
            val fmt = SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply {
                timeZone = TimeZone.getTimeZone("UTC")
                isLenient = false
            }
            val baseMs = fmt.parse(cleanIso)?.time ?: return null
            baseMs + millisPart
        } catch (_: Exception) {
            null
        }
    }

    data class HistoricalValidationOutcome(
        val isSuccess: Boolean,
        val candles: List<Candle>,
        val diagnostics: HistoricalDiagnostics,
        val errorMessage: String? = null
    )

    /**
     * Validates a historical OHLC batch for:
     * - Instrument & non-futures mapping
     * - Valid UTC timestamps and OHLC consistency
     * - Duplicate timestamp removal & chronological sorting
     * - Rejecting empty or single-candle responses as invalid historical datasets
     */
    fun validateHistoricalCandles(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        providerId: String,
        sourceName: String,
        instrumentCode: String,
        rawCandles: List<Candle>,
        updateMode: String,
        maxCount: Int = 1000,
        requireMultiCandleHistory: Boolean = true
    ): HistoricalValidationOutcome {
        if (!validateInstrumentMapping(symbol, instrumentCode)) {
            val err = "Blocked invalid or futures instrument mapping: $instrumentCode for ${symbol.symbol}"
            return HistoricalValidationOutcome(
                isSuccess = false,
                candles = emptyList(),
                diagnostics = HistoricalDiagnostics(
                    symbol = symbol.symbol,
                    timeframeCode = timeframe.code,
                    providerId = providerId,
                    sourceName = sourceName,
                    instrumentCode = instrumentCode,
                    rawCount = rawCandles.size,
                    updateMode = updateMode,
                    diagnosticError = err
                ),
                errorMessage = err
            )
        }

        if (rawCandles.isEmpty()) {
            val err = "Empty historical OHLC response from $sourceName for ${symbol.symbol} (${timeframe.code})."
            return HistoricalValidationOutcome(
                isSuccess = false,
                candles = emptyList(),
                diagnostics = HistoricalDiagnostics(
                    symbol = symbol.symbol,
                    timeframeCode = timeframe.code,
                    providerId = providerId,
                    sourceName = sourceName,
                    instrumentCode = instrumentCode,
                    rawCount = 0,
                    updateMode = updateMode,
                    diagnosticError = err
                ),
                errorMessage = err
            )
        }

        val dec = symbol.priceDecimals
        var invalidCount = 0
        var duplicateCount = 0
        val deduped = LinkedHashMap<Long, Candle>(rawCandles.size)

        for (raw in rawCandles) {
            if (!CandleUtils.isValidCandle(raw) || raw.openTimeMs < MIN_VALID_EPOCH_MS || raw.closeTimeMs < raw.openTimeMs) {
                invalidCount++
                continue
            }
            val normalized = raw.copy(
                open = roundToPrecision(raw.open, dec),
                high = roundToPrecision(raw.high, dec),
                low = roundToPrecision(raw.low, dec),
                close = roundToPrecision(raw.close, dec)
            )
            val prev = deduped[normalized.openTimeMs]
            if (prev != null) {
                duplicateCount++
                if (!prev.isClosed || normalized.isClosed) {
                    deduped[normalized.openTimeMs] = normalized
                }
            } else {
                deduped[normalized.openTimeMs] = normalized
            }
        }

        val sorted = deduped.values.sortedBy { it.openTimeMs }.let {
            if (it.size > maxCount) it.takeLast(maxCount) else it
        }

        if (sorted.isEmpty()) {
            val err = "All ${rawCandles.size} historical candles failed OHLC/timestamp validation for ${symbol.symbol} (${timeframe.code})."
            return HistoricalValidationOutcome(
                isSuccess = false,
                candles = emptyList(),
                diagnostics = HistoricalDiagnostics(
                    symbol = symbol.symbol,
                    timeframeCode = timeframe.code,
                    providerId = providerId,
                    sourceName = sourceName,
                    instrumentCode = instrumentCode,
                    rawCount = rawCandles.size,
                    validCount = 0,
                    rejectedInvalidOhlc = invalidCount,
                    removedDuplicates = duplicateCount,
                    updateMode = updateMode,
                    diagnosticError = err
                ),
                errorMessage = err
            )
        }

        if (requireMultiCandleHistory && sorted.size <= 1) {
            val err = "Provider $sourceName returned only ${sorted.size} candle for ${symbol.symbol} (${timeframe.code}); historical OHLC dataset is missing."
            return HistoricalValidationOutcome(
                isSuccess = false,
                candles = emptyList(),
                diagnostics = HistoricalDiagnostics(
                    symbol = symbol.symbol,
                    timeframeCode = timeframe.code,
                    providerId = providerId,
                    sourceName = sourceName,
                    instrumentCode = instrumentCode,
                    rawCount = rawCandles.size,
                    validCount = sorted.size,
                    rejectedInvalidOhlc = invalidCount,
                    removedDuplicates = duplicateCount,
                    earliestCandleMs = sorted.first().openTimeMs,
                    latestCandleMs = sorted.last().openTimeMs,
                    updateMode = updateMode,
                    diagnosticError = err
                ),
                errorMessage = err
            )
        }

        return HistoricalValidationOutcome(
            isSuccess = true,
            candles = sorted,
            diagnostics = HistoricalDiagnostics(
                symbol = symbol.symbol,
                timeframeCode = timeframe.code,
                providerId = providerId,
                sourceName = sourceName,
                instrumentCode = instrumentCode,
                rawCount = rawCandles.size,
                validCount = sorted.size,
                rejectedInvalidOhlc = invalidCount,
                removedDuplicates = duplicateCount,
                earliestCandleMs = sorted.first().openTimeMs,
                latestCandleMs = sorted.last().openTimeMs,
                updateMode = updateMode,
                diagnosticError = null
            )
        )
    }
}

/**
 * Stateful per-symbol live tick guard enforcing:
 * - Single source of truth (providerId + instrumentCode lock)
 * - Out-of-order tick rejection
 * - Duplicate tick prevention
 * - Deterministic UTC bucket OHLC candle aggregation
 */
class TickStreamGuard(
    private val symbol: MarketSymbol,
    private val timeframe: Timeframe,
    private val expectedProviderId: String,
    private val expectedInstrumentCode: String
) {
    private var lastAcceptedTimestampMs: Long = 0L
    private var lastAcceptedPrice: Double = Double.NaN
    private var lastAcceptedBid: Double? = null
    private var lastAcceptedAsk: Double? = null

    fun processQuoteTick(
        providerId: String,
        instrumentCode: String,
        rawPrice: Double,
        rawBid: Double?,
        rawAsk: Double?,
        providerTimestampMs: Long,
        currentLastCandle: Candle?,
        nowMs: Long = System.currentTimeMillis()
    ): TickValidationResult {
        if (providerId != expectedProviderId || instrumentCode != expectedInstrumentCode) {
            return TickValidationResult.Rejected("Provider/instrument mismatch ($providerId/$instrumentCode != $expectedProviderId/$expectedInstrumentCode)")
        }
        if (!MarketDataValidator.validateInstrumentMapping(symbol, instrumentCode)) {
            return TickValidationResult.Rejected("Prohibited or mismatched instrument mapping: $instrumentCode")
        }
        if (!rawPrice.isFinite() || rawPrice <= 0.0) {
            return TickValidationResult.Rejected("Invalid quote price: $rawPrice")
        }
        if (!MarketDataValidator.validateBidAsk(rawBid, rawAsk)) {
            return TickValidationResult.Rejected("Invalid or crossed bid/ask ($rawBid / $rawAsk)")
        }
        if (!MarketDataValidator.validateProviderTimestamp(providerTimestampMs, nowMs)) {
            return TickValidationResult.Rejected("Invalid or skewed provider timestamp: $providerTimestampMs")
        }

        // Reject out-of-order ticks
        if (providerTimestampMs < lastAcceptedTimestampMs) {
            return TickValidationResult.Rejected("Out-of-order tick ($providerTimestampMs < $lastAcceptedTimestampMs)")
        }

        val price = MarketDataValidator.roundToPrecision(rawPrice, symbol.priceDecimals)
        val bid = rawBid?.let { MarketDataValidator.roundToPrecision(it, symbol.priceDecimals) }
        val ask = rawAsk?.let { MarketDataValidator.roundToPrecision(it, symbol.priceDecimals) }

        // Reject duplicate ticks
        if (providerTimestampMs == lastAcceptedTimestampMs &&
            !lastAcceptedPrice.isNaN() &&
            abs(price - lastAcceptedPrice) < 1e-12 &&
            bid == lastAcceptedBid &&
            ask == lastAcceptedAsk
        ) {
            return TickValidationResult.Rejected("Duplicate tick ignored")
        }

        lastAcceptedTimestampMs = providerTimestampMs
        lastAcceptedPrice = price
        lastAcceptedBid = bid
        lastAcceptedAsk = ask

        val bucketOpen = (providerTimestampMs / timeframe.intervalMs) * timeframe.intervalMs
        val bucketClose = bucketOpen + timeframe.intervalMs - 1L

        val candle = if (currentLastCandle != null && currentLastCandle.openTimeMs == bucketOpen) {
            Candle(
                openTimeMs = bucketOpen,
                closeTimeMs = bucketClose,
                open = currentLastCandle.open,
                high = maxOf(currentLastCandle.high, price),
                low = minOf(currentLastCandle.low, price),
                close = price,
                volume = currentLastCandle.volume,
                isClosed = false
            )
        } else {
            Candle(
                openTimeMs = bucketOpen,
                closeTimeMs = bucketClose,
                open = price,
                high = price,
                low = price,
                close = price,
                volume = 0.0,
                isClosed = false
            )
        }

        return TickValidationResult.Accepted(
            candle = candle,
            normalizedPrice = price,
            bid = bid,
            ask = ask,
            timestampMs = providerTimestampMs
        )
    }

    fun processCandleUpdate(
        providerId: String,
        instrumentCode: String,
        candle: Candle,
        providerTimestampMs: Long,
        nowMs: Long = System.currentTimeMillis()
    ): TickValidationResult {
        if (providerId != expectedProviderId || instrumentCode != expectedInstrumentCode) {
            return TickValidationResult.Rejected("Provider/instrument mismatch")
        }
        if (!MarketDataValidator.validateInstrumentMapping(symbol, instrumentCode)) {
            return TickValidationResult.Rejected("Invalid instrument mapping: $instrumentCode")
        }
        if (!CandleUtils.isValidCandle(candle)) {
            return TickValidationResult.Rejected("Malformed OHLC candle")
        }
        if (!MarketDataValidator.validateProviderTimestamp(providerTimestampMs, nowMs)) {
            return TickValidationResult.Rejected("Invalid provider timestamp: $providerTimestampMs")
        }
        if (providerTimestampMs < lastAcceptedTimestampMs) {
            return TickValidationResult.Rejected("Out-of-order candle update")
        }

        val dec = symbol.priceDecimals
        val normalized = candle.copy(
            open = MarketDataValidator.roundToPrecision(candle.open, dec),
            high = MarketDataValidator.roundToPrecision(candle.high, dec),
            low = MarketDataValidator.roundToPrecision(candle.low, dec),
            close = MarketDataValidator.roundToPrecision(candle.close, dec)
        )
        if (providerTimestampMs == lastAcceptedTimestampMs &&
            !lastAcceptedPrice.isNaN() &&
            abs(normalized.close - lastAcceptedPrice) < 1e-12 &&
            !normalized.isClosed
        ) {
            return TickValidationResult.Rejected("Duplicate candle tick")
        }

        lastAcceptedTimestampMs = providerTimestampMs
        lastAcceptedPrice = normalized.close

        return TickValidationResult.Accepted(
            candle = normalized,
            normalizedPrice = normalized.close,
            bid = null,
            ask = null,
            timestampMs = providerTimestampMs
        )
    }
}
