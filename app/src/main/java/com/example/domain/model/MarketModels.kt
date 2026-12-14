package com.example.domain.model

enum class AssetClass(val label: String) {
    METALS("METALS"),
    CRYPTO("CRYPTO"),
    FOREX("FOREX")
}

enum class Timeframe(
    val code: String,
    val label: String,
    val intervalMs: Long,
    val binanceInterval: String,
    val okxBar: String,
    val bybitInterval: String,
    val twelveDataInterval: String,
    val biquoteInterval: String,
    val yahooInterval: String,
    val yahooRange: String
) {
    M1("1m", "1m", 60_000L, "1m", "1m", "1", "1min", "1m", "1m", "2d"),
    M3("3m", "3m", 180_000L, "3m", "3m", "3", "1min", "1m", "1m", "2d"),
    M5("5m", "5m", 300_000L, "5m", "5m", "5", "5min", "5m", "5m", "5d"),
    M15("15m", "15m", 900_000L, "15m", "15m", "15", "15min", "15m", "15m", "1mo"),
    M30("30m", "30m", 1_800_000L, "30m", "30m", "30", "30min", "30m", "30m", "1mo"),
    H1("1h", "1H", 3_600_000L, "1h", "1H", "60", "1h", "1h", "60m", "3mo"),
    H4("4h", "4H", 14_400_000L, "4h", "4H", "240", "4h", "4h", "60m", "6mo"),
    D1("1d", "1D", 86_400_000L, "1d", "1D", "D", "1day", "1d", "1d", "2y");

    companion object {
        fun fromCode(code: String): Timeframe =
            entries.firstOrNull { it.code.equals(code, ignoreCase = true) } ?: M1
    }
}

data class MarketSymbol(
    val symbol: String,
    val displayName: String,
    val assetClass: AssetClass,
    val priceDecimals: Int,
    val pipSize: Double,
    val binanceSymbol: String? = null,
    val okxInstId: String? = null,
    val bybitSymbol: String? = null,
    val twelveDataSymbol: String? = null,
    val swissquoteBase: String? = null,
    val swissquoteQuote: String? = null,
    val yahooSpotTicker: String? = null // Strictly spot FX cross tickers only; NEVER futures (GC=F/SI=F)
)

