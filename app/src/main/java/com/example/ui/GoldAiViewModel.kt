package com.example.ui

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.example.data.local.GoldAiDatabase
import com.example.data.local.JournalRepository
import com.example.data.local.SettingsRepository
import com.example.data.local.TerminalSettings
import com.example.data.market.CandleUtils
import com.example.data.market.CryptoMarketDataAdapter
import com.example.data.market.LiveFeedEvent
import com.example.data.market.MarketDataRepository
import com.example.data.market.MarketDataValidator
import com.example.data.market.TickStreamGuard
import com.example.data.market.TickValidationResult
import com.example.domain.engine.JournalAnalyticsCalculator
import com.example.domain.engine.MarketExecutionTick
import com.example.domain.engine.MultiTimeframeSignalEngine
import com.example.domain.engine.SignalStateManager
import com.example.domain.engine.SmcStructureAnalyzer
import com.example.domain.model.AssetClass
import com.example.domain.model.Candle
import com.example.domain.model.ChartDrawing
import com.example.domain.model.DevelopingSetup
import com.example.domain.model.DrawingToolType
import com.example.domain.model.FeedFreshness
import com.example.domain.model.HistoricalDiagnostics
import com.example.domain.model.JournalEntry
import com.example.domain.model.MarketFeedMeta
import com.example.domain.model.MarketSymbol
import com.example.domain.model.MarketTicker
import com.example.domain.model.PerformanceStats
import com.example.domain.model.PositionBoxPresentation
import com.example.domain.model.ReportPeriod
import com.example.domain.model.SignalEngineResult
import com.example.domain.model.SignalStatus
import com.example.domain.model.SupportedMarkets
import com.example.domain.model.Timeframe
import com.example.domain.model.TimeframeAnalysis
import com.example.domain.model.TradeOutcome
import com.example.domain.model.TradeSignal
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

data class TerminalUiState(
    val selectedSymbol: MarketSymbol = SupportedMarkets.find("XAUUSD"),
    val selectedTimeframe: Timeframe = Timeframe.M1,
    val candles: List<Candle> = emptyList(),
    val ticker: MarketTicker? = null,
    val feedMeta: MarketFeedMeta = MarketFeedMeta(
        sourceName = "Initializing...",
        freshness = FeedFreshness.POLLING,
        isWebSocketConnected = false,
        lastUpdatedMs = 0L
    ),
    val historicalDiagnostics: HistoricalDiagnostics = HistoricalDiagnostics(),
    val chartAnalysis: TimeframeAnalysis? = null,
    val signalResult: SignalEngineResult? = null,
    val isLoadingChart: Boolean = true,
    val isAnalyzing: Boolean = false,
    val lastAnalysisCompletedMs: Long? = null,
    val errorMessage: String? = null,
    val activeTool: DrawingToolType = DrawingToolType.SELECT,
    val selectedDrawingId: String? = null,
    val showManualDrawings: Boolean = true,
    val isSignalBoxVisibleOnChart: Boolean = true,
    val isFullScreenChart: Boolean = false,
    val positionBoxPresentations: Map<String, PositionBoxPresentation> = emptyMap(),
    val selectedPositionBoxSignalId: String? = null
)

@OptIn(ExperimentalCoroutinesApi::class)
class GoldAiViewModel(application: Application) : AndroidViewModel(application) {

    private val database = GoldAiDatabase.getInstance(application)
    private val journalRepo = JournalRepository(database.journalDao(), database.chartDrawingDao())
    private val settingsRepo = SettingsRepository(application)
    private val marketRepo = MarketDataRepository()
    private val signalStateManager = SignalStateManager()

    private val _uiState = MutableStateFlow(TerminalUiState())
    val uiState: StateFlow<TerminalUiState> = _uiState.asStateFlow()

    val settings: StateFlow<TerminalSettings> = settingsRepo.settingsFlow.stateIn(
        scope = viewModelScope,
        started = SharingStarted.Eagerly,
        initialValue = TerminalSettings()
    )

    val journalEntries: StateFlow<List<JournalEntry>> = journalRepo.allJournalEntries.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = emptyList()
    )

    private val _reportPeriod = MutableStateFlow(ReportPeriod.ALL)
    val reportPeriod: StateFlow<ReportPeriod> = _reportPeriod.asStateFlow()

    val performanceStats: StateFlow<PerformanceStats> = combine(journalEntries, _reportPeriod) { entries, period ->
        JournalAnalyticsCalculator.computeStats(entries, period)
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5000),
        initialValue = JournalAnalyticsCalculator.computeStats(emptyList(), ReportPeriod.ALL)
    )

    val activeDrawings: StateFlow<List<ChartDrawing>> = _uiState
        .flatMapLatest { state ->
            journalRepo.observeDrawings(state.selectedSymbol.symbol, state.selectedTimeframe.code)
        }
        .stateIn(
            scope = viewModelScope,
            started = SharingStarted.WhileSubscribed(5000),
            initialValue = emptyList()
        )

    private var streamJob: Job? = null
    private var executionM1Job: Job? = null
    private var pollJob: Job? = null
    private var analysisJob: Job? = null
    private var dailyCacheBySymbol = mutableMapOf<String, List<Candle>>()

    // Single Source of Truth locks for the active symbol session
    private var activeProviderId: String? = null
    private var activeInstrumentCode: String? = null
    private var activeTickGuard: TickStreamGuard? = null

    init {
        viewModelScope.launch {
            val saved = settingsRepo.settingsFlow.first()
            val sym = SupportedMarkets.find(saved.selectedSymbol)
            val tf = Timeframe.fromCode(saved.selectedTimeframe)
            _uiState.update {
                it.copy(
                    selectedSymbol = sym,
                    selectedTimeframe = tf,
                    isSignalBoxVisibleOnChart = saved.showSignalPositionBox
                )
            }
            loadMarketAndStartStreams(sym, tf, triggerAnalysis = true)
        }
        viewModelScope.launch {
            settingsRepo.positionBoxOverridesFlow.collect { overrides ->
                _uiState.update { it.copy(positionBoxPresentations = overrides) }
            }
        }
        startFreshnessWatchdog()
    }

    fun selectSymbol(symbol: MarketSymbol) {
        if (_uiState.value.selectedSymbol.symbol == symbol.symbol) return
        activeProviderId = null
        activeInstrumentCode = null
        activeTickGuard = null
        viewModelScope.launch { settingsRepo.updateSelectedSymbol(symbol.symbol) }
        _uiState.update {
            it.copy(
                selectedSymbol = symbol,
                candles = emptyList(),
                ticker = null,
                chartAnalysis = null,
                signalResult = signalStateManager.getLockedSignal(symbol.symbol)?.let { locked ->
                    SignalEngineResult(locked, null, null, null, null, null, locked.createdAtMs)
                },
                selectedDrawingId = null,
                selectedPositionBoxSignalId = null,
                errorMessage = null
            )
        }
        loadMarketAndStartStreams(symbol, _uiState.value.selectedTimeframe, triggerAnalysis = true)
    }

    fun selectTimeframe(timeframe: Timeframe) {
        if (_uiState.value.selectedTimeframe == timeframe) return
        activeTickGuard = null
        viewModelScope.launch { settingsRepo.updateSelectedTimeframe(timeframe.code) }
        _uiState.update {
            it.copy(
                selectedTimeframe = timeframe,
                candles = emptyList(),
                chartAnalysis = null,
                selectedDrawingId = null,
                errorMessage = null
            )
        }
        loadMarketAndStartStreams(_uiState.value.selectedSymbol, timeframe, triggerAnalysis = false)
    }

    private fun loadMarketAndStartStreams(
        symbol: MarketSymbol,
        timeframe: Timeframe,
        triggerAnalysis: Boolean
    ) {
        streamJob?.cancel()
        executionM1Job?.cancel()
        pollJob?.cancel()

        streamJob = viewModelScope.launch {
            _uiState.update { it.copy(isLoadingChart = true, errorMessage = null) }
            val key = settings.value.twelveDataApiKey
            val lockedAnchorMs = signalStateManager.getLockedSignal(symbol.symbol)?.anchorTimeMs
            val desiredLimit = if (lockedAnchorMs != null &&
                (System.currentTimeMillis() - lockedAnchorMs) > timeframe.intervalMs * 350L
            ) 1000 else 500

            var snapResult = marketRepo.fetchSnapshot(
                symbol = symbol,
                timeframe = timeframe,
                limit = desiredLimit,
                optionalTwelveDataKey = key,
                lockedProviderId = activeProviderId
            )

            // If a locked signal anchor precedes the loaded window, attempt a 1000-bar historical load once
            val initialSnap = snapResult.getOrNull()
            if (initialSnap != null &&
                lockedAnchorMs != null &&
                desiredLimit < 1000 &&
                (initialSnap.candles.firstOrNull()?.openTimeMs ?: Long.MAX_VALUE) > lockedAnchorMs
            ) {
                marketRepo.fetchSnapshot(
                    symbol = symbol,
                    timeframe = timeframe,
                    limit = 1000,
                    optionalTwelveDataKey = key,
                    lockedProviderId = initialSnap.meta.providerId,
                    forceRefresh = true
                ).onSuccess { deeper ->
                    if (deeper.candles.size >= initialSnap.candles.size) {
                        snapResult = Result.success(deeper)
                    }
                }
            }

            snapResult.onSuccess { snap ->
                activeProviderId = snap.meta.providerId
                activeInstrumentCode = snap.meta.instrumentCode
                activeTickGuard = TickStreamGuard(
                    symbol = symbol,
                    timeframe = timeframe,
                    expectedProviderId = snap.meta.providerId,
                    expectedInstrumentCode = snap.meta.instrumentCode
                )

                val daily = dailyCacheBySymbol[symbol.symbol] ?: run {
                    marketRepo.fetchSnapshot(
                        symbol = symbol,
                        timeframe = Timeframe.D1,
                        limit = 60,
                        optionalTwelveDataKey = key,
                        lockedProviderId = snap.meta.providerId
                    ).getOrNull()?.candles.orEmpty().also { dailyCacheBySymbol[symbol.symbol] = it }
                }

                val chartSmc = SmcStructureAnalyzer.analyzeTimeframe(timeframe, snap.candles, daily)
                _uiState.update {
                    it.copy(
                        candles = snap.candles,
                        ticker = snap.ticker,
                        feedMeta = snap.meta,
                        historicalDiagnostics = snap.diagnostics,
                        chartAnalysis = chartSmc,
                        isLoadingChart = false,
                        errorMessage = null
                    )
                }
                if (triggerAnalysis) {
                    analyzeAndRefresh()
                }

                // Start live stream locked strictly to the EXACT same provider & instrument
                launch {
                    try {
                        marketRepo.streamLiveUpdates(
                            symbol = symbol,
                            timeframe = timeframe,
                            lockedProviderId = snap.meta.providerId,
                            lockedInstrumentCode = snap.meta.instrumentCode,
                            optionalTwelveDataKey = key
                        ).collect { event ->
                            when (event) {
                                is LiveFeedEvent.CandleOrTick -> {
                                    val guard = activeTickGuard ?: return@collect
                                    val isQuoteTick = event.providerId.startsWith("BIQUOTE") ||
                                        event.providerId.startsWith("TWELVE_DATA") ||
                                        event.providerId.startsWith("SWISSQUOTE")
                                    val validation = if (isQuoteTick) {
                                        guard.processQuoteTick(
                                            providerId = event.providerId,
                                            instrumentCode = event.instrumentCode,
                                            rawPrice = event.candle.close,
                                            rawBid = event.bid,
                                            rawAsk = event.ask,
                                            providerTimestampMs = event.providerTimestampMs,
                                            currentLastCandle = _uiState.value.candles.lastOrNull()
                                        )
                                    } else {
                                        guard.processCandleUpdate(
                                            providerId = event.providerId,
                                            instrumentCode = event.instrumentCode,
                                            candle = event.candle,
                                            providerTimestampMs = event.providerTimestampMs
                                        )
                                    }

                                    if (validation is TickValidationResult.Accepted) {
                                        val prevCandles = _uiState.value.candles
                                        val bucketChanged = prevCandles.lastOrNull()?.openTimeMs != validation.candle.openTimeMs
                                        val updatedCandles = CandleUtils.upsertSingleCandle(prevCandles, validation.candle, 1000)
                                        marketRepo.updateCachedCandle(symbol, timeframe, validation.candle)

                                        val prevTicker = _uiState.value.ticker
                                        val newTicker = prevTicker?.copy(
                                            lastPrice = validation.normalizedPrice,
                                            bid = validation.bid ?: prevTicker.bid,
                                            ask = validation.ask ?: prevTicker.ask,
                                            high24h = maxOf(prevTicker.high24h, validation.candle.high),
                                            low24h = minOf(prevTicker.low24h, validation.candle.low),
                                            quoteTimestampMs = validation.timestampMs
                                        ) ?: MarketTicker(
                                            symbol = symbol.symbol,
                                            lastPrice = validation.normalizedPrice,
                                            priceChange = 0.0,
                                            priceChangePercent = 0.0,
                                            high24h = validation.candle.high,
                                            low24h = validation.candle.low,
                                            bid = validation.bid,
                                            ask = validation.ask,
                                            quoteTimestampMs = validation.timestampMs
                                        )

                                        // Re-evaluate SMC structure when candle closes or new candle opens (anti-repainting)
                                        val updatedChartSmc = if (validation.candle.isClosed || (bucketChanged && updatedCandles.size >= 15)) {
                                            val d = dailyCacheBySymbol[symbol.symbol].orEmpty()
                                            SmcStructureAnalyzer.analyzeTimeframe(timeframe, updatedCandles, d)
                                        } else {
                                            _uiState.value.chartAnalysis
                                        }

                                        val prevLocked = signalStateManager.getLockedSignal(symbol.symbol)
                                        val updatedLocked = if (isQuoteTick) {
                                            signalStateManager.processTick(
                                                symbol = symbol.symbol,
                                                tick = MarketExecutionTick(
                                                    timestampMs = validation.timestampMs,
                                                    price = validation.normalizedPrice,
                                                    bid = validation.bid,
                                                    ask = validation.ask
                                                )
                                            )
                                        } else if (timeframe == Timeframe.M1) {
                                            signalStateManager.processExecutionCandle(
                                                symbol = symbol.symbol,
                                                candle = validation.candle,
                                                timeframe = Timeframe.M1
                                            )
                                        } else {
                                            // Non-1M chart candle must NEVER trigger SL/TP; 1M executionM1Job handles it
                                            prevLocked
                                        }
                                        syncSignalLifecycleToJournal(updatedLocked, prevLocked)

                                        val curSigRes = _uiState.value.signalResult
                                        val updatedSigRes = if (curSigRes != null && updatedLocked != null) {
                                            curSigRes.copy(activeSignal = updatedLocked)
                                        } else curSigRes

                                        _uiState.update {
                                            it.copy(
                                                candles = updatedCandles,
                                                ticker = newTicker,
                                                feedMeta = it.feedMeta.copy(
                                                    providerId = event.providerId,
                                                    instrumentCode = event.instrumentCode,
                                                    sourceName = event.sourceName,
                                                    freshness = event.freshness,
                                                    isWebSocketConnected = event.isWebSocket,
                                                    lastUpdatedMs = event.receivedAtMs,
                                                    providerTimestampMs = event.providerTimestampMs
                                                ),
                                                historicalDiagnostics = it.historicalDiagnostics.copy(
                                                    validCount = updatedCandles.size,
                                                    latestCandleMs = updatedCandles.lastOrNull()?.openTimeMs ?: it.historicalDiagnostics.latestCandleMs,
                                                    updateMode = event.freshness.label
                                                ),
                                                chartAnalysis = updatedChartSmc,
                                                signalResult = updatedSigRes
                                            )
                                        }
                                    }
                                }

                                is LiveFeedEvent.ConnectionLost -> {
                                    // Preserve last valid price & timestamp; mark DISCONNECTED; never silently switch instruments
                                    _uiState.update {
                                        it.copy(
                                            feedMeta = it.feedMeta.copy(
                                                freshness = FeedFreshness.DISCONNECTED,
                                                isWebSocketConnected = false,
                                                statusNote = event.reason
                                            )
                                        )
                                    }
                                }
                            }
                        }
                    } catch (_: CancellationException) {
                        // Expected on symbol/timeframe change
                    } catch (e: Exception) {
                        _uiState.update {
                            it.copy(
                                feedMeta = it.feedMeta.copy(
                                    freshness = FeedFreshness.DISCONNECTED,
                                    isWebSocketConnected = false,
                                    statusNote = e.message ?: "Live stream disconnected"
                                )
                            )
                        }
                    }
                }

                // Independent 1-Minute Execution Truth Stream for Candle Exchanges when viewing > 1M charts (e.g. 5M, 15M, 30M)
                val isCandleExchangeStream = snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_BINANCE_VISION ||
                    snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_BINANCE_GLOBAL ||
                    snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_OKX_SPOT ||
                    snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_BYBIT_SPOT
                if (isCandleExchangeStream && timeframe != Timeframe.M1) {
                    executionM1Job = launch {
                        try {
                            val execGuard = TickStreamGuard(
                                symbol = symbol,
                                timeframe = Timeframe.M1,
                                expectedProviderId = snap.meta.providerId,
                                expectedInstrumentCode = snap.meta.instrumentCode
                            )
                            marketRepo.streamLiveUpdates(
                                symbol = symbol,
                                timeframe = Timeframe.M1,
                                lockedProviderId = snap.meta.providerId,
                                lockedInstrumentCode = snap.meta.instrumentCode,
                                optionalTwelveDataKey = key
                            ).collect { m1Event ->
                                if (m1Event is LiveFeedEvent.CandleOrTick) {
                                    val m1Validation = execGuard.processCandleUpdate(
                                        providerId = m1Event.providerId,
                                        instrumentCode = m1Event.instrumentCode,
                                        candle = m1Event.candle,
                                        providerTimestampMs = m1Event.providerTimestampMs
                                    )
                                    if (m1Validation is TickValidationResult.Accepted) {
                                        marketRepo.updateCachedCandle(symbol, Timeframe.M1, m1Validation.candle)
                                        val prevSig = signalStateManager.getLockedSignal(symbol.symbol)
                                        val nextSig = signalStateManager.processExecutionCandle(
                                            symbol = symbol.symbol,
                                            candle = m1Validation.candle,
                                            timeframe = Timeframe.M1
                                        )
                                        syncSignalLifecycleToJournal(nextSig, prevSig)
                                        val curRes = _uiState.value.signalResult
                                        if (curRes != null && nextSig != null && nextSig != curRes.activeSignal) {
                                            _uiState.update { it.copy(signalResult = curRes.copy(activeSignal = nextSig)) }
                                        }
                                    }
                                }
                            }
                        } catch (_: CancellationException) {
                            // Expected on symbol/timeframe change
                        } catch (_: Exception) {
                            // Handled gracefully by REST 1M fallback below
                        }
                    }
                }

                // Fallback REST sync strictly on the SAME locked WS exchange while reconnecting
                val isWsExchange = snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_BINANCE_VISION ||
                    snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_BINANCE_GLOBAL ||
                    snap.meta.providerId == CryptoMarketDataAdapter.PROVIDER_OKX_SPOT
                if (isWsExchange) {
                    pollJob = launch {
                        while (isActive) {
                            delay(10_000L)
                            val curMeta = _uiState.value.feedMeta
                            if (!curMeta.isWebSocketConnected || curMeta.freshness == FeedFreshness.DISCONNECTED) {
                                marketRepo.fetchSnapshot(
                                    symbol = symbol,
                                    timeframe = timeframe,
                                    limit = 120,
                                    optionalTwelveDataKey = settings.value.twelveDataApiKey,
                                    lockedProviderId = snap.meta.providerId,
                                    forceRefresh = true
                                ).onSuccess { pollSnap ->
                                    val merged = CandleUtils.mergeAndDeduplicate(_uiState.value.candles, pollSnap.candles, 1000)
                                    marketRepo.updateCachedCandle(symbol, timeframe, merged.lastOrNull() ?: return@onSuccess)
                                    val updatedSmc = SmcStructureAnalyzer.analyzeTimeframe(timeframe, merged, dailyCacheBySymbol[symbol.symbol].orEmpty())

                                    val prevSig = signalStateManager.getLockedSignal(symbol.symbol)
                                    val updatedLocked = if (timeframe == Timeframe.M1) {
                                        signalStateManager.processExecutionCandle(
                                            symbol = symbol.symbol,
                                            candle = merged.lastOrNull(),
                                            timeframe = Timeframe.M1
                                        )
                                    } else {
                                        // On coarse chart timeframe, fetch 1M candles strictly for execution truth!
                                        val m1Snap = marketRepo.fetchSnapshot(
                                            symbol = symbol,
                                            timeframe = Timeframe.M1,
                                            limit = 60,
                                            optionalTwelveDataKey = settings.value.twelveDataApiKey,
                                            lockedProviderId = snap.meta.providerId,
                                            forceRefresh = true
                                        ).getOrNull()
                                        if (m1Snap != null && m1Snap.candles.isNotEmpty()) {
                                            var latest = prevSig
                                            val refMs = (prevSig?.entryActivatedAtMs ?: prevSig?.createdAtMs) ?: 0L
                                            m1Snap.candles.filter { it.closeTimeMs >= refMs }.forEach { m1Bar ->
                                                latest = signalStateManager.processExecutionCandle(
                                                    symbol = symbol.symbol,
                                                    candle = m1Bar,
                                                    timeframe = Timeframe.M1
                                                )
                                            }
                                            latest
                                        } else {
                                            // If 1M execution history unavailable, flag UNVERIFIED instead of falsifying SL/TP from coarse bar
                                            val lastCoarse = merged.lastOrNull()
                                            if (lastCoarse != null) {
                                                signalStateManager.verifyCoarseTimeframeFallback(symbol.symbol, lastCoarse, timeframe)
                                            } else prevSig
                                        }
                                    }
                                    syncSignalLifecycleToJournal(updatedLocked, prevSig)

                                    val curSig = _uiState.value.signalResult
                                    _uiState.update {
                                        it.copy(
                                            candles = merged,
                                            ticker = pollSnap.ticker ?: it.ticker,
                                            feedMeta = pollSnap.meta,
                                            historicalDiagnostics = it.historicalDiagnostics.copy(
                                                validCount = merged.size,
                                                latestCandleMs = merged.lastOrNull()?.openTimeMs ?: it.historicalDiagnostics.latestCandleMs,
                                                updateMode = pollSnap.meta.freshness.label,
                                                diagnosticError = null
                                            ),
                                            chartAnalysis = updatedSmc,
                                            signalResult = if (curSig != null && updatedLocked != null) curSig.copy(activeSignal = updatedLocked) else curSig
                                        )
                                    }
                                }
                            }
                        }
                    }
                }
            }.onFailure { err ->
                val defaultSource = when (symbol.assetClass) {
                    AssetClass.CRYPTO -> "Crypto Spot Feed"
                    AssetClass.METALS -> "Spot Metals Feed"
                    AssetClass.FOREX -> "Forex Spot Feed"
                }
                _uiState.update {
                    it.copy(
                        isLoadingChart = false,
                        feedMeta = MarketFeedMeta(
                            providerId = "",
                            instrumentCode = "",
                            sourceName = defaultSource,
                            freshness = FeedFreshness.UNAVAILABLE,
                            isWebSocketConnected = false,
                            lastUpdatedMs = System.currentTimeMillis(),
                            statusNote = err.message
                        ),
                        historicalDiagnostics = HistoricalDiagnostics(
                            symbol = symbol.symbol,
                            timeframeCode = timeframe.code,
                            sourceName = defaultSource,
                            diagnosticError = err.message ?: "Historical dataset unavailable"
                        ),
                        errorMessage = err.message ?: "Unable to fetch historical spot market data for ${symbol.symbol}"
                    )
                }
                // Automatic initial reconnection attempt
                pollJob = launch {
                    delay(8_000L)
                    if (isActive && _uiState.value.selectedSymbol.symbol == symbol.symbol && _uiState.value.candles.isEmpty()) {
                        loadMarketAndStartStreams(symbol, timeframe, triggerAnalysis)
                    }
                }
            }
        }
    }

    /**
     * Triggered by the upper-right ANALYZE / REFRESH button.
     * Uses the exact same locked spot provider as the chart and halts new confirmed
     * signal generation whenever the feed is STALE, DISCONNECTED, or UNAVAILABLE.
     */
    fun analyzeAndRefresh() {
        if (_uiState.value.isAnalyzing) return
        analysisJob?.cancel()
        analysisJob = viewModelScope.launch {
            _uiState.update { it.copy(isAnalyzing = true, errorMessage = null) }
            val state = _uiState.value
            val symbol = state.selectedSymbol
            val curSettings = settings.value

            val lockToUse = if (state.feedMeta.freshness != FeedFreshness.UNAVAILABLE) activeProviderId else null
            val bundleResult = marketRepo.fetchMultiTimeframeBundle(
                symbol = symbol,
                optionalTwelveDataKey = curSettings.twelveDataApiKey,
                existingM1 = if (state.selectedTimeframe == Timeframe.M1) state.candles else emptyList(),
                lockedProviderId = lockToUse
            )

            bundleResult.onSuccess { bundle ->
                val feedIsInvalid = bundle.meta.freshness == FeedFreshness.STALE ||
                    bundle.meta.freshness == FeedFreshness.DISCONNECTED ||
                    bundle.meta.freshness == FeedFreshness.UNAVAILABLE ||
                    !MarketDataValidator.validateInstrumentMapping(symbol, bundle.meta.instrumentCode)

                if (feedIsInvalid) {
                    _uiState.update {
                        it.copy(
                            isAnalyzing = false,
                            feedMeta = bundle.meta,
                            errorMessage = "Signal generation paused: ${symbol.symbol} feed is ${bundle.meta.freshness.label}."
                        )
                    }
                    return@onSuccess
                }

                // If feed was previously unavailable and just recovered, lock the newly validated provider
                activeProviderId = bundle.meta.providerId
                activeInstrumentCode = bundle.meta.instrumentCode
                if (activeTickGuard == null) {
                    activeTickGuard = TickStreamGuard(symbol, state.selectedTimeframe, bundle.meta.providerId, bundle.meta.instrumentCode)
                }

                dailyCacheBySymbol[symbol.symbol] = bundle.daily

                // Chart candles MUST come from the exact same validated source
                val fetchedTfCandles = when (state.selectedTimeframe) {
                    Timeframe.M1 -> bundle.m1
                    Timeframe.M3 -> bundle.m3
                    Timeframe.M5 -> bundle.m5
                    Timeframe.M15 -> bundle.m15
                    Timeframe.D1 -> bundle.daily.ifEmpty { state.candles }
                    else -> marketRepo.fetchSnapshot(
                        symbol = symbol,
                        timeframe = state.selectedTimeframe,
                        limit = 500,
                        optionalTwelveDataKey = curSettings.twelveDataApiKey,
                        lockedProviderId = bundle.meta.providerId
                    ).getOrNull()?.candles ?: state.candles
                }
                val chartCandles = if (state.candles.isNotEmpty() && state.feedMeta.providerId == bundle.meta.providerId) {
                    CandleUtils.mergeAndDeduplicate(state.candles, fetchedTfCandles, 1000)
                } else {
                    fetchedTfCandles
                }

                val chartSmc = SmcStructureAnalyzer.analyzeTimeframe(
                    timeframe = state.selectedTimeframe,
                    rawCandles = chartCandles,
                    dailyCandles = bundle.daily
                )

                val engine = MultiTimeframeSignalEngine(
                    minRiskRewardTp1 = curSettings.minRiskReward,
                    atrStopBufferMultiplier = curSettings.atrStopBufferMultiplier
                )
                val rawEngineResult = engine.evaluate(
                    symbol = symbol.symbol,
                    m15Candles = bundle.m15,
                    m5Candles = bundle.m5,
                    m3Candles = bundle.m3,
                    m1Candles = bundle.m1,
                    dailyCandles = bundle.daily
                )
                val prevSig = signalStateManager.getLockedSignal(symbol.symbol)
                val stableResult = signalStateManager.reconcile(
                    symbol = symbol.symbol,
                    engineResult = rawEngineResult,
                    latestExecutionM1Candle = bundle.m1.lastOrNull()
                )

                val activeSig = stableResult.activeSignal
                if (activeSig != null && (curSettings.autoSaveSignalsToJournal || activeSig != prevSig)) {
                    if (curSettings.autoSaveSignalsToJournal) {
                        journalRepo.syncCanonicalSignal(activeSig, markExecuted = false)
                    } else {
                        syncSignalLifecycleToJournal(activeSig, prevSig)
                    }
                }
                if (bundle.m1.isNotEmpty()) {
                    journalRepo.reconcileMisclassifiedEntries(mapOf(symbol.symbol to bundle.m1))
                }

                val now = System.currentTimeMillis()
                val latestClose = chartCandles.lastOrNull()?.close
                val updatedTicker = if (latestClose != null) {
                    state.ticker?.copy(
                        lastPrice = latestClose,
                        quoteTimestampMs = bundle.meta.providerTimestampMs.takeIf { it > 0L } ?: now
                    ) ?: MarketTicker(
                        symbol = symbol.symbol,
                        lastPrice = latestClose,
                        priceChange = 0.0,
                        priceChangePercent = 0.0,
                        high24h = chartCandles.maxOf { it.high },
                        low24h = chartCandles.minOf { it.low },
                        quoteTimestampMs = bundle.meta.providerTimestampMs.takeIf { it > 0L } ?: now
                    )
                } else state.ticker

                _uiState.update {
                    val keepLiveWs = it.feedMeta.isWebSocketConnected &&
                        it.feedMeta.providerId == bundle.meta.providerId &&
                        it.feedMeta.freshness == FeedFreshness.REALTIME
                    it.copy(
                        candles = chartCandles,
                        ticker = updatedTicker,
                        feedMeta = bundle.meta.copy(
                            isWebSocketConnected = keepLiveWs,
                            freshness = if (keepLiveWs) FeedFreshness.REALTIME else bundle.meta.freshness
                        ),
                        historicalDiagnostics = it.historicalDiagnostics.copy(
                            symbol = symbol.symbol,
                            timeframeCode = state.selectedTimeframe.code,
                            providerId = bundle.meta.providerId,
                            sourceName = bundle.meta.sourceName,
                            instrumentCode = bundle.meta.instrumentCode,
                            validCount = chartCandles.size,
                            earliestCandleMs = chartCandles.firstOrNull()?.openTimeMs ?: it.historicalDiagnostics.earliestCandleMs,
                            latestCandleMs = chartCandles.lastOrNull()?.openTimeMs ?: it.historicalDiagnostics.latestCandleMs,
                            updateMode = if (keepLiveWs) FeedFreshness.REALTIME.label else bundle.meta.freshness.label,
                            diagnosticError = null
                        ),
                        chartAnalysis = chartSmc,
                        signalResult = stableResult,
                        isAnalyzing = false,
                        lastAnalysisCompletedMs = now,
                        errorMessage = null
                    )
                }
            }.onFailure { err ->
                _uiState.update {
                    it.copy(
                        isAnalyzing = false,
                        feedMeta = it.feedMeta.copy(
                            freshness = if (it.candles.isEmpty()) FeedFreshness.UNAVAILABLE else FeedFreshness.DISCONNECTED,
                            isWebSocketConnected = false,
                            statusNote = err.message
                        ),
                        errorMessage = err.message ?: "Analysis paused: unable to validate spot market data."
                    )
                }
            }
        }
    }

    private fun startFreshnessWatchdog() {
        viewModelScope.launch {
            while (isActive) {
                delay(10_000L)
                val st = _uiState.value
                if (st.feedMeta.lastUpdatedMs > 0L) {
                    val checked = marketRepo.evaluateFreshness(st.feedMeta, st.selectedTimeframe)
                    if (checked.freshness != st.feedMeta.freshness || checked.isWebSocketConnected != st.feedMeta.isWebSocketConnected) {
                        _uiState.update { it.copy(feedMeta = checked) }
                    }
                }
            }
        }
    }

    fun dismissError() {
        _uiState.update { it.copy(errorMessage = null) }
    }

    fun toggleFullScreenChart() {
        _uiState.update { it.copy(isFullScreenChart = !it.isFullScreenChart) }
    }

    fun toggleSignalBoxOnChart() {
        _uiState.update { it.copy(isSignalBoxVisibleOnChart = !it.isSignalBoxVisibleOnChart) }
    }

    fun dismissLockedSignal() {
        signalStateManager.clearSignal(_uiState.value.selectedSymbol.symbol)
        _uiState.update { state ->
            state.copy(
                signalResult = state.signalResult?.copy(activeSignal = null),
                selectedPositionBoxSignalId = null
            )
        }
    }

    fun selectPositionBox(signalId: String?) {
        _uiState.update {
            it.copy(
                selectedPositionBoxSignalId = signalId,
                selectedDrawingId = if (signalId != null) null else it.selectedDrawingId
            )
        }
    }

    fun updatePositionBoxPresentation(presentation: PositionBoxPresentation) {
        val normalized = presentation.copy(isSelected = false)
        _uiState.update { state ->
            state.copy(
                positionBoxPresentations = state.positionBoxPresentations + (normalized.signalId to normalized)
            )
        }
        viewModelScope.launch {
            settingsRepo.savePositionBoxPresentation(normalized)
        }
    }

    // Drawing tools
    fun selectDrawingTool(tool: DrawingToolType) {
        _uiState.update {
            it.copy(
                activeTool = tool,
                selectedDrawingId = null,
                selectedPositionBoxSignalId = if (tool != DrawingToolType.SELECT) null else it.selectedPositionBoxSignalId
            )
        }
    }

    fun selectDrawing(id: String?) {
        _uiState.update {
            it.copy(
                selectedDrawingId = id,
                selectedPositionBoxSignalId = if (id != null) null else it.selectedPositionBoxSignalId
            )
        }
    }

    fun toggleManualDrawingsVisibility() {
        _uiState.update { it.copy(showManualDrawings = !it.showManualDrawings, selectedDrawingId = null) }
    }

    fun upsertDrawing(drawing: ChartDrawing) {
        viewModelScope.launch {
            journalRepo.saveDrawing(drawing)
            _uiState.update {
                it.copy(
                    activeTool = if (it.activeTool != DrawingToolType.SELECT) DrawingToolType.SELECT else it.activeTool,
                    selectedDrawingId = drawing.id,
                    showManualDrawings = true
                )
            }
        }
    }

    fun deleteSelectedDrawing() {
        val id = _uiState.value.selectedDrawingId ?: return
        viewModelScope.launch {
            journalRepo.deleteDrawing(id)
            _uiState.update { it.copy(selectedDrawingId = null) }
        }
    }

    /**
     * Clears manual drawings ONLY for the current symbol/timeframe.
     * Never deletes the active signal position box or trading journal records.
     */
    fun clearAllDrawings() {
        val st = _uiState.value
        viewModelScope.launch {
            journalRepo.clearDrawings(st.selectedSymbol.symbol, st.selectedTimeframe.code)
            _uiState.update { it.copy(selectedDrawingId = null) }
        }
    }

    private fun syncSignalLifecycleToJournal(updated: TradeSignal?, prev: TradeSignal?) {
        if (updated == null) return
        val changed = prev == null ||
            updated.id != prev.id ||
            updated.status != prev.status ||
            updated.entryActivatedAtMs != prev.entryActivatedAtMs ||
            updated.tp1Hit != prev.tp1Hit ||
            updated.tp2Hit != prev.tp2Hit ||
            updated.tp3Hit != prev.tp3Hit
        if (!changed) return

        val shouldSync = settings.value.autoSaveSignalsToJournal ||
            journalEntries.value.any { it.signalId == updated.id }
        if (shouldSync) {
            viewModelScope.launch {
                journalRepo.syncCanonicalSignal(updated, markExecuted = false)
            }
        }
    }

    // Journal & Performance
    fun logActiveSignalAsExecuted(signal: TradeSignal) {
        viewModelScope.launch {
            val latest = signalStateManager.getLockedSignal(signal.symbol) ?: signal
            val canMarkExecuted = latest.status.isActivatedTrade && latest.entryActivatedAtMs != null
            journalRepo.syncCanonicalSignal(latest, markExecuted = canMarkExecuted)
        }
    }

    fun updateJournalEntry(entry: JournalEntry) {
        viewModelScope.launch {
            journalRepo.upsertJournalEntry(entry)
        }
    }

    fun addManualJournalTrade(
        symbol: String,
        direction: com.example.domain.model.SignalDirection,
        entryPrice: Double,
        stopLoss: Double,
        tp1: Double,
        tp2: Double,
        tp3: Double,
        exitPrice: Double?,
        outcome: TradeOutcome,
        strategy: String,
        notes: String
    ) {
        val risk = kotlin.math.abs(entryPrice - stopLoss).coerceAtLeast(1e-8)
        val rr = kotlin.math.abs(tp1 - entryPrice) / risk
        val now = System.currentTimeMillis()
        val entry = JournalEntry(
            id = "MAN_${UUID.randomUUID().toString().take(8)}",
            signalId = null,
            symbol = symbol,
            direction = direction,
            wasExecuted = true,
            plannedEntry = entryPrice,
            actualEntry = entryPrice,
            stopLoss = stopLoss,
            tp1 = tp1,
            tp2 = tp2,
            tp3 = tp3,
            actualExitPrice = exitPrice,
            outcome = outcome,
            riskRewardPlanned = rr,
            realizedRMultiple = 0.0,
            strategy = strategy.ifBlank { "SMC Manual Trade" },
            score = 0,
            timeframe = _uiState.value.selectedTimeframe.code,
            analysisSnapshotSummary = "Manual trade log",
            notes = notes,
            createdAtMs = now,
            closedAtMs = if (outcome != TradeOutcome.PENDING) now else null
        )
        viewModelScope.launch { journalRepo.upsertJournalEntry(entry) }
    }

    fun deleteJournalEntry(id: String) {
        viewModelScope.launch { journalRepo.deleteJournalEntry(id) }
    }

    fun setReportPeriod(period: ReportPeriod) {
        _reportPeriod.value = period
    }

    fun buildCsvExport(): String = JournalAnalyticsCalculator.exportCsv(journalEntries.value)

    fun buildJsonBackup(): String = journalRepo.exportJsonBackup(journalEntries.value)

    fun restoreJsonBackup(json: String, onResult: (Result<Int>) -> Unit) {
        viewModelScope.launch {
            onResult(journalRepo.importJsonBackup(json))
        }
    }

    // Settings
    fun saveTwelveDataKey(key: String) {
        viewModelScope.launch {
            settingsRepo.updateTwelveDataKey(key)
            activeProviderId = null
            activeInstrumentCode = null
            activeTickGuard = null
            val sym = _uiState.value.selectedSymbol
            marketRepo.invalidateCacheForSymbol(sym.symbol)
            if (sym.assetClass != AssetClass.CRYPTO) {
                loadMarketAndStartStreams(sym, _uiState.value.selectedTimeframe, triggerAnalysis = true)
            }
        }
    }

    fun saveStrategyParams(minRr: Double, atrBuffer: Double) {
        viewModelScope.launch { settingsRepo.updateStrategyParams(minRr, atrBuffer) }
    }

    fun saveOverlayToggles(
        showVolumeBars: Boolean,
        showSignalBox: Boolean,
        autoSaveSignals: Boolean
    ) {
        viewModelScope.launch {
            settingsRepo.updateOverlayToggles(
                showVolumeBars = showVolumeBars,
                showSignalBox = showSignalBox,
                autoSaveSignals = autoSaveSignals
            )
            _uiState.update { it.copy(isSignalBoxVisibleOnChart = showSignalBox) }
        }
    }

    override fun onCleared() {
        super.onCleared()
        streamJob?.cancel()
        executionM1Job?.cancel()
        pollJob?.cancel()
        marketRepo.shutdown()
    }
}