object SupportedMarkets {
    val ALL: List<MarketSymbol> = listOf(
        // METALS (Strictly Spot XAU/USD and XAG/USD - NEVER futures GC=F or SI=F)
        MarketSymbol(
            symbol = "XAUUSD",
            displayName = "Gold / US Dollar Spot",
            assetClass = AssetClass.METALS,
            priceDecimals = 2,
            pipSize = 0.10,
            twelveDataSymbol = "XAU/USD",
            swissquoteBase = "XAU",
            swissquoteQuote = "USD",
            yahooSpotTicker = "XAUUSD=X"
        ),
        MarketSymbol(
            symbol = "XAGUSD",
            displayName = "Silver / US Dollar Spot",
            assetClass = AssetClass.METALS,
            priceDecimals = 3,
            pipSize = 0.01,
            twelveDataSymbol = "XAG/USD",
            swissquoteBase = "XAG",
            swissquoteQuote = "USD",
            yahooSpotTicker = "XAGUSD=X"
        ),
        // CRYPTO
        MarketSymbol(
            symbol = "BTCUSDT",
            displayName = "Bitcoin / Tether Spot",
            assetClass = AssetClass.CRYPTO,
            priceDecimals = 2,
            pipSize = 1.0,
            binanceSymbol = "BTCUSDT",
            okxInstId = "BTC-USDT",
            bybitSymbol = "BTCUSDT"
        ),
        MarketSymbol(
            symbol = "ETHUSDT",
            displayName = "Ethereum / Tether Spot",
            assetClass = AssetClass.CRYPTO,
            priceDecimals = 2,
            pipSize = 0.10,
            binanceSymbol = "ETHUSDT",
            okxInstId = "ETH-USDT",
            bybitSymbol = "ETHUSDT"
        ),
        MarketSymbol(
            symbol = "BNBUSDT",
            displayName = "BNB / Tether Spot",
            assetClass = AssetClass.CRYPTO,
            priceDecimals = 2,
            pipSize = 0.10,
            binanceSymbol = "BNBUSDT",
            okxInstId = "BNB-USDT",
            bybitSymbol = "BNBUSDT"
        ),
        MarketSymbol(
            symbol = "SOLUSDT",
            displayName = "Solana / Tether Spot",
            assetClass = AssetClass.CRYPTO,
            priceDecimals = 2,
            pipSize = 0.01,
            binanceSymbol = "SOLUSDT",
            okxInstId = "SOL-USDT",
            bybitSymbol = "SOLUSDT"
        ),
        MarketSymbol(
            symbol = "XRPUSDT",
            displayName = "XRP / Tether Spot",
            assetClass = AssetClass.CRYPTO,
            priceDecimals = 4,
            pipSize = 0.0001,
            binanceSymbol = "XRPUSDT",
            okxInstId = "XRP-USDT",
            bybitSymbol = "XRPUSDT"
        ),
        // FOREX
        MarketSymbol(
            symbol = "EURUSD",
            displayName = "Euro / US Dollar Spot",
            assetClass = AssetClass.FOREX,
            priceDecimals = 5,
            pipSize = 0.0001,
            twelveDataSymbol = "EUR/USD",
            swissquoteBase = "EUR",
            swissquoteQuote = "USD",
            yahooSpotTicker = "EURUSD=X"
        ),
        MarketSymbol(
            symbol = "GBPUSD",
            displayName = "British Pound / US Dollar Spot",
            assetClass = AssetClass.FOREX,
            priceDecimals = 5,
            pipSize = 0.0001,
            twelveDataSymbol = "GBP/USD",
            swissquoteBase = "GBP",
            swissquoteQuote = "USD",
            yahooSpotTicker = "GBPUSD=X"
        ),
        MarketSymbol(
            symbol = "USDJPY",
            displayName = "US Dollar / Japanese Yen Spot",
            assetClass = AssetClass.FOREX,
            priceDecimals = 3,
            pipSize = 0.01,
            twelveDataSymbol = "USD/JPY",
            swissquoteBase = "USD",
            swissquoteQuote = "JPY",
            yahooSpotTicker = "USDJPY=X"
        ),
        MarketSymbol(
            symbol = "AUDUSD",
            displayName = "Australian Dollar / US Dollar Spot",
            assetClass = AssetClass.FOREX,
            priceDecimals = 5,
            pipSize = 0.0001,
            twelveDataSymbol = "AUD/USD",
            swissquoteBase = "AUD",
            swissquoteQuote = "USD",
            yahooSpotTicker = "AUDUSD=X"
        ),
        MarketSymbol(
            symbol = "USDCAD",
            displayName = "US Dollar / Canadian Dollar Spot",
            assetClass = AssetClass.FOREX,
            priceDecimals = 5,
            pipSize = 0.0001,
            twelveDataSymbol = "USD/CAD",
            swissquoteBase = "USD",
            swissquoteQuote = "CAD",
            yahooSpotTicker = "USDCAD=X"
        )
    )

    fun find(symbol: String): MarketSymbol =
        ALL.firstOrNull { it.symbol.equals(symbol, ignoreCase = true) } ?: ALL.first()
}

data class Candle(
    val openTimeMs: Long,
    val closeTimeMs: Long,
    val open: Double,
    val high: Double,
    val low: Double,
    val close: Double,
    val volume: Double,
    val isClosed: Boolean
)

enum class FeedFreshness(val label: String) {
    REALTIME("REAL-TIME"),
    POLLING("POLLING"),
    DELAYED("DELAYED"),
    STALE("STALE"),
    DISCONNECTED("DISCONNECTED"),
    UNAVAILABLE("UNAVAILABLE")
}

data class MarketFeedMeta(
    val providerId: String = "",
    val instrumentCode: String = "",
    val sourceName: String,
    val freshness: FeedFreshness,
    val isWebSocketConnected: Boolean,
    val lastUpdatedMs: Long,
    val providerTimestampMs: Long = 0L,
    val statusNote: String? = null,
    val requiresOptionalKeyForRealtime: Boolean = false
)

data class MarketTicker(
    val symbol: String,
    val lastPrice: Double,
    val priceChange: Double,
    val priceChangePercent: Double,
    val high24h: Double,
    val low24h: Double,
    val bid: Double? = null,
    val ask: Double? = null,
    val quoteTimestampMs: Long = 0L
)

data class HistoricalDiagnostics(
    val symbol: String = "",
    val timeframeCode: String = "",
    val providerId: String = "",
    val sourceName: String = "",
    val instrumentCode: String = "",
    val rawCount: Int = 0,
    val validCount: Int = 0,
    val rejectedInvalidOhlc: Int = 0,
    val removedDuplicates: Int = 0,
    val earliestCandleMs: Long = 0L,
    val latestCandleMs: Long = 0L,
    val updateMode: String = "",
    val diagnosticError: String? = null
)

data class MarketDataSnapshot(
    val symbol: MarketSymbol,
    val timeframe: Timeframe,
    val candles: List<Candle>,
    val ticker: MarketTicker?,
    val meta: MarketFeedMeta,
    val diagnostics: HistoricalDiagnostics = HistoricalDiagnostics()
)
